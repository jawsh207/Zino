/*
 * How a post looks everywhere: its header, its subject (NIP-14), its text with working links,
 * mentions and custom emoji, its pictures, videos, polls, invoices and quoted posts, highlights
 * (NIP-84), voice messages (NIP-A0), a way to open kinds it doesn't draw elsewhere (NIP-89), a
 * content warning when there is one, and the buttons to reply, boost, react and zap.
 */
package app.struthio.nostr.ui

import androidx.compose.ui.semantics.selected
import app.struthio.nostr.str
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material.icons.rounded.Check
import app.struthio.nostr.core.bolt11Msats
import app.struthio.nostr.core.formatSats
import app.struthio.nostr.R
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.struthio.nostr.core.cut
import app.struthio.nostr.core.Entity
import app.struthio.nostr.core.Event
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.Media
import app.struthio.nostr.core.Nip19
import app.struthio.nostr.core.Part
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.text.AnnotatedString
import app.struthio.nostr.core.Invoice
import app.struthio.nostr.core.Poll
import app.struthio.nostr.core.emojiMap
import app.struthio.nostr.core.noteImages
import app.struthio.nostr.core.noteVideos
import app.struthio.nostr.core.videoThumbnails
import app.struthio.nostr.core.pictures
import app.struthio.nostr.core.titleOf
import app.struthio.nostr.core.subjectOf
import app.struthio.nostr.core.highlightOf
import app.struthio.nostr.core.voiceOf
import app.struthio.nostr.core.AppHandler
import app.struthio.nostr.core.labelOf
import app.struthio.nostr.core.value
import app.struthio.nostr.core.videoPost
import app.struthio.nostr.core.parseContent
import app.struthio.nostr.core.parsePoll
import app.struthio.nostr.core.parseList
import app.struthio.nostr.core.repostedEvent
import app.struthio.nostr.core.values
import app.struthio.nostr.core.videoEmbed
import app.struthio.nostr.data.Profile
import app.struthio.nostr.data.Stats

/** A list entry: a note, or a boost wrapped around one. */
@Composable
fun FeedItem(event: Event, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(24.dp)) {
    val core = LocalCore.current
    if (core.deleted.containsKey(event.id)) return
    if (event.kind == Kind.REPOST || event.kind == Kind.GENERIC_REPOST) {
        // Read once, as checking the signature again on every redraw would slow scrolling.
        val carried = remember(event.id) { repostedEvent(event) }
        val inner by produceState(carried, event.id) {
            if (value == null) {
                event.tags.values("e").lastOrNull()?.let { value = core.fetchEvent(it, author = null) }
            }
        }
        val note = inner ?: return
        if (note.isExpired() || core.deleted.containsKey(note.id)) return
        if (hiddenByMutes(note)) return
        NoteCard(note, modifier, boostedBy = event.pubkey, shape = shape)
    } else {
        NoteCard(event, modifier, shape = shape)
    }
}

/** True if your mutes hide this post, kept up to date as they change. */
@Composable
private fun hiddenByMutes(event: Event?): Boolean {
    val core = LocalCore.current
    val people by core.muted.collectAsState()
    val words by core.mutedWords.collectAsState()
    val tags by core.mutedTags.collectAsState()
    val threads by core.mutedThreads.collectAsState()
    return remember(event?.id, people, words, tags, threads) { event != null && core.hides(event) }
}

