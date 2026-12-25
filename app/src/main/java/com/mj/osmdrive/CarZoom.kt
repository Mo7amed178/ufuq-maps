package com.mj.osmdrive

/**
 * The car's zoom as set by hand (+ / − and pinch).
 * Zooming and then moving the map within [LOOK_MS] means you only wanted to look around:
 * [lookedAround] puts back the zoom you were driving with. Keep driving with it and it stays.
 */
class CarZoom(offset: Double, fixed: Double) {
    /** Auto zoom on: added to the speed-based zoom. */
    var offset = offset
        private set
    /** Auto zoom off: the zoom itself. */
    var fixed = fixed
        private set
    private var before: Pair<Double, Double>? = null
    private var lastHandMs = 0L

    fun byHand(delta: Double, autoZoom: Boolean, nowMs: Long) {
        if (before == null || nowMs - lastHandMs > LOOK_MS) before = offset to fixed
        lastHandMs = nowMs
        if (autoZoom) offset = (offset + delta).coerceIn(-4.0, 4.0)
        else fixed = (fixed + delta).coerceIn(12.0, 19.5)
    }

    /** The map was moved away. True when the zoom went back to what it was before. */
    fun lookedAround(nowMs: Long): Boolean {
        val b = before ?: return false
        before = null
        if (nowMs - lastHandMs > LOOK_MS) return false
        offset = b.first; fixed = b.second
        return true
    }

    /** Values from Settings: when they differ (reset, import, another screen), they win. */
    fun take(savedOffset: Float, savedFixed: Float) {
        if (savedOffset == offset.toFloat() && savedFixed == fixed.toFloat()) return
        offset = savedOffset.toDouble(); fixed = savedFixed.toDouble()
        before = null
    }

    companion object { const val LOOK_MS = 30_000L }
}
