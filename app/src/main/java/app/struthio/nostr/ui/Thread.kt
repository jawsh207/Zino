/*
 * Reading and writing: a post with its replies laid out as a thread, the posts with a hashtag, and
 * the screen for writing a post, with mentions, pictures, voice messages, invoices, polls and quotes.
 */
package app.struthio.nostr.ui

import app.struthio.nostr.str
import app.struthio.nostr.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Poll
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.struthio.nostr.core.Event
import app.struthio.nostr.core.Invoice
import app.struthio.nostr.core.withInvoice
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.addressOf
import app.struthio.nostr.core.threadOrder
import app.struthio.nostr.core.threadRef
import app.struthio.nostr.data.FeedSource
import app.struthio.nostr.data.Upload
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import app.struthio.nostr.data.Feed
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import app.struthio.nostr.core.nowSeconds
import app.struthio.nostr.core.summarizeInvoices
import kotlinx.coroutines.launch

/** Who a comment answers. Tapping it goes to that comment. */
@Composable
private fun ReplyLine(author: String?, onClick: () -> Unit) {
    val core = LocalCore.current
    LaunchedEffect(author) { author?.let(core::wantProfile) }
    Text(
        str(R.string.replying_to_x, author?.let(core::displayName) ?: str(R.string.a_note)),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(bottom = 8.dp).clickable(onClick = onClick),
    )
}

/** Above the comment box: where this comment is going. */
@Composable
private fun ReplyTarget(note: Event, onClear: (() -> Unit)?) {
    val core = LocalCore.current
    LaunchedEffect(note.pubkey) { core.wantProfile(note.pubkey) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                str(R.string.replying_to_x, core.displayName(note.pubkey)),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                summarizeInvoices(note.content).replace('\n', ' '),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onClear != null) IconButton(onClear) { Icon(Icons.Rounded.Close, str(R.string.reply_to_the_opened_note_instead)) }
    }
}

