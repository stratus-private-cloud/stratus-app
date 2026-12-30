package dev.stratus.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import dev.stratus.core.appContainer
import dev.stratus.core.backup.AndroidAssetSource
import dev.stratus.core.backup.AndroidPickedFiles
import dev.stratus.core.backup.BackupWorker
import dev.stratus.core.session.Ask
import dev.stratus.ui.App
import dev.stratus.ui.BackRequests
import dev.stratus.ui.Shortcuts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val shortcuts = Shortcuts()

    private val photos by lazy { AndroidAssetSource(applicationContext).permissions() }

    // One launcher for every permission, because Android shows one request at a
    // time and a second launched beside the first is dropped.
    //
    // After a second refusal Android stops showing the dialog and answers no at
    // once, so a request for the library that changed nothing opens the settings
    // page instead: it is the only place left where somebody can say yes. Only
    // for the library -- a refused notification is an answer, not a dead end.
    private val askFor = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val library = granted.filterKeys { it in photos }
        if (library.isNotEmpty() && library.values.none { it } &&
            photos.none { shouldShowRequestPermissionRationale(it) }
        ) {
            // Caught rather than resolved first, since package visibility can
            // hide the settings app from the question: a build of Android with
            // no settings app is real -- the emulator image the tests run on is
            // one -- and starting what nothing handles is a crash.
            try {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
                )
            } catch (_: ActivityNotFoundException) {
            }
        }
    }

    // Apart from askFor, whose refusal opens the settings page: nobody is
    // shown this request, so nobody should be sent anywhere when it fails.
    private val askForLocations = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    // Kept across the activity being recreated while the picker is up, which
    // a phone short of memory does: the result arrives at the new instance.
    private var uploadInto: String? = null

    // The system's own picker, several at once, and a grant on each that
    // outlives this process (stratus-app#127). What it hands back is queued
    // and the same chain a tap starts sends it, with the app closed or not.
    private val pickToUpload = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val folder = uploadInto ?: return@registerForActivityResult
        uploadInto = null
        if (uris.isEmpty()) return@registerForActivityResult
        lifecycleScope.launch {
            val files = AndroidPickedFiles(applicationContext).describe(uris)
            appContainer(applicationContext).backup.uploadByHand(folder, files)
            BackupWorker.now(applicationContext)
        }
    }

    // The system's own question before photographs go to its trash
    // (stratus-app#270); whatever is answered, the backup screen reads the
    // library again when the app comes back to the front.
    private val askToTrash = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {}

    private fun trash(localIds: List<String>) {
        if (Build.VERSION.SDK_INT < 30) return
        lifecycleScope.launch {
            val uris = withContext(Dispatchers.IO) { mediaUris(localIds) }
            if (uris.isEmpty()) return@launch
            val request = MediaStore.createTrashRequest(contentResolver, uris, true)
            askToTrash.launch(IntentSenderRequest.Builder(request.intentSender).build())
        }
    }

    /**
     * The library's ids as the collection each is in: the system refuses a
     * trash request for a `Files` URI, which is the one the backup reads by.
     */
    private fun mediaUris(localIds: List<String>): List<Uri> {
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val type = MediaStore.Files.FileColumns.MEDIA_TYPE
        return localIds.mapNotNull { it.toLongOrNull() }.chunked(500).flatMap { ids ->
            val found = mutableListOf<Uri>()
            contentResolver.query(
                files,
                arrayOf(MediaStore.Files.FileColumns._ID, type),
                "${MediaStore.Files.FileColumns._ID} IN (${ids.joinToString(",")})",
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val collection = when (cursor.getInt(1)) {
                        MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        else -> continue
                    }
                    found += ContentUris.withAppendedId(collection, cursor.getLong(0))
                }
            }
            found
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        uploadInto?.let { outState.putString(UPLOAD_INTO, it) }
    }

    private fun permissionsFor(asks: Set<Ask>): Array<String> = buildList {
        if (Ask.Photos in asks) addAll(photos)
        // A runtime permission from Android 13 only; below it, notifications
        // are simply allowed.
        if (Ask.Notifications in asks && Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    override fun onCreate(savedInstanceState: Bundle?) {
        // Android has drawn edge to edge without asking since targetSdk 35; what
        // this adds is the system bars being transparent and their icons flipping
        // with the theme, which otherwise stay dark over a dark app.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        uploadInto = savedInstanceState?.getString(UPLOAD_INTO)
        val container = appContainer(applicationContext)
        val back = BackRequests()
        shortcuts.opened.value = intent.getStringExtra(PART)
        shortcuts.offer = ::publish

        // Compose Multiplatform has no common BackHandler at the version this
        // project is pinned to, so the system gesture is wired here. Walking up
        // the tree is what back means while browsing; anywhere else it leaves.
        onBackPressedDispatcher.addCallback(this) {
            if (back.onBack?.invoke() != true) {
                // Off for this one press, so the system has it, and on again:
                // since Android 12 back at the root does not destroy the
                // activity, so one left off made every later back leave the
                // app from inside a folder.
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        }

        // Asks Android to come back every few hours. Idempotent, so doing it on
        // every launch is how it survives a reinstall or a cleared app.
        BackupWorker.schedule(applicationContext)

        val library = AndroidAssetSource(applicationContext)
        lifecycleScope.launch {
            if (library.lacksLocations()) askForLocations.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }

        setContent {
            App(
                container,
                back,
                onBackUpNow = { BackupWorker.now(applicationContext) },
                onAsk = { asks -> askFor.launch(permissionsFor(asks)) },
                onTrash = if (Build.VERSION.SDK_INT >= 30) ::trash else null,
                shortcuts = shortcuts,
                onUpload = { folder ->
                    uploadInto = folder
                    pickToUpload.launch(arrayOf("*/*"))
                },
            )
        }
    }

    // The activity outlives a theme switch now (stratus-app#302), so the
    // bars' icons are flipped here and not by being made again.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enableEdgeToEdge()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(PART)?.let { shortcuts.opened.value = it }
    }

    /**
     * The long-press menu on the launcher icon, the PWA's shortcuts again
     * with its icons: dynamic rather than declared in XML, because only a
     * Stratus has parts and a static one would open nothing anywhere else.
     */
    private fun publish(sections: List<Shortcuts.Section>) {
        val manager = getSystemService(ShortcutManager::class.java) ?: return
        val shortcuts = sections.mapNotNull { section ->
            val icon = SHORTCUT_ICONS[section.id] ?: return@mapNotNull null
            ShortcutInfo.Builder(this, section.id)
                .setShortLabel(section.label)
                // Full bleed with the glyph in the middle half, so the
                // launcher's mask crops only the gradient.
                .setIcon(Icon.createWithAdaptiveBitmap(BitmapFactory.decodeResource(resources, icon)))
                .setIntent(Intent(Intent.ACTION_VIEW, null, this, MainActivity::class.java).putExtra(PART, section.id))
                .build()
        }
        // Only the parts: the recent folders are dynamic shortcuts too (stratus-app#269).
        manager.removeDynamicShortcuts((SHORTCUT_ICONS.keys - sections.map { it.id }.toSet()).toList())
        manager.addDynamicShortcuts(shortcuts)
    }

    private companion object {
        const val PART = "dev.stratus.app.PART"
        const val UPLOAD_INTO = "dev.stratus.app.UPLOAD_INTO"
        val SHORTCUT_ICONS = mapOf(
            "files" to R.drawable.shortcut_files,
            "photos" to R.drawable.shortcut_photos,
            "music" to R.drawable.shortcut_music,
            "videos" to R.drawable.shortcut_videos,
        )
    }
}
