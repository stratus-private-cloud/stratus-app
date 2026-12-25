package dev.stratus.core.dav

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The fixture is not invented: it is the exact body a running stratus-backend
 * answered a `Depth: 1` allprop with, including its habit of redeclaring the
 * DAV namespace on every element and the doubly-encoded href.
 */
class MultiStatusTest {

    private val realListing = """<?xml version="1.0" encoding="UTF-8"?>
<multistatus xmlns="DAV:"><response xmlns="DAV:"><href>/files/Photos/2026</href><propstat xmlns="DAV:"><prop xmlns="DAV:"><resourcetype xmlns="DAV:"><collection xmlns="DAV:"></collection></resourcetype></prop><status>HTTP/1.1 200 OK</status></propstat></response><response xmlns="DAV:"><href>/files/Photos/IMG%200001.jpg</href><propstat xmlns="DAV:"><prop xmlns="DAV:"><resourcetype xmlns="DAV:"></resourcetype><getcontentlength xmlns="DAV:">17</getcontentlength><getlastmodified xmlns="DAV:">Wed, 16 Sep 2026 05:58:21 GMT</getlastmodified><getcontenttype xmlns="DAV:">image/jpeg</getcontenttype><getetag xmlns="DAV:">&#34;21ac2586e213d1f490778a07bf0025a98fc57595863a282372bac594b398322b&#34;</getetag></prop><status>HTTP/1.1 200 OK</status></propstat></response><response xmlns="DAV:"><href>/files/Photos/a&amp;b%20%22c%22.txt</href><propstat xmlns="DAV:"><prop xmlns="DAV:"><getlastmodified xmlns="DAV:">Wed, 16 Sep 2026 05:58:21 GMT</getlastmodified><getcontenttype xmlns="DAV:">text/plain; charset=utf-8</getcontenttype><getetag xmlns="DAV:">&#34;046a4bf5dc2bb0d72622bb542356a3cbb88ed42d17103d509f9fc30de3b880b6&#34;</getetag><resourcetype xmlns="DAV:"></resourcetype><getcontentlength xmlns="DAV:">13</getcontentlength></prop><status>HTTP/1.1 200 OK</status></propstat></response><response xmlns="DAV:"><href>/files/Photos/ma%C3%B1ana.txt</href><propstat xmlns="DAV:"><prop xmlns="DAV:"><resourcetype xmlns="DAV:"></resourcetype><getcontentlength xmlns="DAV:">4</getcontentlength><getcontenttype xmlns="DAV:">text/plain; charset=utf-8</getcontenttype><getetag xmlns="DAV:">&#34;b221d9dbb083a7f33428d7c2a3c3198ae925614d70210e28716ccaa7cd4ddb79&#34;</getetag></prop><status>HTTP/1.1 200 OK</status></propstat></response></multistatus>"""

    @Test
    fun readsARealListing() {
        val entries = MultiStatus.parse(realListing, "/files")
        assertEquals(
            listOf("/Photos/2026", "/Photos/IMG 0001.jpg", "/Photos/a&b \"c\".txt", "/Photos/mañana.txt"),
            entries.map { it.path },
        )
    }

    @Test
    fun undoesXmlEscapingOverPercentEncodingInThatOrder() {
        // The wire carries a&amp;b%20%22c%22.txt. Undoing only one layer, or the
        // two in the wrong order, both produce a name nothing on the server has.
        val entry = MultiStatus.parse(realListing, "/files").first { it.path.contains("&") }
        assertEquals("a&b \"c\".txt", entry.name)
    }

    @Test
    fun readsTheCollectionAsADirectoryWithNoSize() {
        val directory = MultiStatus.parse(realListing, "/files").first()
        assertTrue(directory.isDirectory)
        assertNull(directory.size)
        assertNull(directory.etag)
    }

    @Test
    fun stripsTheQuotesAroundAnEtag() {
        val file = MultiStatus.parse(realListing, "/files")[1]
        assertEquals("21ac2586e213d1f490778a07bf0025a98fc57595863a282372bac594b398322b", file.etag)
        assertEquals(17L, file.size)
        assertEquals("image/jpeg", file.contentType)
        assertTrue((file.lastModifiedEpochMs ?: 0) > 0)
    }

