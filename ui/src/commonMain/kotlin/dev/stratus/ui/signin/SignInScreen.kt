package dev.stratus.ui.signin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.stratus.core.i18n.t
import dev.stratus.core.signin.PlaintextReason
import dev.stratus.core.signin.Question
import dev.stratus.core.signin.SignInForm
import dev.stratus.core.signin.SignInState

/**
 * The screen, and nothing but the screen.
 *
 * Every decision behind it lives in `:core`, where a JVM test can reach it. What
 * is here is a `when` over a sealed type, which the compiler keeps exhaustive.
 */
@Composable
fun SignInScreen(
    state: SignInState,
    onSubmit: (SignInForm) -> Unit,
    onAnswer: (Question, Boolean) -> Unit,
    /** A server being edited, whose details the form starts from (stratus-app#87). */
    initial: SignInForm? = null,
    /** Leaves without changing anything; null when there is nowhere to go back to. */
    onBack: (() -> Unit)? = null,
) {
    var address by remember(initial) { mutableStateOf(initial?.address ?: "") }
    var username by remember(initial) { mutableStateOf(initial?.username ?: "") }
    var password by remember(initial) { mutableStateOf(initial?.password ?: "") }
    var shown by remember { mutableStateOf(false) }
    val busy = state is SignInState.Probing
    val uris = LocalUriHandler.current

    Column(
        // Scrollable and padded for the keyboard: three fields and a button fit
        // on any phone until the keyboard is up, and then they do not.
        modifier = Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(if (initial != null) t("Edit server") else t("Sign in to your server"))
        if (initial == null) {
            Text(
                t(
                    "Stratus backs up to a WebDAV server you run: a Stratus server, " +
                        "Nextcloud or any other. Type its address, user name and password.",
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { uris.openUri(PROJECT) }, enabled = !busy) { Text(t("About Stratus")) }
                // Somebody with no server yet, and a store reviewer, can see the
                // app work before deciding anything. It holds nothing of theirs.
                TextButton(
                    onClick = {
                        address = DEMO_ADDRESS
                        username = DEMO_USERNAME
                        password = DEMO_PASSWORD
                    },
                    enabled = !busy,
                ) { Text(t("Try the demo")) }
            }
        }

        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text(t("Server address")) },
            // Whatever their browser shows them is a good enough answer.
            placeholder = { Text("stratus.example.com") },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text(t("Username")) },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text(t("Password")) },
            visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { shown = !shown }, enabled = !busy) {
                    Text(if (shown) t("Hide") else t("Show"))
                }
            },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onSubmit(SignInForm(address, username, password)) },
                enabled = !busy && address.isNotBlank() && username.isNotBlank(),
            ) {
                Text(if (initial != null) t("Save") else t("Sign in"))
            }
            if (onBack != null) TextButton(onClick = onBack, enabled = !busy) { Text(t("Cancel")) }
        }

        if (busy) CircularProgressIndicator()
        if (state is SignInState.Failed) Text(explain(state.reason))
        if (initial == null && address == DEMO_ADDRESS) {
            Text(
                t("The demo is open to anyone and emptied every hour. Do not back up anything of yours to it."),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    if (state is SignInState.Asking) {
        when (val question = state.question) {
            is Question.AcceptPlaintext -> AlertDialog(
                onDismissRequest = { onAnswer(question, false) },
                title = { Text(t("This connection is not encrypted")) },
                text = { Text(plaintextWarning(question)) },
                confirmButton = {
                    TextButton(onClick = { onAnswer(question, true) }) { Text(t("Send anyway")) }
                },
                dismissButton = {
                    TextButton(onClick = { onAnswer(question, false) }) { Text(t("Cancel")) }
                },
            )

            // The fingerprint is the whole question, so it is the whole dialog:
            // there is nothing to decide here except whether it matches what the
            // server prints, and a paragraph of reassurance would only crowd it.
            is Question.AcceptCertificate -> AlertDialog(
                onDismissRequest = { onAnswer(question, false) },
                title = { Text(t("Nothing vouches for this certificate")) },
                text = { Text(certificateWarning(question)) },
                confirmButton = {
                    TextButton(onClick = { onAnswer(question, true) }) { Text(t("It matches")) }
                },
                dismissButton = {
                    TextButton(onClick = { onAnswer(question, false) }) { Text(t("Cancel")) }
                },
            )
        }
    }
}

private const val PROJECT = "https://stratus-private-cloud.github.io/"

// The public demo (stratus-backend#492 fixed its password so this can be
// written down).
private const val DEMO_ADDRESS = "stratus-demo.dropdatabase.es"
private const val DEMO_USERNAME = "demo"
private const val DEMO_PASSWORD = "stratus-private-cloud"

private fun certificateWarning(question: Question.AcceptCertificate): String =
    t(
        "{0} presented a certificate no authority on this device " +
            "vouches for, which is normal for a server you run yourself and is also what " +
            "somebody intercepting the connection would look like.\n\n" +
            "Accept it only if this matches what your server prints:\n\n{1}",
        question.hostPort, question.fingerprint,
    )

private fun plaintextWarning(question: Question.AcceptPlaintext): String {
    val lead = when (question.reason) {
        PlaintextReason.Typed -> t("You asked for an http address.")
        PlaintextReason.HttpsUnreachable -> t("{0} does not answer over https.", question.host)
    }
    return t(
        "{0} Your password would be sent in clear text, readable by anyone " +
            "between this phone and the server. On your own network that may be fine. " +
            "You will only be asked this once for {1}.",
        lead, question.host,
    )
}
