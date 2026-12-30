package app.struthio.nostr.data

import app.struthio.nostr.core.nowSeconds
import org.robolectric.RuntimeEnvironment
import app.struthio.nostr.R
import app.struthio.nostr.str
import app.struthio.nostr.core.Draft
import app.struthio.nostr.core.Event
import app.struthio.nostr.core.Keys
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.LocalSigner
import app.struthio.nostr.core.Nip19
import app.struthio.nostr.core.answers
import app.struthio.nostr.core.takenOverAddress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The database: what it keeps, replaces, deletes and counts. */
@RunWith(RobolectricTestRunner::class)
class StoreTest {
    private val store = Store(RuntimeEnvironment.getApplication(), "test.db")
    private val alice = LocalSigner(Keys.generate())
    private val bob = LocalSigner(Keys.generate())

    @After
    fun tearDown() = store.close()

    /** A signed event by [who]. */
    private fun event(who: LocalSigner, kind: Int, at: Long, content: String = "", tags: List<List<String>> = emptyList()): Event =
        who.signNow(Draft(who.pubkey, at, kind, tags, content))

    /** Stores events as if from a relay, and returns the new ones. */
    private fun insert(vararg events: Event) = store.insert(events.map { it to "wss://relay.example" })

    @Test
    fun onlyTheNewestReplaceableEventIsKept() {
        val old = event(alice, Kind.FOLLOWS, 100)
        val new = event(alice, Kind.FOLLOWS, 200)
        assertEquals(2, insert(old, new).size)
        assertEquals(new.id, store.latest(alice.pubkey, Kind.FOLLOWS)?.id)
        assertTrue(insert(event(alice, Kind.FOLLOWS, 150)).isEmpty())
        assertEquals(new.id, store.latest(alice.pubkey, Kind.FOLLOWS)?.id)
        assertNull(store.event(old.id))
    }

    @Test
    fun addressableEventsAreReplacedPerIdentifier() {
        val a1 = event(alice, Kind.ARTICLE, 100, "first", listOf(listOf("d", "a")))
        val b1 = event(alice, Kind.ARTICLE, 100, "other", listOf(listOf("d", "b")))
        val a2 = event(alice, Kind.ARTICLE, 200, "second", listOf(listOf("d", "a")))
        insert(a1, b1, a2)
        assertEquals("second", store.address(Kind.ARTICLE, alice.pubkey, "a")?.content)
        assertEquals("other", store.address(Kind.ARTICLE, alice.pubkey, "b")?.content)
    }

    @Test
    fun giftWrapsAreNeverStored() {
        assertTrue(insert(event(alice, Kind.GIFT_WRAP, 100, "sealed", listOf(listOf("p", bob.pubkey)))).isEmpty())
    }

    @Test
    fun onlyTheAuthorCanDelete() {
        val note = event(alice, Kind.NOTE, 100, "hello")
        insert(note)
        insert(event(bob, Kind.DELETION, 200, tags = listOf(listOf("e", note.id))))
        assertNotNull(store.event(note.id))
        insert(event(alice, Kind.DELETION, 300, tags = listOf(listOf("e", note.id))))
        assertNull(store.event(note.id))
    }

    @Test
    fun aDeletedEventDoesNotComeBack() {
        val note = event(alice, Kind.NOTE, 100, "regret")
        insert(event(alice, Kind.DELETION, 200, tags = listOf(listOf("e", note.id))))
        assertTrue(insert(note).isEmpty())
        assertNull(store.event(note.id))
        // Someone else's deletion doesn't hold back the author's note.
        val other = event(bob, Kind.NOTE, 100, "fine")
        insert(event(alice, Kind.DELETION, 200, tags = listOf(listOf("e", other.id))))
        assertEquals(1, insert(other).size)
    }

