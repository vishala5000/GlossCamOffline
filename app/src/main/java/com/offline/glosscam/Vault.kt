package com.offline.glosscam

import android.graphics.Bitmap

/** RAM-only vault with a real NATIVE pixel budget (API 26+ pixels are off the Java heap). */
object Vault {
    private val lock = Any()
    private val items = ArrayList<Bitmap>()
    private var bytes = 0L
    private const val HARD_CAP = 60
    private const val BUDGET = 128L * 1024L * 1024L   // ~25 photos at 1280px

    val count: Int get() = synchronized(lock) { items.size }
    fun at(i: Int): Bitmap? = synchronized(lock) { items.getOrNull(i) }
    val isFull: Boolean get() = synchronized(lock) { items.size >= HARD_CAP || bytes >= BUDGET }

    fun add(b: Bitmap): Boolean = synchronized(lock) {
        val sz = b.allocationByteCount.toLong()
        if (items.size >= HARD_CAP || bytes + sz > BUDGET) { b.recycle(); return false }
        items.add(b); bytes += sz; true
    }

    fun wipe() = synchronized(lock) { items.clear(); bytes = 0L; System.gc() }
}
