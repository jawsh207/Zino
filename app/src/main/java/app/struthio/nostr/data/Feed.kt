/*
 * Feeds: one scrolling list of posts. A feed shows what's already stored at once, then asks the
 * right relays for newer posts and keeps listening, and loads older posts as you scroll. Each kind
 * of feed (Following, Global, a profile, a hashtag, one of your lists and so on) decides which
 * relays to ask and what to keep.
 */
package app.struthio.nostr.data

import app.struthio.nostr.core.Event
import app.struthio.nostr.core.Filter
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.addressOf
import app.struthio.nostr.core.nowSeconds
import app.struthio.nostr.core.threadRef
import app.struthio.nostr.core.values
import app.struthio.nostr.net.Completeness
import app.struthio.nostr.net.Subscription
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Where a feed's posts come from. */
sealed interface FeedSource {
    /** Posts by people you follow, from the relays they write to. */
    data object Following : FeedSource
    /** Popular posts, from a relay that ranks them. */
    data object Trending : FeedSource
    /** Everything on Zino's default relays. */
    data object Global : FeedSource
    /** Everything on your own read relays. */
    data object MyRelays : FeedSource
    /** One person's posts, replies and boosts. */
    data class Author(val pubkey: String) : FeedSource
    /** Posts with a hashtag. */
    data class Hashtag(val tag: String) : FeedSource
    /** A text search, on relays that support it (NIP-50). */
    data class Search(val query: String) : FeedSource
    /** Posts you've bookmarked. */
    data object Bookmarks : FeedSource
    /** Posts by the people in one of your follow sets (NIP-51), from the relays they write to. */
    data class People(val people: List<String>) : FeedSource
    /** Posts with any of the hashtags in one of your interest lists (NIP-51). */
    data class Topics(val hashtags: List<String>) : FeedSource
}

/** One list of notes: cache first, then live from the relays that matter for it. */
class Feed(private val core: Core, private val source: FeedSource) {
    val notes = MutableStateFlow<List<Event>>(emptyList())
    val loading = MutableStateFlow(true)

    private val byId = LinkedHashMap<String, Event>()
    private val subs = java.util.concurrent.CopyOnWriteArrayList<Subscription>()
    private var flushJob: Job? = null
    private var startJob: Job? = null
    private var muteJob: Job? = null
    private var started = false
    private var coverage: Map<String, Set<String>> = emptyMap()
    private var moreRunning = false

    /** Requests a relay said it has nothing older for (NIP-67), as the relay and the authors asked about. */
    private val exhausted = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<String, List<String>>>()

    /**
     * What one relay has sent of this feed. Up to [top] nothing is missing; [oldest] is how far back
     * the answer now coming in reaches, until the relay is done and new posts arrive live.
     */
    internal class Stream(var top: Long?) {
        var oldest: Long? = null
        var live = false

        /** What the relay said about whether it sent everything (NIP-67), if anything. */
        var hint: Completeness? = null
        private var count = 0

        /** A request went out: what follows is its answer, not live posts. */
        fun asked() = synchronized(this) {
            live = false
            oldest = null
            count = 0
        }

        /** Notes a post's time. */
        fun saw(createdAt: Long) = synchronized(this) {
            if (live) {
                top = maxOf(top ?: 0L, minOf(createdAt, nowSeconds()))
            } else {
                oldest = minOf(oldest ?: createdAt, createdAt)
                count++
            }
        }

        /** The answer is complete. Returns the time it reaches back to and [top], if posts between them may be missing. */
        fun answered(): Pair<Long, Long>? = synchronized(this) {
            val from = oldest
            val to = top
            val missing = from != null && to != null && from > to && cutShort(count, hint)
            live = true
            oldest = null
            top = nowSeconds()
            // A relay's word on that is about this answer only.
            hint = null
            count = 0
            if (missing) from!! to to!! else null
        }
    }

    /**
     * A stretch of time a relay may have posts from that it didn't send, as one answer holds only so
     * many: after a day away the newest fifty can all be from the last hour. They're asked for when
     * you scroll near them.
     */
    private class Gap(val relay: String, val authors: List<String>?, @Volatile var from: Long, val downTo: Long)

