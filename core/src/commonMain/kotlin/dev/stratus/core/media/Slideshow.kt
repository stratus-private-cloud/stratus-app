package dev.stratus.core.media

import dev.stratus.core.dav.DavClient
import dev.stratus.core.dav.DavError
import dev.stratus.core.dav.DavResource
import dev.stratus.core.files.isPicture
import kotlin.random.Random

/**
 * The screen saver's photographs (stratus-app#271): the newest [atMost] in a
 * Stratus's `photos/` timeline, a month at a time back from now, in an order
 * shuffled by [seed]. Null where there is no timeline, which is any server
 * that is not a Stratus.
 */
suspend fun slideshow(dav: DavClient, seed: Long, atMost: Int = 200, floor: String = "/photos/"): List<DavResource>? {
    val years = try {
        dav.list(floor)
    } catch (_: DavError) {
        return null
    }.newestFirst()

    val found = mutableListOf<DavResource>()
    for (year in years) {
        for (month in dav.list(year.path).newestFirst()) {
            found += dav.list(month.path, taken = true).filter(::isPicture).sortedByDescending { it.taken ?: it.name }
            if (found.size >= atMost) return found.take(atMost).shuffled(Random(seed))
        }
    }
    return found.shuffled(Random(seed))
}

/** The folders named by a number, the largest first: years, or months in one. */
private fun List<DavResource>.newestFirst(): List<DavResource> =
    filter { it.isDirectory && it.name.toIntOrNull() != null }.sortedByDescending { it.name.toInt() }
