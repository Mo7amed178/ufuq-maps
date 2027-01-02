package com.mj.osmdrive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Everything drawn on top of the map:
 *  - alert bubble at the top (sign icon + name + distance counting down)
 *  - blue road-name pill right under the arrow
 *  - round speed gauge with the speed-limit sign on its edge (bottom-left)
 *  - info card when you tap an accident / roadworks icon
 */
class DriveHud(private val context: Context, private val root: FrameLayout, showZoomButtons: Boolean = true,
               /** Car screen: short and wide - everything sits closer to the edges. */
               private val car: Boolean = false) {
    private val bubbleTop get() = if (car) dp(8f) else dp(56f)

    private fun dp(v: Float) = (v * context.resources.displayMetrics.density).roundToInt()

    // ---------- alert bubble ----------
    private val iconDp = if (car) 40f else 56f
    private val icons = HazardKind.entries.associateWith { HazardIcons.draw(it, dp(iconDp)) }
    private val bubbleIcon = ImageView(context)
    private val bubbleTitle = TextView(context).apply {
        setTextColor(0xFFDDDDDD.toInt()); textSize = if (car) 13f else 15f
    }
    private val bubbleDistance = TextView(context).apply {
        setTextColor(Color.WHITE); textSize = if (car) 23f else 30f; typeface = Typeface.DEFAULT_BOLD
    }
    private val bubbleBg = GradientDrawable().apply {
        cornerRadius = dp(if (car) 12f else 22f).toFloat()
        setColor(0xF0161B22.toInt())
    }
    private val bubble = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = bubbleBg
        if (car) { setPadding(dp(12f), dp(7f), dp(24f), dp(7f)); minimumWidth = dp(170f) } else setPadding(dp(14f), dp(10f), dp(24f), dp(10f))
        elevation = dp(8f).toFloat()
        visibility = View.GONE
        addView(bubbleIcon, LinearLayout.LayoutParams(dp(iconDp), dp(iconDp)))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(if (car) 8f else 14f), 0, 0, 0)
            addView(bubbleDistance)
            addView(bubbleTitle)
        })
    }

    // ---------- road name under the arrow ----------
    private val roadName = TextView(context).apply {
        setTextColor(Color.WHITE); textSize = 16f; typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = dp(260f)
        setPadding(dp(16f), dp(7f), dp(16f), dp(7f))
        background = GradientDrawable().apply {
            cornerRadius = dp(20f).toFloat()
            setColor(0xFF1E6FD9.toInt())
            setStroke(dp(1.5f), 0x66FFFFFF)
        }
        elevation = dp(8f).toFloat()
        visibility = View.GONE
    }
    private var arrowHalfPx = 0f
    private val ROAD_NAME_GAP_DP = 10f
    /** Settings > Sizes > Road name height: dp up (+) or down (−) from the normal spot. */
    private var nameMoveDp = 0
    private val NAME_EDGE_DP = 6f
    private var arrowX = -1f
    private var arrowY = -1f

    // ---------- speed ----------
    private val gauge = SpeedGaugeView(context)
    private val limitView = SpeedLimitView(context)
    /** Long-press target for the test drive. */
    val speedPanel = FrameLayout(context).apply {
        addView(gauge, FrameLayout.LayoutParams(dp(92f), dp(92f), Gravity.BOTTOM or Gravity.END))
        addView(limitView, FrameLayout.LayoutParams(dp(44f), dp(44f), Gravity.TOP or Gravity.START))
    }

    // ---------- speed limit about to drop ----------
    private val nextLimit = SpeedLimitView(context)
    private val nextLimitDistance = TextView(context).apply {
        setTextColor(Color.WHITE); textSize = 20f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1
        setPadding(dp(9f), 0, 0, 0)
    }
    private val changeBg = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(0xF0161B22.toInt()) }
    private val changeCard = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = changeBg
        setPadding(dp(9f), dp(7f), dp(14f), dp(7f))
        visibility = View.GONE
        pivotX = 0f; pivotY = 0f
        addView(nextLimit, LinearLayout.LayoutParams(dp(42f), dp(42f)))
        addView(nextLimitDistance)
    }
    /** Red frame that fades in and out while you're faster than the limit coming up. */
    private val changePulse = android.animation.ValueAnimator.ofInt(255, 70).apply {
        duration = 600; repeatCount = android.animation.ValueAnimator.INFINITE; repeatMode = android.animation.ValueAnimator.REVERSE
        addUpdateListener { changeBg.setStroke(dp(3f), Color.argb(it.animatedValue as Int, 0xE5, 0x39, 0x35)) }
    }
    private var changeTooFast: Boolean? = null

    // ---------- zoom buttons ----------
    private fun zoomButton(label: String) = TextView(context).apply {
        text = label; textSize = 26f; setTextColor(Color.WHITE)
        gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(0xF0161B22.toInt()); setStroke(dp(1.5f), 0x55FFFFFF)
        }
        elevation = dp(8f).toFloat()
    }
    // ---------- traffic ahead ----------
    private val sideBar = TrafficAheadView(context, TrafficAheadView.Mode.SIDE)
    private val topCard = TrafficAheadView(context, TrafficAheadView.Mode.TOP)

    private val zoomColumn = LinearLayout(context)
    val zoomIn = zoomButton("+")
    val zoomOut = zoomButton("−")

    // ---------- incident info card ----------
    private val infoTitle = TextView(context).apply {
        setTextColor(Color.WHITE); textSize = 17f; typeface = Typeface.DEFAULT_BOLD
    }
    private val infoText = TextView(context).apply { setTextColor(0xFFDDDDDD.toInt()); textSize = 14f }
    private val infoIcon = ImageView(context)
    private val info = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(18f).toFloat(); setColor(0xF0161B22.toInt()) }
        setPadding(dp(14f), dp(12f), dp(18f), dp(12f))
        elevation = dp(10f).toFloat()
        visibility = View.GONE
        addView(infoIcon, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), 0, 0, 0)
            addView(infoTitle); addView(infoText)
        })
        setOnClickListener { visibility = View.GONE }
    }
    private val hideInfo = Runnable { info.visibility = View.GONE }

    init {
        root.addView(roadName, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(bubble, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            if (car) Gravity.TOP or Gravity.START else Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = bubbleTop; if (car) leftMargin = dp(10f) })
        // Placed just above the arrow, on the left (see placeSpeed); bottom-left until the arrow is known.
        root.addView(speedPanel, FrameLayout.LayoutParams(dp(110f), dp(110f), Gravity.BOTTOM or Gravity.START)
            .apply { leftMargin = dp(10f); bottomMargin = if (car) dp(6f) else dp(150f) })
        root.addView(changeCard, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        if (showZoomButtons) root.addView(zoomColumn.apply {
            orientation = LinearLayout.VERTICAL
            addView(zoomIn, LinearLayout.LayoutParams(dp(50f), dp(50f)))
            addView(zoomOut, LinearLayout.LayoutParams(dp(50f), dp(50f)).apply { topMargin = dp(12f) })
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(12f) })
        root.addView(sideBar, if (car)
            FrameLayout.LayoutParams(dp(170f), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END or Gravity.TOP)
                .apply { topMargin = dp(8f); bottomMargin = dp(8f); rightMargin = dp(2f) }
        else FrameLayout.LayoutParams(dp(170f), dp(380f), Gravity.END or Gravity.TOP)
            .apply { topMargin = dp(110f); rightMargin = dp(2f) })
        root.addView(topCard, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(82f), Gravity.TOP)
            .apply { topMargin = if (car) dp(8f) else dp(46f); leftMargin = dp(12f); rightMargin = if (car) dp(12f) else dp(70f) })
        sideBar.visibility = View.GONE; topCard.visibility = View.GONE
        root.addView(info, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP
        ).apply { topMargin = dp(150f); leftMargin = dp(16f); rightMargin = dp(16f) })
        if (car) {
            // Car: always the whole name, no "…"; a very long name goes on a second line.
            roadName.ellipsize = null; roadName.maxLines = 3
        }
        roadName.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placePivots(); placeRoadName() }
        speedPanel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placePivots(); placeCarSpeed() }
        bubble.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placePivots() }
        changeCard.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeChangeCard() }
        setSpeed(null, null)
    }

    /** [mode]: "side", "top" or "off". Moves the zoom buttons and alert bubble out of its way. */
    fun setTrafficAhead(a: TrafficOnRoads.Ahead?, mode: String) {
        sideBar.set(if (mode == "side") a else null)
        topCard.set(if (mode == "top") a else null)
        (zoomColumn.layoutParams as? FrameLayout.LayoutParams)?.let {
            val want = if (sideBar.visibility == View.VISIBLE) dp(36f) else dp(12f)
            if (it.rightMargin != want) { it.rightMargin = want; zoomColumn.layoutParams = it }
        }
        (bubble.layoutParams as? FrameLayout.LayoutParams)?.let {
            val want = if (topCard.visibility == View.VISIBLE) bubbleTop + dp(90f) else bubbleTop
            if (it.topMargin != want) { it.topMargin = want; bubble.layoutParams = it }
        }
    }

    fun showAlert(alert: Alert?) {
        if (alert == null) { bubble.visibility = View.GONE; return }
        bubbleIcon.setImageBitmap(icons[alert.kind])
        bubbleTitle.text = alert.kind.label
        bubbleDistance.text = formatDistance(alert.distanceM)
        bubbleBg.setStroke(dp(3f), alert.kind.color)
        bubble.visibility = View.VISIBLE
    }

    /** [kmh] null = no GPS yet, [limit] null = road has no maxspeed in OSM. */
    fun setSpeed(kmh: Int?, limit: Int?) {
        gauge.set(kmh, limit)
        limitView.limit = limit
        limitView.visibility = if (limit == null) View.INVISIBLE else View.VISIBLE
    }

    /** Card beside the gauge: the limit drops to [limit] in [distanceM]; [tooFast]: you're over it now. Null = no card. */
    fun showLimitDrop(limit: Int?, distanceM: Double = 0.0, tooFast: Boolean = false) {
        if (limit == null) {
            if (changeCard.visibility != View.GONE) { changeCard.visibility = View.GONE; changePulse.cancel(); changeTooFast = null }
            return
        }
        if (nextLimit.limit != limit) nextLimit.limit = limit
        nextLimitDistance.text = formatDistance(distanceM)
        if (changeTooFast != tooFast) {
            changeTooFast = tooFast
            changePulse.cancel()
            if (!tooFast) changeBg.setStroke(dp(1f), 0x55FFFFFF)
            else { changeBg.setStroke(dp(3f), SpeedGaugeView.RED); if (android.animation.ValueAnimator.areAnimatorsEnabled()) changePulse.start() }
        }
        // Shown by placeChangeCard() once it has its size, so it never flashes in the corner.
        if (changeCard.visibility == View.GONE) changeCard.visibility = View.INVISIBLE
        placeChangeCard()
    }

    /** The limit just changed: the sign on the gauge grows for a moment (from its corner, so it stays on the panel). */
    fun limitChanged() {
        limitView.animate().cancel()
        limitView.pivotX = 0f; limitView.pivotY = 0f
        limitView.animate().scaleX(1.45f).scaleY(1.45f).setStartDelay(0).setDuration(250).withEndAction {
            limitView.animate().scaleX(1f).scaleY(1f).setStartDelay(1800).setDuration(300).start()
        }.start()
    }

    /** Right of the gauge; above it where that would cover the marker or the road name (phone, split screen). */
    private fun placeChangeCard() {
        if (changeCard.visibility == View.GONE || changeCard.width == 0 || speedPanel.height == 0) return
        val s = speedPanel.scaleX
        changeCard.scaleX = s; changeCard.scaleY = s
        val w = changeCard.width * s; val h = changeCard.height * s
        val left = speedPanel.x
        val bottom = speedPanel.y + speedPanel.height       // the panel grows up from its bottom-left corner
        val x = left + speedPanel.width * s + dp(6f)
        val y = bottom - dp(46f) * s - h / 2                 // level with the middle of the gauge
        val name = RectF(roadName.x + roadName.width * (1 - roadName.scaleX) / 2, roadName.y,
            roadName.x + roadName.width * (1 + roadName.scaleX) / 2, roadName.y + roadName.height * roadName.scaleX)
        val beside = (arrowX < 0 || x + w < arrowX - arrowHalfPx - dp(8f)) &&
            !(roadName.visibility == View.VISIBLE && RectF.intersects(name, RectF(x, y, x + w + dp(6f), y + h)))
        changeCard.x = if (beside) x else left
        changeCard.y = if (beside) y else (bottom - speedPanel.height * s - dp(6f) - h).coerceAtLeast(root.paddingTop + dp(4f).toFloat())
        changeCard.visibility = View.VISIBLE
    }

    /** How high the marker is on screen, or null until it's known. */
    val markerY: Float? get() = arrowY.takeIf { it >= 0 }

    /** Name of the road under the arrow; hidden when unknown. */
    fun setRoadName(name: String?) {
        if (name.isNullOrBlank()) { roadName.visibility = View.GONE; placeCarSpeed(); return }
        if (roadName.text != name) roadName.text = name
        roadName.visibility = View.VISIBLE
        placeRoadName()
    }

    /** Where the blue arrow is on screen (pixels); the name pill sits just below it. */
    fun setArrowPosition(x: Float, y: Float, arrowHalfPx: Float = dp(16f).toFloat()) {
        arrowX = x; arrowY = y; this.arrowHalfPx = arrowHalfPx
        placeRoadName()
        placeSpeed()
        placeChangeCard()
    }

    /** Speed gauge on the left, its bottom a little above the arrow, so it never covers the road name. */
    private fun placeSpeed() {
        if (arrowY < 0 || car) return      // car: stays bottom-left
        val lp = speedPanel.layoutParams as FrameLayout.LayoutParams
        if (lp.gravity != (Gravity.TOP or Gravity.START)) {
            lp.gravity = Gravity.TOP or Gravity.START; lp.bottomMargin = 0
            speedPanel.layoutParams = lp
        }
        speedPanel.y = (arrowY - dp(110f) - dp(28f)).coerceAtLeast(if (car) dp(8f).toFloat() else dp(110f).toFloat())
    }

    private fun placeRoadName() {
        if (arrowX < 0 || roadName.width == 0) return
        val r = roadName.scaleX
        var x = arrowX - roadName.width / 2f
        // fixed gap under the arrow's bottom edge, moved by Settings > Sizes > Road name height
        var y = arrowY + arrowHalfPx + dp(ROAD_NAME_GAP_DP)
        val move = dp(nameMoveDp.toFloat())
        if (car && root.width > 0) {
            // The part of the car screen we can use (root's padding = Android Auto's own buttons and cards).
            val edge = dp(NAME_EDGE_DP).toFloat()
            val minX = root.paddingLeft + edge; val maxX = root.width - root.paddingRight - edge
            val maxY = root.height - root.paddingBottom - edge
            // As wide as the screen allows, so the whole name fits.
            val maxW = ((maxX - minX) / r).toInt()
            if (roadName.maxWidth != maxW) roadName.maxWidth = maxW
            // Keep the whole pill on the screen (small split screen: the arrow sits low).
            val visW = roadName.width * r; val visH = roadName.height * r
            // Moved from where it really is, so a move up always shows, also when the screen's edge holds it.
            y = (y.coerceAtMost(maxY - visH) - move).coerceAtMost(maxY - visH)
            val left = arrowX - visW / 2     // the pill scales from its centre
            if (left < minX) x += minX - left
            else if (left + visW > maxX) x -= left + visW - maxX
        } else y -= move
        roadName.x = x
        roadName.y = y
        placeCarSpeed()
    }

    /** Car: the speed circle stays bottom-left, but moves up above the road name when they would touch. */
    private fun placeCarSpeed() {
        if (!car || speedPanel.height == 0) return
        val s = speedPanel.scaleX
        val left = speedPanel.left.toFloat(); val right = left + speedPanel.width * s
        val bottom = speedPanel.bottom.toFloat()            // grows up from its bottom-left corner
        val top = bottom - speedPanel.height * s
        var lift = 0f
        if (roadName.visibility == View.VISIBLE && roadName.width > 0) {
            val r = roadName.scaleX
            val nl = roadName.x + roadName.width * (1 - r) / 2; val nr = nl + roadName.width * r
            val nt = roadName.y; val nb = nt + roadName.height * r
            if (nr > left && nl < right && nb > top && nt < bottom) lift = bottom - (nt - dp(6f))
        }
        lift = lift.coerceAtMost(top - root.paddingTop - dp(8f)).coerceAtLeast(0f)   // never off the top
        if (speedPanel.translationY != -lift) speedPanel.translationY = -lift
    }

    /**
     * Settings > Sizes, in %. The alert card grows from its corner (car: top-left, phone: top
     * centre); the road name from its top centre, so its gap under the arrow stays the same.
     */
    fun setSizes(alertPct: Int, roadNamePct: Int, roadNameMoveDp: Int = 0, speedPct: Int = 100) {
        val a = alertPct / 100f; val r = roadNamePct / 100f; val sp = speedPct / 100f
        bubble.scaleX = a; bubble.scaleY = a
        roadName.scaleX = r; roadName.scaleY = r
        speedPanel.scaleX = sp; speedPanel.scaleY = sp
        nameMoveDp = roadNameMoveDp
        placePivots()
        placeRoadName()
        placeCarSpeed()
        placeChangeCard()
    }

    private fun placePivots() {
        bubble.pivotX = if (car) 0f else bubble.width / 2f; bubble.pivotY = 0f
        roadName.pivotX = roadName.width / 2f; roadName.pivotY = 0f
        speedPanel.pivotX = 0f; speedPanel.pivotY = speedPanel.height.toFloat()   // grows from its bottom-left
    }

    /** Car: where the traffic card is now (the side bar's callout, or the top card), in root pixels; null when none shows. */
    fun trafficCard(): android.graphics.Rect? {
        for (v in listOf(sideBar, topCard)) {
            if (v.visibility != View.VISIBLE || v.card.isEmpty) continue
            val c = v.card
            return android.graphics.Rect((v.left + c.left).toInt(), (v.top + c.top).toInt(), (v.left + c.right).toInt(), (v.top + c.bottom).toInt())
        }
        return null
    }

    /** Called when the traffic card moved, appeared or went away. */
    fun onTrafficCardMoved(f: () -> Unit) { sideBar.onCardMoved = f; topCard.onCardMoved = f }

    /** Screen areas the street signs must not cover: arrow + road name, alert card, gauge, side bar. */

    fun busyRects(): List<RectF> {
        val out = ArrayList<RectF>()
        if (arrowX >= 0) out.add(RectF(arrowX - arrowHalfPx * 1.6f, arrowY - arrowHalfPx * 1.6f,
            arrowX + arrowHalfPx * 1.6f, arrowY + arrowHalfPx + dp(ROAD_NAME_GAP_DP) + dp(40f)))
        for (v in listOf(roadName, bubble, speedPanel, changeCard, sideBar, topCard, info))
            if (v.visibility == View.VISIBLE && v.width > 0) {
                val hit = android.graphics.Rect().also { v.getHitRect(it) }   // includes the size scaling
                out.add(RectF(hit.left - dp(6f).toFloat(), hit.top - dp(6f).toFloat(), hit.right + dp(6f).toFloat(), hit.bottom + dp(6f).toFloat()))
            }
        return out
    }

    fun showInfo(kind: HazardKind, title: String, text: String) {
        infoIcon.setImageBitmap(icons[kind])
        infoTitle.text = title
        infoText.text = text
        info.visibility = View.VISIBLE
        info.removeCallbacks(hideInfo)
        info.postDelayed(hideInfo, 8000)
    }


    private fun formatDistance(m: Double) = when {
        m >= 1000 -> String.format("%.1f km", m / 1000)
        m >= 100 -> "${(m / 10).roundToInt() * 10} m"
        else -> "${(m / 5).roundToInt() * 5} m"
    }
}

