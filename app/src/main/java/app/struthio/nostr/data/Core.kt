/*
 * Core is everything behind the screens: the signed-in account and how it signs, the database, the
 * relays, and every action the app takes. Screens read its state (profiles, follows, mutes, relay
 * lists, counters) and call its functions to post, react, zap, follow, message, look things up and
 * change settings.
 */
package app.struthio.nostr.data

import app.struthio.nostr.core.Mp4
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlinx.coroutines.currentCoroutineContext
import app.struthio.nostr.core.holdsPrivateKey
import app.struthio.nostr.str
import app.struthio.nostr.R
import app.struthio.nostr.Texts
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateMapOf
import app.struthio.nostr.core.Draft
import app.struthio.nostr.core.Entity
import app.struthio.nostr.core.websiteUrl
import app.struthio.nostr.core.DEFAULT_REACTION
import app.struthio.nostr.core.LinkInfo
import app.struthio.nostr.core.Event
import app.struthio.nostr.core.FileCipher
import app.struthio.nostr.core.FileMessage
import app.struthio.nostr.core.Filter
import app.struthio.nostr.core.Hex
import app.struthio.nostr.core.parseIdentities
import app.struthio.nostr.core.parseStatus
import app.struthio.nostr.core.Identity
import app.struthio.nostr.core.PaymentTarget
import app.struthio.nostr.core.parsePaymentTargets
import app.struthio.nostr.core.withIdentities
import app.struthio.nostr.core.withPaymentTargets
import app.struthio.nostr.core.Status
import app.struthio.nostr.core.addressOf
import app.struthio.nostr.core.addressTags
import app.struthio.nostr.core.KeyBackup
import app.struthio.nostr.core.Keys
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.LocalSigner
import app.struthio.nostr.core.Nip19
import app.struthio.nostr.core.Nip44
import app.struthio.nostr.core.Poll
import app.struthio.nostr.core.ReadOnlySigner
import app.struthio.nostr.core.RelayInfo
import app.struthio.nostr.core.RelayList
import app.struthio.nostr.core.Signer
import app.struthio.nostr.core.Tags
import app.struthio.nostr.core.bolt11Msats
import app.struthio.nostr.core.chooseRelays
import app.struthio.nostr.core.emojiMap
import app.struthio.nostr.core.imetaTag
import app.struthio.nostr.core.isNip05Address
import app.struthio.nostr.core.isPreviewable
import app.struthio.nostr.core.mediaKind
import app.struthio.nostr.core.normalizeRelay
import app.struthio.nostr.core.parseTags
import app.struthio.nostr.core.nowSeconds
import app.struthio.nostr.core.parseFileMessage
import app.struthio.nostr.core.parseLinkInfo
import app.struthio.nostr.core.parseRelayList
import app.struthio.nostr.core.prepareContent
import app.struthio.nostr.core.randomBytes
import app.struthio.nostr.core.parseRelayInfo
import app.struthio.nostr.core.pollTags
import app.struthio.nostr.core.reactionGlyph
import app.struthio.nostr.core.customGlyph
import app.struthio.nostr.core.replyTags
import app.struthio.nostr.core.commentTags
import app.struthio.nostr.core.subjectOf
import app.struthio.nostr.core.AppHandler
import app.struthio.nostr.core.parseHandler
import app.struthio.nostr.core.rankHandlers
import app.struthio.nostr.core.UserList
import app.struthio.nostr.core.parseList
import app.struthio.nostr.core.withEntry
import app.struthio.nostr.core.withTitle
import app.struthio.nostr.core.matches
import app.struthio.nostr.core.plainHashtag
import app.struthio.nostr.core.MonitorSummary
import app.struthio.nostr.core.RELAY_REPORT
import app.struthio.nostr.core.reportIds
import app.struthio.nostr.core.summarizeReports
import app.struthio.nostr.core.suggestRelays
import app.struthio.nostr.core.voiceImeta
import app.struthio.nostr.core.highlightTags
import app.struthio.nostr.core.pageHighlightTags
import app.struthio.nostr.core.reportTags
import app.struthio.nostr.core.roomOf
import app.struthio.nostr.core.secureRandom
import app.struthio.nostr.core.sha256
import app.struthio.nostr.core.stripEmoji
import app.struthio.nostr.core.tagsToJson
import app.struthio.nostr.core.parentAddresses
import app.struthio.nostr.core.takenOverAddress
import app.struthio.nostr.core.threadRef
import app.struthio.nostr.core.trustedNetwork
import app.struthio.nostr.core.value
import app.struthio.nostr.core.values
import app.struthio.nostr.core.zapSplits
import app.struthio.nostr.net.Completeness
import app.struthio.nostr.net.Bech32Lnurl
import app.struthio.nostr.net.AppLog
import app.struthio.nostr.widget.Widgets
import app.struthio.nostr.net.Http
import app.struthio.nostr.net.RelayPool
import app.struthio.nostr.net.RelayStats
import app.struthio.nostr.net.Subscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import java.io.RandomAccessFile
import java.net.URLEncoder

/**
 * What Zino shows for a person: their name, picture, about text, Nostr address (and whether it
 * checked out), lightning address, banner, website and custom emoji.
 */
data class Profile(
    val pubkey: String,
    val name: String,
    val picture: String?,
    val about: String,
    val nip05: String?,
    val lud16: String?,
    val lud06: String?,
    /** NIP-24 extras: a wide header picture and a web page. */
    val banner: String? = null,
    val website: String? = null,
    val verified: Boolean = false,
    val raw: String = "{}",
    val emoji: Map<String, String> = emptyMap(),
)

/**
 * Goes along with text being sent, so that [Core.publish], several calls down, can say when it's
 * [safe]: signed and in the outbox.
 */
private class HeldText(val safe: () -> Unit) : AbstractCoroutineContextElement(HeldText) {
    /** What it's found by in a coroutine's context. */
    companion object Key : CoroutineContext.Key<HeldText>
}

/** A problem worth showing the user as it is, like "Sign in first." */
open class UserError(message: String) : Exception(message)

/** The wallet never said how a payment ended: it may have gone through, so paying again could pay twice. */
class PaymentUnknown(message: String) : UserError(message)

/**
 * Everything behind the screens for one account: its signer, cache, relays and the actions on
 * them. Switching accounts closes this Core and opens another on that account's own files.
 */
