/*
 * The wallet, through Nostr Wallet Connect (NIP-47). Zino holds no money: it sends encrypted
 * requests to the user's own wallet over relays, to check the balance, list payments, pay invoices
 * and make new ones. The last balance is also kept in the account's settings, for the wallet widget.
 */
package app.struthio.nostr.data

import app.struthio.nostr.str
import app.struthio.nostr.R
import app.struthio.nostr.core.Draft
import app.struthio.nostr.core.Event
import app.struthio.nostr.core.Filter
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.LocalSigner
import app.struthio.nostr.core.Nip44
import app.struthio.nostr.core.NwcUri
import app.struthio.nostr.core.Tags
import app.struthio.nostr.core.first
import app.struthio.nostr.core.normalizeRelay
import app.struthio.nostr.core.nowSeconds
import app.struthio.nostr.core.nwcRequestJson
import app.struthio.nostr.core.bolt11Msats
import app.struthio.nostr.core.parseInvoice
import app.struthio.nostr.net.AppLog
import app.struthio.nostr.net.Http
import app.struthio.nostr.net.Subscription
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** One payment in the wallet's history. */
data class Transaction(
    val incoming: Boolean,
    val msats: Long,
    val description: String,
    val createdAt: Long,
    val state: String,
)

/** NIP-47 with NIP-44 encryption only. Keys and funds stay with the user's wallet service. */
class Wallet(private val core: Core) {
    companion object {
        /** What the connected wallet can do, saved alongside the connection. */
        const val METHODS = "nwc_methods"

        /** The last balance the wallet gave, in millisats, and when (seconds), in the account's settings. */
        const val BALANCE_KEY = "wallet_balance_msats"
        const val BALANCE_AT_KEY = "wallet_balance_at"
        private const val LISTEN_MS = 3_000L
        private const val RESEND_MS = 10_000L

        private const val PAY = "pay_invoice"
        private const val LOOKUP = "lookup_invoice"
        private const val LOOKUP_MS = 15_000L

        /** How wallets word their refusal to pay an invoice twice. NIP-47 has no code for it. */
        private val ALREADY_PAID = Regex("already.{0,12}paid", RegexOption.IGNORE_CASE)

        /** Asking these twice does no harm, so an unanswered request is sent again. */
        private val REPEATABLE = setOf("get_balance", "list_transactions", "get_info", "get_budget", LOOKUP)

        /** For connections saved before methods were kept; the next answer from the wallet corrects it. */
        private val ASSUMED_METHODS = setOf("pay_invoice", "get_balance", "make_invoice", "list_transactions")
    }

    /**
     * A live wallet connection: its secret, relays, the requests the wallet supports, and the key
     * for encrypting to it.
     */
    private class Connection(val uri: NwcUri, val relays: Set<String>, val methods: Set<String>) {
        val signer = LocalSigner(uri.secret)
        val conversation = Nip44.conversationKey(uri.secret, uri.wallet)
    }

    private var connection: Connection? = null

    val connected = MutableStateFlow(false)
    val balance = MutableStateFlow<Long?>(null)
    val transactions = MutableStateFlow<List<Transaction>>(emptyList())

    /** Why the wallet couldn't be reached last time, or null when it answered. */
    val problem = MutableStateFlow<String?>(null)

    /**
     * A saved wallet stays connected without asking the network. It used to depend on the wallet
     * answering at launch, so any unreachable moment looked like the wallet had been removed.
     */
    suspend fun restore() {
        if (connection != null) return
        val text = runCatching { core.secure.get(Core.KEY_NWC) }.getOrNull()?.let(::String) ?: return
        val uri = NwcUri.parse(text) ?: return
        val relays = uri.relays.mapNotNull(::normalizeRelay).toSet()
        if (relays.isEmpty()) return
        val methods = core.prefs.getString(METHODS, null)?.split(' ')?.filter { it.isNotEmpty() }?.toSet() ?: ASSUMED_METHODS
        connection = Connection(uri, relays, methods).also(::listen)
        connected.value = true
        AppLog.add("wallet restored")
    }

