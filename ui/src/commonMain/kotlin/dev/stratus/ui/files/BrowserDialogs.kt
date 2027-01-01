package dev.stratus.ui.files

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import dev.stratus.core.cast.clockOf
import dev.stratus.core.dav.DavResource
import dev.stratus.core.files.BrowserController
import dev.stratus.core.files.Confirmation
import dev.stratus.core.i18n.t
import dev.stratus.core.share.ShareLife
import dev.stratus.ui.Glyph
import dev.stratus.ui.Symbol
import dev.stratus.ui.backup.size
import dev.stratus.ui.dateTime
import dev.stratus.ui.mapUri
import dev.stratus.ui.wallClock

@Composable
internal fun DeleteDialog(target: DavResource, controller: BrowserController) {
    AlertDialog(
        onDismissRequest = controller::dismiss,
        title = { Text(t("Delete {0}?", target.name)) },
        text = { Text(if (controller.trash) t("It is destroyed now and cannot be restored.") else t(WHERE_DELETED_GOES)) },
        confirmButton = { TextButton(onClick = controller::confirmDelete) { Text(t("Delete")) } },
        dismissButton = { TextButton(onClick = controller::dismiss) { Text(t("Cancel")) } },
    )
}

@Composable
internal fun DeleteSeveralDialog(targets: List<DavResource>, controller: BrowserController) {
    AlertDialog(
        onDismissRequest = controller::dismiss,
        title = { Text(t("Delete {0} items?", targets.size)) },
        text = { Text(t(WHERE_DELETED_GOES)) },
        confirmButton = { TextButton(onClick = controller::confirmDeleteSeveral) { Text(t("Delete")) } },
        dismissButton = { TextButton(onClick = controller::dismiss) { Text(t("Cancel")) } },
    )
}

// What deleting means depends on the server, and the app only knows a Stratus
// by its sections, so it says both rather than guessing.
private const val WHERE_DELETED_GOES = "On a Stratus this goes to the trash. On other servers it cannot be undone."

@Composable
internal fun RenameDialog(target: DavResource, controller: BrowserController) {
    var name by remember(target.path) { mutableStateOf(target.name) }
    AlertDialog(
        onDismissRequest = controller::dismiss,
        title = { Text(t("Rename")) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true)
        },
        confirmButton = {
            TextButton(onClick = { controller.confirmRename(name) }) { Text(t("Rename")) }
        },
        dismissButton = { TextButton(onClick = controller::dismiss) { Text(t("Cancel")) } },
    )
}

@Composable
internal fun NewFolderDialog(controller: BrowserController) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = controller::dismiss,
        title = { Text(t("New folder")) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, placeholder = { Text(t("Its name")) })
        },
        confirmButton = {
            TextButton(onClick = { controller.confirmNewFolder(name) }) { Text(t("Create")) }
        },
        dismissButton = { TextButton(onClick = controller::dismiss) { Text(t("Cancel")) } },
    )
}

/**
 * Where something is moved or copied to: the folder named at the top, its
 * folders to walk into and the way back out, and a button that means here.
 */
@Composable
internal fun PlaceDialog(place: Confirmation.Place, controller: BrowserController) {
    // Whole sentences, four of them: a verb and a noun glued together is English's grammar.
    val one = place.targets.singleOrNull()?.name
    val title = when {
        place.copy && one != null -> t("Copy {0} to", one)
        place.copy -> t("Copy {0} items to", place.targets.size)
        one != null -> t("Move {0} to", one)
        else -> t("Move {0} items to", place.targets.size)
    }
    AlertDialog(
        onDismissRequest = controller::dismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(place.into, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (place.looking) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                if (place.failed) Text(t("This folder could not be listed."), Modifier.padding(top = 8.dp))
                // A dialog does not scroll by itself, and a tree's top folder can hold hundreds.
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    if (place.into.trimEnd('/') != controller.floor.trimEnd('/')) {
                        Folder(Glyph.BACK, t("The folder above")) { controller.lookInto(null) }
                    }
                    for (folder in place.folders) {
                        Folder(Glyph.FOLDER, folder.name) { controller.lookInto(folder) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = controller::confirmPlace, enabled = place.possible) { Text(if (place.copy) t("Copy here") else t("Move here")) }
        },
        dismissButton = { TextButton(onClick = controller::dismiss) { Text(t("Cancel")) } },
    )
}

@Composable
private fun Folder(glyph: String, name: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(glyph, Modifier.clearAndSetSemantics {})
        Text(name, Modifier.padding(start = 16.dp))
    }
}

