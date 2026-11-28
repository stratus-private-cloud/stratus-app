package dev.stratus.core.backup

import dev.stratus.core.crypto.sha256
import dev.stratus.core.dav.DavClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlin.test.Test
import kotlin.test.assertEquals

class FreeUpSpaceTest {

    private class Roll(val assets: List<Asset>, val bytes: Map<String, ByteArray>) : AssetSource {
        override suspend fun access() = MediaAccess.Full
        override suspend fun sources() = listOf(MediaSource("camera", "Camera", assets.size))
        override suspend fun assets(from: Set<String>, addedAfterEpochMs: Long) = assets
        override suspend fun open(localId: String, part: AssetPart, from: Long): RawSource =
            Buffer().apply { write(bytes.getValue(localId)) }
    }

    private val layout = RemoteLayout()
    private val september = utcMillis(2026, 9, 1, 12, 0, 0)

    private fun photo(id: String, bytes: ByteArray, motion: MotionPart? = null) =
        Asset(id, september + id.hashCode(), originalName = "$id.jpg", sizeBytes = bytes.size.toLong(), motion = motion)

    private fun hex(bytes: ByteArray) = sha256(bytes).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    /** What the server holds in September: a path, its size and its ETag. */
    private suspend fun find(
        assets: List<Pair<Asset, ByteArray>>,
        held: List<Triple<String, Long, String>>,
        queued: Set<String> = emptySet(),
    ): Freeable {
        val listing = buildString {
            append("""<multistatus xmlns="DAV:">""")
            for ((path, size, etag) in held) {
                append("<response><href>$path</href><propstat><prop><resourcetype/>")
                append("<getcontentlength>$size</getcontentlength><getetag>\"$etag\"</getetag>")
                append("</prop><status>HTTP/1.1 200 OK</status></propstat></response>")
            }
            append("</multistatus>")
        }
        val dav = DavClient(
            HttpClient(MockEngine { respond(listing, HttpStatusCode.MultiStatus) }),
            "https://host/",
        )
        val roll = Roll(assets.map { it.first }, assets.associate { it.first.localId to it.second })
        return FreeUpSpace(roll, layout, dav).find(setOf("camera"), queued)
    }

    private val a = byteArrayOf(1, 2, 3)
    private val b = byteArrayOf(4, 5, 6, 7)

    @Test
    fun whatTheServerHoldsByteForByteCanGo() = runTest {
        val one = photo("one", a)
        val freed = find(listOf(one to a), listOf(Triple(layout.pathFor(one), 3, hex(a))))
        assertEquals(Freeable(listOf("one"), 3, 0), freed)
    }

    @Test
    fun aFileTheServerNoLongerHoldsStays() = runTest {
        val one = photo("one", a)
        assertEquals(Freeable(emptyList(), 0, 0), find(listOf(one to a), emptyList()))
    }

    @Test
    fun aDifferentSizeOrADifferentHashStays() = runTest {
        val one = photo("one", a)
        val two = photo("two", b)
        val freed = find(
            listOf(one to a, two to b),
            listOf(Triple(layout.pathFor(one), 4, hex(a)), Triple(layout.pathFor(two), 4, hex(a))),
        )
        assertEquals(emptyList(), freed.localIds)
    }

    @Test
    fun anETagThatIsNotASha256ProvesNothing() = runTest {
        val one = photo("one", a)
        val freed = find(listOf(one to a), listOf(Triple(layout.pathFor(one), 3, "5f3a-17")))
        assertEquals(Freeable(emptyList(), 0, 1), freed)
    }

    @Test
    fun whatIsStillQueuedAndALivePhotoStay() = runTest {
        val one = photo("one", a)
        val live = photo("live", b, motion = MotionPart("live.mov", 1))
        val freed = find(
            listOf(one to a, live to b),
            listOf(Triple(layout.pathFor(one), 3, hex(a)), Triple(layout.pathFor(live), 4, hex(b))),
            queued = setOf("one"),
        )
        assertEquals(emptyList(), freed.localIds)
    }
}
