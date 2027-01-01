package dev.stratus.core.media

import dev.stratus.core.dav.DavResource
import dev.stratus.core.backup.Connections
import dev.stratus.core.dav.DavPath
import dev.stratus.core.files.FileKind
import dev.stratus.core.files.Sections
import dev.stratus.core.files.kindOf
import dev.stratus.core.server.ServerStore
import dev.stratus.core.share.ShareLinks
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import io.ktor.util.date.getTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** What the server has to say when it is asked for a picture of a file. */
sealed interface Thumbnail {
    /** The bytes, which are a JPEG whatever the file was. */
    class Picture(val bytes: ByteArray) : Thumbnail

    /** There is none and asking again will not change that. */
    data object None : Thumbnail

    /**
     * The server is making as many as it can right now, and [afterMs] is how
     * long it asked to be left alone for.
     *
     * The whole reason this type exists: null used to mean this as well as
     * [None], so a refusal became an icon that never became a picture
     * (stratus-app#130).
     */
    data class NotNow(val afterMs: Long) : Thumbnail
}

/**
 * The server's own rendering of a file, asked for a few at a time.
 *
 * One per process, because the budget is the server's rather than any one
 * screen's: the picker and -- when it has them -- the app's own listing queue
 * behind the same [atOnce] permits and sit out the same refusal.
 *
 * Two things it is careful about, and both are stratus-app#130:
 *
 * - **It bounds what this app puts on the wire.** A picker binds forty rows and
 *   asks about each, which against a one-CPU server is thirty-five refusals to
 *   learn what one of them said. The number is about being a reasonable client
 *   of any WebDAV server rather than a guess at this one's capacity.
 * - **A `503` closes the door for as long as it asked.** While it is closed
 *   nothing is sent at all, so one refusal costs one request rather than one
 *   per row.
 *
 * **It remembers what it was given**, up to [keepBytes] of JPEG, so that
 * scrolling back over a grid draws from memory rather than asking again. The
 * address was signed per second when this was written, so nothing below
 * this -- no HTTP cache -- could have recognised a second request as the first. Keyed by the
 * file's ETag where the listing gave one, so an overwrite is a new picture.
 *
 * It is the one piece here that knows it may be talking to a Stratus, and it
 * costs nothing to be wrong about: `/thumb/` on anything else answers something
 * that is not an image, which is [Thumbnail.None] and an icon. `Retry-After` is
 * ordinary HTTP and adds no Stratus-only knowledge beyond that address.
 */
