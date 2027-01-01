package dev.stratus.core.files

import dev.stratus.core.dav.DavClient
import dev.stratus.core.dav.DavResource
import dev.stratus.core.net.Credentials
import dev.stratus.core.share.LinkSharing
import dev.stratus.core.share.LinkSupport
import dev.stratus.core.share.ShareLife
import dev.stratus.core.share.ShareKey
import dev.stratus.core.share.ShareLinks
import dev.stratus.core.share.Sharing
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.Sink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class RecordingHandoff : FileHandoff {
    val opened = mutableListOf<String>()
    val saved = mutableListOf<String>()
    val sent = mutableListOf<String>()
    val links = mutableListOf<String?>()
    /** Set, an open waits here before it is done: a download that is still going. */
    var hold: CompletableDeferred<Unit>? = null
    override suspend fun open(name: String, contentType: String?, body: suspend (Sink) -> Unit) {
        hold?.await()
        opened += name
    }
    /** Set, a save reads the file as a real one does, so a refusal is the save's to meet. */
    var reads = false
    val several = mutableListOf<List<String>>()
    override suspend fun save(name: String, contentType: String?, body: suspend (Sink) -> Unit) {
        if (reads) body(Buffer())
        saved += name
    }
    override suspend fun sendSeveral(files: List<Outgoing>) {
        several += files.map { it.name }
    }
    override suspend fun send(name: String, contentType: String?, body: suspend (Sink) -> Unit, link: suspend () -> String?) {
        sent += name
        links += link()
    }
}

private class RecordingSheet : LinkSharing {
    // A flow rather than a field for the same reason `settled` exists: the mock
    // engine answers off the test dispatcher, so there is nothing to advance --
    // only something to wait for.
    val links = MutableStateFlow<String?>(null)
    var label: String? = null
    override suspend fun offer(link: String, name: String) {
        label = name
        links.value = link
    }
}

class BrowserControllerTest {

    private val seen = mutableListOf<HttpRequestData>()
    private val handoff = RecordingHandoff()

    private fun listing(vararg entries: Pair<String, Boolean>) = buildString {
        append("""<multistatus xmlns="DAV:">""")
        for ((href, directory) in entries) {
            append("<response><href>$href</href><propstat><prop><resourcetype>")
            if (directory) append("<collection/>")
            append("</resourcetype></prop><status>HTTP/1.1 200 OK</status></propstat></response>")
        }
        append("</multistatus>")
    }

    private val sheet = RecordingSheet()
    private val asked = mutableListOf<HttpRequestData>()

    /** The server the link itself is offered to, which is a separate question. */
    private fun support(status: HttpStatusCode = HttpStatusCode.OK) = LinkSupport(
        HttpClient(MockEngine { request -> asked += request; respond("", status) }),
    )

    private fun controller(
        scope: TestScope,
        links: LinkSupport = support(),
        server: String? = null,
        base: String = "http://host/",
        floor: String = "/",
        timeline: Boolean = false,
        trash: Boolean = false,
        answer: (HttpRequestData) -> Pair<HttpStatusCode, String>,
    ): BrowserController {
        val engine = MockEngine { request ->
            seen += request
            val (status, body) = answer(request)
            respond(body, status, if (server == null) headersOf() else headersOf(HttpHeaders.Server, server))
        }
        return BrowserController(
            // The origin, as sign-in settles on it: the browser walks the
            // whole namespace and an entry's path carries the collection it
            // is in, which is what a share link is built from.
            DavClient(HttpClient(engine), base),
            handoff,
            scope,
            Sharing(
                ShareLinks("http://host/", "edu", ShareKey.of(ByteArray(32) { 1 })),
                sheet,
                links,
            ) { 1_700_000_000 },
            floor,
            timeline,
            trash = trash,
        )
    }

    // Waiting on the state rather than on the scheduler: the mock engine hops off
    // the test dispatcher, so advanceUntilIdle can return with the request still
    // in flight -- which shows up as an empty listing in a test that looks right.
    private suspend fun BrowserController.settled(): BrowserState = state.first { !it.busy && it.transfers == 0 }

    private fun listingOf(vararg entries: Pair<String, Boolean>) =
        { _: HttpRequestData -> HttpStatusCode.MultiStatus to listing(*entries) }

    @Test
    fun putsFoldersFirstAndThenSortsByNameIgnoringCase() = runTest {
        val browser = controller(
            this,
            answer = listingOf("/files/zebra.txt" to false, "/files/Apple.txt" to false, "/files/photos" to true),
        )
        browser.start()
        browser.settled()
        assertEquals(listOf("photos", "Apple.txt", "zebra.txt"), browser.state.value.entries.map { it.name })
    }

    private fun sized(vararg files: Triple<String, Long, String>) = buildString {
        append("""<multistatus xmlns="DAV:">""")
        append("<response><href>/files/zoo</href><propstat><prop><resourcetype><collection/></resourcetype></prop>")
        append("<status>HTTP/1.1 200 OK</status></propstat></response>")
        append("<response><href>/files/ark</href><propstat><prop><resourcetype><collection/></resourcetype></prop>")
        append("<status>HTTP/1.1 200 OK</status></propstat></response>")
        for ((name, size, modified) in files) {
            append("<response><href>/files/$name</href><propstat><prop><resourcetype/>")
            append("<getcontentlength>$size</getcontentlength><getlastmodified>$modified</getlastmodified>")
            append("</prop><status>HTTP/1.1 200 OK</status></propstat></response>")
        }
        append("</multistatus>")
    }

    private val threeFiles = sized(
        Triple("b.txt", 300L, "Mon, 02 Nov 2026 10:00:00 GMT"),
        Triple("a.txt", 100L, "Tue, 03 Nov 2026 10:00:00 GMT"),
        Triple("c.txt", 200L, "Sun, 01 Nov 2026 10:00:00 GMT"),
    )

    private suspend fun BrowserController.names(wanted: (BrowserState) -> Boolean = { true }) =
        state.first { !it.busy && wanted(it) }.entries.map { it.name }