/** A post as a card in a feed, with its header, body and buttons. Tapping it opens the thread. */
@Composable
fun NoteCard(
    event: Event,
    modifier: Modifier = Modifier,
    boostedBy: String? = null,
    detail: Boolean = false,
    shape: Shape = RoundedCornerShape(24.dp),
    highlighted: Boolean = false,
    /** Marks a note just opened from elsewhere, in the colour of unread messages; it fades when this ends. */
    fresh: Boolean = false,
    onReply: ((Event) -> Unit)? = null,
    top: (@Composable () -> Unit)? = null,
    /** What a tap does; opening the note's thread unless said otherwise. */
    onClick: (() -> Unit)? = null,
) {
    val nav = LocalNav.current
    val background = when {
        fresh -> MaterialTheme.colorScheme.secondaryContainer
        highlighted -> MaterialTheme.colorScheme.surfaceContainerHighest
        else -> MaterialTheme.colorScheme.surfaceBright
    }
    val color by animateColorAsState(background, tween(600), label = "note")
    Surface(
        onClick = onClick ?: { nav.push(Screen.Thread(event.id)) },
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = color,
        // The colours halfway through the fade have no text colour of their own.
        contentColor = contentColorFor(background),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = if (boostedBy != null) 12.dp else 16.dp, bottom = 8.dp)) {
            boostedBy?.let { BoostLine(it) }
            top?.invoke()
            NoteHeader(event)
            NoteBody(event, detail)
            Actions(event, onReply)
        }
    }
}

