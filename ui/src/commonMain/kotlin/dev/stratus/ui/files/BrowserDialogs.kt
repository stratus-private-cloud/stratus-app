package dev.stratus.ui.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import dev.stratus.core.cast.clockOf
import dev.stratus.core.dav.DavResource
import dev.stratus.core.files.BrowserController
import dev.stratus.core.files.Confirmation
import dev.stratus.core.share.ShareLife
import dev.stratus.ui.backup.size
import dev.stratus.ui.dateTime
import dev.stratus.ui.mapUri
import dev.stratus.ui.wallClock

@Composable
internal fun DeleteDialog(target: DavResource, controller: BrowserController) {
    AlertDialog(
        onDismissRequest = controller::dismiss,
        title = { Text("Delete ${target.name}?") },
        text = { Text(if (controller.trash) "It is destroyed now and cannot be restored." else WHERE_DELETED_GOES) },
        confirmButton = { TextButton(onClick = controller::confirmDelete) { Text("Delete") } },
        dismissButton = { TextButton(onClick = controller::dismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun DeleteSeveralDialog(targets: List<DavResource>, controller: BrowserController) {
    AlertDialog(
        onDismissRequest = controller::dismiss,
        title = { Text("Delete ${targets.size} items?") },
        text = { Text(WHERE_DELETED_GOES) },
        confirmButton = { TextButton(onClick = controller::confirmDeleteSeveral) { Text("Delete") } },
        dismissButton = { TextButton(onClick = controller::dismiss) { Text("Cancel") } },
    )
}

// What deleting means depends on the server, and the app only knows a Stratus
// by its sections, so it says both rather than guessing.
private const val WHERE_DELETED_GOES =
    "On a Stratus this goes to the trash. On other servers it cannot be undone."

@Composable
internal fun RenameDialog(target: DavResource, controller: BrowserController) {
    var name by remember(target.path) { mutableStateOf(target.name) }
    AlertDialog(
        onDismissRequest = controller::dismiss,
        title = { Text("Rename") },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true)
        },
        confirmButton = {
            TextButton(onClick = { controller.confirmRename(name) }) { Text("Rename") }
        },
        dismissButton = { TextButton(onClick = controller::dismiss) { Text("Cancel") } },
    )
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
        add("Taken" to info?.taken?.let(::wallClock))
        add("Dimensions" to info?.let { i -> i.width?.let { w -> i.height?.let { h -> "$w × $h" } } })
        add("Duration" to info?.durationMs?.let { clockOf(it / 1000) })
        add("Camera" to info?.camera)
        add("Type" to (if (target.isDirectory) "Folder" else target.contentType))
        target.size?.takeIf { !target.isDirectory }?.let { add("Size" to "${size(it)} ($it bytes)") }
        add("Modified" to target.lastModifiedEpochMs?.let(::dateTime))
        add("ETag" to target.etag)
        add("Path" to target.path)
        add("Stored at" to target.source)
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
                        info?.place?.let { Fact("Place", it) }
                        if (latitude != null && longitude != null) {
                            Fact("Location", "${coordinate(latitude)}, ${coordinate(longitude)}")
                        }
                    }
                }
                if (latitude != null && longitude != null) {
                    TextButton(
                        // No maps app is a phone that cannot open it, not a crash.
                        onClick = { runCatching { uris.openUri(mapUri(latitude, longitude)) } },
                    ) { Text("Open in maps") }
                }
            }
        },
        confirmButton = { TextButton(onClick = controller::dismiss) { Text("Close") } },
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
        title = { Text("Share \"${target.name}\"") },
        text = {
            Text(
                "Anyone with the link can open it, without signing in" +
                    (if (target.isDirectory) ", and everything inside it" else "") + ".\n\n" +
                    "There is no list of what you have shared and no way to withdraw one link: " +
                    "changing your password withdraws them all. Renaming this breaks its link.",
            )
        },
        confirmButton = {
            Column {
                for (life in ShareLife.entries) {
                    TextButton(onClick = { controller.confirmShare(life) }) { Text(label(life)) }
                }
            }
        },
        dismissButton = { TextButton(onClick = controller::dismiss) { Text("Cancel") } },
    )
}

private fun label(life: ShareLife) = when (life) {
    ShareLife.ADay -> "For a day"
    ShareLife.AWeek -> "For a week"
    ShareLife.AMonth -> "For a month"
    ShareLife.Forever -> "Until I change my password"
}
