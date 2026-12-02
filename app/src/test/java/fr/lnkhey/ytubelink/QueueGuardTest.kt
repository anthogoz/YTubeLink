package fr.lnkhey.ytubelink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Did the TV move on by itself (autoplay) or did someone choose another video? */
class QueueGuardTest {
    @Test
    fun endedJustBefore() {
        assertTrue(QueueGuard.leftAtEnd(0, 0.0, 2_000))
    }

    @Test
    fun endedLongAgoIsAChoice() {
        // The TV stayed on the end screen, then someone picked a video.
        assertFalse(QueueGuard.leftAtEnd(0, 0.0, 120_000))
    }

    @Test
    fun lastSecondsOfTheVideo() {
        assertTrue(QueueGuard.leftAtEnd(1, 3.0, 1_000))
        assertTrue(QueueGuard.leftAtEnd(3, 0.5, 1_000))
    }

    @Test
    fun middleOfTheVideoIsAChoice() {
        assertFalse(QueueGuard.leftAtEnd(1, 95.0, 1_000))
    }

    @Test
    fun pausedOrNothingIsAChoice() {
        assertFalse(QueueGuard.leftAtEnd(2, 1.0, 1_000))
        assertFalse(QueueGuard.leftAtEnd(-1, 0.0, 1_000))
    }
}
