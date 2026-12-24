package com.mj.osmdrive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * "Traffic ahead" display, TomTom style: shows how much of the traffic you're in is left.
 *  - SIDE: thin vertical bar on the right, your arrow at the bottom, a callout at the jam's end
 *  - TOP:  card at the top with a horizontal bar, your arrow on the left
 */
class TrafficAheadView(context: Context, val mode: Mode) : View(context) {
    enum class Mode { SIDE, TOP }

    private var ahead: TrafficOnRoads.Ahead? = null
    private val d = context.resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    /** The callout card (SIDE) or the whole card (TOP), in this view's pixels; empty when nothing shows. */
    val card = RectF()
    /** Called (after drawing) when [card] moved, so things placed under it can follow. */
    var onCardMoved: (() -> Unit)? = null

    init { elevation = dp(8f) }

    fun set(a: TrafficOnRoads.Ahead?) {
        ahead = a
        visibility = if (a == null) GONE else VISIBLE
        if (a == null && !card.isEmpty) { card.setEmpty(); onCardMoved?.invoke() }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val a = ahead ?: return
        if (mode == Mode.SIDE) drawSide(c, a) else drawTop(c, a)
        val now = if (mode == Mode.SIDE) RectF(r) else RectF(0f, 0f, width.toFloat(), height.toFloat())
        if (now != card) { card.set(now); post { onCardMoved?.invoke() } }
    }

    // ---------------- side bar ----------------

    private fun drawSide(c: Canvas, a: TrafficOnRoads.Ahead) {
        val w = width.toFloat(); val h = height.toFloat()
        val barW = dp(14f); val barR = w - dp(8f); val barL = barR - barW
        val top = dp(6f); val bottom = h - dp(16f)
        // Track
        r.set(barL, top, barR, bottom)
        fill.color = 0xF00E1116.toInt(); c.drawRoundRect(r, barW / 2, barW / 2, fill)
        // Stretches, starting at the bottom (where you are) going up.
        val total = a.runs.sumOf { it.lengthM }.coerceAtLeast(1.0)
        c.save(); c.clipRect(barL, top, barR, bottom)
        var y = bottom
        var jamEndY = top
        var dist = 0.0
        for (run in a.runs) {
            val len = ((run.lengthM / total) * (bottom - top)).toFloat()
            fill.color = colorOf(run.cls)
            c.drawRect(barL, y - len, barR, y, fill)
            y -= len; dist += run.lengthM
            if (run.cls != "free") jamEndY = y
        }
        c.restore()
        stroke.color = 0xFF3A424C.toInt(); stroke.strokeWidth = dp(1.5f)
        r.set(barL, top, barR, bottom); c.drawRoundRect(r, barW / 2, barW / 2, stroke)
        // Your arrow moves up the bar as you drive; the colours stay where they are.
        val arrowY = bottom - ((a.progressM / total) * (bottom - top)).toFloat()
        drawArrow(c, (barL + barR) / 2, arrowY.coerceIn(top + dp(8f), bottom), dp(13f), 0f)

        // Callout next to where the jam ends.
        val name = nameOf(a.currentCls)
        val l1 = name; val l2 = formatKm(a.remainingM); val l3 = "about ${formatMin(a.minutes)}"
        text.typeface = Typeface.DEFAULT; text.textSize = dp(12f)
        var tw = text.measureText(l1)
        text.textSize = dp(19f); text.typeface = Typeface.DEFAULT_BOLD; tw = max(tw, text.measureText(l2))
        text.textSize = dp(11.5f); text.typeface = Typeface.DEFAULT; tw = max(tw, text.measureText(l3))
        val boxW = tw + dp(20f); val boxH = dp(66f)
        val boxR = barL - dp(8f); val boxL = boxR - boxW
        val boxT = (jamEndY - dp(8f)).coerceIn(top, bottom - boxH)
        r.set(boxL, boxT, boxR, boxT + boxH)
        fill.color = 0xF5161B22.toInt(); c.drawRoundRect(r, dp(12f), dp(12f), fill)
        stroke.color = colorOf(a.currentCls); stroke.strokeWidth = dp(2f); c.drawRoundRect(r, dp(12f), dp(12f), stroke)
        // little pointer to the bar
        val py = (jamEndY).coerceIn(boxT + dp(10f), boxT + boxH - dp(10f))
        c.drawLine(boxR, py, barL - dp(1f), py, stroke)
        val x = boxL + dp(10f)
        text.color = lighter(a.currentCls); text.textSize = dp(12f); text.typeface = Typeface.DEFAULT
        c.drawText(l1, x, boxT + dp(18f), text)
        text.color = Color.WHITE; text.textSize = dp(19f); text.typeface = Typeface.DEFAULT_BOLD
        c.drawText(l2, x, boxT + dp(40f), text)
        text.color = 0xFFB4B2A9.toInt(); text.textSize = dp(11.5f); text.typeface = Typeface.DEFAULT
        c.drawText(l3, x, boxT + dp(57f), text)
    }

