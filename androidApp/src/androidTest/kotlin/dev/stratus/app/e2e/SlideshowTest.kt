package dev.stratus.app.e2e

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import dev.stratus.core.appContainer
import dev.stratus.core.media.Thumbnail
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.test.assertTrue

/**
 * stratus-app#271: what the screen saver shows, against the real server -- a
 * photograph put in the library reaches the timeline and comes back as the
 * server's picture of it. The dream itself is the system's to start, which is
 * a case in stratus-app#117.
 */
class SlideshowTest : E2E() {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun jpeg(): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 80, 40)) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    @Test
    fun aPhotographInTheLibraryIsAmongTheSlidesWithItsPicture() {
        Stratus.folder("/$unique/")
        Stratus.file("/$unique/$unique.jpg", jpeg())
        signedIn()

        val container = appContainer(context)
        var found: dev.stratus.core.dav.DavResource? = null
        val until = System.currentTimeMillis() + 60_000
        while (found == null && System.currentTimeMillis() < until) {
            found = runBlocking { container.slideshow(1) }?.firstOrNull { it.name.startsWith(unique) || it.source?.contains(unique) == true }
            if (found == null) Thread.sleep(1_000)
        }
        val slide = requireNotNull(found) { "the photograph never reached the timeline" }
        val picture = runBlocking { container.thumbnails.of(slide, 300) }
        assertTrue(picture is Thumbnail.Picture, "the server gave no picture: $picture")
        Stratus.remove("/$unique/")
    }
}