    @Test
    fun repliesAndReactionsAreCounted() {
        val note = event(alice, Kind.NOTE, 100, "hello")
        val reply = event(bob, Kind.NOTE, 110, "hi", listOf(listOf("e", note.id, "", "root"), listOf("p", alice.pubkey)))
        val like = event(bob, Kind.REACTION, 120, "+", listOf(listOf("e", note.id), listOf("p", alice.pubkey)))
        val dislike = event(alice, Kind.REACTION, 130, "-", listOf(listOf("e", note.id)))
        insert(note, reply, like, dislike)
        val stats = store.stats(listOf(note.id), bob.pubkey).getValue(note.id)
        assertEquals(1, stats.comments)
        assertEquals(1, stats.reactions)
        assertTrue(stats.mineReacted)
        assertEquals(listOf(reply.id), store.thread(note.id).map { it.id } - note.id)
    }

    @Test
    fun commentsCountEveryReplyTheThreadShows() {
        val note = event(alice, Kind.NOTE, 100, "hello")
        val reply = event(bob, Kind.NOTE, 110, "hi", listOf(listOf("e", note.id, "", "root")))
        val again = event(bob, Kind.NOTE, 120, "hi again", listOf(listOf("e", note.id, "", "root")))
        // Names only what it answers, as some apps do, so its root isn't the thread's.
        val misplaced = event(bob, Kind.NOTE, 130, "me too", listOf(listOf("e", reply.id, "", "reply")))
        val under = event(alice, Kind.NOTE, 140, "ok", listOf(listOf("e", misplaced.id, "", "root")))
        insert(note, reply, again, misplaced, under)
        assertEquals(listOf(note, reply, again, misplaced, under).map { it.id }, store.thread(note.id).map { it.id })
        val stats = store.stats(listOf(note.id, reply.id, again.id), null)
        assertEquals(4, stats.getValue(note.id).comments)
        assertEquals(2, stats.getValue(reply.id).comments)
        assertEquals(0, stats.getValue(again.id).comments)
        assertEquals(3, store.stats(listOf(note.id), null) { _, e -> e.id == again.id }.getValue(note.id).comments)
    }

    @Test
    fun mutedPeopleAreNotCounted() {
        val note = event(alice, Kind.NOTE, 100, "hello")
        insert(note, event(bob, Kind.REACTION, 120, "+", listOf(listOf("e", note.id))), event(bob, Kind.REPOST, 130, "", listOf(listOf("e", note.id))))
        val stats = store.stats(listOf(note.id), null, setOf(bob.pubkey, "not a key')")).getValue(note.id)
        assertEquals(0, stats.reactions)
        assertEquals(0, stats.boosts)
        assertTrue(stats.top.isEmpty())
    }

    @Test
    fun commentsNamingOnlyAnArticlesAddressAreCounted() {
        val article = event(alice, Kind.ARTICLE, 100, "text", listOf(listOf("d", "a")))
        val address = "${Kind.ARTICLE}:${alice.pubkey}:a"
        insert(
            article,
            event(bob, Kind.COMMENT, 110, "by address", listOf(listOf("A", address), listOf("a", address))),
            event(bob, Kind.COMMENT, 120, "by both", listOf(listOf("E", article.id), listOf("A", address), listOf("e", article.id), listOf("a", address))),
        )
        assertEquals(2, store.stats(listOf(article.id), null).getValue(article.id).comments)
        assertEquals(3, store.thread(article.id, address).size)
    }

    @Test
    fun aCommentOnAnAppListingShowsTheListing() {
        val listing = event(alice, Kind.APP_LISTING, 200, "A launcher", listOf(listOf("d", "app.loom"), listOf("name", "Loom")))
        val address = "${Kind.APP_LISTING}:${alice.pubkey}:app.loom"
        // Names the version before the last edit, which relays no longer have.
        val old = "1".repeat(64)
        val comment = event(
            bob, Kind.COMMENT, 110, "I need to check this out.",
            listOf(listOf("E", old), listOf("A", address), listOf("e", old), listOf("a", address), listOf("p", alice.pubkey)),
        )
        insert(listing, comment)
        assertEquals(listOf(listing.id), store.thread(listing.id, address).map { it.id })
        assertTrue(answers(comment, listing))
        assertEquals(listing.id, store.subject(comment)?.id)
        val alert = store.alerts(alice.pubkey, emptySet(), 10).single()
        assertEquals("Loom", alert.about)
    }