    // ---------------- top card ----------------

    private fun drawTop(c: Canvas, a: TrafficOnRoads.Ahead) {
        val w = width.toFloat(); val h = height.toFloat()
        r.set(dp(1f), dp(1f), w - dp(1f), h - dp(1f))
        fill.color = 0xF5161B22.toInt(); c.drawRoundRect(r, dp(16f), dp(16f), fill)
        stroke.color = colorOf(a.currentCls); stroke.strokeWidth = dp(2f); c.drawRoundRect(r, dp(16f), dp(16f), stroke)
        val pad = dp(14f)
        text.typeface = Typeface.DEFAULT; text.textSize = dp(13.5f); text.color = lighter(a.currentCls)
        text.textAlign = Paint.Align.LEFT
        c.drawText(nameOf(a.currentCls), pad, dp(22f), text)
        text.color = 0xFFB4B2A9.toInt(); text.textSize = dp(12.5f); text.textAlign = Paint.Align.RIGHT
        c.drawText("about ${formatMin(a.minutes)}", w - pad, dp(22f), text)
        text.textAlign = Paint.Align.LEFT; text.color = Color.WHITE; text.typeface = Typeface.DEFAULT_BOLD; text.textSize = dp(18f)
        c.drawText("Ends in ${formatKm(a.remainingM)}", pad, dp(46f), text)
        // Bar: you on the left, jam going right.
        val barL = pad + dp(6f); val barR = w - pad - dp(6f); val barT = dp(58f); val barB = barT + dp(11f)
        val total = a.runs.sumOf { it.lengthM }.coerceAtLeast(1.0)
        r.set(barL, barT, barR, barB)
        c.save()
        val clip = Path().apply { addRoundRect(r, dp(5.5f), dp(5.5f), Path.Direction.CW) }
        c.clipPath(clip)
        var x = barL
        for (run in a.runs) {
            val len = ((run.lengthM / total) * (barR - barL)).toFloat()
            fill.color = colorOf(run.cls); c.drawRect(x, barT, x + len, barB, fill)
            x += len
        }
        c.restore()
        val arrowX = barL + ((a.progressM / total) * (barR - barL)).toFloat()
        drawArrow(c, arrowX.coerceIn(barL, barR - dp(6f)), (barT + barB) / 2, dp(12f), 90f)
    }

    // ---------------- helpers ----------------

    /** Blue navigation arrow with a white outline, [rotation] 0 = up, 90 = right. */
    private fun drawArrow(c: Canvas, cx: Float, cy: Float, size: Float, rotation: Float) {
        val p = Path().apply {
            moveTo(0f, -size); lineTo(size * 0.8f, size * 0.8f); lineTo(0f, size * 0.35f)
            lineTo(-size * 0.8f, size * 0.8f); close()
        }
        c.save(); c.translate(cx, cy); c.rotate(rotation)
        stroke.color = Color.WHITE; stroke.strokeWidth = dp(3f); stroke.strokeJoin = Paint.Join.ROUND
        c.drawPath(p, stroke)
        fill.color = 0xFF1E6FD9.toInt(); c.drawPath(p, fill)
        c.restore()
    }

    private fun formatKm(m: Double) = if (m >= 1000) String.format("%.1f km", m / 1000) else "${(m / 10).roundToInt() * 10} m"
    private fun formatMin(min: Int) = if (min < 60) "$min min" else "${min / 60} h ${min % 60} min"

    companion object {
        fun colorOf(cls: String) = when (cls) {
            "slow" -> 0xFFF5A623.toInt()
            "heavy" -> 0xFFE74C3C.toInt()
            "jam" -> 0xFF8B1A1A.toInt()
            else -> 0xFF2ECC71.toInt()
        }
        fun lighter(cls: String) = when (cls) {
            "slow" -> 0xFFFAC775.toInt()
            "heavy" -> 0xFFF09595.toInt()
            "jam" -> 0xFFF09595.toInt()
            else -> 0xFF97C459.toInt()
        }
        fun nameOf(cls: String) = when (cls) {
            "slow" -> "Slow traffic"
            "heavy" -> "Heavy traffic"
            "jam" -> "Stopped traffic"
            else -> "Free flow"
        }
    }
}
