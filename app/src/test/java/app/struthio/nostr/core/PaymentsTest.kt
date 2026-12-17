package app.struthio.nostr.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Payment addresses (NIP-A3): reading them, the links they open, and changing the list. */
class PaymentsTest {
    private val signer = LocalSigner(Keys.generate())

    /** A signed payment address list with these tags. */
    private fun list(tags: Tags) = signer.signNow(Draft(signer.pubkey, 1, Kind.PAYMENT_TARGETS, tags, ""))

    @Test
    fun readsAddressesAndSkipsWhatMakesNoSense() {
        val found = parsePaymentTargets(
            list(
                listOf(
                    listOf("payto", "Bitcoin", " bc1qabc "),
                    listOf("payto", "bitcoin", "bc1qabc"),
                    listOf("payto", "newcoin", "xyz"),
                    listOf("payto", "bitcoin"),
                    listOf("payto", "bitcoin", ""),
                    listOf("payto", "bitcoin", "two words"),
                    listOf("payto", "a/b", "xyz"),
                    listOf("p", "bitcoin", "bc1qabc"),
                ),
            ),
        )
        assertEquals(listOf(PaymentTarget("bitcoin", "bc1qabc"), PaymentTarget("newcoin", "xyz")), found)
    }

    @Test
    fun linksUseTheTypesOwnFormOrPayto() {
        assertEquals("bitcoin:bc1qabc", PaymentTarget("bitcoin", "bc1qabc").link)
        // Some addresses are written with their scheme already.
        assertEquals("bitcoincash:qabc", PaymentTarget("bitcoincash", "bitcoincash:qabc").link)
        assertEquals("https://cash.app/\$alice", PaymentTarget("cashme", "\$alice").link)
        assertEquals("https://venmo.com/u/alice", PaymentTarget("venmo", "@alice").link)
        assertEquals("payto://newcoin/xyz", PaymentTarget("newcoin", "xyz").link)
        assertNull(PaymentTarget("bip353", "alice@example.com").link)
    }

    @Test
    fun anAddressCannotChangeWhereTheLinkGoes() {
        assertNull(PaymentTarget("paypal", "../evil").link)
        assertNull(PaymentTarget("bitcoin", "bc1qabc?amount=5").link)
        assertNull(PaymentTarget("newcoin", "a/b").link)
    }

    @Test
    fun changingTheListKeepsEverythingElse() {
        val tags = listOf(listOf("payto", "bitcoin", "old"), listOf("payto", "nano", "n1", "extra"), listOf("client", "other"))
        val changed = withPaymentTargets(tags, listOf(PaymentTarget("monero", "m1"), PaymentTarget("nano", "n1")), listOf(PaymentTarget("bitcoin", "old")))
        assertEquals(listOf(listOf("payto", "nano", "n1", "extra"), listOf("client", "other"), listOf("payto", "monero", "m1")), changed)
    }
}
