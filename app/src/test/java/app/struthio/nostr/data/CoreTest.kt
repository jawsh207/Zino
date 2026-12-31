package app.struthio.nostr.data

import app.struthio.nostr.core.replyTags
import app.struthio.nostr.core.Nip19
import app.struthio.nostr.R
import app.struthio.nostr.core.Draft
import app.struthio.nostr.core.Keys
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.LocalSigner
import app.struthio.nostr.core.nowSeconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Core's own logic, run without any relay: private messages, and posts kept for later. */
@RunWith(RobolectricTestRunner::class)
class CoreTest {
    private val core = Core(RuntimeEnvironment.getApplication(), "coretest")
    private val alice = LocalSigner(Keys.generate())
    private val bob = LocalSigner(Keys.generate())
    private val room = roomKey(setOf(alice.pubkey, bob.pubkey))

    @After
    fun tearDown() = core.close()

    /** A rumor from Alice to Bob, sealed and wrapped for Bob. */
    private suspend fun fromAlice(kind: Int, content: String, tags: List<List<String>> = emptyList()) =
        core.wrapFor(Draft(alice.pubkey, nowSeconds(), kind, listOf(listOf("p", bob.pubkey)) + tags, content).toJson(), bob.pubkey, alice)

    @Test
    fun aMessageIsOpenedStoredAndNotOpenedTwice() = runBlocking {
        core.signer.value = bob
        val earlier = "e".repeat(64)
        val wrap = fromAlice(Kind.DM, "hi Bob", listOf(listOf("e", earlier)))
        // The outside reveals only the recipient.
        assertEquals(listOf(listOf("p", bob.pubkey)), wrap.tags)
        assertTrue(wrap.pubkey != alice.pubkey)
        assertEquals(alice.pubkey, core.receiveWrap(wrap))
        val message = core.store.messages(room, 10).single()
        assertEquals("hi Bob", message.content)
        assertEquals(alice.pubkey, message.sender)
        assertEquals(earlier, message.replyTo)
        assertNull(core.receiveWrap(wrap))
        assertEquals(1, core.store.messages(room, 10).size)
    }

    @Test
    fun reactionsInsideWrapsGoOnTheirMessage() = runBlocking {
        core.signer.value = bob
        val target = "f".repeat(64)
        core.receiveWrap(fromAlice(Kind.REACTION, "🔥", listOf(listOf("e", target), listOf("k", "14"))))
        assertEquals("🔥", core.store.dmReactions(room).getValue(target).single().content)
        // A dislike isn't shown.
        core.receiveWrap(fromAlice(Kind.REACTION, "-", listOf(listOf("e", "d".repeat(64)))))
        assertNull(core.store.dmReactions(room)["d".repeat(64)])
    }

    @Test
    fun aWrapForSomeoneElseCannotBeOpened() = runBlocking {
        val carol = LocalSigner(Keys.generate())
        core.signer.value = carol
        assertNull(core.receiveWrap(fromAlice(Kind.DM, "not for Carol")))
        assertTrue(core.store.rooms(carol.pubkey).isEmpty())
    }

    @Test
    fun aPostWithNoConnectionIsKeptAndShown() = runBlocking {
        // The app isn't on screen, so the relays never connect: just like having no network.
        core.signer.value = alice
        val event = core.publish(Draft(alice.pubkey, nowSeconds(), Kind.NOTE, emptyList(), "sent later"))
        assertEquals(1, core.waiting.value)
        assertEquals(event.id, core.store.outgoing().single().first.id)
        delay(500)
        assertNotNull(core.store.event(event.id))
        // Still no connection: trying again keeps it.
        core.sendWaiting()
        assertEquals(1, core.waiting.value)
    }

