package dev.stratus.ui.signin

import dev.stratus.core.i18n.t
import dev.stratus.core.net.AddressProblem
import dev.stratus.core.signin.SignInFailure

/**
 * Failures in words, and the only reason the failure type is as detailed as it
 * is: each of these suggests a different next move.
 */
internal fun explain(reason: SignInFailure): String = when (reason) {
    is SignInFailure.Unreachable ->
        t("Could not reach {0}. Check the address, and that this device is on the same network.", reason.host)

    is SignInFailure.WrongCredentials ->
        t("{0} did not accept that username and password.", reason.host)

    // The distinction that earns its keep: a server is there, so the address is
    // right and only the path is wrong. Telling somebody to check the address
    // here would send them looking in the wrong place. The second sentence is
    // the one that helps, and it is only true in the second case: a server that
    // answers something -- a web page, a 405 -- at the address somebody typed is
    // usually one whose files are published somewhere else entirely.
    is SignInFailure.NotWebDav -> {
        val paths = reason.tried.joinToString(t(" or ")) { it.path }
        if (reason.tried.all { it.status == 404 }) {
            t("Nothing is published at {0} on {1}. Type the full path to your files.", paths, reason.origin)
        } else {
            t(
                "{0} answered, but there is no WebDAV at {1}. A server's WebDAV " +
                    "address is often not the one its web interface shows -- type the full path it documents.",
                reason.origin, paths,
            )
        }
    }

    is SignInFailure.CertificateRefused ->
        t("Cancelled. Nothing was sent to {0}.", reason.hostPort)

    is SignInFailure.PlaintextRefused ->
        t("Cancelled. Nothing was sent to {0}.", reason.host)

    SignInFailure.UsernameUnusable ->
        t("A username cannot contain a colon.")

    is SignInFailure.Address -> when (val problem = reason.problem) {
        AddressProblem.Empty -> t("Type the address of your server.")
        is AddressProblem.UnknownScheme -> t("{0} is not an address this app can open.", problem.typed)
        is AddressProblem.BadPort -> t("\"{0}\" is not a port number.", problem.typed)
        AddressProblem.CredentialsInUrl -> t("Put the username and password in their own fields, not in the address.")
        AddressProblem.QueryOrFragment -> t("That looks like a link to a page. Use the address of the server itself.")
        is AddressProblem.NotAHost -> t("\"{0}\" is not an address.", problem.typed)
    }
}
