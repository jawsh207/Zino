/*
 * Nostr events and the things around them: the event kinds Zino knows, tags, the exact JSON and id
 * rules from NIP-01, drafts before signing, filters for asking relays, and the Signer interface
 * with its two simplest forms, a key kept on the phone and a read-only account.
 */
package app.struthio.nostr.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * The event kinds Zino reads or writes, by name, and which ranges of kinds replace older versions.
 */
object Kind {
    const val METADATA = 0
    const val NOTE = 1
    const val FOLLOWS = 3
    const val DELETION = 5
    const val REPOST = 6
    const val REACTION = 7
    const val SEAL = 13
    const val DM = 14
    const val FILE_DM = 15
    const val GENERIC_REPOST = 16
    const val POLL_VOTE = 1018
    const val GIFT_WRAP = 1059
    const val POLL = 1068
    const val COMMENT = 1111
    const val REPORT = 1984
    const val ZAP_REQUEST = 9734
    const val ZAP_RECEIPT = 9735
    const val MUTES = 10000
    const val RELAYS = 10002
    const val SEARCH_RELAYS = 10007
    const val DM_RELAYS = 10050
    const val BOOKMARKS = 10003
    const val MEDIA_SERVERS = 10063
    const val NWC_INFO = 13194
    const val AUTH = 22242
    const val BLOSSOM_AUTH = 24242
    const val NWC_REQUEST = 23194
    const val NWC_RESPONSE = 23195

    /** NIP-68 picture post. */
    const val PICTURE = 20

    /** NIP-71 video posts: normal and short, each also in an editable (addressable) form. */
    const val VIDEO = 21
    const val SHORT_VIDEO = 22
    const val EDITABLE_VIDEO = 34235
    const val EDITABLE_SHORT_VIDEO = 34236

    /** NIP-23 article. */
    const val ARTICLE = 30023

    /** NIP-38 user status. */
    const val STATUS = 30315

    /** NIP-39 linked accounts. */
    const val IDENTITIES = 10011

    /** NIP-A3 payment addresses. */
    const val PAYMENT_TARGETS = 10133

    /** NIP-62 request to vanish. */
    const val VANISH = 62

    /** NIP-46 remote signing messages. */
    const val NOSTR_CONNECT = 24133

    /** NIP-78 app data: Zino keeps the settings that follow an account here. */
    const val APP_DATA = 30078

    /** NIP-A0 voice message: a short recording, its address as the content. */
    const val VOICE = 1222

    /** NIP-A0 voice reply, tagged like a NIP-22 comment. */
    const val VOICE_REPLY = 1244

    /** NIP-84 highlight: a passage someone marked in a post, an article or a web page. */
    const val HIGHLIGHT = 9802

    /** NIP-37 draft: an unsigned event of another kind, encrypted to yourself. */
    const val DRAFT = 31234

    /** NIP-51 follow set: a named group of people. */
    const val FOLLOW_SET = 30000

    /** NIP-51 interest set: a named group of hashtags. */
    const val INTEREST_SET = 30015

    /** NIP-51 interests: the hashtags you follow. */
    const val INTERESTS = 10015

    /** NIP-51 follow pack: a named group of people, made to be shared. */
    const val FOLLOW_PACK = 39089

    /** The named lists other people can share and you can follow. */
    val SETS = listOf(FOLLOW_SET, FOLLOW_PACK, INTEREST_SET)

    /** NIP-37 private relays: where drafts go, the list itself encrypted to yourself. */
    const val PRIVATE_RELAYS = 10013

    /** An app's page in Zapstore. Zino doesn't draw it, but people comment on it. */
    const val APP_LISTING = 32267

    val VIDEOS = setOf(VIDEO, SHORT_VIDEO, EDITABLE_VIDEO, EDITABLE_SHORT_VIDEO)

    /** Kinds tagged as NIP-22 comments: comments themselves and voice replies (NIP-A0). */
    val COMMENTS = setOf(COMMENT, VOICE_REPLY)

    /** NIP-89: someone's pick of an app for a kind. */
    const val HANDLER_PICK = 31989

