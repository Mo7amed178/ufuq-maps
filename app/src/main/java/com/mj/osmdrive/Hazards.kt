package com.mj.osmdrive

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import org.maplibre.geojson.Feature
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Every kind of thing on the road the app shows an icon for.
 * [rangeM] is how far ahead the alert starts (0 = icon only, no alert).
 * The same order is used in drive_style.json to pick the icon.
 */
enum class HazardKind(val image: String, val label: String, val color: Int, val rangeM: Double) {
    BUMP("hz-bump", "Speed bump", 0xFFFF9F1A.toInt(), 300.0),
    CAMERA("hz-camera", "Speed camera", 0xFFB46BE0.toInt(), 600.0),
    PHONE_CAMERA("hz-phonecam", "Phone and belt camera", 0xFF4DABF7.toInt(), 600.0),
    RED_LIGHT("hz-redlight", "Red light camera", 0xFFFF5C9A.toInt(), 300.0),
    SIGNALS("hz-signals", "Traffic signals", 0xFFE74C3C.toInt(), 300.0),
    STOP("hz-stop", "Stop sign", 0xFFE74C3C.toInt(), 250.0),
    GIVE_WAY("hz-giveway", "Give way", 0xFFF1C40F.toInt(), 200.0),
    CROSSING("hz-crossing", "Pedestrian crossing", 0xFFF1C40F.toInt(), 150.0),
    BARRIER("hz-barrier", "Gate / barrier", 0xFFFF7A1A.toInt(), 200.0),
    SIGN("hz-sign", "Traffic sign", 0xFFBDC3C7.toInt(), 0.0),

    // Live incidents from TomTom (not from OSM)
    ACCIDENT("hz-accident", "Accident", 0xFFFF3B30.toInt(), 800.0),
    ROADWORKS("hz-roadworks", "Roadworks", 0xFFFF9500.toInt(), 500.0),
    CLOSURE("hz-closure", "Road closed", 0xFFFF3B30.toInt(), 800.0),
    INCIDENT("hz-incident", "Hazard on road", 0xFFFFCC00.toInt(), 500.0),

    // Places from TomTom's search: on the map only, never an alert
    FUEL("hz-fuel", "Fuel station", 0xFF1E88E5.toInt(), 0.0);

    val isIncident get() = this == ACCIDENT || this == ROADWORKS || this == CLOSURE || this == INCIDENT
    val isPlace get() = this == FUEL

    val colorHex: String get() = String.format("#%06X", color and 0xFFFFFF)

    companion object {
        fun of(f: Feature): HazardKind {
            fun str(key: String) = f.properties()?.get(key)?.takeIf { !it.isJsonNull }?.asString
            val highway = str("highway")
            val enforcement = str("enforcement") ?: ""
            return when {
                // Camera for phone use / seat belts: enforcement=mobile_phone;seatbelt (either is enough).
                "mobile_phone" in enforcement || "seatbelt" in enforcement -> PHONE_CAMERA
                str("traffic_calming") != null -> BUMP
                highway == "speed_camera" -> CAMERA
                // Red light camera: enforcement=traffic_signals (one that also catches speed is a speed camera above).
                "traffic_signals" in enforcement -> RED_LIGHT
                highway == "traffic_signals" -> SIGNALS
                highway == "stop" -> STOP
                highway == "give_way" -> GIVE_WAY
                highway == "crossing" -> CROSSING
                str("barrier") != null -> BARRIER
                else -> SIGN
            }
        }
    }
}

/**
 * Design A: a dark round badge with a ring and symbol in the kind's colour.
 * [pin] adds a tail under it, for the map (the tail's tip sits on the sign's spot);
 * [draw] is the badge alone, for the alert bubble and Settings.
 */
object HazardIcons {

    private const val BADGE_BG = 0xFF26282E.toInt()

    fun draw(kind: HazardKind, size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        badge(Canvas(bmp), size.toFloat(), kind)
        return bmp
    }

