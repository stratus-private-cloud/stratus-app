package dev.stratus.ui.backup

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.stratus.core.backup.BackupState
import dev.stratus.core.i18n.plural
import dev.stratus.core.i18n.t

/**
 * One line, always visible, above whatever else is on screen.
 *
 * A strip rather than a screen on its own because "is my backup working?" is
 * asked far more often than it is investigated, and an answer costing a
 * navigation is one nobody checks until they already distrust the app.
 */
@Composable
fun BackupStrip(state: BackupState, onOpen: () -> Unit) {
    // Colour carries the same distinction the type does: something that will
    // resolve itself must not look like something that will not.
    val background = when (state) {
        is BackupState.NeedsYou -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }

    Surface(color = background, modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(oneLine(state), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

internal fun oneLine(state: BackupState): String = when (state) {
    BackupState.NeverRun -> t("Backup has not run yet")

    is BackupState.Idle ->
        if (state.uploaded > 0) {
            plural(state.uploaded, "Backed up {0} photograph", "Backed up {0} photographs")
        } else {
            t("Everything is backed up")
        }

    is BackupState.Working ->
        t("Backing up — {0} to go", state.left) + (state.current?.let { ": ${it.substringAfterLast('/')}" } ?: "")

    is BackupState.Waiting ->
        if (state.reason == dev.stratus.core.backup.WaitingReason.ForWifi) {
            // The one waiting reason worth naming in a line this short: it is
            // the only one somebody can do something about from here.
            t("{0} waiting for wifi, {1}", state.left, size(state.bytesLeft))
        } else {
            t("{0} waiting, {1}", state.left, size(state.bytesLeft))
        }

    is BackupState.NeedsYou -> when (state.reason) {
        is dev.stratus.core.backup.AttentionReason.TheLibraryIsNotReadable ->
            t("Stratus cannot read your photographs")
        is dev.stratus.core.backup.AttentionReason.SomethingWillNotSend ->
            plural(state.affected, "{0} photograph will not upload", "{0} photographs will not upload")
    }
}

internal fun size(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024 * 1024 * 1024 -> "${bytes / (1024 * 1024)} MB"
    else -> "${bytes / (1024 * 1024 * 1024)} GB"
}