    /** NIP-89: an app saying which kinds it can open, and how. */
    const val HANDLER_INFO = 31990

    /** Everything that shows as a post of its own in feeds. */
    val POSTS = listOf(NOTE, POLL, PICTURE, VIDEO, SHORT_VIDEO, EDITABLE_VIDEO, EDITABLE_SHORT_VIDEO, ARTICLE, HIGHLIGHT, VOICE)

    /**
     * Kinds that speak to the people they tag, so they're also sent to those people's inboxes. Mute
     * lists, follow lists and reports only name people, who shouldn't be handed them.
     */
    val ADDRESSED: Set<Int> = (POSTS + COMMENTS + listOf(REPOST, GENERIC_REPOST, REACTION)).toSet()

    /** Kinds Zino draws itself; anything else gets an "Open in another app" button (NIP-89). */
    val DRAWN: Set<Int> = (POSTS + COMMENTS + listOf(REPOST, GENERIC_REPOST)).toSet()

    /** Kinds where only the newest event per author counts, like profiles and follow lists. */
    fun isReplaceable(kind: Int) = kind == METADATA || kind == FOLLOWS || kind in 10000..19999
    /** Kinds where only the newest event per author and `d` tag counts, like articles. */
    fun isAddressable(kind: Int) = kind in 30000..39999
    /** Kinds relays pass on but don't keep, like sign-in challenges and remote-signer messages. */
    fun isEphemeral(kind: Int) = kind in 20000..29999
}

typealias Tags = List<List<String>>

/** The first tag with this name that has a value. */
fun Tags.first(name: String): List<String>? = firstOrNull { it.size >= 2 && it[0] == name }
/** The value of the first tag with this name. */
fun Tags.value(name: String): String? = first(name)?.get(1)
/** The values of every tag with this name. */
fun Tags.values(name: String): List<String> = filter { it.size >= 2 && it[0] == name }.map { it[1] }

/** JSON string escaping exactly as NIP-01 prescribes for event ids. */
private fun StringBuilder.jsonString(value: String) {
    append('"')
    for (c in value) {
        when (c) {
            '\n' -> append("\\n")
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
        }
    }
    append('"')
}

/** Writes tags as a JSON array of string arrays. */
private fun StringBuilder.jsonTags(tags: Tags) {
    append('[')
    tags.forEachIndexed { i, tag ->
        if (i > 0) append(',')
        append('[')
        tag.forEachIndexed { j, v ->
            if (j > 0) append(',')
            jsonString(v)
        }
        append(']')
    }
    append(']')
}

/** A string as a quoted JSON value. */
fun quoteJson(value: String) = StringBuilder().apply { jsonString(value) }.toString()

/** Tags as JSON. */
fun tagsToJson(tags: Tags) = StringBuilder().apply { jsonTags(tags) }.toString()

/** Tags from JSON, keeping only entries that are arrays of strings. */
fun parseTags(array: JSONArray?): Tags {
    if (array == null) return emptyList()
    return List(array.length()) { i ->
        val tag = array.optJSONArray(i)
        if (tag == null) emptyList() else List(tag.length()) { j -> tag.optString(j) }
    }
}

/** An event's id: the SHA-256 of its fields serialised exactly as NIP-01 says. */
fun computeEventId(pubkey: String, createdAt: Long, kind: Int, tags: Tags, content: String): String {
    val json = StringBuilder(content.length + 128).apply {
        append("[0,")
        jsonString(pubkey)
        append(',').append(createdAt).append(',').append(kind).append(',')
        jsonTags(tags)
        append(',')
        jsonString(content)
        append(']')
    }
    return Hex.encode(sha256(json.toString().toByteArray()))
}

/** An event template: not yet signed. The id is what a rumor carries too. */
class Draft(
    val pubkey: String,
    val createdAt: Long,
    val kind: Int,
    val tags: Tags,
    val content: String,
) {
    val id: String by lazy { computeEventId(pubkey, createdAt, kind, tags, content) }

    /**
     * The draft as unsigned event JSON, as sent to a remote signer or sealed inside a private
     * message.
     */
    fun toJson(): String = StringBuilder(content.length + 256).apply {
        append("{\"id\":\"").append(id).append("\",\"pubkey\":\"").append(pubkey)
        append("\",\"created_at\":").append(createdAt).append(",\"kind\":").append(kind).append(",\"tags\":")
        jsonTags(tags)
        append(",\"content\":")
        jsonString(content)
        append('}')
    }.toString()
}