    /** Badge with a tail; the bitmap is taller than wide and its bottom middle is the spot. */
    fun pin(kind: HazardKind, size: Int): Bitmap {
        val s = size.toFloat()
        val bmp = Bitmap.createBitmap(size, (s * 1.28f).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val tail = Path().apply {
            moveTo(s * 0.34f, s * 0.82f); lineTo(s * 0.66f, s * 0.82f); lineTo(s * 0.5f, s * 1.26f); close()
        }
        c.drawPath(tail, shadow(fill(kind.color), s))
        badge(c, s, kind)
        return bmp
    }

    private fun badge(c: Canvas, s: Float, kind: HazardKind) {
        val col = kind.color
        c.drawCircle(s / 2, s / 2, s * 0.42f, shadow(fill(BADGE_BG), s))
        c.drawCircle(s / 2, s / 2, s * 0.42f, stroke(col, s * 0.08f))
        glyph(c, s * 0.23f, s * 0.23f, s * 0.54f, kind, col)
    }

    /** The symbol inside the badge, drawn in a [g]-sized box at ([x0], [y0]). */
    private fun glyph(c: Canvas, x0: Float, y0: Float, g: Float, kind: HazardKind, col: Int) {
        fun x(f: Float) = x0 + f * g
        fun y(f: Float) = y0 + f * g
        val line = stroke(col, g * 0.11f)
        when (kind) {
            HazardKind.BUMP -> {
                c.drawPath(Path().apply {
                    moveTo(x(0f), y(0.78f)); lineTo(x(0.18f), y(0.78f))
                    cubicTo(x(0.30f), y(0.22f), x(0.70f), y(0.22f), x(0.82f), y(0.78f))
                    lineTo(x(1f), y(0.78f)); lineTo(x(1f), y(0.9f)); lineTo(x(0f), y(0.9f)); close()
                }, fill(col))
            }
            HazardKind.CAMERA -> {
                c.drawRoundRect(RectF(x(0f), y(0.28f), x(1f), y(0.88f)), g * 0.1f, g * 0.1f, fill(col))
                c.drawRect(x(0.32f), y(0.14f), x(0.66f), y(0.30f), fill(col))
                c.drawCircle(x(0.5f), y(0.58f), g * 0.2f, fill(BADGE_BG))
                c.drawCircle(x(0.5f), y(0.58f), g * 0.1f, fill(col))
            }
            HazardKind.PHONE_CAMERA -> {
                // phone (left) and belted driver (right), as in design B
                c.drawRoundRect(RectF(x(0f), y(0.08f), x(0.38f), y(0.92f)), g * 0.08f, g * 0.08f, fill(col))
                c.drawRect(x(0.07f), y(0.2f), x(0.31f), y(0.74f), fill(BADGE_BG))
                c.drawCircle(x(0.76f), y(0.24f), g * 0.13f, fill(col))
                c.drawPath(Path().apply {
                    moveTo(x(0.52f), y(0.92f)); quadTo(x(0.52f), y(0.42f), x(0.76f), y(0.42f))
                    quadTo(x(1f), y(0.42f), x(1f), y(0.92f)); close()
                }, fill(col))
                c.drawLine(x(0.58f), y(0.5f), x(0.95f), y(0.86f), stroke(BADGE_BG, g * 0.08f))
            }
            HazardKind.RED_LIGHT -> {
                // signals with only red lit (left) and a camera (right)
                val box = RectF(x(-0.06f), y(0.07f), x(0.26f), y(0.93f))
                c.drawRoundRect(box, g * 0.09f, g * 0.09f, fill(0xFF0E0F12.toInt()))
                c.drawRoundRect(box, g * 0.09f, g * 0.09f, stroke(col, g * 0.05f))
                c.drawCircle(x(0.1f), y(0.24f), g * 0.1f, fill(0xFFFF3B30.toInt()))
                c.drawCircle(x(0.1f), y(0.5f), g * 0.08f, fill(0xFF5A5D66.toInt()))
                c.drawCircle(x(0.1f), y(0.76f), g * 0.08f, fill(0xFF5A5D66.toInt()))
                c.drawRoundRect(RectF(x(0.35f), y(0.31f), x(1.07f), y(0.81f)), g * 0.07f, g * 0.07f, fill(col))
                c.drawRect(x(0.56f), y(0.19f), x(0.83f), y(0.35f), fill(col))
                c.drawCircle(x(0.71f), y(0.56f), g * 0.17f, fill(BADGE_BG))
                c.drawCircle(x(0.71f), y(0.56f), g * 0.08f, fill(col))
            }
            HazardKind.SIGNALS -> {
                c.drawRoundRect(RectF(x(0.27f), y(0f), x(0.73f), y(1f)), g * 0.14f, g * 0.14f, fill(0xFF15161A.toInt()))
                c.drawRoundRect(RectF(x(0.27f), y(0f), x(0.73f), y(1f)), g * 0.14f, g * 0.14f, stroke(col, g * 0.06f))
                listOf(0.2f to 0xFFFF3B30.toInt(), 0.5f to 0xFFFFCC00.toInt(), 0.8f to 0xFF34C759.toInt()).forEach { (fy, dot) ->
                    c.drawCircle(x(0.5f), y(fy), g * 0.12f, fill(dot))
                }
            }
            HazardKind.STOP -> {
                c.drawPath(octagon(x(0.5f), y(0.5f), g * 0.56f), fill(col))
                val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE; textSize = g * 0.34f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
                }
                c.drawText("STOP", x(0.5f), y(0.5f) + g * 0.12f, text)
            }
            HazardKind.GIVE_WAY -> {
                c.drawPath(Path().apply { moveTo(x(0.02f), y(0.1f)); lineTo(x(0.98f), y(0.1f)); lineTo(x(0.5f), y(0.95f)); close() }, line)
            }
            HazardKind.CROSSING -> {
                c.drawCircle(x(0.56f), y(0.1f), g * 0.1f, fill(col))
                c.drawLine(x(0.53f), y(0.26f), x(0.47f), y(0.56f), line)   // body
                c.drawLine(x(0.47f), y(0.56f), x(0.28f), y(0.9f), line)    // back leg
                c.drawLine(x(0.47f), y(0.56f), x(0.70f), y(0.9f), line)    // front leg
                c.drawLine(x(0.51f), y(0.34f), x(0.26f), y(0.46f), line)   // arm
                c.drawLine(x(0.51f), y(0.34f), x(0.76f), y(0.44f), line)   // arm
            }
            HazardKind.BARRIER -> {
                val bar = RectF(x(0f), y(0.34f), x(1f), y(0.66f))
                c.save(); c.clipRect(bar)
                c.drawRect(bar, fill(Color.WHITE))
                for (i in -2 until 6) {
                    val bx = x(i * 0.25f)
                    c.drawPath(Path().apply {
                        moveTo(bx, bar.bottom); lineTo(bx + g * 0.12f, bar.bottom)
                        lineTo(bx + g * 0.25f, bar.top); lineTo(bx + g * 0.13f, bar.top); close()
                    }, fill(col))
                }
                c.restore()
            }
            HazardKind.ACCIDENT -> {
                c.save(); c.rotate(-18f, x(0.5f), y(0.5f))
                c.drawRoundRect(RectF(x(0f), y(0.42f), x(1f), y(0.74f)), g * 0.08f, g * 0.08f, fill(col))
                c.drawRoundRect(RectF(x(0.2f), y(0.2f), x(0.76f), y(0.48f)), g * 0.1f, g * 0.1f, fill(col))
                c.drawCircle(x(0.22f), y(0.78f), g * 0.11f, fill(BADGE_BG)); c.drawCircle(x(0.22f), y(0.78f), g * 0.07f, fill(col))
                c.drawCircle(x(0.78f), y(0.78f), g * 0.11f, fill(BADGE_BG)); c.drawCircle(x(0.78f), y(0.78f), g * 0.07f, fill(col))
                c.restore()
            }
            HazardKind.ROADWORKS -> {
                c.drawCircle(x(0.4f), y(0.1f), g * 0.1f, fill(col))
                c.drawLine(x(0.38f), y(0.26f), x(0.3f), y(0.58f), line)    // body
                c.drawLine(x(0.3f), y(0.58f), x(0.14f), y(0.92f), line)    // leg
                c.drawLine(x(0.3f), y(0.58f), x(0.46f), y(0.92f), line)    // leg
                c.drawLine(x(0.36f), y(0.36f), x(0.64f), y(0.5f), line)    // arm
                c.drawLine(x(0.58f), y(0.22f), x(0.8f), y(0.78f), line)    // shovel handle
                c.drawPath(Path().apply { moveTo(x(0.68f), y(0.78f)); lineTo(x(0.98f), y(0.78f)); lineTo(x(0.86f), y(0.98f)); close() }, fill(col))
            }
            HazardKind.CLOSURE -> {
                c.drawCircle(x(0.5f), y(0.5f), g * 0.5f, fill(col))
                c.drawRoundRect(RectF(x(0.18f), y(0.4f), x(0.82f), y(0.6f)), g * 0.04f, g * 0.04f, fill(Color.WHITE))
            }
            HazardKind.FUEL -> {
                // pump body with a window, nozzle hose on the right
                c.drawRoundRect(RectF(x(0.12f), y(0.08f), x(0.62f), y(0.95f)), g * 0.08f, g * 0.08f, fill(col))
                c.drawRoundRect(RectF(x(0.22f), y(0.2f), x(0.52f), y(0.42f)), g * 0.04f, g * 0.04f, fill(BADGE_BG))
                val hose = stroke(col, g * 0.09f)
                c.drawPath(Path().apply {
                    moveTo(x(0.62f), y(0.48f)); lineTo(x(0.78f), y(0.48f)); lineTo(x(0.78f), y(0.8f))
                    quadTo(x(0.78f), y(0.9f), x(0.88f), y(0.9f)); quadTo(x(0.96f), y(0.9f), x(0.96f), y(0.8f))
                    lineTo(x(0.96f), y(0.3f)); lineTo(x(0.82f), y(0.14f))
                }, hose)
            }
            HazardKind.INCIDENT, HazardKind.SIGN -> {
                c.drawRoundRect(RectF(x(0.41f), y(0.04f), x(0.59f), y(0.66f)), g * 0.08f, g * 0.08f, fill(col))
                c.drawCircle(x(0.5f), y(0.86f), g * 0.1f, fill(col))
            }
        }
    }

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
    private fun stroke(color: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = w
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private fun shadow(p: Paint, s: Float) = p.apply { setShadowLayer(s * 0.05f, 0f, s * 0.02f, 0x99000000.toInt()) }

    private fun octagon(cx: Float, cy: Float, r: Float) = Path().apply {
        for (i in 0 until 8) {
            val a = (PI / 8 + i * PI / 4).toFloat()
            val x = cx + r * cos(a); val y = cy + r * sin(a)
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
}
