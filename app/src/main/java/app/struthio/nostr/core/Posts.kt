/*
 * How the richer post kinds are read: picture posts (NIP-68), video posts (NIP-71), long-form
 * articles (NIP-23), subjects on notes (NIP-14), highlights (NIP-84), voice messages (NIP-A0), media
 * details from imeta tags (NIP-92), and which posts belong under each tab on a profile.
 */
package app.struthio.nostr.core

/** One `imeta` tag (NIP-92) as name to values; a name like `image` or `fallback` may repeat. */
fun imetas(event: Event): List<Map<String, List<String>>> = event.tags.filter { it.firstOrNull() == "imeta" }.map { tag ->
    val fields = LinkedHashMap<String, MutableList<String>>()
    for (entry in tag.drop(1)) {
        val at = entry.indexOf(' ')
        if (at <= 0) continue
        fields.getOrPut(entry.substring(0, at)) { ArrayList() } += entry.substring(at + 1).trim()
    }
    fields
}

/** The first non-blank value for [name] in an imeta tag. */
private fun Map<String, List<String>>.one(name: String) = this[name]?.firstOrNull()?.takeIf { it.isNotBlank() }

/** The address of an addressable event, as used in `a` tags and naddr links: `kind:pubkey:d`. */
fun addressOf(event: Event): String = "${event.kind}:${event.pubkey}:${event.tags.value("d").orEmpty()}"

/** A post's `title` tag, if it has one. */
fun titleOf(event: Event): String? = event.tags.value("title")?.trim()?.takeIf { it.isNotEmpty() }

/** A post's title, or for kinds Zino doesn't draw, like an app listing, the name it goes by. */
fun labelOf(event: Event): String? =
    titleOf(event) ?: event.tags.value("name")?.trim()?.takeIf { it.isNotEmpty() && event.kind !in Kind.DRAWN }

private val LINKS = Regex("""(?:https?://|nostr:)\S+""")

/** True if a post's author marked it to be covered until someone chooses to see it (NIP-36). */
fun isSensitive(event: Event): Boolean = event.tags.any { it.firstOrNull() == "content-warning" }

/** A post in a few words, for pointing at it: its title, or its text without links. Null if that leaves nothing. */
fun glimpseOf(event: Event): String? =
    labelOf(event) ?: event.content.takeUnless { it.startsWith("{") }
        ?.let { summarizeInvoices(it).replace(LINKS, " ").replace(Regex("\\s+"), " ").trim() }
        ?.takeIf { it.isNotEmpty() }

/**
 * A highlight (NIP-84): the marked passage, what the highlighter said about it, the text around it,
 * and where it's from: a post or article, or a web page.
 */
class Highlight(val text: String, val comment: String?, val context: String?, val source: Entity?, val url: String?)

/**
 * Reads a highlight. An `a` tag (an article) is preferred over an `e` tag, as it names the
 * article itself rather than one version of it; failing both, an `r` tag not marked as a mere
 * mention is the web page.
 */
fun highlightOf(event: Event): Highlight {
    val address = event.tags.first("a")?.let { tag ->
        val parts = tag[1].split(':', limit = 3)
        val kind = parts.getOrNull(0)?.toIntOrNull()
        val author = parts.getOrNull(1)
        if (kind != null && Hex.isKey(author) && parts.size == 3) Entity.Address(parts[2], author!!, kind, listOfNotNull(tag.getOrNull(2)?.takeIf { it.isNotBlank() })) else null
    }
    val note = event.tags.first("e")?.takeIf { Hex.isKey(it[1]) }?.let { Entity.Note(it[1], listOfNotNull(it.getOrNull(2)?.takeIf { r -> r.isNotBlank() })) }
    val url = event.tags.firstOrNull { it.size >= 2 && it[0] == "r" && it.getOrNull(2) != "mention" && it[1].startsWith("https://") }?.get(1)
    return Highlight(
        event.content.trim(),
        event.tags.value("comment")?.trim()?.takeIf { it.isNotEmpty() },
        event.tags.value("context")?.trim()?.takeIf { it.isNotEmpty() },
        address ?: note,
        url,
    )
}

/** Text compared loosely: lower case, Markdown marks dropped, spaces collapsed, as copied text reads. */
private fun loose(text: String) = text.lowercase().replace(Regex("[*_`#>\\[\\]()~]"), "").replace(Regex("\\s+"), " ").trim()

/** True if [passage] appears in [content], as it would after being copied from the drawn post. */
fun passageIn(passage: String, content: String): Boolean = loose(passage).let { it.isNotEmpty() && it in loose(content) }