    @Test
    fun aFolderIsOrderedBySizeOrDateOrNameWithItsFoldersFirst() = runTest {
        val browser = controller(this) { HttpStatusCode.MultiStatus to threeFiles }
        browser.start()
        assertEquals(listOf("ark", "zoo", "a.txt", "b.txt", "c.txt"), browser.names())

        // The largest and the newest first, which is what sorting by either is for.
        browser.sortBy(SortBy.Size)
        assertEquals(listOf("ark", "zoo", "b.txt", "c.txt", "a.txt"), browser.names { it.entries[2].name == "b.txt" })
        browser.sortBy(SortBy.Size)
        assertEquals(listOf("ark", "zoo", "a.txt", "c.txt", "b.txt"), browser.names { it.entries[2].name == "a.txt" && it.order.by == SortBy.Size })
        browser.sortBy(SortBy.Date)
        assertEquals(listOf("ark", "zoo", "a.txt", "b.txt", "c.txt"), browser.names { it.order.by == SortBy.Date && it.entries[3].name == "b.txt" })
        browser.sortBy(SortBy.Name)
        browser.sortBy(SortBy.Name)
        assertEquals(listOf("zoo", "ark", "c.txt", "b.txt", "a.txt"), browser.names { it.entries[0].name == "zoo" })
        assertEquals(1, seen.count { it.method.value == "PROPFIND" })
    }

    @Test
    fun theOrderStaysAsSomebodyWalksAndAFilterDoesNot() = runTest {
        val browser = controller(this) { HttpStatusCode.MultiStatus to threeFiles }
        browser.start()
        browser.settled()

        browser.sortBy(SortBy.Size)
        browser.filter("B")
        assertEquals(listOf("b.txt"), browser.names { it.entries.size == 1 })

        browser.enter(DavResource("/files/other", isDirectory = true))
        val inside = browser.state.first { !it.busy && it.path == "/files/other" }
        assertEquals("", inside.filter)
        assertEquals(ListingOrder(SortBy.Size, descending = true), inside.order)
        assertEquals(listOf("ark", "zoo", "b.txt", "c.txt", "a.txt"), inside.entries.map { it.name })

        // Pulling to refresh is the same folder, and keeps what it was narrowed to.
        browser.filter("c")
        browser.names { it.entries.size == 1 }
        browser.refresh()
        assertEquals(listOf("c.txt"), browser.names())
    }

    /** A tree with a folder in it, answering 412 to a move or a copy onto [taken]. */
    private fun tree(scope: TestScope, taken: String? = null) = controller(scope, floor = "/files/") { request ->
        when (request.method.value) {
            "PROPFIND" -> HttpStatusCode.MultiStatus to when (request.url.encodedPath.trimEnd('/')) {
                "/files/album" -> listing("/files/album/inner" to true, "/files/album/old.txt" to false)
                else -> listing("/files/album" to true, "/files/a.txt" to false, "/files/b.txt" to false)
            }
            "MOVE", "COPY" ->
                if (request.headers[HttpHeaders.Destination] == taken) HttpStatusCode.PreconditionFailed to "" else HttpStatusCode.Created to ""
            else -> HttpStatusCode.Created to ""
        }
    }

    private fun wrote() = seen.filter { it.method.value in setOf("MKCOL", "MOVE", "COPY") }
        .map { listOfNotNull(it.method.value, it.url.encodedPath, it.headers[HttpHeaders.Destination]).joinToString(" ") }

    @Test
    fun aFolderIsMadeWhereSomebodyIs() = runTest {
        val browser = tree(this)
        browser.start()
        browser.enter(browser.settled().entries.first())
        browser.state.first { !it.busy && it.path == "/files/album" }

        // Asked for first, like everything that changes something.
        browser.confirmNewFolder("never")
        browser.ask(Confirmation.NewFolder)
        browser.confirmNewFolder("a/b")
        browser.confirmNewFolder(" holiday ")
        browser.settled()

        assertEquals(listOf("MKCOL /files/album/holiday"), wrote())
        assertNull(browser.state.value.pending)
        // What a list kept elsewhere, the search's, asks again by.
        assertEquals(1, browser.state.value.changes)
    }

    @Test
    fun whereToIsAFolderWalkedToAndNotTheOneBeingMoved() = runTest {
        val browser = tree(this)
        browser.start()
        val (album, a) = browser.settled().entries
        suspend fun place() = browser.state.first { (it.pending as? Confirmation.Place)?.looking == false }.pending as Confirmation.Place

        browser.askWhereTo(listOf(a), copy = false)
        val here = place()
        assertEquals("/files/", here.into)
        assertEquals(listOf("album"), here.folders.map { it.name })
        // It is already here, so there is nothing to do yet.
        assertTrue(!here.possible)

        browser.lookInto(album)
        val inside = browser.state.first { (it.pending as? Confirmation.Place)?.let { p -> !p.looking && p.into == "/files/album/" } == true }
            .pending as Confirmation.Place
        assertEquals(listOf("inner"), inside.folders.map { it.name })
        assertTrue(inside.possible)

        browser.lookInto(null)
        assertEquals("/files/", place().into)
        browser.dismiss()

        // A folder is not somewhere to walk while it is the thing being moved.
        browser.askWhereTo(listOf(album), copy = false)
        assertEquals(emptyList(), place().folders)
        browser.dismiss()
        browser.askWhereTo(listOf(album), copy = true)
        assertEquals(listOf("album"), place().folders.map { it.name })
    }

    @Test
    fun whatIsTickedIsMovedToTheFolderChosenAndATakenNameLandsBesideIt() = runTest {
        val browser = tree(this, taken = "http://host/files/album/b.txt")
        browser.start()
        val (album, a, b) = browser.settled().entries
        browser.toggle(a)
        browser.toggle(b)

        browser.askWhereToForSelected(copy = false)
        browser.state.first { (it.pending as? Confirmation.Place)?.looking == false }
        browser.lookInto(album)
        browser.state.first { (it.pending as? Confirmation.Place)?.possible == true }
        browser.confirmPlace()
        val state = browser.settled()

        assertEquals(
            listOf(
                "MOVE /files/a.txt http://host/files/album/a.txt",
                "MOVE /files/b.txt http://host/files/album/b.txt",
                "MOVE /files/b.txt http://host/files/album/b%20%282%29.txt",
            ),
            wrote(),
        )
        assertNull(state.failure)
        assertTrue(state.selected.isEmpty())
        assertTrue(seen.filter { it.method.value == "MOVE" }.all { it.headers[HttpHeaders.Overwrite] == "F" })
    }

    @Test
    fun aCopyBesideItselfIsTheSecondOfThatName() = runTest {
        val browser = tree(this, taken = "http://host/files/a.txt")
        browser.start()
        val a = browser.settled().entries[1]

        browser.askWhereTo(listOf(a), copy = true)
        browser.state.first { (it.pending as? Confirmation.Place)?.possible == true }
        browser.confirmPlace()
        browser.settled()

        assertEquals(listOf("COPY /files/a.txt http://host/files/a.txt", "COPY /files/a.txt http://host/files/a%20%282%29.txt"), wrote())
    }

