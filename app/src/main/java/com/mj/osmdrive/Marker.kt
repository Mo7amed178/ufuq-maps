package com.mj.osmdrive

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import java.nio.IntBuffer
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos

/** What shows where you are (Settings > Your marker). [ARROW] is the flat arrow the app always had. */
enum class MarkerShape(val label: String) {
    ARROW("Arrow"), SEDAN("Sedan"), SUV("SUV"), TRIANGLE("Triangle");

    /** Null for the flat arrow, which is a plain drawable. */
    val model get() = when (this) {
        ARROW -> null
        SEDAN -> MarkerModel.SEDAN
        SUV -> MarkerModel.SUV
        TRIANGLE -> MarkerModel.TRIANGLE
    }
    /** Size on the map at 100%: dp per metre of the model. */
    val dpPerMetre get() = if (this == TRIANGLE) 9.4f else 12.75f

    /** Outline that keeps the shape clear of a road in nearly its own colour (0 = none needed). */
    fun edge(color: MarkerColor, lightMap: Boolean) = when {
        lightMap && (this == TRIANGLE || color == MarkerColor.WHITE || color == MarkerColor.SILVER) -> 0xFF3A4654.toInt()
        !lightMap && this != TRIANGLE && (color == MarkerColor.GREY || color == MarkerColor.NAVY) -> 0xFFDDE3EA.toInt()
        else -> 0
    }

    companion object { fun of(name: String?) = entries.firstOrNull { it.name == name } ?: ARROW }
}

/** Colours for the 3D markers. No blue, orange or green: routes and traffic use those. */
enum class MarkerColor(val label: String, val rgb: Int) {
    TEAL("Teal", 0x2EC9DB), WHITE("White", 0xF4F6FA), SILVER("Silver", 0xAEB7C2),
    GREY("Dark grey", 0x3A414C), NAVY("Navy", 0x1F3A78), RED("Red", 0xD92D27);

    companion object { fun of(name: String?) = entries.firstOrNull { it.name == name } ?: TEAL }
}

fun MarkerModel.Picture.toBitmap(): Bitmap {
    // Android keeps bitmaps as RGBA bytes: swap red and blue.
    val px = IntArray(argb.size) { i -> val c = argb[i]; (c and 0xFF00FF00.toInt()) or (c shr 16 and 255) or (c and 255 shl 16) }
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(IntBuffer.wrap(px)) }
}

/**
 * Puts a 3D marker in place of the flat arrow on the map's own position layer.
 * While the map follows you the camera is always right behind the marker, so one picture does it.
 * Looking around the map, you see it from other sides: a new picture is drawn when the side changes.
 */
class MarkerLayer(private val style: Style, private val density: Float) {
    private data class Look(val shape: MarkerShape, val color: MarkerColor, val light: Boolean, val size: Float, val turn: Int, val tilt: Int)

    private val layer get() = if (style.isFullyLoaded) style.getLayerAs<SymbolLayer>(LAYER) else null
    private val arrowImage: Expression? = layer?.iconImage?.expression
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var wanted: Look? = null
    private var shown: Look? = null
    private var busy = false
    private var stopped = false
    private var count = 0

    /** [size]: 1 = normal. [turn]: camera direction minus the marker's direction. */
    fun show(shape: MarkerShape, color: MarkerColor, light: Boolean, size: Float, turn: Double, tilt: Double) {
        if (shape.model == null) {
            wanted = null
            if (shown != null) { shown = null; arrowImage?.let { layer?.setProperties(PropertyFactory.iconImage(it)) } }
            return
        }
        val look = Look(shape, color, light, size, step(((turn % 360) + 540) % 360 - 180, 4), step(tilt, 3))
        if (look == wanted) return
        wanted = look
        // First one, or another shape: right away. Sides change while the map moves: beside it, so the map stays smooth.
        val s = shown
        if (s == null || s.copy(turn = look.turn, tilt = look.tilt) != look) put(look, draw(look)) else drawBeside()
    }

    /** The map's position layer was styled again (its size went back to the arrow's). */
    fun restyled() { val l = shown ?: return; put(l, draw(l)) }

    fun stop() { stopped = true; worker.shutdown() }

    private fun step(v: Double, by: Int) = Math.round(v / by).toInt() * by

    private fun drawBeside() {
        val look = wanted ?: return
        if (busy || stopped) return
        busy = true
        worker.execute {
            val b = draw(look)
            main.post {
                busy = false
                if (stopped) return@post
                if (wanted != null) put(look, b)
                if (wanted != look) drawBeside()
            }
        }
    }

    private fun draw(l: Look): Bitmap {
        val dp = l.shape.dpPerMetre * l.size
        val scale = (dp * density).coerceIn(12f, 80f)       // pixels per metre
        return l.shape.model!!.draw(l.turn.toDouble(), l.tilt.toDouble(), scale, l.color.rgb, l.shape.edge(l.color, l.light)).toBitmap()
            .apply { this.density = Math.round(160 * scale / dp) }
    }

    private fun put(l: Look, b: Bitmap) {
        val to = layer ?: return
        // A new name each time: the map keeps using an old picture under the same name for a moment.
        style.addImage("$NAME${++count}", b)
        to.setProperties(PropertyFactory.iconImage("$NAME$count"), PropertyFactory.iconSize(1f))
        if (count > 3) style.removeImage("$NAME${count - 3}")
        shown = l
    }

    companion object {
        /** The layer MapLibre draws the driving arrow on. */
        private const val LAYER = "mapbox-location-foreground-layer"
        private const val NAME = "ufuq-marker-"

        /** Metres on the ground between a marker's front and rear, as big as it's drawn at this zoom. */
        fun tailM(shape: MarkerShape, size: Float, zoom: Double, lat: Double, speed: Double): Double {
            if (shape.model == null) return 8.0
            // Zoomed out the drawing is much longer than a real car: don't let that make its turns slow.
            return drawnM(shape, size, zoom, lat).coerceIn(5.0, maxOf(9.0, speed * 1.5))
        }

        /** Metres of map the drawing covers from its front to its rear axle. */
        private fun drawnM(shape: MarkerShape, size: Float, zoom: Double, lat: Double) =
            (shape.model?.tail ?: 0f) * shape.dpPerMetre * size * 78271.517 * cos(Math.toRadians(lat)) / Math.pow(2.0, zoom)

        /**
         * Metres to put a 3D shape ahead of the GPS position along the road, so its middle is about where
         * you are. Two parts: GPS and the smooth move are up to 1.8 s late, and the drawing reaches back
         * from its front axle for tens of metres. Little of it when slow: that's where the turns are.
         */
        fun leadM(shape: MarkerShape, size: Float, zoom: Double, lat: Double, speed: Double): Double {
            if (shape.model == null) return 0.0
            fun part(kmh: Double, from: Double, to: Double) = ((kmh - from) / (to - from)).coerceIn(0.0, 1.0)
            val kmh = speed * 3.6
            val half = (drawnM(shape, size, zoom, lat) / 2 * part(kmh, 30.0, 70.0)).coerceAtMost(speed * 3)
            return speed * (0.8 + part(kmh, 15.0, 40.0)) + half
        }

        /** From your position to the marker's bottom edge on the tilted map, in dp. */
        fun bottomDp(shape: MarkerShape, size: Float) = shape.model?.let { it.rear * shape.dpPerMetre * size * 0.6f } ?: 0f
    }
}
