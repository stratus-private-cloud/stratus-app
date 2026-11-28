package dev.stratus.ui.backup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.stratus.core.backup.AttentionReason
import dev.stratus.core.backup.BackupState
import dev.stratus.core.backup.Freeable
import dev.stratus.core.backup.PendingUpload
import dev.stratus.core.backup.WaitingReason
import dev.stratus.core.session.Freeing
import dev.stratus.ui.ActionRow
import dev.stratus.ui.Footnote
import dev.stratus.ui.Glyph
import dev.stratus.ui.NavRow
import dev.stratus.ui.Page
import dev.stratus.ui.Rule
import dev.stratus.ui.Section
import dev.stratus.ui.SwitchRow

/**
 * Whether the backup is working, and what it has been told to do.
 *
 * Both, on one screen, which is the opposite of how this was split before
 * (stratus-app#137): the status was here and the settings were under Server,
 * so finding out that nothing was queued and finding out that no folder was
 * ticked were two screens in different parts of the app. The question the
 * answer belongs to is the same question.
 */
@Composable
fun BackupScreen(
    state: BackupState,
    failures: List<PendingUpload>,
    /** How many folders feed it, which is also whether it is on (stratus-app#131). */
    chosenFolders: Int,
    onChooseFolders: () -> Unit,
    onlyOnWifi: Boolean,
    onOnlyOnWifi: (Boolean) -> Unit,
    onBackUpNow: (() -> Unit)?,
    /** Forgets what is settled and starts a pass (stratus-app#126), once confirmed. */
    onCheckAgain: () -> Unit,
    freeing: Freeing,
    /** Looks for what the server holds byte for byte (stratus-app#270); null where nothing can be freed. */
    onFreeUp: (() -> Unit)?,
    onTrash: () -> Unit,
    onDismissFreeing: () -> Unit,
    onClose: () -> Unit,
) {
    var checking by remember { mutableStateOf(false) }
    Page("Backup", onBack = onClose) {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(oneLine(state), style = MaterialTheme.typography.titleMedium)
            Text(
                explain(state),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onBackUpNow != null) {
                Button(onClick = onBackUpNow, Modifier.padding(top = 8.dp)) { Text("Back up now") }
            }
        }
        Rule()

        Section("Settings") {
            NavRow(Glyph.FOLDERS, "Folders", folders(chosenFolders), onClick = onChooseFolders)
            SwitchRow(Glyph.WIFI, "Only back up on wifi", checked = onlyOnWifi, onChange = onOnlyOnWifi)
            if (chosenFolders > 0) {
                ActionRow(
                    Glyph.BACKUP,
                    "Check everything again",
                    "Sends whatever the server is missing, from the whole library.",
                    onClick = { checking = true },
                )
            }
        }
        Footnote(
            "A camera roll is the one thing on a phone big enough to matter on a " +
                "data plan. With this on, a pass on mobile data still looks for new " +
                "photographs and queues them — it just waits for wifi to send them.",
        )

        if (onFreeUp != null && chosenFolders > 0) {
            Rule()
            Section("Space on this phone") {
                val hashing = freeing as? Freeing.Checking
                ActionRow(
                    Glyph.DELETE,
                    "Free up space",
                    if (hashing == null) {
                        "Moves to the phone's trash what the server holds byte for byte."
                    } else {
                        "Checking ${size(hashing.done)} of ${size(hashing.of)}…"
                    },
                    onClick = { if (hashing == null) onFreeUp() },
                )
            }
        }

        // The failures, with what the server said about each. A count on its
        // own tells somebody they have a problem and nothing about which one.
        if (failures.isNotEmpty()) {
            Rule()
            Section("Will not upload") {
                failures.take(20).forEach { failure ->
                    ListItem(
                        headlineContent = { Text(failure.path.substringAfterLast('/')) },
                        supportingContent = { Text(failure.lastError ?: "no reason given") },
                    )
                }
            }
        }
    }

    when (freeing) {
        is Freeing.Found -> AlertDialog(
            onDismissRequest = onDismissFreeing,
            title = { Text(if (freeing.freeable.localIds.isEmpty()) "Nothing to free" else "Free up space?") },
            text = { Text(found(freeing.freeable)) },
            confirmButton = {
                if (freeing.freeable.localIds.isNotEmpty()) {
                    TextButton(onClick = onTrash) { Text("Move to trash") }
                } else {
                    TextButton(onClick = onDismissFreeing) { Text("OK") }
                }
            },
            dismissButton = if (freeing.freeable.localIds.isNotEmpty()) {
                { TextButton(onClick = onDismissFreeing) { Text("Cancel") } }
            } else {
                null
            },
        )
        Freeing.Failed -> AlertDialog(
            onDismissRequest = onDismissFreeing,
            title = { Text("Could not check") },
            text = { Text("The server could not be asked, so nothing was offered. Try again when it is reachable.") },
            confirmButton = { TextButton(onClick = onDismissFreeing) { Text("OK") } },
        )
        else -> Unit
    }

    if (checking) {
        AlertDialog(
            onDismissRequest = { checking = false },
            title = { Text("Check everything again?") },
            // What it costs, and the one surprise in it: a photograph deleted
            // on the server on purpose is missing there too.
            text = {
                Text(
                    "Every photograph in the folders you chose is compared with the " +
                        "server again, and whatever is not there is sent — including " +
                        "any you deleted on the server on purpose. With a large library " +
                        "that is a long pass.",
                )
            },
            confirmButton = {
                TextButton(onClick = { onCheckAgain(); checking = false }) { Text("Check again") }
            },
            dismissButton = { TextButton(onClick = { checking = false }) { Text("Cancel") } },
        )
    }
}

