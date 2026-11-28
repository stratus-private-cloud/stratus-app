package dev.stratus.core.media

import dev.stratus.core.dav.DavClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SlideshowTest {

    private fun listing(vararg hrefs: String) = buildString {
        append("""<multistatus xmlns="DAV:">""")
        for (href in hrefs) {
            append("<response><href>$href</href><propstat><prop><resourcetype>")
            if (href.endsWith("/")) append("<collection/>")
            append("</resourcetype></prop><status>HTTP/1.1 200 OK</status></propstat></response>")
        }
        append("</multistatus>")
    }

    private val asked = mutableListOf<String>()

    private fun dav(tree: Map<String, String>) = DavClient(
        HttpClient(
            MockEngine { request ->
                val path = request.url.encodedPath
                asked += path
                if (path in tree) respond(tree.getValue(path), HttpStatusCode.MultiStatus) else respond("", HttpStatusCode.NotFound)
            },
        ),
        "http://host/",
    )

    private val library = mapOf(
        "/photos/" to listing("/photos/2025/", "/photos/2026/"),
        "/photos/2026/" to listing("/photos/2026/9/", "/photos/2026/11/"),
        "/photos/2026/11/" to listing("/photos/2026/11/a.jpg", "/photos/2026/11/b.jpg", "/photos/2026/11/clip.mp4"),
        "/photos/2026/9/" to listing("/photos/2026/9/c.jpg"),
        "/photos/2025/" to listing("/photos/2025/12/"),
        "/photos/2025/12/" to listing("/photos/2025/12/d.jpg"),
    )

    @Test
    fun theNewestPhotographsAndNoFilmsShuffled() = runTest {
        val slides = slideshow(dav(library), seed = 1, atMost = 3)!!
        assertEquals(setOf("a.jpg", "b.jpg", "c.jpg"), slides.map { it.name }.toSet())
    }

    @Test
    fun itStopsListingOnceItHasEnough() = runTest {
        slideshow(dav(library), seed = 1, atMost = 2)
        assertEquals(listOf("/photos/", "/photos/2026/", "/photos/2026/11/"), asked)
    }

    @Test
    fun theSameSeedIsTheSameOrder() = runTest {
        assertEquals(
            slideshow(dav(library), seed = 7)!!.map { it.name },
            slideshow(dav(library), seed = 7)!!.map { it.name },
        )
    }

    @Test
    fun aServerWithNoTimelineHasNoSlideshow() = runTest {
        assertNull(slideshow(dav(emptyMap()), seed = 1))
    }
}
