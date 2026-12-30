/*
 * Reading and writing: a post with its replies laid out as a thread, the posts with a hashtag, and
 * the screen for writing a post, with mentions, pictures, voice messages, invoices, polls and quotes.
 */
package app.struthio.nostr.ui

import app.struthio.nostr.data.Core
import app.struthio.nostr.str
import app.struthio.nostr.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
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
import androidx.compose.runtime.mutableIntStateOf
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
import app.struthio.nostr.core.answers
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
import app.struthio.nostr.core.isSensitive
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
                // The line under a covered post mustn't give away what's in it.
                if (isSensitive(note) && !core.revealed.containsKey(note.id)) str(R.string.sensitive_content) else summarizeInvoices(note.content).replace('\n', ' '),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onClear != null) IconButton(onClear) { Icon(Icons.Rounded.Close, str(R.string.reply_to_the_opened_note_instead)) }
    }
}

/** Stands in for the post a reply answers while it's looked for, or when it couldn't be found. */
@Composable
private fun MissingPost(loading: Boolean, onRetry: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                str(if (loading) R.string.loading_the_post_this_answers else R.string.couldn_t_load_the_post_this_answers),
                Modifier.weight(1f).padding(vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!loading) TextButton(onRetry) { Text(str(R.string.retry)) }
        }
    }
}

/** Says a post couldn't be found, with a button to look again. */
@Composable
private fun NotFound(onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(str(R.string.couldn_t_find_that_post), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onRetry) { Text(str(R.string.retry)) }
    }
}

