package dev.stratus.ui

import androidx.compose.ui.graphics.ImageBitmap
import dev.stratus.core.dav.DavResource

/**
 * The tiles already decoded, so one scrolled back on screen is drawn at
 * once: it was the JPEG decoded again each time, behind an icon
 * (stratus-app#320). Few of them, because a decoded tile is a third of a
 * megabyte where its JPEG was twenty kilobytes; the bytes of the rest are
 * core's to keep. Read and written from the thread that composes.
 */
internal object TilePictures {
    private val decoded = LinkedHashMap<String, ImageBitmap>()

    fun peek(entry: DavResource): ImageBitmap? {
        val key = keyOf(entry)
        // Taken out and put back so that iteration order is least recently used first.
        return decoded.remove(key)?.also { decoded[key] = it }
    }

    fun keep(entry: DavResource, picture: ImageBitmap) {
        decoded[keyOf(entry)] = picture
        while (decoded.size > MOST) decoded.remove(decoded.keys.first())
    }

    /** For a server somebody has signed out of. */
    fun clear() = decoded.clear()

    private fun keyOf(entry: DavResource) = "${entry.path} ${entry.etag.orEmpty()}"

    private const val MOST = 64
}
