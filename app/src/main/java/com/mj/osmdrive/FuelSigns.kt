package com.mj.osmdrive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import kotlin.math.roundToInt

/**
 * Car only: a red pin standing on each fuel station beside your road ahead, its name under it.
 * No distance, no tap. See [FuelStations.ahead].
 */
class FuelSigns(private val context: Context, private val root: FrameLayout) {
    private fun dp(v: Float) = (v * context.resources.displayMetrics.density).roundToInt()
    private val pinW = dp(30f)
    private val pinH = dp(38f)

    /** Red drop with a white pump; its tip is the station. */
    private inner class PinView : View(context) {
        private val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE53935.toInt() }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = dp(2f).toFloat() }
        private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val hose = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(pinW, pinH)

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val e = edge.strokeWidth / 2
            val r = w / 2 - e
            val cx = w / 2; val cy = r + e
            val drop = Path().apply {
                // circle on top, sides meeting in a point at the bottom
                addCircle(cx, cy, r, Path.Direction.CW)
                moveTo(cx - r * 0.72f, cy + r * 0.7f); lineTo(cx, h - e); lineTo(cx + r * 0.72f, cy + r * 0.7f); close()
            }
            c.drawPath(drop, red)
            c.drawCircle(cx, cy, r, edge)
            c.drawLine(cx - r * 0.72f, cy + r * 0.7f, cx, h - e, edge)
            c.drawLine(cx + r * 0.72f, cy + r * 0.7f, cx, h - e, edge)
            c.drawCircle(cx, cy, r - e, red)   // hide the circle's edge inside the point
            // pump
            val g = r * 1.05f
            val x0 = cx - g * 0.52f; val y0 = cy - g * 0.5f
            fun x(f: Float) = x0 + f * g
            fun y(f: Float) = y0 + f * g
            c.drawRoundRect(RectF(x(0.12f), y(0.08f), x(0.62f), y(0.95f)), g * 0.08f, g * 0.08f, white)
            c.drawRoundRect(RectF(x(0.22f), y(0.2f), x(0.52f), y(0.42f)), g * 0.04f, g * 0.04f, red)
            hose.strokeWidth = g * 0.09f
            c.drawPath(Path().apply {
                moveTo(x(0.62f), y(0.48f)); lineTo(x(0.78f), y(0.48f)); lineTo(x(0.78f), y(0.8f))
                quadTo(x(0.78f), y(0.9f), x(0.88f), y(0.9f)); quadTo(x(0.96f), y(0.9f), x(0.96f), y(0.8f))
                lineTo(x(0.96f), y(0.3f)); lineTo(x(0.82f), y(0.14f))
            }, hose)
        }
    }

    private inner class Sign {
        val name = TextView(context).apply {
            setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            maxLines = 1; gravity = Gravity.CENTER
            // Dark capsule like the fuel tiles: readable on day and night maps.
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat(); setColor(0xE611151B.toInt()); setStroke(dp(1f), 0xFF3A424C.toInt())
            }
            setPadding(dp(9f), dp(2f), dp(9f), dp(3f))
        }
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(PinView())
            addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3f) })
            visibility = View.GONE
        }
        var fuel: FuelAhead? = null
    }

    private val signs = List(2) { Sign() }
    private var scale = 1f
    fun setScale(pct: Int) { scale = pct / 100f }

    init {
        for (s in signs) root.addView(s.view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    }

    /** Ids of the stations whose pin shows now. */
    val shownIds: Set<String> get() = signs.filter { it.view.visibility == View.VISIBLE }.mapNotNull { it.fuel?.station?.id }.toSet()

    /** New list of stations ahead (nearest first). Call [place] after. */
    fun set(list: List<FuelAhead>) {
        signs.forEachIndexed { i, s ->
            val f = list.getOrNull(i)
            s.fuel = f
            if (f == null) { s.view.visibility = View.GONE; return@forEachIndexed }
            if (s.view.visibility == View.GONE) s.view.visibility = View.INVISIBLE   // measured, shown by place()
            val text = f.name.orEmpty()
            if (s.name.text.toString() != text) s.name.text = text
            s.name.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    /** Stand each pin on its station (every camera move). Hidden when it would cover something in [busy]. */
    fun place(map: MapLibreMap, busy: List<RectF>) {
        val taken = ArrayList(busy)
        for (s in signs) {
            val f = s.fuel ?: continue
            val p = map.projection.toScreenLocation(LatLng(f.station.point.latitude(), f.station.point.longitude()))
            val w = s.view.width.takeIf { it > 0 } ?: run { s.view.visibility = View.INVISIBLE; continue }
            val h = s.view.height
            s.view.pivotX = w / 2f; s.view.pivotY = pinH.toFloat()
            s.view.scaleX = scale; s.view.scaleY = scale
            s.view.x = p.x - w / 2f; s.view.y = p.y - pinH
            val r = RectF(p.x - w / 2f * scale, p.y - pinH * scale, p.x + w / 2f * scale, p.y + (h - pinH) * scale)
            // Only inside the part Android Auto leaves for the map (split screen: not under its cards).
            val onScreen = r.left >= root.paddingLeft && r.right <= root.width - root.paddingRight &&
                r.top >= root.paddingTop && r.bottom <= root.height - root.paddingBottom
            val free = taken.none { RectF.intersects(it, r) }
            s.view.visibility = if (onScreen && free) View.VISIBLE else View.INVISIBLE
            if (onScreen && free) taken.add(r)
        }
    }

    fun hide() = set(emptyList())
}
