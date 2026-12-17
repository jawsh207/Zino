package app.struthio.nostr.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** The order a thread is read in, and that no reply is left out of it. */
class ThreadOrderTest {
    private val signer = LocalSigner(Keys.generate())
    private val missing = "a".repeat(64)

    /** A note answering [parent] in the thread started by [root]. */
    private fun reply(text: String, root: String, parent: String = root) =
        signer.signNow(Draft(signer.pubkey, 1, Kind.NOTE, listOf(listOf("e", root, "", "root"), listOf("e", parent, "", "reply")), text))

    @Test
    fun repliesComeUnderWhatTheyAnswer() {
        val root = signer.signNow(Draft(signer.pubkey, 1, Kind.NOTE, emptyList(), "root"))
        val first = reply("first", root.id)
        val second = reply("second", root.id)
        val under = reply("under first", root.id, first.id)
        assertEquals(
            listOf("root" to 0, "first" to 1, "under first" to 2, "second" to 1),
            threadOrder(listOf(root, first, second, under), root.id).map { it.first.content to it.second },
        )
    }

    @Test
    fun repliesUnderSomethingMissingKeepTheirOwnReplies() {
        val root = signer.signNow(Draft(signer.pubkey, 1, Kind.NOTE, emptyList(), "root"))
        val orphan = reply("orphan", root.id, missing)
        val under = reply("under orphan", root.id, orphan.id)
        assertEquals(
            listOf("root" to 0, "orphan" to 1, "under orphan" to 2),
            threadOrder(listOf(root, under, orphan), root.id).map { it.first.content to it.second },
        )
    }

    @Test
    fun aThreadWhoseStartIsMissingStillShowsItsReplies() {
        val first = reply("first", missing)
        assertEquals(listOf("first" to 1), threadOrder(listOf(first), missing).map { it.first.content to it.second })
    }
}