    private val gaps = java.util.concurrent.CopyOnWriteArrayList<Gap>()
    private val streams = java.util.concurrent.CopyOnWriteArrayList<Stream>()
    private var fillJob: Job? = null

    /** Relays that haven't sent their first answer, or failed to, since the feed started. */
    private val waiting = java.util.concurrent.atomic.AtomicInteger(0)

    /** Notes and polls, picture and video posts, articles, and boosts of them. */
    private val kinds = Kind.POSTS + Kind.REPOST +
        // A profile also has tabs for comments and for boosts of things other than notes.
        if (source is FeedSource.Author) listOf(Kind.COMMENT, Kind.VOICE_REPLY, Kind.GENERIC_REPOST) else emptyList()

    /** The trusted network applies to discovery feeds only, never to replies or notifications. */
    private val filtered: Boolean
        get() = (source == FeedSource.Global || source == FeedSource.Trending) && core.trustFilterActive()

    /** Shows stored posts, then subscribes to relays. Does nothing if already started. */
    fun start() {
        if (started) return
        started = true
        // Muting someone, a word, a hashtag or a thread takes their posts out of a list already showing.
        muteJob = core.scope.launch {
            combine(core.muted, core.mutedWords, core.mutedTags, core.mutedThreads) { _, _, _, _ -> }.drop(1).collect {
                synchronized(byId) { byId.values.removeAll { core.hides(it) } }
                flush()
            }
        }
        startJob = core.scope.launch {
            preload()
            when (source) {
                FeedSource.Trending -> loadTrending()
                is FeedSource.Search -> loadSearch(source.query)
                FeedSource.Bookmarks -> loadBookmarks()
                else -> subscribe()
            }
            loading.value = false
        }
    }

    /**
     * Closes the feed's relay subscriptions. Loading still under way stops too, so a feed left
     * mid-start can't open subscriptions afterwards that nothing would close.
     */
    fun stop() {
        rememberSynced()
        streams.clear()
        startJob?.cancel()
        muteJob?.cancel()
        subs.forEach(core.pool::close)
        subs.clear()
        flushJob?.cancel()
        started = false
    }

    /** Starts the feed afresh, as pull to refresh does. */
    fun refresh() {
        core.checkNetwork()
        stop()
        start()
    }

    /** The relays a relay-based feed reads from, which is also how its cached posts are found. */
    private fun feedRelays(): Set<String> = when (source) {
        FeedSource.MyRelays -> core.readRelays() + core.writeRelays()
        else -> Core.DEFAULT_RELAYS.toSet()
    }

    /** Stored posts for this feed from before [until], for the cache-first part of loading. */
    private fun cached(until: Long): List<Event> = when (source) {
        FeedSource.Following -> core.store.followingFeed(PAGE, until)
        is FeedSource.Author -> core.store.authorNotes(source.pubkey, PAGE, until)
        FeedSource.Global, FeedSource.MyRelays -> core.store.relayFeed(feedRelays(), PAGE, until)
        is FeedSource.People -> core.store.peopleFeed(source.people, PAGE, until)
        else -> emptyList()
    }

    /**
     * Fills the list from the database straight away, before any relay answers. Posts already
     * showing stay, so coming back to a feed never blanks it.
     */
    private fun preload() {
        if (source == FeedSource.Trending) {
            preloadTrending()
            return
        }
        val cached = when (source) {
            is FeedSource.Search -> core.store.searchNotes(source.query, PAGE)
            FeedSource.Bookmarks -> core.bookmarks.value.mapNotNull(core.store::event)
            else -> cached(nowSeconds() + 60)
        }
        cached.forEach { add(it) }
        flush()
    }

    /** Shows the last trending list worked out, until the new one is ready. */
    private fun preloadTrending() {
        if (notes.value.isNotEmpty()) return
        val ids = core.prefs.getString(TRENDING_KEY, null)?.split(',')?.filter(String::isNotBlank).orEmpty()
        if (ids.isEmpty()) return
        val rank = ids.withIndex().associate { it.value to it.index }
        notes.value = core.store.eventsById(ids).filterNot { core.hides(it) || it.isExpired() }.sortedBy { rank[it.id] ?: Int.MAX_VALUE }
    }