    /**
     * Connects a wallet from its nostr+walletconnect link, checks what it supports, and saves it if
     * asked.
     */
    suspend fun connect(text: String, save: Boolean = true) {
        val uri = NwcUri.parse(text) ?: throw UserError(str(R.string.that_is_not_a_wallet_connection))
        val relays = uri.relays.mapNotNull(::normalizeRelay).toSet()
        if (relays.isEmpty()) throw UserError(str(R.string.that_connection_has_no_usable_relay))
        var info: Event? = null
        core.pool.query(relays, listOf(Filter(authors = listOf(uri.wallet), kinds = listOf(Kind.NWC_INFO), limit = 1))) { e, _ ->
            if (info == null || e.createdAt > info!!.createdAt) info = e
        }
        val found = info ?: throw UserError(str(R.string.the_wallet_service_did_not_answer))
        val encryption = found.tags.first("encryption")?.getOrNull(1).orEmpty().split(' ')
        if ("nip44_v2" !in encryption) {
            throw UserError(str(R.string.this_wallet_only_offers_outdated_encryption))
        }
        val methods = found.content.split(' ').filter { it.isNotEmpty() }.toSet()
        stopListening()
        connection = Connection(uri, relays, methods).also(::listen)
        if (save) core.secure.put(Core.KEY_NWC, text.trim().toByteArray())
        core.prefs.edit().putString(METHODS, methods.joinToString(" ")).remove(BALANCE_KEY).remove(BALANCE_AT_KEY).apply()
        problem.value = null
        // These were the wallet's before this one, if there was one.
        balance.value = null
        transactions.value = emptyList()
        connected.value = true
    }

    /** Forgets the wallet. */
    fun disconnect() {
        stopListening()
        connection = null
        core.secure.remove(Core.KEY_NWC)
        core.prefs.edit().remove(METHODS).remove(BALANCE_KEY).remove(BALANCE_AT_KEY).apply()
        core.widgetsChanged()
        problem.value = null
        connected.value = false
        balance.value = null
        transactions.value = emptyList()
    }

    /** True if the connected wallet supports this request. */
    fun supports(method: String) = connection?.methods?.contains(method) == true

    /** Requests still waiting for the wallet, by request id. */
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private var listener: Subscription? = null
    private var listeningSince = 0L
    private val listening = MutableStateFlow(false)

    /**
     * One subscription stays open for every answer addressed to this app, from the moment the
     * wallet is connected. Wallet answers are never stored, so a request sent before anything is
     * listening loses its answer; some wallet relays never say when they're listening either.
     */
    private fun listen(c: Connection) {
        if (listener != null) return
        listeningSince = System.currentTimeMillis()
        listening.value = false
        listener = core.pool.subscribe(
            c.relays,
            listOf(Filter(authors = listOf(c.uri.wallet), kinds = listOf(Kind.NWC_RESPONSE), tags = mapOf("p" to listOf(c.signer.pubkey)))),
            onDone = { url, ok ->
                // A relay that refuses the listener is already logged by the pool as "closed: …".
                if (ok) listening.value = true
            },
        ) { e, url ->
            val id = e.tags.first("e")?.getOrNull(1)
            val pending = id?.let(waiting::get)
            // Answers to a resent request arrive twice; the later one has nothing waiting.
            if (pending == null) return@subscribe
            val opened = runCatching { JSONObject(Nip44.decrypt(e.content, c.conversation)) }
            opened.onSuccess { pending.complete(it) }.onFailure {
                // Old wallets answer with NIP-04, whose content carries "?iv=". Zino doesn't read it.
                val format = if ("?iv=" in e.content) "the old NIP-04 encryption" else "an unreadable format"
                AppLog.add("wallet answered from $url in $format")
            }
        }
    }

    /** Stops listening, as when the account is closed; the connection stays saved. */
    fun stop() = stopListening()

    /** Stops listening for the wallet's answers. */
    private fun stopListening() {
        listener?.let(core.pool::close)
        listener = null
        listening.value = false
    }

