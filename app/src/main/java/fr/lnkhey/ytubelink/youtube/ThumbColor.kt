package fr.lnkhey.ytubelink.youtube

import android.graphics.BitmapFactory
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Dominant colour of a YouTube thumbnail: the interface uses it to match the
 * video being played (accent colour, background).
 */
object ThumbColor {
    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

    /** Downloads the thumbnail (320×180) and returns its dominant vivid colour (RGB), or null. Network call. */
    fun fetch(http: OkHttpClient, videoId: String): Int? {
        if (!VIDEO_ID.matches(videoId)) return null
        val req = Request.Builder().url("https://i.ytimg.com/vi/$videoId/mqdefault.jpg").build()
        val bytes = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.bytes()
        } ?: return null
        // A reduced image (80×45) is more than enough to find the colour.
        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        bmp.recycle()
        return dominant(px)
    }

    /**
     * Dominant vivid colour among ARGB pixels: colourful enough pixels are
     * sorted by hue (24 families), the most present family (with its two
     * neighbours) wins and its pixels are averaged. Returns null if the image
     * has almost no colour (black, white, grey).
     */
    fun dominant(pixels: IntArray): Int? {
        val n = 24
        val weight = DoubleArray(n)
        val sumR = DoubleArray(n)
        val sumG = DoubleArray(n)
        val sumB = DoubleArray(n)
        var colorful = 0
        for (p in pixels) {
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            if (max < 40) continue // almost black
            val s = (max - min).toDouble() / max
            val v = max / 255.0
            if (s < 0.25) continue // grey or almost white
            val d = (max - min).toDouble()
            var h = when (max) {
                r -> 60 * (((g - b) / d) % 6)
                g -> 60 * ((b - r) / d + 2)
                else -> 60 * ((r - g) / d + 4)
            }
            if (h < 0) h += 360
            val k = (h / 360 * n).toInt().coerceIn(0, n - 1)
            val w = s * v
            weight[k] += w
            sumR[k] += r * w
            sumG[k] += g * w
            sumB[k] += b * w
            colorful++
        }
        if (pixels.isEmpty() || colorful < pixels.size * 0.04) return null
        // The heaviest family, counting its two neighbours (close hues).
        var best = 0
        var bestScore = -1.0
        for (k in 0 until n) {
            val score = weight[(k + n - 1) % n] + weight[k] + weight[(k + 1) % n]
            if (score > bestScore) {
                bestScore = score
                best = k
            }
        }
        var w = 0.0
        var r = 0.0
        var g = 0.0
        var b = 0.0
        for (k in intArrayOf((best + n - 1) % n, best, (best + 1) % n)) {
            w += weight[k]
            r += sumR[k]
            g += sumG[k]
            b += sumB[k]
        }
        if (w <= 0) return null
        return ((r / w).toInt() shl 16) or ((g / w).toInt() shl 8) or (b / w).toInt()
    }
}
