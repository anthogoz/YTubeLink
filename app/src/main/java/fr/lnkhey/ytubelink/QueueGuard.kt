package fr.lnkhey.ytubelink

/**
 * Tells apart the TV moving on by itself (end of a video, then its autoplay or
 * its own "next") from someone choosing another video on the TV.
 */
object QueueGuard {
    /**
     * Did the TV leave the previous video at its end? [state]: its last known
     * state; [left]: seconds that were left in it; [sinceUpdate]: milliseconds
     * since the TV last told us about it.
     */
    fun leftAtEnd(state: Int, left: Double, sinceUpdate: Long): Boolean = when (state) {
        0 -> sinceUpdate < 20_000 // ended just before
        1, 3 -> left < 10 // was playing its last seconds
        else -> false // paused or nothing: a choice, not the end
    }
}