    @Test
    fun repliesUnderAPostThatHasNotArrivedAreCounted() {
        val x = "1".repeat(64)
        val y = event(bob, Kind.NOTE, 110, "y", listOf(listOf("e", x, "", "root")))
        val z = event(bob, Kind.NOTE, 120, "z", listOf(listOf("e", x, "", "root"), listOf("e", y.id, "", "reply")))
        insert(y, z)
        assertEquals(2, store.stats(listOf(x), null).getValue(x).comments)
    }

    @Test
    fun repliesAndReactionsNotifyThePersonTagged() {
        val note = event(alice, Kind.NOTE, 100, "hello")
        insert(note, event(bob, Kind.REACTION, 120, "+", listOf(listOf("e", note.id), listOf("p", alice.pubkey))))
        val alerts = store.alerts(alice.pubkey, emptySet(), 10)
        assertEquals(1, alerts.size)
        assertEquals(bob.pubkey, alerts[0].actor)
        assertTrue(store.alerts(alice.pubkey, setOf(bob.pubkey), 10).isEmpty())
    }

    @Test
    fun aListingTakenOverByItsDeveloperIsStillFound() {
        val listing = event(alice, Kind.APP_LISTING, 100, "A launcher", listOf(listOf("d", "app.loom"), listOf("name", "Loom")))
        // The address has the key of whoever listed the app first; P says whose it is.
        val old = "${Kind.APP_LISTING}:${bob.pubkey}:app.loom"
        val people = listOf(listOf("P", alice.pubkey), listOf("p", alice.pubkey))
        val comment = event(bob, Kind.COMMENT, 110, "hi", listOf(listOf("A", old), listOf("a", old)) + people)
        insert(listing, comment)
        assertEquals(listing.id, store.subject(comment)?.id)
        assertTrue(answers(comment, listing))
        // Only listings change hands like this: an article under another key is another article.
        val article = "${Kind.ARTICLE}:${bob.pubkey}:x"
        assertNull(takenOverAddress(event(bob, Kind.COMMENT, 120, "hi", listOf(listOf("A", article)) + people), article))
    }

    @Test
    fun aTagAloneIsNotAMention() {
        val carol = LocalSigner(Keys.generate())
        val root = event(carol, Kind.NOTE, 100, "start")
        val mine = event(alice, Kind.NOTE, 110, "hi", listOf(listOf("e", root.id, "", "root")))
        val tags = listOf(listOf("e", root.id, "", "root"), listOf("p", carol.pubkey), listOf("p", alice.pubkey))
        insert(
            root, mine,
            event(bob, Kind.NOTE, 121, "for carol", tags),
            event(bob, Kind.NOTE, 122, "ask nostr:${Nip19.npub(alice.pubkey)}", tags),
            event(bob, Kind.NOTE, 123, "for alice", tags + listOf(listOf("e", mine.id, "", "reply"))),
            event(bob, Kind.NOTE, 124, "look", listOf(listOf("q", mine.id), listOf("p", alice.pubkey))),
            event(bob, Kind.NOTE, 125, "hello all", listOf(listOf("p", alice.pubkey))),
        )
        val alerts = store.alerts(alice.pubkey, emptySet(), 10)
        assertEquals(setOf("for carol", "hello all"), alerts.filter { it.aside }.map { it.event.content }.toSet())
        val ties = alerts.associate { it.event.content.take(9) to it.tie }
        assertEquals(
            mapOf("hello all" to Tie.TAG, "look" to Tie.QUOTE, "for alice" to Tie.REPLY, "ask nostr" to Tie.MENTION, "for carol" to Tie.THREAD),
            ties,
        )
    }

    @Test
    fun notesCanBeSearched() {
        insert(event(alice, Kind.NOTE, 100, "ostriches run fast"), event(alice, Kind.NOTE, 101, "something else"))
        assertEquals(listOf("ostriches run fast"), store.searchNotes("ostrich", 10).map { it.content })
    }