    @Test
    fun nothingIsMovedOrMadeInACollectionTheServerGenerates() = runTest {
        assertTrue(controller(this, answer = listingOf()).writes)
        assertTrue(controller(this, floor = "/files/", answer = listingOf()).writes)
        assertTrue(!controller(this, floor = "/music/", answer = listingOf()).writes)
        assertTrue(!controller(this, floor = "/photos/", timeline = true, answer = listingOf()).writes)
        assertTrue(!controller(this, floor = "/trash/", trash = true, answer = listingOf()).writes)
    }

    @Test
    fun aStratusOpensOnItsFiles() = runTest {
        val browser = controller(this, server = "Stratus/1.2.3", answer = listingOf("/files/photos" to true))
        browser.start()
        val state = browser.settled()
        assertEquals("/files/", state.path)
        assertEquals("/files/", seen.last().url.encodedPath)
    }

    @Test
    fun aStratusPointedBelowItsOriginOpensWhereItWasPointed() = runTest {
        val browser = controller(
            this,
            server = "Stratus/1.2.3",
            base = "http://host/files/music/",
            answer = listingOf("/files/music/album" to true),
        )
        browser.start()
        assertEquals("/", browser.settled().path)
        assertEquals("/files/music/", seen.last().url.encodedPath)
    }

    @Test
    fun aStratusBehindAProxyIsKnownByItsOwnHeader() = runTest {
        val engine = MockEngine { request ->
            seen += request
            respond(listing("/files/photos" to true), HttpStatusCode.MultiStatus, headersOf(
                HttpHeaders.Server to listOf("Fly/366e4bf88"),
                "Stratus-Version" to listOf("1.2.3"),
            ))
        }
        val browser = BrowserController(DavClient(HttpClient(engine), "http://host/"), handoff, this)
        browser.start()
        assertEquals("/files/", browser.settled().path)
    }

    /** A Stratus's `photos/`: two years, an empty month, and three photographs. */
    private val photos = mapOf(
        "/photos/" to listing("/photos/2025" to true, "/photos/2026" to true),
        "/photos/2026/" to listing("/photos/2026/10" to true, "/photos/2026/11" to true),
        "/photos/2026/11/" to listing("/photos/2026/11/2026-11-01_a.jpg" to false, "/photos/2026/11/2026-11-09_b.jpg" to false),
        "/photos/2026/10/" to listing(),
        "/photos/2025/" to listing("/photos/2025/03" to true),
        "/photos/2025/03/" to listing("/photos/2025/03/c.jpg" to false),
    )

    private fun timeline(scope: TestScope, failing: Set<String> = emptySet()) =
        controller(scope, floor = "/photos/", timeline = true) { request ->
            val path = request.url.encodedPath
            if (path in failing) HttpStatusCode.InternalServerError to "" else HttpStatusCode.MultiStatus to photos.getValue(path)
        }

    @Test
    fun aTimelineOpensOnItsNewestMonthNewestFirst() = runTest {
        val browser = timeline(this)
        browser.start()
        val state = browser.settled()
        assertEquals(listOf("/photos/2026/11"), state.months.map { it.path })
        assertEquals(2026 to 11, state.months.single().year to state.months.single().month)
        assertEquals(listOf("2026-11-09_b.jpg", "2026-11-01_a.jpg"), state.entries.map { it.name })
        assertTrue(state.more)
        assertEquals("/photos/", state.path)
    }

    @Test
    fun aTimelineJumpsToAYearWithoutWalkingTheOnesAfterIt() = runTest {
        val browser = timeline(this)
        browser.start()
        assertEquals(listOf(2026, 2025), browser.settled().years)
        seen.clear()

        browser.jumpTo(2025)
        val state = browser.settled()
        assertEquals(2025, state.from)
        assertEquals(listOf("/photos/2025/03"), state.months.map { it.path })
        assertTrue(!state.more)
        assertTrue(seen.none { it.url.encodedPath.startsWith("/photos/2026") })

        // Pulling to refresh stays where somebody jumped to.
        browser.refresh()
        assertEquals(listOf("/photos/2025/03"), browser.settled().months.map { it.path })

        // The newest year is the way back to the top, and a year with nothing is not a place.
        browser.jumpTo(1999)
        browser.jumpTo(2026)
        val back = browser.settled()
        assertNull(back.from)
        assertEquals(listOf("/photos/2026/11"), back.months.map { it.path })
        assertTrue(back.more)
    }

    @Test
    fun aTimelineScrollsIntoOlderMonthsAndPastEmptyOnes() = runTest {
        val browser = timeline(this)
        browser.start()
        browser.settled()

        browser.loadMore()
        val state = browser.settled()
        assertEquals(listOf("/photos/2026/11", "/photos/2025/03"), state.months.map { it.path })
        assertEquals(listOf("2026-11-09_b.jpg", "2026-11-01_a.jpg", "c.jpg"), state.entries.map { it.name })
        assertTrue(!state.more)

        // At the oldest, asking for more asks the server nothing.
        val asked = seen.size
        browser.loadMore()
        assertEquals(asked, seen.size)
        // And the viewer swipes across months, not within one.
        browser.view(state.entries.first())
        assertEquals(3, browser.state.value.viewing?.among?.size)
    }

    @Test
    fun aRefreshWhileAMonthIsLoadingListsNoMonthTwice() = runTest {
        val browser = timeline(this)
        browser.start()
        browser.settled()

        browser.loadMore()
        browser.refresh()
        browser.settled()
        browser.loadMore()
        assertEquals(listOf("/photos/2026/11", "/photos/2025/03"), browser.settled().months.map { it.path })
    }

    @Test
    fun aMonthThatFailsKeepsWhatIsLoadedAndIsNextAgain() = runTest {
        val failing = mutableSetOf("/photos/2025/03/")
        val browser = timeline(this, failing)
        browser.start()
        browser.settled()

        browser.loadMore()
        val failed = browser.settled()
        assertTrue(failed.failure is BrowserFailure.Listing)
        assertEquals(listOf("/photos/2026/11"), failed.months.map { it.path })
        assertTrue(failed.more)

        failing.clear()
        browser.loadMore()
        assertEquals(listOf("/photos/2026/11", "/photos/2025/03"), browser.settled().months.map { it.path })
    }