    /** The relay filter for this feed: its kinds, plus the authors, hashtag or search it needs. */
    private fun filterFor(authors: Collection<String>?, since: Long?, until: Long? = null) = Filter(
        authors = authors,
        kinds = kinds,
        tags = when (val s = source) {
            is FeedSource.Hashtag -> mapOf("t" to listOf(s.tag.lowercase()))
            is FeedSource.Topics -> mapOf("t" to s.hashtags)
            else -> emptyMap()
        },
        since = since,
        until = until,
        // Most of an open stream is dropped by the filter, so ask for more of it.
        limit = if (filtered) PAGE * 4 else PAGE,
    )

    /**
     * Subscribes to the feed's relays from the newest post already shown, so nothing is fetched
     * twice.
     */
    private suspend fun subscribe() {
        val shown = synchronized(byId) { byId.values.maxOfOrNull { it.createdAt } }?.let { minOf(it, nowSeconds()) }
        // Single posts reach the database in other ways too, like the widget's check, so the newest
        // one stored doesn't mean everything before it is.
        val synced = if (source == FeedSource.Following) core.prefs.getLong(SYNCED_KEY, 0L).takeIf { it > 0 } else null
        // Gaps already noted cover what's missing before the posts showing.
        val newest = if (gaps.isEmpty()) shown?.let { minOf(it, synced ?: it) } else shown
        coverage = when (val s = source) {
            FeedSource.Following -> core.outbox(core.follows.value)
            is FeedSource.Author -> {
                val relays = core.outbox(listOf(s.pubkey), 4).keys
                relays.associateWith { setOf(s.pubkey) }
            }
            FeedSource.MyRelays -> (core.readRelays() + core.writeRelays()).associateWith { emptySet() }
            is FeedSource.People -> core.outbox(s.people)
            // Hashtags aren't tied to anyone's relays, so your own and the defaults are asked.
            is FeedSource.Topics -> (core.readRelays() + Core.DEFAULT_RELAYS).associateWith { emptySet() }
            else -> feedRelays().associateWith { emptySet() }
        }
        exhausted.clear()
        waiting.set(0)
        for ((relay, authors) in coverage) {
            if ((source == FeedSource.Following || source is FeedSource.People) && authors.isEmpty()) continue
            val groups = if (authors.isEmpty()) listOf(null) else authors.chunked(Core.MAX_AUTHORS)
            for (group in groups) {
                waiting.incrementAndGet()
                val stream = Stream(newest)
                streams += stream
                val sub = core.pool.subscribe(
                    setOf(relay),
                    listOf(filterFor(group, newest?.minus(OVERLAP_S))),
                    onDone = { url, ok ->
                        if (ok) stream.answered()?.let { (from, to) -> gaps += Gap(url, group, from, to - OVERLAP_S) }
                        waiting.decrementAndGet()
                        rememberSynced()
                    },
                    onHint = { url, hint ->
                        stream.hint = hint
                        // Only a request without a start time covers everything the relay has.
                        if (newest == null && hint == Completeness.FINISHED) exhausted += url to group.orEmpty()
                    },
                    onSent = { stream.asked() },
                    onEvent = { event, url ->
                        stream.saw(event.createdAt)
                        receive(event, url)
                    },
                )
                subs += sub
                // Stopped meanwhile: stop() may already have closed the others, so close this one here.
                if (!currentCoroutineContext().isActive) {
                    core.pool.close(sub)
                    return
                }
            }
        }
        // "Nothing here yet" only once the relays have had their say: stop waiting when posts are
        // showing, when every relay has sent what it had, or after a while for slow ones.
        withTimeoutOrNull(FIRST_ANSWER_MS) {
            while (waiting.get() > 0 && synchronized(byId) { byId.isEmpty() }) delay(200)
        }
    }

    /** Takes a post from a relay: stores it, then shows it if it belongs in this feed. */
    private fun receive(event: Event, relay: String) {
        core.ingest(event, relay)
        if (source == FeedSource.Following && event.pubkey !in core.follows.value) return
        if (source is FeedSource.Author && event.pubkey != (source as FeedSource.Author).pubkey) return
        if (source is FeedSource.People && event.pubkey !in (source as FeedSource.People).people) return
        add(event)
        scheduleFlush()
    }

