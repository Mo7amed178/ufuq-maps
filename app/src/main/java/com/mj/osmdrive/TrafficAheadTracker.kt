package com.mj.osmdrive

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Keeps the traffic-ahead bar steady: the stretch is measured once when you enter the traffic,
 * its colours stay fixed, and only your arrow moves along it by the distance you actually drive.
 * A new stretch is measured when this one ends, or when you leave the road / the traffic clears.
 */
class TrafficAheadTracker {
    private var snap: TrafficOnRoads.Ahead? = null
    private var startOdo = 0.0
    private var misses = 0

    /**
     * [odometerM]: total distance driven so far. [measure]: measures the traffic ahead now
     * (minM = how long it must be to count). Returns what to show, or null.
     */
    fun update(odometerM: Double, measure: (minM: Double) -> TrafficOnRoads.Ahead?): TrafficOnRoads.Ahead? {
        val s = snap
        if (s == null) {
            val fresh = measure(1000.0) ?: return null
            snap = fresh; startOdo = odometerM; misses = 0
            return fresh
        }
        val progress = odometerM - startOdo
        if (progress >= s.congestedM - 20) { snap = null; return update(odometerM, measure) }   // reached the end
        // Still on a road with traffic? (left the highway or the jam cleared -> stop showing)
        if (measure(0.0) == null) misses++ else misses = 0
        if (misses >= 3 && s.congestedM - progress > 300) { snap = null; return null }
        return at(s, progress)
    }

    fun reset() { snap = null }

    /** The frozen stretch with your arrow at [progress]: current colour and time left from there. */
    private fun at(s: TrafficOnRoads.Ahead, progress: Double): TrafficOnRoads.Ahead {
        var pos = 0.0; var cls = s.currentCls; var hoursLeft = 0.0; var found = false
        for (r in s.runs) {
            val end = pos + r.lengthM
            if (r.cls != "free" || end <= s.congestedM + 1) {
                val left = (end - max(pos, progress)).coerceAtLeast(0.0)
                if (r.lengthM > 0 && pos < s.congestedM) hoursLeft += r.hours * min(1.0, left / r.lengthM)
            }
            if (!found && progress < end) { cls = r.cls; found = true }
            pos = end
        }
        if (cls == "free") cls = s.currentCls
        return s.copy(currentCls = cls, minutes = max(1, ceil(hoursLeft * 60).toInt()), progressM = progress)
    }
}
