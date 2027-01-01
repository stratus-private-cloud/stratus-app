package dev.stratus.core.files

import dev.stratus.core.dav.DavResource
import dev.stratus.core.play.VideoController
import dev.stratus.core.net.TrustPolicy
import dev.stratus.core.share.ShareKey
import dev.stratus.core.share.ShareLinks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FileKindTest {

    private fun file(name: String, type: String? = null) = DavResource("/files/$name", isDirectory = false, contentType = type)

    @Test
    fun theTypeTheServerGaveComesFirstAndTheNameWhereItGaveNone() {
        assertEquals(FileKind.Folder, kindOf(DavResource("/files/a.jpg/", isDirectory = true)))
        assertEquals(FileKind.Photo, kindOf(file("scan", "image/tiff; q=1")))
        assertEquals(FileKind.Photo, kindOf(file("IMG_1.DNG")))
        assertEquals(FileKind.Film, kindOf(file("old.mpg")))
        assertEquals(FileKind.Track, kindOf(file("song.wma")))
        assertEquals(FileKind.Pdf, kindOf(file("a.pdf")))
        assertEquals(FileKind.Sheet, kindOf(file("a.csv")))
        assertEquals(FileKind.Document, kindOf(file("notes")))
    }

    @Test
    fun whatThisPhoneCanShowOrPlayIsNarrowerThanWhatARowIs() {
        // A raw photograph is a photograph to look at in a listing and not
        // one the viewer decodes; a film by any of these names is one to play.
        assertTrue(!isPicture(file("IMG_1.dng")))
        assertTrue(isPicture(file("IMG_1.heic")))
        val videos = VideoController({ _, _, _ -> }, ShareLinks("https://host/", "edu", ShareKey.of(ByteArray(32) { 1 })), TrustPolicy())
        assertTrue(videos.canPlay(file("old.mpg")))
    }
}
