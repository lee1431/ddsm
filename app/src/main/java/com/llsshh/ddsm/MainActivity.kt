package com.llsshh.ddsm

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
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

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var nativeMap: NativeMapController
    private val geocoderPool = Executors.newFixedThreadPool(2)
    private var pageGeneration = 0
    private val smsPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        Toast.makeText(this, if (granted) "배송완료 문자 직접 발송 가능" else "문자 권한 미허용 · 직접 발송 가능", Toast.LENGTH_SHORT).show()
    }

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var cameraPhotoUri: Uri? = null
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
        if (callback == null) return@registerForActivityResult

        if (result.resultCode == RESULT_OK) {
            val data = result.data
            val uris = when {
                data?.clipData != null -> {
                    val count = data.clipData!!.itemCount
                    Array(count) { i -> data.clipData!!.getItemAt(i).uri }
                }
                data?.data != null -> arrayOf(data.data!!)
                cameraPhotoUri != null -> arrayOf(cameraPhotoUri!!)
                else -> null
            }
            callback.onReceiveValue(uris)
        } else {
            callback.onReceiveValue(null)
        }
        cameraPhotoUri = null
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
                    "smsPermission" -> {
                        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED)
                            smsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
                    }
                    "smsCapabilities" -> respond(JSONObject().put("compose", true).put("sendStatus", true))
                    "smsSend" -> respond(JSONObject().put("status", DeliverySms.send(this,
                        req.optString("date"), req.optString("waybill"), req.optString("phone"))))
                    "smsStatus" -> respond(JSONObject().put("status", DeliverySms.status(this,
                        req.optString("date"), req.optString("waybill"))))
                    "smsCompose" -> respond(JSONObject().put("status", DeliveryMessageComposer.open(this,
                        req.optString("phone"), req.optString("body"), req.optString("photo"))))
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

                val acceptTypes = fileChooserParams?.acceptTypes ?: emptyArray()
                val isImage = acceptTypes.isEmpty() || acceptTypes.any { it.contains("image") || it == "*/*" }

                val cameraIntent = if (isImage && hasCameraPermission()) {
                    createCameraCaptureIntent()
                } else {
                    null
                }

                val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = if (isImage) "image/*" else "*/*"
                }

                val chooser = Intent(Intent.ACTION_CHOOSER).apply {
                    putExtra(Intent.EXTRA_INTENT, contentIntent)
                    putExtra(Intent.EXTRA_TITLE, "사진 촬영 또는 파일 선택")
                    if (cameraIntent != null) {
                        putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cameraIntent))
                    }
                }

                try {
                    fileChooserLauncher.launch(chooser)
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = null
                    return false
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

    private fun createCameraCaptureIntent(): Intent? {
        return try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val photoFile = File.createTempFile("DDSM_${timestamp}_", ".jpg", cacheDir)
            val uri = FileProvider.getUriForFile(
                this,
                "${applicationContext.packageName}.fileprovider",
                photoFile
            )
            cameraPhotoUri = uri
            Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        } catch (_: Exception) {
            null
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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val permissionPrefs = getSharedPreferences("app_permissions", MODE_PRIVATE)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED &&
            !permissionPrefs.getBoolean("smsAsked", false)) {
            needed.add(Manifest.permission.SEND_SMS)
            permissionPrefs.edit().putBoolean("smsAsked", true).apply()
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

