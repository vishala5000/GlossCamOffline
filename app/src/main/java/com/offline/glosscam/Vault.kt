package com.offline.glosscam

import android.graphics.Bitmap

/**
 * RAM-ONLY photo vault. Nothing is ever written to disk, cache, media store or network.
 * wipe() drops every reference instantly; the GC reclaims the native pixel memory.
 */
object Vault {

    private val lock = Any()
    private val items = ArrayList<Bitmap>()
    private const val HARD_CAP = 60

    val count: Int
        get() = synchronized(lock) { items.size }

    fun at(i: Int): Bitmap? = synchronized(lock) { items.getOrNull(i) }

    val isFull: Boolean
        get() = synchronized(lock) {
            val rt = Runtime.getRuntime()
            val used = rt.totalMemory() - rt.freeMemory()
            items.size >= HARD_CAP || used > (rt.maxMemory() * 0.42).toLong()
        }

    fun add(b: Bitmap): Boolean = synchronized(lock) {
        val rt = Runtime.getRuntime()
        val used = rt.totalMemory() - rt.freeMemory()
        val limit = (rt.maxMemory() * 0.45).toLong()
        if (items.size >= HARD_CAP || used + b.allocationByteCount > limit) {
            b.recycle()
            return false
        }
        items.add(b)
        true
    }

    fun wipe() = synchronized(lock) {
        items.clear()
        System.gc()
    }
}
