/*
 * A small repair for MP4 videos that Android won't play. Some tools, like the one X makes clips
 * with, set a flag in a table of the file's header where the format has none. Other players ignore
 * it; Android then drops the whole track and says there's no video. This finds those flags, so they
 * can be read as zero. Nothing else about a file is looked at or changed.
 */
package app.struthio.nostr.core

import java.nio.ByteBuffer

/** Finds what Android trips over in an MP4 file's header. */
object Mp4 {
    /** How many bytes each place [repairs] finds is long; they should all be zero. */
    const val FLAG_BYTES = 3

    // The boxes around the tables, and the tables, whose flags the format (ISO 14496-12) fixes at zero.
    private val AROUND = setOf("trak", "mdia", "minf", "stbl")
    private val TABLES = setOf("stts", "ctts", "stss", "stsc", "stsz", "stco", "co64")

    /** The largest header read. A film of hours has a few megabytes. */
    private const val MAX_HEADER = 16 * 1024 * 1024L

    /** Boxes at the top of a file, of which there are normally three or four. */
    private const val MAX_BOXES = 100

    /**
     * Where a file [size] bytes long has flags that should be zero, or nothing if it's fine or not an
     * MP4. [read] gives so many bytes from a place in it, or fewer at the end.
     */
    fun repairs(size: Long, read: (Long, Int) -> ByteArray): List<Long> {
        var at = 0L
        repeat(MAX_BOXES) {
            if (at + 8 > size) return emptyList()
            val start = ByteBuffer.wrap(read(at, 16))
            if (start.remaining() < 8) return emptyList()
            val short = start.getInt().toLong() and 0xffffffffL
            val type = name(start)
            // A length of one means the real one follows, for files past four gigabytes.
            val length = if (short == 1L && start.remaining() >= 8) start.getLong() else short
            if (type == "moov") {
                if (length !in 8..MAX_HEADER) return emptyList()
                val found = ArrayList<Long>()
                look(ByteBuffer.wrap(read(at, length.toInt())), 8, at, found)
                return found
            }
            if (length < 8) return emptyList()
            at += length
        }
        return emptyList()
    }

    /** Goes through the boxes in [data] up to its limit, [base] being where it starts in the file. */
    private fun look(data: ByteBuffer, from: Int, base: Long, found: MutableList<Long>) {
        var at = from
        while (at + 12 <= data.limit()) {
            data.position(at)
            val length = data.getInt()
            val type = name(data)
            if (length < 8 || length > data.limit() - at) return
            if (type in TABLES && length >= 12) {
                if (data.getInt(at + 8) and 0xffffff != 0) found += base + at + 9
            } else if (type in AROUND) {
                val end = data.limit()
                data.limit(at + length)
                look(data, at + 8, base, found)
                data.limit(end)
            }
            at += length
        }
    }

    /** The four letters a box is named by. */
    private fun name(data: ByteBuffer): String = String(ByteArray(4).also(data::get), Charsets.ISO_8859_1)
}
