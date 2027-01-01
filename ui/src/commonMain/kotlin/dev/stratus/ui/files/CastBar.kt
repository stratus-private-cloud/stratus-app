package dev.stratus.ui.files

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.stratus.core.cast.CastController
import dev.stratus.core.cast.CastDevice
import dev.stratus.core.cast.CastState
import dev.stratus.core.i18n.t
import dev.stratus.ui.Glyph
import dev.stratus.ui.Symbol
import dev.stratus.ui.decodePicture

/**
 * Everything casting has to say, which is a warning, a list of screens, or what
 * is playing.
 */
@Composable
internal fun CastBar(cast: CastController) {
    val state by cast.state.collectAsState()
    val devices by cast.devices.collectAsState()

    when (val here = state) {
        CastState.Idle -> {}

        is CastState.Playing -> CastControls(cast, here)

        // Told rather than refused: a pin is only consulted when the system's
        // own check fails, so a server given a real certificate since would be
        // warned about for nothing.
        is CastState.CertificateIsOnlyTrustedHere -> AlertDialog(
            onDismissRequest = cast::stop,
            title = { Text(t("A television cannot check this certificate")) },
            text = {
                Text(
                    t("You accepted this server's certificate on this phone, and nothing else " +
                        "vouches for it. A television has nobody to ask, so it will most likely " +
                        "fetch nothing and sit there.\n\n" +
                        "What fixes it: a certificate from a real authority — Let's Encrypt is " +
                        "free — or reaching the server over plain http on your own network."),
                )
            },
            confirmButton = { TextButton(onClick = cast::goOnAnyway) { Text(t("Cast anyway")) } },
            dismissButton = { TextButton(onClick = cast::stop) { Text(t("Cancel")) } },
        )

        CastState.TheServerDoesNotDoLinks -> AlertDialog(
            onDismissRequest = cast::stop,
            title = { Text(t("This server cannot hand a link to a television")) },
            text = {
                Text(
                    t("A Chromecast fetches the file itself and cannot sign in, so it needs a link " +
                        "that carries its own permission. Stratus makes those; this server does not."),
                )
            },
            confirmButton = { TextButton(onClick = cast::stop) { Text(t("Close")) } },
        )

        is CastState.ScreenCannotPlay -> AlertDialog(
            onDismissRequest = cast::stop,
            title = { Text(t("{0} cannot play this", here.device.name)) },
            text = {
                Text(
                    t(
                        "It lists what it plays, and none of it is what there is to send: {0}.",
                        here.offered.joinToString(t(" or ")),
                    ),
                )
            },
            confirmButton = { TextButton(onClick = cast::stop) { Text(t("Close")) } },
        )

        is CastState.ScreenFailed -> AlertDialog(
            onDismissRequest = cast::stop,
            title = { Text(t("{0} did not play it", here.device.name)) },
            text = { Text(here.reason) },
            confirmButton = { TextButton(onClick = cast::stop) { Text(t("Close")) } },
        )

        CastState.TheServerDidNotAnswer -> AlertDialog(
            onDismissRequest = cast::stop,
            title = { Text(t("The server did not answer")) },
            text = { Text(t("It may be restarting or out of reach. Try again in a moment.")) },
            confirmButton = { TextButton(onClick = cast::stop) { Text(t("Close")) } },
        )

        is CastState.Choosing -> AlertDialog(
            onDismissRequest = cast::stop,
            title = { Text(t("Cast \"{0}\"", here.item.title)) },
            text = {
                Column {
                    if (devices.isEmpty()) {
                        Text(t("Looking for screens on this network…"))
                    } else {
                        for (device in devices) {
                            TextButton(onClick = { cast.playOn(device) }) { ScreenName(cast, device) }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = cast::stop) { Text(t("Cancel")) } },
        )
    }
}

/**
 * A screen's name, with its own picture of itself in front where it has one
 * -- which is how somebody tells two televisions apart before they have read
 * either name. Fetched once per address by the caster; until it arrives, and
 * for a screen with none -- every Chromecast, whose SDK hands over no icon --
 * a television glyph holds the same square, so the names stay in a column.
 */
@Composable
private fun ScreenName(cast: CastController, device: CastDevice) {
    val picture by produceState<ImageBitmap?>(null, device) {
        value = cast.iconOf(device)?.let(::decodePicture)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            val drawn = picture
            if (drawn != null) {
                Image(drawn, contentDescription = null, modifier = Modifier.size(32.dp))
            } else {
                Symbol(Glyph.SCREEN)
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(device.name)
    }
}
