package com.llsshh.ddsm

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.webkit.JavaScriptReplyProxy
import com.naver.maps.geometry.LatLng
import com.naver.maps.geometry.LatLngBounds
import com.naver.maps.map.CameraPosition
import com.naver.maps.map.CameraUpdate
import com.naver.maps.map.MapView
import com.naver.maps.map.NaverMap
import com.naver.maps.map.NaverMapOptions
import com.naver.maps.map.NaverMapSdk
import com.naver.maps.map.overlay.Marker
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** Owns a real Android MapView above only the web page's reserved map rectangle. */
internal class NativeMapController(
    private val web: WebView, private val host: FrameLayout, state: Bundle?
) {
    val mapView = MapView(host.context, NaverMapOptions().useTextureView(true).camera(CameraPosition(LatLng(36.991,127.925),12.0)))
    private var map: NaverMap? = null
    private var reply: JavaScriptReplyProxy? = null
    private var mode = ""
    private var roundKey = ""
    private var deliveryCamera: CameraPosition? = null
    private var groups = JSONArray()
    private var previewPoint: LatLng? = null
    private var previewKey = ""
    private var fitted = false
    private var authFailed = false
    private var pendingFit = false
    private var showLocation = false
    private val markers = mutableListOf<Marker>()
    private var signature = ""
    private var draft: Marker? = null
    private val centerPin = TextView(host.context).apply {
        text = "✚"
        textSize = 32f
        setTextColor(Color.rgb(8, 127, 140))
        gravity = Gravity.CENTER
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    init {
        host.addView(mapView, FrameLayout.LayoutParams(-1, -1))
        host.addView(centerPin, FrameLayout.LayoutParams(60.dp(), 60.dp(), Gravity.CENTER))
        NaverMapSdk.getInstance(host.context).onAuthFailedListener = NaverMapSdk.OnAuthFailedListener {
            host.post {
                authFailed = true
                host.visibility = View.GONE
                emit("mapError", JSONObject().put("message", "네이버 지도 인증 실패 · 앱 패키지 com.llsshh.ddsm 등록을 확인하세요."))
            }
        }
        host.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (pendingFit) fit() }
        mapView.onCreate(state)
        mapView.getMapAsync { n ->
            map = n
            n.uiSettings.isZoomControlEnabled = false
            n.uiSettings.isLocationButtonEnabled = false
            n.addOnCameraIdleListener {
                if (mode == "delivery") deliveryCamera = n.cameraPosition
                if (mode == "preview") emitPoint("previewCenter", n.cameraPosition.target, previewKey)
            }
            n.setOnMapClickListener { _, _ -> if (mode == "delivery") emit("dismiss") }
            n.setOnMapLongClickListener { _, point -> if (mode == "delivery") emitPoint("longPress", point) }
            draw()
        }
    }

    private fun Int.dp() = (this * host.resources.displayMetrics.density).roundToInt()
    private fun emit(type: String, data: JSONObject = JSONObject()) {
        try { reply?.postMessage(data.put("event", type).toString()) } catch (_: Exception) {}
    }
    private fun emitPoint(type: String, p: LatLng, key: String = "") =
        emit(type, JSONObject().put("lat", p.latitude).put("lng", p.longitude).put("key", key))
    private fun point(o: JSONObject?): LatLng? {
        if (o == null) return null
        val lat = o.optDouble("lat")
        val lng = o.optDouble("lng")
        return if (lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0) LatLng(lat,lng) else null
    }

    fun handle(request: JSONObject, proxy: JavaScriptReplyProxy) {
        reply = proxy
        if (authFailed && request.optString("type") == "mapRender") {
            emit("mapError", JSONObject().put("message", "네이버 지도 인증 실패 · 앱 패키지 com.llsshh.ddsm 등록을 확인하세요.")); return
        }
        when (request.optString("type")) {
            "mapLayout" -> {
                if (!request.optBoolean("visible") || authFailed) { hide(); return }
                val width = request.optDouble("viewportWidth")
                if (!width.isFinite() || width <= 0 || web.width <= 0) return
                val scale = web.width / width
                val left = (request.optDouble("x",0.0) * scale).roundToInt().coerceIn(0,web.width)
                val top = (request.optDouble("y",0.0) * scale).roundToInt().coerceIn(0,web.height)
                val w = (request.optDouble("width",0.0) * scale).roundToInt().coerceIn(0,web.width-left)
                val h = (request.optDouble("height",0.0) * scale).roundToInt().coerceIn(0,web.height-top)
                if (w < 10 || h < 10) { hide(); return }
                host.layoutParams = FrameLayout.LayoutParams(w,h).apply { leftMargin=left; topMargin=top }
                host.visibility = View.VISIBLE
                if (pendingFit) host.post { fit() }
            }
            "mapRender" -> {
                val next = request.optString("key")
                if (next != roundKey) { roundKey=next; fitted=false; deliveryCamera=null; pendingFit=true }
                groups = request.optJSONArray("groups") ?: JSONArray()
                val changed = mode != "delivery"
                mode = "delivery"
                if (changed) {
                    clearMarkers(); map?.let { n -> deliveryCamera?.let { n.cameraPosition=it } }
                }
                draw()
            }
            "mapPreview" -> {
                val p = point(request.optJSONObject("point")) ?: return
                val next = request.optString("key")
                val changed = mode != "preview" || next != previewKey
                if (mode == "delivery") deliveryCamera = map?.cameraPosition
                mode="preview"; previewPoint=p; previewKey=next
                if (changed) { clearMarkers(); draw(); map?.moveCamera(CameraUpdate.scrollAndZoomTo(p,17.0)) }
            }
            "mapFit" -> fit()
            "mapLocate" -> locate()
            "mapDraft" -> {
                draft?.map=null; draft=null
                point(request.optJSONObject("point"))?.let { p ->
                    map?.let { n -> draft=Marker().apply { position=p; iconTintColor=Color.RED; map=n } }
                }
            }
        }
    }

    private fun clearMarkers() {
        markers.forEach { it.map=null }; markers.clear(); signature=""
        draft?.map=null; draft=null
    }
    private fun draw() {
        val n=map ?: return
        centerPin.visibility = if(mode=="preview") View.VISIBLE else View.GONE
        n.locationOverlay.isVisible = mode=="delivery" && showLocation
        if(mode=="preview") { previewPoint?.let { n.moveCamera(CameraUpdate.scrollAndZoomTo(it,17.0)) }; return }
        if(mode!="delivery") return
        val next = groups.toString()
        if(next!=signature) {
            clearMarkers()
            for(i in 0 until groups.length()) {
                val group=groups.optJSONObject(i) ?: continue
                val p=point(group) ?: continue
                val status=group.optString("status")
                val marker=Marker().apply {
                    position=p
                    iconTintColor=when(status) { "done"->Color.rgb(139,198,162); "mixed"->Color.rgb(217,119,6); else->Color.rgb(37,99,235) }
                    captionText=group.optString("label")
                    subCaptionText=group.optString("name")
                    this.map=n
                    setOnClickListener {
                        emit("select", JSONObject().put("key",roundKey).put("ids",group.optJSONArray("ids")).put("id",group.optString("id")))
                        true
                    }
                }
                markers.add(marker)
            }
            signature=next
        }
        if(!fitted && markers.isNotEmpty()) fit()
    }
    private fun fit() {
        if(mode!="delivery" || markers.isEmpty()) return
        val n=map ?: return
        if(host.visibility!=View.VISIBLE || host.width<20 || host.height<20) { pendingFit=true; return }
        pendingFit=false; fitted=true
        if(markers.size==1) n.moveCamera(CameraUpdate.scrollAndZoomTo(markers[0].position,16.0))
        else {
            val bounds=LatLngBounds.Builder()
            markers.forEach { bounds.include(it.position) }
            n.moveCamera(CameraUpdate.fitBounds(bounds.build(),32.dp()))
        }
    }
    fun updateLocation(lat: Double, lng: Double) {
        if(mode!="delivery") return
        val n=map ?: return
        if(n.locationOverlay.isVisible) n.locationOverlay.position=LatLng(lat,lng)
    }
    private fun locate() {
        val lat=GpsForegroundService.lastLat; val lng=GpsForegroundService.lastLng
        val n=map ?: return
        if(lat==null || lng==null) { emit("mapNotice",JSONObject().put("message","현재 GPS 위치를 확인 중입니다. 위치 권한을 확인하고 다시 눌러주세요."));return }
        val p=LatLng(lat,lng)
        showLocation=true; n.locationOverlay.position=p; n.locationOverlay.isVisible=true
        n.moveCamera(CameraUpdate.scrollAndZoomTo(p,16.0))
    }
    fun hide() { host.visibility=View.GONE }
    fun reset() { hide(); clearMarkers(); mode=""; roundKey=""; deliveryCamera=null; fitted=false; pendingFit=false; showLocation=false; reply=null }
    fun destroy() { reset(); NaverMapSdk.getInstance(host.context).onAuthFailedListener=null; mapView.onDestroy() }
}
