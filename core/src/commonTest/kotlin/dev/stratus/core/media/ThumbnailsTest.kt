package dev.stratus.core.media

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.stratus.core.backup.BackupDatabase
import dev.stratus.core.backup.Connection
import dev.stratus.core.backup.Connections
import dev.stratus.core.dav.DavClient
import dev.stratus.core.dav.DavResource
import dev.stratus.core.net.Credentials
import dev.stratus.core.server.Server
import dev.stratus.core.server.ServerStore
import dev.stratus.core.store.SecureStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.http.isSuccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class MemoryStore : SecureStore {
    val values = mutableMapOf<String, String>()
    override suspend fun read(key: String) = values[key]
    override suspend fun write(key: String, value: String) { values[key] = value }
    override suspend fun delete(key: String) { values.remove(key) }
}

class ThumbnailsTest {

    private val seen = mutableListOf<HttpRequestData>()

    // The engine answers on several threads at once in onlySoManyGoOutAtOnce,
    // and a list written from two of them loses entries -- or, on Kotlin/Native,
    // throws, which is a NotNow where a Picture was asserted (stratus-app#173).
    private val seenLock = Mutex()
    private var clock = 1_700_000_000_000L

    private suspend fun thumbnails(
        type: String = "image/jpeg",
        keepBytes: Long = Thumbnails.KEEP_BYTES,
        onDisk: KeptThumbnails? = null,
        answer: suspend (HttpRequestData) -> Pair<HttpStatusCode, String>,
    ): Thumbnails {
        val engine = MockEngine { request ->
            seenLock.withLock { seen += request }
            val (status, body) = answer(request)
            val headers = when {
                status == HttpStatusCode.ServiceUnavailable -> headersOf("Retry-After", body)
                status.isSuccess() -> headersOf("Content-Type", type)
                else -> headersOf("Content-Type", "text/plain")
            }
            respond(body, status, headers)
        }
        val http = HttpClient(engine)
        val instances = ServerStore(MemoryStore())
        instances.put(Server("http://host/", "edu"), Credentials("edu", "secret"))
        val connections = Connections { Connection(http, DavClient(http, it.baseUrl)) }
        return Thumbnails(instances, connections, keepBytes = keepBytes, now = { clock }, onDisk = onDisk?.let { { it } })
    }

    @Test
    fun aPictureIsTheOrdinaryAnswer() = runTest {
        val thumbs = thumbnails { HttpStatusCode.OK to "jpeg" }
        assertEquals("jpeg", assertIs<Thumbnail.Picture>(thumbs.of("/files/a.jpg", 96)).bytes.decodeToString())

        // Not signed: the request carries the credentials, and a signature
        // would need the server's key first (stratus-backend#661). It was
        // signed once, with a clock of zero, which the share gate refused
        // before it looked at the credentials (stratus-app#130).
        assertNull(seen.single().url.parameters["k"])
    }

    @Test
    fun aPictureIsAskedForAtASizeTheServerHasMade() = runTest {
        // stratus-app#239: the picker asks at its row's size, and past 300 a
        // Stratus makes a 1200-pixel picture on demand.
        val thumbs = thumbnails { HttpStatusCode.OK to "jpeg" }
        thumbs.of("/files/a.jpg", 1200)
        thumbs.of("/files/b.jpg", 50)
        thumbs.cover("/music/Band/Record/", 1200)
        assertEquals(
            listOf("300", "96", "300"),
            seen.map { it.url.parameters["size"] ?: it.url.parameters["cover"] },
        )
    }

    @Test
    fun aWholeScreenIsAskedForAtTheLargerSizeAndNotKept() = runTest {
        val thumbs = thumbnails { HttpStatusCode.OK to "jpeg" }
        val photo = DavResource(path = "/photos/2026/11/a.jpg", isDirectory = false, source = "/files/a.jpg")

        assertIs<Thumbnail.Picture>(thumbs.large(photo))
        assertIs<Thumbnail.Picture>(thumbs.large(photo))

        assertEquals(listOf("1200", "1200"), seen.map { it.url.parameters["size"] })
        assertEquals("/thumb/a.jpg", seen.first().url.encodedPath)
    }