/** The paragraph of [content] that holds [passage], for a highlight's `context` tag, unless it's the passage itself. */
fun contextOf(passage: String, content: String): String? {
    val want = loose(passage)
    return content.split(Regex("\\n\\s*\\n")).map { it.trim() }
        .firstOrNull { want.isNotEmpty() && want in loose(it) }
        ?.takeIf { loose(it) != want }?.take(1000)
}

/** A passage shared into Zino from another app, and the web page it came from, if that came along. */
data class SharedPassage(val text: String, val url: String?)

/**
 * Splits text shared from another app into the passage and the page's address. Browsers send the
 * selection with the page's address after it, often as a link to the passage itself
 * (`#:~:text=`), which is cut back to the page. Quote marks around the selection are dropped.
 */
fun parseShared(shared: String): SharedPassage {
    val links = Regex("""https://\S+""").findAll(shared).toList()
    val link = links.lastOrNull()
    val text = (if (link != null) shared.removeRange(link.range) else shared)
        .trim().trim('"', '“', '”', '\'', '‘', '’').trim()
    val url = link?.value?.substringBefore("#:~:")?.trimEnd('.', ',', ')')
    // Only a link with nothing else shared is a page without a passage.
    return if (text.isEmpty() && url != null) SharedPassage("", url) else SharedPassage(text, url)
}

/** Tags for highlighting a passage of a web page (NIP-84): the page as its source, and a comment if there is one. */
fun pageHighlightTags(url: String, comment: String): Tags {
    val tags = ArrayList<List<String>>()
    tags += listOf("r", url, "source")
    comment.trim().takeIf { it.isNotEmpty() }?.let { tags += listOf("comment", it) }
    return tags
}

/**
 * Tags for highlighting a passage of [source] (NIP-84): the post or article it's from (an article
 * also by address), its author as the author, the paragraph around it, and a comment if there is one.
 */
fun highlightTags(source: Event, passage: String, comment: String, hint: String): Tags {
    val tags = ArrayList<List<String>>()
    if (Kind.isAddressable(source.kind)) tags += listOf("a", addressOf(source), hint)
    tags += listOf("e", source.id, hint)
    tags += listOf("p", source.pubkey, hint, "author")
    contextOf(passage, source.content)?.let { tags += listOf("context", it) }
    comment.trim().takeIf { it.isNotEmpty() }?.let { tags += listOf("comment", it) }
    return tags
}

/** A voice message (NIP-A0): where the recording is, how long it runs, and its waveform (0 to 100). */
class Voice(val url: String, val seconds: Int?, val waveform: List<Int>)

/** Reads a voice message: the address is the content; length and waveform come from its imeta tag. */
fun voiceOf(event: Event): Voice? {
    val url = event.content.trim().takeIf { it.startsWith("https://") && ' ' !in it } ?: return null
    val meta = imetas(event).firstOrNull { it.one("url") == url } ?: imetas(event).firstOrNull()
    return Voice(
        url,
        meta?.one("duration")?.toFloatOrNull()?.toInt()?.takeIf { it > 0 },
        meta?.one("waveform")?.split(' ')?.mapNotNull { it.toFloatOrNull()?.toInt() }.orEmpty(),
    )
}

/** The imeta tag for a voice message this phone recorded (NIP-A0, NIP-92). */
fun voiceImeta(url: String, sha256: String, size: Int, seconds: Int, waveform: List<Int>): List<String> =
    listOf("imeta", "url $url", "m audio/mp4", "x $sha256", "size $size", "duration $seconds", "waveform " + waveform.joinToString(" "))

/** A note's or private message's NIP-14 `subject`, if it has one. */
fun subjectOf(tags: Tags): String? = tags.value("subject")?.trim()?.takeIf { it.isNotEmpty() }

/**
 * The subject a reply carries (NIP-14): the same, with "Re: " in front unless it's already there,
 * so a long thread doesn't pile up "Re: Re: Re:".
 */
fun replySubject(subject: String): String =
    if (subject.startsWith("re:", ignoreCase = true)) subject else "Re: $subject"

/** NIP-68: the pictures of a picture post, in order. Only the image types the NIP accepts. */
fun pictures(event: Event): List<Media> = imetas(event).mapNotNull { meta ->
    val url = meta.one("url")?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
    val mime = meta.one("m")?.lowercase()
    if (mime != null && mime !in PICTURE_TYPES) return@mapNotNull null
    Media(url, aspectOf(meta.one("dim")), meta.one("blurhash"), meta.one("alt"))
}

private val PICTURE_TYPES = setOf("image/apng", "image/avif", "image/gif", "image/jpeg", "image/png", "image/webp")

/** NIP-71: what a video post plays. */
data class VideoPost(
    val title: String?,
    val url: String,
    val thumbnail: String?,
    val seconds: Double?,
    /** Short (kind 22) or taller than wide: shown in a portrait frame. */
    val portrait: Boolean,
)

