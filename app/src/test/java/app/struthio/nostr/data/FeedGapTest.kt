package app.struthio.nostr.data

import app.struthio.nostr.net.Completeness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When a feed thinks a relay left posts out. */
class FeedGapTest {
    /** A relay's answer of posts at these times, to a feed complete up to [top]. */
    private fun answer(top: Long?, times: List<Long>, hint: Completeness? = null): Pair<Long, Long>? {
        val stream = Feed.Stream(top)
        stream.asked()
        times.forEach(stream::saw)
        stream.hint = hint
        return stream.answered()
    }

    @Test
    fun aFullAnswerThatStopsShortLeavesAGap() {
        assertEquals(1_000L to 100L, answer(100, (1_000L until 1_050L).toList()))
    }

    @Test
    fun aShortAnswerIsAllThereIs() {
        assertNull(answer(100, listOf(1_000, 1_001, 1_002)))
        assertNull(answer(100, emptyList()))
    }

    @Test
    fun anAnswerReachingWhatIsStoredLeavesNoGap() {
        assertNull(answer(1_000, (990L until 1_040L).toList()))
        assertNull(answer(null, (1_000L until 1_050L).toList()))
    }

    @Test
    fun theRelaysOwnWordCounts() {
        assertNull(answer(100, (1_000L until 1_050L).toList(), Completeness.FINISHED))
        assertEquals(1_000L to 100L, answer(100, listOf(1_000, 1_001), Completeness.MORE))
    }

    @Test
    fun aReconnectIsJudgedOnItsOwn() {
        val stream = Feed.Stream(100)
        stream.asked()
        (1_000L until 1_050L).forEach(stream::saw)
        stream.answered()
        // Live posts, then the connection drops and a few newer ones follow.
        repeat(60) { stream.saw(2_000L + it) }
        stream.asked()
        stream.saw(System.currentTimeMillis() / 1000 + 5)
        assertNull(stream.answered())
    }
}