    @Test
    fun mutedWordsMatchWholeWordsAndHashtagsMatchTagsOrText() {
        val note = { content: String, tags: List<List<String>> ->
            alice.signNow(Draft(alice.pubkey, nowSeconds(), Kind.NOTE, tags, content))
        }
        core.mutedWords.value = setOf("art", "spoiler alert")
        core.mutedTags.value = setOf("politics")
        assertTrue(core.mutedContent(note("I love ART!", emptyList())))
        assertTrue(core.mutedContent(note("Spoiler alert: it ends", emptyList())))
        assertFalse(core.mutedContent(note("let's start", emptyList())))
        assertTrue(core.mutedContent(note("hmm", listOf(listOf("t", "Politics")))))
        assertTrue(core.mutedContent(note("so much #politics today", emptyList())))
        assertFalse(core.mutedContent(note("politics without a tag", emptyList())))
        core.mutedWords.value = emptySet()
        assertFalse(core.mutedContent(note("I love art", emptyList())))
    }

    @Test
    fun repliesHiddenByAMuteAreNotCounted() {
        val note = { kind: Int, text: String, tags: List<List<String>> -> alice.signNow(Draft(alice.pubkey, nowSeconds(), kind, tags, text)) }
        val post = note(Kind.NOTE, "closed testing", emptyList())
        val under = listOf(listOf("e", post.id, "", "root"))
        val spam = note(Kind.NOTE, "free crypto airdrop", under)
        val reply = note(Kind.NOTE, "agreed", under)
        val deeper = note(Kind.NOTE, "same", under + listOf(listOf("e", reply.id, "", "reply")))
        core.store.insert(listOf(post, spam, reply, deeper).map { it to "wss://relay.example" })
        val count = { core.countsOf(listOf(post.id)).getValue(post.id).comments }
        assertEquals(3, count())
        core.mutedWords.value = setOf("airdrop")
        assertEquals(2, count())
        // A muted reply goes with what's under it; muting the whole thread leaves what opening it shows.
        core.mutedThreads.value = setOf(reply.id)
        assertEquals(0, count())
        core.mutedThreads.value = setOf(post.id)
        assertEquals(2, count())
        core.muted.value = setOf(alice.pubkey)
        assertEquals(0, count())
    }

    @Test
    fun mutedThreadsHideTheirPostsAndReplies() = runBlocking {
        core.signer.value = bob
        val note = { kind: Int, tags: List<List<String>> ->
            alice.signNow(Draft(alice.pubkey, nowSeconds(), kind, tags, "hello"))
        }
        val open = note(Kind.NOTE, listOf(listOf("t", "one")))
        val hidden = note(Kind.NOTE, listOf(listOf("t", "two")))
        val other = "a".repeat(64)
        // One thread muted publicly, the other in the list's private part.
        val private = bob.nip44Encrypt("""[["e","${hidden.id}"]]""", bob.pubkey)
        core.applyMutes(bob.signNow(Draft(bob.pubkey, nowSeconds(), Kind.MUTES, listOf(listOf("e", open.id)), private)))
        assertEquals(setOf(open.id, hidden.id), core.mutedThreads.value)
        assertTrue(core.hides(open))
        assertTrue(core.hides(hidden))
        // A reply deep in the thread names the first post as its root.
        assertTrue(core.hides(note(Kind.NOTE, listOf(listOf("e", open.id, "", "root"), listOf("e", other, "", "reply")))))
        assertTrue(core.hides(note(Kind.COMMENT, listOf(listOf("E", hidden.id), listOf("e", other)))))
        assertTrue(core.hides(note(Kind.REACTION, listOf(listOf("e", open.id)))))
        // Other threads, and posts that only mention or quote a muted one, stay.
        assertFalse(core.hides(note(Kind.NOTE, listOf(listOf("e", other, "", "root")))))
        assertFalse(core.hides(note(Kind.NOTE, listOf(listOf("e", open.id, "", "mention")))))
        assertFalse(core.hides(note(Kind.NOTE, listOf(listOf("q", open.id)))))
        // Unmuting elsewhere, with a newer list, brings them back.
        core.applyMutes(bob.signNow(Draft(bob.pubkey, nowSeconds(), Kind.MUTES, emptyList(), "")))
        assertFalse(core.hides(open))
    }

