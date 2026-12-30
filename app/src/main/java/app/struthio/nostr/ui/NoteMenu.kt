/*
 * The menu on each post (bookmark, copy link, highlight, mute its thread, delete, report), the sheets for
 * highlighting a passage of a post or of a web page shared from another app (NIP-84), and the
 * Bookmarks screen.
 */
package app.struthio.nostr.ui

import app.struthio.nostr.str
import app.struthio.nostr.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.struthio.nostr.core.Event
import app.struthio.nostr.core.Nip19
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.passageIn
import app.struthio.nostr.core.SharedPassage
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.platform.LocalClipboardManager
import app.struthio.nostr.data.Feed
import app.struthio.nostr.data.FeedSource
import kotlinx.coroutines.launch

private val REPORT_TYPES get() = listOf(
    "spam" to str(R.string.spam),
    "nudity" to str(R.string.nudity),
    "profanity" to str(R.string.hateful_or_abusive),
    "illegal" to str(R.string.illegal),
    "impersonation" to str(R.string.impersonation),
    "malware" to str(R.string.malware),
    "other" to str(R.string.something_else),
)

/**
 * Highlighting a passage (NIP-84). Text copied from the post is filled in when it comes from this
 * post, since a passage is chosen by selecting and copying it; a short note starts with its whole
 * text. Either can be trimmed before it's sent.
 */
