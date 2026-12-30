/*
 * Looking up the app's text in the phone's language. Every word Zino shows lives in
 * res/values/strings.xml, with translations beside it in res/values-xx folders, and code asks for
 * it with str(R.string.name). Unlike Compose's stringResource, this works anywhere: in click
 * handlers, in Core's error messages and in notifications. A change of language redraws every
 * screen (MainActivity), so text is looked up while drawing, never kept in a top-level val. The core
 * folder has no Android, so its few words are English there and swapped for the phone's language here.
 */
package app.struthio.nostr

import android.content.Context
import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import app.struthio.nostr.core.translate

/** Where the app's text comes from, set as the app starts. */
object Texts {
    @Volatile
    private var resources: Resources? = null

    /** Uses this context's text, unless the app already set it up. */
    fun use(context: Context) {
        if (resources == null) resources = context.applicationContext.resources
        translate = { english -> WORDS[english]?.let { get().getString(it) } ?: english }
    }

    /** The resources to read text from. */
    internal fun get(): Resources = resources ?: error("Texts.use was not called")
}

/** The core folder's words, by their English, and the text to show instead. */
private val WORDS = mapOf(
    "Paid" to R.string.paid,
    "Restricted" to R.string.restricted,
    "Sign-in required" to R.string.word_sign_in_required,
    "To join" to R.string.word_to_join,
    "Subscription" to R.string.word_subscription,
    "Per post" to R.string.word_per_post,
    "%1\$s every %2\$s days" to R.string.word_x_every_x_days,
    "Longest note (characters)" to R.string.word_longest_note_characters,
    "Largest message (bytes)" to R.string.word_largest_message_bytes,
    "Tags per note" to R.string.word_tags_per_note,
    "Open requests at once" to R.string.word_open_requests_at_once,
    "Results per request" to R.string.word_results_per_request,
    "Proof of work needed" to R.string.word_proof_of_work_needed,
    "Deleting notes" to R.string.word_deleting_notes,
    "Private messages" to R.string.private_messages,
    "Expiring notes" to R.string.word_expiring_notes,
    "Sign-in" to R.string.sign_in,
    "Counts" to R.string.word_counts,
    "Search" to R.string.search,
    "Relay lists" to R.string.word_relay_lists,
    "Protected notes" to R.string.word_protected_notes,
    "Fast sync" to R.string.word_fast_sync,
    "Lightning invoice for %1\$s" to R.string.word_lightning_invoice_for_x,
    "Lightning invoice" to R.string.lightning_invoice,
    "This account is read-only. Sign in with your private key or a signer app." to R.string.word_this_account_is_read_only_sign_in_with_y,
    "This relay is unavailable for now." to R.string.word_this_relay_is_unavailable_for_now,
    "No relay answered in time. Check your connection and try again." to R.string.word_no_relay_answered_in_time_check_your_con,
    "No relay accepted this." to R.string.no_relay_accepted_this,
)

/** A piece of the app's text, in the phone's language, with any [args] filled in. */
fun str(@StringRes id: Int, vararg args: Any?): String =
    if (args.isEmpty()) Texts.get().getString(id) else Texts.get().getString(id, *args)

/** Text that changes with a number, like "1 vote" and "5 votes", in the phone's language. */
fun plural(@PluralsRes id: Int, count: Int, vararg args: Any?): String = Texts.get().getQuantityString(id, count, *args)
