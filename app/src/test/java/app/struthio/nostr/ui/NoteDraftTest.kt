package app.struthio.nostr.ui

import app.struthio.nostr.core.Nip19
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Mentions in text being written: who each @name is, and that a saved draft remembers it. */
@RunWith(RobolectricTestRunner::class)
class NoteDraftTest {
    private val ann = "a".repeat(64)
    private val other = "b".repeat(64)

    /** A person as finalText links them, without relays. */
    private fun link(pubkey: String) = "nostr:" + Nip19.nprofile(pubkey, emptyList())

    /** Types [text] at the end, as the keyboard would. */
    private fun NoteDraft.type(text: String) {
        val all = value.text + text
        value = androidx.compose.ui.text.input.TextFieldValue(all, androidx.compose.ui.text.TextRange(all.length))
    }

    @Test
    fun twoPeopleWithOneNameAreEachMentioned() {
        val draft = NoteDraft()
        draft.type("hi @an")
        draft.choose("Ann Lee", ann)
        draft.type("and @an")
        draft.choose("Ann Lee", other)
        assertEquals("hi @Ann_Lee and @Ann_Lee_2 ", draft.value.text)
        assertEquals("hi ${link(ann)} and ${link(other)}", draft.finalText { emptyList() })
    }

    @Test
    fun aNameOnlyCountsAsAWordOfItsOwn() {
        val draft = NoteDraft()
        draft.type("@an")
        draft.choose("ann", ann)
        draft.type("write to me@ann.example or @annabel, not @ann's")
        assertEquals("${link(ann)} write to me@ann.example or @annabel, not ${link(ann)}'s", draft.finalText { emptyList() })
    }

    @Test
    fun aSavedDraftKeepsItsMentions() {
        val draft = NoteDraft()
        draft.type("hi @an")
        draft.choose("ann", ann)
        draft.type("!")
        val stored = draft.stored()
        val again = NoteDraft(stored) { "Ann Lee" }
        assertEquals("hi @Ann_Lee !", again.value.text)
        assertEquals("hi ${link(ann)} !", again.finalText { emptyList() })
        assertEquals(stored, again.stored())
        // Without a stored name, the start of the npub stands in.
        assertEquals("hi @${Nip19.npub(ann).take(12)} !", NoteDraft(stored).value.text)
    }

    @Test
    fun aReplyThatFailsComesBackBeforeWhatWasTypedSince() {
        val draft = NoteDraft()
        draft.type("@an")
        draft.choose("ann", ann)
        val undo = draft.take()
        assertEquals("", draft.value.text)
        draft.type("next")
        undo()
        assertEquals("${link(ann)} \nnext", draft.finalText { emptyList() })
    }
}
