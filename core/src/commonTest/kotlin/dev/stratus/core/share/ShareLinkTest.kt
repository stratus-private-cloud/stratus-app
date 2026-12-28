package dev.stratus.core.share

import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShareLinkTest {

    // The origin, because that is what sign-in settles on now: a Stratus is
    // one WebDAV namespace from its root (stratus-backend#279).
    // The key and the token stratus-backend's TestShareFormat pins, so the
    // two repositories assert one pair of values (stratus-backend#661).
    private val key = ShareKey.of(unpadded("dD_qXqIOb1_kRjaCw8T3sitjg8x2ObpreETvRl2S7bI"))
    private val links = ShareLinks("https://host/", "edu", key)

    @OptIn(ExperimentalEncodingApi::class)
    private fun unpadded(text: String) = Base64.UrlSafe.decode(text.padEnd(text.length + (4 - text.length % 4) % 4, '='))

    /** A link for a path that can have one, which every case here uses. */
    private fun link(path: String, isDirectory: Boolean = false, life: ShareLife = ShareLife.Forever, now: Long = 0) =
        requireNotNull(links.link(path, isDirectory, life, now)) { "$path should be shareable" }

    private fun tokenOf(url: String) = url.substringAfter("?k=")

    /** What the signature is actually over, as opposed to what the URL carries. */
    @OptIn(ExperimentalEncodingApi::class)
    private fun signedPathOf(url: String): String {
        val part = tokenOf(url).split(".")[2]
        return Base64.UrlSafe.decode(part.padEnd(part.length + (4 - part.length % 4) % 4, '=')).decodeToString()
    }

    @Test
    fun signsWhatAnIndependentImplementationSigns() {
        // The server's own golden value, from its TestShareFormat: a value
        // this implementation agreed with by itself is worth nothing. The
        // conformance suite proves a real server agrees too; this catches the
        // same mistake in seconds instead of needing a container.
        //
        // The URL carries `files/` and the signature does not, because the
        // server signs the row.
        val url = link("/files/album/a b.jpg")
        assertEquals("k2.ZWR1.YWxidW0vYSBiLmpwZw.f.0.KVlOcZmOa5GHCwbAfX0YJ7q-jfc7ap6HhnjcBfBAqbo", tokenOf(url))
    }

    @Test
    fun theSignatureIsTheRowAndTheUrlIsTheAddress() {
        // The one piece of this app that knows the shape of a Stratus: the
        // base is the origin, so the address carries `files/` and the token
        // must not, or the server verifies a string it never stored.
        val url = link("/files/album/one.jpg")
        assertTrue(url.startsWith("https://host/files/album/one.jpg?"), "was $url")
        assertEquals("album/one.jpg", signedPathOf(url))
    }

    @Test
    fun whatIsNotInTheFilesCollectionCannotBeSignedFor() {
        // The generated collections have no rows behind them and no gate that
        // verifies a signature, so a link to one would be a 403 nobody could
        // explain. Said here, where the button is decided, rather than found
        // out by a receiver.
        assertNull(links.link("/photos/2026/01/IMG_1.jpg", false, ShareLife.Forever, 0))
        assertNull(links.link("/playlists/Mix.m3u8", false, ShareLife.Forever, 0))
        assertNull(links.thumbnail("/photos/2026/01/IMG_1.jpg", 300, ShareLife.ADay, 0))
        // Nor the root itself, which is a listing of collections.
        assertNull(links.link("/", true, ShareLife.Forever, 0))
    }

    @Test
    fun theCollectionItselfIsTheWholeTree() {
        // Sharing `files/` is sharing everything, which the server spells as
        // the empty path with the subtree flag on.
        val url = link("/files", isDirectory = true)
        assertEquals("", signedPathOf(url))
        assertEquals("d", tokenOf(url).split(".")[3])
    }

    @Test
    fun aFolderIsADifferentClaimFromAFile() {
        val file = tokenOf(link("/files/album"))
        val folder = tokenOf(link("/files/album", isDirectory = true))
        assertEquals("f", file.split(".")[3])
        assertEquals("d", folder.split(".")[3])
        // And the signature covers the difference, or one could be filed into
        // the other and a shared file would open its whole folder.
        assertTrue(file.split(".")[5] != folder.split(".")[5])
    }

    @Test
    fun aLifeIsADeadlineAndForeverIsAZero() {
        val day = tokenOf(link("/files/a", life = ShareLife.ADay, now = 1_700_000_000))
        assertEquals("1700086400", day.split(".")[4])
        val forever = tokenOf(link("/files/a", life = ShareLife.Forever, now = 1_700_000_000))
        assertEquals("0", forever.split(".")[4])
    }

    @Test
    fun theUrlEncodesWhatAPathCannotCarry() {
        val url = link("/files/álbum/a b&c.jpg")
        assertTrue(url.startsWith("https://host/files/"), "was $url")
        // Signed raw, sent encoded: the server unescapes before it verifies.
        assertTrue("%C3%A1lbum" in url && "a%20b" in url, "was $url")
        assertEquals("álbum/a b&c.jpg", signedPathOf(url))
    }

    @Test
    fun aPortThatIsNotTheDefaultSurvives() {
        val other = ShareLinks("http://192.168.1.10:8080/", "edu", ShareKey.of(ByteArray(32) { 1 }))
        val url = requireNotNull(other.link("/files/a", false, ShareLife.Forever, 0))
        assertTrue(url.startsWith("http://192.168.1.10:8080/files/a?"), "was $url")
    }

    @Test
    fun anotherKeySignsSomethingElseEntirely() {
        // The server keys it with its password, so changing that changes the
        // key, which is what withdraws every link ever sent.
        val moved = ShareLinks("https://host/", "edu", ShareKey.of(ByteArray(32) { 2 }))
        assertTrue(tokenOf(link("/files/a")) != tokenOf(requireNotNull(moved.link("/files/a", false, ShareLife.Forever, 0))))
    }

    @Test
    fun withNoKeyThereIsNoLink() {
        // Any server that is not a Stratus, and a Stratus not yet asked: a
        // link signed with a guess would be a dead one handed to somebody.
        val keyless = ShareLinks("https://host/", "edu", ShareKey { null })
        assertNull(keyless.link("/files/a", false, ShareLife.Forever, 0))
        assertNull(keyless.thumbnail("/files/a.jpg", 300, ShareLife.ADay, 0))
    }

    @Test
    fun aKeyIsAskedForUntilThereIsOneAndRenewedOnRequest() = runTest {
        var asked = 0
        val answers = listOf(null, ByteArray(32) { 1 }, ByteArray(32) { 1 }, ByteArray(32) { 2 }, null)
        val key = ShareKey { answers[asked++] }

        assertNull(key.load(), "a server that could not be asked")
        assertEquals(1, key.load()?.first()?.toInt())
        key.load()
        assertEquals(2, asked, "a key in hand was asked for again")

        assertEquals(false, key.renew(), "the same key is not a change")
        assertEquals(true, key.renew())
        assertEquals(false, key.renew(), "a server that could not be asked changed the key")
        assertEquals(2, key.bytes?.first()?.toInt())
    }

    @Test
    fun aThumbnailIsTheOneThingStillOffTheOrigin() {
        // There is no thumbnail in WebDAV, so it has nowhere else to live --
        // and it takes the same signature, over the same row, which means the
        // `files/` comes off its address too.
        val url = requireNotNull(links.thumbnail("/files/album/IMG_1.HEIC", 1200, ShareLife.ADay, 0))
        assertTrue(url.startsWith("https://host/thumb/album/IMG_1.HEIC?"), "was $url")
        assertTrue("size=1200" in url)
        assertEquals(tokenOf(link("/files/album/IMG_1.HEIC", life = ShareLife.ADay)), url.substringAfter("&k="))
    }
}