    @Test
    fun aDeleteInTheTimelineListsOnlyItsMonthAgain() = runTest {
        // stratus-app#237: it was the floor, the years and every month loaded.
        val gone = mutableSetOf<String>()
        val browser = controller(this, floor = "/photos/", timeline = true) { request ->
            val path = request.url.encodedPath
            when {
                request.method.value == "DELETE" -> { gone += path; HttpStatusCode.NoContent to "" }
                path == "/photos/2025/03/" && "/photos/2025/03/c.jpg" in gone -> HttpStatusCode.MultiStatus to listing()
                else -> HttpStatusCode.MultiStatus to photos.getValue(path)
            }
        }
        browser.start()
        browser.settled()
        browser.loadMore()
        val before = browser.settled()
        assertEquals(listOf("/photos/2026/11", "/photos/2025/03"), before.months.map { it.path })

        seen.clear()
        browser.ask(Confirmation.Delete(before.entries.single { it.name == "c.jpg" }))
        browser.confirmDelete()
        val after = browser.settled()

        assertEquals(listOf("DELETE /photos/2025/03/c.jpg", "PROPFIND /photos/2025/03/"), seen.map { "${it.method.value} ${it.url.encodedPath}" })
        // Its month was left empty, so it is gone; the other is untouched.
        assertEquals(listOf("/photos/2026/11"), after.months.map { it.path })
        assertEquals(listOf("2026-11-09_b.jpg", "2026-11-01_a.jpg"), after.entries.map { it.name })
    }

    @Test
    fun aRefreshedTimelineKeepsAsManyMonthsAsWereLoaded() = runTest {
        val browser = timeline(this)
        browser.start()
        browser.settled()
        browser.loadMore()
        browser.settled()

        browser.refresh()
        assertEquals(listOf("/photos/2026/11", "/photos/2025/03"), browser.settled().months.map { it.path })
    }

    @Test
    fun aSectionOpensOnItsFloorAndCannotClimbOutOfIt() = runTest {
        val browser = controller(
            this,
            server = "Stratus/1.2.3",
            floor = "/music/",
            answer = listingOf("/music/Autechre" to true),
        )
        browser.start()
        assertEquals("/music/", browser.settled().path)
        // Not asked who the server is: a section only exists once that is known.
        assertEquals(listOf("PROPFIND"), seen.map { it.method.value })

        browser.enter(browser.state.value.entries.single())
        browser.settled()
        assertTrue(browser.goUp())
        assertEquals("/music/", browser.settled().path)
        assertTrue(!browser.goUp())
    }

    @Test
    fun anyOtherServerOpensOnItsRoot() = runTest {
        val browser = controller(this, server = "Apache/2.4", answer = listingOf("/photos" to true))
        browser.start()
        assertEquals("/", browser.settled().path)
    }

    @Test
    fun goingBackDrawsWhatWasThereAtOnceAndAsksAgainBehindIt() = runTest {
        // stratus-app#319: the folder just left stayed on screen under the
        // parent's name until the whole listing had come back.
        val browser = controller(this, floor = "/files/") { request ->
            HttpStatusCode.MultiStatus to if (request.url.encodedPath.startsWith("/files/photos")) {
                listing("/files/photos/b.jpg" to false)
            } else {
                listing("/files/photos" to true, "/files/a.txt" to false)
            }
        }
        browser.start()
        val home = browser.settled().entries
        browser.enter(home.first())
        browser.settled()
        val asked = seen.size

        assertTrue(browser.goUp())
        assertEquals(home, browser.state.value.entries)
        assertTrue(browser.state.value.busy)
        assertEquals(home, browser.settled().entries)
        assertEquals(asked + 1, seen.size)
    }

    @Test
    fun walksIntoAFolderAndBackOutOfIt() = runTest {
        val browser = controller(this, answer = listingOf("/files/photos" to true))
        browser.start()
        browser.settled()

        browser.enter(browser.state.value.entries.single())
        browser.settled()
        assertEquals("/files/photos", browser.state.value.path)

        // Two levels back out, because the tree is one level down from the
        // origin now: the collection, and then the listing of collections.
        assertTrue(browser.goUp())
        browser.settled()
        assertEquals("/files/", browser.state.value.path)

        assertTrue(browser.goUp())
        browser.settled()
        assertEquals("/", browser.state.value.path)
        // And the root is the end of the line, which is what the back button asks.
        assertTrue(!browser.goUp())
    }

    @Test
    fun deletingAsksFirst() = runTest {
        // There is no trash anywhere in Stratus, so the question is the only
        // chance somebody has to have not meant it.
        val browser = controller(this) { request ->
            if (request.method.value == "DELETE") HttpStatusCode.NoContent to ""
            else HttpStatusCode.MultiStatus to listing("/files/a.txt" to false)
        }
        browser.start()
        browser.settled()
        val target = browser.state.value.entries.single()

        // Nothing happens until it is confirmed.
        browser.ask(Confirmation.Delete(target))
        browser.settled()
        assertTrue(seen.none { it.method.value == "DELETE" })

        browser.confirmDelete()
        browser.settled()
        assertTrue(seen.any { it.method.value == "DELETE" })
        assertNull(browser.state.value.pending)
    }

    @Test
    fun severalAreDeletedOneRequestEach() = runTest {
        val browser = controller(this) { request ->
            if (request.method.value == "DELETE") HttpStatusCode.NoContent to ""
            else HttpStatusCode.MultiStatus to listing("/files/a.jpg" to false, "/files/b.jpg" to false, "/files/c.jpg" to false)
        }
        browser.start()
        browser.settled()
        val (a, _, c) = browser.state.value.entries
        browser.toggle(a)
        browser.toggle(c)

        browser.askToDeleteSelected()
        assertEquals(Confirmation.DeleteSeveral(listOf(a, c)), browser.state.value.pending)
        browser.confirmDeleteSeveral()
        val state = browser.settled()

        val deleted = seen.filter { it.method.value == "DELETE" }.map { it.url.encodedPath }
        assertEquals(listOf("/files/a.jpg", "/files/c.jpg"), deleted)
        assertTrue(state.selected.isEmpty())
        assertNull(state.failure)
    }

    @Test
    fun oneTheServerRefusesDoesNotStopTheRest() = runTest {
        val browser = controller(this) { request ->
            when {
                request.method.value != "DELETE" ->
                    HttpStatusCode.MultiStatus to listing("/files/a.jpg" to false, "/files/b.jpg" to false)
                request.url.encodedPath.endsWith("a.jpg") -> HttpStatusCode.Forbidden to ""
                else -> HttpStatusCode.NoContent to ""
            }
        }
        browser.start()
        browser.settled()
        browser.state.value.entries.forEach(browser::toggle)

        browser.askToDeleteSelected()
        browser.confirmDeleteSeveral()
        val state = browser.settled()

        assertEquals(2, seen.count { it.method.value == "DELETE" })
        assertTrue(state.failure is BrowserFailure.Operation, "was ${state.failure}")
    }