/**
 * The version of a video post to play. Several may be listed, in different sizes and formats;
 * MP4 plays everywhere, so it's preferred over streams. Audio-only tracks are skipped.
 */
fun videoPost(event: Event): VideoPost? {
    if (event.kind !in Kind.VIDEOS) return null
    val videos = imetas(event).filter { meta ->
        val url = meta.one("url") ?: return@filter false
        val mime = meta.one("m")?.lowercase()
        url.startsWith("https://") && (mime == null || mime.startsWith("video/") || mime in STREAM_TYPES)
    }
    val pick = videos.firstOrNull { it.one("m")?.lowercase() == "video/mp4" }
        ?: videos.firstOrNull { it.one("m")?.lowercase()?.startsWith("video/") == true }
        ?: videos.firstOrNull()
        ?: return null
    val aspect = aspectOf(pick.one("dim"))
    return VideoPost(
        titleOf(event),
        pick.one("url")!!,
        pick["image"]?.firstOrNull { it.startsWith("https://") },
        pick.one("duration")?.toDoubleOrNull() ?: event.tags.value("duration")?.toDoubleOrNull(),
        event.kind == Kind.SHORT_VIDEO || event.kind == Kind.EDITABLE_SHORT_VIDEO || (aspect != null && aspect < 1f),
    )
}

/** A length like 4:05 or 1:02:09. */
fun formatDuration(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** NIP-23: what an article card shows. */
data class Article(val title: String, val summary: String?, val image: String?, val publishedAt: Long?)

/** An article's title, summary, picture and publish date, or null if [event] isn't an article. */
fun article(event: Event): Article? {
    if (event.kind != Kind.ARTICLE) return null
    val title = titleOf(event) ?: event.content.lineSequence().firstOrNull { it.isNotBlank() }?.trimStart('#', ' ')?.cut(120)
        ?: return null
    return Article(
        title,
        event.tags.value("summary")?.trim()?.takeIf { it.isNotEmpty() },
        event.tags.value("image")?.trim()?.takeIf { it.startsWith("https://") },
        event.tags.value("published_at")?.toLongOrNull(),
    )
}

/** The tabs on a profile, each a slice of what that person has posted. */
enum class ProfileTab(val label: String, val empty: String) {
    POSTS("Posts", "No posts yet."),
    REPLIES("Replies", "No replies yet."),
    BOOSTS("Boosts", "No boosts yet."),
    GALLERY("Gallery", "No pictures or videos yet.");

    /** True if [event] belongs under this tab. */
    fun shows(event: Event): Boolean = when (this) {
        // Their own posts: notes, polls, pictures, videos and articles that start something.
        POSTS -> event.kind in Kind.POSTS && threadRef(event).root == null
        // Answers to others: replying notes (NIP-10) and comments (NIP-22).
        REPLIES -> (event.kind == Kind.NOTE || event.kind in Kind.COMMENTS) && threadRef(event).root != null
        // NIP-18 reposts, of notes or of anything else.
        BOOSTS -> event.kind == Kind.REPOST || event.kind == Kind.GENERIC_REPOST
        GALLERY -> galleryMedia(event).isNotEmpty()
    }
}

/** One picture or video in a profile's gallery. */
data class GalleryItem(val url: String, val video: Boolean, val thumbnail: String?, val alt: String? = null)

/** The pictures and videos someone posted in [event]: picture and video posts, and notes with media. */
fun galleryMedia(event: Event): List<GalleryItem> = when {
    event.kind == Kind.PICTURE -> pictures(event).map { GalleryItem(it.url, false, null, it.alt) }
    event.kind in Kind.VIDEOS -> listOfNotNull(videoPost(event)?.let { GalleryItem(it.url, true, it.thumbnail) })
    event.kind == Kind.NOTE || event.kind == Kind.COMMENT -> {
        val thumbs = videoThumbnails(event)
        noteImages(event).map { GalleryItem(it.url, false, null, it.alt) } +
            noteVideos(event).map { GalleryItem(it, true, thumbs[it]) }
    }
    else -> emptyList()
    // The grid tells its tiles apart by address, so one listed twice would crash it.
}.distinctBy { it.url }

/** NIP-24's `website`, as a link that opens: a bare domain gets https, anything not on the web is dropped. */
fun websiteUrl(text: String?): String? {
    val t = text?.trim()?.takeIf { it.isNotEmpty() && ' ' !in it } ?: return null
    val url = if ("://" in t) t else "https://$t"
    return url.takeIf { (it.startsWith("https://") || it.startsWith("http://")) && it.substringAfter("://").substringBefore('/').contains('.') }
}

/** A website as people read it: no scheme, no www, no trailing slash. */
fun websiteLabel(url: String): String =
    url.substringAfter("://").removePrefix("www.").trimEnd('/')
