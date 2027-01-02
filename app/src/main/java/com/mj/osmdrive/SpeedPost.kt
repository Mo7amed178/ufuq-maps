package com.mj.osmdrive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import kotlin.math.roundToInt

/**
 * A speed limit sign standing on your road at the exact spot where the limit changes
 * (see [SpeedAhead]). It always faces you; its foot stays on the road as the map moves.
 */
class SpeedPost(private val context: Context, private val root: FrameLayout) {
    private fun dp(v: Float) = (v * context.resources.displayMetrics.density).roundToInt()

    private val sign = SpeedLimitView(context)
    /** The post, and the shadow its foot throws on the road. */
    private val post = object : View(context) {
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A424C.toInt() }
        private val metal = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF2F4F6.toInt() }
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val x = w / 2; val foot = h - w * 0.2f
            c.drawOval(0f, h - w * 0.4f, w, h, shadow)
            c.drawRect(x - dp(2f), 0f, x + dp(2f), foot, edge)
            c.drawRect(x - dp(1f), 0f, x + dp(1f), foot, metal)
        }
    }
    private val view = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
        visibility = View.GONE
        addView(sign, LinearLayout.LayoutParams(dp(SIGN_DP), dp(SIGN_DP)))
        addView(post, LinearLayout.LayoutParams(dp(16f), dp(POST_DP)))
    }
    private val w = dp(SIGN_DP).toFloat()
    private val h = (dp(SIGN_DP) + dp(POST_DP)).toFloat()
    /** The spot on the road is the middle of the foot's shadow. */
    private val footY = h - dp(16f) * 0.2f
    private var change: SpeedChange? = null
    private var scale = 1f

    init { root.addView(view, FrameLayout.LayoutParams(dp(SIGN_DP), dp(SIGN_DP) + dp(POST_DP))) }

    /** Settings > Sizes > Signs on the map. */
    fun setScale(pct: Int) { scale = pct / 100f }

    /** The change to show, or null. Call [place] after. */
    fun set(c: SpeedChange?) {
        change = c
        if (c == null) view.visibility = View.GONE else if (sign.limit != c.to) sign.limit = c.to
    }

    /** Where the sign is now, null when it isn't showing (street signs and fuel pins keep clear of it). */
    var shown: RectF? = null
        private set

    /**
     * Stands the sign on its spot (call on every camera move). Hidden where it would cover
     * something in [busy], and once it's at the marker: [passedY] is the marker's height on screen.
     */
    fun place(map: MapLibreMap, busy: List<RectF>, passedY: Float?) {
        shown = null
        val c = change ?: return
        val p = map.projection.toScreenLocation(LatLng(c.at.latitude(), c.at.longitude()))
        view.pivotX = w / 2; view.pivotY = footY
        view.scaleX = scale; view.scaleY = scale
        view.x = p.x - w / 2; view.y = p.y - footY
        val r = RectF(p.x - w / 2 * scale, p.y - footY * scale, p.x + w / 2 * scale, p.y + (h - footY) * scale)
        val onScreen = r.left >= root.paddingLeft && r.right <= root.width - root.paddingRight &&
            r.top >= root.paddingTop && r.bottom <= root.height - root.paddingBottom
        val ok = onScreen && (passedY == null || p.y < passedY) && busy.none { RectF.intersects(it, r) }
        view.visibility = if (ok) View.VISIBLE else View.INVISIBLE
        if (ok) shown = r
    }

    private companion object {
        const val SIGN_DP = 36f
        const val POST_DP = 16f
    }
}
