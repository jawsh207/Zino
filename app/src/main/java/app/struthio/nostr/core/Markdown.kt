/*
 * A small Markdown reader for long-form articles (NIP-23). It turns article text into blocks
 * (headings, paragraphs, quotes, lists, code, images, rules) and styled runs of text, which the
 * article screen then draws.
 */
package app.struthio.nostr.core

/**
 * Just enough Markdown for NIP-23 articles. HTML isn't allowed in articles, so it's shown as text.
 * Blocks first, then the inline styling inside each.
 */
object Markdown {
    /** One block of an article, top to bottom. */
    sealed interface Block {
        /** A heading, level 1 to 6. */
        data class Heading(val level: Int, val text: List<Span>) : Block
        /** A paragraph of styled text. */
        data class Paragraph(val text: List<Span>) : Block
        /** A quoted passage. */
        data class Quote(val text: List<Span>) : Block
        /** A list item, with its bullet or number and how deeply it's nested. */
        data class Item(val marker: String, val depth: Int, val text: List<Span>) : Block
        /** A block of code, shown as written. */
        data class Code(val text: String) : Block
        /** An image on a line of its own. */
        data class Image(val url: String, val alt: String) : Block
        /** A horizontal rule. */
        data object Rule : Block
    }

    /** A run of text with one style: bold, italic, code, struck through, or a link. */
    data class Span(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val code: Boolean = false,
        val strike: Boolean = false,
        /** A web address or a `nostr:` link. */
        val link: String? = null,
    )

    private val heading = Regex("""^(#{1,6})\s+(.*?)\s*#*\s*$""")
    private val bullet = Regex("""^(\s*)([-*+])\s+(.*)$""")
    private val numbered = Regex("""^(\s*)(\d{1,9})[.)]\s+(.*)$""")
    private val rule = Regex("""^\s{0,3}([-*_])(\s*\1){2,}\s*$""")
    private val image = Regex("""^!\[([^\]]*)]\((\S+?)(?:\s+"[^"]*")?\)\s*$""")
    private val fence = Regex("""^\s*(```|~~~)""")

