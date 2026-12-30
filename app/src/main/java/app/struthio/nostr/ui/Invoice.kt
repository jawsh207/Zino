/*
 * Lightning invoices in posts and messages: a card with the amount and description, and a button
 * to pay through the connected wallet or open another wallet app. Also adding one to what you
 * write: the sheet that makes it, and how it shows until it's posted.
 */
package app.struthio.nostr.ui

import app.struthio.nostr.str
import app.struthio.nostr.R
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.struthio.nostr.core.Invoice
import app.struthio.nostr.core.formatSats
import app.struthio.nostr.core.nowSeconds
import app.struthio.nostr.core.parseInvoice
import app.struthio.nostr.data.Core
import app.struthio.nostr.data.UserError

/** A BOLT-11 invoice, wherever one appears. Paying always stops to ask first. */
@Composable
fun InvoiceCard(invoice: Invoice) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val connected by core.wallet.connected.collectAsState()
    var confirming by remember(invoice.text) { mutableStateOf(false) }
    // Kept outside the card, which goes away when it's scrolled off or its screen is left.
    val paid = core.paidInvoices[invoice.text] == true
    val paying = core.paidInvoices[invoice.text] == false
    val left = invoice.expiresAt - nowSeconds()
    val amount = invoice.msats?.let(::formatSats)
    Surface(
        Modifier.padding(top = 10.dp).fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Bolt, null, tint = MaterialTheme.colorScheme.primary)
                Text(amount ?: str(R.string.any_amount), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    when {
                        paid -> str(R.string.paid)
                        left <= 0 -> str(R.string.expired)
                        else -> str(R.string.expires_in_x, timeLeft(left))
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(str(R.string.lightning_invoice), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            invoice.memo?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!paid && left > 0) {
                    FilledTonalButton(
                        {
                            if (connected && invoice.msats != null) {
                                confirming = true
                            } else {
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("lightning:" + invoice.text))) }
                                    .onFailure { nav.say(str(R.string.no_wallet_app_found_copy_the)) }
                            }
                        },
                        enabled = !paying,
                    ) { Text(if (paying) str(R.string.paying) else if (connected && invoice.msats != null) str(R.string.pay) else str(R.string.open_in_wallet)) }
                }
                OutlinedButton({
                    context.copy(invoice.text)
                    nav.say(str(R.string.invoice_copied))
                }) { Text(str(R.string.copy)) }
            }
        }
    }
    if (confirming) {
        PayDialog(invoice, invoice.msats ?: 0L, onDismiss = { confirming = false }) {
            confirming = false
            payInvoice(core, nav, invoice)
        }
    }
}

/** Asks before paying an invoice, showing how much goes out ([msats]) and what it's for. */
@Composable
internal fun PayDialog(invoice: Invoice, msats: Long, onDismiss: () -> Unit, onPay: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(str(R.string.pay_x, formatSats(msats))) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                invoice.memo?.takeIf { it.isNotBlank() }?.let { Text(it) }
                Text(str(R.string.this_pays_from_your_connected_wallet))
            }
        },
        confirmButton = { TextButton(onPay) { Text(str(R.string.pay)) } },
        dismissButton = { TextButton(onDismiss) { Text(str(R.string.cancel)) } },
    )
}

/**
 * Pays an invoice from the connected wallet and says how it went; [msats] is for one that leaves the
 * amount open. In the app's own scope, so leaving the screen doesn't lose the result.
 */
internal fun payInvoice(core: Core, nav: Nav, invoice: Invoice, msats: Long? = null, onEnd: (Boolean) -> Unit = {}) {
    // On its way: true only once it's paid.
    core.paidInvoices[invoice.text] = false
    core.scope.act(nav) {
        var paid = false
        try {
            core.wallet.pay(invoice.text, msats)
            paid = true
            nav.say(str(R.string.paid_x, formatSats(msats ?: invoice.msats ?: 0L)))
        } finally {
            if (paid) core.paidInvoices[invoice.text] = true else core.paidInvoices.remove(invoice.text)
            onEnd(paid)
        }
    }
}

/** How long an invoice in a post is asked to last. Wallets often give an hour, which a post outlives. */
private const val POSTED_INVOICE_S = 7 * 86400L

/**
 * A sheet for adding an invoice to a post or reply: made by the connected wallet, or pasted from
 * another one when no wallet that can make them is connected.
 */
@Composable
fun InvoiceSheet(onDismiss: () -> Unit, onReady: (Invoice) -> Unit) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val connected by core.wallet.connected.collectAsState()
    val canMake = connected && core.wallet.supports("make_invoice")
    var amount by remember { mutableStateOf("") }
    var memo by remember { mutableStateOf("") }
    var pasted by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(str(R.string.lightning_invoice), style = MaterialTheme.typography.titleLarge)
            Text(
                str(if (canMake) R.string.posted_invoice_explained else R.string.paste_an_invoice_explained),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (canMake) {
                OutlinedTextField(
                    amount,
                    { amount = it.filter(Char::isDigit).take(9) },
                    label = { Text(str(R.string.amount_in_sats)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(memo, { memo = it }, label = { Text(str(R.string.description_optional)) }, modifier = Modifier.fillMaxWidth())
                Button(
                    onClick = {
                        busy = true
                        scope.act(nav) {
                            try {
                                val made = core.wallet.makeInvoice(amount.toLong(), memo.trim(), POSTED_INVOICE_S)
                                // One that can't be read here wouldn't show as an invoice in the post either.
                                onReady(parseInvoice(made) ?: throw UserError(str(R.string.the_wallet_returned_no_invoice)))
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = !busy && (amount.toLongOrNull() ?: 0) > 0,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(str(if (busy) R.string.creating_invoice else R.string.create_invoice)) }
            } else {
                val invoice = remember(pasted) { parseInvoice(pasted) }
                val expired = invoice != null && invoice.expiresAt <= nowSeconds()
                OutlinedTextField(
                    pasted,
                    { pasted = it },
                    label = { Text(str(R.string.lightning_invoice)) },
                    isError = expired || (invoice == null && pasted.isNotBlank()),
                    supportingText = if (expired) ({ Text(str(R.string.expired)) }) else null,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = { invoice?.let(onReady) },
                    enabled = invoice != null && !expired,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(str(R.string.add)) }
            }
        }
    }
}

/** The invoice that will go out with what's being written, with a button to take it off. */
@Composable
fun AttachedInvoice(invoice: Invoice, onRemove: () -> Unit) {
    Surface(
        Modifier.padding(horizontal = PageGutter, vertical = 6.dp).fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceBright,
    ) {
        Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Bolt, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(invoice.msats?.let(::formatSats) ?: str(R.string.any_amount), style = MaterialTheme.typography.titleSmall)
                Text(
                    invoice.memo?.takeIf { it.isNotBlank() } ?: str(R.string.lightning_invoice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onRemove) { Icon(Icons.Rounded.Close, str(R.string.remove_invoice)) }
        }
    }
}
