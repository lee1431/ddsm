package com.llsshh.ddsm

import android.content.Context
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.webkit.WebView

/** Transparent web controls above the native map; a gesture belongs to the view
 * that receives its initial DOWN. Pointer wheels and popups stay in WebView. */
class MapWebView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : WebView(context, attrs) {
    private var mapArea: RectF? = null
    private var webAreas: List<RectF> = emptyList()
    fun setMapTouchArea(area: RectF?, controls: List<RectF> = emptyList()) {
        mapArea = area
        webAreas = controls
    }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN &&
            mapArea?.contains(event.x, event.y) == true &&
            webAreas.none { it.contains(event.x, event.y) }) return false
        return super.dispatchTouchEvent(event)
    }
}