class Thumbnails(
    private val instances: ServerStore,
    private val connections: Connections,
    atOnce: Int = AT_ONCE,
    private val keepBytes: Long = KEEP_BYTES,
    private val now: () -> Long = { getTimeMillis() },
    /** Where a picture outlives the process (stratus-app#320); null keeps them in memory alone. */
    private val onDisk: (suspend () -> KeptThumbnails)? = null,
) {
    private val slots = Semaphore(atOnce)
    private val lock = Mutex()
    private var closedUntil = 0L
    private val kept = LinkedHashMap<String, Thumbnail.Picture>()
    private var keptBytes = 0L

    /**
     * A listed file's picture, asked for where it really is: one in a
     * generated collection -- `/videos/`, `/photos/` -- has a signable address
     * only under `/files/`, which the listing gives as [DavResource.source].
     */
    suspend fun of(entry: DavResource, width: Int): Thumbnail = of(entry.source ?: entry.path, width, entry.etag)

    /**
     * The picture for a whole screen: the larger size a Stratus makes, which
     * [of] never asks for (stratus-app#311). Not remembered, because one of
     * these is worth dozens of tiles and whoever fills a screen shows one at
     * a time.
     */
    suspend fun large(entry: DavResource): Thumbnail = ask(entry.source ?: entry.path, SCREEN_WIDTH, key = null)

    /** [path] is as WebDAV gives it, leading slash and all. */
    suspend fun of(path: String, asked: Int, etag: String? = null): Thumbnail {
        val width = widthFor(asked)
        val instance = instances.instance() ?: return Thumbnail.None
        return ask(path, width, "${instance.baseUrl} $path $width ${etag.orEmpty()}")
    }

    private suspend fun ask(path: String, width: Int, key: String?): Thumbnail {
        val instance = instances.instance() ?: return Thumbnail.None
        key?.let { recall(it) }?.let { return it }
        left()?.let { return it }
        val credentials = instances.credentials() ?: return Thumbnail.None
        val connection = connections.to(instance) ?: return Thumbnail.None
        // Not signed: the request carries the credentials, so it needs no
        // key from the server and no clock to have expired by.
        val url = ShareLinks(instance.baseUrl, credentials.username, connection.dav.shareKey)
            .thumbnailUnsigned(path, width) ?: return Thumbnail.None
        return slots.withPermit {
            // Asked again in here because waiting for a permit is where most of
            // a bound grid's requests spend their time, and the door may have
            // shut while they did.
            key?.let { recall(it) } ?: left() ?: fetch(connection.http, url).let { if (key == null) it else keep(key, it) }
        }
    }

    /**
     * An album's cover from a Stratus's music collection, where it hangs off
     * the album's own address as `?cover=<pixels>` rather than being one of
     * its files. Under the same permits and the same refusal as a thumbnail.
     */
    suspend fun cover(album: String, asked: Int): Thumbnail {
        val width = widthFor(asked)
        val instance = instances.instance() ?: return Thumbnail.None
        val key = "${instance.baseUrl} $album ?cover=$width"
        recall(key)?.let { return it }
        left()?.let { return it }
        val connection = connections.to(instance) ?: return Thumbnail.None
        val url = instance.baseUrl.trimEnd('/') + DavPath.encodePath(album.trimEnd('/')) + "/?cover=$width"
        return slots.withPermit { recall(key) ?: left() ?: keep(key, fetch(connection.http, url)) }
    }

    private suspend fun recall(key: String): Thumbnail.Picture? {
        lock.withLock {
            // Taken out and put back so that iteration order is least recently used first.
            kept.remove(key)?.also { kept[key] = it }
        }?.let { return it }
        // A cache that cannot be read is a picture fetched again and nothing worse.
        val stored = try {
            onDisk?.invoke()?.get(key)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null
        return Thumbnail.Picture(stored).also { remember(key, it) }
    }

    private suspend fun keep(key: String, answer: Thumbnail): Thumbnail {
        if (answer !is Thumbnail.Picture || answer.bytes.size > keepBytes) return answer
        remember(key, answer)
        try {
            onDisk?.invoke()?.put(key, answer.bytes, now())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Kept in memory all the same.
        }
        return answer
    }

    private suspend fun remember(key: String, answer: Thumbnail.Picture) {
        lock.withLock {
            kept.put(key, answer)?.let { keptBytes -= it.bytes.size }
            keptBytes += answer.bytes.size
            val oldest = kept.entries.iterator()
            while (keptBytes > keepBytes && oldest.hasNext()) {
                keptBytes -= oldest.next().value.bytes.size
                oldest.remove()
            }
        }
    }

    private suspend fun fetch(http: HttpClient, url: String): Thumbnail = try {
        val response = http.get(url)
        val type = response.headers[HttpHeaders.ContentType].orEmpty()
        when {
            response.status == HttpStatusCode.ServiceUnavailable ||
                response.status == HttpStatusCode.TooManyRequests ->
                Thumbnail.NotNow(close(waitOf(response.headers[HttpHeaders.RetryAfter])))
            response.status.isSuccess() && type.startsWith("image/") ->
                Thumbnail.Picture(response.bodyAsBytes())
            else -> Thumbnail.None
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Not an absence: nothing was learned about whether there is a picture.
        // It does not shut the door either, which is about the server being
        // full rather than about one request failing.
        Thumbnail.NotNow(DEFAULT_WAIT)
    }

    /** How long is left of a refusal, or null when there is none to serve. */
    private suspend fun left(): Thumbnail.NotNow? = lock.withLock {
        (closedUntil - now()).takeIf { it > 0 }?.let(Thumbnail::NotNow)
    }

    /**
     * Answers what is left rather than what was asked for, so that two refusals
     * at once cannot report a door shorter than the door.
     */
    private suspend fun close(wait: Long): Long = lock.withLock {
        closedUntil = maxOf(closedUntil, now() + wait)
        closedUntil - now()
    }

    /**
     * Seconds, which is what the server sends. RFC 9110 allows a date there
     * too; anything this cannot read is [DEFAULT_WAIT], and the ceiling is so
     * that a server having a bad day cannot turn pictures off for an afternoon.
     */
    private fun waitOf(header: String?): Long {
        val seconds = header?.trim()?.toLongOrNull() ?: return DEFAULT_WAIT
        return (seconds * 1000).coerceIn(1_000, LONGEST_WAIT)
    }

    companion object {
        const val AT_ONCE = 4

        // A 300-pixel JPEG from a Stratus is 15-30 KB, so this is several
        // hundred tiles: a few screens of scrolling back.
        const val KEEP_BYTES = 16L * 1024 * 1024
        private const val DEFAULT_WAIT = 5_000L
        private const val LONGEST_WAIT = 30_000L
    }
}

/**
 * What a listing draws beside a row on a Stratus, or null for a row with no
 * picture: an album's cover and a person's face hang off their folders
 * (stratus-backend#541), and a photograph, a recording and a face's
 * photograph have thumbnails. Decided by where the row is, which is the
 * server's layout and so this module's to know (stratus-app#323).
 *
 * [rows] is whether the tree is a Stratus's, where a photograph or a
 * recording anywhere under `files/` has one too (stratus-app#333), asked for
 * at the smaller size the server makes ahead since a row draws it small.
 * Said by the caller, because a path cannot tell a Stratus's `files/` from a
 * folder of that name on any other server.
 */
suspend fun Thumbnails.tile(entry: DavResource, width: Int, rows: Boolean = false): Thumbnail? = when {
    entry.isDirectory && Sections.depth(entry.path, Sections.MUSIC) == 2 -> cover(entry.path, width)
    entry.isDirectory && Sections.depth(entry.path, Sections.PEOPLE) == 1 -> cover(entry.path, width)
    !entry.isDirectory && Sections.depth(entry.path, Sections.PEOPLE) == 2 -> of(entry, width)
    !entry.isDirectory && Sections.depth(entry.path, Sections.PHOTOS) == 3 -> of(entry, width)
    !entry.isDirectory && Sections.depth(entry.path, Sections.VIDEOS) == 3 -> of(entry, width)
    rows && hasRowPicture(entry) -> of(entry, SMALLEST_TILE)
    else -> null
}

/** Whether [entry] is a row a Stratus has a picture for: a photograph or a recording in its tree. */
fun hasRowPicture(entry: DavResource): Boolean =
    Sections.depth(entry.path, Sections.FILES) >= 1 && kindOf(entry).let { it == FileKind.Photo || it == FileKind.Film }

/**
 * What a picture is asked for at: between the two sizes a Stratus makes ahead,
 * 96 and 300 (stratus-app#239). Android's picker hands over whatever size its
 * row is, and past 300 the server rounds up to 1200 and makes it on demand --
 * seconds of decoding on a small server, for a picture that evicted the app's
 * own tiles from the shared cache when it arrived.
 */
internal fun widthFor(asked: Int): Int = asked.coerceIn(SMALLEST_TILE, LARGEST_TILE)

private const val SMALLEST_TILE = 96
private const val LARGEST_TILE = 300

/** The larger of the two sizes the server makes, as the cast asks for a television. */
private const val SCREEN_WIDTH = 1200