    @Test
    fun backUnticksBeforeLeavingTheFolder() = runTest {
        val browser = controller(this, answer = listingOf("/files/photos" to true, "/files/photos/a.jpg" to false))
        browser.start()
        browser.settled()
        browser.enter(browser.state.value.entries.first { it.isDirectory })
        browser.settled()
        browser.toggle(browser.state.value.entries.first { it.name == "a.jpg" })

        assertTrue(browser.goUp())
        assertTrue(browser.state.value.selected.isEmpty())
        assertEquals("/files/photos", browser.state.value.path)

        browser.toggle(browser.state.value.entries.first { it.name == "a.jpg" })
        browser.toggle(browser.state.value.entries.first { it.name == "a.jpg" })
        assertTrue(browser.state.value.selected.isEmpty())
    }

    @Test
    fun dismissingAConfirmationDoesNothingAtAll() = runTest {
        val browser = controller(this, answer = listingOf("/files/a.txt" to false))
        browser.start()
        browser.settled()

        browser.ask(Confirmation.Delete(browser.state.value.entries.single()))
        browser.dismiss()
        browser.confirmDelete()
        browser.settled()
        assertTrue(seen.none { it.method.value == "DELETE" })
    }

    /** The trash as a Stratus lists it: a deletion that says where it was taken from (stratus-backend#602). */
    private val deletion = """<multistatus xmlns="DAV:"><response><href>/trash/holiday/</href><propstat><prop>""" +
        """<resourcetype><collection/></resourcetype><deleted-from xmlns="https://github.com/C0piIot/stratus">""" +
        """<href xmlns="DAV:">/files/Photos/holiday</href></deleted-from></prop><status>HTTP/1.1 200 OK</status></propstat></response>""" +
        """<response><href>/trash/notes.txt</href><propstat><prop><resourcetype/></prop>""" +
        """<status>HTTP/1.1 200 OK</status></propstat></response></multistatus>"""

    @Test
    fun aDeletionIsRestoredWhereItWasTakenFromOrBesideIt() = runTest {
        // stratus-app#179: the server never replaces on a MOVE out of the
        // trash, so a taken name is asked for again as the web would land it.
        val browser = controller(this, floor = "/trash/", trash = true) { request ->
            when {
                request.method.value != "MOVE" -> HttpStatusCode.MultiStatus to deletion
                request.headers["Destination"]!!.endsWith("/holiday") -> HttpStatusCode.PreconditionFailed to ""
                else -> HttpStatusCode.Created to ""
            }
        }
        browser.start()
        val holiday = browser.settled().entries.first { it.name == "holiday" }
        assertEquals("/files/Photos/holiday", holiday.deletedFrom)

        browser.restore(holiday)
        val state = browser.settled()

        val moves = seen.filter { it.method.value == "MOVE" }
        assertEquals(
            listOf("http://host/files/Photos/holiday", "http://host/files/Photos/holiday%20%282%29"),
            moves.map { it.headers["Destination"] },
        )
        assertTrue(moves.all { it.url.encodedPath == "/trash/holiday" && it.headers["Overwrite"] == "F" })
        assertEquals("/files/Photos/holiday (2)", state.restored)
        assertNull(state.failure)
    }

    @Test
    fun whatIsNotADeletionIsNotRestored() = runTest {
        // Inside a deletion, or on a server that does not say: nothing to move.
        val browser = controller(this, floor = "/trash/", trash = true) { HttpStatusCode.MultiStatus to deletion }
        browser.start()
        browser.restore(browser.settled().entries.first { it.name == "notes.txt" })
        browser.settled()
        assertTrue(seen.none { it.method.value == "MOVE" })
    }

    @Test
    fun renamingKeepsTheFileWhereItWas() = runTest {
        val browser = controller(this) { request ->
            if (request.method.value == "MOVE") HttpStatusCode.Created to ""
            else HttpStatusCode.MultiStatus to listing("/files/photos/a.txt" to false)
        }
        browser.start()
        browser.settled()

        browser.ask(Confirmation.Rename(browser.state.value.entries.single()))
        browser.confirmRename("b.txt")
        browser.settled()

        val move = seen.single { it.method.value == "MOVE" }
        assertEquals("http://host/files/photos/b.txt", move.headers["Destination"])
    }

    @Test
    fun refusesARenameThatWouldBeAMove() = runTest {
        // A typed path would otherwise carry the file across the tree quietly.
        val browser = controller(this, answer = listingOf("/files/a.txt" to false))
        browser.start()
        browser.settled()

        browser.ask(Confirmation.Rename(browser.state.value.entries.single()))
        browser.confirmRename("../elsewhere/b.txt")
        browser.settled()
        assertTrue(seen.none { it.method.value == "MOVE" })
    }

    @Test
    fun saysWhyAFolderWithThingsInItWillNotRename() = runTest {
        // The server answers a plain 409 here and the same 409 for a missing
        // parent. Only the app knows it asked to rename a directory.
        val browser = controller(this) { request ->
            if (request.method.value == "MOVE") HttpStatusCode.Conflict to "is a directory and is not empty"
            else HttpStatusCode.MultiStatus to listing("/files/photos" to true)
        }
        browser.start()
        browser.settled()

        browser.ask(Confirmation.Rename(browser.state.value.entries.single()))
        browser.confirmRename("pictures")
        browser.settled()

        assertEquals(
            BrowserFailure.RenameNeedsAnEmptyFolder("photos"),
            browser.state.value.failure,
        )
    }

    @Test
    fun handsAFileToThePlatformForOpeningKeepingAndSending() = runTest {
        val browser = controller(this) { request ->
            if (request.method.value == "GET") HttpStatusCode.OK to "some bytes"
            else HttpStatusCode.MultiStatus to listing("/files/a.txt" to false)
        }
        browser.start()
        browser.settled()
        val file = browser.state.value.entries.single()

        browser.openFile(file)
        browser.settled()
        browser.saveFile(file)
        browser.settled()
        browser.sendFile(file)
        browser.settled()

        assertEquals(listOf("a.txt"), handoff.opened)
        assertEquals(listOf("a.txt"), handoff.saved)
        assertEquals(listOf("a.txt"), handoff.sent)
    }

