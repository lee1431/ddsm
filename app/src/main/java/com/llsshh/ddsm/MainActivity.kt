package com.llsshh.ddsm

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.Bitmap
import android.location.Geocoder
import android.widget.FrameLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import java.util.concurrent.Executors
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TARGET_URL = "https://llsshh.com/ddsm/"
    }

    private lateinit var webView: MapWebView
    private lateinit var progressBar: ProgressBar
    private lateinit var nativeMap: NativeMapController
    private val geocoderPool = Executors.newFixedThreadPool(2)
    private var pageGeneration = 0


    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var cameraPhotoUri: Uri? = null
    private var cameraPhotoFile: File? = null
    private var lastBackPressedTime = 0L

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val locationGranted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (locationGranted) {
            startGpsTrackingService()
        }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        val photoUri = cameraPhotoUri
        val photoFile = cameraPhotoFile
        cameraPhotoUri = null
        cameraPhotoFile = null

        val uris = if (result.resultCode != RESULT_OK) null else {
            val data = result.data
            when {
                photoUri != null -> if (photoFile?.length()?.let { it > 0 } == true) arrayOf(photoUri) else null
                data?.clipData != null -> Array(data.clipData!!.itemCount) { i -> data.clipData!!.getItemAt(i).uri }
                data?.data != null -> arrayOf(data.data!!)
                else -> null
            }
        }
        if (uris == null || callback == null) photoFile?.delete()
        callback?.onReceiveValue(uris)
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && filePathCallback != null) launchCamera()
        else cancelFileChooser("카메라 권한을 허용해 주세요.")
    }

    private val gpsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != GpsForegroundService.ACTION_GPS_UPDATE) return
            val lat = intent.getDoubleExtra(GpsForegroundService.EXTRA_LAT, Double.NaN)
            val lng = intent.getDoubleExtra(GpsForegroundService.EXTRA_LNG, Double.NaN)
            if (lat.isNaN() || lng.isNaN()) return

            val accuracy = intent.getFloatExtra(GpsForegroundService.EXTRA_ACCURACY, 0f)
            val speed = intent.getFloatExtra(GpsForegroundService.EXTRA_SPEED, 0f)
            val timestamp = intent.getLongExtra(GpsForegroundService.EXTRA_TIMESTAMP, 0L)

            val payload = JSONObject().apply {
                put("lat", lat)
                put("lng", lng)
                put("accuracy", accuracy)
                put("speed", speed)
                put("timestamp", timestamp)
            }.toString()

            val js = """
                (function() {
                    var data = $payload;
                    if (typeof window.onNativeGpsUpdate === 'function') {
                        window.onNativeGpsUpdate(data);
                    }
                    window.dispatchEvent(new CustomEvent('ddsm-native-gps', { detail: data }));
                })();
            """.trimIndent()

            webView.post {
                nativeMap.updateLocation(lat, lng)
                webView.evaluateJavascript(js, null)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)

        nativeMap = NativeMapController(webView, findViewById<FrameLayout>(R.id.nativeMapHost), savedInstanceState?.getBundle("nativeMap"))
        setupWebView()
        setupBackNavigation()
        requestRuntimePermissions()

        if (savedInstanceState != null) {
            if (webView.restoreState(savedInstanceState) == null) webView.loadUrl(TARGET_URL)
        } else {
            webView.loadUrl(TARGET_URL)
        }
    }

    override fun onStart() {
        super.onStart()
        nativeMap.mapView.onStart()
        val filter = IntentFilter(GpsForegroundService.ACTION_GPS_UPDATE)
        ContextCompat.registerReceiver(
            this,
            gpsReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onResume() { super.onResume(); nativeMap.mapView.onResume() }
    override fun onPause() { nativeMap.mapView.onPause(); super.onPause() }
    override fun onLowMemory() { super.onLowMemory(); nativeMap.mapView.onLowMemory() }
    override fun onDestroy() {
        nativeMap.destroy()
        geocoderPool.shutdownNow()
        webView.destroy()
        super.onDestroy()
    }

    override fun onStop() {
        nativeMap.mapView.onStop()
        super.onStop()
        try {
            unregisterReceiver(gpsReceiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
        val mapState = Bundle(); nativeMap.mapView.onSaveInstanceState(mapState); outState.putBundle("nativeMap", mapState)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            setGeolocationEnabled(true)
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
            userAgentString = "$userAgentString DDSMAndroidApp/1.1"
        }

        webView.addJavascriptInterface(WebAppInterface(), "DDSMAndroid")
        // Sensitive native operations must never be exposed through addJavascriptInterface,
        // which is also visible to embedded third-party frames.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(webView, "DDSMNative", setOf("https://llsshh.com")) {
                _, message, origin, mainFrame, proxy ->
                if (!mainFrame || (origin.scheme != "https" || origin.host != "llsshh.com" || origin.port !in listOf(-1,443)) || !trustedPage(webView.url)) return@addWebMessageListener
                val raw = message.data ?: return@addWebMessageListener
                if (raw.length > 2_000_000) return@addWebMessageListener
                val req = try { JSONObject(raw) } catch (_: Exception) { return@addWebMessageListener }
                val requestId = req.optString("requestId")
                val generation = pageGeneration
                fun respond(data: JSONObject) {
                    if (generation != pageGeneration || isDestroyed) return
                    try { proxy.postMessage(data.put("requestId", requestId).toString()) } catch (_: Exception) {}
                }
                when (req.optString("type")) {
                    // Old web pages may still call direct SMS; never send from 1.3.
                    "smsPermission", "smsSend" -> respond(JSONObject().put("status", "permission"))
                    "smsCapabilities" -> respond(JSONObject().put("compose", true).put("multiPhoto", true).put("safeNumber", true).put("sendStatus", false))
                    "smsStatus" -> respond(JSONObject().put("status", "unsupported"))
                    "photoCapabilities" -> respond(JSONObject().put("save", true))
                    "photoSave" -> {
                        val filename = req.optString("filename")
                        val encoded = req.optString("photo")
                        geocoderPool.execute {
                            val status = DeliveryPhotoStore.save(applicationContext, filename, encoded)
                            runOnUiThread { respond(JSONObject().put("status", status)) }
                        }
                    }
                    "smsCompose" -> respond(JSONObject().put("status", DeliveryMessageComposer.open(this,
                        req.optString("phone"), req.optString("body"), req.optString("photo"), req.optString("receipt"))))
                    "geocode" -> {
                        val query = req.optString("query").trim().take(250)
                        if (query.length < 4) { respond(JSONObject().put("addresses", JSONArray())); return@addWebMessageListener }
                        geocoderPool.execute {
                            val results = JSONArray()
                            try {
                                @Suppress("DEPRECATION")
                                val matches = Geocoder(this, Locale.KOREA).getFromLocationName(query, 5).orEmpty()
                                for (address in matches) {
                                    if (!address.hasLatitude() || !address.hasLongitude()) continue
                                    val line = (0..address.maxAddressLineIndex).joinToString(" ") { address.getAddressLine(it).orEmpty() }
                                    results.put(JSONObject().put("x", address.longitude).put("y", address.latitude)
                                        .put("roadAddress", line).put("jibunAddress", line).put("buildingName", address.featureName.orEmpty()))
                                }
                            } catch (_: Exception) {}
                            runOnUiThread { respond(JSONObject().put("addresses", results)) }
                        }
                    }
                    else -> if (req.optString("type").startsWith("map")) nativeMap.handle(req, proxy)
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                pageGeneration++
                nativeMap.reset()
                super.onPageStarted(view, url, favicon)
            }
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                if (request?.isForMainFrame == false) return false
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false

                if (scheme == "http" || scheme == "https") {
                    if (trustedPage(uri.toString())) {
                        return false
                    }
                    openExternalUri(uri)
                    return true
                }

                if (scheme == "intent") {
                    return handleIntentScheme(uri.toString())
                }

                openExternalUri(uri)
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = newProgress
                } else {
                    progressBar.visibility = View.GONE
                }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, origin?.let { Uri.parse(it).let { u -> u.scheme=="https" && u.host=="llsshh.com" && u.port in listOf(-1,443) } } == true, false)
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                runOnUiThread {
                    if (request != null && request.origin.scheme == "https" && request.origin.host == "llsshh.com" && request.origin.port in listOf(-1,443)) request.grant(request.resources) else request?.deny()
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                if (filePathCallback == null) return false

                val acceptTypes = fileChooserParams?.acceptTypes.orEmpty()
                val isImage = acceptTypes.any { it.startsWith("image/") }
                // The web page has separate camera (capture=environment) and upload inputs.
                // Never put the camera behind a chooser for an explicit capture request.
                if (isImage && fileChooserParams?.isCaptureEnabled == true && trustedPage(webView?.url)) {
                    if (hasCameraPermission()) launchCamera()
                    else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    return true
                }

                val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = if (isImage) "image/*" else acceptTypes.singleOrNull()?.takeIf { it.contains("/") } ?: "*/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                }
                try {
                    fileChooserLauncher.launch(Intent.createChooser(contentIntent, "파일 선택"))
                } catch (_: Exception) {
                    cancelFileChooser("파일 선택 앱을 열 수 없습니다.")
                }
                return true
            }
        }
    }

    private fun trustedPage(url: String?): Boolean {
        val uri = url?.let(Uri::parse) ?: return false
        return uri.scheme == "https" && uri.host == "llsshh.com" &&
            (uri.port == -1 || uri.port == 443) && (uri.path == "/ddsm" || uri.path?.startsWith("/ddsm/") == true)
    }

    private fun cancelFileChooser(message: String) {
        val callback = filePathCallback
        filePathCallback = null
        cameraPhotoFile?.delete()
        cameraPhotoFile = null
        cameraPhotoUri = null
        callback?.onReceiveValue(null)
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun launchCamera() {
        if (!trustedPage(webView.url)) {
            cancelFileChooser("배송 페이지에서 카메라를 실행해 주세요.")
            return
        }
        try {
            // Clean up old captures without removing files the WebView may still be reading.
            cacheDir.listFiles()?.filter { it.name.startsWith("DDSM_") && it.extension == "jpg" &&
                System.currentTimeMillis() - it.lastModified() > 24L * 60 * 60 * 1000 }?.forEach { it.delete() }
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val photoFile = File.createTempFile("DDSM_${timestamp}_", ".jpg", cacheDir)
            cameraPhotoFile = photoFile
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", photoFile)
            cameraPhotoUri = uri
            val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                clipData = ClipData.newRawUri("배송 사진", uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            fileChooserLauncher.launch(intent)
        } catch (_: Exception) {
            cancelFileChooser("카메라를 열 수 없습니다.")
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressedTime < 2000L) {
                    finish()
                } else {
                    lastBackPressedTime = now
                    Toast.makeText(
                        this@MainActivity,
                        "뒤로가기를 한 번 더 누르면 종료됩니다.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        })
    }

    private fun requestRuntimePermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        } else {
            startGpsTrackingService()
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.CAMERA)
        }

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun startGpsTrackingService() {
        val serviceIntent = Intent(this, GpsForegroundService::class.java)
        ContextCompat.startForegroundService(this, serviceIntent)
    }

    private fun stopGpsTrackingService() {
        val serviceIntent = Intent(this, GpsForegroundService::class.java)
        stopService(serviceIntent)
    }

    private fun openExternalUri(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            Toast.makeText(this, "연결할 앱을 찾을 수 없습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleIntentScheme(url: String): Boolean {
        return try {
            val intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            if (intent.resolveActivity(packageManager) != null) {
                startActivity(intent)
                true
            } else {
                val fallbackUrl = intent.getStringExtra("browser_fallback_url")
                if (!fallbackUrl.isNullOrBlank()) {
                    if (trustedPage(fallbackUrl)) webView.loadUrl(fallbackUrl) else openExternalUri(Uri.parse(fallbackUrl))
                    true
                } else {
                    val pkg = intent.`package`
                    if (!pkg.isNullOrBlank()) {
                        openExternalUri(Uri.parse("market://details?id=$pkg"))
                    }
                    true
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    inner class WebAppInterface {
        @JavascriptInterface
        fun isNativeApp(): Boolean = true

        @JavascriptInterface
        fun startGpsService() {
            runOnUiThread { startGpsTrackingService() }
        }

        @JavascriptInterface
        fun stopGpsService() {
            runOnUiThread { stopGpsTrackingService() }
        }

        @JavascriptInterface
        fun getLastLocation(): String {
            val lat = GpsForegroundService.lastLat
            val lng = GpsForegroundService.lastLng
            if (lat == null || lng == null) return "{}"
            return JSONObject().apply {
                put("lat", lat)
                put("lng", lng)
                put("accuracy", GpsForegroundService.lastAccuracy)
                put("speed", GpsForegroundService.lastSpeed)
                put("timestamp", GpsForegroundService.lastTimestamp)
            }.toString()
        }

        @JavascriptInterface
        fun vibrate(durationMs: Long) {
            val ms = durationMs.coerceIn(10L, 1000L)
            val effect = VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                vibrator.vibrate(effect)
            }
        }

        @JavascriptInterface
        fun openSms(phone: String, body: String) {
            runOnUiThread {
                val uri = Uri.parse("smsto:${Uri.encode(phone)}")
                val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
                    putExtra("sms_body", body)
                }
                try {
                    startActivity(intent)
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "문자 앱을 열 수 없습니다.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun openUrl(url: String) {
            runOnUiThread {
                openExternalUri(Uri.parse(url))
            }
        }
    }
}