/** What was found, said before anything moves. */
internal fun found(freeable: Freeable): String {
    val n = freeable.localIds.size
    if (n == 0) {
        return if (freeable.unverifiable > 0) {
            "This server does not say what it stored, so nothing on the phone can be proved to be on it."
        } else {
            "Nothing on this phone is on the server byte for byte yet."
        }
    }
    return (if (n == 1) "1 photograph or video" else "$n photographs and videos") +
        ", ${size(freeable.bytes)}, are on the server byte for byte. They go to the phone's " +
        "trash, where they can be restored for 30 days. Deleting them on the server later " +
        "deletes the only copy."
}

/** What the Folders row says underneath itself, and nothing is said as nothing. */
internal fun folders(chosen: Int): String = when (chosen) {
    0 -> "None chosen, so nothing is backed up"
    1 -> "1 folder"
    else -> "$chosen folders"
}

/**
 * The sentence under the headline, and the one that has to be different for a
 * pause that ends itself and one that does not.
 */
internal fun explain(state: BackupState): String = when (state) {
    BackupState.NeverRun ->
        "Choose a folder below and photographs will start going to your server."

    is BackupState.Idle ->
        "Nothing is waiting."

    is BackupState.Working ->
        "Sending one at a time, newest first."

    is BackupState.Waiting -> when (state.reason) {
        WaitingReason.ForTheNextPass ->
            "Waiting for the next pass. Nothing is wrong; the phone decides when."
        WaitingReason.ForWifi ->
            "Waiting for wifi. New photographs are queued as they are taken; " +
                "they go the moment you are on wifi, or turn off \"only back " +
                "up on wifi\" below."
        WaitingReason.ForARetry ->
            "Something did not go through and will be tried again by itself. " +
                "Nothing needs doing."
        WaitingReason.InTheSystemsHands ->
            "Sending in the background. The phone decides when it finishes, " +
                "and will carry on with the app closed."
    }

    is BackupState.NeedsYou -> when (val reason = state.reason) {
        is AttentionReason.TheLibraryIsNotReadable ->
            "Stratus has no permission to read your photographs, so nothing can " +
                "be backed up. Granting it in Settings is all this needs."

        // The one that must not read like a pause: it will not fix itself.
        is AttentionReason.SomethingWillNotSend ->
            "This will not be retried on its own." +
                (reason.detail?.let { " The server said: $it" } ?: "")
    }
}
