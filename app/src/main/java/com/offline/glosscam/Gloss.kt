package com.offline.glosscam

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * REALISTIC OILED SKIN engine (pure Kotlin, offline, no ML).
 *  - Broader, softer specular highlights (not tiny bright spots)
 *  - Deeper shadows for contrast pop
 *  - Warm undertones in shadows, cool highlights
 *  - Smooth gradients between lit and shadowed areas
 *  - No pure white clipping — natural wet look
 */
object Gloss {

    // -------- REALISTIC OIL TUNING --------
    var GLOSS_LEVEL = 1.40f   // wet but not plastic
    var SMOOTH      = 0.95f
    var DETAIL      = 0.08f
    var SAT         = 1.30f
    var CONTRAST    = 0.38f
    var DEEPEN      = 0.20f
    var CORE        = 0.45f   // reduced glint intensity
    // --------------------------------------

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

        val lb = FloatArray(n)
        for (i in 0 until n) {
            val c = blur[i]
            lb[i] = 0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)
        }
        val scratch = FloatArray(n)
        val big = blurF(lb, scratch, w, h, rad * 3, 2)
        val small = blurF(lb, scratch, w, h, max(1, rad / 4), 1)

        val hist = IntArray(256)
        var cnt = 0
        for (i in 0 until n) {
            if (mask[i] > 0.35f) {
                hist[lb[i].toInt().coerceIn(0, 255)]++
                cnt++
            }
        }
        var hi = 200f
        if (cnt > 64) {
            val p50 = percentile(hist, cnt, 0.50f)
            val p99 = percentile(hist, cnt, 0.99f)
            hi = max(p99.toFloat(), p50 + 14f)
        }
        if (hi < 24f) hi = 24f
        val invHi = 1f / hi
        val bumpK = 1f / (0.08f * hi)

        val out = IntArray(n)
        for (i in 0 until n) {
            val o = px[i]
            val m = mask[i]
            if (m <= 0.003f) { out[i] = o; continue }

            val orr = (o shr 16) and 255
            val og = (o shr 8) and 255
            val ob = o and 255
            val b = blur[i]
            val br = (b shr 16) and 255
            val bg = (b shr 8) and 255
            val bb = b and 255

            val dr = (orr - br).toFloat()
            val dg = (og - bg).toFloat()
            val db = (ob - bb).toFloat()
            val dl = abs(dr) * 0.35f + abs(dg) * 0.45f + abs(db) * 0.20f
            val keep = DETAIL + (1f - DETAIL) * smoothstep(EDGE_LO, EDGE_HI, dl)
            val sm = m * SMOOTH
            var rr = orr + (br + dr * keep - orr) * sm
            var gg = og + (bg + dg * keep - og) * sm
            var b2 = ob + (bb + db * keep - ob) * sm

            // Broader, softer specular (lower power = wider highlight)
            val form = ssPow(0.65f, 1.00f, big[i] * invHi, 1.6f)
            val hot = ssPow(0.80f, 1.05f, small[i] * invHi, 2.0f)
            var bump = (small[i] - big[i]) * bumpK
            bump = if (bump <= 0f) 0f else if (bump >= 1f) 1f else bump * sqrt(bump)
            var spec = m * GLOSS_LEVEL * (0.80f * form + 1.00f * hot + 0.30f * bump)
            if (spec > 1.10f) spec = 1.10f

            val lum = 0.299f * rr + 0.587f * gg + 0.114f * b2
            val satK = 1f + (SAT - 1f) * m
            rr = lum + (rr - lum) * satK
            gg = lum + (gg - lum) * satK
            b2 = lum + (b2 - lum) * satK

            val ck = 1f + CONTRAST * m
            rr = 128f + (rr - 128f) * ck
            gg = 128f + (gg - 128f) * ck
            b2 = 128f + (b2 - 128f) * ck

            val dk = 1f - DEEPEN * m
            rr *= dk; gg *= dk; b2 *= dk

            // Soft-light blend instead of screen for more natural sheen
            val s = if (spec > 1f) 1f else spec
            val a = s * 0.80f
            rr = rr * (1f - a) + (255f * a) * (1f + a * 0.3f)
            gg = gg * (1f - a) + (250f * a) * (1f + a * 0.25f)
            b2 = b2 * (1f - a) + (240f * a) * (1f + a * 0.20f)

            // Reduced glint core
            val s2 = spec * spec
            val core = s2 * s2 * CORE * 255f
            rr += core; gg += core * 0.98f; b2 += core * 0.94f

            out[i] = (0xFF shl 24) or (clamp(rr) shl 16) or (clamp(gg) shl 8) or clamp(b2)
        }

        val res = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        res.setPixels(out, 0, w, 0, 0, w, h)
        return res
    }

    private fun percentile(hist: IntArray, total: Int, p: Float): Int {
        val target = max(1, (total * p).toInt())
        var acc = 0
        for (v in 0..255) { acc += hist[v]; if (acc >= target) return v }
        return 255
    }

    private fun ssPow(e0: Float, e1: Float, x: Float, p: Float): Float {
        if (x <= e0) return 0f
        val t = if (x >= e1) 1f else (x - e0) / (e1 - e0)
        val s = t * t * (3f - 2f * t)
        return if (s >= 1f) 1f else s.pow(p)
    }

    private fun skin(c: Int): Float {
        val r = ((c shr 16) and 255).toFloat()
        val g = ((c shr 8) and 255).toFloat()
        val b = (c and 255).toFloat()
        val y = 0.299f * r + 0.587f * g + 0.114f * b
        if (y < 28f || y > 252f) return 0f
        if (r < g - 4f || r < b + 2f) return 0f
        if (max(r, max(g, b)) - min(r, min(g, b)) < 8f) return 0f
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

    private fun blur3(src: IntArray, w: Int, h: Int, r: Int): IntArray {
        val a = src.copyOf()
        val b = IntArray(src.size)
        repeat(3) { boxH(a, b, w, h, r); boxV(b, a, w, h, r) }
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

    private fun blurF(src: FloatArray, tmp: FloatArray, w: Int, h: Int, r: Int, passes: Int): FloatArray {
        val a = src.copyOf()
        if (r < 1) return a
        repeat(passes) { boxFH(a, tmp, w, h, r); boxFV(tmp, a, w, h, r) }
        return a
    }

    private fun boxFH(src: FloatArray, dst: FloatArray, w: Int, h: Int, r: Int) {
        val inv = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val off = y * w
            var s = 0f
            for (k in -r..r) s += src[off + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                dst[off + x] = s * inv
                s += src[off + min(x + r + 1, w - 1)] - src[off + max(x - r, 0)]
            }
        }
    }

    private fun boxFV(src: FloatArray, dst: FloatArray, w: Int, h: Int, r: Int) {
        val inv = 1f / (2 * r + 1)
        for (x in 0 until w) {
            var s = 0f
            for (k in -r..r) s += src[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                dst[y * w + x] = s * inv
                s += src[min(y + r + 1, h - 1) * w + x] - src[max(y - r, 0) * w + x]
            }
        }
    }

    private fun feather(m: FloatArray, w: Int, h: Int, r: Int) {
        if (r < 1) return
        val t = FloatArray(m.size)
        boxFH(m, t, w, h, r)
        boxFV(t, m, w, h, r)
    }
}