    @Test
    fun messagesKeepTheirRepliesAndReactions() {
        val room = roomKey(setOf(alice.pubkey, bob.pubkey))
        val first = "a".repeat(64)
        val second = "b".repeat(64)
        store.addDm(Dm(first, room, alice.pubkey, 100, "hi", null))
        store.addDm(Dm(second, room, bob.pubkey, 110, "hello", null))
        // Read again later, the second message turns out to be a reply.
        store.addDm(Dm(second, room, bob.pubkey, 110, "hello", null, replyTo = first))
        store.addDmReaction(room, DmReaction("c".repeat(64), first, bob.pubkey, "💜", 120))
        val messages = store.messages(room, 10)
        assertEquals(2, messages.size)
        assertEquals(first, messages.first { it.id == second }.replyTo)
        assertEquals("💜", store.dmReactions(room).getValue(first).single().content)
        assertEquals(mapOf(room to 1), store.unreadRooms(alice.pubkey, 0))
        store.markRead("room:$room", 110)
        assertTrue(store.unreadRooms(alice.pubkey, 0).isEmpty())
        assertEquals(room, store.rooms(alice.pubkey).single().key)
    }

    @Test
    fun deletingByAddressRemovesOlderVersionsOnly() {
        val set = event(alice, Kind.FOLLOW_SET, 100, tags = listOf(listOf("d", "friends"), listOf("p", bob.pubkey)))
        insert(set)
        val address = "${Kind.FOLLOW_SET}:${alice.pubkey}:friends"
        // Someone else can't delete it.
        insert(event(bob, Kind.DELETION, 150, tags = listOf(listOf("a", address))))
        assertNotNull(store.address(Kind.FOLLOW_SET, alice.pubkey, "friends"))
        insert(event(alice, Kind.DELETION, 200, tags = listOf(listOf("a", address))))
        assertNull(store.address(Kind.FOLLOW_SET, alice.pubkey, "friends"))
        // The old version arriving again stays gone; a newer one is a fresh start.
        assertTrue(insert(set).isEmpty())
        insert(event(alice, Kind.FOLLOW_SET, 300, tags = listOf(listOf("d", "friends"))))
        assertNotNull(store.address(Kind.FOLLOW_SET, alice.pubkey, "friends"))
    }

    @Test
    fun highlightsOfYourPostsAreNotifications() {
        val note = event(alice, Kind.NOTE, 100, "Something worth quoting")
        insert(note)
        val highlight = event(bob, Kind.HIGHLIGHT, 200, "worth quoting", listOf(listOf("e", note.id), listOf("p", alice.pubkey, "", "author")))
        insert(highlight)
        val alert = store.alerts(alice.pubkey, emptySet(), 10).single()
        assertEquals(highlight.id, alert.event.id)
        assertEquals(highlight.id, alert.target)
    }

    @Test
    fun theNewestChatNameCounts() {
        val room = roomKey(setOf(alice.pubkey, bob.pubkey))
        store.addDm(Dm("a".repeat(64), room, bob.pubkey, 100, "hi", null))
        assertNull(store.rooms(alice.pubkey).single().subject)
        store.setRoomSubject(room, "Trip", 200)
        // An older name arriving late doesn't replace a newer one.
        store.setRoomSubject(room, "Old", 150)
        assertEquals("Trip", store.roomSubject(room))
        store.setRoomSubject(room, "Trip 2", 300)
        assertEquals("Trip 2", store.rooms(alice.pubkey).single().subject)
    }

    @Test
    fun wrapsAreOpenedOnce() {
        assertFalse(store.hasWrap("w"))
        store.addWrap("w")
        assertTrue(store.hasWrap("w"))
        store.forgetOpenedWraps()
        assertFalse(store.hasWrap("w"))
    }

    @Test
    fun theOutboxKeepsEventsUntilSentOrTooOld() {
        val first = event(alice, Kind.NOTE, 100, "one")
        val second = event(alice, Kind.NOTE, 101, "two")
        store.queueOutgoing(first, setOf("wss://a.example", "wss://b.example"), now = 1_000)
        store.queueOutgoing(second, setOf("wss://a.example"), now = 2_000)
        assertEquals(2, store.outgoingCount())
        val waiting = store.outgoing()
        assertEquals(listOf(first.id, second.id), waiting.map { it.first.id })
        assertEquals(setOf("wss://a.example", "wss://b.example"), waiting[0].second)
        assertTrue(waiting[0].first.isValid())
        store.removeOutgoing(first.id)
        assertEquals(1, store.outgoingCount())
        assertEquals(1, store.dropOutgoingBefore(3_000))
        assertEquals(0, store.outgoingCount())
    }