/** The line above a boosted post saying who boosted it. */
@Composable
private fun BoostLine(pubkey: String) {
    val core = LocalCore.current
    LaunchedEffect(pubkey) { core.wantProfile(pubkey) }
    Row(
        Modifier.padding(start = 4.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Rounded.Repeat, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            str(R.string.x_boosted, core.displayName(pubkey)),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * What identifies someone under their name: their Nostr address once it's checked (NIP-05), and
 * until then the start and end of their npub, as anyone can claim any address.
 */
internal fun addressLine(pubkey: String, profile: Profile?): String =
    profile?.takeIf { it.verified }?.nip05?.removePrefix("_@") ?: Nip19.npub(pubkey).let { it.take(12) + "…" + it.takeLast(4) }

/** The author's picture, name, Nostr address and how long ago the post was made. */
@Composable
fun NoteHeader(event: Event) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val profile = core.profiles[event.pubkey]
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Avatar(event.pubkey) { nav.push(Screen.Profile(event.pubkey)) }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                EmojiText(
                    core.richName(event.pubkey),
                    profile?.emoji.orEmpty(),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (profile?.verified == true) {
                    Icon(Icons.Rounded.Verified, str(R.string.verified), Modifier.padding(start = 4.dp).size(14.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Text(
                    " · " + relativeTime(event.createdAt),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                addressLine(event.pubkey, profile),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        NoteMenu(event)
    }
}

/**
 * A post's text cut into parts, with what goes under it: pictures, videos, quotes, a link preview,
 * a poll and invoices.
 */
private class Body(
    val parts: List<Part>,
    val images: List<Media>,
    val videos: List<String>,
    val thumbnails: Map<String, String>,
    val quotes: List<Entity>,
    val preview: String?,
    val emoji: Map<String, String>,
    val poll: Poll?,
    val invoices: List<Invoice>,
    val unknownLinks: List<String>,
)

/**
 * Text cut to [limit] lines, with Show more under it when that leaves something out. In a thread a
 * tap on a post picks it to reply to, so this is the way to read the rest.
 */
@Composable
private fun FoldedText(
    text: AnnotatedString,
    limit: Int,
    id: String,
    modifier: Modifier,
    style: TextStyle,
    color: Color,
    foldable: Boolean = true,
    inlineContent: Map<String, InlineTextContent> = emptyMap(),
) {
    var open by rememberSaveable(id) { mutableStateOf(false) }
    var cut by remember(id) { mutableStateOf(false) }
    Text(
        text,
        modifier = modifier,
        style = style,
        color = color,
        maxLines = if (open) Int.MAX_VALUE else limit,
        overflow = TextOverflow.Ellipsis,
        inlineContent = inlineContent,
        onTextLayout = { if (!open) cut = it.hasVisualOverflow },
    )
    if (foldable && (open || cut)) {
        Text(
            str(if (open) R.string.show_less else R.string.show_more),
            Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = !open }.padding(vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** A post's content, hidden behind a button when it has a content warning (NIP-36). */
@Composable
fun NoteBody(event: Event, detail: Boolean = false, inQuote: Boolean = false) {
    val warning = event.tags.firstOrNull { it.firstOrNull() == "content-warning" }
    val core = LocalCore.current
    if (warning != null && !core.revealed.containsKey(event.id)) {
        Surface(
            onClick = { core.revealed[event.id] = true },
            modifier = Modifier.padding(top = 10.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(str(R.string.sensitive_content), style = MaterialTheme.typography.titleSmall)
                warning.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text(str(R.string.tap_to_show), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        return
    }
    if (event.kind == Kind.ARTICLE) {
        if (detail) ArticleBody(event) else ArticleCard(event, inQuote)
        return
    }
    if (event.kind == Kind.HIGHLIGHT) {
        HighlightBody(event, detail, inQuote)
        return
    }
    if (event.kind !in Kind.DRAWN) {
        OtherKind(event, inQuote)
        return
    }
    if (event.kind == Kind.VOICE || event.kind == Kind.VOICE_REPLY) {
        val voice = remember(event.id) { voiceOf(event) }
        if (voice != null) VoicePlayer(voice.url, voice.seconds, voice.waveform) else NoteContent(event, detail, inQuote)
        return
    }
    NoteContent(event, detail, inQuote)
}

/**
 * An event of a kind Zino doesn't draw: its title or name if it has one, its summary and the start
 * of its content, and a button to open it in an app that can (NIP-89).
 */
@Composable
private fun OtherKind(event: Event, inQuote: Boolean) {
    var choosing by remember(event.id) { mutableStateOf(false) }
    val title = labelOf(event)
    val about = listOfNotNull(event.tags.value("summary"), event.content.takeUnless { it.trimStart().startsWith("{") })
        .map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n\n").takeIf { it.isNotEmpty() }
        ?: str(R.string.a_kind_x_event, event.kind)
    if (title != null) {
        Text(
            title,
            modifier = Modifier.padding(top = if (inQuote) 4.dp else 12.dp),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    FoldedText(
        AnnotatedString(about),
        limit = if (inQuote) 3 else 8,
        id = event.id,
        modifier = Modifier.padding(top = if (inQuote || title != null) 4.dp else 12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        foldable = !inQuote,
    )
    if (inQuote) return
    OutlinedButton({ choosing = true }, Modifier.padding(top = 8.dp)) { Text(str(R.string.open_in_another_app)) }
    if (choosing) HandlerSheet(event) { choosing = false }
}

/**
 * Where to open an event: an app on this phone that takes `nostr:` links, or one of the web apps
 * that say they handle its kind, those recommended by people you follow first.
 */
@Composable
private fun HandlerSheet(event: Event, onDismiss: () -> Unit) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val code = remember(event.id) {
        if (Kind.isAddressable(event.kind)) Nip19.naddr(event.tags.value("d").orEmpty(), event.pubkey, event.kind)
        else Nip19.nevent(event.id, author = event.pubkey)
    }
    val handlers by produceState<List<AppHandler>?>(null, event.kind) { value = runCatching { core.handlersFor(event.kind) }.getOrDefault(emptyList()) }
    /** Opens a link in whatever app takes it, saying so if none does. */
    fun open(link: String, chooser: Boolean) {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(link))
        val intent = if (chooser) {
            // Zino takes nostr: links too, so it's left out of the choice.
            Intent.createChooser(view, str(R.string.open_in_another_app))
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(android.content.ComponentName(context, app.struthio.nostr.MainActivity::class.java)))
        } else {
            view
        }
        if (runCatching { context.startActivity(intent) }.isFailure) nav.say(str(R.string.no_app_can_open_this))
        onDismiss()
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(str(R.string.open_in_another_app), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
            DropdownMenuItem(text = { Text(str(R.string.an_app_on_this_phone)) }, onClick = { open("nostr:$code", chooser = true) })
            val list = handlers
            when {
                list == null -> Text(str(R.string.looking_for_apps), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                list.isEmpty() -> Text(str(R.string.no_web_apps_found_for_this), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                else -> list.take(8).forEach { handler ->
                    val link = handler.linkFor(code) ?: return@forEach
                    DropdownMenuItem(
                        text = { Text(handler.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = handler.picture?.let { { NetImage(it, 32.dp, Modifier.size(32.dp).clip(RoundedCornerShape(8.dp))) } },
                        onClick = { open(link, chooser = false) },
                    )
                }
            }
        }
    }
}

/**
 * A highlight (NIP-84): what the highlighter said, the marked passage beside a bar, and where it's
 * from, as a quoted post or a link to the web page.
 */
@Composable
private fun HighlightBody(event: Event, detail: Boolean, inQuote: Boolean) {
    val context = LocalContext.current
    val highlight = remember(event.id) { highlightOf(event) }
    val style = if (inQuote) TextStyle(fontSize = 14.sp, lineHeight = 20.sp) else TextStyle(fontSize = 15.sp, lineHeight = 22.sp)
    highlight.comment?.let {
        Text(it, modifier = Modifier.padding(top = if (inQuote) 4.dp else 12.dp), style = style, color = MaterialTheme.colorScheme.onSurface)
    }
    Row(Modifier.padding(top = if (inQuote) 6.dp else 12.dp).height(IntrinsicSize.Min)) {
        Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.primary))
        Column(Modifier.padding(start = 12.dp)) {
            FoldedText(
                AnnotatedString(highlight.text),
                limit = if (detail) Int.MAX_VALUE else if (inQuote) 4 else 10,
                id = event.id,
                modifier = Modifier,
                style = style.copy(fontStyle = FontStyle.Italic),
                color = MaterialTheme.colorScheme.onSurface,
                foldable = !inQuote,
            )
        }
    }
    if (inQuote) return
    val source = highlight.source
    val url = highlight.url
    if (source != null) {
        QuoteCard(source)
    } else if (url != null) {
        Text(
            str(R.string.highlighted_from_x, Uri.parse(url).host ?: url),
            modifier = Modifier.padding(top = 8.dp).clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** A post's text and everything shown under it. */
@Composable
private fun NoteContent(event: Event, detail: Boolean, inQuote: Boolean) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val body = remember(event.id) {
        // A picture post's pictures come from its imeta tags; a video post's video is shown on its own.
        val images = ((if (event.kind == Kind.PICTURE) pictures(event) else emptyList()) + noteImages(event)).distinctBy { it.url }
        val videos = if (event.kind in Kind.VIDEOS) emptyList() else noteVideos(event)
        val mediaUrls = images.map { it.url }.toSet() + videos
        val parts = parseContent(event.content)
        val quotes = parts.filterIsInstance<Part.Mention>().map { it.entity }.filter { it is Entity.Note || it is Entity.Address }
        Body(
            parts.filterNot {
                (it is Part.Link && it.url in mediaUrls) || (it is Part.Mention && (it.entity is Entity.Note || it.entity is Entity.Address))
            },
            images,
            videos,
            videoThumbnails(event),
            quotes,
            parts.filterIsInstance<Part.Link>().firstOrNull { it.url !in mediaUrls }?.url,
            emojiMap(event.tags),
            parsePoll(event),
            parts.filterIsInstance<Part.Lightning>().map { it.invoice },
            // Links that may still be pictures: files named by their hash alone, as Blossom servers do.
            parts.filterIsInstance<Part.Link>().map { it.url }.filter { it !in mediaUrls && mayBePicture(it) }.distinct().take(MAX_PROBED),
        )
    }
    // Those links' type is asked once, with link previews on, and kept on disk.
    val probed by produceState(emptyList<Media>(), event.id) {
        if (!inQuote && body.unknownLinks.isNotEmpty() && core.linkPreviewsEnabled()) {
            value = body.unknownLinks.filter { core.linkInfo(it)?.media == "image" }.map { Media(it, null) }
        }
    }
    val images = remember(body, probed) { body.images + probed }
    val probedUrls = remember(probed) { probed.map { it.url }.toSet() }
    val text = linkedText(if (probedUrls.isEmpty()) body.parts else body.parts.filterNot { it is Part.Link && it.url in probedUrls }, body.emoji)
    val titled = event.kind == Kind.PICTURE || event.kind in Kind.VIDEOS
    // A note's NIP-14 subject shows the same way as a picture or video post's title.
    val heading = if (titled) titleOf(event) else if (event.kind == Kind.NOTE) subjectOf(event.tags) else null
    // Some posts repeat their title as the start of their text; once is enough.
    heading?.takeUnless { event.content.trimStart().startsWith(it) }?.let {
        Text(
            it,
            modifier = Modifier.padding(top = if (inQuote) 4.dp else 12.dp),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = if (detail) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    val trimmed = text.length > 0 && text.text.isNotBlank()
    if (trimmed) {
        FoldedText(
            if (text.text.endsWith("\n\n")) text.subSequence(0, text.length - 2) else text,
            limit = if (detail) Int.MAX_VALUE else if (inQuote) 5 else if (titled) 4 else 16,
            id = event.id,
            modifier = Modifier.padding(top = if (inQuote) 4.dp else 12.dp),
            style = if (inQuote) TextStyle(fontSize = 14.sp, lineHeight = 20.sp) else TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
            color = MaterialTheme.colorScheme.onSurface,
            foldable = !inQuote,
            inlineContent = emojiImages(body.emoji),
        )
    } else {
        Spacer(Modifier.height(4.dp))
    }
    if (event.kind in Kind.VIDEOS && !inQuote) videoPost(event)?.let {
        VideoCard(it.url, it.thumbnail, aspect = if (it.portrait) 4f / 5f else 16f / 9f, seconds = it.seconds)
    }
    body.poll?.let { PollCard(event, it) }
    body.invoices.forEach { InvoiceCard(it) }
    var viewing by remember(event.id) { mutableStateOf<Int?>(null) }
    if (images.isNotEmpty()) ImageGrid(images, detail) { viewing = it }
    viewing?.let { start -> ImageViewer(images.map { it.url }, start, images.map { it.alt }) { viewing = null } }
    if (!inQuote) {
        body.videos.take(2).forEach { VideoCard(it, body.thumbnails[it]) }
        if (images.isEmpty() && body.videos.isEmpty()) body.preview?.let { link ->
            val embed = if (core.videoEmbedsEnabled()) videoEmbed(link) else null
            when {
                embed != null -> EmbedCard(link, embed)
                core.linkPreviewsEnabled() -> LinkPreview(link)
            }
        }
        body.quotes.take(2).forEach { QuoteCard(it) }
    }
}

/**
 * A post's pictures as a grid: one on its own in its own shape, two side by side, three as one
 * large and two small, four or more two by two. In a feed four tiles show, the last saying how many
 * more there are; a post opened on its own shows them all. Tapping one opens them all, from there.
 */
@Composable
private fun ImageGrid(images: List<Media>, detail: Boolean, open: (Int) -> Unit) {
    val gap = 4.dp
    val shape = RoundedCornerShape(20.dp)

    /** One picture filling its cell; [more] covers it with a count of the pictures not shown. */
    @Composable
    fun Tile(index: Int, modifier: Modifier, more: Int = 0) {
        Box(modifier.clickable { open(index) }) {
            NetImage(images[index].url, 200.dp, Modifier.matchParentSize(), blurhash = images[index].blurhash, description = images[index].alt ?: str(R.string.image))
            if (more > 0) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                    Text("+$more", color = Color.White, style = MaterialTheme.typography.headlineMedium)
                }
            }
        }
    }

    val frame = Modifier.padding(top = 10.dp).fillMaxWidth().clip(shape)
    when {
        images.size == 1 -> Tile(0, frame.aspectRatio((images[0].aspect ?: 1.5f).coerceIn(0.7f, 2.4f)))
        images.size == 2 -> Row(frame.aspectRatio(2f), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Tile(0, Modifier.weight(1f).fillMaxHeight())
            Tile(1, Modifier.weight(1f).fillMaxHeight())
        }
        images.size == 3 -> Row(frame.aspectRatio(1.5f), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Tile(0, Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                Tile(1, Modifier.weight(1f).fillMaxWidth())
                Tile(2, Modifier.weight(1f).fillMaxWidth())
            }
        }
        !detail -> Column(frame.aspectRatio(1f), verticalArrangement = Arrangement.spacedBy(gap)) {
            for (row in 0..1) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    Tile(row * 2, Modifier.weight(1f).fillMaxHeight())
                    Tile(row * 2 + 1, Modifier.weight(1f).fillMaxHeight(), more = if (row == 1) images.size - 4 else 0)
                }
            }
        }
        else -> Column(frame, verticalArrangement = Arrangement.spacedBy(gap)) {
            images.indices.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth().aspectRatio(if (pair.size == 2) 2f else 1.5f), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    pair.forEach { Tile(it, Modifier.weight(1f).fillMaxHeight()) }
                }
            }
        }
    }
}

/** True if a link could be a picture without saying so: no file ending, as files named by their hash have. */
private fun mayBePicture(url: String): Boolean {
    val path = url.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')
    val last = path.substringAfterLast('/')
    return '.' !in last && last.length >= 32
}

private const val MAX_PROBED = 6

/** A post or article quoted inside another, as a small card. */
@Composable
internal fun QuoteCard(ref: Entity) {
    val core = LocalCore.current
    val nav = LocalNav.current
    // A note by id, or an article or editable video by address.
    val stored = remember(ref) {
        when (ref) {
            is Entity.Note -> core.store.event(ref.id)
            is Entity.Address -> core.store.address(ref.kind, ref.author, ref.identifier)
            else -> null
        }
    }
    var missing by remember(ref) { mutableStateOf(false) }
    val quoted by produceState(stored, ref) {
        if (value == null) {
            value = when (ref) {
                is Entity.Note -> core.fetchEvent(ref.id, ref.relays, ref.author)
                is Entity.Address -> core.fetchAddress(ref.kind, ref.author, ref.identifier, ref.relays)
                else -> null
            }
            missing = value == null
        }
    }
    val event = quoted
    var asked by remember(ref) { mutableStateOf(false) }
    if (hiddenByMutes(event) && !asked) {
        Surface(
            onClick = { asked = true },
            modifier = Modifier.padding(top = 10.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Text(str(R.string.hidden_by_your_mutes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(str(R.string.tap_to_show), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        return
    }
    Surface(
        onClick = { event?.let { nav.push(screenFor(it)) } ?: (ref as? Entity.Note)?.let { nav.push(Screen.Thread(it.id)) } },
        modifier = Modifier.padding(top = 10.dp).fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (event == null) {
                Text(str(if (missing) R.string.couldn_t_find_that_post else R.string.loading_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LaunchedEffect(event.pubkey) { core.wantProfile(event.pubkey) }
                Row {
                    Text(
                        core.displayName(event.pubkey),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(" · " + relativeTime(event.createdAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (event.kind in Kind.SETS) ListSummary(parseList(event)) else NoteBody(event, inQuote = true)
            }
        }
    }
}

/** A button whose corners tighten when selected, the Expressive shape change from the mockup. */
@Composable
private fun RowScope.ActionButton(
    icon: ImageVector?,
    label: String,
    selected: Boolean,
    selectedColor: Color,
    onSelectedColor: Color,
    description: String,
    weight: Float = 1f,
    glyphs: String = "",
    emoji: Map<String, String> = emptyMap(),
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val radius by animateDpAsState(if (selected) 14.dp else 22.dp, label = "corner")
    Surface(
        modifier = Modifier
            .weight(weight)
            .height(44.dp)
            .clip(RoundedCornerShape(radius))
            .combinedClickable(onLongClick = onLongClick, onClickLabel = description, onClick = onClick)
            // This replaces the texts inside, so the count is part of it.
            .semantics {
                contentDescription = listOf(description, glyphs, label).filter { it.isNotEmpty() }.joinToString(", ")
                this.selected = selected
            },
        shape = RoundedCornerShape(radius),
        color = if (selected) selectedColor else Color.Transparent,
        contentColor = if (selected) onSelectedColor else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.size(20.dp))
            if (glyphs.isNotEmpty()) EmojiText(glyphs, emoji, style = TextStyle(fontSize = 16.sp), maxLines = 1)
            if (label.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                Text(label, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
}

/** The reply, boost, react and zap buttons with their counts. */
@Composable
private fun Actions(event: Event, onReply: ((Event) -> Unit)? = null) {
    val core = LocalCore.current
    val nav = LocalNav.current
    LaunchedEffect(event.id) { core.wantStats(event.id) }
    val stats = core.stats[event.id] ?: Stats()
    val colors = MaterialTheme.colorScheme
    var boostMenu by remember { mutableStateOf(false) }
    var zapping by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }

    Row(
        Modifier.padding(top = 8.dp).padding(horizontal = 0.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ActionButton(
            Icons.Outlined.ChatBubbleOutline, count(stats.comments.toLong()), false, colors.secondaryContainer,
            colors.onSecondaryContainer, str(R.string.comments),
        ) { if (onReply != null) onReply(event) else nav.push(Screen.Thread(event.id)) }
        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
            Row {
                ActionButton(
                    Icons.Rounded.Repeat, count(stats.boosts.toLong()), stats.mineBoosted, colors.primaryContainer,
                    colors.onPrimaryContainer, str(R.string.boost_or_quote),
                ) { boostMenu = true }
            }
            DropdownMenu(boostMenu, { boostMenu = false }) {
                val boosted = stats.mineBoosted
                DropdownMenuItem(text = { Text(str(if (boosted) R.string.undo_boost else R.string.boost)) }, onClick = {
                    boostMenu = false
                    core.scope.act(nav) { if (boosted) core.unboost(event) else core.boost(event) }
                })
                DropdownMenuItem(text = { Text(str(R.string.quote)) }, onClick = {
                    boostMenu = false
                    nav.push(Screen.Compose(quote = event.id))
                })
            }
        }
        val shown = (listOfNotNull(stats.mine) + stats.top).distinct().take(2).joinToString("")
        ActionButton(
            Icons.Outlined.FavoriteBorder.takeIf { shown.isEmpty() },
            count(stats.reactions.toLong()), stats.mine != null, colors.secondaryContainer,
            colors.onSecondaryContainer, str(R.string.reactions),
            glyphs = shown,
            emoji = stats.emoji,
            onLongClick = { picking = true },
        ) {
            // A tap gives a purple heart, and a second tap takes the reaction back.
            core.scope.act(nav) { if (stats.mine != null) core.unreact(event) else core.react(event) }
        }
        ActionButton(
            if (stats.mineZapped) Icons.Rounded.Bolt else Icons.Outlined.Bolt,
            count(stats.zapMsats / 1000), stats.mineZapped, colors.tertiaryContainer,
            colors.onTertiaryContainer, str(R.string.zaps), 1.15f,
        ) { zapping = true }
    }
    if (zapping) ZapSheet(event, event.pubkey) { zapping = false }
    if (picking) {
        EmojiSheet({ emoji ->
            picking = false
            core.scope.act(nav) { core.react(event, emoji) }
        }) { picking = false }
    }
}

/** A count for a button, blank when zero. */
private fun count(n: Long) = if (n > 0) compact(n) else ""

/** Choosing how many sats to zap, with an optional message. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ZapSheet(event: Event?, recipient: String, onDismiss: () -> Unit) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var amount by remember { mutableStateOf(core.zapDefault().toString()) }
    var comment by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // Without a connected wallet, a split zap has an invoice for each person, to pay in another app.
    var invoices by remember { mutableStateOf(emptyList<String>()) }
    var opened by remember { mutableStateOf(emptySet<Int>()) }

    /** Opens an invoice in the phone's wallet app. */
    fun open(invoice: String) = context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("lightning:$invoice")))

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(str(R.string.zap_x, core.displayName(recipient)), style = MaterialTheme.typography.titleLarge)
            if (invoices.isNotEmpty()) {
                Text(str(R.string.this_zap_is_split), style = MaterialTheme.typography.bodyMedium)
                invoices.forEachIndexed { index, invoice ->
                    FilledTonalButton(
                        onClick = {
                            scope.act(nav) {
                                open(invoice)
                                opened = opened + index
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (index in opened) Icon(Icons.Rounded.Check, null, Modifier.padding(end = 8.dp))
                        Text(str(R.string.pay_share_x_of_x, index + 1, invoices.size, formatSats(bolt11Msats(invoice) ?: 0L)))
                    }
                }
                return@Column
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(21L, 100L, 500L, 1000L, 5000L).forEach { value ->
                    FilterChip(amount == value.toString(), { amount = value.toString() }, { Text(compact(value)) })
                }
            }
            OutlinedTextField(
                amount,
                { amount = it.filter(Char::isDigit).take(9) },
                label = { Text(str(R.string.amount_in_sats)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(comment, { comment = it }, label = { Text(str(R.string.comment_optional)) }, modifier = Modifier.fillMaxWidth())
            Button(
                onClick = {
                    val sats = amount.toLongOrNull() ?: 0
                    if (sats <= 0) return@Button
                    busy = true
                    // In the app's own scope, so closing the sheet doesn't lose how the zap went.
                    core.scope.act(nav) {
                        try {
                            core.setZapDefault(sats)
                            val toPay = core.zap(event, recipient.takeIf { event == null }, sats, comment)
                            if (toPay.size > 1) {
                                invoices = toPay
                                return@act
                            }
                            // Once the sheet is gone, no other app should open out of nowhere.
                            if (toPay.isNotEmpty() && !scope.isActive) return@act
                            toPay.forEach(::open)
                            nav.say(str(if (toPay.isEmpty()) R.string.zap_sent else R.string.opened_in_your_wallet_app))
                            scope.launch { onDismiss() }
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Icon(Icons.Rounded.Bolt, null)
                Spacer(Modifier.width(8.dp))
                Text(if (busy) str(R.string.zapping) else str(R.string.zap))
            }
        }
    }
}

/** Makes anything tappable. */
fun Modifier.tap(onClick: () -> Unit) = clickable(onClick = onClick)

/**
 * Text with working links, as notes and profile bios show it: web addresses open in the browser,
 * hashtags and mentioned people open in Zino, and so do linked notes when they aren't quoted.
 */
@Composable
fun linkedText(parts: List<Part>, emoji: Map<String, String>): AnnotatedString {
    val core = LocalCore.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val linkStyle = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium))
    val mentions = remember(parts) { parts.filterIsInstance<Part.Mention>().mapNotNull { (it.entity as? Entity.Profile)?.pubkey } }
    LaunchedEffect(mentions) { mentions.forEach(core::wantProfile) }
    return buildAnnotatedString {
        for (part in parts) {
            when (part) {
                is Part.Text -> appendEmoji(part.text, emoji)
                is Part.Lightning -> Unit
                is Part.Tag -> withLink(
                    LinkAnnotation.Clickable("tag", linkStyle) { nav.push(Screen.Hashtag(part.tag)) },
                ) { append("#" + part.tag) }
                is Part.Link -> withLink(
                    LinkAnnotation.Clickable("url", linkStyle) {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(part.url))) }
                    },
                ) { append(part.url.removePrefix("https://").removePrefix("http://").let { if (it.length > 40) it.cut(38) + "…" else it }) }
                is Part.Mention -> when (val entity = part.entity) {
                    is Entity.Profile -> withLink(LinkAnnotation.Clickable("user", linkStyle) { nav.push(Screen.Profile(entity.pubkey)) }) {
                        append("@" + core.displayName(entity.pubkey))
                    }
                    is Entity.Note -> withLink(LinkAnnotation.Clickable("note", linkStyle) {
                        nav.push(Screen.Thread(entity.id, entity.relays, entity.author))
                    }) { append(str(R.string.link_to_a_note)) }
                    is Entity.Address -> withLink(LinkAnnotation.Clickable("note", linkStyle) {
                        core.scope.launch {
                            val found = core.fetchAddress(entity.kind, entity.author, entity.identifier, entity.relays)
                            withContext(Dispatchers.Main) {
                                if (found != null) nav.push(screenFor(found)) else nav.say(str(R.string.couldn_t_find_that_post))
                            }
                        }
                    }) { append(str(R.string.link_to_a_post)) }
                    else -> append(part.raw.take(24) + "…")
                }
            }
        }
    }
}