/** A post with its replies, and a box to reply to it or to any reply. */
@Composable
fun ThreadScreen(screen: Screen.Thread) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    // Counts up to look for the post again; [missing] says it couldn't be found.
    var asks by remember(screen.id) { mutableIntStateOf(0) }
    var missing by remember(screen.id) { mutableStateOf(false) }
    val stored = remember(screen.id) { core.store.event(screen.id) }
    val focus by produceState(stored, screen.id, asks) {
        missing = false
        value = core.fetchEvent(screen.id, screen.relays, screen.author)
        missing = value == null
    }
    var root by remember(screen.id) { mutableStateOf<String?>(null) }
    var loading by remember(screen.id) { mutableStateOf(true) }
    var tries by remember(screen.id) { mutableIntStateOf(0) }
    LaunchedEffect(focus, tries) {
        focus?.let {
            loading = true
            root = core.loadThread(it)
            // Long enough for what arrived to be stored and shown.
            delay(500)
            loading = false
        }
    }
    val rootId = root ?: focus?.let { threadRef(it).root ?: it.id }
    val events by liveQuery(emptyList<Event>(), rootId, focus?.id) {
        rootId?.let { core.storedThread(it, focus) }.orEmpty()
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
    val where = "reply:${screen.id}"
    val draft = remember { NoteDraft(core.unsentText(where), core::storedName) }
    KeepUnsent(where, draft.value.text, draft::stored)
    var sending by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
    val attached = remember { mutableStateListOf<Upload>() }
    var invoice by remember { mutableStateOf<Invoice?>(null) }
    var invoicing by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    var replyTo by remember(screen.id) { mutableStateOf<Event?>(null) }
    val target = replyTo ?: focus
    // A recording that couldn't be sent, with the post it answers.
    var unsent by remember { mutableStateOf<Pair<Event, Recording>?>(null) }

    /** Sends a voice reply (NIP-A0), which goes out on its own; anything typed stays in the box. */
    fun sendVoice(parent: Event, voice: Recording) {
        sending = true
        unsent = parent to voice
        core.scope.act(nav) {
            try {
                core.replyVoice(parent, voice.bytes, voice.seconds, voice.waveform)
                unsent = null
                replyTo = null
                nav.say(str(R.string.voice_message_posted))
            } finally {
                sending = false
            }
        }
    }
    val list = remember(notes, focus) { notes.ifEmpty { listOfNotNull(focus?.let { it to 0 }) } }
    val rows = remember(list) { list.withIndex().associate { (index, row) -> row.first.id to index } }
    val listState = rememberLazyListState()
    val field = remember { FocusRequester() }
    var placed by remember(screen.id) { mutableStateOf(false) }
    /** The row of the post an event answers, if it's here. */
    fun answeredRow(event: Event): Int? =
        threadRef(event).parent?.let { rows[it] } ?: list.indexOfFirst { answers(event, it.first) }.takeIf { it >= 0 }

    val isReply = focus?.let { threadRef(it).parent } != null
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged) { if (dragged) placed = true }
    // Opens at the note that was tapped, with what it answers above it. That may still be loading, so
    // it's waited for, unless you scroll first. Anything loading afterwards doesn't move the view.
    LaunchedEffect(rows, loading) {
        val row = rows[screen.id]
        if (placed || row == null || notes.isEmpty()) return@LaunchedEffect
        val answered = focus?.let(::answeredRow)
        if (isReply && answered == null && loading) return@LaunchedEffect
        if (answered == null) {
            if (row > 0) listState.scrollToItem(row)
        } else {
            listState.scrollToItem(answered)
            // Under a long post, or one with many replies, the note would be off the screen: then it
            // goes a third of the way down, with whatever is just above it showing.
            val height = listState.layoutInfo.viewportEndOffset
            val at = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == row }?.offset
            if (at == null || at > height * 2 / 3) listState.scrollToItem(row, -height / 3)
        }
        placed = true
    }
    // The opened reply stands out until you've had time to find it. After that the only mark is on
    // the post you're replying to.
    var fresh by remember(screen.id) { mutableStateOf(true) }
    LaunchedEffect(placed) {
        if (placed) {
            delay(3000)
            fresh = false
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        BackBar(if (focus?.kind == Kind.ARTICLE) str(R.string.article) else str(R.string.thread))
        if (missing) {
            NotFound { asks++ }
        } else if (focus == null) {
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
                    val above = answeredRow(event)
                    // Only the opened note says so: a gap elsewhere in the thread isn't what you came for.
                    val missing = event.id == screen.id && parent != null && events.isNotEmpty() && events.none { answers(event, it) }
                    NoteCard(
                        event,
                        Modifier.padding(start = (minOf(depth, 3) * 12).dp),
                        detail = event.id == screen.id,
                        shape = segmentShape(index, list.size),
                        highlighted = event.id == target?.id,
                        fresh = fresh && isReply && event.id == screen.id,
                        onReply = {
                            replyTo = it
                            field.requestFocus()
                        },
                        // Everything here is already on screen, so a tap picks what to reply to rather
                        // than opening the same thread again, one more back gesture each time.
                        // An article is only a summary here, so that opens to be read.
                        onClick = if (event.kind == Kind.ARTICLE && event.id != screen.id) ({ nav.push(Screen.Thread(event.id)) }) else ({
                            replyTo = if (event.id == focus?.id) null else event
                            field.requestFocus()
                        }),
                        top = if (missing || (depth > 0 && parent != null)) {
                            {
                                ReplyLine(above?.let { list.getOrNull(it)?.first?.pubkey } ?: threadRef(event).parentAuthor) {
                                    above?.let { row -> scope.launch { listState.animateScrollToItem(row) } }
                                }
                                if (missing) MissingPost(loading) { tries++ }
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
                unsent?.takeIf { !sending }?.let { (parent, voice) -> UnsentVoice({ sendVoice(parent, voice) }) { unsent = null } }
                AttachedImages(attached) { attached.remove(it) }
                invoice?.let { AttachedInvoice(it) { invoice = null } }
                Row(
                    Modifier.fillMaxWidth().padding(8.dp).navigationBarsPadding(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AttachMenuButton(!sending, { uploading = it }, { attached += it }, onVoice = { recording = true }, onInvoice = { invoicing = true })
                    NoteField(draft, str(R.string.add_a_comment), Modifier.weight(1f).focusRequester(field), maxLines = 4)
                    FilledIconButton(
                        onClick = {
                            val parent = target ?: return@FilledIconButton
                            sending = true
                            // Taken out of the box at once, so what's typed next isn't cleared with it.
                            val text = withInvoice(draft.finalText(core::mentionRelays), invoice)
                            val media = attached.toList()
                            core.holdText(where, draft.stored())
                            val undo = draft.take()
                            val (answered, added) = replyTo to invoice
                            attached.clear()
                            invoice = null
                            replyTo = null
                            core.scope.act(nav) {
                                try {
                                    core.sendHeld(where) { core.reply(parent, text, media) }
                                } catch (e: Exception) {
                                    undo()
                                    attached.addAll(0, media)
                                    if (invoice == null) invoice = added
                                    if (replyTo == null) replyTo = answered
                                    // The screen may be gone; then this is all that's left of it.
                                    if (core.unsentText(where).isBlank()) core.keepUnsent(where, draft.stored())
                                    throw e
                                } finally {
                                    sending = false
                                }
                            }
                        },
                        enabled = (draft.value.text.isNotBlank() || attached.isNotEmpty() || invoice != null) && !sending && !uploading,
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
    if (recording) {
        VoiceRecorderSheet(onDismiss = { recording = false }) { voice ->
            recording = false
            target?.let { sendVoice(it, voice) }
        }
    }
}

/** Posts with a hashtag, and a button to follow it (NIP-51 interests). */
@Composable
fun HashtagScreen(tag: String) {
    val core = LocalCore.current
    val nav = LocalNav.current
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
                    core.scope.act(nav) {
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
    // A quote is kept on this phone with the post it's about; a new note is a draft on every device.
    val where = quoteId?.let { "quote:$it" }

    /** What's kept of this post from before. */
    fun kept(): String = if (where == null) core.noteDraft() else core.unsentText(where)

    /** Keeps [text] to go on with later, or forgets it when blank. */
    fun keepText(text: String) = if (where == null) core.keepNoteDraft(text) else core.keepUnsent(where, text)
    val draft = remember { NoteDraft(kept(), core::storedName) }
    var sending by remember { mutableStateOf(false) }
    // The text itself is on its way out: nothing is kept of it meanwhile, or leaving now and coming
    // back would offer it again to post a second time.
    var posting by remember { mutableStateOf(false) }
    var sensitive by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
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
    // What was last kept. Only a change made here is, so just looking doesn't write a draft anew.
    val last = remember { arrayOf(draft.stored()) }

    /** Keeps what's written on the phone, if it changed. */
    fun keep() {
        val now = draft.stored()
        if (posting || now == last[0]) return
        last[0] = now
        if (now != kept()) keepText(now)
    }
    // Saved as it is typed, so leaving the app loses nothing.
    LaunchedEffect(text) {
        delay(400)
        keep()
    }
    // The last words typed are kept too when you leave, and your other devices get a new note (NIP-37).
    DisposableEffect(Unit) {
        onDispose {
            keep()
            if (where == null && !posting) core.sendNoteDraft()
        }
    }
    // Counts up to look for the quoted post again; [missing] says it couldn't be found.
    var asks by remember { mutableIntStateOf(0) }
    var missing by remember { mutableStateOf(false) }
    val quoted by produceState<Event?>(null, quoteId, asks) {
        if (quoteId != null) {
            missing = false
            value = core.fetchEvent(quoteId)
            missing = value == null
        }
    }
    // A recording that couldn't be posted.
    var unsent by remember { mutableStateOf<Recording?>(null) }

    /** Posts a voice message, which is a post of its own. */
    fun sendVoice(voice: Recording) {
        sending = true
        unsent = voice
        core.scope.act(nav) {
            try {
                core.postVoice(voice.bytes, voice.seconds, voice.waveform)
                unsent = null
                nav.say(str(R.string.voice_message_posted))
            } finally {
                sending = false
            }
        }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        BackBar(if (quoteId == null) str(R.string.new_note) else str(R.string.quote_note)) {
            androidx.compose.material3.Button(
                onClick = {
                    sending = true
                    posting = true
                    val written = draft.stored()
                    val from = where ?: Core.NEW_NOTE
                    core.holdText(from, written)
                    keepText("")
                    core.scope.act(nav) {
                        try {
                            val target = quoted
                            val body = withInvoice(draft.finalText(core::mentionRelays), invoice)
                            val building = poll
                            core.sendHeld(from) {
                                when {
                                    building != null ->
                                        core.postPoll(body, building.filled, building.multiple, building.days?.let { nowSeconds() + it * 86400L }, sensitive)
                                    target != null -> core.quote(target, body, attached.toList())
                                    else -> core.postNote(body, attached.toList(), sensitive)
                                }
                            }
                            draft.clear()
                            last[0] = ""
                            // Blanks the copy on your relays too.
                            if (where == null) core.sendNoteDraft()
                            // Does nothing if the screen was left meanwhile, so it can't close another.
                            scope.launch { nav.pop() }
                        } catch (e: Exception) {
                            // Not posted: kept again, before anything begun since.
                            keepText(listOf(written, kept()).filter { it.isNotBlank() }.joinToString("\n\n"))
                            last[0] = written
                            throw e
                        } finally {
                            posting = false
                            sending = false
                        }
                    }
                },
                enabled = !sending && !uploading && (quoteId == null || quoted != null) &&
                    (poll?.let { text.isNotBlank() && it.filled.size >= 2 } ?: (text.isNotBlank() || attached.isNotEmpty() || invoice != null)),
                modifier = Modifier.padding(end = 8.dp),
            ) { Text(if (sending) str(R.string.posting_2) else str(R.string.post)) }
        }
        NoteField(draft, if (poll != null) str(R.string.ask_a_question) else str(R.string.what_s_on_your_mind), Modifier.fillMaxWidth().weight(1f).padding(PageGutter).focusRequester(field))
        // A voice message (NIP-A0) is a post of its own: the recording, with no text beside it.
        if (recording) {
            VoiceRecorderSheet(onDismiss = { recording = false }) { voice ->
                recording = false
                sendVoice(voice)
            }
        }
        unsent?.takeIf { !sending }?.let { voice -> UnsentVoice({ sendVoice(voice) }) { unsent = null } }
        if (invoicing) {
            InvoiceSheet({ invoicing = false }) {
                invoicing = false
                invoice = it
            }
        }
        poll?.let { PollEditor(it) }
        AttachedImages(attached) { attached.remove(it) }
        invoice?.let { AttachedInvoice(it) { invoice = null } }
        if (missing) NotFound { asks++ }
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
            if (poll == null) AttachImageButton({ uploading = it }) { attached += it }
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