    @Test
    fun signingOutEmptiesEverything() {
        insert(event(alice, Kind.NOTE, 100, "hello"))
        store.queueOutgoing(event(alice, Kind.NOTE, 101, "later"), setOf("wss://a.example"), 1)
        store.clearAll()
        assertTrue(store.searchNotes("hello", 10).isEmpty())
        assertEquals(0, store.outgoingCount())
    }

    @Test
    fun pruningDropsOldStrangersButKeepsYoursAndBookmarks() {
        val old = (1..4).map { event(bob, Kind.NOTE, it * 100L, "bob $it") }
        val mine = event(alice, Kind.NOTE, 50, "mine")
        val saved = event(bob, Kind.NOTE, 60, "saved")
        val picture = event(bob, Kind.PICTURE, 70, "picture")
        val list = event(alice, Kind.BOOKMARKS, 500, tags = listOf(listOf("e", saved.id)))
        insert(*old.toTypedArray(), mine, saved, picture, list)
        store.prune(alice.pubkey, keep = 2)
        assertNull(store.event(old[0].id))
        assertNull(store.event(old[1].id))
        assertNull(store.event(picture.id))
        assertNotNull(store.event(old[2].id))
        assertNotNull(store.event(mine.id))
        assertNotNull(store.event(saved.id))
        assertTrue(store.searchNotes("bob", 10).none { it.id == old[0].id })
    }

    @Test
    fun pruningKeepsRecentPostsByPeopleYouFollow() {
        val now = System.currentTimeMillis() / 1000
        val carol = LocalSigner(Keys.generate())
        val dave = LocalSigner(Keys.generate())
        val followed = event(bob, Kind.NOTE, now - 10 * 86400, "followed")
        val ancient = event(bob, Kind.NOTE, now - 200 * 86400, "ancient")
        val stranger = event(dave, Kind.NOTE, now - 9 * 86400, "stranger")
        insert(followed, ancient, stranger, event(carol, Kind.NOTE, now - 5 * 86400), event(carol, Kind.NOTE, now - 86400))
        store.setFollows(listOf(bob.pubkey))
        store.prune(alice.pubkey, keep = 1)
        assertNotNull(store.event(followed.id))
        assertNull(store.event(ancient.id))
        assertNull(store.event(stranger.id))
    }

    @Test
    fun spaceComesBackAfterACleanup() {
        val text = "x".repeat(2000)
        insert(*(1..600).map { event(bob, Kind.NOTE, it.toLong(), "$text $it") }.toTypedArray())
        assertEquals(0L, store.compactIfWasteful(minFree = Long.MAX_VALUE))
        val path = store.readableDatabase.path
        val full = java.io.File(path).length()
        store.clearAll()
        // Android's SQLite trims the file as rows go (auto-vacuum); compacting covers the rest.
        store.compactIfWasteful(minFree = 1)
        assertTrue(java.io.File(path).length() < full / 4)
        assertEquals(0L, store.compactIfWasteful(minFree = 1))
    }

    @Test
    fun aChatWithSomethingThatIsNotAKeyIsLeftOut() {
        val good = roomKey(setOf(alice.pubkey, bob.pubkey))
        store.addDm(Dm("1".repeat(64), good, bob.pubkey, 100, "hi"))
        store.addDm(Dm("2".repeat(64), roomKey(setOf(alice.pubkey, "hello")), bob.pubkey, 200, "boo"))
        assertEquals(listOf(good), store.rooms(alice.pubkey).map { it.key })
        assertEquals(setOf(good), store.unreadRooms(alice.pubkey, 0).keys)
    }

    @Test
    fun aReactionToSomethingThatIsNotAPostHasNothingToOpen() {
        insert(event(bob, Kind.REACTION, 100, "+", listOf(listOf("e", "nonsense"), listOf("p", alice.pubkey))))
        assertNull(store.alerts(alice.pubkey, emptySet(), 10).single().target)
    }

