/*
 * The database on the phone (SQLite). It keeps the events Zino has seen, an index of their tags,
 * zap receipts, follows, private messages and their reactions, what has been read, and which gift
 * wraps were already opened. Feeds, profiles, counters and notifications are all read from here,
 * so the app works offline and opens fast.
 */
package app.struthio.nostr.data

import app.struthio.nostr.core.nowSeconds
import app.struthio.nostr.R
import app.struthio.nostr.str
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.struthio.nostr.core.Event
import app.struthio.nostr.core.FileMessage
import app.struthio.nostr.core.Hex
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.Zap
import app.struthio.nostr.core.addressOf
import app.struthio.nostr.core.customGlyph
import app.struthio.nostr.core.emojiMap
import app.struthio.nostr.core.summarizeInvoices
import app.struthio.nostr.core.fileFromJson
import app.struthio.nostr.core.fileToJson
import app.struthio.nostr.core.formatSats
import app.struthio.nostr.core.glimpseOf
import app.struthio.nostr.core.isSensitive
import app.struthio.nostr.core.namesPerson
import app.struthio.nostr.core.parentAddresses
import app.struthio.nostr.core.parseTags
import app.struthio.nostr.core.parseZapReceipt
import app.struthio.nostr.core.reactionGlyph
import app.struthio.nostr.core.tagsToJson
import app.struthio.nostr.core.threadRef
import app.struthio.nostr.core.value
import app.struthio.nostr.core.values
import org.json.JSONArray

/**
 * Counts for one post: likes and the top reactions, your own reaction, replies, boosts, zaps and
 * zapped sats.
 */
data class Stats(
    val top: List<String> = emptyList(),
    val mine: String? = null,
    val comments: Int = 0,
    val boosts: Int = 0,
    val reactions: Int = 0,
    val zapMsats: Long = 0,
    val mineReacted: Boolean = false,
    val mineBoosted: Boolean = false,
    val mineZapped: Boolean = false,
    val emoji: Map<String, String> = emptyMap(),
)

/**
 * One private message (NIP-17), already decrypted: who sent it, when, its text or file, and what it
 * replies to.
 */
data class Dm(
    val id: String,
    val room: String,
    val sender: String,
    val createdAt: Long,
    val content: String,
    val file: FileMessage? = null,
    /** The message this one answers (NIP-17 `e` tag). */
    val replyTo: String? = null,
)

/** A reaction sent inside a private chat (NIP-17 with NIP-25), to one message. */
data class DmReaction(val id: String, val target: String, val sender: String, val content: String, val createdAt: Long)

/** A private conversation: who is in it, its latest message, and its name if one was given (NIP-17 `subject`). */
data class Room(val key: String, val members: List<String>, val last: Dm, val subject: String? = null)

/**
 * Why a note or comment tags you: it answers you, names you in its text, quotes you, is somewhere in
 * a thread you started or are part of, or only has your tag. Apps tag everyone in a conversation on
 * each reply, so a tag alone doesn't mean you were mentioned.
 */
enum class Tie { REPLY, MENTION, QUOTE, YOUR_THREAD, THREAD, TAG }

/**
 * Something that happened to you: a reply, mention, reaction, boost or zap, and who did it. [post] is
 * what it's about, if that's stored, and [me] whose notification it is. For replies, [rootAuthor] is
 * who started the thread, if that's stored, and [quotesMe] is true if a post of yours is quoted.
 */
data class Alert(
    val event: Event,
    val actor: String,
    val msats: Long,
    val comment: String,
    val me: String,
    val post: Event? = null,
    val rootAuthor: String? = null,
    val quotesMe: Boolean = false,
) {
    /** The note to open for this alert. */
    val target: String?
        get() = when (event.kind) {
            Kind.NOTE, Kind.COMMENT, Kind.VOICE_REPLY, Kind.HIGHLIGHT -> event.id
            // Checked, as anyone can write anything in a tag, and a link can only be made to a real id.
            else -> event.tags.values("e").lastOrNull()?.takeIf(Hex::isKey)
        }

    /** The notification's title, like "Alice reacted 💜". */
    fun headline(name: String): String = when (event.kind) {
        Kind.REACTION -> str(R.string.x_reacted_x, name, (reactionGlyph(event.content) ?: customGlyph(event.content, event.tags)).orEmpty()).trim()
        Kind.REPOST, Kind.GENERIC_REPOST -> str(R.string.x_boosted_your_post, name)
        Kind.ZAP_RECEIPT -> str(R.string.x_zapped_x, name, formatSats(msats))
        Kind.HIGHLIGHT -> str(R.string.x_highlighted_your_post, name)
        else -> replyHeadline(name)
    }

    /** How a note or comment that tags you has to do with you. */
    val tie: Tie
        get() {
            val ref = threadRef(event)
            return when {
                answeredAuthor == me -> Tie.REPLY
                namesPerson(event.content, me) -> Tie.MENTION
                quotesMe -> Tie.QUOTE
                ref.parent == null -> Tie.TAG
                (rootAuthor ?: ref.rootAuthor) == me -> Tie.YOUR_THREAD
                else -> Tie.THREAD
            }
        }

    /**
     * True for a tag on something that isn't to you: a reply to someone else, or a post that only
     * tags you. A reply to nobody known isn't counted, as it may be to you.
     */
    val aside: Boolean
        get() = event.kind in setOf(Kind.NOTE, Kind.COMMENT, Kind.VOICE_REPLY) &&
            (tie == Tie.TAG || (answeredAuthor != null && (tie == Tie.THREAD || tie == Tie.YOUR_THREAD)))

    /** Whose post a reply answers, if that's known. */
    val answeredAuthor: String? get() = post?.pubkey ?: threadRef(event).parentAuthor

    /** The title for a note or comment. */
    private fun replyHeadline(name: String): String = when (tie) {
        Tie.REPLY -> str(R.string.x_replied_to_you, name)
        Tie.MENTION -> str(R.string.x_mentioned_you, name)
        Tie.QUOTE -> str(R.string.x_quoted_your_post, name)
        Tie.TAG -> str(R.string.x_tagged_you, name)
        Tie.YOUR_THREAD -> str(R.string.x_replied_in_your_thread, name)
        Tie.THREAD -> str(R.string.x_replied_in_a_thread_you_re_in, name)
    }

    /** A few words of your post this is about, unless you marked it sensitive. */
    val about: String?
        get() = post?.takeIf { it.pubkey == me }?.let { if (isSensitive(it)) str(R.string.sensitive_content) else glimpseOf(it) }

    /** What they wrote. A post marked sensitive only says so, as a notification can be seen by anyone near the phone. */
    val detail: String
        get() = if (isSensitive(event)) str(R.string.sensitive_content) else when (event.kind) {
            Kind.REACTION, Kind.REPOST, Kind.GENERIC_REPOST -> ""
            Kind.ZAP_RECEIPT -> summarizeInvoices(comment)
            // A voice reply's content is only the recording's address.
            Kind.VOICE_REPLY -> str(R.string.voice_message)
            else -> summarizeInvoices(event.content)
        }
}

/** Local cache on the platform's SQLite: the first thing every screen shows. */
private const val CREATE_READS = "CREATE TABLE reads(key TEXT PRIMARY KEY, at INTEGER NOT NULL)"
private const val CREATE_OUTBOX =
    "CREATE TABLE outbox(id TEXT PRIMARY KEY, json TEXT NOT NULL, relays TEXT NOT NULL, added_at INTEGER NOT NULL)"