    @Test
    fun aFileInAGeneratedCollectionIsAskedForWhereItReallyIs() = runTest {
        // A recording listed under /videos/ has no signable address there, so
        // asking by its listed path sent nothing and every tile was blank.
        val thumbs = thumbnails { HttpStatusCode.OK to "jpeg" }
        val clip = DavResource("/videos/2026/10/clip.mp4", isDirectory = false, source = "/files/camera/clip.mp4")
        assertIs<Thumbnail.Picture>(thumbs.of(clip, 96))
        assertEquals("/thumb/camera/clip.mp4", seen.single().url.encodedPath)
    }

    @Test
    fun aPhotographInTheTreeHasARowPictureOnAStratusAndNowhereElse() = runTest {
        val thumbs = thumbnails { HttpStatusCode.OK to "jpeg" }
        val photo = DavResource("/files/holiday/a.heic", isDirectory = false)

        // Any other server may have a folder called files, and is asked nothing.
        assertNull(thumbs.tile(photo, 300))
        assertTrue(seen.isEmpty())

        assertIs<Thumbnail.Picture>(thumbs.tile(photo, 300, rows = true))
        assertEquals("/thumb/holiday/a.heic", seen.single().url.encodedPath)
        // The smaller of the two sizes made ahead, whatever a tile would ask for.
        assertEquals("96", seen.single().url.parameters["size"])

        assertNull(thumbs.tile(DavResource("/files/notes.txt", isDirectory = false), 300, rows = true))
        assertNull(thumbs.tile(DavResource("/files/holiday", isDirectory = true), 300, rows = true))
        assertEquals(1, seen.size)
    }

    @Test
    fun whatIsNotAPictureIsAnAbsence() = runTest {
        // A file that has none answers 404, and a server that is not a Stratus
        // answers something that is not an image at all. Both are an icon, and
        // neither is worth asking about again.
        assertIs<Thumbnail.None>(thumbnails { HttpStatusCode.NotFound to "no" }.of("/files/a.txt", 96))
        assertIs<Thumbnail.None>(
            thumbnails(type = "text/html") { HttpStatusCode.OK to "<html>" }.of("/files/a.txt", 96),
        )
    }

    @Test
    fun aRefusalIsNotAnAbsenceAndCostsOneRequest() = runTest {
        var full = true
        val thumbs = thumbnails {
            if (full) HttpStatusCode.ServiceUnavailable to "5" else HttpStatusCode.OK to "jpeg"
        }

        val refused = assertIs<Thumbnail.NotNow>(thumbs.of("/files/a.jpg", 96))
        assertEquals(5_000, refused.afterMs, "the server's own Retry-After was not honoured")

        // The point of the door: the next thirty-nine rows do not each go and
        // learn the same thing.
        repeat(5) { assertIs<Thumbnail.NotNow>(thumbs.of("/files/$it.jpg", 96)) }
        assertEquals(1, seen.size, "a closed door still sent requests")

        // And it opens by itself, with nothing to clear and nobody to tell.
        clock += 5_000
        full = false
        assertIs<Thumbnail.Picture>(thumbs.of("/files/a.jpg", 96))
    }

    @Test
    fun aWaitNobodyCanReadIsStillAWaitAndNoneIsAnAfternoon() = runTest {
        // RFC 9110 allows a date there, and a server may send no header at all.
        val dated = thumbnails { HttpStatusCode.ServiceUnavailable to "Wed, 21 Oct 2026 07:28:00 GMT" }
        assertEquals(5_000, assertIs<Thumbnail.NotNow>(dated.of("/files/a.jpg", 96)).afterMs)

        // Honoured, but not to the point where one bad answer turns pictures
        // off for the rest of the afternoon.
        val long = thumbnails { HttpStatusCode.ServiceUnavailable to "86400" }
        assertEquals(30_000, assertIs<Thumbnail.NotNow>(long.of("/files/a.jpg", 96)).afterMs)
    }

    @Test
    fun aServerThatCannotBeReachedIsNotAnAbsenceEither() = runTest {
        val thumbs = thumbnails { throw IllegalStateException("the network went away") }
        assertIs<Thumbnail.NotNow>(thumbs.of("/files/a.jpg", 96))

        // It does not shut the door, which is about the server being full
        // rather than about one request failing.
        assertIs<Thumbnail.NotNow>(thumbs.of("/files/b.jpg", 96))
        assertEquals(2, seen.size)
    }