    @Test
    fun unmutingTakesAnEntryOutOfBothPartsAndKeepsTheRest() = runBlocking {
        core.signer.value = bob
        val gone = "a".repeat(64)
        val kept = "b".repeat(64)
        val private = bob.nip44Encrypt("""[["e","$gone"],["word","spoiler"],["p","$kept"],["e","$kept"]]""", bob.pubkey)
        val list = bob.signNow(Draft(bob.pubkey, nowSeconds(), Kind.MUTES, listOf(listOf("e", gone), listOf("p", alice.pubkey)), private))
        val (tags, content) = core.withoutMutes(list, "e") { it == gone }
        assertEquals(listOf(listOf("p", alice.pubkey)), tags)
        assertEquals("""[["word","spoiler"],["p","$kept"],["e","$kept"]]""", bob.nip44Decrypt(content, bob.pubkey))
        // Someone muted only privately; a thread with the same value isn't touched.
        val (people, rest) = core.withoutMutes(list, "p") { it == kept }
        assertEquals(list.tags, people)
        assertEquals("""[["e","$gone"],["word","spoiler"],["e","$kept"]]""", bob.nip44Decrypt(rest, bob.pubkey))
        val words = core.withoutMutes(list, "word") { it == "spoiler" }.second
        assertEquals("""[["e","$gone"],["p","$kept"],["e","$kept"]]""", bob.nip44Decrypt(words, bob.pubkey))
        // Nothing to take out: the encrypted part isn't written again.
        assertEquals(private, core.withoutMutes(list, "e") { it == "c".repeat(64) }.second)
    }

    @Test
    fun aListWithOldEncryptionIsNotChanged() = runBlocking {
        val why = R.string.your_mute_list_uses_an_old_format
        val old = bob.signNow(Draft(bob.pubkey, nowSeconds(), Kind.MUTES, emptyList(), "c2VjcmV0?iv=dmVjdG9y"))
        assertThrows(UserError::class.java) { core.refuseOldFormat(old, why) }
        // Current encryption, no private part and no list at all are fine.
        val private = bob.nip44Encrypt("""[["word","spoiler"]]""", bob.pubkey)
        core.refuseOldFormat(bob.signNow(Draft(bob.pubkey, nowSeconds(), Kind.MUTES, emptyList(), private)), why)
        core.refuseOldFormat(bob.signNow(Draft(bob.pubkey, nowSeconds(), Kind.MUTES, emptyList(), "")), why)
        core.refuseOldFormat(null, why)
    }

    @Test
    fun aMessageFromTheFutureDoesNotHideLaterOnes() = runBlocking {
        core.signer.value = bob
        val future = nowSeconds() + 10 * 365 * 86400L
        val rumor = Draft(alice.pubkey, future, Kind.DM, listOf(listOf("p", bob.pubkey)), "hi from later")
        val seal = alice.signNow(Draft(alice.pubkey, nowSeconds(), Kind.SEAL, emptyList(), alice.nip44Encrypt(rumor.toJson(), bob.pubkey)))
        val outer = LocalSigner(Keys.generate())
        val wrap = outer.signNow(Draft(outer.pubkey, future, Kind.GIFT_WRAP, listOf(listOf("p", bob.pubkey)), outer.nip44Encrypt(seal.toJson(), bob.pubkey)))
        assertEquals(alice.pubkey, core.receiveWrap(wrap))
        assertTrue(core.store.messages(room, 10).single().createdAt <= nowSeconds())
        assertTrue(core.prefs.getLong("dm_since", 0L) <= nowSeconds())
    }