    @Test
    fun pruningKeepsPrivateBookmarks() {
        val saved = event(bob, Kind.NOTE, 100, "saved")
        val other = event(bob, Kind.NOTE, 101, "other")
        insert(saved, other, event(bob, Kind.NOTE, 200, "a"), event(bob, Kind.NOTE, 201, "b"), event(bob, Kind.NOTE, 202, "c"))
        store.prune(alice.pubkey, keep = 2, saved = listOf(saved.id))
        assertNotNull(store.event(saved.id))
        assertNull(store.event(other.id))
    }

    @Test
    fun aLightningAddressThatCouldNotBeAskedIsTriedAgainSoon() {
        val now = 10_000_000L
        val note = event(alice, Kind.NOTE, 100)
        val request = event(bob, Kind.ZAP_REQUEST, 100, "", listOf(listOf("p", alice.pubkey), listOf("e", note.id)))
        val receipt = event(
            LocalSigner(Keys.generate()), Kind.ZAP_RECEIPT, 101, "",
            listOf(listOf("p", alice.pubkey), listOf("e", note.id), listOf("bolt11", "lnbc10u1xyz"), listOf("description", request.toJson())),
        )
        insert(note, receipt)
        assertEquals(listOf(alice.pubkey), store.unresolvedRecipients(listOf(note.id), now))
        store.retryProvider(alice.pubkey, now)
        assertTrue(store.unresolvedRecipients(listOf(note.id), now + 60).isEmpty())
        assertEquals(listOf(alice.pubkey), store.unresolvedRecipients(listOf(note.id), now + 3700))
        // A key already known survives a failed check.
        store.setProvider(alice.pubkey, receipt.pubkey, now)
        store.retryProvider(alice.pubkey, now)
        assertEquals(1_000_000L, store.stats(listOf(note.id), null).getValue(note.id).zapMsats)
    }

    @Test
    fun onlyUnreadNotificationsAreAskedFor() {
        val tag = listOf(listOf("p", alice.pubkey))
        val old = event(bob, Kind.NOTE, 100, "old", tag)
        val opened = event(bob, Kind.NOTE, 300, "opened", tag)
        val new = event(bob, Kind.NOTE, 400, "new", tag)
        insert(old, opened, new)
        store.markRead(opened.id, 500)
        assertEquals(3, store.alerts(alice.pubkey, emptySet(), 10).size)
        assertEquals(listOf(new.id), store.alerts(alice.pubkey, emptySet(), 10, unreadSince = 200).map { it.event.id })
    }

    @Test
    fun mutedPeopleDoNotCrowdOutOtherNotifications() {
        val tag = listOf(listOf("p", alice.pubkey))
        val carol = LocalSigner(Keys.generate())
        insert(event(carol, Kind.NOTE, 100, "hi", tag), *Array(5) { event(bob, Kind.NOTE, 200L + it, "spam $it", tag) })
        assertEquals(listOf(carol.pubkey), store.alerts(alice.pubkey, setOf(bob.pubkey), 3).map { it.actor })
    }

    @Test
    fun strangersProfilesAreKeptToALimit() {
        val people = List(5) { LocalSigner(Keys.generate()) }
        people.forEach { insert(event(it, Kind.METADATA, 100, "{}")) }
        insert(event(alice, Kind.METADATA, 100, "{}"))
        store.setFollows(listOf(people[0].pubkey))
        store.pruneStrangers(alice.pubkey, keep = 2, spare = listOf(people[1].pubkey))
        val left = people.map { store.latest(it.pubkey, Kind.METADATA) != null }
        // Followed, spared, dropped as the longest stored, then the two stored last.
        assertEquals(listOf(true, true, false, true, true), left)
        assertNotNull(store.latest(alice.pubkey, Kind.METADATA))
    }

