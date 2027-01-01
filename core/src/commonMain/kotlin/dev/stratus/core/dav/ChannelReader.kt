package dev.stratus.core.dav

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import nl.adaptivity.xmlutil.XmlUtilInternal
import nl.adaptivity.xmlutil.core.impl.multiplatform.Reader

/**
 * A response's body as the characters the XML parser asks for, so a listing
 * is parsed as it arrives and never held whole (stratus-app#318).
 *
 * The parser pulls and the channel suspends, so each refill blocks the
 * thread that is parsing until the network has something: whoever parses
 * through this does it where a thread may wait. Under [job], so the listing
 * being cancelled ends the wait.
 *
 * UTF-8 only, which is what a multistatus is; the caller checks.
 *
 * `Reader` is the library's own and marked internal to it: it is the only
 * door its parser has that is not a whole string, and a release that moves it
 * fails to compile here, not on somebody's phone.
 */
@OptIn(XmlUtilInternal::class)
internal class ChannelReader(
    private val channel: ByteReadChannel,
    private val job: Job?,
    chunk: Int = CHUNK,
) : Reader() {
    private val bytes = ByteArray(chunk)

    /** Bytes at the front of [bytes] that ended a chunk in the middle of a character. */
    private var carried = 0
    private var text = ""
    private var at = 0

    /** What went wrong on the wire, which the parser would report as bad XML. */
    var failed: Throwable? = null
        private set

    override fun read(buf: CharArray, offset: Int, len: Int): Int {
        if (len == 0) return 0
        while (at == text.length) if (!refill()) return -1
        val count = minOf(len, text.length - at)
        text.toCharArray(buf, offset, at, at + count)
        at += count
        return count
    }

    /** Nothing to do: the response is its caller's to close. */
    override fun close() {}

    private fun refill(): Boolean {
        val got = try {
            if (job == null) runBlocking { fill() } else runBlocking(job) { fill() }
        } catch (e: Throwable) {
            failed = e
            throw e
        }
        if (got < 0) {
            if (carried == 0) return false
            // A body that ends inside a character: decoded as it is, which is a replacement mark.
            text = bytes.decodeToString(0, carried)
            carried = 0
            at = 0
            return true
        }
        val end = carried + got
        val whole = wholeCharacters(bytes, end)
        text = bytes.decodeToString(0, whole)
        at = 0
        bytes.copyInto(bytes, 0, whole, end)
        carried = end - whole
        return true
    }

    private suspend fun fill(): Int {
        // Zero is "nothing yet" and not the end, so asked again until it is one or the other.
        while (true) {
            val got = channel.readAvailable(bytes, carried, bytes.size - carried)
            if (got > 0) return got
            // Ktor reports a channel that failed as one that ended: an empty
            // read, which here would be a folder with fewer files in it.
            channel.closedCause?.let { throw it }
            if (got < 0 || channel.isClosedForRead) return -1
            channel.awaitContent()
        }
    }

    private companion object {
        const val CHUNK = 64 * 1024
    }
}

/** How many of the first [end] bytes are whole UTF-8 characters: a chunk may end inside one. */
internal fun wholeCharacters(bytes: ByteArray, end: Int): Int {
    var start = end - 1
    // Back over continuation bytes to the byte that leads the last character, at most three.
    while (start >= 0 && end - start < 4 && (bytes[start].toInt() and 0xC0) == 0x80) start--
    if (start < 0) return end
    val lead = bytes[start].toInt() and 0xFF
    val needs = when {
        lead < 0x80 -> 1
        lead and 0xE0 == 0xC0 -> 2
        lead and 0xF0 == 0xE0 -> 3
        lead and 0xF8 == 0xF0 -> 4
        else -> 1
    }
    return if (end - start < needs) start else end
}