    @Test
    fun matchesNamespacesByUriRatherThanPrefix() {
        val prefixed = """<?xml version="1.0"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>/files/a.txt</D:href>
                <D:propstat><D:prop><D:getcontentlength>5</D:getcontentlength></D:prop>
                <D:status>HTTP/1.1 200 OK</D:status></D:propstat>
              </D:response>
            </D:multistatus>"""
        val entry = MultiStatus.parse(prefixed, "/files").single()
        assertEquals("/a.txt", entry.path)
        assertEquals(5L, entry.size)
    }

    @Test
    fun acceptsNamespacesDeclaredOnInnerElements() {
        val late = """<multistatus xmlns="DAV:">
              <response><href>/files/b.txt</href>
                <propstat><prop><x:getcontentlength xmlns:x="DAV:">9</x:getcontentlength></prop>
                <status>HTTP/1.1 200 OK</status></propstat>
              </response>
            </multistatus>"""
        assertEquals(9L, MultiStatus.parse(late, "/files").single().size)
    }

    @Test
    fun ignoresPropertiesTheServerCouldNotSupply() {
        // The second propstat is the server saying "asked, could not answer".
        // Taking its properties would report a size of nothing as a real value.
        val partial = """<multistatus xmlns="DAV:">
              <response><href>/files/c.txt</href>
                <propstat><prop><getcontentlength>42</getcontentlength></prop>
                  <status>HTTP/1.1 200 OK</status></propstat>
                <propstat><prop><getcontenttype/><displayname/></prop>
                  <status>HTTP/1.1 404 Not Found</status></propstat>
              </response>
            </multistatus>"""
        val entry = MultiStatus.parse(partial, "/files").single()
        assertEquals(42L, entry.size)
        assertNull(entry.contentType)
    }

    @Test
    fun toleratesAnAbsoluteHref() {
        val absolute = """<multistatus xmlns="DAV:">
              <response><href>http://host:8080/files/d.txt</href>
                <propstat><prop><resourcetype/></prop><status>HTTP/1.1 200 OK</status></propstat>
              </response>
            </multistatus>"""
        assertEquals("/d.txt", MultiStatus.parse(absolute, "/files").single().path)
    }

    @Test
    fun readsAWeakEtag() {
        val weak = """<multistatus xmlns="DAV:">
              <response><href>/files/e.txt</href>
                <propstat><prop><getetag>W/"abc"</getetag></prop><status>HTTP/1.1 200 OK</status></propstat>
              </response>
            </multistatus>"""
        assertEquals("abc", MultiStatus.parse(weak, "/files").single().etag)
    }

    @Test
    fun reportsRubbishAsMalformedRatherThanThrowingSomethingElse() {
        val broken = "<multistatus xmlns=\"DAV:\"><response><href>/files/f"
        val thrown = runCatching { MultiStatus.parse(broken, "/files") }.exceptionOrNull()
        assertTrue(thrown is DavError.Malformed, "was $thrown")
    }

    @Test
    fun aCollectionIsTheSamePathWhicheverFormTheServerSendsItIn() {
        // Most servers end a collection's href with a slash -- Apache, sabre/dav,
        // Nextcloud, and RFC 4918's own examples -- and ours did not until it
        // changed libraries. A path is a key here, so both have to arrive alike.
        fun listing(href: String) = MultiStatus.parse(
            """<multistatus xmlns="DAV:"><response><href>$href</href><propstat><prop>""" +
                "<resourcetype><collection/></resourcetype></prop>" +
                "<status>HTTP/1.1 200 OK</status></propstat></response></multistatus>",
            "/files",
        ).single()

        assertEquals("/Photos", listing("/files/Photos/").path)
        assertEquals("/Photos", listing("/files/Photos").path)
        assertTrue(listing("/files/Photos/").isDirectory)
    }