    @Test
    fun addressChecksAreRemembered() {
        assertNull(store.addressCheck(bob.pubkey, "bob@a.example"))
        store.setAddressCheck(bob.pubkey, "bob@a.example", true, 100)
        assertEquals(true to 100L, store.addressCheck(bob.pubkey, "bob@a.example"))
        assertNull(store.addressCheck(bob.pubkey, "bob@b.example"))
    }

    @Test
    fun headlinesAndWordsComeFromTheTextFile() {
        app.struthio.nostr.Texts.use(RuntimeEnvironment.getApplication())
        insert(event(bob, Kind.REACTION, 100, "+", listOf(listOf("e", "a".repeat(64)), listOf("p", alice.pubkey))))
        assertEquals("Bob reacted \uD83D\uDC9C", store.alerts(alice.pubkey, emptySet(), 10).single().headline("Bob"))
        assertEquals("Lightning invoice for 5 sats", app.struthio.nostr.core.words("Lightning invoice for %1\$s", "5 sats"))
    }

    @Test
    fun aNotificationNamingThousandsOfPostsIsShown() {
        val quoted = List(3_000) { listOf("q", "%064x".format(it + 1)) }
        val mine = event(alice, Kind.NOTE, 50, "mine")
        insert(mine, *Array(12) { n -> event(bob, Kind.NOTE, 100L + n, "look", listOf(listOf("p", alice.pubkey), listOf("q", mine.id)) + quoted.map { listOf("q", "$n" + it[1].drop("$n".length)) }) })
        val alerts = store.alerts(alice.pubkey, emptySet(), 20)
        assertEquals(12, alerts.size)
        assertTrue(alerts.all { it.quotesMe })
    }

    @Test
    fun anEventTooBigToReadBackIsNotStored() {
        val big = alice.signNow(Draft(alice.pubkey, 100, Kind.NOTE, emptyList(), "x".repeat(2_000_000)))
        val fine = alice.signNow(Draft(alice.pubkey, 101, Kind.NOTE, emptyList(), "é".repeat(700_000)))
        assertEquals(listOf(fine), store.insert(listOf(big to "wss://r", fine to "wss://r")))
        store.dropTooBig()
        assertEquals(700_000, store.event(fine.id)?.content?.length)
    }

    @Test
    fun aNotificationDoesNotGiveAwayASensitivePost() {
        app.struthio.nostr.Texts.use(RuntimeEnvironment.getApplication())
        val warning = listOf("content-warning", "NSFW")
        val mine = alice.signNow(Draft(alice.pubkey, 100, Kind.NOTE, listOf(warning), "my secret"))
        val reply = { tags: List<List<String>> -> bob.signNow(Draft(bob.pubkey, 101, Kind.NOTE, tags, "their secret")) }
        val covered = Alert(reply(listOf(warning)), bob.pubkey, 0, "", alice.pubkey, post = mine)
        assertEquals(str(R.string.sensitive_content), covered.detail)
        assertEquals(str(R.string.sensitive_content), covered.about)
        assertEquals("their secret", Alert(reply(emptyList()), bob.pubkey, 0, "", alice.pubkey).detail)
    }

    @Test
    fun aNotificationFromTheFutureIsNotShown() {
        val tag = listOf(listOf("p", alice.pubkey))
        val now = nowSeconds()
        val real = event(bob, Kind.NOTE, now - 10, "hi", tag)
        insert(real, event(bob, Kind.NOTE, now + 4 * 365 * 86400L, "spam", tag))
        assertEquals(listOf(real.id), store.alerts(alice.pubkey, emptySet(), 10).map { it.event.id })
    }

    @Test
    fun peopleYouFollowAndNamesAreFoundFirst() {
        val named = LocalSigner(Keys.generate())
        insert(event(alice, Kind.METADATA, 100, """{"name":"x","about":"I like jack"}"""), event(named, Kind.METADATA, 90, """{"display_name": "Jack"}"""))
        repeat(12) { insert(event(LocalSigner(Keys.generate()), Kind.METADATA, 200L + it, """{"name":"s$it","about":"jack fan"}""")) }
        store.setFollows(listOf(alice.pubkey))
        assertEquals(listOf(alice.pubkey, named.pubkey), store.searchProfiles("jack", 12).map { it.pubkey }.take(2))
    }
}