    /** Splits article text into blocks, line by line. */
    fun parse(source: String): List<Block> {
        val blocks = ArrayList<Block>()
        val paragraph = ArrayList<String>()
        val lines = source.replace("\r\n", "\n").split('\n')

        /** Ends the paragraph being gathered, if there is one. */
        fun flush() {
            if (paragraph.isNotEmpty()) {
                blocks += Block.Paragraph(inline(paragraph.joinToString(" ") { it.trim() }))
                paragraph.clear()
            }
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            // Matching these against a line of any length could take very long.
            val short = line.length <= MAX_MARKED_LINE
            when {
                fence.containsMatchIn(line) -> {
                    flush()
                    val mark = fence.find(line)!!.groupValues[1]
                    val code = ArrayList<String>()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith(mark)) code += lines[i++]
                    blocks += Block.Code(code.joinToString("\n"))
                }
                trimmed.isEmpty() -> flush()
                short && heading.matches(trimmed) -> {
                    flush()
                    val m = heading.find(trimmed)!!
                    blocks += Block.Heading(m.groupValues[1].length, inline(m.groupValues[2]))
                }
                short && rule.matches(line) -> {
                    flush()
                    blocks += Block.Rule
                }
                short && image.matches(trimmed) -> {
                    flush()
                    val m = image.find(trimmed)!!
                    val url = m.groupValues[2]
                    // Pictures only load over https, which nearly every site that has http offers too.
                    if (url.startsWith("https://") || url.startsWith("http://")) blocks += Block.Image(url.replaceFirst("http://", "https://"), m.groupValues[1])
                }
                trimmed.startsWith(">") -> {
                    flush()
                    val quoted = ArrayList<String>()
                    while (i < lines.size && lines[i].trim().startsWith(">")) {
                        quoted += lines[i].trim().removePrefix(">").trim()
                        i++
                    }
                    blocks += Block.Quote(inline(quoted.joinToString(" ").trim()))
                    continue
                }
                bullet.matches(line) -> {
                    flush()
                    val m = bullet.find(line)!!
                    blocks += Block.Item("•", depthOf(m.groupValues[1]), inline(m.groupValues[3]))
                }
                numbered.matches(line) -> {
                    flush()
                    val m = numbered.find(line)!!
                    blocks += Block.Item(m.groupValues[2] + ".", depthOf(m.groupValues[1]), inline(m.groupValues[3]))
                }
                else -> paragraph += line
            }
            i++
        }
        flush()
        return blocks
    }

    /** How deeply a list item is nested, from its indent: two spaces a level, at most three. */
    private fun depthOf(indent: String) = (indent.replace("\t", "    ").length / 2).coerceAtMost(3)

    /** Inline styling: **bold**, *italic* or _italic_, `code`, ~~strike~~, [text](url), bare and nostr: links. */
    fun inline(text: String): List<Span> {
        val out = ArrayList<Span>()
        val buffer = StringBuilder()
        var bold = false
        var italic = false
        var strike = false

        /**
         * Ends the run of text being gathered, with the styles in force, and adds [span] after it
         * if given.
         */
        fun emit(span: Span? = null) {
            if (buffer.isNotEmpty()) {
                out += Span(buffer.toString(), bold, italic, strike = strike)
                buffer.clear()
            }
            span?.let { out += it }
        }

        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\\' && i + 1 < text.length && text[i + 1] in "\\`*_[]()#+-.!~>" -> {
                    buffer.append(text[i + 1])
                    i += 2
                    continue
                }
                c == '`' -> {
                    val end = text.indexOf('`', i + 1)
                    if (end > i) {
                        emit(Span(text.substring(i + 1, end), code = true))
                        i = end + 1
                        continue
                    }
                }
                text.startsWith("**", i) || text.startsWith("__", i) -> {
                    emit()
                    bold = !bold
                    i += 2
                    continue
                }
                text.startsWith("~~", i) -> {
                    emit()
                    strike = !strike
                    i += 2
                    continue
                }
                (c == '*' || c == '_') && wordEdge(text, i) -> {
                    emit()
                    italic = !italic
                    i++
                    continue
                }
                c == '!' && text.startsWith("![", i) -> {
                    // An image inside a paragraph shows as its description, linked.
                    val link = linkAt(text, i + 1)
                    if (link != null) {
                        emit(Span(link.first.ifBlank { "Image" }, bold, italic, link = link.second))
                        i = link.third
                        continue
                    }
                }
                c == '[' -> {
                    val link = linkAt(text, i)
                    if (link != null) {
                        emit(Span(link.first, bold, italic, link = link.second))
                        i = link.third
                        continue
                    }
                }
                text.startsWith("https://", i) || text.startsWith("http://", i) || text.startsWith("nostr:", i) -> {
                    // A closing bracket ends it, unless the address itself opened one.
                    var open = 0
                    val end = text.indexOfFirst(i) {
                        if (it == '(') open++
                        it.isWhitespace() || it in "]>\"" || (it == ')' && --open < 0)
                    }.let { if (it < 0) text.length else it }
                    val url = text.substring(i, end).trimEnd('.', ',', ';', ':', '!', '?')
                    emit(Span(url, bold, italic, link = url))
                    i += url.length
                    continue
                }
            }
            buffer.append(c)
            i++
        }
        emit()
        return out
    }

    /** The position of the first character from [from] on that passes [test], or -1. */
    private inline fun String.indexOfFirst(from: Int, test: (Char) -> Boolean): Int {
        for (j in from until length) if (test(this[j])) return j
        return -1
    }

    /** `*` or `_` marks emphasis at the edge of a word, not inside one like snake_case. */
    private fun wordEdge(text: String, at: Int): Boolean {
        val before = text.getOrNull(at - 1)
        val after = text.getOrNull(at + 1)
        val opens = after != null && !after.isWhitespace() && (before == null || !before.isLetterOrDigit())
        val closes = before != null && !before.isWhitespace() && (after == null || !after.isLetterOrDigit())
        return opens || closes
    }

    /**
     * Where the bracket opened at [start] closes, stepping over any pairs inside it, or -1. It looks
     * only so far, so text full of open brackets doesn't have the rest of it read for each one.
     */
    private fun closing(text: String, start: Int, open: Char, close: Char): Int {
        var depth = 0
        var j = start
        while (j < minOf(text.length, start + MAX_LINK)) {
            when (text[j]) {
                '\\' -> j++
                open -> depth++
                close -> if (--depth == 0) return j
            }
            j++
        }
        return -1
    }

    /**
     * `[text](url)` at [start]: the text, the url and where it ends. Also `[text][nostr:…]`, as the
     * NIP-23 example writes links to notes.
     */
    private fun linkAt(text: String, start: Int): Triple<String, String, Int>? {
        val labelEnd = closing(text, start, '[', ']')
        if (labelEnd < 0) return null
        // A linked picture shows as the picture's description.
        val label = text.substring(start + 1, labelEnd).let { if (it.startsWith("![")) it.drop(2).substringBefore(']').ifBlank { "Image" } else it }
        if (text.startsWith("[", labelEnd + 1)) {
            val refEnd = closing(text, labelEnd + 1, '[', ']')
            val target = if (refEnd > 0) text.substring(labelEnd + 2, refEnd).trim() else ""
            return if (target.startsWith("nostr:") || target.startsWith("https://")) Triple(label, target, refEnd + 1) else null
        }
        if (!text.startsWith("(", labelEnd + 1)) return null
        val end = closing(text, labelEnd + 1, '(', ')')
        if (end < 0) return null
        val url = text.substring(labelEnd + 2, end).trim().substringBefore(' ')
        if (!(url.startsWith("https://") || url.startsWith("http://") || url.startsWith("nostr:"))) return null
        return Triple(label, url, end + 1)
    }

    /** The longest text or address of a link that's looked for. */
    private const val MAX_LINK = 2_000

    /** The longest line taken for a heading, a rule or a picture; anything past it is a paragraph. */
    private const val MAX_MARKED_LINE = 5_000
}
