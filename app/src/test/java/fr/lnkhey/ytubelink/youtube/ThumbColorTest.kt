package fr.lnkhey.ytubelink.youtube

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dominant colour of thumbnails (pure computation, no network). */
class ThumbColorTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun image(vararg parts: Pair<Int, Int>): IntArray {
        val out = ArrayList<Int>()
        for ((color, count) in parts) repeat(count) { out.add(color) }
        return out.toIntArray()
    }

    @Test
    fun picksTheMainVividColor() {
        // Mostly black, a large red area and a bit of blue: red wins.
        val px = image(rgb(5, 5, 5) to 500, rgb(220, 30, 40) to 300, rgb(30, 60, 200) to 100)
        val c = ThumbColor.dominant(px)!!
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        assertTrue("red expected, got ${Integer.toHexString(c)}", r > 180 && g < 80 && b < 80)
    }

    @Test
    fun nearbyHuesAddUp() {
        // Two close greens beat a single, slightly bigger orange.
        val px = image(rgb(40, 200, 60) to 150, rgb(60, 210, 40) to 150, rgb(240, 140, 20) to 200)
        val c = ThumbColor.dominant(px)!!
        val g = (c shr 8) and 0xFF
        val r = (c shr 16) and 0xFF
        assertTrue("green expected, got ${Integer.toHexString(c)}", g > 150 && r < 120)
    }

    @Test
    fun dullImageGivesNothing() {
        val px = image(rgb(0, 0, 0) to 400, rgb(128, 128, 128) to 400, rgb(250, 250, 250) to 200)
        assertNull(ThumbColor.dominant(px))
        assertNull(ThumbColor.dominant(IntArray(0)))
    }
}