/**
 * Round white speed gauge with a coloured arc:
 * blue = under the limit, yellow = within 10 km/h of the limit, red = over the limit.
 */
class SpeedGaugeView(context: Context) : View(context) {
    private var kmh: Int? = null
    private var limit: Int? = null

    private val face = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE3E6EA.toInt(); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF111111.toInt(); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }
    private val unit = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF666666.toInt(); textAlign = Paint.Align.CENTER }
    private val box = RectF()
    /** Thin grey edge instead of a shadow, so the white circle shows on light map looks too. */
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000; style = Paint.Style.STROKE }

    // No elevation shadow: inside the small speed panel it was drawn as a square that hid the roads.
    init {
        outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
    }

    fun set(kmh: Int?, limit: Int?) {
        if (kmh == this.kmh && limit == this.limit) return
        this.kmh = kmh; this.limit = limit
        invalidate()
    }

    fun colorFor(kmh: Int, limit: Int?): Int = when {
        limit == null -> BLUE
        kmh > limit -> RED
        kmh >= limit - 10 -> YELLOW
        else -> BLUE
    }

    override fun onDraw(canvas: Canvas) {
        val s = width.coerceAtMost(height).toFloat()
        val stroke = s * 0.085f
        canvas.drawCircle(s / 2, s / 2, s / 2, face)
        edge.strokeWidth = s * 0.015f
        canvas.drawCircle(s / 2, s / 2, s / 2 - edge.strokeWidth / 2, edge)
        box.set(stroke, stroke, s - stroke, s - stroke)
        track.strokeWidth = stroke
        canvas.drawArc(box, 135f, 270f, false, track)
        val v = kmh ?: 0
        val scale = (limit ?: 140).coerceAtLeast(30)
        val sweep = (v.toFloat() / scale).coerceIn(0.02f, 1f) * 270f
        arc.color = colorFor(v, limit)
        arc.strokeWidth = stroke
        canvas.drawArc(box, 135f, sweep, false, arc)
        number.textSize = if ((kmh ?: 0) >= 100) s * 0.30f else s * 0.36f
        val lim = limit
        number.color = if (lim != null && v > lim) RED else 0xFF111111.toInt()
        canvas.drawText(kmh?.toString() ?: "–", s / 2, s / 2 + number.textSize * 0.30f, number)
        unit.textSize = s * 0.12f
        canvas.drawText("km/h", s / 2, s * 0.80f, unit)
    }

    companion object {
        const val BLUE = 0xFF1E88E5.toInt()
        const val YELLOW = 0xFFF5B700.toInt()
        const val RED = 0xFFE53935.toInt()
    }
}

/** White circle with red ring and the limit number, like a real speed-limit sign. */
class SpeedLimitView(context: Context) : View(context) {
    var limit: Int? = null
        set(v) { field = v; invalidate() }

    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD62828.toInt(); style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }

    // No elevation shadow: inside the small speed panel it was drawn as a square that hid the roads.
    init { outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) } }

    override fun onDraw(canvas: Canvas) {
        val s = width.coerceAtMost(height).toFloat()
        val r = s / 2
        red.strokeWidth = s * 0.12f
        canvas.drawCircle(r, r, r - 1, white)
        canvas.drawCircle(r, r, r - red.strokeWidth / 2 - 1, red)
        val value = limit?.toString() ?: return
        text.textSize = if (value.length >= 3) s * 0.32f else s * 0.40f
        canvas.drawText(value, r, r + text.textSize * 0.36f, text)
    }
}
