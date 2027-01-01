package dev.stratus.core.dav

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.close
import io.ktor.utils.io.writeFully
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.IOException

class ChannelReaderTest {

    private fun textOf(reader: ChannelReader): String = buildString {
        val into = CharArray(7)
        while (true) {
            val got = reader.read(into, 0, into.size)
            if (got < 0) break
            appendRange(into, 0, got)
        }
    }

    @Test
    fun aCharacterCutByTheEndOfAChunkIsStillOneCharacter() = runTest {
        // Two, three and four bytes each, through a buffer of five: every
        // boundary falls inside one of them sooner or later.
        val said = "añoñ 写真写真 🙂🙂 fin".repeat(9)
        val read = withContext(Dispatchers.IO) { textOf(ChannelReader(ByteReadChannel(said.encodeToByteArray()), null, chunk = 5)) }
        assertEquals(said, read)
    }

    @Test
    fun whereAChunkMayBeCut() {
        val bytes = "a写🙂".encodeToByteArray()
        assertEquals(1, wholeCharacters(bytes, 1))
        assertEquals(1, wholeCharacters(bytes, 2))
        assertEquals(1, wholeCharacters(bytes, 3))
        assertEquals(4, wholeCharacters(bytes, 4))
        assertEquals(4, wholeCharacters(bytes, 7))
        assertEquals(8, wholeCharacters(bytes, 8))
        assertEquals(0, wholeCharacters(bytes, 0))
    }

    private fun listing(count: Int) = buildString {
        append("""<multistatus xmlns="DAV:">""")
        repeat(count) {
            append("""<response><href>/dav/año/写真-$it.jpg</href><propstat><prop><resourcetype/>""")
            append("""<getcontentlength>$it</getcontentlength></prop><status>HTTP/1.1 200 OK</status></propstat></response>""")
        }
        append("</multistatus>")
    }

    @Test
    fun aListingIsParsedAsItArrives() = runTest {
        // stratus-app#318: the whole body was read into a string first. Here
        // the end of it is not sent until the rows before it have been asked
        // for, which a parser waiting for the whole body would never do.
        val body = ByteChannel()
        val whole = listing(3_000).encodeToByteArray()
        val dav = DavClient(HttpClient(MockEngine { respond(body, HttpStatusCode.MultiStatus) }), "http://host/dav/")
        launch(Dispatchers.IO) {
            body.writeFully(whole, 0, whole.size / 2)
            body.flush()
            body.writeFully(whole, whole.size / 2, whole.size)
            body.close()
        }
        val rows = dav.list("/año")
        assertEquals(3_000, rows.size)
        assertEquals("/año/写真-2999.jpg", rows.last().path)
    }

    @Test
    fun aLineThatDropsHalfwayIsNotBadXml() = runTest {
        val body = ByteChannel()
        val dav = DavClient(HttpClient(MockEngine { respond(body, HttpStatusCode.MultiStatus) }), "http://host/dav/")
        launch(Dispatchers.IO) {
            val half = listing(50).encodeToByteArray()
            body.writeFully(half, 0, half.size / 2)
            body.flush()
            body.close(IOException("connection reset"))
        }
        assertFailsWith<IOException> { dav.list("/año") }
        // And it is the listing that failed, not whoever asked for it.
        currentCoroutineContext().ensureActive()
    }

    @Test
    fun aListingNobodyWantsAnyMoreStopsWaiting() = runTest {
        // The parser blocks a thread for the network; cancelling has to be what frees it.
        val body = ByteChannel()
        val dav = DavClient(HttpClient(MockEngine { respond(body, HttpStatusCode.MultiStatus) }), "http://host/dav/")
        val waiting = CompletableDeferred<Unit>()
        val asking = launch(Dispatchers.IO) {
            waiting.complete(Unit)
            dav.list("/año")
        }
        waiting.await()
        body.writeFully("""<multistatus xmlns="DAV:">""".encodeToByteArray())
        body.flush()
        asking.cancelAndJoin()
        assertTrue(asking.isCancelled)
    }

    @Test
    fun aBodyThatSimplyStopsIsBadXml() = runTest {
        val cut = listing(5).dropLast(20)
        val dav = DavClient(HttpClient(MockEngine { respond(cut, HttpStatusCode.MultiStatus) }), "http://host/dav/")
        assertFailsWith<DavError.Malformed> { dav.list("/año") }
    }
}
