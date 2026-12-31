package com.mj.osmdrive

/**
 * The small map drawn on the Settings cards for each map look: a highway, a main road, streets,
 * a dirt road and (when asked) traffic, in the look's own colours. Plain lines only, no Android.
 */
object LookPicture {
    const val W = 160f
    const val H = 100f

    /** [xy] = x1, y1, x2, y2, … in a [W] × [H] picture. [fill] = a filled shape instead of a line. */
    class Shape(val xy: FloatArray, val color: String, val width: Float = 0f, val dash: Boolean = false, val fill: Boolean = false)

    private class Road(val xy: FloatArray, val width: Float)

    /** A bent line from (x1, y1) to (x2, y2), pulled towards (cx, cy). */
    private fun bend(x1: Float, y1: Float, cx: Float, cy: Float, x2: Float, y2: Float) = FloatArray(2 * (STEPS + 1)) {
        val t = (it / 2) / STEPS.toFloat(); val u = 1 - t
        if (it % 2 == 0) u * u * x1 + 2 * u * t * cx + t * t * x2 else u * u * y1 + 2 * u * t * cy + t * t * y2
    }
    private const val STEPS = 40

    private val north = Road(bend(63f, 112f, 78f, 55f, 92f, -12f), 11f)
    private val south = Road(bend(48f, 112f, 63f, 55f, 77f, -12f), 11f)
    private val main = Road(bend(-10f, 70f, 80f, 66f, 170f, 40f), 8.5f)
    private val second = Road(bend(-10f, 24f, 70f, 26f, 170f, 8f), 7f)
    private val streets = listOf(
        Road(bend(20f, -10f, 21f, 50f, 25f, 110f), 5f), Road(bend(118f, -10f, 121f, 50f, 127f, 110f), 5f),
        Road(bend(-10f, 47f, 25f, 46f, 57f, 45f), 5f), Road(bend(92f, 40f, 130f, 34f, 170f, 26f), 5f))
    private val dirt = bend(84f, 104f, 104f, 78f, 170f, 78f)

    /** @param traffic null = none, false = a thin line in the middle of the road, true = the whole road. */
    fun shapes(t: MapTheme, traffic: Boolean?): List<Shape> {
        val out = ArrayList<Shape>()
        out += Shape(floatArrayOf(0f, 0f, W, 0f, W, H, 0f, H), t.bg, fill = true)
        out += Shape(floatArrayOf(129f, 41f, 152f, 35f, 154f, 46f, 130f, 53f), t.park, fill = true)
        out += Shape(floatArrayOf(0f, 82f, 9f, 84f, 14f, 91f, 15f, 100f, 0f, 100f), t.water, fill = true)
        out += Shape(dirt, t.dirt, 2.6f, dash = true)
        fun edge(r: Road, color: String) = Shape(r.xy, color, r.width + 1.8f)
        for (r in streets) out += edge(r, t.casingMinor)
        for (r in streets) out += Shape(r.xy, t.roadOther, r.width)
        for ((r, fill) in listOf(second to t.roadSecondary, main to t.roadPrimary, south to t.roadTop, north to t.roadTop)) {
            out += edge(r, t.casingMain); out += Shape(r.xy, fill, r.width)
        }
        if (traffic != null) for ((r, parts) in listOf(
            main to listOf(Triple(4, 12, MapTheme.HEAVY), Triple(12, 17, MapTheme.SLOW)),
            north to listOf(Triple(9, 17, MapTheme.SLOW), Triple(17, 25, MapTheme.HEAVY), Triple(25, 33, MapTheme.JAM)))) {
            fun piece(from: Int, to: Int) = r.xy.copyOfRange(from * 2, to * 2 + 2)
            val w = if (traffic) r.width else r.width * 0.55f
            if (!traffic) out += Shape(piece(parts.first().first, parts.last().second), "#73000000", w + 1.4f)
            for ((from, to, color) in parts) out += Shape(piece(from, to), color, w)
        }
        return out
    }
}
