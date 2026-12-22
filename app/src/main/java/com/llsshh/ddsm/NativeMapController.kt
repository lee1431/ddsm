package com.llsshh.ddsm

import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.text.TextPaint
import android.os.Bundle
import android.view.Gravity
import android.view.View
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
import com.naver.maps.map.overlay.OverlayImage
import com.naver.maps.map.overlay.PathOverlay
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** Native map with the delivery controls drawn by the transparent WebView above it. */
internal class NativeMapController(
    private val web: MapWebView, private val host: FrameLayout, state: Bundle?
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
    private var waitingLocation = false
    private var routePath: PathOverlay? = null
    private var routePoints = JSONArray()
    private var routeKey = ""
    private var routeCoords = JSONArray()
    private var routeFitted = false
    private var userInteracted = false
    private var coordsSignature = ""
    private var selectedPoint: LatLng? = null
    private var overlayMode = false
    private var layoutMode = ""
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
        web.setBackgroundColor(Color.TRANSPARENT)
        host.addView(mapView, FrameLayout.LayoutParams(-1, -1))
        host.addView(centerPin, FrameLayout.LayoutParams(60.dp(), 60.dp(), Gravity.CENTER))
        NaverMapSdk.getInstance(host.context).onAuthFailedListener = NaverMapSdk.OnAuthFailedListener {
            host.post {
                authFailed = true
                hide()
                emit("mapError", JSONObject().put("message", "네이버 지도 인증 실패 · 앱 패키지 com.llsshh.ddsm 등록을 확인하세요."))
            }
        }
        host.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (pendingFit) fit(); if (mode=="route") fitRoute(); emitViewport() }
        mapView.onCreate(state)
        mapView.getMapAsync { n ->
            map = n
            n.uiSettings.isZoomControlEnabled = false
            n.uiSettings.isLocationButtonEnabled = false
            n.uiSettings.isScaleBarEnabled = false
            n.addOnCameraChangeListener { reason, _ ->
                if (mode == "delivery" && reason == CameraUpdate.REASON_GESTURE) {
                    userInteracted = true; waitingLocation=false
                    if (selectedPoint != null) { selectedPoint = null; emit("dismiss") }
                }
            }
            n.addOnCameraIdleListener {
                if (mode == "delivery") { deliveryCamera = n.cameraPosition; emitViewport() }
                if (mode == "preview") emitPoint("previewCenter", n.cameraPosition.target, previewKey)
            }
            n.setOnMapClickListener { _, _ -> if (mode == "delivery") { selectedPoint=null; emit("dismiss") } }
            n.setOnMapLongClickListener { _, point -> if (mode == "delivery") { userInteracted=true; selectedPoint=point; emit("longPress", projected(point)) } }
            draw()
        }
    }

    private fun Int.dp() = (this * host.resources.displayMetrics.density).roundToInt()
    private fun emit(type: String, data: JSONObject = JSONObject()) {
        try { reply?.postMessage(data.put("event", type).toString()) } catch (_: Exception) {}
    }
    private fun emitPoint(type: String, p: LatLng, key: String = "") =
        emit(type, JSONObject().put("lat", p.latitude).put("lng", p.longitude).put("key", key))
    private fun projected(p: LatLng): JSONObject {
        val result=JSONObject().put("lat",p.latitude).put("lng",p.longitude)
        val n=map ?: return result
        if(host.width>0 && host.height>0) {
            val xy=n.projection.toScreenLocation(p)
            if(xy.x.isFinite() && xy.y.isFinite()) result.put("rx",xy.x.toDouble()/host.width).put("ry",xy.y.toDouble()/host.height)
        }
        return result
    }
    private fun emitViewport() {
        if(mode=="delivery" && host.visibility==View.VISIBLE)
            selectedPoint?.let { emit("viewport",projected(it).put("key",roundKey)) }
    }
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
            "mapCapabilities" -> {
                proxy.postMessage(JSONObject().put("requestId",request.optString("requestId")).put("overlay",true).put("routePreview",true).toString())
            }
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
                val lp=host.layoutParams as FrameLayout.LayoutParams
                if(lp.width!=w || lp.height!=h || lp.leftMargin!=left || lp.topMargin!=top)
                    host.layoutParams = FrameLayout.LayoutParams(w,h).apply { leftMargin=left; topMargin=top }
                layoutMode=request.optString("mode",mode)
                val overlay=request.optBoolean("overlay")
                if(overlay!=overlayMode || host.visibility!=View.VISIBLE) {
                    overlayMode=overlay
                    if(overlay) web.bringToFront() else host.bringToFront()
                    (host.parent as? FrameLayout)?.findViewById<View>(R.id.progressBar)?.bringToFront()
                }
                val controls=mutableListOf<RectF>()
                val areas=request.optJSONArray("controls") ?: JSONArray()
                for(i in 0 until minOf(areas.length(),32)) {
                    val a=areas.optJSONObject(i) ?: continue
                    val x=a.optDouble("x"); val y=a.optDouble("y")
                    val aw=a.optDouble("width"); val ah=a.optDouble("height")
                    if(listOf(x,y,aw,ah).all { it.isFinite() } && aw>0 && ah>0)
                        controls.add(RectF((x*scale).toFloat(),(y*scale).toFloat(),((x+aw)*scale).toFloat(),((y+ah)*scale).toFloat()))
                }
                web.setMapTouchArea(if(overlay) RectF(left.toFloat(),top.toFloat(),(left+w).toFloat(),(top+h).toFloat()) else null,controls)
                host.visibility = View.VISIBLE
                if (pendingFit) host.post { fit() }; if(mode=="route") host.post { fitRoute() }
            }
            "mapRender" -> {
                val next = request.optString("key")
                if (next != roundKey) { roundKey=next; fitted=false; deliveryCamera=null; pendingFit=true; userInteracted=false; coordsSignature=""; selectedPoint=null }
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
            "mapRoute" -> {
                val next=request.optString("key")
                if(mode=="delivery") deliveryCamera=map?.cameraPosition
                if(mode!="route" || routeKey!=next) {
                    clearMarkers(); mode="route"; routeKey=next
                    routePoints=request.optJSONArray("points") ?: JSONArray()
                    routeCoords=request.optJSONArray("path") ?: JSONArray()
                    routeFitted=false; draw()
                }
            }
            "mapFit" -> { userInteracted=true; fit() }
            "mapLocate" -> locate()
            "mapStopLocation" -> { waitingLocation=false; showLocation=false; map?.locationOverlay?.isVisible=false }
            "mapDraft" -> {
                draft?.map=null; draft=null
                point(request.optJSONObject("point"))?.let { p ->
                    map?.let { n -> draft=Marker().apply { position=p; iconTintColor=Color.RED; map=n } }
                }
            }
        }
    }

    private fun clearMarkers() {
        markers.forEach { it.map=null }; markers.clear(); signature=""; routePath?.map=null; routePath=null
        draft?.map=null; draft=null
    }
    private fun draw() {
        val n=map ?: return
        centerPin.visibility = if(mode=="preview") View.VISIBLE else View.GONE
        n.locationOverlay.isVisible = mode=="delivery" && showLocation
        if(mode=="preview") { previewPoint?.let { n.moveCamera(CameraUpdate.scrollAndZoomTo(it,17.0)) }; return }
        if(mode=="route") {
            if(markers.isEmpty()) {
                for(i in 0 until routePoints.length()) {
                    val item=routePoints.optJSONObject(i) ?: continue
                    val p=point(item) ?: continue
                    markers.add(Marker().apply {
                        position=p; icon=markerIcon(item.optString("label"),item.optString("name"),"route")
                        width=94.dp(); height=64.dp(); anchor=PointF(.5f,61f/64f); map=n
                    })
                }
                val path=(0 until routeCoords.length()).mapNotNull { point(routeCoords.optJSONObject(it)) }
                if(path.size>=2) routePath=PathOverlay().apply { coords=path; color=Color.rgb(22,133,237); map=n }
            }
            fitRoute(); return
        }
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
                    icon=markerIcon(group.optString("label"),group.optString("name"),status)
                    width=94.dp(); height=64.dp(); anchor=PointF(.5f,61f/64f)
                    zIndex=if(status=="done") 0 else 1
                    this.map=n
                    setOnClickListener {
                        userInteracted=true; selectedPoint=p
                        emit("select", projected(p).put("key",roundKey).put("ids",group.optJSONArray("ids")).put("id",group.optString("id")))
                        true
                    }
                }
                markers.add(marker)
            }
            signature=next
        }
        val locations=markers.map { it.position.toString() }.sorted().joinToString("|")
        if(markers.isNotEmpty() && (!fitted || (!userInteracted && coordsSignature!=locations))) fit()
        coordsSignature=locations
        emitViewport()
    }
    private fun markerIcon(label: String, name: String, status: String): OverlayImage {
        val density=host.resources.displayMetrics.density
        val bitmap=Bitmap.createBitmap(94.dp(),64.dp(),Bitmap.Config.ARGB_8888)
        val c=Canvas(bitmap); c.scale(density,density)
        val fill=when(status) { "done"->Color.parseColor("#A7DCC0"); "mixed"->Color.parseColor("#D97706"); "route"->Color.parseColor("#173451"); else->Color.parseColor("#2563EB") }
        val text=if(status=="done") Color.parseColor("#24533E") else Color.WHITE
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color=fill
        val triangle=Path().apply { moveTo(37f,49f);lineTo(47f,61f);lineTo(57f,49f);close() }
        c.drawPath(triangle,paint)
        paint.setShadowLayer(3f,0f,2f,0x55173451)
        c.drawRoundRect(3f,3f,91f,53f,12f,12f,paint)
        paint.clearShadowLayer();paint.color=Color.WHITE;paint.style=Paint.Style.STROKE;paint.strokeWidth=2f
        c.drawRoundRect(3f,3f,91f,53f,12f,12f,paint)
        val tp=TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color=text;typeface=Typeface.DEFAULT_BOLD;textAlign=Paint.Align.CENTER }
        tp.textSize=if(label.length>7)12f else 17f
        c.drawText(TextUtils.ellipsize(label,tp,76f,TextUtils.TruncateAt.END).toString(),47f,24f,tp)
        tp.textSize=12f
        c.drawText(TextUtils.ellipsize(name,tp,76f,TextUtils.TruncateAt.END).toString(),47f,43f,tp)
        return OverlayImage.fromBitmap(bitmap)
    }
    private fun fitRoute() {
        val n=map ?: return
        if(mode!="route" || layoutMode!="route" || routeFitted || markers.isEmpty() || host.visibility!=View.VISIBLE || host.width<20 || host.height<20) return
        routeFitted=true
        if(markers.size==1) n.moveCamera(CameraUpdate.scrollAndZoomTo(markers[0].position,16.0))
        else {
            val bounds=LatLngBounds.Builder()
            markers.forEach { bounds.include(it.position) }
            (0 until routeCoords.length()).mapNotNull { point(routeCoords.optJSONObject(it)) }.forEach { bounds.include(it) }
            n.moveCamera(CameraUpdate.fitBounds(bounds.build(),36.dp()))
        }
    }
    private fun fit() {
        if(mode!="delivery" || markers.isEmpty()) return
        val n=map ?: return
        if(layoutMode!="delivery" || host.visibility!=View.VISIBLE || host.width<20 || host.height<20) { pendingFit=true; return }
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
        if(waitingLocation) { waitingLocation=false; locateAt(LatLng(lat,lng)) }
        else if(n.locationOverlay.isVisible) n.locationOverlay.position=LatLng(lat,lng)
    }
    private fun locate() {
        val lat=GpsForegroundService.lastLat; val lng=GpsForegroundService.lastLng
        if(map==null) { emit("mapNotice",JSONObject().put("message","지도를 준비 중입니다."));return }
        userInteracted=true
        if(lat==null || lng==null) { waitingLocation=true; emit("locationState",JSONObject().put("state","pending")); emit("mapNotice",JSONObject().put("message","현재 GPS 위치를 확인 중입니다. 위치 권한을 확인하세요."));return }
        locateAt(LatLng(lat,lng))
    }
    private fun locateAt(p: LatLng) {
        val n=map ?: return
        waitingLocation=false; showLocation=true; n.locationOverlay.position=p; n.locationOverlay.isVisible=true
        emit("locationState",JSONObject().put("state","active"))
        n.moveCamera(CameraUpdate.scrollAndZoomTo(p,16.0))
    }
    fun hide() { host.visibility=View.GONE; layoutMode=""; web.setMapTouchArea(null) }
    fun reset() { hide(); clearMarkers(); mode=""; roundKey=""; deliveryCamera=null; fitted=false; pendingFit=false; showLocation=false; waitingLocation=false; selectedPoint=null; reply=null }
    fun destroy() { reset(); NaverMapSdk.getInstance(host.context).onAuthFailedListener=null; mapView.onDestroy() }
}
