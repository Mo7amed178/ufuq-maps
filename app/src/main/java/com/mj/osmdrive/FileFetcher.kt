package com.mj.osmdrive

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Downloads one big file, going on from where it stopped, and checks it at the end. Background thread. */
object FileFetcher {
    /** [stop] gave a reason to stop; what's downloaded is kept for later. */
    class Stopped(val why: String) : Exception(why)
    /** The file came through whole but isn't the right one; it's deleted. */
    class Damaged : Exception("damaged")
    class NotFound : Exception("not found")

    private const val TRIES = 6
    const val AGENT = "UfuqMaps/1.0 (Android free-drive map)"

    /**
     * Fills [part] up to [size] bytes. A dropped connection is tried again ([TRIES] times in a row
     * without a single new byte = give up). [stop] is asked all the time: null = go on.
     */
    fun fetch(url: String, part: File, size: Long, sha256: String, stop: () -> String?, waitMs: Long = 2000, progress: (Long) -> Unit) {
        if (part.length() > size) part.delete()
        var fails = 0
        while (part.length() < size) {
            val before = part.length()
            stop()?.let { throw Stopped(it) }
            try { stream(url, part, size, stop, progress) } catch (e: IOException) {
                fails = if (part.length() > before) 1 else fails + 1
                if (fails >= TRIES) throw e
                var left = waitMs * fails
                while (left > 0) { stop()?.let { throw Stopped(it) }; Thread.sleep(minOf(left, 250)); left -= 250 }
            }
        }
        if (!sha(part).equals(sha256, ignoreCase = true)) { part.delete(); throw Damaged() }
    }

    private fun stream(url: String, part: File, size: Long, stop: () -> String?, progress: (Long) -> Unit) {
        val from = part.length()
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000; conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", AGENT)
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (from > 0) conn.setRequestProperty("Range", "bytes=$from-")
            val code = conn.responseCode
            if (code == 404) throw NotFound()
            if (code != 200 && code != 206) throw IOException("HTTP $code")
            RandomAccessFile(part, "rw").use { out ->
                // 200 = the server sent the whole file again: start over.
                var at = if (code == 206) from else 0L
                out.setLength(at); out.seek(at)
                val buf = ByteArray(64 * 1024)
                conn.inputStream.use { input ->
                    while (at < size) {
                        stop()?.let { throw Stopped(it) }
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), size - at).toInt())
                        if (n < 0) throw IOException("cut off")
                        out.write(buf, 0, n); at += n
                        progress(at)
                    }
                }
            }
        } finally { conn.disconnect() }
    }

    fun sha(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(256 * 1024); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