    @Test
    fun onlySoManyGoOutAtOnce() = runTest {
        val arrived = Channel<Unit>(Channel.UNLIMITED)
        val held = CompletableDeferred<Unit>()
        val thumbs = thumbnails {
            arrived.trySend(Unit)
            held.await()
            HttpStatusCode.OK to "jpeg"
        }

        // A real dispatcher, because what is being measured is what is in
        // flight at once and the test clock would step straight over it.
        withContext(Dispatchers.Default) {
            val asking = (1..12).map { async { thumbs.of("/files/$it.jpg", 96) } }
            repeat(Thumbnails.AT_ONCE) { arrived.receive() }
            delay(200)
            assertTrue(arrived.tryReceive().isFailure, "the app put more than its share on the wire")

            held.complete(Unit)
            assertTrue(asking.awaitAll().all { it is Thumbnail.Picture })
        }
    }

    @Test
    fun aPictureAlreadyGivenIsNotAskedForAgain() = runTest {
        // Scrolling back over a grid re-asked for every tile: the address is
        // signed per second, so nothing below this could tell it was the same.
        val thumbs = thumbnails { HttpStatusCode.OK to "jpeg" }
        thumbs.of(DavResource("/files/a.jpg", isDirectory = false, etag = "\"1\""), 300)
        clock += 60_000
        assertIs<Thumbnail.Picture>(thumbs.of(DavResource("/files/a.jpg", isDirectory = false, etag = "\"1\""), 300))
        assertEquals(1, seen.size)

        // An overwrite is another ETag and so another picture.
        thumbs.of(DavResource("/files/a.jpg", isDirectory = false, etag = "\"2\""), 300)
        assertEquals(2, seen.size)
    }

    @Test
    fun whatIsKeptIsBounded() = runTest {
        val thumbs = thumbnails(keepBytes = 8) { HttpStatusCode.OK to "jpeg" }
        thumbs.of("/files/a.jpg", 300)
        thumbs.of("/files/b.jpg", 300)
        thumbs.of("/files/c.jpg", 300)
        thumbs.of("/files/c.jpg", 300)
        assertEquals(3, seen.size)
        thumbs.of("/files/a.jpg", 300)
        assertEquals(4, seen.size)
    }

    @Test
    fun aRefusalIsNotKept() = runTest {
        var full = true
        val thumbs = thumbnails { if (full) HttpStatusCode.ServiceUnavailable to "1" else HttpStatusCode.OK to "jpeg" }
        assertIs<Thumbnail.NotNow>(thumbs.of("/files/a.jpg", 300))
        full = false
        clock += 1_000
        assertIs<Thumbnail.Picture>(thumbs.of("/files/a.jpg", 300))
    }

    @Test
    fun aPictureOutlivesTheProcessThatFetchedIt() = runTest {
        // stratus-app#320: a cold start downloaded the whole grid again.
        val database = BackupDatabase(BundledSQLiteDriver().open(":memory:"))
        val first = thumbnails(onDisk = database.thumbnails()) { HttpStatusCode.OK to "jpeg" }
        assertIs<Thumbnail.Picture>(first.of("/files/a.jpg", 300, "\"1\""))

        // Another life: nothing in memory, and nothing sent.
        val second = thumbnails(onDisk = database.thumbnails()) { HttpStatusCode.ServiceUnavailable to "5" }
        assertEquals("jpeg", assertIs<Thumbnail.Picture>(second.of("/files/a.jpg", 300, "\"1\"")).bytes.decodeToString())
        assertEquals(1, seen.size)

        // Signing out empties it with the rest.
        database.clear()
        assertIs<Thumbnail.NotNow>(second.of("/files/b.jpg", 300))
        assertNull(database.thumbnails().get("http://host/ /files/a.jpg 300 \"1\""))
    }

    @Test
    fun whatIsKeptOnDiskIsBoundedOldestFirst() = runTest {
        val connection = BundledSQLiteDriver().open(":memory:")
        BackupDatabase(connection).migrate()
        val kept = KeptThumbnails(connection, most = 1000)
        repeat(64) { kept.put("k$it", ByteArray(100), at = it.toLong()) }

        assertNull(kept.get("k0"))
        assertEquals(100, kept.get("k63")?.size)
    }
}