    @Test
    fun everyFileTickedIsDownloadedAndARefusedOneDoesNotStopTheRest() = runTest {
        handoff.reads = true
        val browser = controller(this) { request ->
            when {
                request.method.value != "GET" -> HttpStatusCode.MultiStatus to
                    listing("/files/a.txt" to false, "/files/b.txt" to false, "/files/c.txt" to false, "/files/dir" to true)
                request.url.encodedPath.endsWith("b.txt") -> HttpStatusCode.NotFound to ""
                else -> HttpStatusCode.OK to "some bytes"
            }
        }
        browser.start()
        browser.settled().entries.forEach(browser::toggle)

        browser.saveSelected()
        val state = browser.settled()

        // The folder has no bytes of its own, and b was gone by then.
        assertEquals(listOf("a.txt", "c.txt"), handoff.saved)
        assertEquals(BrowserFailure.Transfer("b.txt"), state.failure)
        assertTrue(state.selected.isEmpty())
    }

    @Test
    fun severalTickedAreSentTogetherAndOneAloneIsSentAsAFileIs() = runTest {
        val browser = controller(this) { request ->
            if (request.method.value == "GET") HttpStatusCode.OK to "some bytes"
            else HttpStatusCode.MultiStatus to listing("/files/a.txt" to false, "/files/b.txt" to false)
        }
        browser.start()
        val (a, b) = browser.settled().entries

        browser.toggle(a)
        browser.toggle(b)
        browser.sendSelected()
        browser.settled()
        assertEquals(listOf(listOf("a.txt", "b.txt")), handoff.several)

        browser.toggle(a)
        browser.sendSelected()
        browser.settled()
        assertEquals(listOf("a.txt"), handoff.sent)
        assertEquals(1, handoff.several.size)
        assertTrue(browser.state.value.selected.isEmpty())
    }

    @Test
    fun aDownloadOutlivesWalkingAwayAndASecondOne() = runTest {
        val browser = controller(this) { request ->
            if (request.method.value == "GET") HttpStatusCode.OK to "some bytes"
            else HttpStatusCode.MultiStatus to listing("/files/a.txt" to false, "/files/b.txt" to false)
        }
        browser.start()
        val (a, b) = browser.settled().entries
        val hold = CompletableDeferred<Unit>()
        handoff.hold = hold

        browser.openFile(a)
        browser.refresh()
        browser.state.first { !it.busy }
        browser.openFile(b)
        assertEquals(2, browser.state.value.transfers)

        hold.complete(Unit)
        assertEquals(null, browser.settled().failure)
        assertEquals(listOf("a.txt", "b.txt"), handoff.opened.sorted())
    }

    @Test
    fun aFileIsSentWithAWeeksLinkToItBesideIt() = runTest {
        val browser = controller(this) { request ->
            if (request.method.value == "GET") HttpStatusCode.OK to "some bytes"
            else HttpStatusCode.MultiStatus to listing("/files/a.txt" to false)
        }
        browser.start()
        browser.settled()

        browser.sendFile(browser.state.value.entries.single())
        browser.settled()

        val expected = ShareLinks("http://host/", "edu", ShareKey.of(ByteArray(32) { 1 }))
            .link("/files/a.txt", isDirectory = false, life = ShareLife.AWeek, nowEpochSeconds = 1_700_000_000)
        assertEquals(listOf(expected), handoff.links)
    }

    @Test
    fun aFileNoLinkCanBeSignedForIsSentAloneWithoutAskingAnything() = runTest {
        val browser = controller(this) { request ->
            if (request.method.value == "GET") HttpStatusCode.OK to "some bytes"
            else HttpStatusCode.MultiStatus to listing("/playlists/mix.m3u8" to false)
        }
        browser.start()
        browser.settled()

        browser.sendFile(browser.state.value.entries.single())
        browser.settled()

        assertEquals(listOf("mix.m3u8"), handoff.sent)
        assertEquals(listOf<String?>(null), handoff.links)
        assertEquals(emptyList(), asked)
    }

    @Test
    fun aServerThatDoesNotDoLinksGetsTheFileAlone() = runTest {
        val browser = controller(this, links = support(HttpStatusCode.SeeOther)) { request ->
            if (request.method.value == "GET") HttpStatusCode.OK to "some bytes"
            else HttpStatusCode.MultiStatus to listing("/files/a.txt" to false)
        }
        browser.start()
        browser.settled()

        browser.sendFile(browser.state.value.entries.single())
        browser.settled()

        assertEquals(listOf("a.txt"), handoff.sent)
        assertEquals(listOf<String?>(null), handoff.links)
        assertNull(browser.state.value.failure, "a link nobody asked for is not a failure")
    }

    @Test
    fun leavesAUsableScreenWhenTheServerFails() = runTest {
        val browser = controller(this) { _ -> HttpStatusCode.InternalServerError to "" }
        browser.start()
        browser.settled()

        assertTrue(browser.state.value.failure is BrowserFailure.Listing)
        assertTrue(!browser.state.value.busy, "left spinning")
    }

    @Test
    fun detailsAreWhatTheListingKnewAndAskTheServerNothing() = runTest {
        val browser = controller(this, answer = listingOf("/files/photos/a.txt" to false))
        browser.start()
        browser.settled()
        seen.clear()
        val target = browser.state.value.entries.single()

        browser.ask(Confirmation.Details(target))
        assertEquals(Confirmation.Details(target), browser.state.value.pending)
        browser.dismiss()

        assertNull(browser.state.value.pending)
        assertEquals(emptyList(), seen.map { it.method.value })
    }

    @Test
    fun aFilesDetailsAskWhatTheIndexerRead() = runTest {
        val browser = controller(this) { request ->
            if (request.headers[io.ktor.http.HttpHeaders.Depth] == "0") {
                HttpStatusCode.MultiStatus to """<multistatus xmlns="DAV:"><response><href>/files/a.jpg</href><propstat><prop>""" +
                    """<camera xmlns="https://github.com/C0piIot/stratus">Pixel 9</camera>""" +
                    """</prop><status>HTTP/1.1 200 OK</status></propstat></response></multistatus>"""
            } else {
                HttpStatusCode.MultiStatus to listing("/files/a.jpg" to false, "/files/album" to true)
            }
        }
        browser.start()
        browser.settled()
        val (folder, photo) = browser.state.value.entries
        seen.clear()

        browser.details(photo)
        assertEquals(true, (browser.state.value.pending as Confirmation.Details).looking)
        val answered = browser.state.first { (it.pending as? Confirmation.Details)?.looking == false }.pending
        assertEquals("Pixel 9", (answered as Confirmation.Details).info?.camera)
        assertEquals("/files/a.jpg", seen.single().url.encodedPath)

        // A folder has nothing for the indexer to have read, so nothing is asked.
        seen.clear()
        browser.details(folder)
        assertEquals(Confirmation.Details(folder), browser.state.value.pending)
        assertEquals(emptyList(), seen.map { it.method.value })
    }

