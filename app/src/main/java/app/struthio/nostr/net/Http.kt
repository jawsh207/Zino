/*
 * Fetching over HTTPS: files and pictures with size limits, parts of video files, link previews,
 * and the on-phone cache of downloads.
 */
package app.struthio.nostr.net

import java.net.InetAddress
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Plain HTTPS through the platform stack. */
object Http {
    private const val MAX_JSON = 256 * 1024
    private const val MAX_FILE = 32 * 1024 * 1024
    private const val PAGE_START = 96 * 1024
    private val REDIRECTS = setOf(301, 302, 303, 307, 308)

    /** Opens an https connection with Zino's timeouts. Plain http is refused. */
    private fun open(url: String, followRedirects: Boolean): HttpURLConnection {
        require(url.startsWith("https://")) { "only https is allowed" }
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 12_000
            instanceFollowRedirects = followRedirects
            setRequestProperty("User-Agent", "Zino")
        }
    }

    /** Reads the whole response, failing if it's bigger than [limit]. */
    private fun read(conn: HttpURLConnection, limit: Int): ByteArray = conn.inputStream.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > limit) throw IOException("response too large")
        }
        out.toByteArray()
    }

    /**
     * Reads a whole response. The connection is only dropped on failure: fully read, it goes back
     * to the pool, and the next request to that server skips the connection and TLS setup.
     */
    private fun fetch(conn: HttpURLConnection, limit: Int): ByteArray = try {
        if (conn.responseCode !in 200..299) throw IOException(conn.getHeaderField("X-Reason") ?: "HTTP ${conn.responseCode}")
        read(conn, limit)
    } catch (e: IOException) {
        conn.disconnect()
        throw e
    }

    /** Fetches JSON. */
    fun json(url: String): JSONObject = JSONObject(String(fetch(open(url, true), MAX_JSON)))

    /**
     * Fails if a site's name leads to this phone or a device on its own network. Anyone can point a
     * public name there, and what Zino asks for by itself mustn't be used to reach a router or printer.
     */
    private fun requirePublic(url: String) {
        require(InetAddress.getAllByName(URL(url).host).none(::isLocal)) { "not a public address" }
    }

    /**
     * JSON from a site on the public internet, for what Zino asks by itself about other people.
     * Each address it's sent on to is checked as well, up to [redirects] of them.
     */
    fun publicJson(url: String, redirects: Int): JSONObject {
        var at = url
        repeat(redirects + 1) {
            requirePublic(at)
            val conn = open(at, false)
            if (conn.responseCode !in REDIRECTS) return JSONObject(String(fetch(conn, MAX_JSON)))
            val next = conn.getHeaderField("Location")
            conn.disconnect()
            at = URL(URL(at), next ?: throw IOException("redirected nowhere")).toString()
        }
        throw IOException("redirected too often")
    }

    /** True for an address that isn't on the public internet: this device, the home network or a carrier's. */
    internal fun isLocal(address: InetAddress): Boolean {
        val bytes = address.address
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        return address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress || address.isSiteLocalAddress ||
            // Java doesn't count these: private IPv6 (fc00::/7) and carriers' shared IPv4 (100.64.0.0/10).
            (bytes.size == 16 && first and 0xfe == 0xfc) || (bytes.size == 4 && first == 100 && second in 64..127)
    }

    /** Downloads a file. */
    fun bytes(url: String): ByteArray = fetch(open(url, true), MAX_FILE)

    /**
     * Bytes [from]..[to] of a file, and the file's full size when the server gives it. A server
     * that ignores ranges sends the whole file: only the start is read, then the connection dropped.
     */
    fun range(url: String, from: Long, to: Long): Pair<ByteArray, Long?> {
        val conn = open(url, true)
        conn.setRequestProperty("Range", "bytes=$from-$to")
        val wanted = (to - from + 1).toInt()
        try {
            val code = conn.responseCode
            if (code == 206) {
                val total = conn.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()
                return readUpTo(conn, wanted) to total
            }
            if (code in 200..299 && from == 0L) {
                val total = conn.contentLengthLong.takeIf { it > 0 }
                val bytes = readUpTo(conn, wanted)
                if (total == null || total > bytes.size) conn.disconnect()
                return bytes to total
            }
            throw IOException("HTTP $code")
        } catch (e: IOException) {
            conn.disconnect()
            throw e
        }
    }

    /** Reads at most [limit] bytes of the response. */
    private fun readUpTo(conn: HttpURLConnection, limit: Int): ByteArray = conn.inputStream.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val n = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        out.toByteArray()
    }

    /** NIP-11: the same address as the relay's socket, asked for its information document. */
    fun relayDocument(url: String): String {
        val conn = open("https://" + url.removePrefix("wss://"), true)
        conn.setRequestProperty("Accept", "application/nostr+json")
        return String(fetch(conn, MAX_JSON))
    }

    /** What a link points at: its type and, for web pages, the start of the page. */
    class Page(val type: String, val html: String?)

    /**
     * What a link points at, from its headers. Only HTML has its body read, and only the start of
     * it, so asking about a large video costs no more than the headers.
     */
    fun inspect(url: String): Page? {
        val conn = open(url, true)
        try {
            if (conn.responseCode !in 200..299) return null
            val type = conn.contentType?.substringBefore(';')?.trim()?.lowercase() ?: return null
            if (type != "text/html") return Page(type, null)
            conn.inputStream.use { input ->
                val buffer = ByteArray(PAGE_START)
                var filled = 0
                while (filled < buffer.size) {
                    val n = input.read(buffer, filled, buffer.size - filled)
                    if (n < 0) break
                    filled += n
                }
                return Page(type, String(buffer, 0, filled))
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Blossom upload: the body is sent as is, and the server describes what it stored. */
    fun put(url: String, body: ByteArray, type: String, headers: Map<String, String>): JSONObject {
        val conn = open(url, true)
        conn.requestMethod = "PUT"
        conn.doOutput = true
        conn.readTimeout = 60_000
        conn.setFixedLengthStreamingMode(body.size)
        conn.setRequestProperty("Content-Type", type)
        headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
        conn.outputStream.use { it.write(body) }
        return JSONObject(String(fetch(conn, MAX_JSON)))
    }

    /** Fetches [url] through a small on-disk cache. */
    fun cached(url: String, dir: File, name: String): File {
        val file = File(dir, name)
        if (file.exists() && file.length() > 0) {
            file.setLastModified(System.currentTimeMillis())
            return file
        }
        dir.mkdirs()
        // A temp file of its own, so two downloads of the same picture can't write into one file.
        val temp = File.createTempFile(name, ".tmp", dir)
        try {
            temp.writeBytes(bytes(url))
            if (!temp.renameTo(file) && !file.exists()) throw java.io.IOException("could not save $name")
        } finally {
            temp.delete()
        }
        return file
    }

    /** Deletes the oldest cached files until the cache fits in [maxBytes]. */
    fun trimCache(dir: File, maxBytes: Long) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        var total = 0L
        for (file in files) {
            total += file.length()
            if (total > maxBytes) file.delete()
        }
    }
}
