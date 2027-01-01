package dev.stratus.core.files

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.Sink
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication

/**
 * All three verbs end at the share sheet, and that is iOS rather than laziness.
 *
 * There is no general filesystem to put a download in and no Downloads folder to
 * look in afterwards; "Save to Files" is an entry in the same sheet that offers
 * to open the file in something. Presenting one thing for both is what the
 * platform actually offers.
 */
@OptIn(ExperimentalForeignApi::class)
class IosFileHandoff : FileHandoff {

    override suspend fun open(name: String, contentType: String?, body: suspend (Sink) -> Unit) =
        present(name, body)

    override suspend fun save(name: String, contentType: String?, body: suspend (Sink) -> Unit) =
        present(name, body)

    override suspend fun send(name: String, contentType: String?, body: suspend (Sink) -> Unit, link: suspend () -> String?) =
        present(name, body)

    override suspend fun sendSeveral(files: List<Outgoing>) {
        // A folder each, since two months of a timeline can both hold an IMG_0001.
        show(files.mapIndexed { at, file -> written(file.name, file.body, "several-$at/") })
    }

    private suspend fun present(name: String, body: suspend (Sink) -> Unit) = show(listOf(written(name, body)))

    private suspend fun written(name: String, body: suspend (Sink) -> Unit, under: String = ""): Path {
        val folder = Path(NSTemporaryDirectory() + under)
        SystemFileSystem.createDirectories(folder)
        val path = Path(folder, name.substringAfterLast('/').ifEmpty { "download" })
        SystemFileSystem.sink(path).buffered().use { body(it) }
        return path
    }

    private fun show(paths: List<Path>) {
        val sheet = UIActivityViewController(
            activityItems = paths.map { NSURL.fileURLWithPath(it.toString()) },
            applicationActivities = null,
        )
        // keyWindow is deprecated and still the only one-liner that works across
        // the versions this app supports; a scene walk buys nothing here.
        UIApplication.sharedApplication.keyWindow?.rootViewController
            ?.presentViewController(sheet, animated = true, completion = null)
    }
}
