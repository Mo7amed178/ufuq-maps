package com.mj.osmdrive

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The 3D markers (sedan, SUV, triangle) and how they are drawn, without a 3D engine: the model is
 * painted into a picture that lies flat on the map. Every point is moved along the camera's line of
 * sight down to the ground, so on the tilted map the flat picture looks like the solid thing.
 *
 * Model space in metres: x right, y up, z back (the nose is at the smallest z).
 * No Android code in here, so it can be tried out on a computer.
 */
class MarkerModel private constructor(private val tris: FloatArray, private val norms: FloatArray, private val mats: IntArray,
    /** The point of the model that sits on your position: a car's front axle. */
    val pivotZ: Float,
    /** From the pivot back to the rear axle: how far behind the rear follows. */
    val tail: Float,
    /** From the pivot to the very back. */
    val rear: Float,
) {
    /** A picture, premultiplied ARGB; the pivot is exactly in the middle. */
    class Picture(val width: Int, val height: Int, val argb: IntArray)

    /**
     * [turn]: camera direction minus the marker's direction, [tilt]: the map's tilt (degrees).
     * [scale]: pixels per metre. [paint]: body colour, [edge]: colour of a thin outline (0 = none).
     */
    fun draw(turn: Double, tilt: Double, scale: Float, paint: Int, edge: Int): Picture {
        val r = Math.toRadians(turn); val t = Math.toRadians(tilt.coerceIn(0.0, 70.0))
        val lean = tan(t).toFloat()
        val fx = sin(r).toFloat() * lean; val fz = -cos(r).toFloat() * lean
        // Towards the camera, for the shine and for faces seen from behind.
        val vx = (-sin(r) * sin(t)).toFloat(); val vy = cos(t).toFloat(); val vz = (cos(r) * sin(t)).toFloat()
        val n = tris.size / 3
        val u = FloatArray(n); val v = FloatArray(n)
        var mx = 0f; var my = 0f
        for (i in 0 until n) {
            val h = tris[i * 3 + 1]
            u[i] = tris[i * 3] + h * fx; v[i] = tris[i * 3 + 2] - pivotZ + h * fz
            mx = max(mx, abs(u[i])); my = max(my, abs(v[i]))
        }
        val pad = 3
        val w = 2 * (ceil(mx * scale).toInt() + pad); val hgt = 2 * (ceil(my * scale).toInt() + pad)
        val bw = w * AA; val bh = hgt * AA; val k = scale * AA
        val depth = FloatArray(bw * bh) { -1f }
        val rgb = FloatArray(bw * bh * 3)
        val body = linear(paint)
        val lit = FloatArray(9)
        for (f in 0 until n / 3) {
            val m = mats[f]
            val base = if (m == BODY) body else COLORS[m]
            val shine = SHINE[m]; val glow = GLOW[m]
            for (c in 0..2) {
                val i = f * 3 + c
                var nx = norms[i * 3]; var ny = norms[i * 3 + 1]; var nz = norms[i * 3 + 2]
                if (nx * vx + ny * vy + nz * vz < 0) { nx = -nx; ny = -ny; nz = -nz }
                val d = max(0f, nx * LX + ny * LY + nz * LZ)
                val sky = 0.5f + 0.5f * ny
                var hx = LX + vx; var hy = LY + vy; var hz = LZ + vz
                val hl = sqrt(hx * hx + hy * hy + hz * hz); hx /= hl; hy /= hl; hz /= hl
                val s = max(0f, nx * hx + ny * hy + nz * hz).pow(28) * shine
                val light = 0.30f + 0.38f * sky + 0.55f * d
                for (q in 0..2) lit[c * 3 + q] = base[q] * (light + glow) + s
            }
            val i = f * 3
            val x0 = u[i] * k + bw / 2f; val y0 = v[i] * k + bh / 2f; val h0 = tris[i * 3 + 1]
            val x1 = u[i + 1] * k + bw / 2f; val y1 = v[i + 1] * k + bh / 2f; val h1 = tris[i * 3 + 4]
            val x2 = u[i + 2] * k + bw / 2f; val y2 = v[i + 2] * k + bh / 2f; val h2 = tris[i * 3 + 7]
            val area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
            if (abs(area) < 1e-4f) continue
            val ax = max(0, min(x0, min(x1, x2)).toInt()); val bx = min(bw - 1, max(x0, max(x1, x2)).toInt() + 1)
            val ay = max(0, min(y0, min(y1, y2)).toInt()); val by = min(bh - 1, max(y0, max(y1, y2)).toInt() + 1)
            for (y in ay..by) for (x in ax..bx) {
                val px = x + 0.5f; val py = y + 0.5f
                val b1 = ((px - x0) * (y2 - y0) - (x2 - x0) * (py - y0)) / area
                val b2 = ((x1 - x0) * (py - y0) - (px - x0) * (y1 - y0)) / area
                val b0 = 1 - b1 - b2
                if (b0 < 0 || b1 < 0 || b2 < 0) continue
                // Points on one line of sight: the higher one hides the lower one.
                val h = b0 * h0 + b1 * h1 + b2 * h2
                val o = y * bw + x
                if (h <= depth[o]) continue
                depth[o] = h
                for (q in 0..2) rgb[o * 3 + q] = b0 * lit[q] + b1 * lit[3 + q] + b2 * lit[6 + q]
            }
        }
        val out = IntArray(w * hgt)
        for (y in 0 until hgt) for (x in 0 until w) {
            var cr = 0f; var cg = 0f; var cb = 0f; var hit = 0
            for (sy in 0 until AA) for (sx in 0 until AA) {
                val o = (y * AA + sy) * bw + x * AA + sx
                if (depth[o] >= 0f) { hit++; cr += rgb[o * 3]; cg += rgb[o * 3 + 1]; cb += rgb[o * 3 + 2] }
            }
            if (hit > 0) {
                val a = hit * 255 / (AA * AA)
                out[y * w + x] = (a shl 24) or (srgb(cr / hit) * a / 255 shl 16) or (srgb(cg / hit) * a / 255 shl 8) or (srgb(cb / hit) * a / 255)
            }
        }
        if (edge != 0) outline(out, w, hgt, edge, scale * EDGE, 1f / cos(t).toFloat())
        return Picture(w, hgt, out)
    }

    /** A thin line around the shape; [stretch]: longer up and down, because the map's tilt squeezes that way. */
    private fun outline(px: IntArray, w: Int, h: Int, color: Int, r: Float, stretch: Float) {
        val src = px.copyOf()
        val rx = ceil(r).toInt(); val ry = ceil(r * stretch).toInt()
        val cr = color shr 16 and 255; val cg = color shr 8 and 255; val cb = color and 255
        for (y in 0 until h) for (x in 0 until w) {
            val own = src[y * w + x] ushr 24
            if (own == 255) continue
            var best = 0f
            for (dy in -ry..ry) { val yy = y + dy; if (yy < 0 || yy >= h) continue
                for (dx in -rx..rx) { val xx = x + dx; if (xx < 0 || xx >= w) continue
                    val a = src[yy * w + xx] ushr 24; if (a == 0) continue
                    val d = sqrt(dx * dx + (dy / stretch) * (dy / stretch))
                    best = max(best, a / 255f * (r + 0.5f - d).coerceIn(0f, 1f))
                } }
            val a = (best * (255 - own)).toInt(); if (a == 0) continue
            val s = src[y * w + x]
            px[y * w + x] = (own + a shl 24) or ((s shr 16 and 255) + cr * a / 255 shl 16) or ((s shr 8 and 255) + cg * a / 255 shl 8) or ((s and 255) + cb * a / 255)
        }
    }

    /** Puts a model together from simple shapes. */
    private class Builder {
        val t = ArrayList<Float>(); val n = ArrayList<Float>(); val m = ArrayList<Int>()
        private fun put(p: FloatArray, q: FloatArray) { for (x in p) t += x; for (x in q) n += x }
        fun face(a: FloatArray, b: FloatArray, c: FloatArray, mat: Int) {
            val nn = cross(sub(b, a), sub(c, a)); if (!unit(nn)) return
            put(a, nn); put(b, nn); put(c, nn); m += mat
        }
        fun mesh(p: List<FloatArray>, ix: IntArray, mat: Int) {
            val ns = Array(p.size) { FloatArray(3) }
            for (f in ix.indices step 3) {
                val c = cross(sub(p[ix[f + 1]], p[ix[f]]), sub(p[ix[f + 2]], p[ix[f]]))
                for (k in 0..2) for (q in 0..2) ns[ix[f + k]][q] += c[q]
            }
            ns.forEach { unit(it) }
            for (f in ix.indices step 3) { for (k in 0..2) put(p[ix[f + k]], ns[ix[f + k]]); m += mat }
        }
        /** Rounded cross-sections joined into a body: z, half width at the bottom, bottom, top, half width at the top. */
        fun loft(s: Array<FloatArray>, pow: Double, mat: Int) {
            val c = 32; val p = ArrayList<FloatArray>(); val ix = ArrayList<Int>()
            for (r in s) for (i in 0 until c) {
                val a = i * 2 * PI / c; val e = 2 / pow
                val x = sign(cos(a)) * abs(cos(a)).pow(e); val y = sign(sin(a)) * abs(sin(a)).pow(e)
                val k = ((y + 1) / 2).toFloat(); val top = r.getOrElse(4) { r[1] }
                p += floatArrayOf((x * (r[1] + (top - r[1]) * k)).toFloat(), r[2] + (r[3] - r[2]) * k, r[0])
            }
            for (j in 0 until s.size - 1) for (i in 0 until c) {
                val a = j * c + i; val b = j * c + (i + 1) % c
                ix += listOf(a, b, a + c, b, b + c, a + c)
            }
            mesh(p, ix.toIntArray(), mat)
            for (j in listOf(0, s.size - 1)) { val mid = floatArrayOf(0f, (s[j][2] + s[j][3]) / 2, s[j][0])
                for (i in 0 until c) face(mid, p[j * c + i], p[j * c + (i + 1) % c], mat) }
        }
        fun box(mat: Int, x: Float, y: Float, z: Float, w: Float, h: Float, d: Float, lean: Float = 0f) {
            val c = cos(lean); val s = sin(lean)
            val v = Array(8) { i -> val a = (if (i and 1 == 0) -w else w) / 2; val b = (if (i and 2 == 0) -h else h) / 2; val e = (if (i and 4 == 0) -d else d) / 2
                floatArrayOf(x + a * c - b * s, y + a * s + b * c, z + e) }
            for (q in arrayOf(intArrayOf(0, 1, 3, 2), intArrayOf(4, 5, 7, 6), intArrayOf(0, 1, 5, 4), intArrayOf(2, 3, 7, 6), intArrayOf(0, 2, 6, 4), intArrayOf(1, 3, 7, 5))) {
                face(v[q[0]], v[q[1]], v[q[2]], mat); face(v[q[0]], v[q[2]], v[q[3]], mat)
            }
        }
        fun wheel(mat: Int, x: Float, y: Float, z: Float, r: Float, w: Float) {
            val c = 20
            for (i in 0 until c) {
                val a = i * 2 * PI.toFloat() / c; val b = (i + 1) * 2 * PI.toFloat() / c
                fun p(s: Float, q: Float) = floatArrayOf(x + s * w / 2, y + r * cos(q), z + r * sin(q))
                face(p(-1f, a), p(1f, a), p(1f, b), mat); face(p(-1f, a), p(1f, b), p(-1f, b), mat)
                for (s in listOf(-1f, 1f)) face(floatArrayOf(x + s * w / 2, y, z), p(s, a), p(s, b), mat)
            }
        }
        fun build(pivot: Float, tail: Float, rear: Float) = MarkerModel(t.toFloatArray(), n.toFloatArray(), m.toIntArray(), pivot, tail, rear)
    }

    private class Car(
        val body: Array<FloatArray>, val glass: Array<FloatArray>, val roof: Array<FloatArray>, val pillars: List<Float>,
        val halfGlass: Float, val pillarY: Float, val pillarH: Float, val lean: Float, val wheelR: Float, val wheelX: Float,
        val lampX: Float, val frontY: Float, val frontZ: Float, val rearY: Float, val rearZ: Float, val rearW: Float, val rearH: Float,
        val mirrorY: Float, val mirrorZ: Float, val rails: Float = 0f,
    )

    companion object {
        /** Anti-aliasing: samples per pixel each way. */
        private const val AA = 2
        private const val EDGE = 0.07f
        const val BODY = 0; private const val GLASS = 1; private const val BLACK = 2; private const val RIM = 3
        private const val WHITE = 4; private const val LAMP = 5; private const val STOP = 6
        private val COLORS = arrayOf(0, 0x10161D, 0x1A1E24, 0xC9D0D8, 0xFFFFFF, 0xFFF6CF, 0xE0332E).map { linear(it) }
        private val SHINE = floatArrayOf(0.18f, 0.35f, 0.02f, 0.2f, 0.05f, 0f, 0f)
        private val GLOW = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0.4f, 0.4f)
        /** The light: from the front left, high up. */
        private const val LX = -0.42f; private const val LY = 0.84f; private const val LZ = -0.343f

        private fun linear(c: Int) = FloatArray(3) { i -> ((c shr (16 - 8 * i) and 255) / 255f).pow(2.2f) }
        private fun srgb(v: Float) = (v.coerceIn(0f, 1f).pow(1 / 2.2f) * 255 + 0.5f).toInt()
        private fun sub(a: FloatArray, b: FloatArray) = floatArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
        private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
        private fun unit(a: FloatArray): Boolean {
            val l = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]); if (l < 1e-9f) return false
            for (i in 0..2) a[i] /= l
            return true
        }
        private fun rows(vararg r: List<Double>) = Array(r.size) { i -> FloatArray(r[i].size) { k -> r[i][k].toFloat() } }
        private fun l(vararg v: Double) = v.toList()

        /** The cars are drawn shorter than real ones, or they'd reach far down the screen (the wheels stay round). */
        private const val LENGTH = 0.85f
        private const val AXLE = 1.42f * LENGTH

        val SEDAN: MarkerModel by lazy { car(Car(
            body = rows(l(-2.32, .66, .38, .6), l(-2.24, .82, .3, .7), l(-2.0, .9, .25, .78), l(-1.4, .93, .24, .85), l(-.8, .94, .24, .9), l(.4, .94, .24, .94),
                l(1.4, .94, .24, .97), l(1.95, .92, .26, .97), l(2.22, .86, .32, .92), l(2.32, .74, .42, .82)),
            glass = rows(l(-1.1, .8, .8, .88, .78), l(-.75, .82, .8, 1.1, .72), l(-.25, .83, .8, 1.36, .66), l(.2, .84, .8, 1.42, .65),
                l(.75, .84, .8, 1.4, .65), l(1.2, .82, .8, 1.22, .68), l(1.72, .78, .8, .95, .74)),
            roof = rows(l(-.28, .58, 1.33, 1.39), l(-.1, .65, 1.33, 1.45), l(.3, .67, 1.34, 1.48), l(.72, .65, 1.33, 1.45), l(.92, .58, 1.32, 1.38)),
            pillars = listOf(.28f), halfGlass = .8f, pillarY = 1.13f, pillarH = .42f, lean = .32f, wheelR = .34f, wheelX = .85f,
            lampX = .62f, frontY = .62f, frontZ = -2.24f, rearY = .78f, rearZ = 2.26f, rearW = .4f, rearH = .13f, mirrorY = .98f, mirrorZ = -.62f)) }

        val SUV: MarkerModel by lazy { car(Car(
            body = rows(l(-2.28, .76, .44, .86), l(-2.2, .9, .38, .98), l(-1.95, .96, .34, 1.04), l(-1.2, .99, .33, 1.09), l(.0, 1.0, .33, 1.12),
                l(1.5, 1.0, .33, 1.12), l(2.1, .97, .35, 1.1), l(2.28, .88, .42, 1.02)),
            glass = rows(l(-1.1, .88, 1.0, 1.08, .86), l(-.85, .9, 1.0, 1.35, .82), l(-.55, .9, 1.0, 1.68, .78), l(.0, .91, 1.0, 1.76, .77),
                l(1.4, .91, 1.0, 1.75, .77), l(1.95, .89, 1.0, 1.66, .77), l(2.16, .86, 1.0, 1.16, .82)),
            roof = rows(l(-.58, .7, 1.66, 1.72), l(-.4, .77, 1.66, 1.8), l(.4, .79, 1.66, 1.84), l(1.6, .79, 1.66, 1.83), l(2.0, .75, 1.64, 1.75)),
            pillars = listOf(.2f, 1.2f), halfGlass = .89f, pillarY = 1.4f, pillarH = .56f, lean = .2f, wheelR = .43f, wheelX = .9f,
            lampX = .68f, frontY = .84f, frontZ = -2.2f, rearY = .96f, rearZ = 2.22f, rearW = .2f, rearH = .3f, mirrorY = 1.22f, mirrorZ = -.72f, rails = 1.86f)) }

        /** A raised arrowhead with a white rim. Its point leads: it has no hood, so the pivot is near the tip. */
        val TRIANGLE: MarkerModel by lazy {
            val b = Builder()
            val out = arrayOf(floatArrayOf(0f, -2.15f), floatArrayOf(1.72f, 1.78f), floatArrayOf(0f, 1.1f), floatArrayOf(-1.72f, 1.78f))
            fun at(p: FloatArray, k: Float, y: Float) = floatArrayOf(p[0] * k, y, p[1] * k)
            for (i in 0..3) {
                val p = out[i]; val q = out[(i + 1) % 4]
                // The side, then the flat white edge on top of it.
                b.face(at(p, 1f, 0.02f), at(q, 1f, 0.02f), at(q, 1f, 0.42f), WHITE); b.face(at(p, 1f, 0.02f), at(q, 1f, 0.42f), at(p, 1f, 0.42f), WHITE)
                val mid = floatArrayOf(0f, 0.42f, 0.4f)
                b.face(at(p, 1f, 0.42f), at(q, 1f, 0.42f), mid, WHITE)
                b.face(floatArrayOf(IN[i][0], 0.46f, IN[i][1]), floatArrayOf(IN[(i + 1) % 4][0], 0.46f, IN[(i + 1) % 4][1]), floatArrayOf(0f, 1.05f, 0.35f), BODY)
            }
            b.build(pivot = -0.9f, tail = 2f, rear = 2.7f)
        }
        private val IN = arrayOf(floatArrayOf(0f, -1.72f), floatArrayOf(1.4f, 1.42f), floatArrayOf(0f, 0.88f), floatArrayOf(-1.4f, 1.42f))

        private fun car(o: Car): MarkerModel {
            val b = Builder()
            fun short(rows: Array<FloatArray>) = Array(rows.size) { i -> rows[i].copyOf().also { it[0] *= LENGTH } }
            b.loft(short(o.body), 4.5, BODY); b.loft(short(o.glass), 5.0, GLASS); b.loft(short(o.roof), 4.0, BODY)
            for (s in listOf(-1f, 1f)) {
                for (z in o.pillars) b.box(BODY, s * (o.halfGlass - .035f), o.pillarY, z * LENGTH, .05f, o.pillarH, .09f, s * o.lean)
                for (z in listOf(-AXLE, AXLE)) { b.wheel(BLACK, s * o.wheelX, o.wheelR, z, o.wheelR, .26f); b.wheel(RIM, s * o.wheelX, o.wheelR, z, o.wheelR * .62f, .28f) }
                b.box(LAMP, s * o.lampX, o.frontY, o.frontZ * LENGTH, .36f, .12f, .12f)
                b.box(STOP, s * o.lampX, o.rearY, o.rearZ * LENGTH, o.rearW, o.rearH, .1f)
                b.box(BODY, s * (o.halfGlass + .17f), o.mirrorY, o.mirrorZ * LENGTH, .2f, .14f, .16f)
                if (o.rails > 0) b.box(BLACK, s * .62f, o.rails, .45f * LENGTH, .06f, .06f, 1.9f * LENGTH)
            }
            b.box(WHITE, 0f, o.rearY - .2f, o.rearZ * LENGTH + .06f, .42f, .13f, .08f)
            return b.build(-AXLE, 2 * AXLE, AXLE + 2.32f * LENGTH)
        }
    }
}
