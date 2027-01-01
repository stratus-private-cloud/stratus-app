package dev.stratus.ui.files

import dev.stratus.core.dav.DavError
import dev.stratus.core.files.BrowserFailure
import dev.stratus.core.i18n.t

internal fun explain(failure: BrowserFailure): String = when (failure) {
    // The one that has to be said in these words. A generic error here reads as a
    // broken app rather than a server that cannot do this yet.
    is BrowserFailure.RenameNeedsAnEmptyFolder ->
        t(
            "The server cannot yet rename a folder that has anything in it, so " +
                "\"{0}\" has to stay as it is for now.",
            failure.name,
        )

    is BrowserFailure.Transfer -> t("Could not fetch {0}.", failure.name)

    BrowserFailure.TheServerDoesNotDoLinks ->
        t(
            "This server does not understand shared links, so there is nothing to send. " +
                "Stratus does; most other WebDAV servers do not.",
        )
    // The dead end worth naming: some servers show a folder they will not let
    // anybody list, because what is inside lives under a longer path. Left as
    // "the server answered 405" it reads as the app being broken.
    is BrowserFailure.Listing -> when (failure.error) {
        is DavError.MethodNotAllowed ->
            t("This server will not list this folder. It may keep what is inside under a longer path.")

        else -> describe(failure.error)
    }
    is BrowserFailure.Operation -> describe(failure.error)

    is BrowserFailure.Unreachable ->
        if (failure.timedOut) {
            t("The server did not answer in time. It may be busy or stuck.")
        } else {
            t("Could not reach the server. It may be switched off, or this phone may have no network.")
        }
}

internal fun describe(error: DavError): String = when (error) {
    is DavError.Unauthorized -> t("The server no longer accepts this sign-in.")
    is DavError.Forbidden -> t("Not allowed.")
    is DavError.NotFound -> t("That is no longer there.")
    is DavError.MethodNotAllowed -> t("The server does not allow that here.")
    is DavError.AlreadyExists -> t("There is already something there.")
    is DavError.Conflict -> t("The server refused: {0}", error.detail)
    is DavError.PreconditionFailed -> t("Something else changed it first.")
    is DavError.Malformed -> t("The server's answer could not be read.")
    is DavError.Unexpected -> t("The server answered {0}.", error.status)
}
