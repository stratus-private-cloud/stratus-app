package dev.stratus.core.play

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.stratus.core.backup.BackupDatabase
import dev.stratus.core.dav.DavResource
import dev.stratus.core.net.Credentials
import dev.stratus.core.net.TrustPolicy
import dev.stratus.core.share.ShareKey
import dev.stratus.core.share.ShareLinks
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VideoTest {

    private val links = ShareLinks("https://host/", "edu", ShareKey.of(ByteArray(32) { 1 }))

    private fun film(name: String, type: String? = null) = DavResource(
        path = "/videos/2024/06/$name",
        isDirectory = false,
        contentType = type,
        source = "/files/Camera/$name",
    )

    @Test
    fun whatAPhoneRecordsIsPlayedAsItIsWithTheHlsBehindIt() {
        val source = videoSourceFor(film("IMG_0042.MOV", "video/quicktime"), links, 1_700_000_000)!!
        assertTrue(source.url.startsWith("https://host/files/Camera/IMG_0042.MOV?k="), source.url)
        assertEquals(source.url + "&hls=index.m3u8", source.fallback)
        assertEquals("IMG_0042", source.title)
    }

    @Test
    fun anythingElseIsTheServersHls() {
        val source = videoSourceFor(film("Film.mkv", "video/x-matroska"), links, 1_700_000_000)!!
        assertTrue(source.url.endsWith("&hls=index.m3u8"), source.url)
        assertNull(source.fallback)
    }

    @Test
    fun aFilmIsKnownByItsNameWhereTheServerGaveNoType() {
        assertTrue(videoSourceFor(film("clip.mp4"), links, 1_700_000_000) != null)
        assertNull(videoSourceFor(film("song.mp3", "audio/mpeg"), links, 1_700_000_000))
    }

    @Test
    fun theControllerHandsTheScreenTheSourceAndTheTrust() {
        val shown = mutableListOf<Pair<VideoSource, TrustPolicy>>()
        val trust = TrustPolicy(pin = "AB:CD")
        val videos = VideoController({ s, t, _ -> shown += s to t }, links, trust) { 1_700_000_000 }

        videos.play(film("clip.mp4"))

        assertEquals("clip", shown.single().first.title)
        assertEquals("AB:CD", shown.single().second.pin)
    }

    @Test
    fun aFilmNoLinkCanBeSignedForIsNotOffered() {
        val screen = VideoScreen { _, _, _ -> }
        assertTrue(VideoController(screen, links, TrustPolicy()).canPlay(film("clip.mp4")))
        // Any server that is not a Stratus: no key, so nothing to hand a player.
        val keyless = ShareLinks("https://host/", "edu", ShareKey { null })
        assertTrue(!VideoController(screen, keyless, TrustPolicy()).canPlay(film("clip.mp4")))
        // And a film outside the tree with nowhere it really is.
        val stray = DavResource("/videos/2024/06/clip.mp4", isDirectory = false)
        assertTrue(!VideoController(screen, links, TrustPolicy()).canPlay(stray))
    }

    @Test
    fun aFilmIsTakenUpWhereItWasLeftAndNotFromItsEdges() {
        assertEquals(600_000, resumeAt(600_000, 3_600_000))
        // Somebody who looked and closed it, and the credits.
        assertNull(resumeAt(12_000, 3_600_000))
        assertNull(resumeAt(3_590_000, 3_600_000))
        // A stream that never said how long it is.
        assertEquals(600_000, resumeAt(600_000, null))
    }

    @Test
    fun whereAFilmWasLeftIsKeptByItsPathAndForgottenAtItsEnd() = runTest {
        val connection = BundledSQLiteDriver().open(":memory:")
        val database = BackupDatabase(connection)
        database.migrate()
        val positions = FilmPositions(connection, most = 2)
        assertNull(positions.at("/files/a.mp4"))

        positions.left("/files/a.mp4", 600_000, 3_600_000, at = 1)
        positions.left("/files/a.mp4", 900_000, 3_600_000, at = 2)
        assertEquals(900_000, positions.at("/files/a.mp4"))

        positions.left("/files/a.mp4", 3_595_000, 3_600_000, at = 3)
        assertNull(positions.at("/files/a.mp4"))

        // Only the last few are kept.
        positions.left("/files/a.mp4", 100_000, null, at = 4)
        positions.left("/files/b.mp4", 100_000, null, at = 5)
        positions.left("/files/c.mp4", 100_000, null, at = 6)
        assertNull(positions.at("/files/a.mp4"))
        assertEquals(100_000, positions.at("/files/c.mp4"))

        // Signing out is the way to another server, whose films these are not.
        database.clear()
        assertNull(positions.at("/files/c.mp4"))
    }

    @Test
    fun aFilmLeftHalfWayAsksBeforeItPlaysAndIsTheSameFilmFromVideosAndFromFiles() = runTest {
        val connection = BundledSQLiteDriver().open(":memory:")
        BackupDatabase(connection).migrate()
        // On the test's own clock, so that runCurrent is the read and the write having happened.
        val positions = FilmPositions(connection, UnconfinedTestDispatcher(testScheduler))
        val shown = mutableListOf<VideoSource>()
        var left: (Long, Long?) -> Unit = { _, _ -> }
        val videos = VideoController(
            { source, _, report -> shown += source; left = report },
            links, TrustPolicy(), positions = { positions }, scope = backgroundScope,
        ) { 1_700_000_000 }

        // Never opened: it plays, from the start, and nobody is asked.
        videos.play(film("clip.mp4"))
        runCurrent()
        assertEquals(0, shown.single().startMs)
        assertNull(videos.asking.value)

        left(754_000, 3_600_000)
        runCurrent()

        // The same file, walked to in the tree this time.
        videos.play(DavResource("/files/Camera/clip.mp4", isDirectory = false))
        runCurrent()
        assertEquals(Resume("clip", 754_000), videos.asking.value)
        assertEquals(1, shown.size)

        videos.resume()
        assertEquals(754_000, shown.last().startMs)
        assertNull(videos.asking.value)

        videos.play(film("clip.mp4"))
        runCurrent()
        videos.resume(fromTheStart = true)
        assertEquals(0, shown.last().startMs)

        // Turned away from: nothing plays.
        videos.play(film("clip.mp4"))
        runCurrent()
        videos.dismiss()
        assertEquals(3, shown.size)

        // Watched to the end, it is a film like any other again.
        left(3_598_000, 3_600_000)
        runCurrent()
        videos.play(film("clip.mp4"))
        runCurrent()
        assertNull(videos.asking.value)
        assertEquals(4, shown.size)
    }
}
