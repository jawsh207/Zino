/*
 * Small pieces shared by many screens: loading pictures with a memory cache, avatars, custom emoji
 * in text, list rows, unread markers, and formatting times and counts.
 */
package app.struthio.nostr.ui

import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import app.struthio.nostr.core.Blurhash
import androidx.compose.ui.graphics.ImageBitmap
import app.struthio.nostr.str
import app.struthio.nostr.R
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.struthio.nostr.core.Hex
import app.struthio.nostr.core.sha256
import app.struthio.nostr.core.splitEmoji
import app.struthio.nostr.data.Core
import app.struthio.nostr.data.UserError
import app.struthio.nostr.net.AppLog
import app.struthio.nostr.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

val LocalCore = staticCompositionLocalOf<Core> { error("no core") }

/** The languages text is shown in. Static, so a change redraws every screen while keeping what's open. */
val LocalLanguage = staticCompositionLocalOf { "" }
val LocalNav = staticCompositionLocalOf<Nav> { error("no nav") }

/** Side margin of every page, shared by search bars, cards and lists, as in Dialtone. */
val PageGutter = 16.dp

/** For typing a key, password or secret link: the keyboard neither learns nor suggests what's typed. */
internal val SECRET_KEYBOARD = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password)

/**
 * A screen's value that follows the cache. It's read again as soon as something changes, then at most
 * every 300 ms while changes keep coming, as they do for seconds on end when the app starts.
 */
@Composable
fun <T> liveQuery(initial: T, vararg keys: Any?, query: () -> T): State<T> {
    val core = LocalCore.current
    return produceState(initial, core, *keys) {
        value = withContext(Dispatchers.IO) { query() }
        core.changes.conflate().collect {
            value = withContext(Dispatchers.IO) { query() }
            delay(300)
        }
    }
}

/**
 * Keeps text that isn't sent yet on the phone, [where] saying what it's for: shortly after typing
 * stops, and when the screen is left. [stored] is the text in the form to keep.
 */
@Composable
fun KeepUnsent(where: String, text: String, stored: () -> String) {
    val core = LocalCore.current
    val now by rememberUpdatedState(stored)
    LaunchedEffect(where, text) {
        delay(400)
        core.keepUnsent(where, now())
    }
    DisposableEffect(where) {
        onDispose { core.keepUnsent(where, now()) }
    }
}

/**
 * Runs an action and shows any failure as a message. Anything that sends or changes something runs in
 * `core.scope`, as a screen's own scope stops halfway when the screen is left; that scope is then
 * only for what the screen does afterwards, like closing itself.
 */
fun CoroutineScope.act(nav: Nav, block: suspend () -> Unit) = launch(Dispatchers.IO) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: UserError) {
        AppLog.add("action failed: ${e.message}")
        nav.say(e.message ?: str(R.string.something_went_wrong))
    } catch (e: Exception) {
        AppLog.add("action failed: $e")
        nav.say(e.message ?: str(R.string.something_went_wrong))
    }
}

/** Decoded pictures kept in memory, plus the queues that load them. */
private object Images {
    private val heap = (Runtime.getRuntime().maxMemory() / 8).toInt()
    val memory = object : LruCache<String, Bitmap>(heap) {
        /** Counts a picture by the memory it takes. */
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    // Avatars are many and small, so they get their own lane and can't hold up pictures in notes.
    private val avatars = Semaphore(4)
    private val pictures = Semaphore(4)
    private val fetching = ConcurrentHashMap<String, Mutex>()
    private val failed = ConcurrentHashMap<String, Long>()

    /** One download per image however many rows show it. Cached images never wait for the network. */
    suspend fun file(url: String, dir: File, small: Boolean): File {
        val name = Hex.encode(sha256(url.toByteArray()))
        if (File(dir, name).length() > 0) return Http.cached(url, dir, name)
        val since = failed[name]
        if (since != null && SystemClock.elapsedRealtime() - since < RETRY_MS) throw IOException("failed recently")
        return fetching.getOrPut(name) { Mutex() }.withLock {
            (if (small) avatars else pictures).withPermit {
                try {
                    Http.cached(url, dir, name)
                } catch (e: IOException) {
                    failed[name] = SystemClock.elapsedRealtime()
                    throw e
                } finally {
                    // Done with this picture; anyone still waiting finds the file on disk.
                    fetching.remove(name)
                }
            }
        }
    }

    private const val RETRY_MS = 120_000L

    /** Decodes a picture from a file, scaled down to about [widthPx]. */
    fun decode(file: java.io.File, widthPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val sample = sampleSize(bounds.outWidth, bounds.outHeight, widthPx)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeFile(file.path, options)
    }
}

/**
 * How much to shrink a picture by while reading it (a power of two): to about [widthPx] wide, and
 * further if it would still be too big to draw. Android closes the app over a bitmap past 100 MB,
 * which a narrow picture tens of thousands of pixels tall reaches while being tiny to download.
 */
internal fun sampleSize(width: Int, height: Int, widthPx: Int): Int {
    var sample = 1
    while (width / (sample * 2) >= widthPx || (width / sample).toLong() * (height / sample) > MAX_PIXELS) sample *= 2
    return sample
}

/** At four bytes each, just under what Android will draw. */
private const val MAX_PIXELS = 24_000_000L

/** A picture from the web, loading in the background; null until it's ready. */
@Composable
fun rememberImage(url: String?, width: Dp): State<Bitmap?> {
    val core = LocalCore.current
    val widthPx = with(LocalDensity.current) { width.roundToPx() }
    return produceState(url?.let { Images.memory.get(it + widthPx) }, url, widthPx) {
        if (url == null || value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val file = Images.file(url, core.imageDir, width <= 96.dp)
                Images.decode(file, widthPx)?.also { Images.memory.put(url + widthPx, it) }
            }.getOrNull()
        }
    }
}