/** A signed Nostr event, as relays send it. */
class Event(
    val id: String,
    val pubkey: String,
    val createdAt: Long,
    val kind: Int,
    val tags: Tags,
    val content: String,
    val sig: String,
) {
    /** The event as JSON, as relays expect it. */
    fun toJson(): String = StringBuilder(content.length + 400).apply {
        append("{\"id\":\"").append(id).append("\",\"pubkey\":\"").append(pubkey)
        append("\",\"created_at\":").append(createdAt).append(",\"kind\":").append(kind).append(",\"tags\":")
        jsonTags(tags)
        append(",\"content\":")
        jsonString(content)
        append(",\"sig\":\"").append(sig).append("\"}")
    }.toString()

    /** True if the id matches the event's contents. */
    fun hasValidId() = computeEventId(pubkey, createdAt, kind, tags, content) == id

    /** True if the signature is the author's, over this id. */
    fun hasValidSignature() = try {
        Keys.verify(Hex.decode(sig), Hex.decode(id), Hex.decode(pubkey))
    } catch (_: Exception) {
        false
    }

    /** True if both the id and the signature check out. Events failing this are dropped. */
    fun isValid() = hasValidId() && hasValidSignature()

    /** True if the event's NIP-40 `expiration` time has passed. */
    fun isExpired(now: Long = nowSeconds()) =
        tags.value("expiration")?.toLongOrNull()?.let { it <= now } ?: false

    companion object {
        /** An event from relay JSON, or null if a field is missing or the wrong type. */
        fun parse(o: JSONObject): Event? = try {
            val id = o.getString("id")
            val pubkey = o.getString("pubkey")
            val sig = o.getString("sig")
            if (Hex.isKey(id) && Hex.isKey(pubkey) && sig.length == 128) {
                Event(id, pubkey, o.getLong("created_at"), o.getInt("kind"), parseTags(o.getJSONArray("tags")), o.getString("content"), sig)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }

        /** An event from JSON text, or null if it isn't one. */
        fun parse(json: String): Event? = try {
            parse(JSONObject(json))
        } catch (_: Exception) {
            null
        }

        /** An unsigned event (a "rumor") from inside a private message, as a draft. */
        fun parseRumor(json: String): Draft? = try {
            val o = JSONObject(json)
            Draft(o.getString("pubkey"), o.getLong("created_at"), o.getInt("kind"), parseTags(o.getJSONArray("tags")), o.getString("content"))
        } catch (_: Exception) {
            null
        }
    }
}

/** The current time in seconds, as Nostr timestamps use. */
fun nowSeconds() = System.currentTimeMillis() / 1000

/**
 * What to ask a relay for: any mix of ids, authors, kinds, tags, a time window, a limit and a
 * search.
 */
class Filter(
    val ids: Collection<String>? = null,
    val authors: Collection<String>? = null,
    val kinds: Collection<Int>? = null,
    val tags: Map<String, Collection<String>> = emptyMap(),
    val since: Long? = null,
    val until: Long? = null,
    val limit: Int? = null,
    val search: String? = null,
) {
    // Looked up for every event that comes in, and there can be hundreds of authors.
    private val idSet by lazy { ids?.toHashSet() }
    private val authorSet by lazy { authors?.toHashSet() }

    /**
     * True if an event is what this asks for. Times aren't looked at, as clocks differ, and neither is
     * a search, as only the relay knows what it matched. Hashtags may differ in letter case.
     */
    fun matches(e: Event): Boolean =
        idSet?.contains(e.id) != false && authorSet?.contains(e.pubkey) != false && kinds?.contains(e.kind) != false &&
            tags.all { (name, values) ->
                val found = e.tags.filter { it.size > 1 && it[0] == name }.map { it[1] }
                // An address with an empty name can be written without the tag.
                (name == "d" && found.isEmpty() && "" in values) ||
                    found.any { value -> value in values || (name == "t" && values.any { it.equals(value, ignoreCase = true) }) }
            }

    /** The filter as JSON, leaving out whatever isn't set. */
    fun toJson(): String = StringBuilder("{").apply {
        var first = true
        /** Writes a field name, with a comma before it if it isn't the first. */
        fun key(name: String) {
            if (!first) append(',')
            first = false
            jsonString(name)
            append(':')
        }
        /** Writes a field holding a list of strings. */
        fun strings(name: String, values: Collection<String>) {
            key(name)
            append('[')
            values.forEachIndexed { i, v ->
                if (i > 0) append(',')
                jsonString(v)
            }
            append(']')
        }
        ids?.let { strings("ids", it) }
        authors?.let { strings("authors", it) }
        kinds?.let {
            key("kinds")
            append(it.joinToString(",", "[", "]"))
        }
        tags.forEach { (name, values) -> strings("#$name", values) }
        since?.let { key("since"); append(it) }
        until?.let { key("until"); append(it) }
        limit?.let { key("limit"); append(it) }
        search?.let { key("search"); jsonString(it) }
        append('}')
    }.toString()
}

/** Signs and encrypts on behalf of the user: with a local key or an external NIP-55 signer. */
interface Signer {
    val pubkey: String

    /** [background] means no prompt may be shown; a signer that needs one throws instead. */
    suspend fun sign(draft: Draft, background: Boolean = false): Event
    /** Encrypts text to [peer] with NIP-44. [background] means no prompt may be shown, as for [sign]. */
    suspend fun nip44Encrypt(plaintext: String, peer: String, background: Boolean = false): String

    /** [background] means no prompt may be shown; a signer that needs one throws instead. */
    suspend fun nip44Decrypt(payload: String, peer: String, background: Boolean = true): String
}

/**
 * Signing with a private key kept on the phone. Conversation keys are remembered, as working them
 * out is slow.
 */
class LocalSigner(private val secret: ByteArray) : Signer {
    override val pubkey: String = Keys.publicKey(secret)
    private val conversations = object : LinkedHashMap<String, ByteArray>(64, 0.75f, true) {
        /** Keeps the most recent ones: every gift wrap comes from a new key, never seen again. */
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 256
    }

    /** The NIP-44 key shared with [peer], worked out once and then remembered. */
    private fun conversation(peer: String): ByteArray = synchronized(conversations) {
        conversations.getOrPut(peer) { Nip44.conversationKey(secret, peer) }
    }

    /** Signs a draft at once; there's nothing to wait for with a key on the phone. */
    fun signNow(draft: Draft): Event {
        require(draft.pubkey == pubkey)
        val sig = Hex.encode(Keys.sign(Hex.decode(draft.id), secret))
        return Event(draft.id, draft.pubkey, draft.createdAt, draft.kind, draft.tags, draft.content, sig)
    }

    /** Signs with the key on the phone. */
    override suspend fun sign(draft: Draft, background: Boolean) = signNow(draft)
    /** Encrypts to [peer] with the key on the phone. */
    override suspend fun nip44Encrypt(plaintext: String, peer: String, background: Boolean) = Nip44.encrypt(plaintext, conversation(peer))
    /** Decrypts from [peer] with the key on the phone. */
    override suspend fun nip44Decrypt(payload: String, peer: String, background: Boolean) = Nip44.decrypt(payload, conversation(peer))
}

/** Signed in with an npub: everything can be read, nothing can be signed. */
class ReadOnlySigner(override val pubkey: String) : Signer {
    /** The answer to anything that needs the private key. */
    private fun refuse(): Nothing = throw IllegalStateException(words("This account is read-only. Sign in with your private key or a signer app."))
    /** Read-only: can't sign. */
    override suspend fun sign(draft: Draft, background: Boolean): Event = refuse()
    /** Read-only: can't encrypt. */
    override suspend fun nip44Encrypt(plaintext: String, peer: String, background: Boolean): String = refuse()
    /** Read-only: can't decrypt. */
    override suspend fun nip44Decrypt(payload: String, peer: String, background: Boolean): String = refuse()
}
