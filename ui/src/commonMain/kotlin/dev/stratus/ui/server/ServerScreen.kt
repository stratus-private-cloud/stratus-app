package dev.stratus.ui.server

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.stratus.core.calendars.CalendarSetup
import dev.stratus.core.i18n.t
import dev.stratus.core.server.Server
import dev.stratus.ui.ActionRow
import dev.stratus.ui.FactRow
import dev.stratus.ui.Glyph
import dev.stratus.ui.Page
import dev.stratus.ui.Rule
import dev.stratus.ui.Section

/**
 * The server, and nothing that merely happens to involve it.
 *
 * One server (stratus-app#131), so there is no list and no "add another". What
 * this screen lost in stratus-app#137 is everything about the backup: which
 * folders feed it and whether it may spend mobile data are questions about the
 * backup, and they are under Backup.
 */
@Composable
fun ServerScreen(
    server: Server,
    onSignOut: () -> Unit,
    /** Opens the sign-in form on this server, filled in, to change any of it. */
    onEdit: () -> Unit,
    /** What this phone's calendars and contacts would be handed to; null hides the row. */
    calendars: CalendarSetup?,
    onCalendars: (CalendarSetup) -> Unit,
    onClose: () -> Unit,
) {
    var signingOut by remember { mutableStateOf(false) }

    Page(t("Server"), onBack = onClose) {
        Section(t("Signed in")) {
            FactRow(Glyph.ADDRESS, t("Address"), server.baseUrl)
            FactRow(Glyph.USERNAME, t("Username"), server.username)
        }
        Rule()

        ActionRow(
            Glyph.EDIT,
            t("Edit server"),
            t("The sign-in form again, filled in. The backup record is kept."),
            onClick = onEdit,
        )
        calendars?.let { setup ->
            ActionRow(
                Glyph.EVENT,
                t("Calendars and contacts"),
                when (setup) {
                    is CalendarSetup.Davx5 -> t("Opens DAVx⁵ with this server, the user and the password filled in.")
                    is CalendarSetup.Page -> t("Opens the server's page that sets up this phone's own accounts.")
                },
                onClick = { onCalendars(setup) },
            )
        }
        // "Sign out" and not "Remove": with one server there is nothing to
        // remove it from, and what it costs is said in the dialog rather than
        // guessed at from the word.
        ActionRow(
            Glyph.SIGN_OUT,
            t("Sign out"),
            t("Forgets the password and what has been backed up here."),
            onClick = { signingOut = true },
        )
    }

    if (signingOut) {
        AlertDialog(
            onDismissRequest = { signingOut = false },
            title = { Text(t("Sign out of {0}?", server.baseUrl)) },
            // What it actually costs, rather than a generic are-you-sure. The
            // cache is rebuildable by walking the server, which is the whole
            // point of how it was designed -- but that walk is not free.
            text = {
                Text(
                    t("The password is forgotten and so is the record of what has " +
                        "already been backed up there. Nothing is lost on the server, but " +
                        "signing in again means looking through all of it once more to " +
                        "work out what is already there."),
                )
            },
            confirmButton = {
                TextButton(onClick = { onSignOut(); signingOut = false }) { Text(t("Sign out")) }
            },
            dismissButton = { TextButton(onClick = { signingOut = false }) { Text(t("Cancel")) } },
        )
    }
}
