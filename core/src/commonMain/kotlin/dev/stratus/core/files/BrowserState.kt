package dev.stratus.core.files

import dev.stratus.core.dav.DavError
import dev.stratus.core.dav.DavResource
import dev.stratus.core.dav.MediaInfo

data class BrowserState(
    val path: String = "/",
    val entries: List<DavResource> = emptyList(),
    val busy: Boolean = false,
    /** Files on their way to the phone, counted apart from [busy] so a listing that ends does not hide them. */
    val transfers: Int = 0,
    val failure: BrowserFailure? = null,
    val pending: Confirmation? = null,
    val viewing: Viewing? = null,
    /** The paths ticked for deleting together; empty is not selecting at all. */
    val selected: Set<String> = emptySet(),
    /** A timeline's months as far as it has been scrolled, newest first; [entries] is them end to end. */
    val months: List<TimelineMonth> = emptyList(),
    /** Whether a timeline has older months it has not loaded yet. */
    val more: Boolean = false,
    /**
     * How many times something was changed on the server from here, so that
     * a list this controller does not keep -- the search's -- knows to ask
     * again (stratus-app#374).
     */
    val changes: Int = 0,
    /** The years a timeline has anything in, newest first, to jump to (stratus-app#331). */
    val years: List<Int> = emptyList(),
    /** The year a timeline was started from, where somebody jumped to one; null is the newest. */
    val from: Int? = null,
    /** Files picked by hand on their way into this folder, drawn above what is in it (stratus-app#127). */
    val uploads: List<HandUpload> = emptyList(),
    /** Where the last deletion put back from the trash landed, to be said (stratus-app#179). */
    val restored: String? = null,
    /** How a folder's rows are ordered, which stays as somebody walks (stratus-app#328). */
    val order: ListingOrder = ListingOrder(),
    /** What a name has to contain to be listed, for the folder on screen alone; empty lists everything. */
    val filter: String = "",
)

/** What a listing is ordered by. Folders stay first whichever it is, as the web's listing keeps them. */
enum class SortBy { Name, Size, Date }

data class ListingOrder(val by: SortBy = SortBy.Name, val descending: Boolean = false)

/** One month of a timeline: the collection it was listed from, and its files. */
data class TimelineMonth(val path: String, val entries: List<DavResource>) {
    val year: Int get() = path.trimEnd('/').substringBeforeLast('/').substringAfterLast('/').toIntOrNull() ?: 0
    val month: Int get() = path.trimEnd('/').substringAfterLast('/').toIntOrNull() ?: 0
}

/**
 * Something the app will not do without being asked twice.
 *
 * Held as state rather than left to a dialog with a mind of its own, so that
 * "does deleting ask first" is a question a test can answer.
 */
sealed interface Confirmation {
    data class Delete(val target: DavResource) : Confirmation

    /** Several at once, each its own `DELETE` and so its own line in a trash. */
    data class DeleteSeveral(val targets: List<DavResource>) : Confirmation
    data class Rename(val target: DavResource) : Confirmation

    /** A name to give a folder made in the one on screen (stratus-app#327). */
    data object NewFolder : Confirmation

    /**
     * Where [targets] are to go: a folder somebody walks to in the dialog,
     * [into], with the folders it holds to walk on from. A choice like
     * [Share], in the same slot for the same reason.
     */
    data class Place(
        val targets: List<DavResource>,
        /** Copied there, or moved. */
        val copy: Boolean,
        val into: String,
        val folders: List<DavResource> = emptyList(),
        val looking: Boolean = true,
        /** Whether [into] could not be listed, which leaves only the way back out of it. */
        val failed: Boolean = false,
    ) : Confirmation {
        /** Moving something into the folder it is already in is nothing to do. */
        val possible: Boolean get() = !looking && !failed &&
            (copy || targets.any { it.path.trimEnd('/').substringBeforeLast('/') != into.trimEnd('/') })
    }

    /**
     * Not a confirmation so much as a choice of how long, but it belongs here:
     * it is the same one-thing-at-a-time slot, and what it gives away cannot be
     * taken back either.
     */
    data class Share(val target: DavResource) : Confirmation

    /**
     * Nothing to confirm at all: what the listing already knows about one
     * entry, put up in the same slot so that only one thing is ever open.
     */
    data class Details(
        val target: DavResource,
        /** What the server's indexer read, once it has answered; null before that and where it could not. */
        val info: MediaInfo? = null,
        /** Whether that is still being asked. */
        val looking: Boolean = false,
    ) : Confirmation
}

/**
 * What went wrong, classified where the context to classify it exists.
 *
 * [RenameNeedsAnEmptyFolder] is the one that earns this type. The server answers
 * a plain 409 whether the destination's parent is missing or the folder being
 * moved still has something in it, and only the caller knows which it asked for.
 */
sealed interface BrowserFailure {
    data class Listing(val error: DavError) : BrowserFailure
    data class RenameNeedsAnEmptyFolder(val name: String) : BrowserFailure
    data class Operation(val error: DavError) : BrowserFailure
    data class Transfer(val name: String) : BrowserFailure

    /**
     * No answer at all: the server is off, the phone has no network, or it
     * accepted the connection and then said nothing until the timeout.
     *
     * Its own case rather than a [DavError], because nothing reached the
     * WebDAV layer to be an error in it -- and until it had one, a server
     * switched off while somebody browsed was an exception out of a coroutine,
     * which is a crash (stratus-app#78).
     */
    data class Unreachable(val timedOut: Boolean) : BrowserFailure

    /**
     * The link was signed and the server did not know what it was.
     *
     * A signed link is Stratus's, and this app works against any WebDAV server,
     * so this is the ordinary answer from the others rather than a fault.
     */
    data object TheServerDoesNotDoLinks : BrowserFailure
}