    @Test
    fun theRootKeepsItsOnlySlash() {
        // The one path that is nothing but a trailing slash, and trimming it to
        // the empty string would make the top of the tree unaddressable.
        val root = MultiStatus.parse(
            """<multistatus xmlns="DAV:"><response><href>/files/</href><propstat><prop>""" +
                "<resourcetype><collection/></resourcetype></prop>" +
                "<status>HTTP/1.1 200 OK</status></propstat></response></multistatus>",
            "/files",
        ).single()
        assertEquals("/", root.path)
    }

    @Test
    fun theRequestAsksForWhatTheParserReadsAndNothingElse() {
        // The pairing that makes a named request safe: every property the parser
        // has a branch for is named in the body, so a fifth one added below
        // cannot end up asked of nobody. And `allprop` is gone -- against the
        // current server it is 6.70 MB and 1.43 s for ten thousand entries,
        // against 4.11 MB and 0.18 s for these five.
        val body = MultiStatus.propfindBody()
        for (name in listOf("resourcetype", "getcontentlength", "getcontenttype", "getetag", "getlastmodified")) {
            assertTrue("<$name/>" in body, "the parser reads $name and the request does not ask for it")
        }
        assertTrue("allprop" !in body)

        // And what comes back is still read the same way, whoever asked.
        assertEquals(4, MultiStatus.parse(realListing, "/files/Photos").size)
    }

    @Test
    fun durationIsAskedForWithTakenAndReadWhereItComes() {
        assertTrue("duration" !in MultiStatus.propfindBody())
        assertTrue("<duration xmlns=\"https://github.com/C0piIot/stratus\"/>" in MultiStatus.propfindBody(taken = true))

        val listing = """<?xml version="1.0" encoding="UTF-8"?>
<D:multistatus xmlns:D="DAV:"><D:response><D:href>/videos/2024/06/a.mp4</D:href><D:propstat><D:prop><duration xmlns="https://github.com/C0piIot/stratus">2840</duration></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response><D:response><D:href>/videos/2024/06/b.mp4</D:href><D:propstat><D:prop><duration xmlns="https://github.com/C0piIot/stratus"/></D:prop><D:status>HTTP/1.1 404 Not Found</D:status></D:propstat></D:response></D:multistatus>"""
        assertEquals(listOf(2840L, null), MultiStatus.parse(listing, "").map { it.durationMs })
    }

    @Test
    fun takenIsAskedForOnlyWhereItIsWantedAndReadWhereItComes() {
        assertTrue("taken" !in MultiStatus.propfindBody())
        assertTrue("<taken xmlns=\"https://github.com/C0piIot/stratus\"/>" in MultiStatus.propfindBody(taken = true))

        val listing = """<?xml version="1.0" encoding="UTF-8"?>
<D:multistatus xmlns:D="DAV:"><D:response><D:href>/photos/2024/06/a.jpg</D:href><D:propstat><D:prop><taken xmlns="https://github.com/C0piIot/stratus">2024-06-15T18:30:05</taken></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response><D:response><D:href>/photos/2024/06/b.png</D:href><D:propstat><D:prop><taken xmlns="https://github.com/C0piIot/stratus"/></D:prop><D:status>HTTP/1.1 404 Not Found</D:status></D:propstat></D:response></D:multistatus>"""
        assertEquals(listOf("2024-06-15T18:30:05", null), MultiStatus.parse(listing, "").map { it.taken })
    }

    /**
     * A file in a generated collection, as stratus-backend writes one
     * (stratus-backend#431): the property in its own namespace, the href in
     * DAV's, escaped like any other href.
     */
    @Test
    fun readsWhereAGeneratedFileReallyIs() {
        val listing = """<?xml version="1.0" encoding="UTF-8"?>
<D:multistatus xmlns:D="DAV:"><D:response><D:href>/photos/2024/06/a%20&amp;%20b.jpg</D:href><D:propstat><D:prop><D:getcontenttype>image/jpeg</D:getcontenttype><source xmlns="https://github.com/C0piIot/stratus"><D:href xmlns:D="DAV:">/files/Camera/a%20&amp;%20b.jpg</D:href></source></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response><D:response><D:href>/files/x.jpg</D:href><D:propstat><D:prop><D:getcontenttype>image/jpeg</D:getcontenttype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat><D:propstat><D:prop><source xmlns="https://github.com/C0piIot/stratus"/></D:prop><D:status>HTTP/1.1 404 Not Found</D:status></D:propstat></D:response></D:multistatus>"""

        val (generated, plain) = MultiStatus.parse(listing, "")
        assertEquals("/photos/2024/06/a & b.jpg", generated.path)
        assertEquals("/files/Camera/a & b.jpg", generated.source)
        assertNull(plain.source)
    }