/** A post with its replies, and a box to reply to it or to any reply. */
@Composable
fun ThreadScreen(screen: Screen.Thread) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val focus by produceState<Event?>(core.store.event(screen.id), screen.id) {
        value = core.fetchEvent(screen.id, screen.relays, screen.author)
    }
    val root by produceState<String?>(null, focus) {
        focus?.let { value = core.loadThread(it) }
    }
    val rootId = root ?: focus?.let { threadRef(it).root ?: it.id }
    val events by liveQuery(emptyList<Event>(), rootId) {
        rootId?.let { id ->
            // Comments on an article or editable video may point at its address instead of its id.
            core.store.thread(id, core.store.event(id)?.takeIf { Kind.isAddressable(it.kind) }?.let(::addressOf))
        }.orEmpty()
    }
    // Replies by muted people, with muted words or hashtags, or under a muted reply are left out; the
    // post you opened stays. Opening a thread that is itself muted shows its replies, since you asked for it.
    val mutedThreads by core.mutedThreads.collectAsState()
    val shown = remember(events, rootId, screen.id, mutedThreads) {
        val asked = rootId in mutedThreads || screen.id in mutedThreads
        events.filter {
            it.id == rootId || it.id == screen.id ||
                !(it.pubkey in core.muted.value || core.mutedContent(it) || (!asked && core.mutedThread(it)))
        }
    }
    val notes = remember(shown, rootId) { rootId?.let { threadOrder(shown, it) }.orEmpty() }
    val draft = remember { NoteDraft() }
    var sending by remember { mutableStateOf(false) }
    val attached = remember { mutableStateListOf<Upload>() }
    var invoice by remember { mutableStateOf<Invoice?>(null) }
    var invoicing by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    var replyTo by remember(screen.id) { mutableStateOf<Event?>(null) }
    val target = replyTo ?: focus
    val list = remember(notes, focus) { notes.ifEmpty { listOfNotNull(focus?.let { it to 0 }) } }
    val rows = remember(list) { list.withIndex().associate { (index, row) -> row.first.id to index } }
    val listState = rememberLazyListState()
    val field = remember { FocusRequester() }
    var placed by remember(screen.id) { mutableStateOf(false) }
    // Opens at the note that was tapped. Anything loading above it afterwards doesn't move the view.
    LaunchedEffect(rows) {
        val row = rows[screen.id]
        if (!placed && row != null && notes.isNotEmpty()) {
            placed = true
            if (row > 0) listState.scrollToItem(row)
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        BackBar(if (focus?.kind == Kind.ARTICLE) str(R.string.article) else str(R.string.thread))
        if (focus == null) {
            Loading(Modifier.fillMaxWidth().weight(1f))
        } else {
            LazyColumn(
                Modifier.weight(1f),
                state = listState,
                contentPadding = PaddingValues(horizontal = PageGutter, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(list, key = { _, it -> it.first.id }) { index, (event, depth) ->
                    val parent = threadRef(event).parent
                    NoteCard(
                        event,
                        Modifier.padding(start = (minOf(depth, 3) * 12).dp),
                        detail = event.id == screen.id,
                        shape = segmentShape(index, list.size),
                        highlighted = event.id == target?.id,
                        onReply = {
                            replyTo = it
                            field.requestFocus()
                        },
                        // Everything here is already on screen, so a tap picks what to reply to rather
                        // than opening the same thread again, one more back gesture each time.
                        onClick = {
                            replyTo = if (event.id == focus?.id) null else event
                            field.requestFocus()
                        },
                        top = if (depth > 0 && parent != null) {
                            {
                                ReplyLine(list.getOrNull(rows[parent] ?: -1)?.first?.pubkey ?: threadRef(event).parentAuthor) {
                                    rows[parent]?.let { row -> scope.launch { listState.animateScrollToItem(row) } }
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
            }
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
              Column {
                target?.let { note ->
                    ReplyTarget(note, onClear = if (replyTo != null && note.id != focus?.id) ({ replyTo = null }) else null)
                }
                AttachedImages(attached) { attached.remove(it) }
                invoice?.let { AttachedInvoice(it) { invoice = null } }
                Row(
                    Modifier.fillMaxWidth().padding(8.dp).navigationBarsPadding(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AttachMenuButton(!sending, { attached += it }, onVoice = { recording = true }, onInvoice = { invoicing = true })
                    NoteField(draft, str(R.string.add_a_comment), Modifier.weight(1f).focusRequester(field), maxLines = 4)
                    FilledIconButton(
                        onClick = {
                            val parent = target ?: return@FilledIconButton
                            sending = true
                            scope.act(nav) {
                                try {
                                    core.reply(parent, withInvoice(draft.finalText(core::mentionRelays), invoice), attached.toList())
                                    draft.clear()
                                    attached.clear()
                                    invoice = null
                                    replyTo = null
                                } finally {
                                    sending = false
                                }
                            }
                        },
                        enabled = (draft.value.text.isNotBlank() || attached.isNotEmpty() || invoice != null) && !sending,
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Send, str(R.string.send))
                    }
                }
              }
            }
        }
    }
    if (invoicing) {
        InvoiceSheet({ invoicing = false }) {
            invoicing = false
            invoice = it
        }
    }
    // A voice reply (NIP-A0) goes out on its own; anything typed stays in the box.
    if (recording) {
        VoiceRecorderSheet(onDismiss = { recording = false }) { voice ->
            recording = false
            val parent = target ?: return@VoiceRecorderSheet
            sending = true
            scope.act(nav) {
                try {
                    core.replyVoice(parent, voice.bytes, voice.seconds, voice.waveform)
                    replyTo = null
                    nav.say(str(R.string.voice_message_posted))
                } finally {
                    sending = false
                }
            }
        }
    }
}

/** Posts with a hashtag, and a button to follow it (NIP-51 interests). */
@Composable
fun HashtagScreen(tag: String) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val feed = remember(tag) { Feed(core, FeedSource.Hashtag(tag)) }
    val lists by core.lists.collectAsState()
    val following = remember(lists, tag) { core.followsHashtag(tag) }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(feed) {
        feed.start()
        onDispose { feed.stop() }
    }
    Column(Modifier.fillMaxSize()) {
        BackBar("#$tag") {
            TextButton(
                {
                    busy = true
                    scope.act(nav) {
                        try {
                            core.setFollowedHashtag(tag, !following)
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy,
            ) { Text(if (following) str(R.string.unfollow_hashtag) else str(R.string.follow_hashtag)) }
        }
        NoteList(feed, Modifier.weight(1f))
    }
}

/** Writing a new post, maybe quoting another. */
@Composable
fun ComposeScreen(quoteId: String?) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val draft = remember { NoteDraft(if (quoteId == null) core.noteDraft() else "") }
    var sending by remember { mutableStateOf(false) }
    var sensitive by remember { mutableStateOf(false) }
    val attached = remember { mutableStateListOf<Upload>() }
    var poll by remember { mutableStateOf<PollDraft?>(null) }
    var recording by remember { mutableStateOf(false) }
    var invoice by remember { mutableStateOf<Invoice?>(null) }
    var invoicing by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    val window = LocalWindowInfo.current
    // Opens the keyboard, ready to write. Started from a widget or shortcut, the app's window isn't
    // in front yet, and Android ignores a keyboard asked for before it is.
    LaunchedEffect(Unit) {
        snapshotFlow { window.isWindowFocused }.first { it }
        field.requestFocus()
    }
    val text = draft.value.text
    if (quoteId == null) {
        // Saved as it is typed, so leaving the screen or the app loses nothing.
        LaunchedEffect(text) {
            delay(400)
            if (text != core.noteDraft()) core.keepNoteDraft(text)
        }
        // Your other devices get it when you leave (NIP-37).
        DisposableEffect(Unit) {
            onDispose { core.sendNoteDraft() }
        }
    }
    val quoted by produceState<Event?>(null, quoteId) {
        if (quoteId != null) value = core.fetchEvent(quoteId)
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        BackBar(if (quoteId == null) str(R.string.new_note) else str(R.string.quote_note)) {
            androidx.compose.material3.Button(
                onClick = {
                    sending = true
                    scope.act(nav) {
                        try {
                            val target = quoted
                            val body = withInvoice(draft.finalText(core::mentionRelays), invoice)
                            val building = poll
                            if (building != null) {
                                core.postPoll(body, building.filled, building.multiple, building.days?.let { nowSeconds() + it * 86400L })
                            } else if (target != null) core.quote(target, body, attached.toList()) else core.postNote(body, attached.toList(), sensitive)
                            if (quoteId == null) {
                                core.clearNoteDraft()
                                draft.clear()
                            }
                            nav.pop()
                        } finally {
                            sending = false
                        }
                    }
                },
                enabled = !sending && (quoteId == null || quoted != null) &&
                    (poll?.let { text.isNotBlank() && it.filled.size >= 2 } ?: (text.isNotBlank() || attached.isNotEmpty() || invoice != null)),
                modifier = Modifier.padding(end = 8.dp),
            ) { Text(if (sending) str(R.string.posting_2) else str(R.string.post)) }
        }
        NoteField(draft, if (poll != null) str(R.string.ask_a_question) else str(R.string.what_s_on_your_mind), Modifier.fillMaxWidth().weight(1f).padding(PageGutter).focusRequester(field))
        // A voice message (NIP-A0) is a post of its own: the recording, with no text beside it.
        if (recording) {
            VoiceRecorderSheet(onDismiss = { recording = false }) { voice ->
                recording = false
                sending = true
                scope.act(nav) {
                    try {
                        core.postVoice(voice.bytes, voice.seconds, voice.waveform)
                        nav.say(str(R.string.voice_message_posted))
                    } finally {
                        sending = false
                    }
                }
            }
        }
        if (invoicing) {
            InvoiceSheet({ invoicing = false }) {
                invoicing = false
                invoice = it
            }
        }
        poll?.let { PollEditor(it) }
        AttachedImages(attached) { attached.remove(it) }
        invoice?.let { AttachedInvoice(it) { invoice = null } }
        quoted?.let {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceBright,
                modifier = Modifier.fillMaxWidth().padding(horizontal = PageGutter, vertical = 8.dp),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(core.displayName(it.pubkey), style = MaterialTheme.typography.labelLarge)
                    NoteBody(it, inQuote = true)
                }
            }
        }
        // Down here, just above the keyboard, as the top bar has no room for all of them.
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).navigationBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
            if (poll == null) AttachImageButton { attached += it }
            if (quoteId == null && poll == null) {
                IconButton({ recording = true }, enabled = !sending) { Icon(Icons.Rounded.Mic, str(R.string.record_a_voice_message)) }
            }
            if (poll == null) {
                IconButton({ invoicing = true }, enabled = !sending) { Icon(Icons.Rounded.Bolt, str(R.string.add_an_invoice)) }
            }
            if (quoteId == null) {
                IconButton(
                    {
                        poll = if (poll == null) PollDraft() else null
                        attached.clear()
                        invoice = null
                    },
                    colors = if (poll != null) IconButtonDefaults.filledTonalIconButtonColors() else IconButtonDefaults.iconButtonColors(),
                ) {
                    Icon(Icons.Rounded.Poll, if (poll != null) str(R.string.remove_poll) else str(R.string.add_a_poll))
                }
                IconButton(
                    {
                        sensitive = !sensitive
                        nav.say(if (sensitive) str(R.string.marked_as_sensitive_content) else str(R.string.no_longer_marked_as_sensitive))
                    },
                    colors = if (sensitive) IconButtonDefaults.filledTonalIconButtonColors() else IconButtonDefaults.iconButtonColors(),
                ) {
                    Icon(Icons.Rounded.VisibilityOff, if (sensitive) str(R.string.sensitive_content_on) else str(R.string.sensitive_content_off))
                }
            }
        }
    }
}
