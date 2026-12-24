package com.mj.osmdrive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import kotlin.math.roundToInt

/**
 * Car only: blue street-name plates on a small post, standing at the corner of the next
 * streets that join your road (name, distance, speed limit). See [StreetsAhead].
 */
class StreetSigns(private val context: Context, private val root: FrameLayout) {
    private fun dp(v: Float) = (v * context.resources.displayMetrics.density).roundToInt()

    private inner class Sign {
        val name = TextView(context).apply {
            setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1
        }
        val dist = TextView(context).apply {
            setTextColor(0xFFD6E4FF.toInt()); textSize = 12f; setPadding(dp(8f), 0, 0, 0)
        }
        val limit = LimitView()
        val plate = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9f), dp(4f), dp(5f), dp(4f))
            background = GradientDrawable().apply {
                cornerRadius = dp(4f).toFloat(); setColor(0xFF1565C0.toInt()); setStroke(dp(2f), Color.WHITE)
            }
            addView(name); addView(dist)
            addView(limit, LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { leftMargin = dp(8f) })
        }
        // White post with a thin dark edge, so it shows on both dark streets and green traffic lines.
        val post = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2f).toFloat(); setColor(Color.WHITE); setStroke(dp(1f), 0xFF0B1015.toInt())
            }
        }
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(plate, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(post, LinearLayout.LayoutParams(dp(5f), dp(30f)).apply { leftMargin = dp(2f) })
        }
        var street: StreetAhead? = null
    }

    /** Red-ring speed limit circle. */
    private inner class LimitView : View(context) {
        var value: Int? = null
            set(v) { field = v; visibility = if (v == null) GONE else VISIBLE; invalidate() }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE53935.toInt(); style = Paint.Style.STROKE }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF14171A.toInt(); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
        }
        override fun onDraw(c: Canvas) {
            val v = value ?: return
            val r = minOf(width, height) / 2f
            ring.strokeWidth = r * 0.24f
            c.drawCircle(width / 2f, height / 2f, r - ring.strokeWidth / 2, fill)
            c.drawCircle(width / 2f, height / 2f, r - ring.strokeWidth / 2, ring)
            text.textSize = r * (if (v >= 100) 0.78f else 0.95f)
            c.drawText(v.toString(), width / 2f, height / 2f - (text.ascent() + text.descent()) / 2, text)
        }
    }

    private val signs = List(2) { Sign() }
    /** Settings > Sizes (car): the sign grows from the foot of its post, which stays on the corner. */
    private var scale = 1f
    fun setScale(pct: Int) { scale = pct / 100f }

    init {
        for (s in signs) root.addView(s.view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    }

    /** New list of streets ahead (nearest first). Call [place] after to put them on the map. */
    fun set(streets: List<StreetAhead>) {
        signs.forEachIndexed { i, s ->
            val st = streets.getOrNull(i)
            s.street = st
            if (st == null) { s.view.visibility = View.GONE; return@forEachIndexed }
            if (s.view.visibility == View.GONE) s.view.visibility = View.INVISIBLE   // measured, shown by place()
            if (s.name.text != st.name) s.name.text = st.name
            s.dist.text = distanceText(st.distanceM)
            s.limit.value = st.maxspeed
        }
    }

    /**
     * Stand each sign on its corner (call on every camera move). A sign is hidden when it would
     * cover something in [busy] (arrow, road name, alert card...) or the nearer sign.
     */
    fun place(map: MapLibreMap, busy: List<RectF>) {
        val taken = ArrayList(busy)
        shown.clear()
        for (s in signs) {
            val st = s.street ?: continue
            val p = map.projection.toScreenLocation(LatLng(st.corner.latitude(), st.corner.longitude()))
            val w = s.view.width.takeIf { it > 0 } ?: run { s.view.visibility = View.INVISIBLE; continue }
            val h = s.view.height
            val x = p.x - dp(4.5f); val y = p.y - h
            s.view.pivotX = dp(4.5f).toFloat(); s.view.pivotY = h.toFloat()
            s.view.scaleX = scale; s.view.scaleY = scale
            val r = RectF(p.x - dp(4.5f) * scale, p.y - h * scale, p.x - dp(4.5f) * scale + w * scale, p.y)
            // Only inside the part Android Auto leaves for the map (split screen: not under its cards).
            val onScreen = p.x >= root.paddingLeft && r.right <= root.width - root.paddingRight &&
                r.top >= root.paddingTop && p.y <= root.height - root.paddingBottom
            val free = taken.none { RectF.intersects(it, r) }
            s.view.x = x; s.view.y = y
            s.view.visibility = if (onScreen && free) View.VISIBLE else View.INVISIBLE
            if (onScreen && free) { taken.add(r); shown.add(r) }
        }
    }

    /** Where the signs showing now are (fuel pins keep clear of them). */
    val shown = ArrayList<RectF>()

    fun hide() = set(emptyList())

    private fun distanceText(m: Double) = when {
        m >= 1000 -> String.format("%.1f km", m / 1000)
        m >= 100 -> "${(m / 50).roundToInt() * 50} m"
        else -> "${(m / 10).roundToInt() * 10} m"
    }
}