    /** Sends one request to the wallet and waits for its answer. */
    private suspend fun call(method: String, params: JSONObject = JSONObject(), timeoutMs: Long = 30_000): JSONObject {
        val c = connection ?: throw UserError(str(R.string.connect_a_wallet_first))
        listen(c)
        // A just-opened listener gets a moment to reach the relay, unless a relay already confirmed it.
        val settle = LISTEN_MS - (System.currentTimeMillis() - listeningSince)
        if (settle > 0) withTimeoutOrNull(settle) { listening.first { it } }
        val answer = CompletableDeferred<JSONObject>()
        val ids = ArrayList<String>()
        val started = System.currentTimeMillis()
        try {
            var attempt = 0
            var response: JSONObject? = null
            while (response == null) {
                attempt++
                val content = Nip44.encrypt(nwcRequestJson(method, params), c.conversation)
                val tags: Tags = listOf(
                    listOf("p", c.uri.wallet),
                    listOf("encryption", "nip44_v2"),
                    listOf("expiration", (nowSeconds() + 60).toString()),
                )
                val request = c.signer.signNow(Draft(c.signer.pubkey, nowSeconds(), Kind.NWC_REQUEST, tags, content))
                waiting[request.id] = answer
                ids += request.id
                val wasOnline = core.pool.online.value
                // Returns at the first relay that takes it, so waiting on a silent relay doesn't eat into the answer time.
                val sent = core.pool.publishFirst(request, c.relays)
                AppLog.add("wallet $method #$attempt: " + if (sent.ok) "taken by a relay" else "refused: ${sent.message}")
                val left = timeoutMs - (System.currentTimeMillis() - started)
                if (left <= 0) break
                // A payment never goes twice on its own. When it may have reached the relay after all,
                // its answer is waited for like any other, as the wallet may be paying right now.
                val gone = sent.ok || (sent.maybeSent && (wasOnline || core.pool.online.value))
                if (!gone && method !in REPEATABLE) throw UserError(str(R.string.the_wallet_relay_did_not_take))
                if (!sent.ok && method in REPEATABLE) {
                    // A lookup that couldn't go out, as when the phone is between Wi-Fi and mobile data,
                    // waits for a network and goes again.
                    if (!core.pool.online.value) withTimeoutOrNull(left) { core.pool.online.first { it } }
                    if (System.currentTimeMillis() - started >= timeoutMs) break
                    delay(3_000)
                    continue
                }
                val wait = if (method in REPEATABLE) minOf(RESEND_MS, left) else left
                response = withTimeoutOrNull(wait) { answer.await() }
                if (response == null && (method !in REPEATABLE || System.currentTimeMillis() - started >= timeoutMs)) break
            }
            val elapsed = (System.currentTimeMillis() - started) / 1000
            AppLog.add("wallet $method: " + if (response == null) "no answer in ${elapsed}s" else "answered after ${elapsed}s")
            if (response == null && method == PAY) throw PaymentUnknown(str(R.string.the_payment_may_have_been_sent))
            if (response == null) throw UserError(str(R.string.the_wallet_did_not_respond))
            response.optJSONObject("error")?.let { throw UserError(it.optString("message").ifEmpty { it.optString("code") }) }
            return response.optJSONObject("result") ?: JSONObject()
        } finally {
            ids.forEach(waiting::remove)
        }
    }

    /** Updates the balance and history, keeping the old ones if it fails. */
    suspend fun refresh() {
        if (connection == null) return
        try {
            fetch()
            problem.value = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.add("wallet refresh failed: ${e.message ?: e.javaClass.simpleName}")
            problem.value = (e as? UserError)?.message ?: str(R.string.something_went_wrong_2)
        }
    }

    /** Fetches the balance and recent payments, if the wallet supports them. */
    private suspend fun fetch() {
        if (supports("get_balance")) {
            val msats = call("get_balance").optLong("balance")
            balance.value = msats
            // Kept for the home screen widget, which can't reach the wallet itself.
            core.prefs.edit().putLong(BALANCE_KEY, msats).putLong(BALANCE_AT_KEY, nowSeconds()).apply()
            core.widgetsChanged()
        }
        if (supports("list_transactions")) {
            val list = call("list_transactions", JSONObject().put("limit", 30)).optJSONArray("transactions")
            if (list != null) {
                transactions.value = List(list.length()) { i ->
                    val t = list.getJSONObject(i)
                    Transaction(
                        t.optString("type") == "incoming",
                        t.optLong("amount"),
                        t.optString("description").takeIf { it != "null" }.orEmpty(),
                        t.optLong("settled_at").takeIf { it > 0 } ?: t.optLong("created_at"),
                        t.optString("state"),
                    )
                }
            }
        }
    }