private const val CREATE_ROOM_SUBJECTS =
    "CREATE TABLE room_subjects(room TEXT PRIMARY KEY, subject TEXT NOT NULL, at INTEGER NOT NULL)"
private const val CREATE_DM_REACTIONS =
    "CREATE TABLE dm_reactions(id TEXT PRIMARY KEY, room TEXT NOT NULL, target TEXT NOT NULL, sender TEXT NOT NULL, content TEXT NOT NULL, created_at INTEGER NOT NULL)"

private const val CREATE_ADDRESSES =
    "CREATE TABLE addresses(pubkey TEXT PRIMARY KEY, address TEXT NOT NULL, theirs INTEGER NOT NULL, checked_at INTEGER NOT NULL)"

/**
 * The database itself, one file per account. Version 5 added replies and reactions in private
 * messages, version 6 the outbox of events waiting to be sent, version 7 the time of each opened
 * gift wrap, for comparing lists with relays (NIP-77), version 8 the names of
 * conversations, and version 9 which Nostr addresses (NIP-05) were checked.
 */
class Store(context: Context, name: String = "struthio.db") : SQLiteOpenHelper(context, name, null, 9) {

    /** Lets reading and writing happen at the same time. */
    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    /** Creates the tables and indexes on first run. */
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE events(
                rowid INTEGER PRIMARY KEY, id TEXT UNIQUE NOT NULL, pubkey TEXT NOT NULL,
                created_at INTEGER NOT NULL, kind INTEGER NOT NULL, tags TEXT NOT NULL,
                content TEXT NOT NULL, sig TEXT NOT NULL, d TEXT, root TEXT, parent TEXT, relay TEXT)""",
        )
        db.execSQL("CREATE INDEX events_author ON events(pubkey, kind, created_at DESC)")
        db.execSQL("CREATE INDEX events_kind ON events(kind, created_at DESC)")
        db.execSQL("CREATE INDEX events_root ON events(root)")
        db.execSQL("CREATE TABLE refs(id TEXT NOT NULL, name TEXT NOT NULL, value TEXT NOT NULL)")
        db.execSQL("CREATE INDEX refs_value ON refs(value, name)")
        db.execSQL("CREATE INDEX refs_id ON refs(id)")
        db.execSQL("CREATE VIRTUAL TABLE notes_fts USING fts4(content=\"events\", content)")
        db.execSQL(
            """CREATE TABLE zaps(
                receipt TEXT PRIMARY KEY, target TEXT, recipient TEXT NOT NULL, sender TEXT NOT NULL,
                msats INTEGER NOT NULL, provider TEXT NOT NULL, comment TEXT NOT NULL, created_at INTEGER NOT NULL)""",
        )
        db.execSQL("CREATE INDEX zaps_target ON zaps(target)")
        db.execSQL("CREATE TABLE providers(pubkey TEXT PRIMARY KEY, nostr_pubkey TEXT, checked_at INTEGER NOT NULL)")
        db.execSQL(
            """CREATE TABLE dms(
                id TEXT PRIMARY KEY, room TEXT NOT NULL, sender TEXT NOT NULL,
                created_at INTEGER NOT NULL, content TEXT NOT NULL, file TEXT, reply_to TEXT)""",
        )
        db.execSQL("CREATE INDEX dms_room ON dms(room, created_at DESC)")
        db.execSQL(CREATE_DM_REACTIONS)
        db.execSQL("CREATE INDEX dm_reactions_room ON dm_reactions(room)")
        db.execSQL("CREATE TABLE wraps(id TEXT PRIMARY KEY, created_at INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE follows(pubkey TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE trusted(pubkey TEXT PRIMARY KEY)")
        db.execSQL(CREATE_READS)
        db.execSQL(CREATE_OUTBOX)
        db.execSQL(CREATE_ROOM_SUBJECTS)
        db.execSQL(CREATE_ADDRESSES)
    }

    /** Brings an older database up to date, one version at a time. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE dms ADD COLUMN file TEXT")
        if (oldVersion < 3) db.execSQL("CREATE TABLE trusted(pubkey TEXT PRIMARY KEY)")
        if (oldVersion < 4) db.execSQL(CREATE_READS)
        if (oldVersion < 5) {
            db.execSQL("ALTER TABLE dms ADD COLUMN reply_to TEXT")
            db.execSQL(CREATE_DM_REACTIONS)
            db.execSQL("CREATE INDEX dm_reactions_room ON dm_reactions(room)")
        }
        if (oldVersion < 6) db.execSQL(CREATE_OUTBOX)
        // Wraps opened before this have no time, so the first comparison with a relay fetches them once more.
        if (oldVersion < 7) db.execSQL("ALTER TABLE wraps ADD COLUMN created_at INTEGER NOT NULL DEFAULT 0")
        // Messages opened before this kept no subject, so older chats get a name only from new messages.
        if (oldVersion < 8) db.execSQL(CREATE_ROOM_SUBJECTS)
        if (oldVersion < 9) db.execSQL(CREATE_ADDRESSES)
    }

    /** Stores a batch and returns what is new. */
    fun insert(batch: List<Pair<Event, String>>): List<Event> {
        val added = ArrayList<Event>()
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((event, relay) in batch) if (insertOne(db, event, relay)) added += event
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return added
    }

    /**
     * Stores one event: replaces older versions of replaceable events, skips ones that never get
     * stored, and indexes its tags. True if it was new.
     */
    private fun insertOne(db: SQLiteDatabase, e: Event, relay: String): Boolean {
        if (Kind.isEphemeral(e.kind) || e.kind == Kind.GIFT_WRAP || tooBig(e)) return false
        // A deletion can arrive before what it deletes; the event must not come back afterwards.
        if (e.kind != Kind.DELETION && isDeleted(db, e)) return false
        if (Kind.isReplaceable(e.kind) || Kind.isAddressable(e.kind)) {
            val d = if (Kind.isAddressable(e.kind)) e.tags.value("d") ?: "" else null
            val args = if (d == null) arrayOf(e.pubkey, e.kind.toString()) else arrayOf(e.pubkey, e.kind.toString(), d)
            val where = "pubkey=? AND kind=?" + if (d == null) "" else " AND d=?"
            db.rawQuery("SELECT created_at, id FROM events WHERE $where", args).use {
                if (it.moveToFirst()) {
                    val time = it.getLong(0)
                    if (time > e.createdAt || (time == e.createdAt && it.getString(1) <= e.id)) return false
                }
            }
            db.delete("refs", "id IN (SELECT id FROM events WHERE $where)", args)
            db.delete("events", where, args)
        }
        val ref = threadRef(e)
        val values = ContentValues(12).apply {
            put("id", e.id)
            put("pubkey", e.pubkey)
            put("created_at", e.createdAt)
            put("kind", e.kind)
            put("tags", tagsToJson(e.tags))
            put("content", e.content)
            put("sig", e.sig)
            if (Kind.isAddressable(e.kind)) put("d", e.tags.value("d") ?: "")
            put("root", ref.root)
            put("parent", ref.parent)
            put("relay", relay)
        }
        val rowid = db.insertWithOnConflict("events", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        if (rowid < 0) return false

        /** Indexes one tag value of the event. */
        fun addRef(name: String, value: String) {
            db.execSQL("INSERT INTO refs(id, name, value) VALUES(?,?,?)", arrayOf(e.id, name, value))
        }
        when (e.kind) {
            Kind.NOTE, Kind.COMMENT, Kind.VOICE_REPLY -> {
                setOfNotNull(ref.root, ref.parent).forEach { addRef("e", it) }
                e.tags.values("q").forEach { addRef("q", it) }
            }
            Kind.REPOST, Kind.GENERIC_REPOST, Kind.REACTION -> e.tags.values("e").lastOrNull()?.let { addRef("e", it) }
            // Its own name, so a vote is never counted as a comment on the poll.
            Kind.POLL_VOTE -> e.tags.values("e").firstOrNull()?.let { addRef("poll", it) }
        }
        if (e.kind in NOTIFYING) e.tags.values("p").distinct().forEach { addRef("p", it) }
        if (e.kind == Kind.NOTE) {
            db.execSQL("INSERT INTO notes_fts(docid, content) VALUES(?,?)", arrayOf(rowid, e.content))
        }
        if (e.kind == Kind.ZAP_RECEIPT) parseZapReceipt(e)?.let { insertZap(db, it) }
        if (e.kind == Kind.DELETION) {
            e.tags.values("e").distinct().forEach { addRef("del", it) }
            // Addressable events (lists, articles) are deleted by address, up to the deletion's time.
            e.tags.values("a").distinct().forEach { addRef("dela", it) }
            applyDeletion(db, e)
        }
        return true
    }

    /** True if the event's own author has already asked for it to be deleted (NIP-09). */
    private fun isDeleted(db: SQLiteDatabase, e: Event): Boolean {
        val byId = db.rawQuery(
            "SELECT 1 FROM refs r JOIN events d ON d.id=r.id WHERE r.name='del' AND r.value=? AND d.pubkey=? AND d.kind=5 LIMIT 1",
            arrayOf(e.id, e.pubkey),
        ).use { it.moveToFirst() }
        if (byId || !Kind.isAddressable(e.kind)) return byId
        // By address, only versions from before the deletion are gone; a later one is a new start.
        return db.rawQuery(
            "SELECT 1 FROM refs r JOIN events d ON d.id=r.id WHERE r.name='dela' AND r.value=? AND d.pubkey=? AND d.kind=5 AND d.created_at >= ? LIMIT 1",
            arrayOf(addressOf(e), e.pubkey, e.createdAt.toString()),
        ).use { it.moveToFirst() }
    }

    /**
     * True for an event Android couldn't read back: a row has to fit in the 2 MB window it reads
     * through, and one that doesn't closes the app each time it's looked at.
     */
    private fun tooBig(e: Event): Boolean {
        val length = e.content.length + e.tags.sumOf { tag -> tag.sumOf { it.length + 4 } }
        // A character takes three bytes at most, so nearly every event is done here.
        if (length * 3L <= MAX_ROW) return false
        return e.content.toByteArray().size + tagsToJson(e.tags).toByteArray().size > MAX_ROW
    }

    /** Removes events stored before ones too big to read back were refused. */
    fun dropTooBig() {
        val big = "length(CAST(content AS BLOB)) + length(CAST(tags AS BLOB)) > $MAX_ROW"
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM notes_fts WHERE docid IN (SELECT rowid FROM events WHERE kind=1 AND $big)")
            db.execSQL("DELETE FROM refs WHERE id IN (SELECT id FROM events WHERE $big)")
            db.execSQL("DELETE FROM events WHERE $big")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Stores a checked zap receipt. */
    private fun insertZap(db: SQLiteDatabase, zap: Zap) {
        val values = ContentValues(8).apply {
            put("receipt", zap.receipt)
            put("target", zap.target)
            put("recipient", zap.recipient)
            put("sender", zap.sender)
            put("msats", zap.msats)
            put("provider", zap.provider)
            put("comment", zap.comment)
            put("created_at", zap.createdAt)
        }
        db.insertWithOnConflict("zaps", null, values, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /**
     * Removes the events a deletion request (NIP-09) points at, by id or by address, but only those
     * by the same author.
     */
    private fun applyDeletion(db: SQLiteDatabase, deletion: Event) {
        for (address in deletion.tags.values("a")) {
            val parts = address.split(':', limit = 3)
            if (parts.size != 3 || parts[1] != deletion.pubkey) continue
            db.delete("refs", "id IN (SELECT id FROM events WHERE kind=? AND pubkey=? AND d=? AND created_at <= ?)", arrayOf(parts[0], parts[1], parts[2], deletion.createdAt.toString()))
            db.delete("events", "kind=? AND pubkey=? AND d=? AND created_at <= ?", arrayOf(parts[0], parts[1], parts[2], deletion.createdAt.toString()))
        }
        for (id in deletion.tags.values("e")) {
            db.rawQuery("SELECT rowid, pubkey, content, kind FROM events WHERE id=?", arrayOf(id)).use {
                if (it.moveToFirst() && it.getString(1) == deletion.pubkey) {
                    if (it.getInt(3) == Kind.NOTE) {
                        db.execSQL("DELETE FROM notes_fts WHERE docid=?", arrayOf(it.getLong(0)))
                    }
                    db.delete("events", "id=?", arrayOf(id))
                    db.delete("refs", "id=?", arrayOf(id))
                }
            }
        }
    }

    /** Reads an event from a database row. */
    private fun Cursor.event() = Event(
        getString(0), getString(1), getLong(2), getInt(3), parseTags(JSONArray(getString(4))), getString(5), getString(6),
    )

    /** Reads a private message from a database row. */
    private fun Cursor.dm() = Dm(
        getString(0), getString(1), getString(2), getLong(3), getString(4),
        if (isNull(5)) null else fileFromJson(getString(5)),
        if (isNull(6)) null else getString(6),
    )

    /** Runs a query for events and returns them, also handing each to [block]. */
    private inline fun events(sql: String, args: Array<String> = emptyArray(), block: (Event) -> Unit = {}): List<Event> {
        val out = ArrayList<Event>()
        readableDatabase.rawQuery(sql, args).use {
            while (it.moveToNext()) {
                val event = it.event()
                out += event
                block(event)
            }
        }
        return out
    }

    /** An event by its id, if stored. */
    fun event(id: String): Event? = events("SELECT $COLUMNS FROM events WHERE id=?", arrayOf(id)).firstOrNull()

    /** The relay an event was first seen on, for links and replies. */
    fun relayOf(id: String): String? =
        readableDatabase.rawQuery("SELECT relay FROM events WHERE id=?", arrayOf(id)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    /** The newest event of a kind by one person, like their profile or follow list. */
    fun latest(pubkey: String, kind: Int): Event? = events(
        "SELECT $COLUMNS FROM events WHERE pubkey=? AND kind=? ORDER BY created_at DESC LIMIT 1",
        arrayOf(pubkey, kind.toString()),
    ).firstOrNull()

    /** Every stored event of these kinds by one person, like all their NIP-51 sets. */
    fun allOf(pubkey: String, kinds: Collection<Int>): List<Event> = events(
        "SELECT $COLUMNS FROM events WHERE pubkey=? AND kind IN (${kinds.joinToString(",")}) ORDER BY created_at DESC",
        arrayOf(pubkey),
    )

    /** Top-level posts by any of [people], newest first, before [until]: a follow set's feed from the cache. */
    fun peopleFeed(people: Collection<String>, limit: Int, until: Long): List<Event> {
        if (people.isEmpty()) return emptyList()
        val chunk = people.take(900)
        val marks = chunk.joinToString(",") { "?" }
        return events(
            """SELECT $COLUMNS FROM events WHERE kind IN ($POST_KINDS) AND root IS NULL AND created_at < ?
               AND pubkey IN ($marks) ORDER BY created_at DESC LIMIT ?""",
            arrayOf(until.toString()) + chunk + limit.toString(),
        )
    }

    /** The newest event of a kind for each of these people. */
    fun latestOfKind(pubkeys: Collection<String>, kind: Int): List<Event> {
        if (pubkeys.isEmpty()) return emptyList()
        return pubkeys.chunked(500).flatMap { chunk ->
            val marks = chunk.joinToString(",") { "?" }
            events("SELECT $COLUMNS FROM events WHERE kind=? AND pubkey IN ($marks)", arrayOf(kind.toString()) + chunk)
        }
    }

    /** Top-level posts by the people you follow, newest first, before [until]. */
    fun followingFeed(limit: Int, until: Long): List<Event> = events(
        """SELECT $COLUMNS FROM events WHERE kind IN ($POST_KINDS) AND root IS NULL AND created_at < ?
           AND pubkey IN (SELECT pubkey FROM follows) ORDER BY created_at DESC LIMIT ?""",
        arrayOf(until.toString(), limit.toString()),
    )

    /**
     * Top-level posts first seen on any of [relays], newest first, before [until]: what the Global
     * and Relays feeds show from the cache before their relays answer.
     */
    fun relayFeed(relays: Collection<String>, limit: Int, until: Long): List<Event> {
        if (relays.isEmpty()) return emptyList()
        val marks = relays.joinToString(",") { "?" }
        return events(
            """SELECT $COLUMNS FROM events WHERE kind IN ($POST_KINDS) AND root IS NULL AND created_at < ?
               AND relay IN ($marks) ORDER BY created_at DESC LIMIT ?""",
            (listOf(until.toString()) + relays + limit.toString()).toTypedArray(),
        )
    }

    /** Stored events with these ids, in no particular order. */
    fun eventsById(ids: Collection<String>): List<Event> {
        // In parts, as a query takes only so many arguments and one event's tags can name thousands of posts.
        return ids.chunked(900).flatMap { part ->
            events("SELECT $COLUMNS FROM events WHERE id IN (${part.joinToString(",") { "?" }})", part.toTypedArray())
        }
    }

    /**
     * Everything a person posted: notes, comments, articles, media and boosts, newest first, before
     * [until].
     */
    fun authorNotes(pubkey: String, limit: Int, until: Long): List<Event> = events(
        "SELECT $COLUMNS FROM events WHERE pubkey=? AND kind IN ($AUTHOR_KINDS) AND created_at < ? ORDER BY created_at DESC LIMIT ?",
        arrayOf(pubkey, until.toString(), limit.toString()),
    )

    /**
     * A thread: its root and replies. An article or editable video is also found by its address.
     * Replies to replies are followed too, as some apps name only the post they answer and not the
     * one that started the thread. The root is there whatever its kind, or its comments would seem
     * to answer nothing.
     */
    fun thread(root: String, address: String? = null): List<Event> = events(
        """WITH RECURSIVE found(id) AS (
             SELECT id FROM events WHERE id=? OR root=? OR root=?
             UNION SELECT r.id FROM found f JOIN refs r ON r.value=f.id AND r.name='e'
               JOIN events e ON e.id=r.id AND e.kind IN ($REPLY_KINDS))
           SELECT $COLUMNS FROM events WHERE id IN (SELECT id FROM found) AND (kind IN ($THREAD_KINDS) OR id=?) ORDER BY created_at""",
        arrayOf(root, root, address ?: root, root),
    )

    /** The current version of an addressable event, if it's cached. */
    fun address(kind: Int, pubkey: String, d: String): Event? =
        events("SELECT $COLUMNS FROM events WHERE kind=? AND pubkey=? AND d=?", arrayOf(kind.toString(), pubkey, d)).firstOrNull()

    /** The votes cast in a poll (NIP-88). */
    fun votes(poll: String): List<Event> = events(
        "SELECT $COLUMNS FROM events WHERE kind=1018 AND id IN (SELECT id FROM refs WHERE name='poll' AND value=?)",
        arrayOf(poll),
    )

    /** Full-text search of stored posts. */
    fun searchNotes(query: String, limit: Int): List<Event> {
        val terms = query.split(Regex("\\s+")).filter { it.isNotBlank() }
            .joinToString(" ") { "\"" + it.replace("\"", "") + "*\"" }
        if (terms.isEmpty()) return emptyList()
        return events(
            """SELECT $COLUMNS FROM events WHERE rowid IN (SELECT docid FROM notes_fts WHERE notes_fts MATCH ?)
               ORDER BY created_at DESC LIMIT ?""",
            arrayOf(terms, limit.toString()),
        )
    }

    /** Replaces the stored list of people you follow. */
    fun setFollows(pubkeys: Collection<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("follows", null, null)
            pubkeys.forEach { db.execSQL("INSERT OR IGNORE INTO follows(pubkey) VALUES(?)", arrayOf(it)) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Replaces the stored list of trusted people (your web of trust). */
    fun setTrusted(pubkeys: Collection<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("trusted", null, null)
            pubkeys.forEach { db.execSQL("INSERT OR IGNORE INTO trusted(pubkey) VALUES(?)", arrayOf(it)) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** The trusted people, whose reactions and replies count. */
    fun trusted(): Set<String> {
        val out = HashSet<String>()
        readableDatabase.rawQuery("SELECT pubkey FROM trusted", null).use { while (it.moveToNext()) out += it.getString(0) }
        return out
    }

    /**
     * Counts for each of these posts, from what is stored, leaving out [muted] people. Comments are
     * all the replies under a post, as its thread shows them, without those [hidden] says aren't
     * shown; it's given the post's id and the reply.
     */
    fun stats(
        ids: List<String>,
        me: String?,
        muted: Set<String> = emptySet(),
        hidden: (String, Event) -> Boolean = { _, _ -> false },
    ): Map<String, Stats> {
        if (ids.isEmpty()) return emptyMap()
        val marks = ids.joinToString(",") { "?" }
        // Written into the query, as it can hold more people than a query takes arguments. Only keys get in.
        val unmuted = muted.filter(Hex::isKey).let { if (it.isEmpty()) "" else it.joinToString("','", " AND e.pubkey NOT IN ('", "')") }
        val who = me ?: ""
        val out = HashMap<String, Stats>()
        ids.forEach { out[it] = Stats() }
        readableDatabase.rawQuery(
            """SELECT r.value, r.name, e.kind, COUNT(DISTINCT e.pubkey), MAX(e.pubkey=?)
               FROM refs r JOIN events e ON e.id=r.id
               WHERE r.value IN ($marks) AND r.name IN ('e','q') AND NOT (e.kind=7 AND e.content='-')
               AND NOT (r.name='e' AND e.kind IN ($REPLY_KINDS))$unmuted
               GROUP BY r.value, r.name, e.kind""",
            arrayOf(who) + ids,
        ).use {
            while (it.moveToNext()) {
                val id = it.getString(0)
                val count = it.getInt(3)
                val mine = it.getInt(4) == 1
                val s = out.getValue(id)
                out[id] = when {
                    it.getString(1) == "q" -> s.copy(boosts = s.boosts + count)
                    it.getInt(2) == Kind.REACTION -> s.copy(reactions = s.reactions + count, mineReacted = s.mineReacted || mine)
                    it.getInt(2) == Kind.REPOST || it.getInt(2) == Kind.GENERIC_REPOST ->
                        s.copy(boosts = s.boosts + count, mineBoosted = s.mineBoosted || mine)
                    else -> s
                }
            }
        }
        comments(ids, hidden).forEach { (id, count) -> out[id] = out.getValue(id).copy(comments = count) }
        val glyphs = HashMap<String, HashMap<String, Int>>()
        readableDatabase.rawQuery(
            """SELECT r.value, e.content, COUNT(DISTINCT e.pubkey), MAX(e.pubkey=?), MIN(e.tags)
               FROM refs r JOIN events e ON e.id=r.id
               WHERE r.value IN ($marks) AND r.name='e' AND e.kind=7$unmuted GROUP BY r.value, e.content""",
            arrayOf(who) + ids,
        ).use {
            while (it.moveToNext()) {
                val id = it.getString(0)
                val tags = runCatching { parseTags(JSONArray(it.getString(4))) }.getOrDefault(emptyList())
                val glyph = reactionGlyph(it.getString(1)) ?: customGlyph(it.getString(1), tags) ?: continue
                val emoji = emojiMap(tags).filterKeys { code -> ":$code:" == glyph }
                if (emoji.isNotEmpty()) out[id] = out.getValue(id).let { s -> s.copy(emoji = s.emoji + emoji) }
                val counts = glyphs.getOrPut(id) { HashMap() }
                counts[glyph] = (counts[glyph] ?: 0) + it.getInt(2)
                if (it.getInt(3) == 1) out[id] = out.getValue(id).copy(mine = glyph)
            }
        }
        glyphs.forEach { (id, counts) ->
            out[id] = out.getValue(id).copy(top = counts.entries.sortedByDescending { it.value }.take(3).map { it.key })
        }
        readableDatabase.rawQuery(
            """SELECT z.target, SUM(z.msats), MAX(z.sender=?) FROM zaps z JOIN providers p
               ON p.pubkey=z.recipient AND p.nostr_pubkey=z.provider
               WHERE z.target IN ($marks) GROUP BY z.target""",
            arrayOf(who) + ids,
        ).use {
            while (it.moveToNext()) {
                val id = it.getString(0)
                out[id] = out.getValue(id).copy(zapMsats = it.getLong(1), mineZapped = it.getInt(2) == 1)
            }
        }
        return out
    }

    /** How many replies each of these posts has under it, at any depth, without those [hidden]. */
    private fun comments(ids: List<String>, hidden: (String, Event) -> Boolean): Map<String, Int> {
        // Comments on an article or editable video may name only its address.
        val posts = ids.associateWithTo(HashMap()) { it }
        readableDatabase.rawQuery(
            "SELECT id, kind, pubkey, d FROM events WHERE id IN (${ids.joinToString(",") { "?" }}) AND kind BETWEEN 30000 AND 39999",
            ids.toTypedArray(),
        ).use { while (it.moveToNext()) posts["${it.getInt(1)}:${it.getString(2)}:${it.getString(3).orEmpty()}"] = it.getString(0) }
        val found = HashMap<String, HashSet<String>>()
        readableDatabase.rawQuery(
            """WITH RECURSIVE under(top, id) AS (
                 SELECT r.value, r.id FROM refs r JOIN events e ON e.id=r.id AND e.kind IN ($REPLY_KINDS)
                   WHERE r.name='e' AND r.value IN (${posts.keys.joinToString(",") { "?" }})
                 UNION SELECT u.top, r.id FROM under u JOIN refs r ON r.value=u.id AND r.name='e'
                   JOIN events e ON e.id=r.id AND e.kind IN ($REPLY_KINDS))
               SELECT ${COLUMNS.split(", ").joinToString(", ") { "e.$it" }}, u.top FROM under u JOIN events e ON e.id=u.id""",
            posts.keys.toTypedArray(),
        ).use {
            while (it.moveToNext()) {
                val post = posts.getValue(it.getString(7))
                val reply = it.event()
                if (reply.id != post && !hidden(post, reply)) found.getOrPut(post) { HashSet() } += reply.id
            }
        }
        return found.mapValues { it.value.size }
    }

    /** Zap recipients whose LNURL provider key is unknown or a week old (NIP-57 Appendix F). */
    fun unresolvedRecipients(ids: List<String>, now: Long): List<String> {
        if (ids.isEmpty()) return emptyList()
        val marks = ids.joinToString(",") { "?" }
        val out = ArrayList<String>()
        readableDatabase.rawQuery(
            """SELECT DISTINCT z.recipient FROM zaps z LEFT JOIN providers p ON p.pubkey=z.recipient
               WHERE z.target IN ($marks) AND (p.pubkey IS NULL OR p.checked_at < ?)""",
            ids.toTypedArray() + (now - PROVIDER_KEEP_S).toString(),
        ).use { while (it.moveToNext()) out += it.getString(0) }
        return out
    }

    /** Remembers which Nostr key a lightning address signs its zap receipts with. */
    fun setProvider(pubkey: String, nostrPubkey: String?, now: Long) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO providers(pubkey, nostr_pubkey, checked_at) VALUES(?,?,?)",
            arrayOf(pubkey, nostrPubkey, now),
        )
    }

    /** The last check of someone's Nostr address (NIP-05): whether it was theirs, and when. Null if never checked. */
    fun addressCheck(pubkey: String, address: String): Pair<Boolean, Long>? =
        readableDatabase.rawQuery("SELECT theirs, checked_at FROM addresses WHERE pubkey=? AND address=?", arrayOf(pubkey, address)).use {
            if (it.moveToFirst()) (it.getInt(0) == 1) to it.getLong(1) else null
        }

    /** Remembers a check of someone's Nostr address, so their site isn't asked at every start. */
    fun setAddressCheck(pubkey: String, address: String, theirs: Boolean, at: Long) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO addresses(pubkey, address, theirs, checked_at) VALUES(?,?,?,?)",
            arrayOf<Any>(pubkey, address, if (theirs) 1 else 0, at),
        )
    }

    /** Notes that a lightning address couldn't be asked: what was known stays, and it's asked again in an hour. */
    fun retryProvider(pubkey: String, now: Long) {
        writableDatabase.execSQL(
            """INSERT INTO providers(pubkey, nostr_pubkey, checked_at) VALUES(?, NULL, ?)
               ON CONFLICT(pubkey) DO UPDATE SET checked_at=excluded.checked_at""",
            arrayOf<Any>(pubkey, now - PROVIDER_KEEP_S + 3600),
        )
    }

    /**
     * Your notifications, newest first, leaving out muted people. With [unreadSince], only those from
     * after it that haven't been opened. What they're about is looked up for all of them at once, as
     * this runs whenever something is stored. Anything dated in the future is left out until then:
     * anyone can write any date, and it would sit above everything real for as long as it said.
     */
    fun alerts(me: String, muted: Set<String>, limit: Int, unreadSince: Long? = null): List<Alert> {
        // Written into the query, as it can hold more people than a query takes arguments. Only keys get in.
        val unmuted = muted.filter(Hex::isKey).let { if (it.isEmpty()) "" else it.joinToString("','", " AND pubkey NOT IN ('", "')") }
        val unread = if (unreadSince == null) "" else " AND created_at > $unreadSince AND id NOT IN (SELECT key FROM reads)"
        val found = events(
            """SELECT $COLUMNS FROM events WHERE id IN (SELECT id FROM refs WHERE name='p' AND value=?)
               AND pubkey != ? AND created_at <= ${nowSeconds() + AHEAD_S}$unmuted$unread ORDER BY created_at DESC LIMIT ?""",
            arrayOf(me, me, limit.toString()),
        )
        if (found.isEmpty()) return emptyList()
        val zaps = if (found.any { it.kind == Kind.ZAP_RECEIPT }) zapsTo(me) else emptyMap()
        val posts = eventsById(found.flatMap(::relatedIds).filter(Hex::isKey).toSet()).associateBy { it.id }
        return found.mapNotNull { e ->
            val zap = zaps[e.id]
            if (e.kind == Kind.ZAP_RECEIPT && (zap == null || zap.first in muted)) return@mapNotNull null
            val quoted = e.tags.filter { tag -> tag.size > 1 && tag[0] == "q" }
            Alert(
                e, zap?.first ?: e.pubkey, zap?.second ?: 0, zap?.third.orEmpty(), me,
                post = subjectId(e)?.let(posts::get) ?: subjectByAddress(e),
                rootAuthor = threadRef(e).root?.let(posts::get)?.pubkey,
                quotesMe = quoted.any { tag -> tag.getOrNull(3) == me || posts[tag[1]]?.pubkey == me || tag[1].split(':').getOrNull(1) == me },
            )
        }
    }

    /** Checked zaps to someone, by receipt: who sent it, how much, and what they wrote. */
    private fun zapsTo(pubkey: String): Map<String, Triple<String, Long, String>> {
        val out = HashMap<String, Triple<String, Long, String>>()
        readableDatabase.rawQuery(
            """SELECT z.receipt, z.sender, z.msats, z.comment FROM zaps z JOIN providers p
               ON p.pubkey=z.recipient AND p.nostr_pubkey=z.provider WHERE z.recipient=?""",
            arrayOf(pubkey),
        ).use { while (it.moveToNext()) out[it.getString(0)] = Triple(it.getString(1), it.getLong(2), it.getString(3)) }
        return out
    }

    /** The posts a notification is about: what it answers, its thread's start, and any it quotes. */
    private fun relatedIds(e: Event): List<String> = listOfNotNull(subjectId(e), threadRef(e).root) + e.tags.values("q")

    /** The id of the post a reply answers, or a reaction, boost or zap is for. */
    private fun subjectId(e: Event): String? = when (e.kind) {
        Kind.REACTION, Kind.REPOST, Kind.GENERIC_REPOST, Kind.ZAP_RECEIPT -> e.tags.values("e").lastOrNull()
        else -> threadRef(e).parent
    }

    /** The post an event is about by its address, for ones whose id has changed since. */
    private fun subjectByAddress(e: Event): Event? = parentAddresses(e).firstNotNullOfOrNull { named ->
        named.split(':', limit = 3).takeIf { it.size == 3 }?.let { (kind, author, d) -> kind.toIntOrNull()?.let { address(it, author, d) } }
    }

    /** The post a reply answers, or a reaction, boost or zap is for, if it's stored. */
    fun subject(e: Event): Event? = subjectId(e)?.let(::event) ?: subjectByAddress(e)

    /** What has been opened: note ids for alerts, and "room:" keys up to a time for conversations. */
    fun markRead(key: String, at: Long) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO reads(key, at) VALUES(?, MAX(?, COALESCE((SELECT at FROM reads WHERE key=?), 0)))",
            arrayOf<Any>(key, at, key),
        )
    }

    /** Forgets what was read: in conversations, or in notifications. */
    fun clearReads(rooms: Boolean) {
        writableDatabase.execSQL("DELETE FROM reads WHERE key ${if (rooms) "" else "NOT "}LIKE 'room:%'")
    }

    /** Our own reaction events on a note, so that a second tap can take them back. */
    fun myReactions(target: String, me: String): List<Event> = events(
        """SELECT $COLUMNS FROM events WHERE kind=7 AND pubkey=? AND id IN
           (SELECT id FROM refs WHERE name='e' AND value=?)""",
        arrayOf(me, target),
    )

    /** Your own boosts of a post (NIP-18). */
    fun myBoosts(target: String, me: String): List<Event> = events(
        """SELECT $COLUMNS FROM events WHERE kind IN (${Kind.REPOST},${Kind.GENERIC_REPOST}) AND pubkey=? AND id IN
           (SELECT id FROM refs WHERE name='e' AND value=?)""",
        arrayOf(me, target),
    )

    /** True if this gift wrap was already opened. */
    fun hasWrap(id: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM wraps WHERE id=?", arrayOf(id)).use { it.moveToFirst() }

    /** Remembers that a gift wrap was opened, and its time; a time is filled in if it was missing. */
    fun addWrap(id: String, createdAt: Long = 0) {
        writableDatabase.execSQL("INSERT OR IGNORE INTO wraps(id, created_at) VALUES(?, ?)", arrayOf(id, createdAt))
        if (createdAt > 0) writableDatabase.execSQL("UPDATE wraps SET created_at=? WHERE id=? AND created_at=0", arrayOf(createdAt, id))
    }

    /**
     * Stored events of [kinds] that tag [pubkey], from [since] on, as time and id: what the
     * notifications filter matches here, for comparing with a relay (NIP-77).
     */
    fun taggedSince(pubkey: String, kinds: Collection<Int>, since: Long): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        readableDatabase.rawQuery(
            """SELECT DISTINCT e.created_at, e.id FROM refs r JOIN events e ON e.id = r.id
               WHERE r.name = 'p' AND r.value = ? AND e.created_at >= ? AND e.kind IN (${kinds.joinToString(",")})""",
            arrayOf(pubkey, since.toString()),
        ).use {
            while (it.moveToNext()) out += it.getLong(0) to it.getString(1)
        }
        return out
    }

    /** The gift wraps opened from [since] on, as time and id, for comparing with a relay (NIP-77). */
    fun wrapsSince(since: Long): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        readableDatabase.rawQuery("SELECT created_at, id FROM wraps WHERE created_at >= ?", arrayOf(since.toString())).use {
            while (it.moveToNext()) out += it.getLong(0) to it.getString(1)
        }
        return out
    }

    /** Stores a private message, keeping its reply link if one turns up later. */
    fun addDm(dm: Dm) {
        val values = ContentValues(5).apply {
            put("id", dm.id)
            put("room", dm.room)
            put("sender", dm.sender)
            put("created_at", dm.createdAt)
            put("content", dm.content)
            put("file", dm.file?.let(::fileToJson))
            put("reply_to", dm.replyTo)
        }
        writableDatabase.insertWithOnConflict("dms", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        // A message read again (as when older chats are reopened) may now know what it replies to.
        dm.replyTo?.let { writableDatabase.execSQL("UPDATE dms SET reply_to=? WHERE id=? AND reply_to IS NULL", arrayOf(it, dm.id)) }
    }

    /** Stores a reaction to a private message. */
    fun addDmReaction(room: String, reaction: DmReaction) {
        val values = ContentValues(6).apply {
            put("id", reaction.id)
            put("room", room)
            put("target", reaction.target)
            put("sender", reaction.sender)
            put("content", reaction.content)
            put("created_at", reaction.createdAt)
        }
        writableDatabase.insertWithOnConflict("dm_reactions", null, values, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Reactions in a chat, by the message they're on, without those from [muted] people. */
    fun dmReactions(room: String, muted: Set<String> = emptySet()): Map<String, List<DmReaction>> {
        val out = HashMap<String, MutableList<DmReaction>>()
        readableDatabase.rawQuery(
            "SELECT id, target, sender, content, created_at FROM dm_reactions WHERE room=?${without("sender", muted)} ORDER BY created_at",
            arrayOf(room),
        ).use {
            while (it.moveToNext()) {
                val r = DmReaction(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getLong(4))
                out.getOrPut(r.target) { ArrayList() } += r
            }
        }
        return out
    }

    /** Forgets which gift wraps were opened, so they are all read again. */
    fun forgetOpenedWraps() {
        writableDatabase.execSQL("DELETE FROM wraps")
    }

    /**
     * A condition leaving out these people. They're written into the query, as there can be more than
     * it takes arguments; only real keys get in.
     */
    private fun without(column: String, people: Set<String>): String =
        people.filter(Hex::isKey).let { if (it.isEmpty()) "" else it.joinToString("','", " AND $column NOT IN ('", "')") }

    /** Your conversations, newest first, as they'd be without anything from [muted] people. */
    fun rooms(me: String, muted: Set<String> = emptySet()): List<Room> {
        val out = ArrayList<Room>()
        readableDatabase.rawQuery(
            """SELECT d.id, d.room, d.sender, d.created_at, d.content, d.file, d.reply_to, s.subject FROM dms d
               JOIN (SELECT room, MAX(created_at) AS t FROM dms WHERE 1${without("sender", muted)} GROUP BY room) m
               ON m.room=d.room AND m.t=d.created_at LEFT JOIN room_subjects s ON s.room=d.room
               WHERE 1${without("d.sender", muted)} GROUP BY d.room ORDER BY d.created_at DESC""",
            null,
        ).use {
            while (it.moveToNext()) {
                val dm = it.dm()
                if (!isRoom(dm.room)) continue
                val others = dm.room.split(',').filter { p -> p != me }
                if (others.isNotEmpty() && muted.containsAll(others)) continue
                out += Room(dm.room, others, dm, it.getString(7))
            }
        }
        return out
    }

    /**
     * Names a conversation (NIP-17 `subject`), unless a newer name is already kept: messages arrive
     * in any order, and the newest subject is the one that counts.
     */
    fun setRoomSubject(room: String, subject: String, at: Long) {
        writableDatabase.execSQL(
            """INSERT INTO room_subjects(room, subject, at) VALUES(?, ?, ?)
               ON CONFLICT(room) DO UPDATE SET subject=excluded.subject, at=excluded.at WHERE excluded.at >= room_subjects.at""",
            arrayOf(room, subject, at),
        )
    }

    /** A conversation's name, if it has one. */
    fun roomSubject(room: String): String? =
        readableDatabase.rawQuery("SELECT subject FROM room_subjects WHERE room=?", arrayOf(room)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    /** The latest messages in a conversation, newest first, without those from [muted] people. */
    fun messages(room: String, limit: Int, muted: Set<String> = emptySet()): List<Dm> {
        val out = ArrayList<Dm>()
        readableDatabase.rawQuery(
            "SELECT id, room, sender, created_at, content, file, reply_to FROM dms WHERE room=?${without("sender", muted)} ORDER BY created_at DESC LIMIT ?",
            arrayOf(room, limit.toString()),
        ).use {
            while (it.moveToNext()) out += it.dm()
        }
        return out
    }

    /** Unread messages for each conversation, counting from when it was last opened, without those from [muted] people. */
    fun unreadRooms(me: String, since: Long, muted: Set<String> = emptySet()): Map<String, Int> {
        val out = HashMap<String, Int>()
        readableDatabase.rawQuery(
            """SELECT d.room, COUNT(*) FROM dms d LEFT JOIN reads r ON r.key='room:' || d.room
               WHERE d.sender != ? AND d.created_at > ? AND d.created_at > COALESCE(r.at, 0)${without("d.sender", muted)} GROUP BY d.room""",
            arrayOf(me, since.toString()),
        ).use { while (it.moveToNext()) if (isRoom(it.getString(0))) out[it.getString(0)] = it.getInt(1) }
        return out
    }

    /**
     * People whose stored profile matches the search: those you follow first, then those whose name
     * starts with it, as a common word is in the profiles of many strangers.
     */
    fun searchProfiles(query: String, limit: Int): List<Event> {
        val text = query.replace("%", "").replace("_", "")
        return events(
            """SELECT $COLUMNS FROM events WHERE kind=0 AND content LIKE ?
               ORDER BY pubkey IN (SELECT pubkey FROM follows) DESC, (content LIKE ? OR content LIKE ?) DESC, created_at DESC LIMIT ?""",
            // "name" and "display_name", with or without a space after the colon.
            arrayOf("%$text%", "%name\":\"$text%", "%name\": \"$text%", limit.toString()),
        )
    }

    /** Keeps a signed event that no relay has taken yet, with the relays it's meant for. */
    fun queueOutgoing(event: Event, relays: Set<String>, now: Long) {
        val values = ContentValues(4).apply {
            put("id", event.id)
            put("json", event.toJson())
            put("relays", relays.joinToString(" "))
            put("added_at", now)
        }
        writableDatabase.insertWithOnConflict("outbox", null, values, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Events waiting to be sent, oldest first, each with its relays. */
    fun outgoing(): List<Pair<Event, Set<String>>> {
        val out = ArrayList<Pair<Event, Set<String>>>()
        readableDatabase.rawQuery("SELECT json, relays FROM outbox ORDER BY added_at", null).use {
            while (it.moveToNext()) {
                val event = Event.parse(it.getString(0)) ?: continue
                out += event to it.getString(1).split(' ').filter(String::isNotBlank).toSet()
            }
        }
        return out
    }

    /** How many events are waiting to be sent. */
    fun outgoingCount(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM outbox", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** Takes an event out of the outbox, once sent. */
    fun removeOutgoing(id: String) {
        writableDatabase.delete("outbox", "id=?", arrayOf(id))
    }

    /** Events waiting since before [time]. */
    fun outgoingBefore(time: Long): List<Event> {
        val out = ArrayList<Event>()
        readableDatabase.rawQuery("SELECT json FROM outbox WHERE added_at < ?", arrayOf(time.toString())).use {
            while (it.moveToNext()) Event.parse(it.getString(0))?.let(out::add)
        }
        return out
    }

    /** Takes an event out of the cache, as if it had never come. */
    fun forget(id: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM notes_fts WHERE docid IN (SELECT rowid FROM events WHERE kind=1 AND id=?)", arrayOf(id))
            db.delete("refs", "id=?", arrayOf(id))
            db.delete("events", "id=?", arrayOf(id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Gives up on events waiting since before [time]; returns how many were dropped. */
    fun dropOutgoingBefore(time: Long): Int = writableDatabase.delete("outbox", "added_at < ?", arrayOf(time.toString()))

    /**
     * Keeps the cache bounded. Past the newest [keep] events, ordinary events are dropped: posts,
     * pictures, videos, reactions, boosts and zap receipts. Your own events, your bookmarks ([saved],
     * as private ones can't be read here, and public ones),
     * deletions, and profiles and lists (which replace themselves) always stay. Posts by people you
     * follow stay for [followDays] days, then go too, so the cache can't grow without end.
     */
    fun prune(me: String?, keep: Int, followDays: Int = 90, saved: Collection<String> = emptyList()) {
        val db = writableDatabase
        val cutoff = db.rawQuery(
            "SELECT created_at FROM events ORDER BY created_at DESC LIMIT 1 OFFSET ?",
            arrayOf(keep.toString()),
        ).use { if (it.moveToFirst()) it.getLong(0) else return }
        val followCutoff = minOf(cutoff, System.currentTimeMillis() / 1000 - followDays * 86400L)
        // Written into the query, as there can be more than a query takes arguments. Only ids get in.
        val bookmarks = (me?.let { latest(it, Kind.BOOKMARKS) }?.tags?.values("e").orEmpty() + saved).filter(Hex::isKey)
        val keepMarks = if (bookmarks.isEmpty()) "" else bookmarks.joinToString("','", "AND id NOT IN ('", "')")
        // Regular events only: kinds 0 and 3 replace themselves, and deletions must stay to keep
        // deleted posts from coming back.
        val condition = """created_at < ? AND kind < 10000 AND kind NOT IN (0, 3, 5) AND pubkey != ? $keepMarks
            AND (created_at < ? OR pubkey NOT IN (SELECT pubkey FROM follows))"""
        val args = arrayOf(cutoff.toString(), me ?: "", followCutoff.toString())
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM notes_fts WHERE docid IN (SELECT rowid FROM events WHERE kind=1 AND $condition)", args)
            db.execSQL("DELETE FROM refs WHERE id IN (SELECT id FROM events WHERE $condition)", args)
            db.execSQL("DELETE FROM events WHERE $condition", args)
            // Zap totals for posts that are gone aren't needed; zaps to or from you stay.
            db.execSQL(
                "DELETE FROM zaps WHERE created_at < ? AND recipient != ? AND sender != ? AND target NOT IN (SELECT id FROM events)",
                arrayOf(cutoff.toString(), me ?: "", me ?: ""),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Keeps what replaces itself bounded too: past the newest [keep] stored, profiles, lists and
     * articles by people you don't follow go, longest stored first. They're fetched again if needed.
     * Yours, those by [spare], like the people you chat with, and [saved] posts stay.
     */
    fun pruneStrangers(me: String, keep: Int, spare: Collection<String> = emptyList(), saved: Collection<String> = emptyList()) {
        /** A condition leaving out these keys. They're written into the query, so only real ones get in. */
        fun without(column: String, keys: Collection<String>) =
            keys.filter(Hex::isKey).let { if (it.isEmpty()) "" else it.joinToString("','", " AND $column NOT IN ('", "')") }
        val stranger = "(kind IN (0, 3) OR kind >= 10000) AND pubkey != ? AND pubkey NOT IN (SELECT pubkey FROM follows)" +
            without("pubkey", spare) + without("id", saved)
        val db = writableDatabase
        // Rows are numbered as they're stored, so the number says how long ago that was.
        val last = db.rawQuery("SELECT rowid FROM events WHERE $stranger ORDER BY rowid DESC LIMIT 1 OFFSET ?", arrayOf(me, keep.toString()))
            .use { if (it.moveToFirst()) it.getLong(0) else return }
        val args = arrayOf(me, last.toString())
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM refs WHERE id IN (SELECT id FROM events WHERE $stranger AND rowid <= ?)", args)
            db.execSQL("DELETE FROM events WHERE $stranger AND rowid <= ?", args)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Gives space back to the phone. Android's SQLite already trims the file as rows are deleted
     * (auto-vacuum), so this is a safety net: when at least [minFree] bytes still sit unused inside
     * the file, it's rebuilt without them (VACUUM). Returns how many bytes that saved, or 0 when it
     * wasn't worth doing.
     */
    fun compactIfWasteful(minFree: Long = 8L * 1024 * 1024): Long {
        val db = writableDatabase
        val pageSize = db.rawQuery("PRAGMA page_size", null).use { if (it.moveToFirst()) it.getLong(0) else 4096L }
        val freePages = db.rawQuery("PRAGMA freelist_count", null).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        if (freePages * pageSize < minFree) return 0
        val file = java.io.File(db.path)
        val log = java.io.File(db.path + "-wal")
        // Recent writes may still sit in the write-ahead log; fold them in first so sizes compare fairly.
        checkpoint(db)
        val before = file.length() + log.length()
        db.execSQL("VACUUM")
        // The rebuild passes through the log too; empty it so that space comes back as well.
        checkpoint(db)
        return (before - file.length() - log.length()).coerceAtLeast(0)
    }

    /** Moves everything in the write-ahead log into the database file and empties the log. */
    private fun checkpoint(db: SQLiteDatabase) {
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
    }

    /** Deletes everything stored, as on signing out. */
    fun clearAll() {
        writableDatabase.execSQL("DELETE FROM reads")
        val db = writableDatabase
        for (table in listOf("refs", "zaps", "providers", "dms", "dm_reactions", "room_subjects", "wraps", "follows", "trusted", "outbox", "addresses", "events")) db.delete(table, null, null)
        db.execSQL("INSERT INTO notes_fts(notes_fts) VALUES('rebuild')")
    }

    private companion object {
        /** The most bytes of text an event may have, leaving room for the rest of its row. */
        const val MAX_ROW = 1_900_000

        /** How long a lightning address's zap key is trusted before it's asked for again. */
        /** How far ahead of this phone's clock a notification may be dated, as clocks differ. */
        const val AHEAD_S = 15 * 60L
        const val PROVIDER_KEEP_S = 7 * 86400L
        const val COLUMNS = "id, pubkey, created_at, kind, tags, content, sig"
        /** Kinds shown as posts in feeds: notes, boosts, pictures, videos, polls, articles, highlights and voice messages. */
        const val POST_KINDS = "1,6,20,21,22,1068,1222,9802,30023,34235,34236"
        /** A profile's posts: everything above, plus their comments and boosts of anything. */
        const val AUTHOR_KINDS = "$POST_KINDS,16,1111,1244"
        /** Kinds that answer a post: notes, comments and voice replies. */
        const val REPLY_KINDS = "1,1111,1244"
        const val THREAD_KINDS = "1,20,21,22,1068,1111,1222,1244,9802,30023,34235,34236"

        val NOTIFYING = setOf(Kind.NOTE, Kind.COMMENT, Kind.VOICE_REPLY, Kind.HIGHLIGHT, Kind.REPOST, Kind.GENERIC_REPOST, Kind.REACTION, Kind.ZAP_RECEIPT)
    }
}

/** The key a conversation is stored under: its members, sorted. */
fun roomKey(members: Set<String>) = members.sorted().joinToString(",")

/** True if everyone in this room is a real key. Older versions stored whatever a message named. */
private fun isRoom(key: String) = key.split(',').all(Hex::isKey)

/** True if this is a 64-character hex key. */
fun isHexKey(s: String?) = Hex.isKey(s)
