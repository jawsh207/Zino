/*
 * The Notifications tab: replies, mentions, reactions, boosts, zaps and highlights of your posts from
 * other people, newest first, with unread ones marked.
 */
package app.struthio.nostr.ui

import app.struthio.nostr.str
import app.struthio.nostr.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.emojiMap
import app.struthio.nostr.data.Alert
import app.struthio.nostr.data.Tie

/** The notifications list, with a button to mark everything read. */
@Composable
fun AlertsScreen() {
    val core = LocalCore.current
    val nav = LocalNav.current
    val me = core.me ?: return
    val alerts by liveQuery(emptyList<Alert>()) { core.visibleAlerts(me, 150) }
    val unread by liveQuery(emptySet<String>(), me) { core.unreadAlerts(me) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        UnreadHeader(str(R.string.notifications), unread.isNotEmpty()) { core.readAllAlerts(me) }
        if (alerts.isEmpty()) {
            Text(
                str(R.string.replies_boosts_reactions_and_zaps_show),
                modifier = Modifier.fillMaxWidth().padding(horizontal = PageGutter),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = PageGutter, end = PageGutter, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(alerts, key = { _, it -> it.event.id }) { index, alert -> AlertRow(alert, alert.event.id in unread, segmentShape(index, alerts.size)) }
        }
    }
}

/** One notification: who did what, what they wrote, which post it's about, and when. Tapping opens the post. */
@Composable
private fun AlertRow(alert: Alert, unread: Boolean, shape: Shape) {
    val core = LocalCore.current
    val nav = LocalNav.current
    LaunchedEffect(alert.actor) { core.wantProfile(alert.actor) }
    val e = alert.event
    val name = core.displayName(alert.actor)
    val icon = when (e.kind) {
        Kind.REACTION -> Icons.Rounded.Favorite
        Kind.REPOST, Kind.GENERIC_REPOST -> Icons.Rounded.Repeat
        Kind.ZAP_RECEIPT -> Icons.Rounded.Bolt
        Kind.HIGHLIGHT -> Icons.Rounded.FormatQuote
        else -> Icons.Outlined.ChatBubbleOutline
    }
    val headline = alert.headline(name)
    val detail = alert.detail
    // Which post of yours it's about, or who a reply in a shared thread is talking to.
    val other = alert.answeredAuthor?.takeIf { alert.tie == Tie.THREAD || alert.tie == Tie.YOUR_THREAD }
    LaunchedEffect(other) { other?.let(core::wantProfile) }
    val about = other?.let { str(R.string.replying_to_x, core.displayName(it)) } ?: alert.about?.let { str(R.string.your_post_x, it) }
    val target = alert.target
    CardRow(shape, {
            core.readAlert(e.id)
            if (target != null) nav.push(Screen.Thread(target)) else nav.push(Screen.Profile(alert.actor))
        },
        headlineContent = {
            EmojiText(headline, emojiMap(e.tags), maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = if (unread) FontWeight.Bold else null)
        },
        supportingContent = if (detail.isBlank() && about == null) null else ({
            Column {
                if (detail.isNotBlank()) {
                    EmojiText(detail, emojiMap(e.tags), maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = if (unread) FontWeight.Bold else null)
                }
                about?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }),
        leadingContent = { UnreadAvatar(alert.actor, unread, 40.dp) },
        trailingContent = {
            Column {
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                Text(relativeTime(e.createdAt), style = MaterialTheme.typography.labelSmall)
            }
        },
        highlighted = unread,
    )
}
