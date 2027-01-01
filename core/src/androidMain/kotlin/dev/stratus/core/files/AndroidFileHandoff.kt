package dev.stratus.core.files

import android.app.PendingIntent
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.service.chooser.ChooserAction
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import dev.stratus.core.i18n.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.Sink
import kotlinx.io.asSink
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import java.io.File

/**
 * Opening hands the file to whatever can show it; saving puts a copy in
 * Downloads, where somebody will look for it; sending offers it to whatever
 * takes a file, which is a chat or an email far more often than a viewer.
 *
 * The three are genuinely different on Android, which is why they are three
 * methods and not one with a flag.
 */
class AndroidFileHandoff(private val context: Context) : FileHandoff {

    override suspend fun open(name: String, contentType: String?, body: suspend (Sink) -> Unit) {
        val uri = cached(name, body)
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, contentType ?: "*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(
            Intent.createChooser(view, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    override suspend fun send(name: String, contentType: String?, body: suspend (Sink) -> Unit, link: suspend () -> String?) {
        val uri = cached(name, body)
        val signed = link()
        val send = Intent(Intent.ACTION_SEND)
            .setType(contentType ?: "application/octet-stream")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The grant travels with the ClipData and not with EXTRA_STREAM, and
        // the chooser passes it on to whichever app is picked.
        send.clipData = ClipData.newRawUri(name.sanitised(), uri)
        val chooser = Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (signed != null && Build.VERSION.SDK_INT >= 34) {
            chooser.putExtra(Intent.EXTRA_CHOOSER_CUSTOM_ACTIONS, arrayOf(copyLink(name.sanitised(), signed)))
        }
        context.startActivity(chooser)
    }

    override suspend fun sendSeveral(files: List<Outgoing>) {
        // A folder each, since two months of a timeline can both hold an IMG_0001.
        val uris = ArrayList(files.mapIndexed { at, file -> cached(file.name, file.body, "several/$at") })
        val types = files.map { it.contentType ?: "application/octet-stream" }.distinct()
        val send = Intent(Intent.ACTION_SEND_MULTIPLE)
            .setType(types.singleOrNull() ?: types.map { it.substringBefore('/') }.distinct().singleOrNull()?.let { "$it/*" } ?: "*/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(files.first().name.sanitised(), uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @RequiresApi(34)
    private fun copyLink(name: String, link: String): ChooserAction {
        val copy = Intent(context, CopyLinkReceiver::class.java)
            .putExtra(CopyLinkReceiver.LINK, link)
            .putExtra(CopyLinkReceiver.NAME, name)
        // One pending intent for every send, so UPDATE_CURRENT is what puts
        // this file's link in it rather than the last one's.
        val pending = PendingIntent.getBroadcast(
            context, 0, copy, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val icon = Icon.createWithResource(context, android.R.drawable.ic_menu_share)
        return ChooserAction.Builder(icon, t("Copy link · 1 week"), pending).build()
    }

    /**
     * The file in the cache, as a content URI through the app's provider: a
     * file:// URI has been refused since Android 7 and the failure is a crash
     * in the other app.
     */
    private suspend fun cached(name: String, body: suspend (Sink) -> Unit, under: String = ""): Uri {
        val file = File(context.cacheDir, "handoff").resolve(under).apply { mkdirs() }.resolve(name.sanitised())
        writeTo(Path(file.absolutePath), body)
        return FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }

    override suspend fun save(name: String, contentType: String?, body: suspend (Sink) -> Unit): Unit =
        withContext(Dispatchers.IO) {
            // Pending until the last byte is in, and deleted if it never is: a
            // download cut halfway would otherwise sit in Downloads with the
            // right name and half the bytes, looking like the file
            // (stratus-app#78).
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name.sanitised())
                if (contentType != null) put(MediaStore.Downloads.MIME_TYPE, contentType)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = requireNotNull(
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values),
            ) { "Downloads refused a new file" }
            try {
                resolver.openOutputStream(uri).use { stream ->
                    requireNotNull(stream) { "Downloads gave nothing to write to" }
                    body(stream.asSink().buffered())
                }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Throwable) {
                resolver.delete(uri, null, null)
                throw e
            }
        }

    private suspend fun writeTo(path: Path, body: suspend (Sink) -> Unit) =
        withContext(Dispatchers.IO) {
            SystemFileSystem.sink(path).buffered().use { body(it) }
        }

    /** A name off a server is not a path, and must not become one here. */
    private fun String.sanitised(): String = substringAfterLast('/').ifEmpty { "download" }
}
