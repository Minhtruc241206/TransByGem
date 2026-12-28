package com.example.dichthuatgem.engine

import android.graphics.Bitmap
import android.graphics.Color

class TranslationCache(private val maxEntries: Int = 24) {

    private val lru = object : LinkedHashMap<CacheKey, SceneTranslationResponse>(
        maxEntries + 1,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<CacheKey, SceneTranslationResponse>?
        ): Boolean = size > maxEntries
    }

    @Synchronized
    fun get(key: CacheKey): SceneTranslationResponse? = lru[key]

    @Synchronized
    fun put(key: CacheKey, value: SceneTranslationResponse) {
        lru[key] = value
    }

    @Synchronized
    fun clear() {
        lru.clear()
    }

    companion object {
        /**
         * Computes a fast 64-bit perceptual average-hash of a bitmap (< 0.5ms)
         * to prevent redundant Gemini API calls on identical frames/regions.
         */
        fun computeImageFingerprint(bitmap: Bitmap): Long {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return 0L

            val lums = IntArray(64)
            var sum = 0
            for (gy in 0 until 8) {
                val py = ((gy + 0.5f) * h / 8f).toInt().coerceIn(0, h - 1)
                for (gx in 0 until 8) {
                    val px = ((gx + 0.5f) * w / 8f).toInt().coerceIn(0, w - 1)
                    val c = bitmap.getPixel(px, py)
                    val lum = (Color.red(c) * 77 + Color.green(c) * 150 + Color.blue(c) * 29) shr 8
                    lums[gy * 8 + gx] = lum
                    sum += lum
                }
            }
            val avg = sum / 64
            var hash = 0L
            for (i in 0 until 64) {
                if (lums[i] >= avg) {
                    hash = hash or (1L shl i)
                }
            }
            // Mix dimensions slightly so different crops with similar average patterns don't collide
            return hash xor ((w.toLong() shl 16) or h.toLong())
        }
    }
}