    /**
     * Adds a post to the list, unless it's muted, expired, a reply where replies aren't shown, or
     * an older copy of something newer.
     */
    private fun add(event: Event) {
        if (core.hides(event)) return
        if (event.isExpired()) return
        // A post from the future would sit on top for good, and make the feed ask only for later ones.
        if (event.createdAt > nowSeconds() + CLOCK_SLACK_S) return
        val keepsReplies = source is FeedSource.Author || source is FeedSource.Search || source == FeedSource.Bookmarks
        if (!keepsReplies && threadRef(event).root != null) return
        if (filtered && event.pubkey !in core.trustedNow()) return
        synchronized(byId) {
            // An edited article or video replaces the version already listed.
            if (Kind.isAddressable(event.kind)) {
                val address = addressOf(event)
                val older = byId.values.firstOrNull { Kind.isAddressable(it.kind) && it.id != event.id && addressOf(it) == address }
                if (older != null) {
                    if (older.createdAt >= event.createdAt) return
                    byId.remove(older.id)
                }
            }
            byId.putIfAbsent(event.id, event)
        }
    }

    /** Updates the list shortly after posts arrive, so a burst of them redraws once. */
    private fun scheduleFlush() {
        if (flushJob?.isActive == true) return
        flushJob = core.scope.launch {
            delay(350)
            flush()
        }
    }

    /** Publishes the list, newest first. */
    private fun flush() {
        if (source == FeedSource.Trending) {
            // Trending keeps its own order; only muting changes it here.
            notes.value = notes.value.filterNot(core::hides)
            return
        }
        notes.value = synchronized(byId) { byId.values.sortedByDescending { it.createdAt } }
    }

    /**
     * Remembers up to when Following has everything its relays sent, once no gaps are left, so the
     * next start knows from where posts may be missing.
     */
    private fun rememberSynced() {
        if (source != FeedSource.Following || gaps.isNotEmpty() || waiting.get() > 0) return
        val heard = streams.filter { it.live }
        if (heard.isEmpty()) return
        core.prefs.edit().putLong(SYNCED_KEY, heard.minOf { it.top ?: return }).apply()
    }

    /** You've scrolled near posts from [time]: asks for any that a relay left out from there up. */
    fun reached(time: Long) {
        if (fillJob?.isActive == true) return
        val open = gaps.filter { it.from >= time }
        if (open.isEmpty()) return
        fillJob = core.scope.launch {
            coroutineScope { open.forEach { gap -> launch { fill(gap) } } }
            flush()
            rememberSynced()
        }
    }

    /** Asks for the next page of a gap, and closes it once the relay has nothing more in it. */
    private suspend fun fill(gap: Gap) {
        val oldest = java.util.concurrent.atomic.AtomicLong(gap.from)
        val count = java.util.concurrent.atomic.AtomicInteger()
        val page = core.pool.page(gap.relay, filterFor(gap.authors, gap.downTo, gap.from), 5000) { event, relay ->
            count.incrementAndGet()
            oldest.accumulateAndGet(event.createdAt) { a, b -> minOf(a, b) }
            receive(event, relay)
        }
        // No answer: it stays open, to be tried again.
        if (!page.answered) return
        if (!cutShort(count.get(), page.hint) || oldest.get() >= gap.from || oldest.get() <= gap.downTo) gaps -= gap else gap.from = oldest.get()
    }

    /** Loads older posts when you near the end: from the database first, then from relays. */
    fun loadMore() {
        if (moreRunning || source == FeedSource.Trending || source is FeedSource.Search) return
        val oldest = notes.value.lastOrNull()?.createdAt ?: return
        moreRunning = true
        core.scope.launch {
            try {
                loadOlder(oldest)
            } finally {
                moreRunning = false
            }
        }
    }