    @Test
    fun asksForIt() {
        assertTrue(MultiStatus.propfindBody().contains("<source xmlns=\"https://github.com/C0piIot/stratus\"/>"))
    }

    /**
     * The indexer's half (stratus-backend#502): what the file carries in a
     * 200 block and what it does not in a 404 one, which is not a value.
     */
    @Test
    fun readsWhatTheIndexerRead() {
        val info = MultiStatus.parseInfo(
            """<?xml version="1.0" encoding="UTF-8"?><D:multistatus xmlns:D="DAV:"><D:response><D:href>/photos/2024/06/IMG_0001.JPG</D:href>""" +
                """<D:propstat><D:prop><taken xmlns="https://github.com/C0piIot/stratus">2024-06-15T18:30:05</taken>""" +
                """<S:width xmlns:S="https://github.com/C0piIot/stratus">4032</S:width><height xmlns="https://github.com/C0piIot/stratus">3024</height>""" +
                """<camera xmlns="https://github.com/C0piIot/stratus">Apple iPhone 15 &amp; Co</camera>""" +
                """<location xmlns="https://github.com/C0piIot/stratus">41.38506 2.17340</location>""" +
                """<place xmlns="https://github.com/C0piIot/stratus">Barcelona, Spain</place></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>""" +
                """<D:propstat><D:prop><duration xmlns="https://github.com/C0piIot/stratus"/></D:prop><D:status>HTTP/1.1 404 Not Found</D:status></D:propstat>""" +
                """</D:response></D:multistatus>""",
        )
        assertEquals(
            MediaInfo(
                taken = "2024-06-15T18:30:05", width = 4032, height = 3024, camera = "Apple iPhone 15 & Co",
                latitude = 41.38506, longitude = 2.1734, place = "Barcelona, Spain",
            ),
            info,
        )
    }

    @Test
    fun anyOtherServerKnowsNothing() {
        val info = MultiStatus.parseInfo(
            """<multistatus xmlns="DAV:"><response><href>/a.jpg</href><propstat><prop>""" +
                """<taken xmlns="https://github.com/C0piIot/stratus"/><location xmlns="https://github.com/C0piIot/stratus"/>""" +
                """</prop><status>HTTP/1.1 404 Not Found</status></propstat></response></multistatus>""",
        )
        assertEquals(MediaInfo(), info)
    }

    @Test
    fun aDeletionSaysWhereItWasTakenFrom() {
        // stratus-backend#602, and nothing on a server that answers 404 for it.
        val xml = """<D:multistatus xmlns:D="DAV:"><D:response><D:href>/trash/my%20album/</D:href><D:propstat><D:prop>""" +
            """<D:resourcetype><D:collection/></D:resourcetype><deleted-from xmlns="https://github.com/C0piIot/stratus">""" +
            """<D:href xmlns:D="DAV:">/files/my%20album</D:href></deleted-from></D:prop><D:status>HTTP/1.1 200 OK</D:status>""" +
            """</D:propstat></D:response><D:response><D:href>/files/x.jpg</D:href><D:propstat><D:prop><D:resourcetype/>""" +
            """</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat><D:propstat><D:prop>""" +
            """<deleted-from xmlns="https://github.com/C0piIot/stratus"/></D:prop><D:status>HTTP/1.1 404 Not Found</D:status>""" +
            """</D:propstat></D:response></D:multistatus>"""
        val (deletion, plain) = MultiStatus.parse(xml, "")
        assertEquals("/files/my album", deletion.deletedFrom)
        assertNull(plain.deletedFrom)
    }
}
