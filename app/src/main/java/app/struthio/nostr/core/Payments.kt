/*
 * Payment addresses (NIP-A3): where someone says they can be paid, from Bitcoin to PayPal, listed in
 * a kind 10133 event. Nothing proves an address works or belongs to them beyond their having signed
 * it, and Zino never pays one itself: it shows the address and hands it to another app.
 */
package app.struthio.nostr.core

import java.net.URLEncoder

/** NIP-A3: one way to pay someone, like `bitcoin` and an address. */
data class PaymentTarget(val type: String, val address: String) {
    /** The type as people know it, or as written when it isn't one Zino knows. */
    val label: String
        get() = TYPES[type] ?: type

    /**
     * A link that opens an app able to pay this: the type's own scheme or page where there is one,
     * otherwise the general `payto:` form (RFC 8905). Null for an address with characters that could
     * change what the link means, and for types that have nothing to open.
     */
    val link: String?
        get() {
            val plain = address.removePrefix("$type:")
            if (type in PAGES) {
                val name = plain.removePrefix("@").removePrefix("$")
                return if (name.isNotEmpty() && name.all { it.isPlain() || it in "._-" }) PAGES.getValue(type) + name else null
            }
            if (type == "bip352" || type == "bip353") return null
            if (plain.isEmpty() || !plain.all { it.isPlain() || it in "._-+@" }) return null
            return if (type in SCHEMES) "$type:$plain" else "payto://$type/" + URLEncoder.encode(plain, "UTF-8")
        }

    /** The address as a NIP-A3 `payto` tag. */
    fun tag(): List<String> = listOf("payto", type, address)

    // Letters and digits every link can hold as they are.
    private fun Char.isPlain() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

    companion object {
        /** The types NIP-A3 lists, by how they're named in tags and shown. */
        val TYPES = linkedMapOf(
            "bitcoin" to "Bitcoin",
            "lightning" to "Lightning",
            "bip353" to "BIP-353",
            "bip352" to "Silent Payments",
            "bitcoincash" to "Bitcoin Cash",
            "ethereum" to "Ethereum",
            "litecoin" to "Litecoin",
            "monero" to "Monero",
            "nano" to "Nano",
            "solana" to "Solana",
            "tron" to "Tron",
            "zcash" to "Zcash",
            "cashme" to "Cash App",
            "paypal" to "PayPal",
            "revolut" to "Revolut",
            "venmo" to "Venmo",
        )

        /** Types whose wallets open links starting with the type's own name. */
        private val SCHEMES = setOf("bitcoin", "lightning", "bitcoincash", "ethereum", "litecoin", "monero", "nano", "solana", "zcash")

        /** Services paid on a web page, which their apps also open. */
        private val PAGES = mapOf(
            "cashme" to "https://cash.app/$",
            "paypal" to "https://paypal.me/",
            "revolut" to "https://revolut.me/",
            "venmo" to "https://venmo.com/u/",
        )
    }
}

private const val MAX_ADDRESS = 300

/** Reads a `payto` tag, or null if it isn't one or makes no sense: no type, or spaces in the address. */
fun paymentTarget(tag: List<String>): PaymentTarget? {
    if (tag.size < 3 || tag[0] != "payto") return null
    val type = tag[1].trim().lowercase()
    if (type.isEmpty() || type.length > 32 || !type.all { it in 'a'..'z' || it in '0'..'9' || it in "._-" }) return null
    val address = tag[2].trim()
    if (address.isEmpty() || address.length > MAX_ADDRESS || address.any { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() || it.isISOControl() }) return null
    return PaymentTarget(type, address)
}

/** The payment addresses a kind 10133 event lists. */
fun parsePaymentTargets(event: Event): List<PaymentTarget> =
    if (event.kind != Kind.PAYMENT_TARGETS) emptyList() else event.tags.mapNotNull(::paymentTarget).distinct()

/** Tags with some payment addresses added and others taken out, keeping every other tag as it was. */
fun withPaymentTargets(tags: Tags, added: List<PaymentTarget>, removed: List<PaymentTarget>): Tags {
    val kept = tags.filterNot { tag -> paymentTarget(tag)?.let { it in removed } == true }
    val there = kept.mapNotNull(::paymentTarget).toSet()
    return kept + added.distinct().filter { it !in there }.map { it.tag() }
}
