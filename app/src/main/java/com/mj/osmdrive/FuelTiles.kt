package com.mj.osmdrive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Car only: small tiles at the top right for the fuel stations coming up on your road
 * ([FuelStations.upcoming]): a pump, the station's name, the km left. No tap.
 *
 * A station's tile shows for [SHOW_MS] when it is 10 km away, again at 5 km, and again at 1 km.
 * Stations whose time it is show side by side (on a narrow, split screen: one above the other),
 * nearest first: at most [MAX_TILES], or [MAX_WITH_TRAFFIC] when the traffic card shows (they sit under it).
 * The left of the screen stays free for the alert card.
 */
class FuelTiles(private val context: Context, private val root: FrameLayout) {
    private fun dp(v: Float) = (v * context.resources.displayMetrics.density).roundToInt()

    /** A red fuel pump, drawn (no picture files). */
    private inner class PumpView : View(context) {
        private val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RED }
        private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BG }
        private val hose = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RED; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(dp(22f), dp(22f))
        override fun onDraw(c: Canvas) {
            val g = width.toFloat()
            fun x(f: Float) = f * g
            fun y(f: Float) = f * g
            c.drawRoundRect(RectF(x(0.12f), y(0.08f), x(0.62f), y(0.95f)), g * 0.08f, g * 0.08f, red)
            c.drawRoundRect(RectF(x(0.22f), y(0.2f), x(0.52f), y(0.42f)), g * 0.04f, g * 0.04f, hole)
            hose.strokeWidth = g * 0.09f
            c.drawPath(Path().apply {
                moveTo(x(0.62f), y(0.48f)); lineTo(x(0.78f), y(0.48f)); lineTo(x(0.78f), y(0.8f))
                quadTo(x(0.78f), y(0.9f), x(0.88f), y(0.9f)); quadTo(x(0.96f), y(0.9f), x(0.96f), y(0.8f))
                lineTo(x(0.96f), y(0.3f)); lineTo(x(0.82f), y(0.14f))
            }, hose)
        }
    }

    private inner class Tile {
        val name = TextView(context).apply {
            setTextColor(Color.WHITE); textSize = 12f; typeface = Typeface.DEFAULT_BOLD
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER
        }
        val km = TextView(context).apply { setTextColor(0xFFB8C0CC.toInt()); textSize = 12f; gravity = Gravity.CENTER }
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat(); setColor(0xE611151B.toInt()); setStroke(dp(1f), 0xFF2B3340.toInt())
            }
            elevation = dp(6f).toFloat()
            addView(PumpView())
            addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2f) })
            addView(km)
        }
    }

    private val box = LinearLayout(context).apply { visibility = View.GONE }
    private val tiles = ArrayList<Tile>()

    /** Per station: which of the three showings (10 km, 5 km, 1 km) happened, and until when it shows. */
    private class State(var at10: Boolean = false, var at5: Boolean = false, var at1: Boolean = false, var until: Long = 0L, var seen: Long = 0L)
    private val states = HashMap<String, State>()
    private var last: List<FuelUpcoming> = emptyList()
    private var scale = 1f
    /** The traffic card (root pixels), or null: the tiles go right under it, else at the top right. */
    private var trafficCard: android.graphics.Rect? = null
    fun setTrafficCard(r: android.graphics.Rect?) {
        if (r == trafficCard) return
        val countChanged = (r == null) != (trafficCard == null)
        trafficCard = r
        if (countChanged) show(System.currentTimeMillis()) else layout()
    }

    init {
        root.addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END).apply { topMargin = dp(8f); rightMargin = dp(8f) })
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layout() }
    }

    fun setScale(pct: Int) { scale = pct / 100f; box.pivotX = box.width.toFloat(); box.pivotY = 0f; box.scaleX = scale; box.scaleY = scale }

    /** New list of stations coming up (nearest first); [now] in ms. Call often: it also hides tiles whose time is up. */
    fun update(list: List<FuelUpcoming>, now: Long = System.currentTimeMillis()) {
        last = withoutTwins(list)
        for (u in last) {
            val s = states.getOrPut(u.station.id) { State() }
            s.seen = now
            when {
                u.km <= 1.0 && !s.at1 -> { s.at1 = true; s.at5 = true; s.at10 = true; s.until = now + SHOW_MS }
                u.km <= 5.0 && !s.at5 -> { s.at5 = true; s.at10 = true; s.until = now + SHOW_MS }
                u.km <= 10.0 && !s.at10 -> { s.at10 = true; s.until = now + SHOW_MS }
            }
        }
        // Passed or off your road for a while: forget it (it can show again on a later drive).
        states.entries.removeAll { now - it.value.seen > FORGET_MS }
        show(now)
    }

    /** Between station checks (every GPS fix): hide the tiles whose time is up. */
    fun tick(now: Long = System.currentTimeMillis()) = show(now)

    private fun show(now: Long) {
        val max = if (trafficCard != null) MAX_WITH_TRAFFIC else MAX_TILES
        val visible = last.filter { u -> states[u.station.id]?.let { it.until > now } == true }.take(max)
        while (tiles.size < visible.size) tiles.add(Tile().also { box.addView(it.view) })
        tiles.forEachIndexed { i, t ->
            // Nearest first: on the left side by side (easier to see from the driver's seat), on top when stacked.
            val u = visible.getOrNull(i)
            if (u == null) { t.view.visibility = View.GONE; return@forEachIndexed }
            t.view.visibility = View.VISIBLE
            val n = u.name ?: "Fuel"
            if (t.name.text.toString() != n) t.name.text = n
            val k = kmText(u.km)
            if (t.km.text.toString() != k) t.km.text = k
        }
        box.visibility = if (visible.isEmpty()) View.GONE else View.VISIBLE
        layout()
    }

    /** Side by side; one above the other when the map is narrow (split screen). Nearest first. */
    private fun layout() {
        val vertical = narrow()
        val o = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (box.orientation != o) box.orientation = o
        tiles.forEachIndexed { i, t ->
            val lp = (t.view.layoutParams as? LinearLayout.LayoutParams) ?: return@forEachIndexed
            val want = LinearLayout.LayoutParams(dp(TILE_DP), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (i > 0) { if (vertical) topMargin = dp(6f) else leftMargin = dp(6f) }
            }
            if (lp.width != want.width || lp.topMargin != want.topMargin || lp.leftMargin != want.leftMargin) t.view.layoutParams = want
        }
        box.layoutDirection = View.LAYOUT_DIRECTION_LTR
        (box.layoutParams as? FrameLayout.LayoutParams)?.let {
            var r = dp(8f); var t = dp(8f)
            trafficCard?.let { c ->
                // Right edge lined up with the card's, just under it; above it when there's no room below.
                r = (root.width - root.paddingRight - c.right).coerceAtLeast(0)
                val h = (box.height * scale).roundToInt()
                val gap = dp(6f)
                val bottom = root.height - root.paddingBottom - dp(8f)
                t = if (c.bottom + gap + h <= bottom || c.top - gap - h < root.paddingTop) c.bottom + gap - root.paddingTop
                    else c.top - gap - h - root.paddingTop
            }
            if (it.rightMargin != r || it.topMargin != t) { it.rightMargin = r; it.topMargin = t; box.layoutParams = it }
        }
        box.pivotX = box.width.toFloat(); box.pivotY = 0f; box.scaleX = scale; box.scaleY = scale
    }

    /** Split screen (Android Auto's cards take a side) or a narrow map: tiles one above the other. */
    private fun narrow(): Boolean {
        val w = root.width
        if (w <= 0) return false
        return root.paddingLeft > w / 4 || root.paddingRight > w / 4 || w - root.paddingLeft - root.paddingRight < dp(NARROW_DP)
    }

    fun hide() { last = emptyList(); show(System.currentTimeMillis()) }

    /** The same station put in OSM twice (e.g. "Aldrees" and "Aldaress" side by side): keep the nearer one. */
    private fun withoutTwins(list: List<FuelUpcoming>): List<FuelUpcoming> {
        val kept = ArrayList<FuelUpcoming>()
        for (u in list) {
            val p = u.station.point
            if (kept.none { Geo.distance(it.station.point.latitude(), it.station.point.longitude(), p.latitude(), p.longitude()) < TWIN_M }) kept.add(u)
        }
        return kept
    }

    private fun kmText(km: Double) = when {
        km >= 9.95 -> "10 km"
        km >= 1.0 -> String.format(Locale.US, "%.1f km", km)
        else -> "${((km * 1000) / 50).roundToInt() * 50} m"
    }

    companion object {
        const val SHOW_MS = 120_000L
        private const val FORGET_MS = 180_000L
        /** At most this many tiles (a fifth didn't fit on the car screen). */
        private const val MAX_TILES = 4
        /** With the traffic card showing, they sit under it: at most two. */
        private const val MAX_WITH_TRAFFIC = 2
        /** Stations closer than this to each other show as one. */
        private const val TWIN_M = 200.0
        private const val TILE_DP = 74f
        /** Narrower map than this (dp): tiles one above the other. */
        private const val NARROW_DP = 520f
        private const val RED = 0xFFE53935.toInt()
        private const val BG = 0xE611151B.toInt()
    }
}