    @Test
    fun detailsTheServerCannotAddToAreStillTheListings() = runTest {
        val browser = controller(this) { request ->
            if (request.headers[io.ktor.http.HttpHeaders.Depth] == "0") {
                HttpStatusCode.InternalServerError to ""
            } else {
                HttpStatusCode.MultiStatus to listing("/files/a.jpg" to false)
            }
        }
        browser.start()
        browser.settled()
        val photo = browser.state.value.entries.single()

        browser.details(photo)
        val answered = browser.state.first { (it.pending as? Confirmation.Details)?.looking == false }.pending
        assertEquals(Confirmation.Details(photo), answered)
        assertNull(browser.state.value.failure)
    }

    @Test
    fun aFilmInTheTimelineIsSharedByWhereItReallyIs() = runTest {
        val browser = controller(this, answer = listingOf("/videos/2026" to true))
        val film = DavResource("/videos/2026/10/clip.mp4", isDirectory = false, source = "/files/camera/clip.mp4")

        browser.ask(Confirmation.Share(film))
        browser.confirmShare(ShareLife.ADay)

        val link = requireNotNull(sheet.links.first { it != null })
        assertTrue(link.startsWith("http://host/files/camera/clip.mp4?k="), "was $link")
    }

    @Test
    fun sharingHandsTheSystemALinkAndNothingGoesToTheServer() = runTest {
        val browser = controller(this, answer = listingOf("/files/photos/a.txt" to false))
        browser.start()
        browser.settled()
        seen.clear()
        val target = browser.state.value.entries.single()

        browser.ask(Confirmation.Share(target))
        browser.confirmShare(ShareLife.ADay)

        val link = requireNotNull(sheet.links.first { it != null })
        assertTrue(link.startsWith("http://host/files/photos/a.txt?k="), "was $link")
        assertEquals("a.txt", sheet.label)
        // A link is arithmetic over the password: the first the server hears of
        // it is when somebody opens it.
        assertEquals(emptyList(), seen.map { it.method.value })
        assertNull(browser.state.value.pending)
    }

    @Test
    fun aFolderIsSharedAsAFolder() = runTest {
        val browser = controller(this, answer = listingOf("/files/album" to true))
        browser.start()
        browser.settled()

        browser.ask(Confirmation.Share(browser.state.value.entries.single()))
        browser.confirmShare(ShareLife.Forever)

        // The claim in the token, which is what makes it reach inside.
        val link = requireNotNull(sheet.links.first { it != null })
        assertEquals("d", link.substringAfter("?k=").split(".")[3])
    }

    @Test
    fun aServerThatDoesNotUnderstandLinksIsToldAboutRatherThanGuessedAt() = runTest {
        // A signed link is Stratus's. Against anything else it is a URL nobody
        // has heard of, and handing that to somebody is worse than saying no.
        val browser = controller(this, links = support(HttpStatusCode.SeeOther), answer = listingOf("/files/a.txt" to false))
        browser.start()
        browser.settled()

        browser.ask(Confirmation.Share(browser.state.value.entries.single()))
        browser.confirmShare(ShareLife.ADay)
        browser.state.first { it.failure != null }

        assertNull(sheet.links.value, "handed somebody a link this server has never heard of")
        assertEquals(BrowserFailure.TheServerDoesNotDoLinks, browser.state.value.failure)
        assertTrue(!browser.canShare, "kept offering it after being told")
    }

    @Test
    fun aServerThatFailsToAnswerAboutALinkIsNotTakenForARefusal() = runTest {
        // A restart behind a proxy answers 502, which says nothing about links.
        val browser = controller(this, links = support(HttpStatusCode.BadGateway), answer = listingOf("/files/a.txt" to false))
        browser.start()
        browser.settled()

        browser.ask(Confirmation.Share(browser.state.value.entries.single()))
        browser.confirmShare(ShareLife.ADay)
        browser.state.first { it.failure != null }

        assertNull(sheet.links.value)
        assertEquals(BrowserFailure.Unreachable(timedOut = false), browser.state.value.failure)
        assertTrue(browser.canShare, "one failure took sharing away")
    }

    @Test
    fun theQuestionIsAskedWithoutCredentials() = runTest {
        // With them it would succeed against any server at all and prove
        // nothing: what is being asked is whether the signature was enough.
        val browser = controller(this, answer = listingOf("/files/a.txt" to false))
        browser.start()
        browser.settled()

        browser.ask(Confirmation.Share(browser.state.value.entries.single()))
        browser.confirmShare(ShareLife.ADay)
        sheet.links.first { it != null }

        val check = asked.single()
        assertEquals("HEAD", check.method.value)
        assertNull(check.headers["Authorization"])
    }

    @Test
    fun aPhotographOpensAmongTheFoldersOtherPictures() = runTest {
        val browser = controller(
            this,
            answer = listingOf(
                "/files/2026" to true,
                "/files/a.heic" to false,
                "/files/notes.txt" to false,
                "/files/b.jpg" to false,
            ),
        )
        browser.start()
        browser.settled()

        browser.view(browser.state.value.entries.first { it.name == "b.jpg" })

        val viewing = browser.state.value.viewing!!
        assertEquals(listOf("a.heic", "b.jpg"), viewing.among.map { it.name })
        assertEquals(1, viewing.at)
    }

    @Test
    fun aPhotographDeletedFromTheViewerLeavesItOnTheNextOne() = runTest {
        val gone = mutableSetOf<String>()
        val browser = controller(this) { request ->
            if (request.method.value == "DELETE") {
                gone += request.url.encodedPath
                HttpStatusCode.NoContent to ""
            } else {
                val all = listOf("/files/a.jpg", "/files/b.jpg", "/files/c.jpg").filter { it !in gone }
                HttpStatusCode.MultiStatus to listing(*all.map { it to false }.toTypedArray())
            }
        }
        browser.start()
        browser.settled()

        browser.view(browser.state.value.entries.first { it.name == "b.jpg" })
        browser.ask(Confirmation.Delete(browser.state.value.viewing!!.among[1]))
        browser.confirmDelete()
        browser.settled()

        val viewing = browser.state.value.viewing!!
        assertEquals(listOf("a.jpg", "c.jpg"), viewing.among.map { it.name })
        assertEquals("c.jpg", viewing.among[viewing.at].name)

        // The last one left closes it.
        browser.ask(Confirmation.Delete(viewing.among[1]))
        browser.confirmDelete()
        browser.settled()
        assertEquals("a.jpg", browser.state.value.viewing!!.among.single().name)
        browser.ask(Confirmation.Delete(browser.state.value.viewing!!.among.single()))
        browser.confirmDelete()
        browser.settled()
        assertNull(browser.state.value.viewing)
    }