class Core(
    private val context: Context,
    val accountId: String = Accounts.FIRST,
    private val accounts: Accounts? = null,
    private val onSignedOut: (String) -> Unit = {},
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        // Normally set up as the app starts; tests make a Core without the app.
        Texts.use(context)
    }

    val store = Store(context, Accounts.databaseName(accountId))
    val secure = SecureStore(context, Accounts.secretsName(accountId))
    val prefs = context.getSharedPreferences(Accounts.settingsName(accountId), Context.MODE_PRIVATE)
    val imageDir = File(context.cacheDir, "images")
    private val relayInfoDir = File(context.cacheDir, "relays")
    private val relayStats = RelayStats(
        load = { prefs.getString("relay_stats", null) },
        save = { prefs.edit().putString("relay_stats", it).apply() },
    )
    val pool = RelayPool(scope, relayStats) { signer.value }
    val wallet = Wallet(this)
    val media = MediaUploader(this, context)
    private val previewDir = File(context.cacheDir, "previews")
    private val previewSlots = Semaphore(3)
    private val frameDir = File(context.cacheDir, "frames")
    private val frameSlots = Semaphore(2)

    val signer = MutableStateFlow<Signer?>(null)

    /** True once the account's own lists have been asked for, so an empty list really is empty. */
    val sessionLoaded = MutableStateFlow(false)

    /** Completes once a saved account has been restored, for work that starts without the UI. */
    private val ready = CompletableDeferred<Unit>()
    val bookmarks = MutableStateFlow<Set<String>>(emptySet())
    val deleted = mutableStateMapOf<String, Boolean>()

    /** Sensitive posts you've uncovered since the app started, so whatever else shows their text knows. */
    val revealed = mutableStateMapOf<String, Boolean>()

    /** Invoices paid from here since the app started: true once paid, false while the payment is on its way. */
    val paidInvoices = mutableStateMapOf<String, Boolean>()
    private val trustedSet = MutableStateFlow<Set<String>>(emptySet())
    val me: String? get() = signer.value?.pubkey

    val profiles = mutableStateMapOf<String, Profile>()
    val stats = mutableStateMapOf<String, Stats>()
    val follows = MutableStateFlow<Set<String>>(emptySet())
    val muted = MutableStateFlow<Set<String>>(emptySet())

    /** Muted words (NIP-51 `word`), lowercase. Posts containing one are hidden. */
    val mutedWords = MutableStateFlow<Set<String>>(emptySet())

    /** Muted hashtags (NIP-51 `t`), lowercase and without the #. */
    val mutedTags = MutableStateFlow<Set<String>>(emptySet())

    /** Muted threads (NIP-51 `e`), by the id of the post each was muted at. */
    val mutedThreads = MutableStateFlow<Set<String>>(emptySet())

    // The muted words as one pattern, rebuilt when the list changes.
    @Volatile private var wordPattern: Pair<Set<String>, Regex?> = emptySet<String>() to null
    val myRelays = MutableStateFlow(RelayList(DEFAULT_RELAYS, DEFAULT_RELAYS))
    val dmRelays = MutableStateFlow<List<String>>(emptyList())

    /**
     * The Home tab's feeds by where their posts come from, kept for as long as the account is open. Android drops a tab's
     * screen when you move to another tab; keeping the feeds here means coming back shows the same
     * posts instead of loading from scratch.
     */
    val homeFeeds = HashMap<FeedSource, Feed>()

    /** How many signed events are waiting for a connection to be sent. */
    val waiting = MutableStateFlow(0)

    /** Events being sent this moment. They're in the outbox too, but aren't to be sent from there meanwhile. */
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    /** What to say about something sent earlier that never went out, until it's been shown. */
    val gaveUp = MutableStateFlow<String?>(prefs.getString(GAVE_UP, null))

    /** Short messages for whatever screen is open, like news that waiting posts were sent. */
    val notices = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** Bumps when the cache changes, so that open screens can re-read it. */
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val main = Handler(Looper.getMainLooper())
    private val incoming = Channel<Pair<Event, String>>(Channel.UNLIMITED)
    private val relayLists = HashMap<String, RelayList>()
    private val wanted = LinkedHashSet<String>()
    private var profileJob: Job? = null
    private val wantedStats = LinkedHashSet<String>()
    private var statsJob: Job? = null
    /** The pending save of shared settings, replaced by each new change. */
    private var settingsJob: Job? = null
    /** Your lists of people and hashtags (NIP-51), as feeds: the interests list first, then sets by title. */
    val lists = MutableStateFlow<List<UserList>>(emptyList())

    /** Other people's lists you follow, in the order you followed them. */
    val followedLists = MutableStateFlow<List<UserList>>(emptyList())

    /** One change to a list at a time, so two quick ones can't start from the same copy and lose one. */
    private val listsLock = Mutex()

    /** The private entries of lists already opened, by event id, so each is decrypted once. */
    private val openedLists = java.util.concurrent.ConcurrentHashMap<String, Tags>()

    /** Each opened gift wrap's message time, for the background check to tell new messages from old ones read again. */
    private val openedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Your private relays (NIP-37), where drafts go; empty until the list is found and opened. */
    @Volatile private var privateRelays: List<String> = emptyList()
    private val statsFetched = HashMap<String, Long>()
    private val sessionSubs = java.util.concurrent.CopyOnWriteArrayList<Subscription>()
    /** One change to your follows, mutes or bookmarks at a time, so two quick ones can't lose each other. */
    private val followsLock = Mutex()
    private val nip05Checked = HashSet<String>()
    private val nip05Slots = Semaphore(4)

    /**
     * Relays keep only so many requests open, and feeds need some, so lookups for cards take turns.
     * Names and counts each have their own, so slow counts can't hold up names.
     */
    private val profileSlots = Semaphore(2)
    private val statsSlots = Semaphore(2)

    /** Held while events are stored and then taken up, so an older list can't be taken up after a newer one. */
    private val takingUp = Any()

    /**
     * Asks Android whether there's a network right now and tells the relays. Network news can go
     * missing while the app sits in the background (Android holds back callbacks to apps it has
     * frozen), which could leave the relays thinking they're offline, and feeds with nothing new,
     * until the app was restarted. Called when the app comes to the front and on refresh.
     */
    fun checkNetwork() {
        runCatching {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
            val network = manager.activeNetwork ?: return
            val caps = manager.getNetworkCapabilities(network) ?: return
            if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) pool.networkAvailable(network)
        }
    }

    /** Hears about network changes from Android. */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        /** A network came up: reconnect, then send anything that was waiting for it. */
        override fun onAvailable(network: Network) {
            pool.networkAvailable(network)
            scope.launch {
                delay(OUTBOX_SETTLE_MS)
                sendWaiting()
                catchUp()
            }
        }

        /** A network went away. */
        override fun onLost(network: Network) = pool.networkLost(network)
    }

    init {
        // Tells the relays when the phone loses its network or swaps Wi-Fi for mobile data, so they
        // reconnect at once instead of each waiting out a timeout on a dead connection.
        runCatching { context.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(networkCallback) }
        // Chats once dropped reactions and what a message replied to, and later their names (NIP-17
        // subjects). Opening the old messages once more recovers them; each loss is a new key, so
        // each is read again once. Not with a remote signer: every message would be another round
        // trip to it.
        for (key in listOf("dm_reread_v5", "dm_reread_v8")) {
            if (prefs.getBoolean(key, false)) continue
            if (prefs.getString("bunker_remote", null) == null) {
                store.forgetOpenedWraps()
                prefs.edit().putLong("dm_since", 0L).remove(DM_HISTORY).apply()
            }
            prefs.edit().putBoolean(key, true).apply()
        }
        restoreHeld()
        // Once, marking all as read could go by a date someone made up, years ahead, and nothing new
        // would have shown until then.
        if (prefs.getLong("alerts_read", 0L) > nowSeconds()) prefs.edit().putLong("alerts_read", nowSeconds()).apply()
        scope.launch { ingestLoop() }
        // Muting or unmuting changes which replies are shown, so the counts on screen follow.
        scope.launch {
            combine(muted, mutedWords, mutedTags, mutedThreads) { _, _, _, _ -> }.drop(1).collectLatest {
                delay(200)
                refreshStats(withContext(Dispatchers.Main) { stats.keys.toList() })
            }
        }
        scope.launch {
            // Besides network changes, a slow retry while the app is open catches relays coming back.
            while (true) {
                delay(OUTBOX_RETRY_MS)
                if (waiting.value > 0 && pool.isVisible) sendWaiting()
            }
        }
        scope.launch {
            restoreAccount()
            waiting.value = waitingCount()
            ready.complete(Unit)
            if (!prefs.getBoolean(BIG_DROPPED, false)) {
                store.dropTooBig()
                prefs.edit().putBoolean(BIG_DROPPED, true).apply()
            }
            store.prune(me, CACHE_EVENTS, saved = bookmarks.value)
            // Without an account there's no telling whose lists are whose.
            me?.let { mine ->
                val known = store.rooms(mine).flatMap { it.members } + followedListAddresses(prefs).map { it.split(':')[1] }
                store.pruneStrangers(mine, CACHE_STRANGERS, known, bookmarks.value)
            }
            Http.trimCache(previewDir, PREVIEW_CACHE_BYTES)
            Http.trimCache(relayInfoDir, RELAY_INFO_CACHE_BYTES)
            Http.trimCache(imageDir, IMAGE_CACHE_BYTES)
            Http.trimCache(frameDir, FRAME_CACHE_BYTES)
        }
    }

    /**
     * Stores events from relays in batches, then reacts to the new ones. A batch that fails to
     * store is skipped.
     */
    private suspend fun ingestLoop() {
        val batch = ArrayList<Pair<Event, String>>(256)
        while (true) {
            batch += incoming.receive()
            while (batch.size < 256) batch += incoming.tryReceive().getOrNull() ?: break
            try {
                val added = synchronized(takingUp) {
                    store.insert(batch.filterNot { (e, _) -> e.isExpired() || e.pubkey in muted.value }).onEach(::onNewEvent)
                }
                if (added.isNotEmpty()) changes.tryEmit(Unit)
            } catch (e: android.database.SQLException) {
                // One unstorable batch must not stop everything after it.
            }
            batch.clear()
            delay(60)
        }
    }

    /**
     * Stops this account's work: relays, subscriptions and the network watch. The database closes
     * a little later, so work still finishing on it isn't cut off mid-write.
     */
    fun close() {
        runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback) }
        sessionSubs.forEach(pool::close)
        sessionSubs.clear()
        wallet.stop()
        pool.shutdown()
        scope.cancel()
        main.postDelayed({ runCatching { store.close() } }, CLOSE_DELAY_MS)
    }

    /** Queues an event from a relay for storing. Any part of the app can call this. */
    fun ingest(event: Event, relay: String) {
        incoming.trySend(event to relay)
    }

    /**
     * Stores an event at once and takes it up, for when the next step reads it back: right after the
     * app starts, the queue [ingest] adds to can be long.
     */
    private fun storeNow(event: Event, relay: String) {
        try {
            val added = synchronized(takingUp) { store.insert(listOf(event to relay)).onEach(::onNewEvent) }
            if (added.isNotEmpty()) changes.tryEmit(Unit)
        } catch (e: android.database.SQLException) {
            ingest(event, relay)
        }
    }

    /**
     * Applies a new event to what's on screen: profiles, your follows, relays, mutes and bookmarks.
     */
    private fun onNewEvent(e: Event) {
        when (e.kind) {
            Kind.METADATA -> publishProfile(parseProfile(e))
            Kind.RELAYS -> {
                synchronized(relayLists) { relayLists[e.pubkey] = parseRelayList(e) }
                if (e.pubkey == me) myRelays.value = parseRelayList(e).orDefaults()
            }
            Kind.FOLLOWS -> if (e.pubkey == me) applyFollows(e)
            Kind.MUTES -> if (e.pubkey == me) scope.launch { applyMutes(e) }
            Kind.BOOKMARKS -> if (e.pubkey == me) scope.launch { applyBookmarks(e) }
            Kind.DM_RELAYS -> if (e.pubkey == me) {
                dmRelays.value = e.tags.values("relay").mapNotNull(::normalizeRelay)
            }
            Kind.APP_DATA -> if (e.pubkey == me && e.tags.value("d") == SETTINGS_D) scope.launch { applySyncedSettings(e) }
            Kind.DRAFT -> if (e.pubkey == me && e.tags.value("d") == NOTE_DRAFT_D) scope.launch { applyRelayDraft(e) }
            Kind.PRIVATE_RELAYS -> if (e.pubkey == me) scope.launch { applyPrivateRelays(e) }
            Kind.FOLLOW_SET, Kind.INTEREST_SET, Kind.INTERESTS, Kind.FOLLOW_PACK -> when {
                e.pubkey == me -> scope.launch { refreshLists() }
                followedLists.value.any { it.address == addressOf(e) } -> scope.launch { refreshFollowedLists() }
            }
            Kind.DELETION -> if (e.pubkey == me && e.tags.values("a").isNotEmpty()) scope.launch { refreshLists() }
        }
    }

    /** Fills an empty relay list with Zino's defaults. */
    private fun RelayList.orDefaults() = RelayList(read.ifEmpty { DEFAULT_RELAYS }, write.ifEmpty { DEFAULT_RELAYS })

    /** Takes up a new follow list. */
    private fun applyFollows(e: Event) {
        val set = e.tags.values("p").filter(Hex::isKey).toSet()
        store.setFollows(set)
        follows.value = set
    }

    /**
     * Takes up a new mute list, including its private entries: people, words, hashtags and threads.
     * A signer app or remote signer can't always be reached, as in the background, so what it last
     * opened is remembered: privately muted people stay hidden, and the list is opened again later.
     */
    internal suspend fun applyMutes(e: Event) {
        val active = signer.value
        if (active == null || e.content.isBlank() || "?iv=" in e.content) {
            showMutes(e.tags)
            return
        }
        val remembered = prefs.getString(PRIVATE_MUTES, null)?.let { runCatching { parseTags(org.json.JSONArray(it)) }.getOrNull() }
        // Shown meanwhile, as a remote signer can take a while.
        if (remembered != null) showMutes(e.tags + remembered)
        val opened = runCatching { parseTags(org.json.JSONArray(active.nip44Decrypt(e.content, active.pubkey))) }.getOrNull()
        // Another list came in while the signer was busy with this one.
        if ((store.latest(e.pubkey, Kind.MUTES)?.createdAt ?: 0L) > e.createdAt) return
        if (opened == null) {
            if (active !is ReadOnlySigner) listsUnread = true
        } else if (active !is LocalSigner) {
            prefs.edit().putString(PRIVATE_MUTES, tagsToJson(opened)).apply()
        }
        showMutes(e.tags + (opened ?: remembered).orEmpty())
    }

    /** Hides what these entries of a mute list name. */
    private fun showMutes(entries: Tags) {
        /** The values of the entries called [name]. */
        fun of(name: String) = entries.filter { it.size >= 2 && it[0] == name }.map { it[1].trim() }.filter(String::isNotEmpty)
        muted.value = of("p").toSet()
        mutedWords.value = of("word").map { it.lowercase() }.toSet()
        mutedTags.value = of("t").map { it.removePrefix("#").lowercase() }.filter(String::isNotEmpty).toSet()
        mutedThreads.value = of("e").filter(Hex::isKey).toSet()
    }

    /** True while the private part of one of your lists couldn't be opened, as with a signer that was away. */
    @Volatile private var listsUnread = false

    /** Opens the private parts of your lists that couldn't be opened before, now that the signer may answer. */
    internal suspend fun reopenLists() {
        val pubkey = me ?: return
        if (!listsUnread) return
        listsUnread = false
        applyCachedMutes(pubkey)
    }

    /**
     * True if a post is hidden by a muted word or hashtag. Words match whole words, so muting "art"
     * hides "art" and "Art!" but not "start".
     */
    fun mutedContent(e: Event): Boolean {
        val tags = mutedTags.value
        if (tags.isNotEmpty() && e.tags.values("t").any { it.lowercase() in tags }) return true
        if (tags.isNotEmpty() && HASHTAG.findAll(e.content).any { it.groupValues[1].lowercase() in tags }) return true
        val words = mutedWords.value
        if (words.isEmpty()) return false
        val (built, pattern) = wordPattern
        val regex = if (built == words) pattern else mutePattern(words).also { wordPattern = words to it }
        return regex?.containsMatchIn(e.content) == true
    }

    /**
     * The muted threads this post belongs to: itself if it was muted, and any its tags name as a
     * reply, comment, boost, reaction or zap (NIP-10, NIP-22). Replies name the post that started
     * their thread, so muting that post covers them all. A post that only mentions a muted one, in
     * the older `mention` form, isn't part of its thread.
     */
    fun mutedThreadsOf(e: Event): Set<String> {
        val threads = mutedThreads.value
        if (threads.isEmpty()) return emptySet()
        val named = e.tags.filter { it.size >= 2 && (it[0] == "e" || it[0] == "E") && it.getOrNull(3) != "mention" }
        return (named.map { it[1] } + e.id).filter { it in threads }.toSet()
    }

    /** True if a post belongs to a muted thread. */
    fun mutedThread(e: Event): Boolean = mutedThreadsOf(e).isNotEmpty()

    /** True if a post is hidden: by a muted person, word, hashtag or thread, or as a boost of a muted person. */
    fun hides(e: Event): Boolean = e.pubkey in muted.value || boostsMuted(e) || mutedContent(e) || mutedThread(e)

    /**
     * True for a boost naming a muted person as the one who wrote the post (NIP-18). The post inside
     * is checked when it's drawn, as reading and verifying it here would slow every feed.
     */
    private fun boostsMuted(e: Event): Boolean =
        (e.kind == Kind.REPOST || e.kind == Kind.GENERIC_REPOST) && e.tags.values("p").any { it in muted.value }

    /**
     * True if a reply isn't counted under the post [top], because its thread doesn't show it: by a
     * muted person, with a muted word or hashtag, under a muted reply, or past its expiry time. Muting the whole thread
     * doesn't count, as opening it still shows the replies.
     */
    private fun uncounted(top: String, e: Event): Boolean {
        if (e.isExpired() || e.pubkey in muted.value || mutedContent(e)) return true
        return (mutedThreadsOf(e) - setOfNotNull(top, threadRef(e).root)).isNotEmpty()
    }

    /** Like, reply, boost and zap counts for these posts, without anything muted. */
    internal fun countsOf(ids: List<String>): Map<String, Stats> = store.stats(ids, me, muted.value, ::uncounted)

    /**
     * Your notifications, newest first, without anything muted, and without replies to other people if
     * those are off. With [unreadSince], only unread ones from after it.
     */
    fun visibleAlerts(me: String, limit: Int, unreadSince: Long? = null): List<Alert> {
        val all = threadAlertsEnabled()
        // Busy threads can be most of the list, so more is read when they're left out.
        return store.alerts(me, muted.value, if (all) limit else limit * 3, unreadSince)
            .filterNot { it.event.isExpired() || mutedContent(it.event) || mutedThread(it.event) || (!all && it.aside) }
            .take(limit)
    }

    /**
     * Adds or removes a muted word or hashtag ([name] is "word" or "t") on the newest mute list on
     * your relays, keeping everything else on it. It's added publicly, and removed from both the
     * public and the private part.
     */
    suspend fun setMutedTerm(name: String, value: String, mute: Boolean): Unit = followsLock.withLock {
        val term = value.trim().removePrefix(if (name == "t") "#" else "").lowercase()
        if (term.isEmpty()) return
        val me = author()
        val current = newestMutes(me)
        // Compared the way applyMutes reads them, as other apps may write "#Art" or stray spaces.
        val same = { value: String -> value.trim().removePrefix(if (name == "t") "#" else "").lowercase() == term }
        if (mute) {
            val tags = current?.tags.orEmpty().filterNot { it.size >= 2 && it[0] == name && same(it[1]) }
            publish(Draft(me, after(current), Kind.MUTES, tags + listOf(listOf(name, term)), current?.content ?: ""))
        } else if (current != null) {
            val (tags, content) = withoutMutes(current, name, same)
            publish(Draft(me, after(current), Kind.MUTES, tags, content))
        }
        val flow = if (name == "t") mutedTags else mutedWords
        flow.value = if (mute) flow.value + term else flow.value - term
        changes.tryEmit(Unit)
    }

    /**
     * The private entries of a mute or bookmark list, decrypted (NIP-51), or null if they can't be
     * opened right now. Lists in the old NIP-04 format are skipped.
     */
    private suspend fun privateItems(e: Event, name: String): List<String>? {
        val active = signer.value ?: return null
        if (e.content.isBlank() || e.content.contains("?iv=")) return emptyList()
        return runCatching {
            val list = org.json.JSONArray(active.nip44Decrypt(e.content, active.pubkey))
            (0 until list.length()).mapNotNull { i ->
                list.optJSONArray(i)?.takeIf { it.optString(0) == name }?.optString(1)
            }
        }.getOrNull()
    }

    /**
     * Takes up a new bookmark list, public and private entries together. They're remembered, so
     * bookmarks show and stay safe from the cache's cleanup when the signer can't be reached.
     */
    private suspend fun applyBookmarks(e: Event) {
        val private = privateItems(e, "e")
        val saved = (e.tags.values("e") + (private ?: prefs.getStringSet(BOOKMARK_IDS, null).orEmpty())).filter(Hex::isKey).toSet()
        if (private != null) prefs.edit().putStringSet(BOOKMARK_IDS, saved).apply()
        bookmarks.value = saved
    }

    /**
     * Shows a profile on screen, keeping its checked tick only while the Nostr address is
     * unchanged, and checks the address afresh when it's new.
     */
    private fun publishProfile(profile: Profile) {
        if (profile.pubkey == me) accounts?.update(accountId, profile.pubkey, profile.name, profile.picture)
        main.post {
            val old = profiles[profile.pubkey]
            profiles[profile.pubkey] = profile.copy(verified = old?.verified == true && old.nip05 == profile.nip05)
        }
        verifyNip05(profile)
    }

    /**
     * NIP-05: only a matching pubkey at the domain earns the check mark. Redirects are not followed.
     * A few sites are asked at a time, as a feed can bring in hundreds of profiles at once, and the
     * answer is kept: a week for a match, a day otherwise, an hour when the site couldn't be reached.
     */
    private fun verifyNip05(profile: Profile) {
        val address = profile.nip05 ?: return
        synchronized(nip05Checked) { if (!nip05Checked.add(profile.pubkey + address)) return }
        scope.launch {
            val known = store.addressCheck(profile.pubkey, address)
            if (known?.first == true) showVerified(profile, true)
            val keep = if (known?.first == true) ADDRESS_KEEP_S else ADDRESS_RETRY_S
            val now = nowSeconds()
            if (known != null && now - known.second < keep) return@launch
            val answer = nip05Slots.withPermit { runCatching { askNip05(address) == profile.pubkey } }
            val unreached = answer.exceptionOrNull() is java.io.IOException
            val theirs = answer.getOrDefault(unreached && known?.first == true)
            store.setAddressCheck(profile.pubkey, address, theirs, if (unreached) now - keep + 3600 else now)
            showVerified(profile, theirs)
        }
    }

    /** Shows or takes away the check mark, unless the person has changed their address meanwhile. */
    private fun showVerified(profile: Profile, verified: Boolean) {
        main.post {
            profiles[profile.pubkey]?.takeIf { it.nip05 == profile.nip05 && it.verified != verified }
                ?.let { profiles[profile.pubkey] = it.copy(verified = verified) }
        }
    }

    /** True if the profile's Nostr address (NIP-05) points back to this person. */
    private fun nip05Matches(profile: Profile) = profile.nip05?.let(::nip05Owner) == profile.pubkey

    /** Who a typed NIP-05 address belongs to, according to its domain. */
    suspend fun resolveAddress(text: String): String? =
        if (isNip05Address(text)) withContext(Dispatchers.IO) { nip05Owner(text) } else null

    /** Looks up who a Nostr address like name@example.com belongs to, from its site. */
    private fun nip05Owner(address: String): String? = runCatching { askNip05(address) }.getOrNull()

    /** Asks an address's site whose it is. Throws if the site can't be reached or answers something else. */
    private fun askNip05(address: String): String? {
        val at = address.lastIndexOf('@').takeIf { it > 0 } ?: return null
        val name = address.substring(0, at).lowercase()
        val domain = address.substring(at + 1)
        val url = "https://$domain/.well-known/nostr.json?name=${URLEncoder.encode(name, "UTF-8")}"
        // NIP-05 forbids following redirects.
        return Http.publicJson(url, redirects = 0).getJSONObject("names").optString(name).takeIf(Hex::isKey)
    }

    /** "_@example.com" is the NIP-05 way of saying "example.com". */
    private fun handleOf(profile: Profile) = profile.nip05?.removePrefix("_@")

    /** A profile from a kind 0 event. */
    private fun parseProfile(e: Event): Profile {
        val o = runCatching { JSONObject(e.content) }.getOrDefault(JSONObject())
        /** A non-blank text field from the profile. */
        fun field(name: String) = o.optString(name).takeIf { it.isNotBlank() && it != "null" }
        return Profile(
            e.pubkey,
            field("display_name") ?: field("name") ?: "",
            field("picture")?.takeIf { it.startsWith("https://") },
            field("about") ?: "",
            field("nip05"),
            field("lud16"),
            field("lud06"),
            banner = field("banner")?.takeIf { it.startsWith("https://") },
            website = websiteUrl(field("website")),
            raw = e.content,
            emoji = emojiMap(e.tags),
        )
    }

    /** Name, then a verified NIP-05 address, then a short npub. Unverified addresses prove nothing. */
    fun displayName(pubkey: String): String {
        val profile = profiles[pubkey]
        return profile?.name?.let { stripEmoji(it, profile.emoji) }?.takeIf { it.isNotEmpty() }
            ?: profile?.takeIf { it.verified }?.let(::handleOf)
            ?: shortNpub(pubkey)
    }

    /** The name with its :shortcodes: left in, for places that draw custom emoji. */
    fun richName(pubkey: String): String {
        val profile = profiles[pubkey]
        return if (profile != null && stripEmoji(profile.name, profile.emoji).isNotEmpty()) profile.name else displayName(pubkey)
    }

    /** A short npub to stand in for a name, like npub1abc…wxyz. */
    private fun shortNpub(pubkey: String) = Nip19.npub(pubkey).let { it.take(10) + "…" + it.takeLast(4) }

    /** Asks for a profile; cards call this as they appear, and requests are grouped. */
    fun wantProfile(pubkey: String) {
        if (profiles.containsKey(pubkey)) return
        synchronized(wanted) {
            wanted += pubkey
            if (profileJob?.isActive == true) return
            // Goes on until nobody is left: a card asks once, so anyone added meanwhile would be forgotten.
            profileJob = scope.launch {
                while (true) {
                    delay(200)
                    val batch = synchronized(wanted) {
                        if (wanted.isEmpty()) {
                            profileJob = null
                            return@launch
                        }
                        wanted.toList().also { wanted.clear() }
                    }
                    val cached = store.latestOfKind(batch, Kind.METADATA)
                    cached.forEach { publishProfile(parseProfile(it)) }
                    val missing = batch - cached.map { it.pubkey }.toSet()
                    // On its own, so a slow relay doesn't hold up names already stored.
                    if (missing.isNotEmpty()) launch { fetchProfiles(missing) }
                }
            }
        }
    }

    /** Asks the lookup relays for people's profiles and relay lists. */
    private suspend fun fetchProfiles(pubkeys: List<String>) = pubkeys.chunked(200).forEach { chunk ->
        profileSlots.withPermit {
            pool.query(
                (lookupRelays() + DEFAULT_RELAYS).toSet(),
                listOf(Filter(authors = chunk, kinds = listOf(Kind.METADATA, Kind.RELAYS))),
                onEvent = ::ingest,
            )
        }
    }

    /** A person's relay list, from memory or the database. */
    fun relaysOf(pubkey: String): RelayList? = synchronized(relayLists) { relayLists[pubkey] }
        ?: store.latest(pubkey, Kind.RELAYS)?.let(::parseRelayList)?.also { list ->
            synchronized(relayLists) { relayLists[pubkey] = list }
        }

    /** Fetches relay lists for people whose lists aren't stored yet. */
    private suspend fun ensureRelayLists(pubkeys: Collection<String>, via: RelayPool = pool) {
        val known = store.latestOfKind(pubkeys, Kind.RELAYS)
        synchronized(relayLists) { known.forEach { relayLists[it.pubkey] = parseRelayList(it) } }
        val missing = pubkeys.toSet() - known.map { it.pubkey }.toSet()
        coroutineScope {
            missing.chunked(MAX_AUTHORS).map { chunk ->
                async {
                    via.query(lookupRelays().toSet(), listOf(Filter(authors = chunk, kinds = listOf(Kind.RELAYS))), 4_000) { e, relay ->
                        synchronized(relayLists) { relayLists[e.pubkey] = parseRelayList(e) }
                        ingest(e, relay)
                    }
                }
            }.awaitAll()
        }
    }

    /** NIP-65 outbox: the fewest relays that reach these authors, each with its authors. */
    suspend fun outbox(authors: Collection<String>, maxRelays: Int = MAX_FEED_RELAYS): Map<String, Set<String>> {
        ensureRelayLists(authors)
        val cover = chooseRelays(authors, { relaysOf(it)?.write.orEmpty() }, maxRelays)
        val covered = cover.values.flatten().toSet()
        val rest = authors.toSet() - covered
        if (rest.isEmpty()) return cover
        val out = cover.mapValues { it.value.toMutableSet() }.toMutableMap()
        DEFAULT_RELAYS.forEach { out.getOrPut(it) { HashSet() } += rest }
        return out
    }

    /** The relays you read from. */
    fun readRelays(): Set<String> = myRelays.value.read.toSet()
    /** The relays you post to. */
    fun writeRelays(): Set<String> = myRelays.value.write.toSet()

    /** Counters for a note; cards call this as they appear. */
    fun wantStats(id: String) {
        synchronized(wantedStats) {
            wantedStats += id
            if (statsJob?.isActive == true) return
            // Goes on until none are left, as with profiles.
            statsJob = scope.launch {
                while (true) {
                    delay(600)
                    val ids = synchronized(wantedStats) {
                        if (wantedStats.isEmpty()) {
                            statsJob = null
                            return@launch
                        }
                        wantedStats.toList().also { wantedStats.clear() }
                    }
                    refreshStats(ids)
                    val now = nowSeconds()
                    val stale = synchronized(statsFetched) {
                        ids.filter { now - (statsFetched[it] ?: 0) > 300 }.also { list -> list.forEach { statsFetched[it] = now } }
                    }
                    if (stale.isNotEmpty()) launch { fetchStats(stale) }
                }
            }
        }
    }

    /** Asks relays for the replies, reactions, boosts and zaps on these posts, then counts again. */
    private suspend fun fetchStats(ids: List<String>) = ids.chunked(60).forEach { chunk ->
        statsSlots.withPermit {
            pool.query(
                readRelays().take(2).toSet() + DEFAULT_RELAYS,
                listOf(
                    Filter(kinds = STAT_KINDS, tags = mapOf("e" to chunk), limit = 600),
                    Filter(kinds = listOf(Kind.NOTE), tags = mapOf("q" to chunk), limit = 100),
                ),
                onEvent = ::ingest,
            )
        }
        delay(120)
        refreshStats(chunk)
        resolveProviders(chunk)
        refreshStats(chunk)
    }

    /** Reloads like, reply, boost and zap counts for these posts from the database. */
    private fun refreshStats(ids: List<String>) {
        ids.chunked(200).forEach { chunk ->
            val fresh = countsOf(chunk)
            main.post { stats.putAll(fresh) }
        }
    }

    /** Finds which zap services people use, so zap receipts can be checked. A few at a time. */
    private suspend fun resolveProviders(ids: List<String>) {
        val now = nowSeconds()
        store.unresolvedRecipients(ids, now).take(12).forEach { pubkey ->
            val profile = withContext(Dispatchers.Main) { profiles[pubkey] }
                ?: store.latest(pubkey, Kind.METADATA)?.let(::parseProfile)
            if (profile == null) {
                wantProfile(pubkey)
            } else {
                runCatching { lnurlInfo(profile) }
                    .onSuccess { store.setProvider(pubkey, it?.nostrPubkey, now) }
                    // Not reached says nothing about their zaps, so it's tried again within the hour.
                    .onFailure { store.retryProvider(pubkey, now) }
            }
        }
    }

    // Account

    /**
     * Signs back in on start: with a signer app, a remote signer, a read-only npub, or the key on
     * the phone.
     */
    private suspend fun restoreAccount() {
        val external = prefs.getString("signer_package", null)
        val externalKey = prefs.getString("signer_pubkey", null)
        val readOnly = prefs.getString("read_only_pubkey", null)
        val bunker = prefs.getString("bunker_remote", null)
        val bunkerUser = prefs.getString("bunker_user", null)
        val bunkerRelays = prefs.getString("bunker_relays", null)?.split(' ')?.filter { it.isNotBlank() }
        val bunkerKey = runCatching { secure.get(KEY_BUNKER) }.getOrNull()
        val active: Signer? = when {
            bunker != null && bunkerUser != null && bunkerKey != null && !bunkerRelays.isNullOrEmpty() ->
                RemoteSigner(pool, bunkerKey, bunker, bunkerRelays, bunkerUser, ::openAuthUrl)
            external != null && externalKey != null -> ExternalSigner(context, externalKey, external)
            readOnly != null -> ReadOnlySigner(readOnly)
            else -> runCatching { secure.get(KEY_SECRET) }.getOrNull()?.let { LocalSigner(it) }
        }
        if (active != null) activate(active)
        // NIP-46 asks clients to let the signer move the connection now and then; launch is a good time.
        (active as? RemoteSigner)?.let { remote ->
            scope.launch { remote.switchRelays()?.let { prefs.edit().putString("bunker_relays", it.joinToString(" ")).apply() } }
        }
        wallet.restore()
    }

    /**
     * Makes [active] the signed-in account: loads its stored lists, then connects and catches up.
     */
    private suspend fun activate(active: Signer) {
        val pubkey = active.pubkey
        accounts?.update(accountId, pubkey)
        sessionLoaded.value = false
        // Cached lists first: screens look at these as soon as a signer exists.
        loadCachedLists(pubkey)
        signer.value = active
        applyCachedMutes(pubkey)
        wantProfile(pubkey)
        startSession()
        rescheduleChecks()
    }

    /** Takes up the account's follows and relays from the database. */
    private fun loadCachedLists(pubkey: String) {
        store.latest(pubkey, Kind.FOLLOWS)?.let(::applyFollows)
        store.latest(pubkey, Kind.RELAYS)?.let { myRelays.value = parseRelayList(it).orDefaults() }
        store.latest(pubkey, Kind.DM_RELAYS)?.let { dmRelays.value = it.tags.values("relay").mapNotNull(::normalizeRelay) }
        trustedSet.value = store.trusted()
    }

    /** Takes up the account's mutes, bookmarks, private relays and lists from the database. */
    private suspend fun applyCachedMutes(pubkey: String) {
        store.latest(pubkey, Kind.MUTES)?.let { applyMutes(it) }
        store.latest(pubkey, Kind.BOOKMARKS)?.let { applyBookmarks(it) }
        store.latest(pubkey, Kind.PRIVATE_RELAYS)?.let { applyPrivateRelays(it) }
        refreshLists()
        refreshFollowedLists()
    }

    /** Refuses to sign in as someone who already has their own account on this phone. */
    private fun checkNotAdded(pubkey: String) {
        if (accounts?.holding(pubkey, accountId) != null) {
            throw UserError(str(R.string.that_account_is_already_on_this))
        }
    }

    /** A new account gets a key, a profile and the relay lists others need to reach it. */
    suspend fun createAccount(name: String) {
        // Before anything is made: refused later, it would leave an account without its relays.
        refusePrivateKey(listOf(name))
        val secret = Keys.generate()
        secure.put(KEY_SECRET, secret)
        val local = LocalSigner(secret)
        prefs.edit().putBoolean("account_created_here", true).apply()
        activate(local)
        publish(Draft(local.pubkey, nowSeconds(), Kind.METADATA, emptyList(), JSONObject().put("name", name).toString()))
        publish(relayListDraft(local.pubkey, RelayList(DEFAULT_RELAYS, DEFAULT_RELAYS)), extraRelays = lookupRelays().toSet())
        publish(dmRelayDraft(local.pubkey, DEFAULT_DM_RELAYS))
        publish(searchRelayDraft(local.pubkey, DEFAULT_SEARCH_RELAYS))
    }

    /** Null means the password was wrong, or the backup is damaged. */
    suspend fun signInEncrypted(backup: String, password: String) {
        val secret = withContext(Dispatchers.Default) {
            try {
                KeyBackup.decrypt(backup, password)
            } catch (_: OutOfMemoryError) {
                throw UserError(str(R.string.this_backup_needs_more_memory_than))
            }
        } ?: throw UserError(str(R.string.wrong_password_or_the_backup_is))
        adoptSecret(secret)
    }

    /** Your private key sealed with a password (NIP-49), or null if the key isn't on this phone. */
    suspend fun exportEncrypted(password: String): String? {
        val secret = secure.get(KEY_SECRET) ?: return null
        return withContext(Dispatchers.Default) {
            try {
                KeyBackup.encrypt(secret, password)
            } catch (_: OutOfMemoryError) {
                throw UserError(str(R.string.there_wasn_t_enough_memory_for))
            }
        }
    }

    /**
     * Signs in with what was typed: an nsec, an ncryptsec (which asks for its password), or an npub
     * for read-only.
     */
    suspend fun signIn(input: String) {
        val text = input.trim()
        val entity = Nip19.decode(text)
        if (entity is Entity.Profile) {
            checkNotAdded(entity.pubkey)
            prefs.edit().putString("read_only_pubkey", entity.pubkey).apply()
            activate(ReadOnlySigner(entity.pubkey))
            return
        }
        val secret = when {
            entity is Entity.Secret -> entity.key
            Hex.isKey(text.lowercase()) -> Hex.decode(text.lowercase())
            else -> throw UserError(str(R.string.that_is_not_an_nsec_or))
        }
        adoptSecret(secret)
    }

    /** Stores a private key safely and signs in with it. */
    private suspend fun adoptSecret(secret: ByteArray) {
        if (!Keys.isValidSecret(secret)) throw UserError(str(R.string.that_key_is_not_valid))
        checkNotAdded(Keys.publicKey(secret))
        secure.put(KEY_SECRET, secret)
        prefs.edit().remove("read_only_pubkey").apply()
        activate(LocalSigner(secret))
    }

    /** Signs in through a signer app (NIP-55). */
    suspend fun signInExternal(pubkey: String, packageName: String) {
        checkNotAdded(pubkey)
        prefs.edit().putString("signer_package", packageName).putString("signer_pubkey", pubkey).remove("read_only_pubkey").apply()
        activate(ExternalSigner(context, pubkey, packageName))
    }

    /** Your private key as an nsec, or null if it isn't on this phone. */
    suspend fun exportSecret(): String? = secure.get(KEY_SECRET)?.let(Nip19::nsec)

    /** A remote signer wants the user to approve on a web page (NIP-46 auth challenge). */
    private fun openAuthUrl(url: String) {
        if (!url.startsWith("https://")) return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** NIP-46 from a `bunker://` link: connect with its secret, then ask which account it signs for. */
    suspend fun signInBunker(link: String) = withContext(Dispatchers.IO) {
        val bunker = RemoteSigner.parseBunker(link) ?: throw UserError(str(R.string.that_isn_t_a_bunker_link))
        val clientKey = RemoteSigner.newClientKey()
        val session = RemoteSigner.Session(pool, clientKey, bunker.remote, bunker.relays, ::openAuthUrl)
        try {
            val reply = session.request(
                "connect",
                listOf(bunker.remote, bunker.secret.orEmpty(), RemoteSigner.PERMISSIONS, RemoteSigner.METADATA),
            )
            if (reply != "ack" && bunker.secret != null && reply != bunker.secret) {
                throw UserError(str(R.string.the_remote_signer_didn_t_accept))
            }
            finishRemoteSignIn(session, clientKey, bunker.remote, bunker.relays)
        } finally {
            session.close()
        }
    }

    /**
     * NIP-46 the other way round: the signer scanned or opened the `nostrconnect://` link Zino
     * showed. Waits for its answer, which must carry the link's secret.
     */
    suspend fun signInNostrConnect(clientKey: ByteArray, secret: String, relays: List<String>, timeoutMs: Long) =
        withContext(Dispatchers.IO) {
            val remote = RemoteSigner.awaitNostrConnect(pool, clientKey, relays, secret, timeoutMs) ?: return@withContext false
            val session = RemoteSigner.Session(pool, clientKey, remote, relays, ::openAuthUrl)
            try {
                finishRemoteSignIn(session, clientKey, remote, relays)
            } finally {
                session.close()
            }
            true
        }

    /**
     * Finishes connecting to a remote signer: learns the account's key, moves to the signer's
     * preferred relays, saves the session and signs in.
     */
    private suspend fun finishRemoteSignIn(session: RemoteSigner.Session, clientKey: ByteArray, remote: String, relays: List<String>) {
        // The signer's own key isn't necessarily the account's: the NIP says to ask.
        val user = session.request("get_public_key", emptyList()).trim().lowercase()
        if (!Hex.isKey(user)) throw UserError(str(R.string.the_remote_signer_didn_t_say))
        checkNotAdded(user)
        val moved = session.switchRelays() ?: relays
        secure.put(KEY_BUNKER, clientKey)
        prefs.edit()
            .putString("bunker_remote", remote)
            .putString("bunker_user", user)
            .putString("bunker_relays", moved.joinToString(" "))
            .remove("read_only_pubkey")
            .remove("signer_package")
            .apply()
        AppLog.add("signed in with a remote signer")
        activate(RemoteSigner(pool, clientKey, remote, moved, user, ::openAuthUrl))
    }

    /**
     * NIP-62: asks every relay to delete everything this key ever published, messages to it
     * included. It can't be undone. Sent as widely as possible, as the NIP asks of a request to
     * all relays; returns how many relays took it.
     */
    suspend fun requestVanish(reason: String): Int = withContext(Dispatchers.IO) {
        val active = signer.value ?: throw UserError(str(R.string.sign_in_first))
        refusePrivateKey(listOf(reason))
        val event = active.sign(Draft(author(), nowSeconds(), Kind.VANISH, listOf(listOf("relay", "ALL_RELAYS")), reason.trim()))
        val relays = LinkedHashSet<String>()
        relays += writeRelays()
        relays += readRelays()
        relays += dmRelays.value
        relays += searchRelays()
        relays += lookupRelays()
        relays += DEFAULT_RELAYS
        relays += DEFAULT_DM_RELAYS
        // Then everywhere else people on this phone's cache publish to.
        synchronized(relayLists) { relayLists.values.forEach { relays += it.write; relays += it.read } }
        val targets = relays.mapNotNull(::normalizeRelay).distinct().take(MAX_VANISH_RELAYS).toSet()
        val results = pool.publish(event, targets, timeoutMs = 15_000)
        val taken = results.count { it.value.ok }
        AppLog.add("request to vanish sent to ${targets.size} relays: $taken took it")
        taken
    }

    /**
     * Signs out and clears everything stored for the account. With other accounts on the phone,
     * this one is then removed and another takes its place.
     */
    suspend fun signOut() {
        // A courtesy to the remote signer; its client key goes either way, as the NIP requires.
        (signer.value as? RemoteSigner)?.let { runCatching { it.logout() } }
        secure.remove(KEY_BUNKER)
        sessionSubs.forEach(pool::close)
        sessionSubs.clear()
        secure.remove(KEY_SECRET)
        wallet.disconnect()
        prefs.edit().clear().apply()
        store.clearAll()
        // Other accounts on the phone still want their checks and their notifications.
        rescheduleChecks(leaving = true)
        Notifier.clear(context, accountId)
        signer.value = null
        sessionLoaded.value = false
        ownListsAt = 0L
        bookmarks.value = emptySet()
        trustedSet.value = emptySet()
        follows.value = emptySet()
        muted.value = emptySet()
        mutedWords.value = emptySet()
        mutedTags.value = emptySet()
        mutedThreads.value = emptySet()
        lists.value = emptyList()
        followedLists.value = emptyList()
        dmRelays.value = emptyList()
        myRelays.value = RelayList(DEFAULT_RELAYS, DEFAULT_RELAYS)
        withContext(Dispatchers.Main) {
            profiles.clear()
            stats.clear()
            onSignedOut(accountId)
        }
    }

    /**
     * Fetches the account's own lists, settings and unfinished note, which another device may have
     * changed. False if no relay answered.
     */
    private suspend fun fetchOwnLists(pubkey: String): Boolean {
        // Zino's settings go in the same request, by their `d` tag, not every app's data (NIP-78).
        val own = Filter(authors = listOf(pubkey), kinds = OWN_LISTS)
        val settings = Filter(authors = listOf(pubkey), kinds = listOf(Kind.APP_DATA), tags = mapOf("d" to listOf(SETTINGS_D)))
        val draft = Filter(authors = listOf(pubkey), kinds = listOf(Kind.DRAFT), tags = mapOf("d" to listOf(NOTE_DRAFT_D)))
        val sets = Filter(authors = listOf(pubkey), kinds = listOf(Kind.FOLLOW_SET, Kind.INTEREST_SET))
        val asked = (lookupRelays() + DEFAULT_RELAYS).toSet() + writeRelays()
        var answered = pool.query(asked, listOf(own, settings, draft, sets), onEvent = ::ingest).isNotEmpty()
        delay(300)
        // The relay list usually arrives in that first round. Lists kept only on the
        // account's own relays can only be found by asking those relays too (NIP-65).
        val mine = writeRelays() + readRelays() - asked
        if (mine.isNotEmpty()) {
            answered = pool.query(mine, listOf(own, settings, draft, sets), onEvent = ::ingest).isNotEmpty() || answered
            delay(300)
        }
        if (answered) ownListsAt = nowSeconds()
        return answered
    }

    /** When the account's own lists were last fetched, or 0 if they weren't since Zino started. */
    @Volatile private var ownListsAt = 0L
    private val catchingUp = java.util.concurrent.atomic.AtomicBoolean()

    /**
     * Fetches your own lists again when it's been a while, as Zino can stay in memory for days while
     * you use another device, or when the first try had no connection: Android may start Zino in the
     * background, where it opens none. If your relays changed, everything listens on the new ones.
     */
    private fun catchUp() {
        val pubkey = me ?: return
        if (!sessionLoaded.value || !pool.isVisible || nowSeconds() - ownListsAt < OWN_LISTS_EVERY_S) return
        if (!catchingUp.compareAndSet(false, true)) return
        scope.launch {
            try {
                val before = myRelays.value to dmRelays.value
                if (!fetchOwnLists(pubkey)) return@launch
                if (before != (myRelays.value to dmRelays.value)) {
                    startSession()
                    return@launch
                }
                fetchFollowedLists()
                if (prefs.getBoolean("settings_unsent", false)) settingsChanged()
                refreshTrustedNetwork()
            } finally {
                catchingUp.set(false)
            }
        }
    }

    /** When the app last came to the front with this account, and when its notifications were last up to date (ms). */
    @Volatile private var resumedAt = 0L
    @Volatile private var alertsCurrentAt = 0L

    /**
     * The app came to the front with this account. After a short trip away the relays are
     * [stillConnected], and notifications kept coming in all along.
     */
    fun resumed(stillConnected: Boolean = false) {
        if (!stillConnected) resumedAt = System.currentTimeMillis()
        if (listsUnread) scope.launch { reopenLists() }
        catchUp()
    }

    /**
     * The app went away. Notifications that arrived while it was open were there to see, so the next
     * background check starts from now, unless no relay got to send any.
     */
    fun left() {
        if (resumedAt > 0 && alertsCurrentAt >= resumedAt && prefs.contains("notify_since")) {
            prefs.edit().putLong("notify_since", nowSeconds()).apply()
        }
    }

    /** Long-lived subscriptions of the signed-in user; the pool closes the sockets in the background. */
    private fun startSession() {
        val pubkey = me ?: return
        scope.launch {
            fetchOwnLists(pubkey)
            sessionLoaded.value = true
            launch { fetchFollowedLists() }
            if (waiting.value > 0) launch { sendWaiting() }
            if (prefs.getBoolean("settings_unsent", false)) settingsChanged()
            refreshTrustedNetwork()
            // Our own zap provider, so that received zaps can be validated (NIP-57 Appendix F).
            store.latest(pubkey, Kind.METADATA)?.let(::parseProfile)?.let { profile ->
                runCatching { lnurlInfo(profile) }.getOrNull()?.let { store.setProvider(pubkey, it.nostrPubkey, nowSeconds()) }
            }
            sessionSubs.forEach(pool::close)
            sessionSubs.clear()
            startAlertSubscription(pubkey)
            startDmSubscription()
            // Nobody answered, perhaps as Zino was still in the background: once more if it's open now.
            if (ownListsAt == 0L) catchUp()
            // Zino may have come to the front just after its signer was asked in vain.
            if (pool.inForeground) reopenLists()
        }
    }

    /**
     * Listens on your read relays for replies, mentions, reactions, boosts and zaps from the last two
     * weeks. Relays that can compare lists (NIP-77) send only what's missing here and then just what's
     * new; the rest send the two weeks again, up to 200 events.
     */
    private fun startAlertSubscription(pubkey: String) {
        val relays = readRelays()
        val since = nowSeconds() - 14 * 86400
        scope.launch {
            val filter = Filter(kinds = ALERT_KINDS, tags = mapOf("p" to listOf(pubkey)), since = since)
            val synced = compareAndFetch(relays, filter, store.taggedSince(pubkey, ALERT_KINDS, since), "notifications", ::ingest)
            val tagged = mapOf("p" to listOf(pubkey))
            val current: (String, Boolean) -> Unit = { _, ok -> if (ok) alertsCurrentAt = System.currentTimeMillis() }
            if (synced.isNotEmpty()) {
                sessionSubs += pool.subscribe(synced, listOf(Filter(kinds = ALERT_KINDS, tags = tagged, since = nowSeconds() - 60)), onDone = current, onEvent = ::ingest)
            }
            if (synced.size < relays.size) {
                sessionSubs += pool.subscribe(relays - synced, listOf(Filter(kinds = ALERT_KINDS, tags = tagged, since = since, limit = 200)), onDone = current, onEvent = ::ingest)
            }
        }
    }

    /**
     * Compares the events matching [filter] with each relay (NIP-77) and fetches, by id, only the
     * ones missing here, handing each to [onEvent]. Returns the relays that could compare; the
     * others need a plain request instead.
     */
    private suspend fun compareAndFetch(
        relays: Set<String>,
        filter: Filter,
        have: List<Pair<Long, String>>,
        what: String,
        onEvent: (Event, String) -> Unit,
    ): Set<String> = coroutineScope {
        val compared = relays.map { url -> async { url to pool.missing(url, filter, have) } }.awaitAll()
        for ((url, ids) in compared) {
            if (ids.isNullOrEmpty()) continue
            AppLog.add("$url $what compared: ${ids.size} missing")
            // Fetched by id, in batches a relay will take in one filter.
            for (batch in ids.chunked(100)) pool.query(setOf(url), listOf(Filter(ids = batch)), 10_000, onEvent = onEvent)
        }
        val synced = compared.filter { it.second != null }.map { it.first }.toSet()
        if (synced.isNotEmpty()) AppLog.add("compared $what with ${synced.size} of ${relays.size} relays")
        synced
    }

    /**
     * Listens on your messaging relays for private messages, from just before the last one already
     * read. Relays that can compare lists (NIP-77) send only the messages missing here; the rest
     * send everything from that point, which repeats a few days of messages. A relay whose whole
     * history hasn't been read yet, because the app closed partway through, is asked for all of it.
     */
    private fun startDmSubscription() {
        val pubkey = me ?: return
        val relays = dmRelays.value.toSet()
        if (relays.isEmpty()) return
        val since = prefs.getLong("dm_since", 0L).let { if (it == 0L) null else minOf(it, nowSeconds()) - 3 * 86400 }
        val unread = if (since == null) relays else relays - prefs.getStringSet(DM_HISTORY, null).orEmpty()
        if (unread.isNotEmpty()) subscribeDms(pubkey, unread, null)
        val known = relays - unread
        if (since == null || known.isEmpty()) return
        scope.launch {
            val filter = Filter(kinds = listOf(Kind.GIFT_WRAP), tags = mapOf("p" to listOf(pubkey)), since = since)
            val synced = compareAndFetch(known, filter, store.wrapsSince(since), "inbox") { wrap, _ -> scope.launch { receiveWrap(wrap) } }
            // Compared relays are already up to date: from them, only what arrives from now on.
            if (synced.isNotEmpty()) subscribeDms(pubkey, synced, nowSeconds() - 60)
            if (synced.size < known.size) subscribeDms(pubkey, known - synced, since)
        }
    }

    /**
     * Subscribes to gift wraps for [pubkey] on [relays], from [since] on. A relay that doesn't say it
     * sent them all (NIP-67) is asked for older ones too, as many stop at a few hundred.
     */
    private fun subscribeDms(pubkey: String, relays: Set<String>, since: Long?) {
        val found = ConcurrentHashMap<String, AtomicInteger>()
        val oldest = ConcurrentHashMap<String, Long>()
        val finished = ConcurrentHashMap.newKeySet<String>()
        val answered = ConcurrentHashMap.newKeySet<String>()
        val opening = java.util.concurrent.ConcurrentLinkedQueue<Job>()
        val filter = Filter(kinds = listOf(Kind.GIFT_WRAP), tags = mapOf("p" to listOf(pubkey)), since = since)
        sessionSubs += pool.subscribe(
            relays,
            listOf(filter),
            // Counted per check: a reconnect asks again, and its count starts over.
            onDone = { url, ok ->
                if (ok) {
                    AppLog.add("$url inbox checked: ${found.remove(url)?.get() ?: 0} messages")
                    // Once per relay: a reconnect sends only what's new.
                    val from = oldest[url]
                    if (answered.add(url) && from != null) scope.launch {
                        val whole = url in finished || pool.older(url, filter, from) { wrap, _ -> opening += scope.launch { receiveWrap(wrap) } }
                        if (whole && since == null) {
                            opening.toList().joinAll()
                            rememberDmHistory(pubkey, url)
                        }
                    }
                }
            },
            onHint = { url, hint -> if (hint == Completeness.FINISHED) finished += url },
            onEvent = { wrap, url ->
                found.getOrPut(url) { AtomicInteger() }.incrementAndGet()
                oldest.merge(url, wrap.createdAt) { a, b -> minOf(a, b) }
                val job = scope.launch { receiveWrap(wrap) }
                if (url !in answered) opening += job
            },
        )
    }

    /**
     * Notes that all of a relay's private messages have been read, unless the account changed
     * meanwhile. A relay that sent nothing never gets here: some stay silent until signed in to.
     */
    private fun rememberDmHistory(pubkey: String, url: String) = synchronized(openedAt) {
        if (pubkey == me) prefs.edit().putStringSet(DM_HISTORY, prefs.getStringSet(DM_HISTORY, null).orEmpty() + url).apply()
    }

    // Publishing

    /**
     * Signs and publishes to our write relays, finishing when the first one accepts. Reaching the
     * read relays of everyone tagged (NIP-65) in a post or reaction happens afterwards, so it never holds anything up.
     * Leaving a screen can't stop a note that is already signed.
     */
    suspend fun publish(draft: Draft, extraRelays: Set<String> = emptySet()): Event {
        val active = signer.value ?: throw UserError(str(R.string.sign_in_first))
        // Whatever it's in: a post, a comment, a profile, a list. A boost only repeats what is already out.
        if (draft.kind != Kind.REPOST && draft.kind != Kind.GENERIC_REPOST) refusePrivateKey(listOf(draft.content) + draft.tags.flatten())
        // Trying again after a failure sends the very same signed event. A relay that got the first
        // try after all keeps one copy, as events are matched by id; a newly signed one would be a duplicate.
        val key = "${draft.pubkey}|${draft.kind}|${draft.tags}|${draft.content}"
        val earlier = unconfirmed[key]?.takeIf { nowSeconds() - it.createdAt < RETRY_SAME_EVENT_S }
        val event = earlier ?: active.sign(draft)
        val own = (writeRelays() + extraRelays).take(MAX_PUBLISH_RELAYS).toSet()
        val queued = withContext(NonCancellable) {
            // In the outbox from the moment it's signed, so closing the app or switching account now can't
            // lose it: it goes out next time, as the same event, so nobody sees it twice.
            hold(event, own)
            currentCoroutineContext()[HeldText]?.safe?.invoke()
            val result = pool.publishFirst(event, own)
            AppLog.add(
                "sent kind ${event.kind} to ${own.size} relays" + (if (earlier != null) " (again, same event)" else "") + ": " +
                    if (result.ok) "accepted" else "failed ${result.message}",
            )
            if (!result.ok && result.retryable) {
                unconfirmed.remove(key)
                keepForLater(event, own, show = true)
                return@withContext true
            }
            letGo(event)
            if (!result.ok) {
                unconfirmed[key] = event
                throw UserError(result.message.takeIf { it.isNotBlank() } ?: str(R.string.no_relay_accepted_this))
            }
            unconfirmed.remove(key)
            storeNow(event, own.first())
            false
        }
        if (!queued) scope.launch { runCatching { reachTagged(event, own) } }
        return event
    }

    /** Stops anything holding a private key from being made public: that can't be taken back. */
    private fun refusePrivateKey(texts: List<String>) {
        if (texts.any(::holdsPrivateKey)) throw UserError(str(R.string.that_has_a_private_key_in_it))
    }

    /** Puts an event that's about to be sent in the outbox, in case it's cut off. */
    private fun hold(event: Event, relays: Set<String>) {
        inFlight += event.id
        // With the phone's storage full it's sent all the same, only without the safety net.
        runCatching { store.queueOutgoing(event, relays, nowSeconds()) }.onFailure { AppLog.add("could not hold an event: $it") }
    }

    /** Takes an event out of the outbox once a relay took it, or all refused it. */
    private fun letGo(event: Event) {
        runCatching { store.removeOutgoing(event.id) }
        inFlight -= event.id
    }

    /** How many events wait for a connection, without those on their way right now. */
    private fun waitingCount(): Int = (store.outgoingCount() - inFlight.size).coerceAtLeast(0)

    /**
     * Keeps an event that no relay could take right now, to send once they can. With [show] it
     * also appears in the app at once, as if sent.
     */
    private fun keepForLater(event: Event, relays: Set<String>, show: Boolean) {
        inFlight -= event.id
        store.queueOutgoing(event, relays, nowSeconds())
        if (show) storeNow(event, relays.first())
        waiting.value = waitingCount()
        AppLog.add("kept kind ${event.kind} to send later")
        notices.tryEmit(str(R.string.waiting_notice))
    }

    private val sendingWaiting = Mutex()

    /**
     * Tries again to send everything waiting, through [via]. When an event still can't go and no
     * relay is connected, the phone is likely still offline, so it stops there. When others are
     * connected, only that event's relays are down, so it waits and the rest go ahead. Events
     * every one of its relays refuses are given up on, and so is anything still unsent after a few days. A reply
     * that goes out then also goes to the inboxes of the people it tags, as it would have right away.
     */
    suspend fun sendWaiting(via: RelayPool = pool) {
        if (!sendingWaiting.tryLock()) return
        try {
            val tooOld = nowSeconds() - OUTBOX_KEEP_S
            store.outgoingBefore(tooOld).forEach { giveUp(it, "too old") }
            // Any that can't even be read.
            store.dropOutgoingBefore(tooOld)
            var sent = 0
            coroutineScope {
                for ((event, relays) in store.outgoing()) {
                    if (event.id in inFlight) continue
                    val result = via.publishFirst(event, relays)
                    // One relay's no isn't the end while others haven't had their say.
                    if (!result.ok && !result.refused) {
                        // One dead relay mustn't hold up everything behind it for days.
                        if (via.anyLive) continue else break
                    }
                    if (!result.ok) {
                        giveUp(event, result.message)
                        continue
                    }
                    sent++
                    // One cut off while it was being sent isn't in the app yet.
                    storeNow(event, relays.first())
                    // Alongside the rest, as inboxes can be slow. It's only done with once those have had
                    // it too: a background check cut off before that sends the same event again.
                    launch {
                        runCatching { reachTagged(event, relays, via) }.onFailure { if (it is CancellationException) throw it }
                        store.removeOutgoing(event.id)
                    }
                }
            }
            val left = waitingCount()
            waiting.value = left
            if (sent > 0) {
                AppLog.add("sent $sent waiting events")
                if (left == 0) notices.tryEmit(str(R.string.sent_notice))
            }
        } finally {
            sendingWaiting.unlock()
        }
    }

    /** The news in [gaveUp] was shown. */
    fun gaveUpSeen() {
        prefs.edit().remove(GAVE_UP).apply()
        gaveUp.value = null
    }

    /**
     * Gives up on an event that waited to be sent. It showed as sent all along, so it's taken back out
     * of the app, its text goes back where it was written, and the news is kept until Zino is open.
     */
    internal fun giveUp(event: Event, why: String) {
        store.removeOutgoing(event.id)
        AppLog.add("gave up on waiting kind ${event.kind}: $why")
        val news = when {
            event.kind == Kind.GIFT_WRAP -> {
                // Your own copy of a message, for your other devices: the message itself went out.
                if (event.tags.value("p") == me) return
                R.string.gave_up_on_message
            }
            // The older version is gone from here, so the new one stays: without a list, nothing could be added to it.
            Kind.isReplaceable(event.kind) || Kind.isAddressable(event.kind) -> R.string.gave_up_on_change
            else -> {
                store.forget(event.id)
                main.post { deleted[event.id] = true }
                refreshStats(event.tags.values("e").filter(Hex::isKey).distinct())
                changes.tryEmit(Unit)
                if (event.kind == Kind.NOTE || event.kind == Kind.COMMENT || event.kind == Kind.POLL) {
                    putBack(threadRef(event).parent?.let { "reply:$it" } ?: NEW_NOTE, event.content)
                    R.string.gave_up_on_post
                } else {
                    R.string.gave_up_on_change
                }
            }
        }
        val text = str(news)
        prefs.edit().putString(GAVE_UP, text).apply()
        gaveUp.value = text
    }

    /** Signed events no relay confirmed, by what they say, so a retry reuses them. */
    private val unconfirmed = ConcurrentHashMap<String, Event>()

    /**
     * Sends a post to the inboxes of people it mentions, so they see it even if they don't read
     * your relays.
     */
    private suspend fun reachTagged(event: Event, sent: Set<String>, via: RelayPool = pool) {
        val tagged = addressees(event)
        if (tagged.isEmpty()) return
        ensureRelayLists(tagged, via)
        val took = via.publish(event, inboxesFor(event, sent)).filterValues { it.ok }.keys
        // NIP-65: help whoever reads this find us. Only where the post went in: a relay that just
        // refused it, or couldn't be reached, would only refuse or fail again.
        if (event.kind != Kind.RELAYS && took.isNotEmpty()) store.latest(event.pubkey, Kind.RELAYS)?.let { via.publish(it, took) }
    }

    /** The people a post speaks to: those it tags, unless it's a list or report that only names them. */
    private fun addressees(event: Event): List<String> =
        if (event.kind in Kind.ADDRESSED) event.tags.values("p").distinct().filter(Hex::isKey).take(20) else emptyList()

    /** The inbox relays of the people a post speaks to, by the relay lists known here, without those it was [sent] to. */
    internal fun inboxesFor(event: Event, sent: Set<String>): Set<String> =
        (addressees(event).flatMap { relaysOf(it)?.read.orEmpty().take(3) }.toSet() - sent).take(MAX_PUBLISH_RELAYS).toSet()

    /** Shows [change] on a note at once. The real counts follow, which undoes it if sending failed. */
    private suspend fun tentatively(id: String, change: (Stats) -> Stats, send: suspend () -> Unit) {
        withContext(Dispatchers.Main) { stats[id] = change(stats[id] ?: Stats()) }
        try {
            send()
        } finally {
            withContext(NonCancellable) {
                delay(150)
                refreshStats(listOf(id))
            }
        }
    }

    /** Your public key, or a "Sign in first" error. */
    private fun author(): String = me ?: throw UserError(str(R.string.sign_in_first))

    /** Relays to name with a mention of someone: where they post. */
    fun mentionRelays(pubkey: String): List<String> = relaysOf(pubkey)?.write.orEmpty().take(2)

    /** A relay where a post can be found, to include with a link to it. */
    fun hintFor(id: String): String = store.relayOf(id)?.takeIf { it.isNotEmpty() } ?: writeRelays().firstOrNull() ?: ""

    /** NIP-09. Relays decide whether to honour this, which the confirmation says. */
    suspend fun deleteNote(event: Event) {
        publish(Draft(author(), nowSeconds(), Kind.DELETION, listOf(listOf("e", event.id)) + addressTags(event) + listOf(listOf("k", event.kind.toString())), ""))
        withContext(Dispatchers.Main) { deleted[event.id] = true }
    }

    /** NIP-56. */
    suspend fun report(event: Event, type: String) {
        publish(Draft(author(), nowSeconds(), Kind.REPORT, reportTags(event, type), ""))
    }

    /** Bookmarks stay private: the list is encrypted to ourselves, as NIP-51 provides. */
    suspend fun setBookmarked(event: Event, saved: Boolean) = followsLock.withLock {
        val active = signer.value ?: throw UserError(str(R.string.sign_in_first))
        val me = active.pubkey
        if (!latestFromRelays(me, Kind.BOOKMARKS)) throw UserError(str(R.string.could_not_reach_your_relays_try))
        val current = store.latest(me, Kind.BOOKMARKS)
        refuseOldFormat(current, R.string.your_bookmarks_use_an_old_format)
        val items = ArrayList<List<String>>()
        if (current != null && current.content.isNotBlank()) {
            val list = org.json.JSONArray(active.nip44Decrypt(current.content, me, background = false))
            for (i in 0 until list.length()) {
                val tag = list.optJSONArray(i) ?: continue
                items += List(tag.length()) { tag.optString(it) }
            }
        }
        items.removeAll { it.size >= 2 && it[0] == "e" && it[1] == event.id }
        if (saved) items += listOf("e", event.id, hintFor(event.id))
        val content = active.nip44Encrypt(tagsToJson(items), me)
        val publicTags = current?.tags.orEmpty().filterNot { it.size >= 2 && it[0] == "e" && it[1] == event.id }
        val published = publish(Draft(me, after(current), Kind.BOOKMARKS, publicTags, content))
        delay(100)
        applyBookmarks(published)
    }

    /** Adds uploaded media to a post: their addresses in the text and imeta tags (NIP-92). */
    private fun withMedia(text: String, media: List<Upload>): Pair<String, List<List<String>>> {
        val body = (listOf(text.trim()) + media.map { it.url }).filter { it.isNotEmpty() }.joinToString("\n")
        return body to media.map { imetaTag(it.url, it.type, it.sha256, it.width, it.height, it.size) }
    }

    /** Posts a note, with media and a content warning if chosen. */
    suspend fun postNote(text: String, media: List<Upload> = emptyList(), sensitive: Boolean = false): Event {
        val (body, imeta) = withMedia(text, media)
        val (content, tags) = prepareContent(body)
        return publish(Draft(author(), nowSeconds(), Kind.NOTE, tags + imeta + warningTags(sensitive), content))
    }

    /** The tag that hides a post behind a warning (NIP-36), if it's marked sensitive. */
    private fun warningTags(sensitive: Boolean): Tags = if (sensitive) listOf(listOf("content-warning")) else emptyList()

    /** Replies to a post: a note for notes, a comment (NIP-22) for anything else. */
    suspend fun reply(parent: Event, text: String, media: List<Upload> = emptyList()): Event {
        val (body, imeta) = withMedia(text, media)
        val (content, extra) = prepareContent(body)
        val (kind, tags) = replyTags(parent, hintFor(parent.id), me, extra.values("p"))
        return publish(Draft(author(), nowSeconds(), kind, (tags + extra).distinct() + imeta, content))
    }

    /** Highlights a passage of a post or article (NIP-84), with an optional comment. */
    suspend fun highlight(source: Event, passage: String, comment: String): Event =
        publish(Draft(author(), nowSeconds(), Kind.HIGHLIGHT, highlightTags(source, passage, comment, hintFor(source.id)), passage.trim()))

    /** Highlights a passage of a web page (NIP-84), with an optional comment. */
    suspend fun highlightPage(url: String, passage: String, comment: String): Event =
        publish(Draft(author(), nowSeconds(), Kind.HIGHLIGHT, pageHighlightTags(url, comment), passage.trim()))

    /** Posts a recorded voice message (NIP-A0): the recording is uploaded, and its address is the content. */
    suspend fun postVoice(bytes: ByteArray, seconds: Int, waveform: List<Int>): Event {
        val upload = media.upload(bytes, "audio/mp4")
        val tags = listOf(voiceImeta(upload.url, upload.sha256, upload.size, seconds, waveform))
        return publish(Draft(author(), nowSeconds(), Kind.VOICE, tags, upload.url))
    }

    /** Answers a post with a recorded voice message (NIP-A0, tagged as NIP-22 says). */
    suspend fun replyVoice(parent: Event, bytes: ByteArray, seconds: Int, waveform: List<Int>): Event {
        val upload = media.upload(bytes, "audio/mp4")
        val tags = commentTags(parent, hintFor(parent.id)) + listOf(voiceImeta(upload.url, upload.sha256, upload.size, seconds, waveform))
        return publish(Draft(author(), nowSeconds(), Kind.VOICE_REPLY, tags, upload.url))
    }

    /** Quotes a post in a new note (NIP-18). */
    suspend fun quote(target: Event, text: String, media: List<Upload> = emptyList()): Event {
        val hint = hintFor(target.id)
        val reference = Nip19.nevent(target.id, listOf(hint).filter { it.isNotEmpty() }, target.pubkey)
        val (body, imeta) = withMedia(text, media)
        val (content, tags) = prepareContent("$body\n\nnostr:$reference")
        return publish(Draft(author(), nowSeconds(), Kind.NOTE, tags + imeta, content))
    }

    /** Takes back your boost of a post, and any second one from before or from another app (NIP-09). */
    suspend fun unboost(target: Event) {
        val me = author()
        val mine = store.myBoosts(target.id, me)
        if (mine.isEmpty()) return
        val tags = mine.map { listOf("e", it.id) } + mine.map { listOf("k", it.kind.toString()) }.distinct()
        tentatively(target.id, { it.copy(boosts = (it.boosts - 1).coerceAtLeast(0), mineBoosted = false) }) {
            publish(Draft(me, nowSeconds(), Kind.DELETION, tags, ""))
            // Off any feed that's showing it, too.
            withContext(Dispatchers.Main) { mine.forEach { deleted[it.id] = true } }
        }
    }

    /** Boosts a post: kind 6 for notes, kind 16 for anything else (NIP-18). Once is enough. */
    suspend fun boost(target: Event) {
        if (store.myBoosts(target.id, author()).isNotEmpty()) return
        val hint = hintFor(target.id)
        val generic = target.kind != Kind.NOTE
        val tags = ArrayList<List<String>>()
        tags += listOf("e", target.id, hint)
        tags += addressTags(target, hint)
        tags += listOf("p", target.pubkey)
        if (generic) tags += listOf("k", target.kind.toString())
        val protected = target.tags.any { it.firstOrNull() == "-" }
        tentatively(target.id, { if (it.mineBoosted) it else it.copy(boosts = it.boosts + 1, mineBoosted = true) }) {
            publish(Draft(author(), nowSeconds(), if (generic) Kind.GENERIC_REPOST else Kind.REPOST, tags, if (protected) "" else target.toJson()))
        }
    }

    /** Reacts to a post with an emoji (NIP-25). */
    suspend fun react(target: Event, content: String = DEFAULT_REACTION) {
        val hint = hintFor(target.id)
        val tags = listOf(
            listOf("e", target.id, hint, target.pubkey),
            listOf("p", target.pubkey, hint),
            listOf("k", target.kind.toString()),
        ) + addressTags(target, hint)
        val shown = { s: Stats -> s.copy(mine = reactionGlyph(content), reactions = s.reactions + if (s.mine == null) 1 else 0, mineReacted = true) }
        tentatively(target.id, shown) { publish(Draft(author(), nowSeconds(), Kind.REACTION, tags, content)) }
    }

    /** NIP-09: reactions are taken back by asking relays to delete them. */
    suspend fun unreact(target: Event) {
        val me = author()
        val mine = store.myReactions(target.id, me)
        if (mine.isEmpty()) return
        val tags = mine.map { listOf("e", it.id) } + listOf(listOf("k", Kind.REACTION.toString()))
        val hidden = { s: Stats ->
            s.copy(mine = null, reactions = (s.reactions - 1).coerceAtLeast(0), mineReacted = false, top = if (s.reactions <= 1) emptyList() else s.top)
        }
        tentatively(target.id, hidden) { publish(Draft(me, nowSeconds(), Kind.DELETION, tags, "")) }
    }

    /**
     * Saves profile fields, keeping anything else the profile already had. Fetches the latest
     * version first so nothing set in another app is lost.
     */
    suspend fun saveProfile(fields: Map<String, String>) {
        val pubkey = author()
        if (!latestFromRelays(pubkey, Kind.METADATA)) throw UserError(str(R.string.could_not_reach_your_relays_try))
        if (store.latest(pubkey, Kind.METADATA) == null && !safeToStartList()) {
            throw UserError(str(R.string.your_profile_has_not_been_found))
        }
        val current = store.latest(pubkey, Kind.METADATA)
        val o = runCatching { JSONObject(current?.content ?: "{}") }.getOrDefault(JSONObject())
        val before = o.toString()
        fields.forEach { (key, value) -> if (value.isBlank()) o.remove(key) else o.put(key, value.trim()) }
        // Deprecated field names are dropped when a profile is rewritten (NIP-24).
        o.remove("displayName")
        o.remove("username")
        // Nothing changed, as when only the status or linked accounts were edited: nothing to send.
        if (current != null && o.toString() == before) return
        // The tags hold the pictures for custom emoji in the name and bio (NIP-30), so they stay.
        publish(Draft(pubkey, after(current), Kind.METADATA, current?.tags.orEmpty(), o.toString()))
    }

    /** NIP-38: someone's current statuses, what they're doing and what they're listening to. */
    suspend fun statusesOf(pubkey: String): List<Status> = withContext(Dispatchers.IO) {
        val newest = HashMap<String, Event>()
        pool.query(
            (relaysOf(pubkey)?.write.orEmpty() + readRelays() + DEFAULT_RELAYS).take(8).toSet(),
            listOf(Filter(authors = listOf(pubkey), kinds = listOf(Kind.STATUS), tags = mapOf("d" to listOf("general", "music")), limit = 4)),
        ) { e, _ ->
            val d = e.tags.value("d").orEmpty()
            synchronized(newest) { if ((newest[d]?.createdAt ?: 0) < e.createdAt) newest[d] = e }
        }
        // General first, then music.
        listOfNotNull(newest["general"], newest["music"]).mapNotNull { parseStatus(it) }
    }

    /** Your profile's fields as last published, asking relays too; empty when none was found. */
    suspend fun ownProfile(): JSONObject =
        newestOf(author(), Kind.METADATA)?.let { runCatching { JSONObject(it.content) }.getOrNull() } ?: JSONObject()

    /** NIP-39: the accounts elsewhere someone has linked to their key. */
    suspend fun identitiesOf(pubkey: String): List<Identity> =
        newestOf(pubkey, Kind.IDENTITIES)?.let(::parseIdentities).orEmpty()

    /** NIP-A3: the addresses someone says they can be paid at. */
    suspend fun paymentTargetsOf(pubkey: String): List<PaymentTarget> =
        newestOf(pubkey, Kind.PAYMENT_TARGETS)?.let(::parsePaymentTargets).orEmpty()

    /** Someone's newest event of a replaceable kind, stored here or on the relays likely to have it. */
    private suspend fun newestOf(pubkey: String, kind: Int): Event? = withContext(Dispatchers.IO) {
        var newest: Event? = store.latest(pubkey, kind)
        pool.query(
            (relaysOf(pubkey)?.write.orEmpty() + lookupRelays() + DEFAULT_RELAYS).take(8).toSet(),
            listOf(Filter(authors = listOf(pubkey), kinds = listOf(kind), limit = 1)),
        ) { e, relay ->
            ingest(e, relay)
            synchronized(this@Core) { if ((newest?.createdAt ?: 0) < e.createdAt) newest = e }
        }
        newest
    }

    /**
     * Whether a GitHub link checks out: the gist is the account's own and holds this npub, as NIP-39
     * asks. The other platforms need a login to read their posts, so they're shown unchecked.
     */
    suspend fun verifyIdentity(pubkey: String, identity: Identity): Boolean = withContext(Dispatchers.IO) {
        if (identity.platform != "github") return@withContext false
        if (identity.proof.isEmpty() || !identity.proof.all { it.isLetterOrDigit() }) {
            AppLog.add("GitHub link for ${identity.name}: \"${identity.proof}\" isn't a gist ID")
            return@withContext false
        }
        val gist = try {
            Http.json("https://api.github.com/gists/${identity.proof}")
        } catch (e: Exception) {
            AppLog.add("GitHub link for ${identity.name}: couldn't read the gist (${e.message})")
            return@withContext false
        }
        val owner = gist.optJSONObject("owner")?.optString("login").orEmpty()
        val files = gist.optJSONObject("files")
        val npub = Nip19.npub(pubkey)
        val hasKey = files != null && files.keys().asSequence().any { files.optJSONObject(it)?.optString("content").orEmpty().contains(npub) }
        when {
            !owner.equals(identity.name, ignoreCase = true) -> AppLog.add("GitHub link for ${identity.name}: the gist belongs to \"$owner\"")
            !hasKey -> AppLog.add("GitHub link for ${identity.name}: the gist doesn't contain this account's npub")
            else -> return@withContext true
        }
        false
    }

    /** Sets your general status; empty clears it (NIP-38). It can be set to end after [hours]. */
    suspend fun setStatus(text: String, hours: Int? = null) {
        val tags = ArrayList<List<String>>()
        tags += listOf("d", "general")
        if (text.isNotBlank() && hours != null) tags += listOf("expiration", (nowSeconds() + hours * 3600L).toString())
        publish(Draft(author(), nowSeconds(), Kind.STATUS, tags, text.trim()))
    }

    /**
     * Changes your linked accounts (kind 10011), starting from the newest copy on your relays. Only
     * what was [added] or [removed] changes, so one that couldn't be loaded isn't lost.
     */
    suspend fun changeIdentities(added: List<Identity>, removed: List<Identity>) {
        val pubkey = author()
        if (!latestFromRelays(pubkey, Kind.IDENTITIES)) throw UserError(str(R.string.could_not_reach_your_relays_try))
        val current = store.latest(pubkey, Kind.IDENTITIES)
        publish(Draft(pubkey, after(current), Kind.IDENTITIES, withIdentities(current?.tags.orEmpty(), added, removed), current?.content.orEmpty()))
    }

    /**
     * Changes your payment addresses (NIP-A3, kind 10133), starting from the newest copy on your
     * relays. Only what was [added] or [removed] changes, so an address missing from the screen
     * because it couldn't be loaded isn't lost.
     */
    suspend fun changePaymentTargets(added: List<PaymentTarget>, removed: List<PaymentTarget>) {
        val pubkey = author()
        if (!latestFromRelays(pubkey, Kind.PAYMENT_TARGETS)) throw UserError(str(R.string.could_not_reach_your_relays_try))
        val current = store.latest(pubkey, Kind.PAYMENT_TARGETS)
        publish(Draft(pubkey, after(current), Kind.PAYMENT_TARGETS, withPaymentTargets(current?.tags.orEmpty(), added, removed), current?.content ?: ""))
    }

    /** Replaceable lists are edited from the newest copy on the network, never from a stale one. */
    private suspend fun latestFromRelays(pubkey: String, kind: Int): Boolean {
        val own = writeRelays()
        // The newest copy lives on the account's write relays, so one of those has to have answered.
        return newestFromRelays(pubkey, kind).any { it in own }
    }

    /** Stores the newest copy of a replaceable event the relays have, and returns the ones that answered. */
    private suspend fun newestFromRelays(pubkey: String, kind: Int): Set<String> {
        val newest = java.util.concurrent.atomic.AtomicReference<Pair<Event, String>?>()
        val answered = pool.query(
            writeRelays() + readRelays() + lookupRelays() + DEFAULT_RELAYS,
            listOf(Filter(authors = listOf(pubkey), kinds = listOf(kind), limit = 1)),
        ) { e, relay ->
            if (e.pubkey == pubkey && e.kind == kind) {
                newest.updateAndGet { old -> if (old != null && old.first.createdAt >= e.createdAt) old else e to relay }
            }
        }
        // Stored here and now, as the change about to be made starts from what's in the database.
        newest.get()?.let { (e, relay) -> storeNow(e, relay) }
        return answered
    }

    /**
     * Before a list from the screen replaces one of yours whole: gets the newest copy, and stops if
     * [current] then isn't the list that was [shown], as when yours hadn't loaded and Zino's defaults
     * were on screen. Any relay's answer will do, as your own may be the ones you're replacing.
     */
    private suspend fun <T> checkShown(kind: Int, shown: T, current: () -> T) {
        if (newestFromRelays(author(), kind).isEmpty()) throw UserError(str(R.string.could_not_reach_your_relays_try))
        if (current() != shown) throw UserError(str(R.string.this_list_has_changed))
    }

    /**
     * The time for a new version of [current]: later than it even within the same second or when the
     * other device's clock runs ahead, as relays and Zino keep the older one otherwise.
     */
    private fun after(current: Event?): Long = maxOf(nowSeconds(), (current?.createdAt ?: 0L) + 1)

    /** Your newest mute list, ready to be changed. Null if you have none. */
    private suspend fun newestMutes(me: String): Event? {
        if (!latestFromRelays(me, Kind.MUTES)) throw UserError(str(R.string.could_not_reach_your_relays_try))
        return store.latest(me, Kind.MUTES).also { refuseOldFormat(it, R.string.your_mute_list_uses_an_old_format) }
    }

    /**
     * Stops a change to a list whose private part is in the old NIP-04 form ("?iv="), saying [why].
     * Zino can't read that part, so writing the list again would either lose it or publish the
     * deprecated format once more.
     */
    internal fun refuseOldFormat(list: Event?, why: Int) {
        if (list != null && "?iv=" in list.content) throw UserError(str(why))
    }

    /** True when a missing list really means the account has none, so writing one loses nothing. */
    private fun safeToStartList(): Boolean =
        prefs.getBoolean("account_created_here", false) || prefs.getBoolean("confirmed_no_follow_list", false)

    /**
     * Follows or unfollows someone, starting from the newest follow list on your relays so no
     * follow is lost.
     */
    suspend fun setFollowing(pubkey: String, follow: Boolean) = followsLock.withLock {
        val me = author()
        if (!latestFromRelays(me, Kind.FOLLOWS)) throw UserError(str(R.string.could_not_reach_your_relays_try))
        val current = store.latest(me, Kind.FOLLOWS)
        if (current == null && !safeToStartList()) {
            // Publishing now would replace a list we simply failed to find.
            throw UserError(str(R.string.your_follow_list_has_not_been))
        }
        val tags = current?.tags.orEmpty().filterNot { it.size >= 2 && it[0] == "p" && it[1] == pubkey }
        val next: Tags = if (follow) tags + listOf(listOf("p", pubkey)) else tags
        // Old content is dropped, not copied: some apps kept a relay list there, which NIP-24 deprecates.
        publish(Draft(me, after(current), Kind.FOLLOWS, next, ""))
        Unit
    }

    /**
     * Mutes or unmutes someone, starting from the newest mute list on your relays. They're muted
     * publicly, and unmuting takes them out of both the public and the private part.
     */
    suspend fun setMuted(pubkey: String, mute: Boolean) = followsLock.withLock {
        val me = author()
        val current = newestMutes(me)
        if (mute) {
            publish(Draft(me, after(current), Kind.MUTES, withEntry(current?.tags.orEmpty(), "p", pubkey, true), current?.content ?: ""))
        } else if (current != null) {
            val (tags, content) = withoutMutes(current, "p") { it == pubkey }
            publish(Draft(me, after(current), Kind.MUTES, tags, content))
        }
        muted.value = if (mute) muted.value + pubkey else muted.value - pubkey
    }

    /**
     * Mutes the thread a post belongs to, at the post that started it, so every reply is covered
     * (NIP-51 `e`). A comment that names its root only by address is muted by itself, as the mute
     * list has no entry for addresses.
     */
    suspend fun muteThread(event: Event) = followsLock.withLock {
        val me = author()
        val current = newestMutes(me)
        val root = threadRef(event).root?.takeIf(Hex::isKey) ?: event.id
        publish(Draft(me, after(current), Kind.MUTES, withEntry(current?.tags.orEmpty(), "e", root, true), current?.content ?: ""))
        mutedThreads.value += root
        changes.tryEmit(Unit)
    }

    /** Unmutes threads, starting from the newest mute list on your relays. */
    suspend fun unmuteThreads(ids: Set<String>) = followsLock.withLock {
        val me = author()
        newestMutes(me)?.let { current ->
            val (tags, content) = withoutMutes(current, "e") { it in ids }
            publish(Draft(me, after(current), Kind.MUTES, tags, content))
        }
        mutedThreads.value -= ids
        changes.tryEmit(Unit)
    }

    /**
     * A mute list's public tags and encrypted content without the entries named [name] whose value
     * matches, taken out of both since other apps often mute privately. The content is only written
     * again if it held one. Lists in the old NIP-04 form never get here (`refuseOldFormat`).
     */
    internal suspend fun withoutMutes(list: Event, name: String, matches: (String) -> Boolean): Pair<Tags, String> {
        val active = signer.value ?: throw UserError(str(R.string.sign_in_first))
        val unwanted = { tag: List<String> -> tag.size >= 2 && tag[0] == name && matches(tag[1]) }
        val tags = list.tags.filterNot(unwanted)
        if (list.content.isBlank()) return tags to list.content
        val items = parseTags(org.json.JSONArray(active.nip44Decrypt(list.content, active.pubkey, background = false)))
        if (items.none(unwanted)) return tags to list.content
        return tags to active.nip44Encrypt(tagsToJson(items.filterNot(unwanted)), active.pubkey)
    }

    /** A NIP-65 relay list event: each relay marked read, write or both. */
    private fun relayListDraft(pubkey: String, list: RelayList, at: Long = nowSeconds()): Draft {
        val tags = (list.read + list.write).distinct().map { url ->
            when {
                url in list.read && url in list.write -> listOf("r", url)
                url in list.read -> listOf("r", url, "read")
                else -> listOf("r", url, "write")
            }
        }
        return Draft(pubkey, at, Kind.RELAYS, tags, "")
    }

    /** A NIP-17 messaging relay list event. */
    private fun dmRelayDraft(pubkey: String, relays: List<String>, at: Long = nowSeconds()) =
        Draft(pubkey, at, Kind.DM_RELAYS, relays.map { listOf("relay", it) }, "")

    /** Saves your relay list, sending it to lookup relays too so others can find it. */
    suspend fun saveRelays(list: RelayList) {
        val pubkey = author()
        checkShown(Kind.RELAYS, myRelays.value) { myRelays.value }
        publish(relayListDraft(pubkey, list, after(store.latest(pubkey, Kind.RELAYS))), extraRelays = (lookupRelays() + DEFAULT_RELAYS + myRelays.value.write).toSet())
        myRelays.value = list.orDefaults()
        startSession()
    }

    /** Saves your messaging relays and starts listening on them. */
    suspend fun saveDmRelays(relays: List<String>) {
        val pubkey = author()
        checkShown(Kind.DM_RELAYS, dmRelays.value) { dmRelays.value }
        publish(dmRelayDraft(pubkey, relays, after(store.latest(pubkey, Kind.DM_RELAYS))), extraRelays = lookupRelays().toSet() + relays)
        dmRelays.value = relays
        startSession()
    }

    // Lightning

    /**
     * What a lightning address's server says about paying it (LNURL-pay): where to ask for
     * invoices, the limits, and its zap key if it supports zaps.
     */
    data class LnurlInfo(val callback: String, val min: Long, val max: Long, val nostrPubkey: String?, val url: String)

    /** The LNURL-pay address for a profile's lightning address (lud16) or LNURL (lud06). */
    private fun lnurlEndpoint(profile: Profile): String? {
        profile.lud16?.let {
            val at = it.lastIndexOf('@')
            if (at > 0) return "https://${it.substring(at + 1)}/.well-known/lnurlp/${it.substring(0, at)}"
        }
        return profile.lud06?.let(Bech32Lnurl::decode)
    }

    /** Asks a lightning address's server how to pay it. */
    private fun lnurlInfo(profile: Profile): LnurlInfo? {
        val url = lnurlEndpoint(profile) ?: return null
        // Asked without a tap, for anyone zapped, so only on the public internet.
        val o = Http.publicJson(url, redirects = 5)
        val nostrKey = o.optString("nostrPubkey").takeIf { o.optBoolean("allowsNostr") && Hex.isKey(it) }
        return LnurlInfo(o.getString("callback"), o.optLong("minSendable"), o.optLong("maxSendable"), nostrKey, url)
    }

    /** Someone's profile, from memory, the database, or relays. */
    private suspend fun profileOf(pubkey: String): Profile {
        withContext(Dispatchers.Main) { profiles[pubkey] }?.let { return it }
        store.latest(pubkey, Kind.METADATA)?.let { return parseProfile(it) }
        pool.query((lookupRelays() + DEFAULT_RELAYS).toSet(), listOf(Filter(authors = listOf(pubkey), kinds = listOf(Kind.METADATA))), onEvent = ::ingest)
        delay(150)
        return store.latest(pubkey, Kind.METADATA)?.let(::parseProfile) ?: throw UserError(str(R.string.could_not_load_that_profile))
    }

    /** NIP-57 for one recipient: returns the invoice to pay. */
    private suspend fun zapInvoice(recipient: String, target: Event?, msats: Long, comment: String): String {
        val profile = profileOf(recipient)
        val info = withContext(Dispatchers.IO) { lnurlInfo(profile) }
            ?: throw UserError(str(R.string.x_has_no_lightning_address, displayName(recipient)))
        if (info.nostrPubkey == null) throw UserError(str(R.string.x_s_lightning_address_does_not, displayName(recipient)))
        if (msats < info.min || (info.max > 0 && msats > info.max)) throw UserError(str(R.string.that_amount_is_outside_what_this))
        val lnurl = Bech32Lnurl.encode(info.url)
        val receiptRelays = (readRelays() + relaysOf(recipient)?.read.orEmpty()).take(6)
        val tags = ArrayList<List<String>>()
        tags += listOf("relays") + receiptRelays
        tags += listOf("amount", msats.toString())
        tags += listOf("lnurl", lnurl)
        tags += listOf("p", recipient)
        target?.let {
            tags += listOf("e", it.id)
            tags += addressTags(it)
            tags += listOf("k", it.kind.toString())
        }
        val active = signer.value ?: throw UserError(str(R.string.sign_in_first))
        // Zap requests are published by the recipient's wallet service, inside the receipt.
        refusePrivateKey(listOf(comment))
        val request = active.sign(Draft(active.pubkey, nowSeconds(), Kind.ZAP_REQUEST, tags, comment))
        val separator = if (info.callback.contains('?')) '&' else '?'
        val url = info.callback + separator + "amount=$msats&nostr=" + URLEncoder.encode(request.toJson(), "UTF-8") + "&lnurl=$lnurl"
        val response = withContext(Dispatchers.IO) { Http.json(url) }
        val invoice = response.optString("pr").takeIf { it.isNotEmpty() }
            ?: throw UserError(response.optString("reason").ifEmpty { str(R.string.no_invoice_came_back) })
        if (bolt11Msats(invoice) != msats) throw UserError(str(R.string.the_invoice_amount_does_not_match))
        store.setProvider(recipient, info.nostrPubkey, nowSeconds())
        return invoice
    }

    /** Pays through the connected wallet, or returns the invoices for an external wallet app. */
    suspend fun zap(target: Event?, recipient: String?, sats: Long, comment: String): List<String> {
        val splits = when {
            target != null -> zapSplits(target)
            recipient != null -> listOf(recipient to 1.0)
            else -> emptyList()
        }
        val shares = splits.map { (who, share) -> who to ((sats * 1000 * share).toLong() / 1000).coerceAtLeast(1) * 1000 }
        if (!wallet.connected.value) return shares.map { (who, msats) -> zapInvoice(who, target, msats, comment) }
        val purpose = "${target?.id ?: recipient}|$sats"
        val zap = partialZaps[purpose]?.takeIf { nowSeconds() - it.at < PARTIAL_ZAP_S } ?: PartialZap(nowSeconds()).also { partialZaps[purpose] = it }
        val left = shares.indices.filter { it !in zap.paid }
        // Every invoice comes first, so someone who can't be zapped stops it before anyone is paid.
        val invoices = left.map { i ->
            val (who, msats) = shares[i]
            i to (wallet.openInvoice("$purpose|$i") ?: zapInvoice(who, target, msats, comment))
        }
        for ((i, invoice) in invoices) {
            try {
                wallet.payFor("$purpose|$i", invoice)
            } catch (e: UserError) {
                if (zap.paid.isEmpty()) throw e
                throw UserError(str(R.string.x_of_x_shares_were_paid, zap.paid.size, shares.size, e.message))
            }
            zap.paid += i
        }
        partialZaps.remove(purpose)
        target?.let { statsFetchedReset(it.id) }
        return emptyList()
    }

    /** A split zap under way: when it started, and which shares are paid, so trying again pays only the rest. */
    private class PartialZap(val at: Long, val paid: MutableSet<Int> = ConcurrentHashMap.newKeySet())

    private val partialZaps = ConcurrentHashMap<String, PartialZap>()

    /** Forgets a post's counters for a moment and reloads them, so a zap just sent shows up. */
    private fun statsFetchedReset(id: String) {
        synchronized(statsFetched) { statsFetched.remove(id) }
        scope.launch {
            delay(2500)
            wantStats(id)
        }
    }

    // Private messages (NIP-17, NIP-59)

    /** Stores the message inside a gift wrap and returns its sender, when it can be opened. */
    internal suspend fun receiveWrap(wrap: Event): String? {
        if (store.hasWrap(wrap.id)) {
            store.addWrap(wrap.id, wrap.createdAt)
            return null
        }
        val active = signer.value ?: return null
        try {
            val seal = Event.parse(active.nip44Decrypt(wrap.content, wrap.pubkey)) ?: throw IllegalStateException()
            check(seal.kind == Kind.SEAL && seal.isValid() && seal.tags.isEmpty())
            val rumor = Event.parseRumor(active.nip44Decrypt(seal.content, seal.pubkey)) ?: throw IllegalStateException()
            check(rumor.pubkey == seal.pubkey)
            // The sender picks both times. One in the future would keep its chat on top for good, or
            // make Zino ask only for messages from after it, and so miss every new one.
            val now = nowSeconds()
            val sentAt = minOf(rumor.createdAt, now)
            // Kept even from someone muted, just not shown, as each message is only opened once.
            if (rumor.kind == Kind.DM || rumor.kind == Kind.FILE_DM) {
                val file = parseFileMessage(rumor)
                val text = when {
                    rumor.kind == Kind.DM -> rumor.content
                    file?.type?.startsWith("image/") == true -> str(R.string.photo)
                    file?.type?.startsWith("audio/") == true -> str(R.string.voice_message)
                    else -> str(R.string.file)
                }
                val replyTo = rumor.tags.firstOrNull { it.size >= 2 && it[0] == "e" && Hex.isKey(it[1]) }?.get(1)
                store.addDm(Dm(rumor.id, roomKey(roomOf(rumor)), rumor.pubkey, sentAt, text, file, replyTo))
                subjectOf(rumor.tags)?.let { store.setRoomSubject(roomKey(roomOf(rumor)), it, sentAt) }
                changes.tryEmit(Unit)
            } else if (rumor.kind == Kind.REACTION) {
                // NIP-17 carries NIP-25 reactions too: the last `e` tag is the message reacted to.
                rumor.tags.lastOrNull { it.size >= 2 && it[0] == "e" && Hex.isKey(it[1]) }?.get(1)?.let { target ->
                    // Dislikes ("-") aren't shown, in chats as in notes.
                    val glyph = reactionGlyph(rumor.content) ?: customGlyph(rumor.content, rumor.tags)
                    if (glyph != null) store.addDmReaction(roomKey(roomOf(rumor)), DmReaction(rumor.id, target, rumor.pubkey, glyph, rumor.createdAt))
                    changes.tryEmit(Unit)
                }
            }
            AppLog.add("opened a message")
            openedAt[wrap.id] = sentAt
            store.addWrap(wrap.id, wrap.createdAt)
            prefs.edit().putLong("dm_since", minOf(maxOf(prefs.getLong("dm_since", 0L), wrap.createdAt), now)).apply()
            return rumor.pubkey
        } catch (e: IllegalStateException) {
            AppLog.add("could not open a message: ${e.message}")
            // A signer that needs approval leaves the wrap for later; anything else is unreadable.
            if (active is LocalSigner) store.addWrap(wrap.id, wrap.createdAt)
        } catch (e: Exception) {
            AppLog.add("could not open a message: ${e.javaClass.simpleName}")
            if (active is LocalSigner) store.addWrap(wrap.id, wrap.createdAt)
        }
        return null
    }

    /**
     * Seals a message and gift-wraps it for one recipient (NIP-59): only they can open it, and the
     * outside shows neither sender nor time.
     */
    internal suspend fun wrapFor(rumorJson: String, recipient: String, active: Signer): Event {
        val sealContent = active.nip44Encrypt(rumorJson, recipient)
        val seal = active.sign(Draft(active.pubkey, pastTime(), Kind.SEAL, emptyList(), sealContent))
        val ephemeral = Keys.generate()
        val wrapper = LocalSigner(ephemeral)
        val content = Nip44.encrypt(seal.toJson(), Nip44.conversationKey(ephemeral, recipient))
        return wrapper.signNow(Draft(wrapper.pubkey, pastTime(), Kind.GIFT_WRAP, listOf(listOf("p", recipient)), content))
    }

    /** A time up to two days back, so gift wraps don't reveal when they were sent. */
    private fun pastTime() = nowSeconds() - secureRandom.nextInt(2 * 86400)

    /** A lookup of someone's messaging relays: when it began, and what it found. */
    private class RelayLookup(val at: Long, val relays: Deferred<List<String>>)

    private val dmLookups = HashMap<String, RelayLookup>()

    /**
     * Someone's messaging relays (NIP-17). They're looked up at most once an hour, as a lookup waits
     * for every relay asked; opening the chat starts it, so it's usually done by the time you send.
     */
    private suspend fun dmRelaysOf(pubkey: String): List<String> {
        val lookup = synchronized(dmLookups) {
            dmLookups[pubkey]?.takeIf { nowSeconds() - it.at < DM_RELAYS_KEEP_S }
                ?: RelayLookup(nowSeconds(), scope.async { findDmRelays(pubkey) }).also { dmLookups[pubkey] = it }
        }
        try {
            return lookup.relays.await()
        } finally {
            // One that failed isn't an answer to keep for an hour.
            if (lookup.relays.isCancelled) synchronized(dmLookups) { if (dmLookups[pubkey] === lookup) dmLookups.remove(pubkey) }
        }
    }

    /** Looks someone's messaging relays up on their relays and the lookup relays, falling back on what's stored. */
    private suspend fun findDmRelays(pubkey: String): List<String> {
        val newest = java.util.concurrent.atomic.AtomicReference<Pair<Event, String>?>()
        val answered = pool.query(
            (relaysOf(pubkey)?.write.orEmpty() + lookupRelays() + DEFAULT_RELAYS).toSet(),
            listOf(Filter(authors = listOf(pubkey), kinds = listOf(Kind.DM_RELAYS), limit = 1)),
        ) { e, relay ->
            if (e.pubkey == pubkey && e.kind == Kind.DM_RELAYS) {
                newest.updateAndGet { old -> if (old != null && old.first.createdAt >= e.createdAt) old else e to relay }
            }
        }
        newest.get()?.let { (e, relay) -> storeNow(e, relay) }
        val relays = store.latest(pubkey, Kind.DM_RELAYS)?.tags?.values("relay")?.mapNotNull(::normalizeRelay).orEmpty()
        // Nothing learned: the next message looks again.
        if (relays.isEmpty() || answered.isEmpty()) synchronized(dmLookups) { dmLookups.remove(pubkey) }
        return relays
    }

    /** A chat was opened: looks up where its people receive messages, so sending needn't wait for it. */
    fun prepareChat(people: Set<String>) = people.forEach { scope.launch { runCatching { dmRelaysOf(it) } } }

    /** Seals and sends one rumor to everyone in the room, and a copy to yourself. Returns what was sent. */
    private suspend fun deliver(room: Set<String>, kind: Int, extraTags: Tags, content: String): Draft {
        val active = signer.value ?: throw UserError(str(R.string.sign_in_first))
        val others = room - active.pubkey
        val mine = dmRelays.value
        if (mine.isEmpty()) throw UserError(str(R.string.set_up_your_message_relays_first))
        val targets = others.associateWith { dmRelaysOf(it) }
        targets.entries.firstOrNull { it.value.isEmpty() }?.let {
            throw UserError(str(R.string.x_has_not_set_up_private, displayName(it.key)))
        }
        val rumor = Draft(active.pubkey, nowSeconds(), kind, others.map { listOf("p", it) } + extraTags, content)
        val json = rumor.toJson()
        // Everyone's copy is sealed and in the outbox before the first goes out, so a message that's cut
        // off still reaches the whole room, and isn't written again for those who had it.
        val wraps = targets.map { (recipient, relays) -> Triple(recipient, wrapFor(json, recipient, active), relays.toSet()) }
        val ownCopy = wrapFor(json, active.pubkey, active)
        val inbox = mine.toSet()
        wraps.forEach { (_, wrap, relays) -> hold(wrap, relays) }
        hold(ownCopy, inbox)
        currentCoroutineContext()[HeldText]?.safe?.invoke()
        var delivered = false
        var kept = false
        val missed = ArrayList<String>()
        for ((recipient, wrap, relays) in wraps) {
            val result = pool.publishFirst(wrap, relays)
            AppLog.add("message to ${relays.joinToString(" ")}: " + if (result.ok) "accepted" else "failed ${result.message}")
            delivered = result.ok || delivered
            // No connection: the sealed copy waits and goes out later, exactly as it is.
            if (!result.ok && result.retryable) {
                keepForLater(wrap, relays, show = false)
                kept = true
            } else {
                letGo(wrap)
                if (!result.ok) missed += recipient
            }
        }
        if (others.isNotEmpty() && !delivered && !kept) {
            letGo(ownCopy)
            throw UserError(str(R.string.the_message_could_not_be_delivered))
        }
        // In a group it can reach some and not others. A reaction isn't worth interrupting for.
        if (missed.isNotEmpty() && kind != Kind.REACTION) notices.tryEmit(str(R.string.x_didn_t_get_the_message, missed.joinToString(", ") { displayName(it) }))
        if (others.isEmpty()) {
            // A note to yourself has no one else to reach, so your own inbox has to take it.
            val result = pool.publishFirst(ownCopy, inbox)
            AppLog.add("note to self to ${mine.joinToString(" ")}: " + if (result.ok) "accepted" else "failed ${result.message}")
            if (!result.ok && result.retryable) {
                keepForLater(ownCopy, inbox, show = false)
            } else {
                letGo(ownCopy)
                if (!result.ok) throw UserError(result.message.takeIf { it.isNotBlank() } ?: str(R.string.the_message_could_not_be_delivered))
            }
        } else {
            scope.launch {
                val result = pool.publishFirst(ownCopy, inbox)
                if (!result.ok && result.retryable) keepForLater(ownCopy, inbox, show = false) else letGo(ownCopy)
            }
        }
        return rumor
    }

    /**
     * A chat message, optionally answering an earlier one. Posts linked in it get `q` tags so other
     * apps can show them as cards; the room itself is never changed by what's mentioned. A
     * [subject] renames the chat for everyone in it (NIP-17); it rides on a message because NIP-17
     * has no event for renaming alone.
     */
    suspend fun sendMessage(room: Set<String>, text: String, replyTo: Dm? = null, subject: String? = null) {
        val (content, mentioned) = prepareContent(text)
        val tags = ArrayList<List<String>>()
        replyTo?.let { tags += listOf("e", it.id) }
        tags += mentioned.filter { it.firstOrNull() == "q" }
        subject?.trim()?.takeIf { it.isNotEmpty() }?.let { tags += listOf("subject", it) }
        val rumor = deliver(room, Kind.DM, tags, content)
        store.addDm(Dm(rumor.id, roomKey(room), rumor.pubkey, rumor.createdAt, content, null, replyTo?.id))
        subjectOf(rumor.tags)?.let { store.setRoomSubject(roomKey(room), it, rumor.createdAt) }
        changes.tryEmit(Unit)
    }

    /** A reaction to a message, sealed like the messages themselves so only the room sees it. */
    suspend fun reactToMessage(room: Set<String>, message: Dm, emoji: String) {
        val kind = if (message.file != null) Kind.FILE_DM else Kind.DM
        val rumor = deliver(room, Kind.REACTION, listOf(listOf("e", message.id), listOf("k", kind.toString())), emoji)
        store.addDmReaction(roomKey(room), DmReaction(rumor.id, message.id, rumor.pubkey, emoji, rumor.createdAt))
        changes.tryEmit(Unit)
    }

    /** NIP-17 kind 15: the file is encrypted here, and the server only ever holds ciphertext. */
    suspend fun sendFile(room: Set<String>, data: ByteArray, type: String, width: Int, height: Int) {
        val key = randomBytes(32)
        val nonce = randomBytes(16)
        val encrypted = FileCipher.encrypt(data, key, nonce)
        val upload = media.upload(encrypted, "application/octet-stream")
        val tags = ArrayList<List<String>>()
        tags += listOf("file-type", type)
        tags += listOf("encryption-algorithm", "aes-gcm")
        tags += listOf("decryption-key", Hex.encode(key))
        tags += listOf("decryption-nonce", Hex.encode(nonce))
        tags += listOf("x", upload.sha256)
        tags += listOf("ox", Hex.encode(sha256(data)))
        tags += listOf("size", encrypted.size.toString())
        if (width > 0 && height > 0) tags += listOf("dim", "${width}x$height")
        val file = FileMessage(
            upload.url, type, Hex.encode(key), Hex.encode(nonce), upload.sha256,
            if (height > 0) width.toFloat() / height else null,
        )
        val rumor = deliver(room, Kind.FILE_DM, tags, upload.url)
        val label = when {
            type.startsWith("image/") -> str(R.string.photo)
            type.startsWith("audio/") -> str(R.string.voice_message)
            else -> str(R.string.file)
        }
        store.addDm(Dm(rumor.id, roomKey(room), rumor.pubkey, rumor.createdAt, label, file))
        changes.tryEmit(Unit)
    }

    /** Downloads, checks and decrypts an attachment. The plaintext is never written to disk here. */
    suspend fun openFile(file: FileMessage): ByteArray = withContext(Dispatchers.IO) {
        val data = Http.bytes(file.url)
        if (file.hash != null && Hex.encode(sha256(data)) != file.hash) throw UserError(str(R.string.the_file_failed_its_integrity_check))
        FileCipher.decrypt(data, Hex.decode(file.key), Hex.decode(file.nonce))
    }

    /** Turns on private messages with Zino's default messaging relays, unless you turn out to have your own. */
    suspend fun setUpMessages() {
        if (newestFromRelays(author(), Kind.DM_RELAYS).isEmpty()) throw UserError(str(R.string.could_not_reach_your_relays_try))
        if (dmRelays.value.isEmpty()) saveDmRelays(DEFAULT_DM_RELAYS) else startSession()
    }

    // Lookups

    /**
     * A post by id: from the database, or from the hinted relays, the author's relays and the
     * defaults.
     */
    suspend fun fetchEvent(id: String, hints: List<String> = emptyList(), author: String? = null): Event? = withContext(Dispatchers.IO) {
        store.event(id)?.let { return@withContext it }
        val relays = hints.mapNotNull(::normalizeRelay).toMutableSet()
        author?.let { relaysOf(it)?.write?.let(relays::addAll) }
        relays += readRelays()
        relays += DEFAULT_RELAYS
        // Lookup relays keep only profiles and lists; purplepag.es refuses a search without a kind.
        relays -= lookupRelays().toSet()
        var found: Event? = null
        pool.query(relays.take(8).toSet(), listOf(Filter(ids = listOf(id)))) { e, relay ->
            found = e
            ingest(e, relay)
        }
        found
    }

    /**
     * The thread a note belongs to: its root, then everything replying to it, and the post it answers
     * if that isn't among them. Some apps name the post they answer as the root, so a root that is
     * itself a reply is followed up to where it started.
     */
    suspend fun loadThread(event: Event): String = withContext(Dispatchers.IO) {
        var rootEvent: Event? = event
        var root = event.id
        val seen = hashSetOf(event.id)
        // Every id the root went by: an edited article or listing has a new one, and older comments name the old.
        val names = linkedSetOf(event.id)
        while (true) {
            val current = rootEvent ?: break
            val ref = threadRef(current)
            val next = ref.root ?: break
            val hints = threadHints(current)
            val found = if (next.count { it == ':' } >= 2) {
                // A comment naming its root only by address: find that article or video first.
                fetchAddress(next, hints) ?: takenOverAddress(current, next)?.let { fetchAddress(it, hints) }
            } else {
                names += next
                fetchEvent(next, hints, ref.rootAuthor)
                    ?: current.tags.value("A")?.takeIf { current.kind in Kind.COMMENTS }?.let { fetchAddress(it, hints) }
            }
            val id = found?.id ?: next
            if (!seen.add(id) || seen.size > MAX_CLIMB) break
            if (Hex.isKey(id)) names += id
            rootEvent = found
            root = id
        }
        // The address found, and the one the comment has if the listing was taken over since.
        val addresses = listOfNotNull(
            rootEvent?.takeIf { Kind.isAddressable(it.kind) }?.let(::addressOf),
            event.tags.value("A")?.takeIf { event.kind in Kind.COMMENTS },
        ).distinct()
        val relays = threadHints(event).mapNotNull(::normalizeRelay) + readRelays() + DEFAULT_RELAYS +
            relaysOf(event.pubkey)?.write.orEmpty() + relaysOf(event.pubkey)?.read.orEmpty()
        pool.query(
            relays.distinct().take(8).toSet(),
            listOfNotNull(
                Filter(kinds = listOf(Kind.NOTE), tags = mapOf("e" to names.toList()), limit = 300),
                Filter(kinds = Kind.COMMENTS.toList(), tags = mapOf("E" to names.toList()), limit = 300),
                addresses.takeIf { it.isNotEmpty() }?.let { Filter(kinds = Kind.COMMENTS.toList(), tags = mapOf("A" to it), limit = 300) },
            ),
            onEvent = ::ingest,
        )
        val ref = threadRef(event)
        if (ref.parent != null && store.subject(event) == null) {
            val hints = threadHints(event)
            val found = if (Hex.isKey(ref.parent)) fetchEvent(ref.parent, hints, ref.parentAuthor) else null
            if (found == null) parentAddresses(event).firstNotNullOfOrNull { fetchAddress(it, hints) }
        }
        root
    }

    /**
     * Where a reply says its thread can be found. App listings live on Zapstore's relay, which few
     * people have in their lists. Only two are taken, as anyone can write anything in a tag.
     */
    private fun threadHints(event: Event): List<String> {
        val named = event.tags.filter { it.size > 2 && it[0] in setOf("E", "A", "e", "a") }.map { it[2] }.filter { it.isNotBlank() }.distinct().take(2)
        val listing = event.tags.any { it.size > 1 && it[0] == "A" && it[1].startsWith("${Kind.APP_LISTING}:") }
        return if (listing) listOf(ZAPSTORE_RELAY) + named else named
    }

    /**
     * What's stored of a thread, always with the post that was opened and the one it answers: those
     * may be tied to an older version of the root, or be of a kind threads otherwise leave out.
     * Replies past their expiry time (NIP-40) are left out.
     */
    fun storedThread(rootId: String, opened: Event?): List<Event> {
        val address = store.event(rootId)?.takeIf { Kind.isAddressable(it.kind) }?.let(::addressOf)
        val found = store.thread(rootId, address)
            .filterNot { it.isExpired() }
        if (opened == null) return found
        val older = threadRef(opened).root?.takeIf { it != rootId && it != address }?.let { store.thread(it) }.orEmpty()
            .filterNot { it.isExpired() }
        return (found + older + listOfNotNull(store.subject(opened), opened)).distinctBy { it.id }.sortedBy { it.createdAt }
    }

    /**
     * What relay monitors reported about [url] in the last two days (NIP-66), asked from the lookup
     * relays, where monitors publish widely. Kept only for the screen, not stored: reports are
     * many and go stale within hours.
     */
    suspend fun relayReports(url: String): MonitorSummary? = withContext(Dispatchers.IO) {
        val since = nowSeconds() - REPORT_DAYS * 86400
        val found = ArrayList<Event>()
        pool.query(
            (lookupRelays() + DEFAULT_RELAYS).toSet(),
            listOf(Filter(kinds = listOf(RELAY_REPORT), tags = mapOf("d" to reportIds(url)), since = since, limit = 100)),
        ) { e, _ -> synchronized(found) { found += e } }
        summarizeReports(synchronized(found) { found.toList() }, since)
    }

    /**
     * Apps that can open events of [kind] (NIP-89), the ones people you follow recommend first.
     * Asked fresh each time and not stored, as it's only for the one sheet.
     */
    suspend fun handlersFor(kind: Int): List<AppHandler> = withContext(Dispatchers.IO) {
        val infos = ArrayList<Event>()
        val picks = ArrayList<Event>()
        val people = follows.value.take(MAX_AUTHORS)
        val filters = listOfNotNull(
            Filter(kinds = listOf(Kind.HANDLER_INFO), tags = mapOf("k" to listOf(kind.toString())), limit = 50),
            people.takeIf { it.isNotEmpty() }?.let {
                Filter(authors = it, kinds = listOf(Kind.HANDLER_PICK), tags = mapOf("d" to listOf(kind.toString())), limit = 100)
            },
        )
        pool.query((readRelays() + lookupRelays() + DEFAULT_RELAYS).toSet(), filters) { e, _ ->
            synchronized(infos) { if (e.kind == Kind.HANDLER_INFO) infos += e else picks += e }
        }
        synchronized(infos) { rankHandlers(infos.mapNotNull(::parseHandler), picks.toList()) }
    }

    /**
     * Relays to suggest adding (NIP-66): the ones monitors saw in the last few hours that are free,
     * open and quick, leaving out [exclude].
     */
    suspend fun suggestedRelays(exclude: Set<String>): List<String> = withContext(Dispatchers.IO) {
        val since = nowSeconds() - SUGGEST_HOURS * 3600
        val found = ArrayList<Event>()
        pool.query(
            (lookupRelays() + DEFAULT_RELAYS).toSet(),
            listOf(Filter(kinds = listOf(RELAY_REPORT), since = since, limit = 500)),
        ) { e, _ -> synchronized(found) { found += e } }
        suggestRelays(synchronized(found) { found.toList() }, since, exclude, 8)
    }

    /** An addressable event (article, editable video) from its `kind:pubkey:d` address. */
    suspend fun fetchAddress(address: String, hints: List<String> = emptyList()): Event? {
        val parts = address.split(':', limit = 3)
        val kind = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val author = parts.getOrNull(1)?.takeIf(Hex::isKey) ?: return null
        return fetchAddress(kind, author, parts.getOrNull(2).orEmpty(), hints)
    }

    /**
     * An addressable post (like an article) by kind, author and `d` tag, wherever it can be found.
     */
    suspend fun fetchAddress(kind: Int, author: String, d: String, hints: List<String> = emptyList()): Event? =
        withContext(Dispatchers.IO) {
            val relays = hints.mapNotNull(::normalizeRelay).toMutableSet()
            relaysOf(author)?.write?.let(relays::addAll)
            relays += readRelays()
            relays += DEFAULT_RELAYS
            relays -= lookupRelays().toSet()
            var newest: Event? = store.address(kind, author, d)
            pool.query(
                relays.take(8).toSet(),
                listOf(Filter(authors = listOf(author), kinds = listOf(kind), tags = mapOf("d" to listOf(d)), limit = 1)),
            ) { e, relay ->
                ingest(e, relay)
                synchronized(this@Core) { if ((newest?.createdAt ?: 0) < e.createdAt) newest = e }
            }
            newest
        }

    /** Who an account follows, from its kind 3 list, without keeping other people's lists in the cache. */
    suspend fun followingOf(pubkey: String): List<String> = withContext(Dispatchers.IO) {
        if (pubkey == me) return@withContext follows.value.toList()
        var newest: Event? = null
        pool.query(
            (lookupRelays() + DEFAULT_RELAYS).toSet() + relaysOf(pubkey)?.write.orEmpty(),
            listOf(Filter(authors = listOf(pubkey), kinds = listOf(Kind.FOLLOWS), limit = 1)),
        ) { e, _ ->
            synchronized(this@Core) { if ((newest?.createdAt ?: 0) < e.createdAt) newest = e }
        }
        newest?.tags?.values("p")?.filter(Hex::isKey)?.distinct().orEmpty()
    }

    /** NIP-45 where relays support it. No relay sees everyone, so this is a floor, not a census. */
    suspend fun followerCount(pubkey: String): Long? = withContext(Dispatchers.IO) {
        pool.count(
            (lookupRelays() + DEFAULT_RELAYS).toSet() + readRelays(),
            Filter(kinds = listOf(Kind.FOLLOWS), tags = mapOf("p" to listOf(pubkey))),
        )
    }

    /** A sample of followers: kind 3 lists are heavy, so this runs only when someone asks to see them. */
    suspend fun followersOf(pubkey: String): List<String> = withContext(Dispatchers.IO) {
        val found = LinkedHashSet<String>()
        pool.query(
            (lookupRelays() + DEFAULT_RELAYS).toSet(),
            listOf(Filter(kinds = listOf(Kind.FOLLOWS), tags = mapOf("p" to listOf(pubkey)), limit = 300)),
            8_000,
        ) { e, _ ->
            synchronized(found) { found += e.pubkey }
        }
        synchronized(found) { found.toList() }
    }

    /**
     * Republishes the account's newest lists exactly as they were signed, so no signer is involved.
     * The mute list stays where it is: nobody needs it to find this account.
     */
    suspend fun copyListsToPopularRelays(): String = withContext(Dispatchers.IO) {
        val pubkey = author()
        if (signer.value is ReadOnlySigner) throw UserError(str(R.string.this_account_is_read_only))
        val own = writeRelays() + readRelays()
        val answered = pool.query(
            own + lookupRelays() + DEFAULT_RELAYS,
            listOf(Filter(authors = listOf(pubkey), kinds = PUBLIC_LISTS)),
            8_000,
            onEvent = ::ingest,
        )
        // Copying is only useful with the newest versions, and those are on the account's relays.
        if (answered.none { it in own }) throw UserError(str(R.string.could_not_reach_your_relays_try))
        delay(400)
        val lists = PUBLIC_LISTS.mapNotNull { store.latest(pubkey, it) }
        if (lists.isEmpty()) throw UserError(str(R.string.no_lists_were_found_to_copy))
        val targets = (lookupRelays() + DEFAULT_RELAYS).toSet()
        val reached = HashSet<String>()
        for (list in lists) {
            pool.publish(list, targets).filterValues { it.ok }.keys.let(reached::addAll)
        }
        if (reached.isEmpty()) throw UserError(str(R.string.no_relay_accepted_your_lists))
        str(R.string.copied_x_lists_to_x_of, lists.size, reached.size, targets.size)
    }

    // Link previews

    /**
     * A still from the start of a video, for its card before it plays. Only the start of the file
     * is fetched, plus its end when the video's index is kept there, as phone recordings do; the
     * gap between stays empty, since the first frame doesn't need it. Kept on disk once made.
     */
    suspend fun videoFrame(url: String): Bitmap? = withContext(Dispatchers.IO) {
        val name = Hex.encode(sha256(url.toByteArray()))
        val jpg = File(frameDir, "$name.jpg")
        val none = File(frameDir, "$name.none")
        if (jpg.exists()) return@withContext BitmapFactory.decodeFile(jpg.path)
        if (none.exists()) return@withContext null
        frameSlots.withPermit {
            frameDir.mkdirs()
            val part = File(frameDir, "$name.part")
            try {
                // Network trouble leaves no mark, so the next look tries again.
                val (head, total) = runCatching { Http.range(url, 0, FRAME_HEAD - 1) }.getOrNull() ?: return@withPermit null
                val indexAtStart = head.containsAscii("moov")
                RandomAccessFile(part, "rw").use { file ->
                    file.write(head)
                    if (!indexAtStart && total != null && total > head.size && total <= MAX_VIDEO_BYTES) {
                        val start = maxOf(head.size.toLong(), total - FRAME_TAIL)
                        val tail = runCatching { Http.range(url, start, total - 1).first }.getOrNull() ?: return@withPermit null
                        file.setLength(total)
                        file.seek(start)
                        file.write(tail)
                    }
                }
                // The same flaw that keeps Android from playing a video keeps it from reading a still.
                RandomAccessFile(part, "rw").use { file ->
                    val flaws = Mp4.repairs(file.length()) { at, count ->
                        file.seek(at)
                        ByteArray(count).let { it.copyOf(file.read(it).coerceAtLeast(0)) }
                    }
                    flaws.forEach {
                        file.seek(it)
                        file.write(ByteArray(Mp4.FLAG_BYTES))
                    }
                }
                val frame = runCatching {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(part.path)
                        retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    } finally {
                        retriever.release()
                    }
                }.getOrNull()
                if (frame == null) {
                    none.createNewFile()
                    return@withPermit null
                }
                val height = if (frame.width > FRAME_WIDTH) frame.height * FRAME_WIDTH / frame.width else frame.height
                // So wide and flat that nothing is left of it at this size.
                if (height < 1) {
                    none.createNewFile()
                    return@withPermit null
                }
                val scaled = if (frame.width > FRAME_WIDTH) Bitmap.createScaledBitmap(frame, FRAME_WIDTH, height, true) else frame
                save(jpg) { file -> file.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 80, it) } }
                scaled
            } catch (e: java.io.IOException) {
                // No room on the phone: the video shows without a still.
                AppLog.add("could not read a video's still: ${e.message}")
                null
            } finally {
                part.delete()
            }
        }
    }

    /**
     * Saves a file in a cache. With the phone's storage full it's left out, and half a file is taken
     * away again: the cache only saves asking twice, and nothing should fail for lack of it.
     */
    private fun save(file: File, write: (File) -> Unit) {
        try {
            file.parentFile?.mkdirs()
            write(file)
        } catch (e: java.io.IOException) {
            file.delete()
            AppLog.add("could not save to the cache: ${e.message}")
        }
    }

    /** True if [word] appears in these bytes; used to find where a video file keeps its index. */
    private fun ByteArray.containsAscii(word: String): Boolean {
        val target = word.toByteArray()
        outer@ for (i in 0..size - target.size) {
            for (j in target.indices) if (this[i + j] != target[j]) continue@outer
            return true
        }
        return false
    }

    /** Whether link previews are on. */
    fun linkPreviewsEnabled() = prefs.getBoolean("link_previews", true)

    /** Turns link previews on or off. */
    fun setLinkPreviews(on: Boolean) {
        prefs.edit().putBoolean("link_previews", on).apply()
        settingsChanged()
    }

    /** Off unless chosen, as playing loads the video site's own player and its tracking. */
    fun videoEmbedsEnabled() = prefs.getBoolean("video_embeds", false)

    /** Turns playing videos from other sites in the app on or off. */
    fun setVideoEmbeds(on: Boolean) {
        prefs.edit().putBoolean("video_embeds", on).apply()
        settingsChanged()
    }

    /** Whether replies to other people in threads you're in are notifications too. */
    fun threadAlertsEnabled() = prefs.getBoolean("thread_alerts", true)

    /** Turns notifications for replies to other people on or off. The ones already there follow. */
    fun setThreadAlerts(on: Boolean) {
        prefs.edit().putBoolean("thread_alerts", on).apply()
        settingsChanged()
        changes.tryEmit(Unit)
    }

    /** The amount a zap starts at, in sats. */
    fun zapDefault() = prefs.getLong("zap_default", 100L)

    /** Remembers the last zap amount as the next one's starting point. */
    fun setZapDefault(sats: Long) {
        if (sats == zapDefault()) return
        prefs.edit().putLong("zap_default", sats).apply()
        settingsChanged()
    }

    // Settings on every device (NIP-78)

    /**
     * Saves the shared settings to your relays a few seconds after the last change, so flipping
     * a switch back and forth sends one event. Read-only accounts keep settings on the phone.
     */
    private fun settingsChanged() {
        val active = signer.value ?: return
        if (active is ReadOnlySigner) return
        settingsJob?.cancel()
        settingsJob = scope.launch {
            delay(SETTINGS_DELAY_MS)
            runCatching {
                val at = nowSeconds()
                // Marked first, so our own event coming back from a relay isn't applied again.
                prefs.edit().putLong("settings_at", at).putBoolean("settings_unsent", true).apply()
                // A save nobody asked for mustn't pop up a signer app: it waits until that's allowed quietly.
                val quiet = active is ExternalSigner
                val content = active.nip44Encrypt(packSettings(prefs), active.pubkey, background = quiet)
                val event = active.sign(Draft(active.pubkey, at, Kind.APP_DATA, listOf(listOf("d", SETTINGS_D)), content), background = quiet)
                val relays = writeRelays().take(MAX_PUBLISH_RELAYS).toSet()
                // Sent directly rather than kept for later, so it never says "will go out later";
                // an unsent save is tried again when the next session starts.
                val result = pool.publishFirst(event, relays)
                if (!result.ok) error(result.message)
                prefs.edit().putBoolean("settings_unsent", false).apply()
                ingest(event, relays.first())
            }.onFailure { AppLog.add("could not save settings: ${it.message}") }
        }
    }

    /**
     * Takes up settings saved by another device, when they're newer than ours. A signer that would
     * need to ask before decrypting is left alone; the settings wait until next time.
     */
    private suspend fun applySyncedSettings(e: Event) {
        if (e.createdAt <= prefs.getLong("settings_at", 0L)) return
        val active = signer.value ?: return
        val json = runCatching { active.nip44Decrypt(e.content, active.pubkey, background = true) }.getOrNull() ?: return
        runCatching { unpackSettings(json, prefs) }.onFailure { return }
        prefs.edit().putLong("settings_at", e.createdAt).apply()
        changes.tryEmit(Unit)
        refreshFollowedLists()
        fetchFollowedLists()
    }

    // Lists (NIP-51)

    /**
     * Reads your follow sets, interest sets and interests list from the database, opening their
     * private entries when that needs no prompt. All are kept, so an open list's screen sees it
     * become empty; screens listing them leave out the ones not meant to be [UserList.shown].
     */
    private suspend fun refreshLists() {
        val pubkey = me ?: return
        val active = signer.value
        val found = store.allOf(pubkey, listOf(Kind.FOLLOW_SET, Kind.INTEREST_SET, Kind.INTERESTS)).map { e ->
            // Only NIP-44 is read; the old NIP-04 form ("?iv=") is left alone.
            val private = if (active != null && e.content.isNotBlank() && "?iv=" !in e.content) {
                openedLists[e.id] ?: runCatching { parseTags(org.json.JSONArray(active.nip44Decrypt(e.content, pubkey, background = true))) }
                    .onFailure { if (active !is ReadOnlySigner) listsUnread = true }
                    .getOrNull()?.also { openedLists[e.id] = it }.orEmpty()
            } else {
                emptyList()
            }
            parseList(e, private)
        }
        lists.value = found
            .sortedWith(compareBy<UserList> { it.kind != Kind.INTERESTS }.thenBy { it.title.lowercase() })
    }

    /** Your follow sets, for adding someone to one; empty ones too, so a new set shows before it has anyone. */
    fun followSets(): List<UserList> {
        val pubkey = me ?: return emptyList()
        return store.allOf(pubkey, listOf(Kind.FOLLOW_SET)).map { parseList(it) }.filter { it.shown }.sortedBy { it.title.lowercase() }
    }

    /**
     * Adds someone to a follow set or takes them out. With no [d], a new set called [title] is
     * started. Only public entries change; private ones stay as they were.
     */
    suspend fun setInList(d: String?, title: String, pubkey: String, add: Boolean) {
        if (d == null) createList(Kind.FOLLOW_SET, title, listOf(listOf("p", pubkey)))
        else editSet(Kind.FOLLOW_SET, d) { withEntry(it, "p", pubkey, add) }
    }

    /** Starts a new set of people or of hashtags (by [kind]) with these entries, and returns it. */
    suspend fun createList(kind: Int, title: String, entries: Tags = emptyList()): UserList {
        val tags = listOf(listOf("d", Hex.encode(randomBytes(8))), listOf("title", title.trim())) + entries
        val event = publish(Draft(author(), nowSeconds(), kind, tags, ""))
        // Long enough for the new set to reach the database, where the lists are read from.
        delay(150)
        refreshLists()
        return parseList(event)
    }

    /**
     * Changes the public tags of one of your sets, starting from its newest copy so nothing added
     * on another device is lost. Its private part goes along untouched, unless it's in the old
     * NIP-04 form, which stops the change.
     */
    private suspend fun editSet(kind: Int, d: String, change: (Tags) -> Tags) {
        listsLock.withLock {
            val mine = author()
            // Without an answer the copy here may be old, and sending it later would undo newer changes.
            val current = newestSet(kind, mine, d) ?: throw UserError(str(R.string.could_not_reach_your_relays_try))
            val tags = change(current.tags)
            if (tags != current.tags) {
                refuseOldFormat(current, R.string.this_list_uses_an_old_format)
                publish(Draft(mine, after(current), kind, tags, current.content))
                delay(150)
            }
        }
        refreshLists()
    }

    /** One of your sets in its newest version, or null if none of the relays you post to answered. */
    private suspend fun newestSet(kind: Int, mine: String, d: String): Event? {
        val own = writeRelays()
        val answered = pool.query(
            own + readRelays() + DEFAULT_RELAYS,
            listOf(Filter(authors = listOf(mine), kinds = listOf(kind), tags = mapOf("d" to listOf(d)), limit = 1)),
        ) { e, relay -> storeNow(e, relay) }
        return if (answered.any { it in own }) store.address(kind, mine, d) else null
    }

    /** Adds a person or hashtag to one of your lists, or takes one out. */
    suspend fun setEntry(list: UserList, value: String, add: Boolean) {
        when {
            list.kind == Kind.INTERESTS -> setFollowedHashtag(value, add)
            list.ofHashtags -> editSet(list.kind, list.d) { withEntry(it, "t", plainHashtag(value), add) }
            else -> editSet(list.kind, list.d) { withEntry(it, "p", value, add) }
        }
    }

    /** Gives one of your sets a new title. */
    suspend fun renameList(list: UserList, title: String) = editSet(list.kind, list.d) { withTitle(it, title.trim()) }

    /** Reads the lists you follow from the database; one not stored yet stays as it was last seen. */
    private fun refreshFollowedLists() {
        val seen = followedLists.value.associateBy { it.address }
        followedLists.value = followedListAddresses(prefs).mapNotNull { address ->
            val (kind, author, d) = address.split(':', limit = 3)
            store.address(kind.toInt(), author, d)?.let { parseList(it) } ?: seen[address]
        }
    }

    /** Gets the newest version of each list you follow, as whoever made it may have changed it. */
    private suspend fun fetchFollowedLists() {
        val addresses = followedListAddresses(prefs)
        if (addresses.isEmpty()) return
        addresses.forEach { fetchAddress(it) }
        delay(150)
        refreshFollowedLists()
    }

    /**
     * Follows someone else's list or stops. Only its address is kept, with the settings that follow
     * your account, so the feed changes as they change the list. Nothing public says you follow it.
     */
    suspend fun setFollowingList(list: UserList, follow: Boolean) {
        val others = followedListAddresses(prefs) - list.address
        val now = if (follow) others + list.address else others
        prefs.edit().putString(FOLLOWED_LISTS, org.json.JSONArray(now).toString()).apply()
        followedLists.value = followedLists.value.filterNot { it.address == list.address } + if (follow) listOf(list) else emptyList()
        settingsChanged()
        if (!follow) return
        // Brings it into the database, so it's there next time without a connection.
        fetchAddress(list.address)
        delay(150)
        refreshFollowedLists()
    }

    /** The lists someone has shared: follow sets, follow packs and interest sets with anything public in them. */
    suspend fun listsBy(pubkey: String): List<UserList> = withContext(Dispatchers.IO) {
        // Lists are kept where their author publishes, which may be nowhere you read (NIP-65).
        ensureRelayLists(listOf(pubkey))
        val relays = readRelays() + DEFAULT_RELAYS + relaysOf(pubkey)?.write.orEmpty()
        collectLists(relays.toSet(), Filter(authors = listOf(pubkey), kinds = Kind.SETS, limit = 100))
            .filter { it.pubkey == pubkey }
            .sortedBy { it.title.lowercase() }
    }

    /**
     * Lists whose title or description has the words in [query]: from search relays (NIP-50), and
     * from the newest follow packs on the default relays, as few relays search lists. Ones by people
     * you follow come first, then the biggest.
     */
    suspend fun searchLists(query: String): List<UserList> = withContext(Dispatchers.IO) {
        val searched = async { collectLists(searchRelays(), Filter(kinds = Kind.SETS, search = query, limit = 50)) }
        val packs = async { collectLists(DEFAULT_RELAYS.toSet(), Filter(kinds = listOf(Kind.FOLLOW_PACK), limit = 300)) }
        (lists.value.filter { it.shown && it.kind != Kind.INTERESTS } + followedLists.value + searched.await() + packs.await())
            .distinctBy { it.address }
            .filter { it.matches(query) }
            .sortedWith(compareByDescending<UserList> { it.pubkey == me || it.pubkey in follows.value }.thenByDescending { it.people.size + it.hashtags.size })
    }

    /** Lists matching a filter, in their newest versions, without storing them: most are only looked at once. */
    private suspend fun collectLists(relays: Set<String>, filter: Filter): List<UserList> {
        val found = HashMap<String, Event>()
        pool.query(relays, listOf(filter)) { e, _ ->
            if (e.kind in Kind.SETS && !e.isExpired()) synchronized(found) {
                val address = addressOf(e)
                if ((found[address]?.createdAt ?: 0L) < e.createdAt) found[address] = e
            }
        }
        return synchronized(found) { found.values.toList() }.map { parseList(it) }
            .filter { !it.isEmpty && it.shown && it.pubkey !in muted.value }
    }

    /** Deletes one of your sets (NIP-09, by its address), here and on your relays. */
    suspend fun deleteList(list: UserList) {
        val mine = author()
        publish(Draft(mine, nowSeconds(), Kind.DELETION, listOf(listOf("a", "${list.kind}:$mine:${list.d}"), listOf("k", list.kind.toString())), ""))
        delay(150)
        refreshLists()
    }

    /** Follows or unfollows a hashtag, on the newest interests list from your relays (NIP-51 kind 10015). */
    suspend fun setFollowedHashtag(tag: String, follow: Boolean): Unit = listsLock.withLock {
        val mine = author()
        val value = plainHashtag(tag)
        if (value.isEmpty()) return
        if (!latestFromRelays(mine, Kind.INTERESTS)) throw UserError(str(R.string.could_not_reach_your_relays_try))
        val current = store.latest(mine, Kind.INTERESTS)
        refuseOldFormat(current, R.string.this_list_uses_an_old_format)
        publish(Draft(mine, after(current), Kind.INTERESTS, withEntry(current?.tags.orEmpty(), "t", value, follow), current?.content.orEmpty()))
        delay(150)
        refreshLists()
    }

    /** True if you follow this hashtag. */
    fun followsHashtag(tag: String): Boolean =
        lists.value.any { it.kind == Kind.INTERESTS && tag.lowercase() in it.hashtags }

    /** Text written but not sent, by [where]: a chat or the thread it answers. Kept only on this phone. */
    fun unsentText(where: String): String = prefs.getString(UNSENT + where, "").orEmpty()

    /** Keeps text not sent yet, or forgets it once it's blank. */
    fun keepUnsent(where: String, text: String) {
        if (text == unsentText(where)) return
        prefs.edit().apply { if (text.isBlank()) remove(UNSENT + where) else putString(UNSENT + where, text) }.apply()
    }

    /**
     * Puts text aside while it's being sent, [where] as in [unsentText], or [NEW_NOTE]. It leaves its
     * box at once, so that it can't be sent twice, and this is what's left of it if Zino is closed
     * before it's signed. [sendHeld] forgets it.
     */
    fun holdText(where: String, text: String) {
        if (text.isNotBlank()) prefs.edit().putString(HELD + where, text).apply()
    }

    /**
     * Runs [send] for text put aside with [holdText]. The text is forgotten once what it became is
     * signed and in the outbox, or when sending fails, as whoever sent it then puts it back.
     */
    suspend fun <T> sendHeld(where: String, send: suspend () -> T): T {
        val forget = { prefs.edit().remove(HELD + where).apply() }
        return try {
            withContext(HeldText(forget)) { send() }
        } finally {
            forget()
        }
    }

    /** Puts text that was cut off before it was sent back where it was written, before anything there now. */
    private fun restoreHeld() {
        for ((key, value) in prefs.all) {
            if (!key.startsWith(HELD)) continue
            val where = key.removePrefix(HELD)
            val text = value as? String ?: continue
            putBack(where, text)
            prefs.edit().remove(key).apply()
        }
    }

    /** Puts text back where it was written, before anything there now, unless it's there already. */
    private fun putBack(where: String, text: String) {
        val now = if (where == NEW_NOTE) noteDraft() else unsentText(where)
        if (text in now) return
        val both = listOf(text, now).filter { it.isNotBlank() }.joinToString("\n\n")
        if (where == NEW_NOTE) keepNoteDraft(both) else keepUnsent(where, both)
    }

    // Drafts on every device (NIP-37)

    /** The unfinished new note, as last typed on this phone or taken from another device. */
    fun noteDraft(): String = prefs.getString("note_draft", "").orEmpty()

    /** Keeps the unfinished note on the phone as it's typed. */
    fun keepNoteDraft(text: String) {
        prefs.edit().putString("note_draft", text).putLong("note_draft_at", nowSeconds()).apply()
    }

    /**
     * Saves the unfinished note to your relays, encrypted to yourself, when the writing screen is
     * left. Once per visit, not per keystroke, so a signer app that asks before each signature
     * asks only then. An empty draft is sent only to blank one already on relays, as NIP-37 marks a
     * deleted draft with empty content.
     */
    fun sendNoteDraft() {
        val active = signer.value ?: return
        if (active is ReadOnlySigner) return
        val text = noteDraft()
        if (holdsPrivateKey(text)) return
        val sent = prefs.getString("note_draft_sent", "").orEmpty()
        if (text == sent) return
        // Marked at once, so leaving the screen right after posting doesn't send the same again.
        prefs.edit().putString("note_draft_sent", text).apply()
        scope.launch {
            runCatching {
                val at = nowSeconds()
                // Saved without being asked to, so a signer app that would need to ask is skipped.
                val quiet = active is ExternalSigner
                val content = if (text.isBlank()) "" else active.nip44Encrypt(Draft(active.pubkey, at, Kind.NOTE, emptyList(), text).toJson(), active.pubkey, background = quiet)
                val tags = listOf(listOf("d", NOTE_DRAFT_D), listOf("k", Kind.NOTE.toString()), listOf("expiration", (at + DRAFT_DAYS * 86400).toString()))
                val event = active.sign(Draft(active.pubkey, at, Kind.DRAFT, tags, content), background = quiet)
                // Drafts belong on private relays when you have them; otherwise your own, which only see ciphertext.
                val relays = privateRelays.ifEmpty { writeRelays() }.toSet()
                val result = pool.publishFirst(event, relays)
                AppLog.add("draft to ${relays.size} relays: " + if (result.ok) "accepted" else "failed ${result.message}")
                if (result.ok) {
                    prefs.edit().putLong("note_draft_at", maxOf(at, prefs.getLong("note_draft_at", 0L))).apply()
                    ingest(event, relays.first())
                } else {
                    error(result.message)
                }
            }.onFailure {
                AppLog.add("could not save draft: ${it.message}")
                // Not on relays after all: the next visit tries again.
                if (prefs.getString("note_draft_sent", "") == text) prefs.edit().putString("note_draft_sent", sent).apply()
            }
        }
    }

    /**
     * Takes up a draft saved on another device, when it's newer than the last change here. An
     * empty one means it was posted or cleared there. A signer that would need to ask before
     * decrypting is left alone.
     */
    private suspend fun applyRelayDraft(e: Event) {
        if (e.createdAt <= prefs.getLong("note_draft_at", 0L) || e.isExpired()) return
        val active = signer.value ?: return
        val text = if (e.content.isBlank()) {
            ""
        } else {
            val json = runCatching { active.nip44Decrypt(e.content, active.pubkey, background = true) }.getOrNull() ?: return
            Event.parseRumor(json)?.takeIf { it.kind == Kind.NOTE && it.pubkey == active.pubkey }?.content ?: return
        }
        prefs.edit().putString("note_draft", text).putString("note_draft_sent", text).putLong("note_draft_at", e.createdAt).apply()
    }

    /** Takes up your private relays (NIP-37), whose list is encrypted to yourself. */
    private suspend fun applyPrivateRelays(e: Event) {
        val active = signer.value ?: return
        val json = runCatching { active.nip44Decrypt(e.content, active.pubkey, background = true) }.getOrNull()
        if (json == null) {
            if (active !is ReadOnlySigner) listsUnread = true
            return
        }
        val list = runCatching { parseTags(org.json.JSONArray(json)) }.getOrNull() ?: return
        privateRelays = list.filter { it.size >= 2 && it[0] == "relay" }.mapNotNull { normalizeRelay(it[1]) }
    }

    /** Open Graph data for a link, cached on disk so that each site is asked once. */
    suspend fun linkInfo(url: String): LinkInfo? = withContext(Dispatchers.IO) {
        if (!isPreviewable(url)) return@withContext null
        val file = File(previewDir, Hex.encode(sha256(url.toByteArray())))
        if (file.exists()) {
            return@withContext runCatching {
                val o = JSONObject(file.readText())
                LinkInfo(
                    url, o.getString("t"), o.getString("d"), o.optString("i").takeIf { it.isNotEmpty() },
                    o.optString("m").takeIf { it.isNotEmpty() },
                )
            }.getOrNull()
        }
        val page = previewSlots.withPermit { runCatching { Http.inspect(url) }.getOrNull() } ?: return@withContext null
        val info = mediaKind(page.type)?.let { LinkInfo(url, "", "", null, it) }
            ?: page.html?.let { parseLinkInfo(url, it) }?.let { it.copy(title = decodeHtml(it.title), description = decodeHtml(it.description)) }
        if (info != null) {
            val json = JSONObject().put("t", info.title).put("d", info.description).put("i", info.image ?: "").put("m", info.media ?: "")
            save(file) { it.writeText(json.toString()) }
        }
        info
    }

    /** Text with HTML entities decoded and tags removed. */
    private fun decodeHtml(text: String) =
        android.text.Html.fromHtml(text, android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim()

    // Trusted network

    /** Whether discovery feeds only show people in your trusted network. */
    fun trustFilterEnabled() = prefs.getBoolean("trust_filter", true)

    /** Turns the trusted network filter on or off. */
    fun setTrustFilter(on: Boolean) {
        prefs.edit().putBoolean("trust_filter", on).apply()
        settingsChanged()
    }

    /** With no follows yet there is no network to go by, so nothing is hidden. */
    fun trustFilterActive() = trustFilterEnabled() && trustedSet.value.size > follows.value.size

    /** The people currently in your trusted network. */
    fun trustedNow(): Set<String> = trustedSet.value

    /**
     * Reads what the people you follow follow, keeps only the result, and does so once a day. Asks
     * lookup relays first and general relays only for the lists those lacked.
     */
    private suspend fun refreshTrustedNetwork() {
        val pubkey = me ?: return
        val mine = follows.value
        if (mine.isEmpty() || !trustFilterEnabled()) return
        val now = nowSeconds()
        if (now - prefs.getLong("trusted_at", 0L) < 86400 && trustedSet.value.isNotEmpty()) return
        val lists = HashMap<String, Event>()
        val keep: (Event, String) -> Unit = { e, _ -> synchronized(lists) { if ((lists[e.pubkey]?.createdAt ?: 0) < e.createdAt) lists[e.pubkey] = e } }
        // Follow lists are heavy, and every follow's at once is megabytes: enough for general relays
        // such as Damus to rate-limit us at start-up. Lookup relays are made for this, so they're
        // asked first, and the others only for lists they didn't have.
        for (chunk in mine.toList().chunked(MAX_AUTHORS)) {
            pool.query(lookupRelays().toSet(), listOf(Filter(authors = chunk, kinds = listOf(Kind.FOLLOWS))), 10_000, onEvent = keep)
        }
        val unfound = mine.filter { synchronized(lists) { it !in lists } }
        for (chunk in unfound.chunked(MAX_AUTHORS)) {
            pool.query(
                DEFAULT_RELAYS.toSet() + readRelays().take(2),
                listOf(Filter(authors = chunk, kinds = listOf(Kind.FOLLOWS))),
                10_000,
                onEvent = keep,
            )
        }
        val theirs = synchronized(lists) { lists.values.map { it.tags.values("p").filter(Hex::isKey) } }
        if (theirs.isEmpty()) return
        val network = trustedNetwork(pubkey, mine, theirs, TRUST_THRESHOLD)
        store.setTrusted(network)
        trustedSet.value = network
        prefs.edit().putLong("trusted_at", now).apply()
    }

    // Background notifications

    /** How often notifications are checked, in minutes; 0 is never. */
    fun notifyMinutes() = prefs.getInt("notify_minutes", Notifier.DEFAULT_MINUTES)

    /** Sets how often this account's notifications are checked, and reschedules. */
    fun setNotifyMinutes(minutes: Int) {
        prefs.edit().putInt("notify_minutes", minutes).apply()
        rescheduleChecks()
    }

    /**
     * Android runs one check job for the whole app, so it's set to the most frequent interval any
     * signed-in account wants, and off only when every account has checks off. Each account then
     * skips the runs that come sooner than its own setting. [leaving] leaves this account out, as
     * when it signs out.
     */
    private fun rescheduleChecks(leaving: Boolean = false) {
        val others = accounts?.list?.value?.filter { it.pubkey != null && it.id != accountId }.orEmpty()
        val wanted = others.map {
            context.getSharedPreferences(Accounts.settingsName(it.id), Context.MODE_PRIVATE).getInt("notify_minutes", Notifier.DEFAULT_MINUTES)
        } + if (leaving) emptyList() else listOf(notifyMinutes())
        Notifier.schedule(context, wanted.filter { it > 0 }.minOrNull() ?: 0)
    }

    /** One scheduled check: connect briefly, fetch what is new, notify, disconnect. */
    suspend fun backgroundCheck() {
        ready.await()
        val active = signer.value ?: return
        val pubkey = active.pubkey
        val now = nowSeconds()
        // The shared job may run more often than this account asked for, or for an account with checks off.
        if (!checkDue(prefs)) return
        val since = prefs.getLong("notify_since", now - FIRST_CHECK_WINDOW_S)
        if (pool.isVisible) {
            // On screen, activity shows up by itself. The first background check looks back a few
            // hours, so this only moves a starting point that already exists.
            if (prefs.contains("notify_since")) prefs.edit().putLong("notify_since", now).apply()
            return
        }
        prefs.edit().putLong("checked_at", now).apply()
        val checker = RelayPool(scope, relayStats) { signer.value }
        checker.activityStarted(log = false)
        try {
            val answered = checker.query(
                readRelays().take(4).toSet(),
                listOf(Filter(kinds = ALERT_KINDS, tags = mapOf("p" to listOf(pubkey)), since = since, limit = 50)),
                onEvent = ::ingest,
            )
            if (Widgets.hasFeed(context)) fetchWidgetFeed(checker)
            val wraps = ArrayList<Event>()
            val inbox = dmRelays.value.toSet()
            if (inbox.isNotEmpty() && active !is ReadOnlySigner) {
                checker.query(
                    inbox,
                    listOf(Filter(kinds = listOf(Kind.GIFT_WRAP), tags = mapOf("p" to listOf(pubkey)), since = since - 2 * 86400, limit = 50)),
                ) { e, _ -> synchronized(wraps) { wraps += e } }
            }
            val seen = prefs.getStringSet("notified_wraps", emptySet()).orEmpty()
            val fresh = synchronized(wraps) { wraps.distinctBy { it.id } }.filter { it.id !in seen && !store.hasWrap(it.id) }
            // A message read again after an update (to recover chat names, say) isn't new: only ones
            // written since the last check count. One that can't be opened here still counts.
            val messages = fresh.count { wrap ->
                val sender = receiveWrap(wrap)
                sender != pubkey && sender !in muted.value && (openedAt.remove(wrap.id)?.let { it > since } ?: true)
            }
            if (fresh.isNotEmpty()) {
                prefs.edit().putStringSet("notified_wraps", (seen + fresh.map { it.id }).toList().takeLast(300).toSet()).apply()
            }
            delay(500)
            val alerts = visibleAlerts(pubkey, 30, unreadSince = maxOf(since, prefs.getLong("alerts_read", 0L)))
            val names = notificationNames(alerts.map { it.actor }.distinct(), checker)
            AppLog.add("background check: ${alerts.size} alerts, $messages messages, ${answered.size} relays answered")
            // With several accounts, each notification says whose it is.
            val label = if ((accounts?.list?.value?.count { it.pubkey != null } ?: 1) > 1) {
                accounts?.list?.value?.firstOrNull { it.id == accountId }?.name?.takeIf { it.isNotBlank() } ?: displayName(pubkey)
            } else {
                null
            }
            Notifier.post(context, alerts, messages, accountId, label) { names[it] ?: shortNpub(it) }
            if (answered.isNotEmpty()) prefs.edit().putLong("notify_since", now).apply()
            // Whatever couldn't be sent earlier gets another chance while connected anyway.
            if (waiting.value > 0) sendWaiting(checker)
            compactNow()
        } finally {
            checker.shutdown()
        }
    }

    /**
     * Brings in the newest posts by the people you follow, for the feed widget, during a background
     * check. Only relay lists already stored are used to pick relays: fetching missing ones would
     * take longer than Android gives the check.
     */
    private suspend fun fetchWidgetFeed(checker: RelayPool) {
        val authors = follows.value
        if (authors.isEmpty()) return
        val newest = store.followingFeed(1, nowSeconds() + 60).firstOrNull()?.createdAt
        val since = newest?.plus(1) ?: (nowSeconds() - 86_400)
        val relays = chooseRelays(authors, { relaysOf(it)?.write.orEmpty() }, WIDGET_RELAYS, redundancy = 1).keys
            .ifEmpty { readRelays().take(WIDGET_RELAYS).toSet() }
        val filters = authors.chunked(500).map { Filter(authors = it, kinds = WIDGET_KINDS, since = since, limit = 20) }
        checker.query(relays, filters, onEvent = ::ingest)
    }

    /** Tells the home screen widgets to redraw, as when the wallet balance changes. */
    fun widgetsChanged() = Widgets.update(context)

    /** A person's name as stored, without custom emoji, or null if they gave none. */
    fun storedName(pubkey: String): String? =
        storedProfile(pubkey)?.let { stripEmoji(it.name, it.emoji).trim() }?.takeIf { it.isNotEmpty() }

    /** A person's profile as stored, for places outside the screens like widgets. Any thread. */
    fun storedProfile(pubkey: String): Profile? = store.latest(pubkey, Kind.METADATA)?.let(::parseProfile)

    /**
     * True if a wallet connection is saved for this account. Read from settings, not the encrypted
     * secrets, so widgets can ask on the main thread without waiting on the Keystore.
     */
    fun hasWallet(): Boolean = prefs.contains(Wallet.METHODS) || prefs.contains(Wallet.BALANCE_KEY)

    /**
     * Shrinks the database file at most once a week, during a background check: rebuilding it
     * takes a moment and would only slow the app down while it's open.
     */
    private fun compactNow() {
        val now = nowSeconds()
        if (now - prefs.getLong("compacted_at", 0L) < COMPACT_EVERY_S) return
        prefs.edit().putLong("compacted_at", now).apply()
        runCatching { store.compactIfWasteful() }
            .onSuccess { saved -> if (saved > 0) AppLog.add("database compacted: ${saved / 1024} KB freed") }
            .onFailure { AppLog.add("database compaction failed: $it") }
    }

    /** Names for a notification, fetched here because nothing on screen has asked for them. */
    private suspend fun notificationNames(actors: List<String>, checker: RelayPool): Map<String, String> {
        val wanted = actors.take(MAX_NOTIFIED_NAMES)
        val known = store.latestOfKind(wanted, Kind.METADATA).map { it.pubkey }.toSet()
        val missing = wanted - known
        if (missing.isNotEmpty()) {
            checker.query(
                (lookupRelays() + DEFAULT_RELAYS).toSet(),
                listOf(Filter(authors = missing, kinds = listOf(Kind.METADATA))),
                onEvent = ::ingest,
            )
            delay(300)
        }
        val names = HashMap<String, String>()
        for (event in store.latestOfKind(wanted, Kind.METADATA)) {
            val profile = parseProfile(event)
            val name = profile.name.ifEmpty { if (nip05Matches(profile)) handleOf(profile).orEmpty() else "" }
            if (name.isNotEmpty()) names[event.pubkey] = name
        }
        return names
    }

    /** Asks every relevant relay what it holds for this account. The report has public data only. */
    suspend fun accountCheck(): String = withContext(Dispatchers.IO) {
        val pubkey = me ?: return@withContext str(R.string.sign_in_first)
        val active = signer.value
        val relays = (lookupRelays() + DEFAULT_RELAYS).toSet() + writeRelays() + readRelays()
        pool.clearProblems()
        val report = StringBuilder()
        report.append(Nip19.npub(pubkey)).append('\n')
        report.append("Sign-in: ").append(
            when (active) {
                is ExternalSigner -> "signer app"
                is RemoteSigner -> "remote signer"
                is ReadOnlySigner -> "read-only"
                is LocalSigner -> "private key"
                else -> "none"
            },
        ).append('\n')
        val filter = Filter(authors = listOf(pubkey), kinds = listOf(Kind.METADATA, Kind.FOLLOWS, Kind.RELAYS, Kind.DM_RELAYS))
        val found = ArrayList<Pair<String, Event>>()
        val answered = coroutineScope {
            relays.map { url ->
                async {
                    val responded = pool.query(setOf(url), listOf(filter), 8_000) { e, relay ->
                        ingest(e, relay)
                        synchronized(found) { found += relay to e }
                    }
                    url to responded.isNotEmpty()
                }
            }.awaitAll()
        }
        delay(400)
        val events = synchronized(found) { found.toList() }
        for ((url, ok) in answered) {
            report.append('\n').append(url.removePrefix("wss://")).append(if (ok) ": answered" else ": no answer").append('\n')
            val here = events.filter { it.first == url }.map { it.second }
            here.firstOrNull { it.kind == Kind.FOLLOWS }?.let {
                report.append("  follows: ").append(it.tags.values("p").size).append(" at ").append(it.createdAt).append(' ').append(it.id.take(8)).append('\n')
            }
            if (ok && here.none { it.kind == Kind.FOLLOWS }) report.append("  follows: none\n")
            here.firstOrNull { it.kind == Kind.RELAYS }?.let {
                val list = parseRelayList(it)
                report.append("  relays: ").append(list.read.size).append(" read, ").append(list.write.size).append(" write\n")
            }
            if (here.any { it.kind == Kind.METADATA }) report.append("  profile: yes\n")
            pool.problemsOf(url).forEach { report.append("  ").append(it).append('\n') }
        }
        report.append("\nFollows loaded: ").append(follows.value.size)
        report.append("\nOwn relays: ").append(writeRelays().size).append(" write, ").append(readRelays().size).append(" read")
        // A clean answer from several relays is what makes starting a first list safe.
        if (events.none { it.second.kind == Kind.FOLLOWS } && answered.count { it.second } >= 3 && pool.noDroppedLists(relays)) {
            prefs.edit().putBoolean("confirmed_no_follow_list", true).apply()
        }
        report.toString()
    }

    /** Your media servers (Blossom, kind 10063), or Zino's default. */
    fun mediaServers(): List<String> {
        val own = me?.let { store.latest(it, Kind.MEDIA_SERVERS) }?.tags?.values("server")?.filter { it.startsWith("https://") }
        return own?.takeIf { it.isNotEmpty() } ?: DEFAULT_MEDIA_SERVERS
    }

    /** Saves your media servers, unless they aren't the ones that were [shown] any more. */
    suspend fun saveMediaServers(servers: List<String>, shown: List<String>) {
        checkShown(Kind.MEDIA_SERVERS, shown, ::mediaServers)
        publish(Draft(author(), after(store.latest(author(), Kind.MEDIA_SERVERS)), Kind.MEDIA_SERVERS, servers.map { listOf("server", it) }, ""), extraRelays = lookupRelays().toSet())
    }

    /**
     * Where to find people's profiles and relay lists. No standard list covers it, so it travels
     * with Zino's own settings (NIP-78).
     */
    fun lookupRelays(): List<String> =
        prefs.getString("lookup_relays", null)?.split('\n')?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() } ?: DEFAULT_LOOKUP_RELAYS

    /** Saves which relays to use for looking up profiles and relay lists. */
    fun saveLookupRelays(relays: List<String>) {
        prefs.edit().putString("lookup_relays", relays.joinToString("\n")).apply()
        settingsChanged()
    }

    /** A search relay list event (kind 10007). */
    private fun searchRelayDraft(pubkey: String, relays: List<String>, at: Long = nowSeconds()) =
        Draft(pubkey, at, Kind.SEARCH_RELAYS, relays.map { listOf("relay", it) }, "")

    /** Saves your search relays. */
    suspend fun saveSearchRelays(relays: List<String>) {
        checkShown(Kind.SEARCH_RELAYS, searchRelays(), ::searchRelays)
        publish(searchRelayDraft(author(), relays, after(store.latest(author(), Kind.SEARCH_RELAYS))))
    }

    /** NIP-11, kept for a day. An old copy is better than nothing while a relay is away. */
    suspend fun relayInfo(url: String): RelayInfo? = withContext(Dispatchers.IO) {
        val file = File(relayInfoDir, Hex.encode(sha256(url.toByteArray())))
        val fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < RELAY_INFO_MS
        val text = if (fresh) file.readText() else runCatching { Http.relayDocument(url) }.getOrNull()?.also {
            save(file) { to -> to.writeText(it) }
        } ?: file.takeIf { it.exists() }?.readText()
        text?.let(::parseRelayInfo)
    }

    /**
     * How long a relay takes to answer a small request, or null if it didn't. Search relays may
     * only take searches, and some never say they've finished, so a first result counts as well.
     */
    suspend fun pingRelay(url: String): Long? {
        val searches = relayInfo(url)?.nips?.contains(50) == true
        val filter = if (searches) Filter(kinds = listOf(Kind.NOTE), search = "nostr", limit = 1) else Filter(kinds = listOf(Kind.METADATA), limit = 1)
        return pool.probe(url, filter)
    }

    /** Unread means not opened here. Marking all read moves a line that older items fall behind. */
    fun unreadAlerts(me: String): Set<String> =
        visibleAlerts(me, 150, unreadSince = prefs.getLong("alerts_read", 0L)).map { it.event.id }.toSet()

    /** How many unread messages each chat has. */
    fun unreadRooms(me: String): Map<String, Int> = store.unreadRooms(me, prefs.getLong("dms_read", 0L), muted.value)

    /** Your conversations, newest first, without the ones with only muted people. */
    fun rooms(me: String): List<Room> = store.rooms(me, muted.value)

    /** Fetches votes on a poll from its relays. */
    suspend fun loadVotes(event: Event, poll: Poll) {
        val relays = poll.relays.ifEmpty { readRelays().toList() }.take(MAX_FEED_RELAYS).toSet()
        pool.query(relays, listOf(Filter(kinds = listOf(Kind.POLL_VOTE), tags = mapOf("e" to listOf(event.id)))), onEvent = ::ingest)
    }

    /** NIP-88: votes go to the relays the poll names, because that's where results are counted. */
    suspend fun vote(event: Event, poll: Poll, choices: List<String>) {
        val active = signer.value ?: throw UserError(str(R.string.sign_in_first))
        val tags = listOf(listOf("e", event.id)) + choices.map { listOf("response", it) }
        val signed = active.sign(Draft(active.pubkey, nowSeconds(), Kind.POLL_VOTE, tags, ""))
        val relays = poll.relays.ifEmpty { writeRelays().toList() }.take(MAX_PUBLISH_RELAYS).toSet()
        withContext(NonCancellable) {
            val result = pool.publishFirst(signed, relays)
            AppLog.add("vote to ${relays.size} relays: " + if (result.ok) "accepted" else "failed ${result.message}")
            if (!result.ok && result.retryable) {
                keepForLater(signed, relays, show = true)
                return@withContext
            }
            if (!result.ok) throw UserError(result.message.takeIf { it.isNotBlank() } ?: str(R.string.no_relay_accepted_this_vote))
            ingest(signed, relays.first())
        }
    }

    /** Posts a poll. */
    suspend fun postPoll(question: String, options: List<String>, multiple: Boolean, endsAt: Long?, sensitive: Boolean = false): Event {
        val (content, tags) = prepareContent(question)
        val poll = pollTags(options, multiple, endsAt, writeRelays().take(4))
        return publish(Draft(author(), nowSeconds(), Kind.POLL, tags + poll + warningTags(sensitive), content))
    }

    /** Marks one notification as read. */
    fun readAlert(id: String) {
        scope.launch {
            store.markRead(id, nowSeconds())
            changes.tryEmit(Unit)
        }
    }

    /** Marks a chat as read up to [upTo]. */
    fun readRoom(room: String, upTo: Long) {
        scope.launch {
            store.markRead("room:$room", upTo)
            changes.tryEmit(Unit)
        }
    }

    /** Marks every notification as read. */
    fun readAllAlerts(me: String) {
        scope.launch {
            // Never past now, or what arrives until then would count as read already.
            val now = nowSeconds()
            prefs.edit().putLong("alerts_read", now).apply()
            store.clearReads(rooms = false)
            // From someone whose clock is a little ahead.
            store.alerts(me, muted.value, 50, unreadSince = now).forEach { store.markRead(it.event.id, now) }
            changes.tryEmit(Unit)
        }
    }

    /** Marks every chat as read. */
    fun readAllRooms(me: String) {
        scope.launch {
            val newest = store.rooms(me).maxOfOrNull { it.last.createdAt } ?: 0L
            prefs.edit().putLong("dms_read", maxOf(nowSeconds(), newest)).apply()
            store.clearReads(rooms = true)
            changes.tryEmit(Unit)
        }
    }

    /** Logs to copy, headed by what they need to be understood. Nothing here identifies the account. */
    fun logReport(): String = buildString {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        val key = when (signer.value) {
            is ExternalSigner -> "signer app"
            is RemoteSigner -> "remote signer"
            is ReadOnlySigner -> "read-only"
            null -> "signed out"
            else -> "key on this phone"
        }
        appendLine("Zino $version, Android ${android.os.Build.VERSION.SDK_INT}, ${android.os.Build.MODEL}, $key")
        appendLine("General read: ${readRelays().joinToString(" ")}")
        appendLine("General write: ${writeRelays().joinToString(" ")}")
        appendLine("Messaging: ${dmRelays.value.joinToString(" ")}")
        appendLine("Search: ${searchRelays().joinToString(" ")}")
        appendLine("Lookup: ${lookupRelays().joinToString(" ")}")
        appendLine()
        append(AppLog.text())
    }

    /** What Zino uses a relay for, in words, for the relay screen. */
    fun relayUses(url: String): List<String> = buildList {
        if (url in readRelays()) add(str(R.string.reading_your_feed))
        if (url in writeRelays()) add(str(R.string.posting_your_notes))
        if (url in dmRelays.value) add(str(R.string.private_messages))
        if (url in searchRelays()) add(str(R.string.search))
        if (url in lookupRelays()) add(str(R.string.profile_lookup))
    }

    /** Your search relays, or Zino's defaults. */
    fun searchRelays(): Set<String> {
        val own = me?.let { store.latest(it, Kind.SEARCH_RELAYS) }?.tags?.values("relay")?.mapNotNull(::normalizeRelay)
        return (own?.takeIf { it.isNotEmpty() } ?: DEFAULT_SEARCH_RELAYS).toSet()
    }

    companion object {
        const val KEY_SECRET = "nsec"

        /** The throwaway key Zino uses to talk to a NIP-46 remote signer. */
        const val KEY_BUNKER = "nip46_client"
        const val KEY_NWC = "nwc"
        private val HASHTAG = Regex("""(?<![\p{L}\p{N}_])#([\p{L}\p{N}_]+)""")

        /** One pattern matching any of [words] as a whole word, ignoring case. */
        fun mutePattern(words: Set<String>): Regex? {
            if (words.isEmpty()) return null
            val alternatives = words.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
            return Regex("""(?<![\p{L}\p{N}])(?:$alternatives)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
        }

        /** True if the account with these settings has background checks on and it's time for one. */
        fun checkDue(prefs: android.content.SharedPreferences): Boolean {
            val minutes = prefs.getInt("notify_minutes", Notifier.DEFAULT_MINUTES)
            return minutes > 0 && nowSeconds() - prefs.getLong("checked_at", 0L) >= minutes * 60L * 3 / 4
        }

        private const val COMPACT_EVERY_S = 7 * 86400L

        /** How long unsent events are kept trying before giving up. */
        private const val OUTBOX_KEEP_S = 3 * 86400L
        private const val OUTBOX_RETRY_MS = 120_000L
        /** A new network gets a moment to settle before waiting events go out on it. */
        private const val OUTBOX_SETTLE_MS = 3_000L
        private const val CLOSE_DELAY_MS = 10_000L
        private const val CACHE_EVENTS = 20_000
        private const val IMAGE_CACHE_BYTES = 80L * 1024 * 1024
        private const val RELAY_INFO_MS = 86_400_000L
        private const val MAX_FEED_RELAYS = 8

        /** How many relays a background check asks for the feed widget, and which kinds it shows. */
        private const val WIDGET_RELAYS = 4
        private val WIDGET_KINDS = listOf(Kind.NOTE, Kind.REPOST, Kind.PICTURE, Kind.ARTICLE)
        private const val TRUST_THRESHOLD = 2
        private const val MAX_NOTIFIED_NAMES = 8
        private const val FIRST_CHECK_WINDOW_S = 6 * 3600L

        /** One request stays well under the frame limits relays apply. */
        const val MAX_AUTHORS = 400
        private const val MAX_PUBLISH_RELAYS = 12
        private const val FRAME_HEAD = 1_536 * 1024L
        private const val FRAME_TAIL = 1_024 * 1024L
        private const val FRAME_WIDTH = 640
        private const val MAX_VIDEO_BYTES = 4L * 1024 * 1024 * 1024
        private const val FRAME_CACHE_BYTES = 24L * 1024 * 1024

        /** How long a Nostr address that checked out is trusted, and how soon one that didn't is asked again. */
        private const val ADDRESS_KEEP_S = 7 * 86400L
        private const val ADDRESS_RETRY_S = 86400L
        /** How long someone's messaging relays are used before they're looked up again. */
        private const val DM_RELAYS_KEEP_S = 60 * 60L
        /** How many profiles, lists and articles by people you don't follow are kept. */
        private const val CACHE_STRANGERS = 5_000
        private const val PREVIEW_CACHE_BYTES = 4L * 1024 * 1024
        private const val RELAY_INFO_CACHE_BYTES = 2L * 1024 * 1024
        /** How old your own lists may get before they're fetched again on coming back. */
        private const val OWN_LISTS_EVERY_S = 10 * 60L
        /** How long a zap that stopped halfway is picked up where it left off. */
        private const val PARTIAL_ZAP_S = 60 * 60L
        /** How long a failed event is reused for retries; after that a retry is a new post. */
        private const val RETRY_SAME_EVENT_S = 60 * 60L
        /** How many roots that are themselves replies to follow up before settling for the last one. */
        private const val MAX_CLIMB = 10

        /** Where Zapstore keeps app listings. */
        private const val ZAPSTORE_RELAY = "wss://relay.zapstore.dev"
        /** Saved setting: true once events too big to read back were taken out of the database. */
        private const val BIG_DROPPED = "big_dropped"
        /** Saved setting: the private part of the mute list, as last opened by a signer that can be away. */
        private const val PRIVATE_MUTES = "private_mutes"
        /** Saved settings that start with this hold text not sent yet, by where it was being written. */
        private const val UNSENT = "unsent_"
        /** Saved setting: news of something that couldn't be sent, not shown yet. */
        private const val GAVE_UP = "gave_up"
        /** Saved settings that start with this hold text that's being sent, by where it was written. */
        private const val HELD = "held_"
        /** Where a new note is written, for [holdText]. */
        const val NEW_NOTE = "note"
        /** Saved setting: the ids of bookmarked posts, private ones included. */
        private const val BOOKMARK_IDS = "bookmark_ids"
        /** Saved setting: the messaging relays whose whole history has been read. */
        private const val DM_HISTORY = "dm_history"
        /** How long after the last settings change they're saved to relays. */
        private const val SETTINGS_DELAY_MS = 5_000L
        /** The `d` tag of the new-note draft: Zino keeps one, like the writing screen does. */
        private const val NOTE_DRAFT_D = "zino-note"
        /** How recent a monitor's report must be for its relay to be suggested. */
        const val SUGGEST_HOURS = 3L
        /** How far back relay monitors' reports count (NIP-66). */
        const val REPORT_DAYS = 2L
        /** How long a draft stays on relays (NIP-40 expiration, as NIP-37 suggests). */
        private const val DRAFT_DAYS = 90L

        /** Relays a request to vanish is sent to, at most. */
        private const val MAX_VANISH_RELAYS = 100

        val DEFAULT_RELAYS = listOf("wss://relay.damus.io", "wss://nos.lol", "wss://relay.primal.net")
        val DEFAULT_LOOKUP_RELAYS = listOf("wss://purplepag.es", "wss://indexer.coracle.social")
        val DEFAULT_SEARCH_RELAYS = listOf("wss://relay.ditto.pub")
        val DEFAULT_DM_RELAYS = listOf("wss://auth.nostr1.com", "wss://nos.lol")
        val DEFAULT_MEDIA_SERVERS = listOf("https://blossom.primal.net", "https://blossom.band")

        val OWN_LISTS = listOf(Kind.METADATA, Kind.FOLLOWS, Kind.MUTES, Kind.BOOKMARKS, Kind.RELAYS, Kind.SEARCH_RELAYS, Kind.DM_RELAYS, Kind.MEDIA_SERVERS, Kind.PRIVATE_RELAYS, Kind.INTERESTS)
        val PUBLIC_LISTS = listOf(Kind.METADATA, Kind.FOLLOWS, Kind.RELAYS, Kind.DM_RELAYS, Kind.MEDIA_SERVERS)
        val STAT_KINDS = listOf(Kind.NOTE, Kind.REPOST, Kind.REACTION, Kind.COMMENT, Kind.VOICE_REPLY, Kind.ZAP_RECEIPT)
        val ALERT_KINDS = listOf(Kind.NOTE, Kind.COMMENT, Kind.VOICE_REPLY, Kind.REPOST, Kind.REACTION, Kind.ZAP_RECEIPT, Kind.HIGHLIGHT)
    }
}
