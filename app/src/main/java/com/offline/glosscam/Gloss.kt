package com.offline.glosscam

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * PROFESSIONAL OILED SKIN engine.
 * 
 * Philosophy: Real oiled skin doesn't have artificial white painted on top.
 * The oil enhances the NATURAL specular reflections already present in the photo.
 * 
 * This engine:
 *  1. Auto-exposure: normalizes overall brightness for balanced lighting
 *  2. Auto white balance: corrects color temperature
 *  3. Skin smoothing: edge-preserving surface blur
 *  4. Natural specular enhancement: makes existing highlights richer, not whiter
 *  5. Gentle saturation + contrast for that healthy glow
 * 
 * Result: Looks like professionally lit, oiled skin. Not a filter. Not plastic.
 */
object Gloss {

    // -------- PROFESSIONAL TUNING --------
    var SMOOTH = 0.93f        // skin smoothing strength
    var DETAIL = 0.10f        // detail preservation
    var SAT_BOOST = 1.18f     // saturation enhancement
    var CONTRAST = 0.22f      // contrast enhancement
    var SPECULAR = 0.35f      // natural specular emphasis
    var EXPOSURE_TARGET = 168f // target mean luminance
    // -------------------------------------

    private const val EDGE_LO = 8f
    private const val EDGE_HI = 32f

    fun apply(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val n = w * h
        val px = IntArray(n)
        src.getPixels(px, 0, w, 0, 0, w, h)

        // ===== STEP 1: Auto exposure correction =====
        val exposureGain = computeExposureGain(px, n)

        // ===== STEP 2: Auto white balance =====
        val wb = computeWhiteBalance(px, n)

        // ===== STEP 3: Apply exposure + WB =====
        for (i in 0 until n) {
            val c = px[i]
            var r = ((c shr 16) and 255) * exposureGain * wb[0]
            var g = ((c shr 8) and 255) * exposureGain * wb[1]
            var b = (c and 255) * exposureGain * wb[2]
            px[i] = (0xFF shl 24) or (clamp(r) shl 16) or (clamp(g) shl 8) or clamp(b)
        }

        // ===== STEP 4: Skin smoothing =====
        val rad = max(3, min(w, h) / 70)
        val blur = blur3(px, w, h, rad)

        val mask = FloatArray(n)
        for (i in 0 until n) mask[i] = skin(px[i])
        feather(mask, w, h, max(2, rad / 2))

        // ===== STEP 5: Combine smoothed skin =====
        val smooth = IntArray(n)
        for (i in 0 until n) {
            val o = px[i]
            val m = mask[i]
            if (m <= 0.003f) { smooth[i] = o; continue }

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

            val rr = orr + (br + dr * keep - orr) * sm
            val gg = og + (bg + dg * keep - og) * sm
            val b2 = ob + (bb + db * keep - ob) * sm
            smooth[i] = (0xFF shl 24) or (clamp(rr) shl 16) or (clamp(gg) shl 8) or clamp(b2)
        }

        // ===== STEP 6: Natural enhancement =====
        val out = IntArray(n)
        for (i in 0 until n) {
            val o = smooth[i]
            val m = mask[i]
            if (m <= 0.003f) { out[i] = o; continue }

            var r = ((o shr 16) and 255).toFloat()
            var g = ((o shr 8) and 255).toFloat()
            var b = (o and 255).toFloat()

            // Saturation boost
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            val satK = 1f + (SAT_BOOST - 1f) * m
            r = lum + (r - lum) * satK
            g = lum + (g - lum) * satK
            b = lum + (b - lum) * satK

            // Gentle contrast
            val ck = 1f + CONTRAST * m
            r = 128f + (r - 128f) * ck
            g = 128f + (g - 128f) * ck
            b = 128f + (b - 128f) * ck

            // Natural specular: enhance existing highlights, don't add white
            // This makes the bright areas slightly brighter and more defined
            val lumNorm = lum / 255f
            val specBoost = SPECULAR * m * lumNorm * lumNorm  // quadratic - only affects bright areas
            r += specBoost * 40f
            g += specBoost * 38f
            b += specBoost * 35f

            // Very subtle warmth for healthy glow
            r += m * 3f
            g += m * 1f

            out[i] = (0xFF shl 24) or (clamp(r) shl 16) or (clamp(g) shl 8) or clamp(b)
        }

        val res = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        res.setPixels(out, 0, w, 0, 0, w, h)
        return res
    }

    // ===== AUTO EXPOSURE =====
    private fun computeExposureGain(px: IntArray, n: Int): Float {
        var totalLum = 0f
        var count = 0
        for (i in 0 until n) {
            val c = px[i]
            val l = 0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)
            if (l > 10f && l < 245f) { totalLum += l; count++ }
        }
        if (count < n / 10) return 1f
        val meanLum = totalLum / count
        return (EXPOSURE_TARGET / max(meanLum, 1f)).coerceIn(0.65f, 1.45f)
    }

    // ===== AUTO WHITE BALANCE =====
    private fun computeWhiteBalance(px: IntArray, n: Int): FloatArray {
        var totalR = 0f; var totalG = 0f; var totalB = 0f; var count = 0
        for (i in 0 until n) {
            val c = px[i]
            val l = 0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)
            if (l > 40f && l < 220f) {
                totalR += ((c shr 16) and 255).toFloat()
                totalG += ((c shr 8) and 255).toFloat()
                totalB += (c and 255).toFloat()
                count++
            }
        }
        if (count < n / 10) return floatArrayOf(1f, 1f, 1f)
        val avgR = totalR / count
        val avgG = totalG / count
        val avgB = totalB / count
        val avgAll = (avgR + avgG + avgB) / 3f
        // Gentle WB correction (don't overcorrect)
        val wr = (avgAll / max(avgR, 1f)).coerceIn(0.92f, 1.08f)
        val wg = (avgAll / max(avgG, 1f)).coerceIn(0.92f, 1.08f)
        val wb = (avgAll / max(avgB, 1f)).coerceIn(0.92f, 1.08f)
        return floatArrayOf(wr, wg, wb)
    }

    // ===== SKIN DETECTION =====
    private fun skin(c: Int): Float {
        val r = ((c shr 16) and 255).toFloat()
        val g = ((c shr 8) and 255).toFloat()
        val b = (c and 255).toFloat()
        val y = 0.299f * r + 0.587f * g + 0.114f * b
        if (y < 25f || y > 252f) return 0f
        if (r < g - 6f || r < b + 2f) return 0f
        if (max(r, max(g, b)) - min(r, min(g, b)) < 6f) return 0f
        val cb = 128f - 0.168736f * r - 0.331264f * g + 0.5f * b
        val cr = 128f + 0.5f * r - 0.418688f * g - 0.081312f * b
        return band(cr, 130f, 185f, 10f) * band(cb, 72f, 132f, 10f) * band(y, 30f, 248f, 25f)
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

    // ===== BLUR OPERATIONS =====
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

    private fun feather(m: FloatArray, w: Int, h: Int, r: Int) {
        if (r < 1) return
        val t = FloatArray(m.size)
        boxFH(m, t, w, h, r)
        boxFV(t, m, w, h, r)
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
}