/** A picture from the web, blank until it loads. [description] is what TalkBack reads out for it. */
@Composable
fun NetImage(
    url: String,
    width: Dp,
    modifier: Modifier = Modifier,
    scale: ContentScale = ContentScale.Crop,
    blurhash: String? = null,
    description: String? = null,
) {
    val bitmap by rememberImage(url, width)
    // A blurred preview from the post itself fills the space until the picture arrives.
    val preview = remember(blurhash) { blurhash?.let(::blurPreview) }
    val spoken = if (description == null) Modifier else Modifier.semantics {
        contentDescription = description
        role = Role.Image
    }
    Box(modifier.then(spoken).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        val shown = bitmap
        if (shown != null) {
            Image(shown.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = scale)
        } else if (preview != null) {
            Image(preview, null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
        }
    }
}

/** A tiny picture painted from a blurhash, or null if it isn't one. Stretched, it stays smooth. */
private fun blurPreview(hash: String): ImageBitmap? {
    val pixels = Blurhash.decode(hash, BLUR_SIZE, BLUR_SIZE) ?: return null
    return Bitmap.createBitmap(pixels, BLUR_SIZE, BLUR_SIZE, Bitmap.Config.ARGB_8888).asImageBitmap()
}

private const val BLUR_SIZE = 20

/** A person's profile picture, or their initials while there isn't one. */
@Composable
fun Avatar(pubkey: String, size: Dp = 48.dp, onClick: (() -> Unit)? = null) {
    val core = LocalCore.current
    LaunchedEffect(pubkey) { core.wantProfile(pubkey) }
    val profile = core.profiles[pubkey]
    val index = pubkey.takeLast(2).toInt(16)
    val shape = avatarShape(pubkey)
    val colors = MaterialTheme.colorScheme
    val (back, front) = when (index % 3) {
        0 -> colors.tertiaryContainer to colors.onTertiaryContainer
        1 -> colors.primaryContainer to colors.onPrimaryContainer
        else -> colors.secondaryContainer to colors.onSecondaryContainer
    }
    var modifier = Modifier.size(size).clip(shape).background(back)
    if (onClick != null) modifier = modifier.clickable(onClick = onClick)
    Box(modifier, contentAlignment = Alignment.Center) {
        val bitmapState = rememberImage(profile?.picture, size)
        val bitmap = bitmapState.value
        if (bitmap != null) {
            Image(bitmap.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        } else {
            Text(initials(core.displayName(pubkey)), color = front, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.34f).sp)
        }
    }
}

/** Each person's avatar has its own shape, picked from their key so it never changes. */
@Composable
fun avatarShape(pubkey: String): Shape {
    val index = pubkey.takeLast(2).toInt(16)
    return when (index % 8) {
        0 -> MaterialShapes.Cookie9Sided
        1 -> MaterialShapes.Cookie7Sided
        2 -> MaterialShapes.Sunny
        3 -> MaterialShapes.Clover4Leaf
        4 -> MaterialShapes.Pentagon
        5 -> MaterialShapes.Arch
        6 -> MaterialShapes.Gem
        else -> MaterialShapes.Puffy
    }.toShape()
}

/** Lets one item of a padded list reach the screen's edges, as a profile's banner does. */
fun Modifier.fullBleed(gutter: Dp) = layout { measurable, constraints ->
    val g = gutter.roundToPx()
    val width = constraints.maxWidth + 2 * g
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-g, 0) }
}

/** Up to two initials for a name. */
private fun initials(name: String): String {
    val words = name.split(' ').filter { it.isNotEmpty() }
    // Whole characters as people see them, so a name starting with an emoji keeps its emoji whole.
    return when {
        words.size >= 2 -> graphemes(words[0], 1) + graphemes(words[1], 1)
        else -> graphemes(name, 2)
    }.uppercase()
}