@Composable
private fun HighlightSheet(event: Event, onDismiss: () -> Unit) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var passage by remember {
        val copied = clipboard.getText()?.text?.trim().orEmpty()
        mutableStateOf(
            when {
                copied.isNotEmpty() && passageIn(copied, event.content) -> copied
                event.kind == Kind.NOTE -> event.content.trim()
                else -> ""
            },
        )
    }
    var comment by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(str(R.string.highlight), style = MaterialTheme.typography.titleMedium)
            if (event.kind == Kind.ARTICLE) {
                Text(str(R.string.select_and_copy_a_passage), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedTextField(passage, { passage = it }, label = { Text(str(R.string.passage)) }, maxLines = 8, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(comment, { comment = it }, label = { Text(str(R.string.your_comment_optional)) }, maxLines = 4, modifier = Modifier.fillMaxWidth())
            Button(
                {
                    busy = true
                    core.scope.act(nav) {
                        try {
                            core.highlight(event, passage, comment)
                            nav.say(str(R.string.highlighted))
                            scope.launch { onDismiss() }
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = passage.isNotBlank() && !busy,
                modifier = Modifier.align(Alignment.End),
            ) { Text(str(R.string.highlight)) }
        }
    }
}

/**
 * Highlighting a passage shared from another app, like a browser (NIP-84). The page's address is
 * filled in when it came along, and can be typed or corrected; a highlight needs to say where it's
 * from.
 */
@Composable
fun PageHighlightSheet(shared: SharedPassage, onDismiss: () -> Unit) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var passage by remember(shared) { mutableStateOf(shared.text) }
    var url by remember(shared) { mutableStateOf(shared.url.orEmpty()) }
    var comment by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val page = url.trim()
    val valid = page.startsWith("https://") && ' ' !in page
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(str(R.string.highlight), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(passage, { passage = it }, label = { Text(str(R.string.passage)) }, maxLines = 8, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                url, { url = it },
                label = { Text(str(R.string.page_address)) },
                singleLine = true,
                isError = page.isNotEmpty() && !valid,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(comment, { comment = it }, label = { Text(str(R.string.your_comment_optional)) }, maxLines = 4, modifier = Modifier.fillMaxWidth())
            Button(
                {
                    busy = true
                    core.scope.act(nav) {
                        try {
                            core.highlightPage(page, passage, comment)
                            nav.say(str(R.string.highlighted))
                            scope.launch { onDismiss() }
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = passage.isNotBlank() && valid && !busy,
                modifier = Modifier.align(Alignment.End),
            ) { Text(str(R.string.highlight)) }
        }
    }
}

/**
 * The three-dot menu on a post: bookmark it, copy its link, highlight a passage (NIP-84), mute or
 * unmute its thread (NIP-51), delete your own (NIP-09), or report it (NIP-56).
 */
@Composable
fun NoteMenu(event: Event) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val bookmarks by core.bookmarks.collectAsState()
    var open by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }
    var highlighting by remember { mutableStateOf(false) }
    val mutedThreads by core.mutedThreads.collectAsState()
    val mutedHere = remember(event.id, mutedThreads) { core.mutedThreadsOf(event) }
    val mine = event.pubkey == core.me
    val saved = event.id in bookmarks

    Box {
        IconButton({ open = true }, Modifier.size(32.dp)) {
            Icon(Icons.Rounded.MoreVert, str(R.string.more), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text(if (saved) str(R.string.remove_bookmark) else str(R.string.bookmark)) }, onClick = {
                open = false
                core.scope.act(nav) {
                    core.setBookmarked(event, !saved)
                    nav.say(if (saved) str(R.string.bookmark_removed) else str(R.string.bookmarked))
                }
            })
            DropdownMenuItem(text = { Text(str(R.string.copy_link)) }, onClick = {
                open = false
                context.copy("nostr:" + Nip19.nevent(event.id, listOf(core.hintFor(event.id)).filter { it.isNotEmpty() }, event.pubkey))
                nav.say(str(R.string.link_copied))
            })
            if (event.kind == Kind.NOTE || event.kind == Kind.ARTICLE) {
                DropdownMenuItem(text = { Text(str(R.string.highlight)) }, onClick = {
                    open = false
                    highlighting = true
                })
            }
            DropdownMenuItem(text = { Text(if (mutedHere.isEmpty()) str(R.string.mute_thread) else str(R.string.unmute_thread)) }, onClick = {
                open = false
                core.scope.act(nav) {
                    if (mutedHere.isEmpty()) core.muteThread(event) else core.unmuteThreads(mutedHere)
                    nav.say(if (mutedHere.isEmpty()) str(R.string.thread_muted) else str(R.string.thread_unmuted))
                }
            })
            if (mine) {
                DropdownMenuItem(text = { Text(str(R.string.delete), color = MaterialTheme.colorScheme.error) }, onClick = {
                    open = false
                    deleting = true
                })
            } else {
                DropdownMenuItem(text = { Text(str(R.string.report)) }, onClick = {
                    open = false
                    reporting = true
                })
            }
        }
    }

    if (highlighting) HighlightSheet(event) { highlighting = false }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(str(R.string.delete_this_note)) },
            text = { Text(str(R.string.relays_are_asked_to_remove_it)) },
            confirmButton = {
                TextButton({
                    deleting = false
                    core.scope.act(nav) {
                        core.deleteNote(event)
                        nav.say(str(R.string.note_deleted))
                    }
                }) { Text(str(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ deleting = false }) { Text(str(R.string.cancel)) } },
        )
    }
    if (reporting) {
        var type by remember { mutableStateOf("spam") }
        var mute by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { reporting = false },
            title = { Text(str(R.string.report_this_note)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(str(R.string.reports_are_public_events_on_nostr), style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        REPORT_TYPES.forEach { (id, label) ->
                            FilterChip(type == id, { type = id }, { Text(label) })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(mute, { mute = it })
                        Text(str(R.string.also_mute_x, core.displayName(event.pubkey)))
                    }
                }
            },
            confirmButton = {
                TextButton({
                    reporting = false
                    core.scope.act(nav) {
                        core.report(event, type)
                        // Said first: the report is out even if the mute can't be saved.
                        nav.say(str(R.string.report_sent))
                        if (mute) core.setMuted(event.pubkey, true)
                    }
                }) { Text(str(R.string.report)) }
            },
            dismissButton = { TextButton({ reporting = false }) { Text(str(R.string.cancel)) } },
        )
    }
}

/** Your bookmarked posts (NIP-51). */
@Composable
fun BookmarksScreen() {
    val core = LocalCore.current
    val feed = remember { Feed(core, FeedSource.Bookmarks) }
    DisposableEffect(feed) {
        feed.start()
        onDispose { feed.stop() }
    }
    Column(Modifier.fillMaxSize()) {
        BackBar(str(R.string.bookmarks))
        NoteList(feed, Modifier.weight(1f).padding(top = 8.dp), empty = str(R.string.notes_you_bookmark_show_up_here))
    }
}
