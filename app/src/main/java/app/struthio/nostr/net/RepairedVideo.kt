/*
 * Plays an online video that Android refuses for a flaw in its header (see core/Mp4.kt). Android's
 * player asks this for bytes instead of opening the address itself; they're fetched in pieces as they
 * are needed, with the flaw put right on the way through.
 */
package app.struthio.nostr.net

import android.media.MediaDataSource
import app.struthio.nostr.core.Mp4

/** The video at [url], [total] bytes long, read with the flags at [repairs] as zero. */
class RepairedVideo private constructor(private val url: String, private val total: Long, first: ByteArray) : MediaDataSource() {
    private var repairs: List<Long> = emptyList()

    // The latest pieces, the oldest used going first.
    private val pieces = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        /** Keeps memory small however long the video. */
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > KEPT
    }

    init {
        pieces[0L] = first
    }

    /** Piece [index] of the file, fetched if it isn't here. */
    private fun piece(index: Long): ByteArray = synchronized(pieces) { pieces[index] } ?: run {
        val from = index * PIECE
        Http.range(url, from, minOf(from + PIECE, total) - 1).first.also { mend(it, from); synchronized(pieces) { pieces[index] = it } }
    }

    /** Clears the bad flags that fall in [bytes], which start at [from] in the file. */
    private fun mend(bytes: ByteArray, from: Long) {
        for (repair in repairs) for (at in repair until repair + Mp4.FLAG_BYTES) {
            if (at - from in bytes.indices) bytes[(at - from).toInt()] = 0
        }
    }

    /** Up to [size] bytes from [position]; the player asks for these, on a thread of its own. */
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= total) return -1
        var done = 0
        while (done < size && position + done < total) {
            val at = position + done
            val bytes = piece(at / PIECE)
            val within = (at % PIECE).toInt()
            val count = minOf(size - done, bytes.size - within)
            if (count <= 0) break
            bytes.copyInto(buffer, offset + done, within, within + count)
            done += count
        }
        return if (done == 0 && size > 0) -1 else done
    }

    /** The whole file's length. */
    override fun getSize(): Long = total

    /** Nothing is held open between pieces. */
    override fun close() = Unit

    companion object {
        private const val PIECE = 256 * 1024L
        private const val KEPT = 16

        /** The video at [url] if it has a flaw this can put right, or null. */
        fun open(url: String): RepairedVideo? {
            val (first, total) = Http.range(url, 0, PIECE - 1)
            val video = RepairedVideo(url, total ?: return null, first)
            video.repairs = Mp4.repairs(total) { at, count ->
                val bytes = ByteArray(count)
                bytes.copyOf(video.readAt(at, bytes, 0, count).coerceAtLeast(0))
            }
            if (video.repairs.isEmpty()) return null
            // What was read to find the flaw still has it.
            synchronized(video.pieces) { video.pieces.forEach { (index, bytes) -> video.mend(bytes, index * PIECE) } }
            return video
        }
    }
}