    @Test
    fun aPhotographInTheTimelineIsDeletedWhereItReallyIs() = runTest {
        val deleted = mutableListOf<String>()
        val month = """<D:multistatus xmlns:D="DAV:"><D:response><D:href>/photos/2026/11/a.jpg</D:href><D:propstat><D:prop><D:resourcetype/><source xmlns="https://github.com/C0piIot/stratus"><D:href>/files/Camera/a.jpg</D:href></source></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response></D:multistatus>"""
        val tree = mapOf(
            "/photos/" to listing("/photos/2026" to true),
            "/photos/2026/" to listing("/photos/2026/11" to true),
            "/photos/2026/11/" to month,
        )
        val browser = controller(this, floor = "/photos/", timeline = true) { request ->
            if (request.method.value == "DELETE") {
                deleted += request.url.encodedPath
                HttpStatusCode.NoContent to ""
            } else {
                HttpStatusCode.MultiStatus to tree.getValue(request.url.encodedPath)
            }
        }
        browser.start()
        browser.settled()

        browser.ask(Confirmation.Delete(browser.state.value.entries.single()))
        browser.confirmDelete()
        browser.settled()
        assertEquals(listOf("/files/Camera/a.jpg"), deleted)
        assertNull(browser.state.value.failure)
    }

    @Test
    fun backClosesThePhotographBeforeLeavingTheFolder() = runTest {
        val browser = controller(this, answer = listingOf("/files/photos" to true, "/files/photos/a.jpg" to false))
        browser.start()
        browser.settled()
        browser.enter(browser.state.value.entries.first { it.isDirectory })
        browser.settled()
        browser.view(browser.state.value.entries.first { it.name == "a.jpg" })

        assertTrue(browser.goUp())
        assertNull(browser.state.value.viewing)
        assertEquals("/files/photos", browser.state.value.path)
    }

    @Test
    fun aFileThatIsNotAPictureIsNotViewed() = runTest {
        val browser = controller(this, answer = listingOf("/files/notes.txt" to false))
        browser.start()
        browser.settled()
        browser.view(browser.state.value.entries.single())
        assertNull(browser.state.value.viewing)
    }

    @Test
    fun theOriginalIsTheFileItself() = runTest {
        val browser = controller(this) { HttpStatusCode.OK to "the bytes" }
        val original = browser.original(DavResource("/files/a.heic", isDirectory = false, size = 9))
        assertEquals("the bytes", (original as Original.Bytes).bytes.decodeToString())
        assertEquals("/files/a.heic", seen.single().url.encodedPath)
    }

    @Test
    fun anOriginalTooLargeToHoldIsNotAskedFor() = runTest {
        val browser = controller(this) { HttpStatusCode.OK to "" }
        val original = browser.original(DavResource("/files/a.jpg", isDirectory = false, size = LARGEST_ORIGINAL + 1))
        assertEquals(Original.TooLarge, original)
        assertTrue(seen.isEmpty())
    }

    @Test
    fun anOriginalSeenOnceIsNotDownloadedAgain() = runTest {
        // stratus-app#238: swiping back was the same sixty megabytes again.
        val browser = controller(this) { HttpStatusCode.OK to "the bytes" }
        val photo = DavResource("/files/a.heic", isDirectory = false, size = 9, etag = "e1")
        browser.original(photo)
        assertEquals("the bytes", (browser.original(photo) as Original.Bytes).bytes.decodeToString())
        assertEquals(1, seen.size)

        // Changed on the server, it is fetched again.
        browser.original(photo.copy(etag = "e2"))
        assertEquals(2, seen.size)
    }

    @Test
    fun anOriginalTheServerRefusesIsAFailure() = runTest {
        val browser = controller(this) { HttpStatusCode.NotFound to "" }
        assertEquals(Original.Failed, browser.original(DavResource("/files/a.jpg", isDirectory = false)))
    }
}

/**
 * The server going away, which used to be an exception out of a coroutine and
 * therefore a crash (stratus-app#78). The engine throwing is what a refused
 * connection or a timeout looks like from here.
 */
class BrowserWithoutAServerTest {

    private var failing: Throwable? = null

    private val listing = """<multistatus xmlns="DAV:"><response><href>/files/a.txt</href>""" +
        """<propstat><prop><resourcetype/></prop><status>HTTP/1.1 200 OK</status></propstat></response></multistatus>"""

    private fun controller(scope: TestScope) = BrowserController(
        DavClient(
            HttpClient(
                MockEngine { request ->
                    failing?.let { throw it }
                    if (request.method.value == "DELETE") respond("", HttpStatusCode.NoContent)
                    else respond(listing, HttpStatusCode.MultiStatus)
                },
            ),
            "http://host/files/",
        ),
        RecordingHandoff(),
        scope,
    )

    private suspend fun BrowserController.settled(): BrowserState = state.first { !it.busy && it.transfers == 0 }

    @Test
    fun aServerThatIsOffIsAFailureOnScreenAndNotACrash() = runTest {
        failing = kotlinx.io.IOException("Connection refused")
        val browser = controller(this)
        browser.start()

        assertEquals(BrowserFailure.Unreachable(timedOut = false), browser.settled().failure)
    }

    @Test
    fun aServerThatNeverAnswersIsSaidToHaveTimedOut() = runTest {
        failing = io.ktor.client.network.sockets.SocketTimeoutException("read timed out")
        val browser = controller(this)
        browser.start()

        assertEquals(BrowserFailure.Unreachable(timedOut = true), browser.settled().failure)
    }

    @Test
    fun tryingAgainOnceItIsBackListsTheFolder() = runTest {
        failing = kotlinx.io.IOException("Connection refused")
        val browser = controller(this)
        browser.start()
        browser.settled()

        failing = null
        browser.refresh()

        val after = browser.settled()
        assertNull(after.failure)
        assertEquals(listOf("a.txt"), after.entries.map { it.name })
    }

    @Test
    fun aDeleteThatCannotReachTheServerIsSaidAndNotACrash() = runTest {
        val browser = controller(this)
        browser.start()
        val target = browser.settled().entries.single()

        failing = kotlinx.io.IOException("Connection reset")
        browser.ask(Confirmation.Delete(target))
        browser.confirmDelete()

        assertEquals(BrowserFailure.Unreachable(timedOut = false), browser.settled().failure)
    }
}