/**
 * The web UI's Details: the file's own half, which the listing already knew,
 * and on a Stratus the half its indexer read -- when, how big, which camera,
 * where, how long -- which arrives a moment later.
 */
@Composable
internal fun DetailsDialog(details: Confirmation.Details, controller: BrowserController) {
    val target = details.target
    val info = details.info
    val facts = buildList {
        add(t("Taken") to info?.taken?.let(::wallClock))
        add(t("Dimensions") to info?.let { i -> i.width?.let { w -> i.height?.let { h -> "$w × $h" } } })
        add(t("Duration") to info?.durationMs?.let { clockOf(it / 1000) })
        add(t("Camera") to info?.camera)
        add(t("Type") to (if (target.isDirectory) t("Folder") else target.contentType))
        target.size?.takeIf { !target.isDirectory }?.let { add(t("Size") to t("{0} ({1} bytes)", size(it), it)) }
        add(t("Modified") to target.lastModifiedEpochMs?.let(::dateTime))
        add("ETag" to target.etag)
        add(t("Path") to target.path)
        add(t("Stored at") to target.source)
    }.mapNotNull { (label, value) -> value?.takeIf { it.isNotBlank() }?.let { label to it } }
    val latitude = info?.latitude
    val longitude = info?.longitude
    val uris = LocalUriHandler.current

    AlertDialog(
        onDismissRequest = controller::dismiss,
        title = { Text(target.name) },
        text = {
            // A photograph with a place, a long path and a source runs past
            // a phone's screen, and a dialog does not scroll by itself.
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (details.looking) LinearProgressIndicator(Modifier.fillMaxWidth())
                // Selectable, because a path and an ETag are things to copy.
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((label, value) in facts) Fact(label, value)
                        info?.place?.let { Fact(t("Place"), it) }
                        if (latitude != null && longitude != null) {
                            Fact(t("Location"), "${coordinate(latitude)}, ${coordinate(longitude)}")
                        }
                    }
                }
                if (latitude != null && longitude != null) {
                    TextButton(
                        // No maps app is a phone that cannot open it, not a crash.
                        onClick = { runCatching { uris.openUri(mapUri(latitude, longitude)) } },
                    ) { Text(t("Open in maps")) }
                }
            }
        },
        confirmButton = { TextButton(onClick = controller::dismiss) { Text(t("Close")) } },
    )
}

@Composable
private fun Fact(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Five places, about a metre, which is what the server sends. */
private fun coordinate(degrees: Double): String {
    val scaled = kotlin.math.round(degrees * 100_000).toLong()
    val sign = if (scaled < 0) "-" else ""
    val whole = kotlin.math.abs(scaled)
    return "$sign${whole / 100_000}.${(whole % 100_000).toString().padStart(5, '0')}"
}

/**
 * The four lifetimes, and the sentence that has to be said out loud.
 *
 * None of this can be taken back one link at a time, so the screen that gives a
 * link away is the only place somebody can be told so.
 */
@Composable
internal fun ShareDialog(target: DavResource, controller: BrowserController) {
    AlertDialog(
        onDismissRequest = controller::dismiss,
        title = { Text(t("Share \"{0}\"", target.name)) },
        text = {
            Text(
                (
                    if (target.isDirectory) {
                        t("Anyone with the link can open it, without signing in, and everything inside it.")
                    } else {
                        t("Anyone with the link can open it, without signing in.")
                    }
                    ) + "\n\n" +
                    t(
                        "There is no list of what you have shared and no way to withdraw one link: " +
                            "changing your password withdraws them all. Renaming this breaks its link.",
                    ),
            )
        },
        confirmButton = {
            Column {
                for (life in ShareLife.entries) {
                    TextButton(onClick = { controller.confirmShare(life) }) { Text(label(life)) }
                }
            }
        },
        dismissButton = { TextButton(onClick = controller::dismiss) { Text(t("Cancel")) } },
    )
}

private fun label(life: ShareLife) = when (life) {
    ShareLife.ADay -> t("For a day")
    ShareLife.AWeek -> t("For a week")
    ShareLife.AMonth -> t("For a month")
    ShareLife.Forever -> t("Until I change my password")
}
