package app.struthio.nostr.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageSizeTest {
    @Test
    fun ordinaryPicturesAreShrunkByWidthOnly() {
        assertEquals(1, sampleSize(1000, 800, 900))
        assertEquals(4, sampleSize(4000, 3000, 1000))
    }

    @Test
    fun aHugeTallPictureIsShrunkUntilItCanBeDrawn() {
        val sample = sampleSize(1500, 65_000, 1080)
        assertTrue((1500L / sample) * (65_000L / sample) <= 24_000_000L)
        assertEquals(1, sampleSize(-1, -1, 100))
    }
}