    @Test
    fun aReplyGoesToTheInboxesOfThoseItTags() {
        val list = listOf(listOf("r", "wss://inbox.example", "read"), listOf("r", "wss://both.example"), listOf("r", "wss://outbox.example", "write"))
        core.store.insert(listOf(bob.signNow(Draft(bob.pubkey, 1, Kind.RELAYS, list, "")) to "wss://relay.example"))
        /** An event by Alice tagging Bob. */
        fun tagging(kind: Int) = alice.signNow(Draft(alice.pubkey, 2, kind, listOf(listOf("p", bob.pubkey), listOf("p", "nonsense")), ""))
        assertEquals(setOf("wss://inbox.example", "wss://both.example"), core.inboxesFor(tagging(Kind.NOTE), emptySet()))
        assertEquals(setOf("wss://inbox.example"), core.inboxesFor(tagging(Kind.REACTION), setOf("wss://both.example")))
        // Lists, reports and sealed messages waiting to be sent go nowhere else.
        listOf(Kind.MUTES, Kind.FOLLOWS, Kind.REPORT, Kind.GIFT_WRAP).forEach { assertTrue(core.inboxesFor(tagging(it), emptySet()).isEmpty()) }
    }

    @Test
    fun aBoostOfAMutedPersonIsHidden() {
        val boost = { kind: Int, author: String ->
            alice.signNow(Draft(alice.pubkey, nowSeconds(), kind, listOf(listOf("e", "a".repeat(64)), listOf("p", author)), ""))
        }
        core.muted.value = setOf(bob.pubkey)
        assertTrue(core.hides(boost(Kind.REPOST, bob.pubkey)))
        assertTrue(core.hides(boost(Kind.GENERIC_REPOST, bob.pubkey)))
        assertFalse(core.hides(boost(Kind.REPOST, "c".repeat(64))))
        // A post that only mentions them stays.
        assertFalse(core.hides(boost(Kind.NOTE, bob.pubkey)))
    }

    @Test
    fun aPollCanBeMarkedSensitive() = runBlocking {
        core.signer.value = alice
        val poll = core.postPoll("which?", listOf("one", "two"), multiple = false, endsAt = null, sensitive = true)
        assertTrue(poll.tags.any { it.first() == "content-warning" })
    }

    /** A signer that can be out of reach, like a remote one while Zino is in the background. */
    private class AwaySigner(private val inner: LocalSigner) : app.struthio.nostr.core.Signer by inner {
        var away = true

        override suspend fun nip44Decrypt(payload: String, peer: String, background: Boolean): String =
            if (away) error("away") else inner.nip44Decrypt(payload, peer, background)
    }

    @Test
    fun privateMutesHoldWhileTheSignerIsAway() = runBlocking {
        val signer = AwaySigner(alice)
        core.signer.value = signer
        val list = { person: String, at: Long ->
            val content = runBlocking { alice.nip44Encrypt("""[["p","$person"]]""", alice.pubkey) }
            alice.signNow(Draft(alice.pubkey, at, Kind.MUTES, listOf(listOf("word", "spam")), content))
        }
        val first = list(bob.pubkey, 1000)
        core.store.insert(listOf(first to "wss://r"))
        core.applyMutes(first)
        assertEquals(setOf("spam"), core.mutedWords.value)
        assertTrue(core.muted.value.isEmpty())
        // The signer is back: the private part is opened after all.
        signer.away = false
        core.reopenLists()
        assertEquals(setOf(bob.pubkey), core.muted.value)
        // Away again, as after a restart in the background: what was opened last still holds.
        signer.away = true
        core.muted.value = emptySet()
        core.applyMutes(first)
        assertEquals(setOf(bob.pubkey), core.muted.value)
        // An older list opened late doesn't undo a newer one.
        signer.away = false
        core.store.insert(listOf(list("c".repeat(64), 2000).also { core.applyMutes(it) } to "wss://r"))
        core.applyMutes(first)
        assertFalse(core.muted.value.isEmpty())
        core.reopenLists()
        core.applyMutes(core.store.latest(alice.pubkey, Kind.MUTES)!!)
        assertEquals(setOf("c".repeat(64)), core.muted.value)
    }