/** The first [count] characters as people see them, so emoji made of several code points stay whole. */
internal fun graphemes(text: String, count: Int): String {
    val breaks = java.text.BreakIterator.getCharacterInstance()
    breaks.setText(text)
    var end = 0
    repeat(count) {
        val next = breaks.next()
        if (next == java.text.BreakIterator.DONE) return text
        end = next
    }
    return text.substring(0, end)
}

/** A loading indicator, centred. */
@Composable
fun Loading(modifier: Modifier = Modifier.fillMaxWidth()) {
    Box(modifier, contentAlignment = Alignment.Center) {
        LoadingIndicator()
    }
}

/** Rows on a page are one card split into segments: big outer corners, small inner ones. */
fun segmentShape(index: Int, count: Int): Shape {
    val big = 24.dp
    val small = 6.dp
    return RoundedCornerShape(
        topStart = if (index == 0) big else small,
        topEnd = if (index == 0) big else small,
        bottomStart = if (index == count - 1) big else small,
        bottomEnd = if (index == count - 1) big else small,
    )
}

/** Text with any :shortcodes: from [emoji] drawn as their images (NIP-30). */
@Composable
fun EmojiText(
    text: String,
    emoji: Map<String, String>,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    Text(
        buildAnnotatedString { appendEmoji(text, emoji) },
        modifier,
        color = color,
        fontWeight = fontWeight,
        maxLines = maxLines,
        overflow = overflow,
        inlineContent = emojiImages(emoji),
        style = style,
    )
}

/** Adds text, showing custom emoji codes like :wave: as their pictures (NIP-30). */
fun AnnotatedString.Builder.appendEmoji(text: String, emoji: Map<String, String>) {
    splitEmoji(text, emoji).forEach { (piece, isCode) ->
        if (isCode) appendInlineContent("emoji:$piece", ":$piece:") else append(piece)
    }
}

/** The inline pictures for custom emoji in a text. */
fun emojiImages(emoji: Map<String, String>): Map<String, InlineTextContent> = emoji.entries.associate { (code, url) ->
    "emoji:$code" to InlineTextContent(Placeholder(1.3.em, 1.3.em, PlaceholderVerticalAlign.TextCenter)) {
        val bitmap by rememberImage(url, 40.dp)
        bitmap?.let { Image(it.asImageBitmap(), code, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}

/** A page title, with the button that clears everything unread opposite it. */
@Composable
fun UnreadHeader(title: String, hasUnread: Boolean, onMarkAll: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f).padding(vertical = 16.dp))
        IconButton(onMarkAll, enabled = hasUnread) { Icon(Icons.Rounded.DoneAll, str(R.string.mark_all_as_read)) }
    }
}

/** An avatar, with a dot on it while something from them is unread. */
@Composable
fun UnreadAvatar(pubkey: String, unread: Boolean, size: Dp = 48.dp) {
    Box {
        Avatar(pubkey, size)
        if (unread) {
            Box(Modifier.align(Alignment.TopEnd).size(12.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
        }
    }
}

/**
 * A row in a rounded card, used by lists throughout the app. `highlighted` gives it the same
 * background as the chosen tab's icon, so unread notifications and chats stand out.
 */
@Composable
fun CardRow(
    shape: Shape,
    onClick: (() -> Unit)?,
    headlineContent: @Composable () -> Unit,
    supportingContent: (@Composable () -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    highlighted: Boolean = false,
) {
    val colors = if (highlighted) {
        ListItemDefaults.colors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            headlineColor = MaterialTheme.colorScheme.onSecondaryContainer,
            supportingColor = MaterialTheme.colorScheme.onSecondaryContainer,
            trailingIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    } else {
        ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceBright)
    }
    var modifier = Modifier.fillMaxWidth().clip(shape)
    if (onClick != null) modifier = modifier.clickable(onClick = onClick)
    ListItem(
        headlineContent = headlineContent,
        supportingContent = supportingContent,
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        colors = colors,
        modifier = modifier,
    )
}

/** How long ago, in short form: now, 5m, 3h, 2d, or a date. */
fun relativeTime(createdAt: Long, now: Long = System.currentTimeMillis() / 1000): String {
    val s = (now - createdAt).coerceAtLeast(0)
    return when {
        s < 60 -> str(R.string.time_now)
        s < 3600 -> str(R.string.time_x_minutes, s / 60)
        s < 86400 -> str(R.string.time_x_hours, s / 3600)
        s < 7 * 86400 -> str(R.string.time_x_days, s / 86400)
        else -> java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault()).format(java.util.Date(createdAt * 1000))
    }
}

/** A count in short form, like 1.2K or 3M. */
fun compact(n: Long): String = when {
    n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000.0).replace(".0M", "M")
    n >= 1_000 -> String.format(java.util.Locale.US, "%.1fk", n / 1_000.0).replace(".0k", "k")
    else -> n.toString()
}
