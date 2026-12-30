/*
 * Signing in with a remote signer (NIP-46): the private key stays in another app or service, and
 * Zino asks it over relays to sign and to encrypt or decrypt. Covers bunker:// links,
 * nostrconnect:// links to scan, and the encrypted request and reply messages.
 */
package app.struthio.nostr.data

import app.struthio.nostr.str
import app.struthio.nostr.R
import app.struthio.nostr.core.Draft
import app.struthio.nostr.core.Event
import app.struthio.nostr.core.Filter
import app.struthio.nostr.core.Hex
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.LocalSigner
import app.struthio.nostr.core.Nip44
import app.struthio.nostr.core.Signer
import app.struthio.nostr.core.normalizeRelay
import app.struthio.nostr.core.nowSeconds
import app.struthio.nostr.net.AppLog
import app.struthio.nostr.net.RelayPool
import app.struthio.nostr.net.Subscription
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * NIP-46: the key lives in a remote signer ("bunker"), reached over relays. Zino keeps only a
 * throwaway client key for talking to it; every message is NIP-44 encrypted, kind 24133.
 */
class RemoteSigner(
    private val pool: RelayPool,
    private val clientSecret: ByteArray,
    val remote: String,
    relays: List<String>,
    /** The user's key, learned from `get_public_key`; not necessarily the signer's own key. */
    override val pubkey: String,
    private val onAuthUrl: (String) -> Unit,
) : Signer {
    @Volatile var relays: List<String> = relays
        private set

    private val client = LocalSigner(clientSecret)
    private val session = Session(pool, clientSecret, remote, relays, onAuthUrl)

    val clientPubkey: String get() = client.pubkey

    /** Stops listening for the signer's replies. */
    fun close() = session.close()

    /** Lets the signer move the connection to relays it prefers, as the NIP asks clients to. */
    suspend fun switchRelays(): List<String>? = session.switchRelays()?.also { relays = it }

    /** A courtesy so the signer can drop this session; the client key is deleted either way. */
    suspend fun logout() {
        runCatching { session.request("logout", emptyList(), 5_000) }
        session.close()
    }

    /**
     * Asks the signer to sign a draft, and checks the result is exactly what was asked, by the
     * right account.
     */
    override suspend fun sign(draft: Draft, background: Boolean): Event {
        val unsigned = JSONObject()
            .put("kind", draft.kind)
            .put("content", draft.content)
            .put("tags", JSONArray(draft.tags.map { JSONArray(it) }))
            .put("created_at", draft.createdAt)
        val reply = session.request("sign_event", listOf(unsigned.toString()))
        val event = Event.parse(reply) ?: throw UserError(str(R.string.the_remote_signer_sent_back_something))
        // Never trust what comes back: it must be validly signed, by this account, and be what was asked.
        if (!event.isValid() || event.pubkey != pubkey || event.id != draft.id) {
            throw UserError(str(R.string.the_remote_signer_returned_an_event))
        }
        return event
    }

    /** Asks the signer to encrypt text to [peer]. A remote signer never prompts here, so [background] changes nothing. */
    override suspend fun nip44Encrypt(plaintext: String, peer: String, background: Boolean): String =
        session.request("nip44_encrypt", listOf(peer, plaintext))

    /** Asks the signer to decrypt text from [peer]. */
    override suspend fun nip44Decrypt(payload: String, peer: String, background: Boolean): String =
        session.request("nip44_decrypt", listOf(peer, payload))

    /** The conversation with one signer: a listener on its relays, and requests waiting for answers. */
    class Session(
        private val pool: RelayPool,
        clientSecret: ByteArray,
        private val remote: String,
        relays: List<String>,
        private val onAuthUrl: (String) -> Unit,
    ) {
        private val client = LocalSigner(clientSecret)
        private val conversation = Nip44.conversationKey(clientSecret, remote)
        private val waiting = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
        @Volatile private var relays = relays
        private var listener: Subscription? = null

        /** Requests whose approval page was opened already; one asked again needn't open it twice. */
        private val shown = ConcurrentHashMap.newKeySet<String>()

        init {
            listen()
        }

        /** Listens on the signer's relays for its replies to this app. */
        private fun listen() {
            listener?.let(pool::close)
            listener = pool.subscribe(
                relays.toSet(),
                listOf(Filter(authors = listOf(remote), kinds = listOf(Kind.NOSTR_CONNECT), tags = mapOf("p" to listOf(client.pubkey)), since = nowSeconds() - 60)),
            ) { event, _ ->
                val reply = runCatching { JSONObject(Nip44.decrypt(event.content, conversation)) }.getOrNull() ?: return@subscribe
                val id = reply.optString("id")
                // An auth challenge: the signer wants the user to approve on a web page first. The answer
                // to the same request comes later, so the request keeps waiting.
                if (reply.optString("result") == "auth_url" && reply.has("error")) {
                    AppLog.add("remote signer asked for approval on a web page")
                    if (shown.add(id)) onAuthUrl(reply.optString("error"))
                    return@subscribe
                }
                waiting.remove(id)?.complete(reply)
            }
        }

        /** Stops listening and gives up on any requests still waiting. */
        fun close() {
            listener?.let(pool::close)
            listener = null
            waiting.values.forEach { it.cancel() }
            waiting.clear()
        }

        /**
         * Sends one request to the signer and waits for its answer, failing at once if the app
         * isn't open.
         */
        suspend fun request(method: String, params: List<String>, timeoutMs: Long = REQUEST_MS): String = pool.stayOpen {
            // In the background Zino has no connections, so the signer can't be reached; say so now
            // rather than after a long wait.
            if (!pool.inForeground) throw UserError(str(R.string.open_zino_to_use_your_remote))
            val id = Hex.encode(ByteArray(8).also { random.nextBytes(it) })
            val body = JSONObject().put("id", id).put("method", method).put("params", JSONArray(params))
            val send = suspend {
                val content = Nip44.encrypt(body.toString(), conversation)
                pool.publishFirst(client.signNow(Draft(client.pubkey, nowSeconds(), Kind.NOSTR_CONNECT, listOf(listOf("p", remote)), content)), relays.toSet())
            }
            val answer = CompletableDeferred<JSONObject>()
            waiting[id] = answer
            try {
                val sent = send()
                if (!sent.ok) throw UserError(str(R.string.couldn_t_reach_your_remote_signer))
                // Long enough to approve on a web page, when the signer asks for that first.
                val reply = withTimeoutOrNull(timeoutMs) { awaitAnswer(answer, send) }
                    ?: throw UserError(str(R.string.your_remote_signer_didn_t_answer))
                // Some signers always send the field, as null when all went well.
                reply.optString("error").takeIf { !reply.isNull("error") && it.isNotBlank() }?.let { throw UserError(str(R.string.remote_signer_x, it)) }
                reply.optString("result")
            } finally {
                waiting.remove(id)
            }
        }

        /**
         * Waits for the answer to a request. Relays don't keep these, so one that came while Android had
         * the app cut off is lost: back in the app without it, the same request is asked once more.
         */
        private suspend fun awaitAnswer(answer: CompletableDeferred<JSONObject>, ask: suspend () -> Any): JSONObject {
            var visit = pool.visits
            while (true) {
                withTimeoutOrNull(VISIT_CHECK_MS) { answer.await() }?.let { return it }
                if (pool.visits == visit) continue
                visit = pool.visits
                withTimeoutOrNull(ANSWER_LATE_MS) { answer.await() }?.let { return it }
                ask()
            }
        }

        /** `switch_relays`: the signer's own relays, or null to keep these. */
        suspend fun switchRelays(): List<String>? {
            val result = runCatching { request("switch_relays", emptyList(), 10_000) }.getOrNull() ?: return null
            if (result.isBlank() || result == "null") return null
            val list = runCatching { JSONArray(result) }.getOrNull() ?: return null
            val next = (0 until list.length()).mapNotNull { normalizeRelay(list.optString(it)) }.distinct()
            if (next.isEmpty() || next.toSet() == relays.toSet()) return null
            relays = next
            listen()
            return next
        }
    }

    companion object {
        const val REQUEST_MS = 120_000L
        private const val VISIT_CHECK_MS = 1_000L

        /** How long an answer may still be on its way once the app is back. */
        private const val ANSWER_LATE_MS = 3_000L
        private val random = SecureRandom()

        /** What Zino asks the signer to allow, so it needn't ask about each kind separately. */
        const val PERMISSIONS = "sign_event,nip44_encrypt,nip44_decrypt,get_public_key,switch_relays"

        /** Shown by the signer when it lists connected apps. */
        val METADATA: String = JSONObject().put("name", "Zino").put("url", "https://github.com/jawsh207/Zino").toString()

        /** A new random key for this app's side of the conversation. */
        fun newClientKey(): ByteArray = ByteArray(32).also { random.nextBytes(it) }

        /** A random one-time secret for a nostrconnect:// link. */
        fun randomSecret(): String = Hex.encode(ByteArray(8).also { random.nextBytes(it) })

        /** A `bunker://` link: the signer's key, its relays and a one-time secret. */
        data class Bunker(val remote: String, val relays: List<String>, val secret: String?)

        /** Reads a bunker:// link, or returns null if it has no valid signer key or relay. */
        fun parseBunker(text: String): Bunker? {
            val trimmed = text.trim()
            if (!trimmed.startsWith("bunker://")) return null
            val rest = trimmed.removePrefix("bunker://")
            val remote = rest.substringBefore('?').lowercase()
            if (!Hex.isKey(remote)) return null
            val query = rest.substringAfter('?', "")
            val params = query.split('&').filter { '=' in it }.map {
                java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            val relays = params.filter { it.first == "relay" }.mapNotNull { normalizeRelay(it.second) }.distinct()
            if (relays.isEmpty()) return null
            return Bunker(remote, relays, params.firstOrNull { it.first == "secret" }?.second?.takeIf { it.isNotBlank() })
        }

        /** The `nostrconnect://` link Zino shows for a signer to scan or open. */
        fun nostrConnectUri(clientPubkey: String, relays: List<String>, secret: String): String {
            /** URL-encodes a value for the link. */
            fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
            return buildString {
                append("nostrconnect://").append(clientPubkey).append('?')
                append(relays.joinToString("&") { "relay=" + enc(it) })
                append("&secret=").append(enc(secret))
                append("&perms=").append(enc(PERMISSIONS))
                append("&name=").append(enc("Zino"))
                append("&url=").append(enc("https://github.com/jawsh207/Zino"))
            }
        }

        /**
         * Waits for a signer to answer a `nostrconnect://` link: any kind 24133 to the client key whose
         * result is the secret. The answer's author is the signer. Returns its key, or null on timeout.
         */
        suspend fun awaitNostrConnect(pool: RelayPool, clientSecret: ByteArray, relays: List<String>, secret: String, timeoutMs: Long): String? {
            val client = LocalSigner(clientSecret)
            val found = CompletableDeferred<String>()
            val sub = pool.subscribe(
                relays.toSet(),
                listOf(Filter(kinds = listOf(Kind.NOSTR_CONNECT), tags = mapOf("p" to listOf(client.pubkey)), since = nowSeconds() - 60)),
            ) { event, _ ->
                val key = runCatching { Nip44.conversationKey(clientSecret, event.pubkey) }.getOrNull() ?: return@subscribe
                val reply = runCatching { JSONObject(Nip44.decrypt(event.content, key)) }.getOrNull() ?: return@subscribe
                // The secret has to come back, so nobody else can pose as the signer.
                if (reply.optString("result") == secret) found.complete(event.pubkey)
            }
            return try {
                pool.stayOpen { withTimeoutOrNull(timeoutMs) { found.await() } }
            } finally {
                pool.close(sub)
            }
        }

        /** Relays used for a `nostrconnect://` link; most signers listen on these. */
        val CONNECT_RELAYS = listOf("wss://relay.nsec.app", "wss://nos.lol", "wss://relay.primal.net")
    }
}