    /**
     * Older posts from before [oldest]: from the database, and from relays when it has few. The
     * relays are asked all at once, so one slow relay doesn't hold up the rest, and one that said it
     * has nothing older (NIP-67) isn't asked again until the feed is refreshed.
     */
    private suspend fun loadOlder(oldest: Long) {
        val cached = cached(oldest)
        cached.forEach { add(it) }
        flush()
        if (cached.size >= PAGE / 2) return
        coroutineScope {
            for ((relay, authors) in coverage) {
                if ((source == FeedSource.Following || source is FeedSource.People) && authors.isEmpty()) continue
                val groups = if (authors.isEmpty()) listOf(null) else authors.chunked(Core.MAX_AUTHORS)
                for (group in groups) {
                    val key = relay to group.orEmpty()
                    if (key in exhausted) continue
                    launch {
                        val page = core.pool.page(relay, filterFor(group, null, oldest), 5000, ::receive)
                        if (page.hint == Completeness.FINISHED) exhausted += key
                    }
                }
            }
        }
        flush()
    }

    /** What the relays are reacting to right now, counted here rather than taken from a ranking service. */
    private suspend fun loadTrending() {
        val score = HashMap<String, Int>()
        val trusted = if (filtered) core.trustedNow() else null
        val since = nowSeconds() - 86400
        core.pool.query(
            Core.DEFAULT_RELAYS.toSet(),
            listOf(Filter(kinds = listOf(Kind.REACTION, Kind.REPOST), since = since, limit = 800)),
            8000,
        ) { e, _ ->
            if (trusted != null && e.pubkey !in trusted) return@query
            e.tags.values("e").lastOrNull()?.let { id ->
                synchronized(score) { score[id] = (score[id] ?: 0) + if (e.kind == Kind.REPOST) 3 else 1 }
            }
        }
        val top = synchronized(score) { score.entries.sortedByDescending { it.value }.take(50).map { it.key } }
        if (top.isEmpty()) return
        val found = ArrayList<Event>()
        core.pool.query(Core.DEFAULT_RELAYS.toSet(), listOf(Filter(ids = top, kinds = listOf(Kind.NOTE)))) { e, relay ->
            core.ingest(e, relay)
            synchronized(found) { found += e }
        }
        val rank = top.withIndex().associate { it.value to it.index }
        val list = synchronized(found) {
            found.distinctBy { it.id }.filter { !core.hides(it) && !it.isExpired() && (trusted == null || it.pubkey in trusted) }.sortedBy { rank[it.id] ?: Int.MAX_VALUE }
        }
        notes.value = list
        // Kept for next time, so Trending opens with something while the new list is worked out.
        core.prefs.edit().putString(TRENDING_KEY, list.joinToString(",") { it.id }).apply()
    }

    /** Fetches any bookmarked posts not yet stored, then shows them all. */
    private suspend fun loadBookmarks() {
        val missing = core.bookmarks.value.filter { core.store.event(it) == null }
        if (missing.isNotEmpty()) {
            core.pool.query(core.readRelays() + Core.DEFAULT_RELAYS, listOf(Filter(ids = missing)), 6000, ::receive)
        }
        flush()
    }

    /** NIP-50 on search relays, added to whatever the local cache already matched. */
    private suspend fun loadSearch(query: String) {
        core.pool.query(
            core.searchRelays(),
            listOf(Filter(kinds = listOf(Kind.NOTE), search = query, limit = PAGE)),
            8000,
            ::receive,
        )
        flush()
    }

    internal companion object {
        /**
         * True if an answer of [count] posts may have been cut short: the relay says so, or it's about
         * as many as were asked for. Fewer is all there is; a few less than a full page may be ones
         * that were dropped as invalid.
         */
        fun cutShort(count: Int, hint: Completeness?): Boolean = when (hint) {
            Completeness.FINISHED -> false
            Completeness.MORE -> true
            null -> count >= PAGE * 4 / 5
        }

        const val PAGE = 50
        /** How far ahead of ours another phone's clock may run. */
        const val CLOCK_SLACK_S = 15 * 60L
        /** How far before the newest post shown relays are asked from, for ones that arrived late. */
        const val OVERLAP_S = 3600L
        /** Saved setting: up to when Following is complete. */
        const val SYNCED_KEY = "following_synced"
        const val FIRST_ANSWER_MS = 10_000L
        const val TRENDING_KEY = "trending_ids"
    }
}