    /**
     * Pays a lightning invoice, then updates the balance. If the wallet doesn't say how it went, it's
     * asked, and [PaymentUnknown] is thrown when even that doesn't settle it. [msats] is the amount
     * for an invoice that leaves it to the payer.
     */
    suspend fun pay(invoice: String, msats: Long? = null) {
        val text = invoice.removePrefix("lightning:")
        val params = JSONObject().put("invoice", text)
        if (msats != null) params.put("amount", msats)
        try {
            call(PAY, params, 60_000)
        } catch (e: PaymentUnknown) {
            when (wasPaid(text)) {
                true -> Unit
                false -> throw UserError(str(R.string.the_payment_did_not_go_through))
                null -> throw e
            }
        }
        runCatching { refresh() }
    }

    /** Whether an invoice was paid, according to the wallet; null if it can't say. */
    private suspend fun wasPaid(invoice: String): Boolean? {
        if (!supports(LOOKUP)) return null
        val found = try {
            call(LOOKUP, JSONObject().put("invoice", invoice), LOOKUP_MS)
        } catch (_: UserError) {
            return null
        }
        return when {
            found.optString("state") == "settled" || found.optLong("settled_at") > 0 -> true
            found.optString("state") == "failed" -> false
            else -> null
        }
    }

    /** Invoices whose payment may or may not have gone through, by what they were for. */
    private val unsure = ConcurrentHashMap<String, String>()

    /**
     * The invoice an earlier try at paying for [purpose] left open, while it's still valid. Paying the
     * same one again is safe, as an invoice can only be paid once; a new one could pay twice.
     */
    fun openInvoice(purpose: String): String? =
        unsure[purpose]?.takeIf { (parseInvoice(it)?.expiresAt ?: 0L) > nowSeconds() }

    /** Pays [invoice] for [purpose], unless an earlier try for the same thing turns out to have worked. */
    suspend fun payFor(purpose: String, invoice: String) {
        val earlier = unsure[purpose]
        if (earlier != null && wasPaid(earlier) == true) {
            unsure.remove(purpose)
            return
        }
        // Noted before paying, so leaving the screen halfway doesn't lose track of it.
        unsure[purpose] = invoice
        try {
            pay(invoice)
        } catch (e: PaymentUnknown) {
            throw e
        } catch (e: UserError) {
            // The earlier try did work: the wallet won't pay the same invoice again.
            val worked = earlier == invoice && ALREADY_PAID.containsMatchIn(e.message.orEmpty())
            // A refused second try says nothing about the first, which may still be on its way. So the
            // invoice is kept, and used again next time, rather than a new one that could pay twice.
            if (worked || earlier != invoice) unsure.remove(purpose)
            if (worked) return
            throw e
        }
        unsure.remove(purpose)
    }

    /**
     * Asks the wallet for an invoice to receive [sats], good for [expiry] seconds if given. A wallet
     * may choose its own time instead.
     */
    suspend fun makeInvoice(sats: Long, description: String, expiry: Long? = null): String {
        val params = JSONObject().put("amount", sats * 1000)
        if (description.isNotBlank()) params.put("description", description)
        if (expiry != null) params.put("expiry", expiry)
        return call("make_invoice", params).optString("invoice").ifEmpty { throw UserError(str(R.string.the_wallet_returned_no_invoice)) }
    }

    /** Pays a BOLT-11 invoice or a lightning address. */
    suspend fun send(target: String, sats: Long?) {
        val text = target.trim().removePrefix("lightning:")
        if (text.contains('@')) {
            val at = text.lastIndexOf('@')
            val amount = sats ?: throw UserError(str(R.string.enter_an_amount))
            val msats = amount * 1000
            val purpose = "${text.lowercase()}|$msats"
            openInvoice(purpose)?.let { return payFor(purpose, it) }
            val o = Http.json("https://${text.substring(at + 1)}/.well-known/lnurlp/${text.substring(0, at)}")
            val callback = o.getString("callback")
            val separator = if (callback.contains('?')) '&' else '?'
            val invoice = Http.json("$callback${separator}amount=$msats").optString("pr")
            if (bolt11Msats(invoice) != msats) throw UserError(str(R.string.the_invoice_amount_does_not_match))
            payFor(purpose, invoice)
        } else {
            pay(text)
        }
    }
}