    @Test
    fun messagesFromSomeoneMutedAreKeptButNotShown() = runBlocking {
        core.signer.value = bob
        core.muted.value = setOf(alice.pubkey)
        assertEquals(alice.pubkey, core.receiveWrap(fromAlice(Kind.DM, "hello?")))
        assertTrue(core.rooms(bob.pubkey).isEmpty())
        assertTrue(core.unreadRooms(bob.pubkey).isEmpty())
        assertTrue(core.store.messages(room, 10, core.muted.value).isEmpty())
        core.muted.value = emptySet()
        assertEquals("hello?", core.rooms(bob.pubkey).single().last.content)
        assertEquals(mapOf(room to 1), core.unreadRooms(bob.pubkey))
    }

    @Test
    fun unsentTextIsKeptUntilItsGone() {
        core.keepUnsent("chat:x", "half a thought")
        assertEquals("half a thought", core.unsentText("chat:x"))
        assertEquals("", core.unsentText("chat:y"))
        core.keepUnsent("chat:x", "")
        assertEquals("", core.unsentText("chat:x"))
    }

    @Test
    fun changingAListWithoutAnAnswerIsRefused() {
        core.signer.value = alice
        val set = alice.signNow(Draft(alice.pubkey, nowSeconds(), Kind.FOLLOW_SET, listOf(listOf("d", "x"), listOf("title", "Old")), ""))
        core.store.insert(listOf(set to "wss://r"))
        // No relay is connected here, so the copy stored may be old.
        assertThrows(UserError::class.java) { runBlocking { core.setInList("x", "Old", bob.pubkey, true) } }
        assertThrows(UserError::class.java) { runBlocking { core.saveDmRelays(listOf("wss://new.example")) } }
        assertEquals(0, core.store.outgoingCount())
    }

    @Test
    fun aPrivateKeyIsNeverPublished() {
        core.signer.value = alice
        val nsec = Nip19.nsec(Keys.generate())
        assertThrows(UserError::class.java) { runBlocking { core.postNote("my key $nsec") } }
        assertThrows(UserError::class.java) { runBlocking { core.publish(Draft(alice.pubkey, nowSeconds(), Kind.NOTE, listOf(listOf("subject", nsec)), "hi")) } }
        assertEquals(0, core.store.outgoingCount())
    }

    @Test
    fun aPostIsNotBoostedTwice() = runBlocking {
        core.signer.value = alice
        val post = bob.signNow(Draft(bob.pubkey, nowSeconds(), Kind.NOTE, emptyList(), "hello"))
        val boost = alice.signNow(Draft(alice.pubkey, nowSeconds(), Kind.REPOST, listOf(listOf("e", post.id), listOf("p", bob.pubkey)), ""))
        val theirs = bob.signNow(Draft(bob.pubkey, nowSeconds(), Kind.REPOST, listOf(listOf("e", post.id)), ""))
        core.store.insert(listOf(post, boost, theirs).map { it to "wss://relay.example" })
        assertEquals(listOf(boost.id), core.store.myBoosts(post.id, alice.pubkey).map { it.id })
        core.boost(post)
        assertEquals(0, core.store.outgoingCount())
        // Taking it back, as unboost asks relays to.
        val undo = alice.signNow(Draft(alice.pubkey, nowSeconds(), Kind.DELETION, listOf(listOf("e", boost.id), listOf("k", "6")), ""))
        core.store.insert(listOf(undo to "wss://relay.example"))
        assertTrue(core.store.myBoosts(post.id, alice.pubkey).isEmpty())
    }

    @Test
    fun expiredRepliesAreLeftOut() {
        val post = alice.signNow(Draft(alice.pubkey, nowSeconds(), Kind.NOTE, emptyList(), "hello"))
        val reply = { text: String, ends: Long ->
            val tags = listOf(listOf("e", post.id, "", "root"), listOf("p", alice.pubkey), listOf("expiration", ends.toString()))
            bob.signNow(Draft(bob.pubkey, nowSeconds(), Kind.NOTE, tags, text))
        }
        val gone = reply("gone", nowSeconds() - 10)
        val here = reply("here", nowSeconds() + 1000)
        core.store.insert(listOf(post, gone, here).map { it to "wss://relay.example" })
        assertEquals(setOf(post.id, here.id), core.storedThread(post.id, post).map { it.id }.toSet())
        assertEquals(listOf(here.id), core.visibleAlerts(alice.pubkey, 10).map { it.event.id })
    }

