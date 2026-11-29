package com.offline.glosscam

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Skin-only beauty engine (pure Kotlin, no native deps, no ML, fully offline).
 *
 *  1. YCrCb + RGB-rule skin probability mask, feathered.
 *  2. Edge-preserving surface blur (3x box blur ~ Gaussian) blended ONLY on skin,
 *     with detail preserved on eyes / brows / lips / hair lines.
 *  3. Glossy "oiled" finish: broad sheen from low-frequency luminance + hot specular
 *     from high luminance, warm screen-blend, micro contrast + saturation lift.
 *  Non-skin pixels are copied untouched.
 */
object Gloss {

    private const val SMOOTH = 0.90f
    private const val DETAIL = 0.16f
    private const val GLOSS  = 1.00f
    private const val SAT    = 1.18f
    private const val EDGE_LO = 9f
    private const val EDGE_HI = 34f

    fun apply(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val n = w * h
        val px = IntArray(n)
        src.getPixels(px, 0, w, 0, 0, w, h)

        val rad = max(3, min(w, h) / 70)
        val blur = blur3(px, w, h, rad)

        val mask = FloatArray(n)
        for (i in 0 until n) mask[i] = skin(px[i])
        feather(mask, w, h, max(2, rad / 2))

        val out = IntArray(n)
        for (i in 0 until n) {
            val o = px[i]
            val m = mask[i]
            if (m <= 0.003f) { out[i] = o; continue }

            val orr = (o shr 16) and 255
            val og  = (o shr 8) and 255
            val ob  = o and 255

            val b  = blur[i]
            val br = (b shr 16) and 255
            val bg = (b shr 8) and 255
            val bb = b and 255

            val dr = (orr - br).toFloat()
            val dg = (og - bg).toFloat()
            val db = (ob - bb).toFloat()

            val dl = abs(dr) * 0.35f + abs(dg) * 0.45f + abs(db) * 0.20f
            val edge = smoothstep(EDGE_LO, EDGE_HI, dl)
            val keep = DETAIL + (1f - DETAIL) * edge
            val sm = m * SMOOTH

            var rr = orr + (br + dr * keep - orr) * sm
            var gg = og  + (bg + dg * keep - og)  * sm
            var b2 = ob  + (bb + db * keep - ob)  * sm

            val lum  = 0.299f * rr + 0.587f * gg + 0.114f * b2
            val blum = 0.299f * br + 0.587f * bg + 0.114f * bb

            val satK = 1f + (SAT - 1f) * m
            rr = lum + (rr - lum) * satK
            gg = lum + (gg - lum) * satK
            b2 = lum + (b2 - lum) * satK

            val ck = 1f + 0.10f * m
            rr = 128f + (rr - 128f) * ck
            gg = 128f + (gg - 128f) * ck
            b2 = 128f + (b2 - 128f) * ck

            val sheen = smoothstep(0.40f, 0.94f, blum / 255f)
            val spec  = smoothstep(0.68f, 0.99f, lum / 255f)
            var oil = m * GLOSS * (0.55f * sheen + 0.85f * spec)
            if (oil > 0.93f) oil = 0.93f

            val ar = oil * 255f
            val ag = oil * 248f
            val ab = oil * 236f
            rr = 255f - (255f - rr) * (255f - ar) / 255f
            gg = 255f - (255f - gg) * (255f - ag) / 255f
            b2 = 255f - (255f - b2) * (255f - ab) / 255f

            out[i] = (0xFF shl 24) or (clamp(rr) shl 16) or (clamp(gg) shl 8) or clamp(b2)
        }

        val res = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        res.setPixels(out, 0, w, 0, 0, w, h)
        return res
    }

    // ---------------------------------------------------------------- skin mask
    private fun skin(c: Int): Float {
        val r = ((c shr 16) and 255).toFloat()
        val g = ((c shr 8) and 255).toFloat()
        val b = (c and 255).toFloat()
        val y = 0.299f * r + 0.587f * g + 0.114f * b
        if (y < 28f || y > 252f) return 0f
        if (r < g - 4f || r < b + 2f) return 0f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        if (mx - mn < 8f) return 0f
        val cb = 128f - 0.168736f * r - 0.331264f * g + 0.5f * b
        val cr = 128f + 0.5f * r - 0.418688f * g - 0.081312f * b
        return band(cr, 134f, 180f, 9f) * band(cb, 76f, 128f, 9f) * band(y, 35f, 248f, 22f)
    }

    private fun band(v: Float, lo: Float, hi: Float, f: Float): Float {
        if (v < lo - f || v > hi + f) return 0f
        return smoothstep(lo - f, lo + f * 0.5f, v) * (1f - smoothstep(hi - f * 0.5f, hi + f, v))
    }

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun clamp(v: Float): Int {
        val i = v.toInt()
        return if (i < 0) 0 else if (i > 255) 255 else i
    }

    // ---------------------------------------------------------------- blur
    private fun blur3(src: IntArray, w: Int, h: Int, r: Int): IntArray {
        val a = src.copyOf()
        val b = IntArray(src.size)
        repeat(3) {
            boxH(a, b, w, h, r)
            boxV(b, a, w, h, r)
        }
        return a
    }

    private fun boxH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val inv = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val off = y * w
            var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) {
                val c = src[off + k.coerceIn(0, w - 1)]
                sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
            }
            for (x in 0 until w) {
                dst[off + x] = (0xFF shl 24) or ((sr * inv).toInt() shl 16) or ((sg * inv).toInt() shl 8) or (sb * inv).toInt()
                val ac = src[off + min(x + r + 1, w - 1)]
                val sc = src[off + max(x - r, 0)]
                sr += ((ac shr 16) and 255) - ((sc shr 16) and 255)
                sg += ((ac shr 8) and 255) - ((sc shr 8) and 255)
                sb += (ac and 255) - (sc and 255)
            }
        }
    }

    private fun boxV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val inv = 1f / (2 * r + 1)
        for (x in 0 until w) {
            var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) {
                val c = src[k.coerceIn(0, h - 1) * w + x]
                sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
            }
            for (y in 0 until h) {
                dst[y * w + x] = (0xFF shl 24) or ((sr * inv).toInt() shl 16) or ((sg * inv).toInt() shl 8) or (sb * inv).toInt()
                val ac = src[min(y + r + 1, h - 1) * w + x]
                val sc = src[max(y - r, 0) * w + x]
                sr += ((ac shr 16) and 255) - ((sc shr 16) and 255)
                sg += ((ac shr 8) and 255) - ((sc shr 8) and 255)
                sb += (ac and 255) - (sc and 255)
            }
        }
    }

    private fun feather(m: FloatArray, w: Int, h: Int, r: Int) {
        if (r < 1) return
        val t = FloatArray(m.size)
        val inv = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val off = y * w
            var s = 0f
            for (k in -r..r) s += m[off + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                t[off + x] = s * inv
                s += m[off + min(x + r + 1, w - 1)] - m[off + max(x - r, 0)]
            }
        }
        for (x in 0 until w) {
            var s = 0f
            for (k in -r..r) s += t[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                m[y * w + x] = s * inv
                s += t[min(y + r + 1, h - 1) * w + x] - t[max(y - r, 0) * w + x]
            }
        }
    }
}