    @Test
    fun textCutOffWhileSendingComesBack() {
        core.holdText(Core.NEW_NOTE, "half sent")
        core.holdText("chat:x", "a message")
        core.keepUnsent("chat:x", "typed since")
        val next = Core(RuntimeEnvironment.getApplication(), "coretest")
        assertEquals("half sent", next.noteDraft())
        assertEquals("a message\n\ntyped since", next.unsentText("chat:x"))
        next.close()
    }

    @Test
    fun sentTextIsForgottenOnceTheOutboxHasIt() = runBlocking {
        core.signer.value = alice
        core.holdText(Core.NEW_NOTE, "sent later")
        core.sendHeld(Core.NEW_NOTE) { core.postNote("sent later") }
        assertEquals(1, core.store.outgoingCount())
        assertEquals(1, core.waiting.value)
        val next = Core(RuntimeEnvironment.getApplication(), "coretest")
        assertEquals("", next.noteDraft())
        next.close()
    }

    @Test
    fun anAccountNamedWithAPrivateKeyIsNotMade() {
        assertThrows(UserError::class.java) { runBlocking { core.createAccount(Nip19.nsec(Keys.generate())) } }
        assertNull(core.signer.value)
    }

    @Test
    fun aPostGivenUpOnComesBackAsText() = runBlocking {
        core.signer.value = alice
        val post = core.postNote("never sent")
        val under = bob.signNow(Draft(bob.pubkey, nowSeconds(), Kind.NOTE, emptyList(), "hello"))
        val answer = core.reply(under, "nor this")
        delay(500)
        assertNotNull(core.store.event(post.id))
        core.giveUp(post, "blocked: no")
        core.giveUp(answer, "blocked: no")
        assertNull(core.store.event(post.id))
        assertEquals(0, core.store.outgoingCount())
        assertEquals("never sent", core.noteDraft())
        assertEquals("nor this", core.unsentText("reply:${under.id}"))
        assertNotNull(core.gaveUp.value)
        core.gaveUpSeen()
        assertNull(core.gaveUp.value)
    }

    @Test
    fun markingAllReadNeverReachesPastNow() = runBlocking {
        core.prefs.edit().putLong("alerts_read", nowSeconds() + 86400 * 365).apply()
        val next = Core(RuntimeEnvironment.getApplication(), "coretest")
        assertTrue(next.prefs.getLong("alerts_read", 0) <= nowSeconds())
        val note = bob.signNow(Draft(bob.pubkey, nowSeconds() + 86400, Kind.NOTE, listOf(listOf("p", alice.pubkey)), "from tomorrow"))
        next.store.insert(listOf(note to "wss://relay.example"))
        next.readAllAlerts(alice.pubkey)
        delay(500)
        assertTrue(next.prefs.getLong("alerts_read", 0) <= nowSeconds())
        next.close()
    }

    @Test
    fun aBusyThreadStillReachesWhoYouAnswerAndWhoYouName() {
        val crowd = (0 until 40).map { it.toString(16).padStart(64, '0') }
        val post = bob.signNow(Draft(bob.pubkey, 2, Kind.NOTE, crowd.map { listOf("p", it) }, "hi all"))
        val named = LocalSigner(Keys.generate())
        for ((who, relay) in listOf(bob to "wss://bob.example", named to "wss://named.example")) {
            core.store.insert(listOf(who.signNow(Draft(who.pubkey, 1, Kind.RELAYS, listOf(listOf("r", relay, "read")), "")) to "wss://relay.example"))
        }
        val tags = replyTags(post, "", alice.pubkey, listOf(named.pubkey)).second
        val reply = alice.signNow(Draft(alice.pubkey, 3, Kind.NOTE, tags, "hello"))
        assertEquals(setOf("wss://bob.example", "wss://named.example"), core.inboxesFor(reply, emptySet()))
    }
}
