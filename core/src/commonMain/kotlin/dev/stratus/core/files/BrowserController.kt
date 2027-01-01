package dev.stratus.core.files

import dev.stratus.core.backup.MOST_COPIES
import dev.stratus.core.backup.copyName
import dev.stratus.core.dav.DavClient
import dev.stratus.core.dav.DavError
import dev.stratus.core.dav.DavResource
import dev.stratus.core.share.ShareLife
import dev.stratus.core.share.LinkAnswer
import dev.stratus.core.share.Sharing
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.exhausted
import io.ktor.utils.io.readRemaining
import kotlinx.io.Sink
import kotlinx.io.readByteArray

/**
 * Walking the tree, and the things that can be done to what is in it.
 *
 * Every verb here is standard WebDAV, so this works against any server: browse
 * is PROPFIND, download is GET, rename and move are MOVE, copy is COPY, a new
 * folder is MKCOL and delete is DELETE. The limits
 * come with them, and the one that shows is renaming a folder with anything in
 * it -- refused by Stratus today, and said so in those words rather than as a
 * generic failure that reads like a broken app.
 */
class BrowserController(
    private val dav: DavClient,
    private val handoff: FileHandoff,
    private val scope: CoroutineScope,
    private val sharing: Sharing? = null,
    /**
     * The folder this browser cannot climb out of: `/` for the whole server,
     * or a section's collection on a Stratus, such as `/music/`.
     */
    val floor: String = "/",
    /**
     * A Stratus's `photos/` or `videos/`, drawn as one scroll of months
     * rather than walked a year and a month at a time -- the web's gallery.
     * It is still the same collections listed with `PROPFIND`, a month per
     * request as the scroll reaches it, because the server refuses
     * `Depth: infinity`.
     */
    val timeline: Boolean = false,
    /** What has been picked to upload into the folder on screen (stratus-app#127); null where nothing can be. */
    private val uploads: HandUploads? = null,
    /**
     * A Stratus's trash (stratus-app#179): a deletion is put back with a
     * `MOVE` to where it was taken from and destroyed with a `DELETE`, the
     * web page's two buttons as WebDAV verbs (stratus-backend#602), and
     * nothing in it is renamed, shared or selected.
     */
    val trash: Boolean = false,
) {
    /** The originals the viewer has downloaded, so swiping back is not another download (stratus-app#238). */
    private val originals = KeptOriginals()

    /**
     * Whether folders are made and things moved here: the tree somebody
     * keeps, and not a collection the server generates, which refuses both.
     */
    val writes: Boolean get() = !trash && !timeline && (floor == "/" || floor == STRATUS_HOME)

    /** Whether there is anybody to share through, which the row menu asks. */
    val canShare: Boolean get() = sharing?.offered == true

    private val mutable = MutableStateFlow(BrowserState())
    val state: StateFlow<BrowserState> = mutable.asStateFlow()

    /**
     * The folders listed last, newest last: going back to one draws what was
     * there at once and asks again behind it, where it used to wait on the
     * whole `PROPFIND` with the folder just left still on screen
     * (stratus-app#319). Not for a timeline, which keeps its own months.
     */
    private val listed = LinkedHashMap<String, List<DavResource>>()

    /** The folder on screen as it was listed, which [BrowserState.entries] is an arrangement of. */
    private var raw = emptyList<DavResource>()

    private var running: Job? = null
    private var arranging: Job? = null
    private var choosing: Job? = null
    private var watching: Job? = null
    private var watched: String? = null

    /**
     * Lists where the browser is, except that a Stratus rooted at its origin
     * opens on `files/`: the origin there is a list of generated collections,
     * and the tree somebody came for is one level down.
     *
     * Asked once, and a server that cannot be asked is not a Stratus: the
     * listing that follows is what reports it unreachable.
     */
    fun start() {
        running?.cancel()
        mutable.value = mutable.value.copy(busy = true, failure = null, pending = null)
        running = scope.launch {
            var path = mutable.value.path
            if (path == "/" && floor != "/") {
                path = floor
            } else if (path == "/" && dav.isStratusAtOrigin()) {
                path = STRATUS_HOME
            }
            mutable.value = mutable.value.copy(path = path)
            watch(path)
            if (timeline) openTimeline(1) else load(path)
        }
    }


    fun enter(directory: DavResource) = go(directory.path)

    /**
     * True when there was somewhere to go. The floor is the end of the line,
     * and a photograph open or a selection made is a step of its own: back
     * undoes it first.
     */
    fun goUp(): Boolean {
        if (stopViewing()) return true
        if (clearSelection()) return true
        val here = mutable.value.path.trimEnd('/')
        if (here.isEmpty() || here == floor.trimEnd('/')) return false
        go(here.substringBeforeLast('/').ifEmpty { "" } + "/")
        return true
    }

    fun refresh() = go(mutable.value.path)

    private fun go(path: String) {
        running?.cancel()
        // What the viewer kept belongs to where it was looking.
        if (path != mutable.value.path) scope.launch { originals.clear() }
        val staying = path == mutable.value.path
        // Drawn at once only in the order it was kept in; any other waits for the listing.
        val kept = listed[path.trimEnd('/')]?.takeUnless { timeline || mutable.value.order != ListingOrder() }
        if (kept != null && !staying) raw = kept
        mutable.value = mutable.value.copy(
            path = path, busy = true, failure = null, pending = null, viewing = null, selected = emptySet(),
            entries = kept?.takeUnless { staying } ?: mutable.value.entries,
            // Kept across the refresh after a restore, and dropped on the way anywhere else.
            restored = mutable.value.restored.takeIf { staying },
            // A filter is about one folder's names.
            filter = mutable.value.filter.takeIf { staying }.orEmpty(),
        )
        running = scope.launch { reload() }
        watch(path)
    }

    /**
     * Follows what is being uploaded into [path], and lists the folder again
     * whenever an upload arrives (stratus-app#127). Told rather than inferred
     * from a row leaving the queue: a small file is picked, sent and gone
     * between two looks at the queue, and the folder never learned it was there.
     */
    private fun watch(path: String) {
        val uploads = uploads ?: return
        if (timeline || (path == watched && watching?.isActive == true)) return
        watching?.cancel()
        watched = path
        mutable.value = mutable.value.copy(uploads = emptyList())
        watching = scope.launch {
            launch { uploads.into(path).collect { now -> mutable.value = mutable.value.copy(uploads = now) } }
            uploads.arrivals.drop(1).collect {
                if (running?.isActive != true) running = scope.launch { load(path) }
            }
        }
    }

    /** Takes an upload off the queue, which is how one that failed is got rid of. */
    fun cancelUpload(upload: HandUpload) {
        val uploads = uploads ?: return
        scope.launch { uploads.cancel(upload.path) }
    }

    /** What is on screen asked for again: the folder, or as many months as were loaded. */
    private suspend fun reload() {
        if (timeline) openTimeline(mutable.value.months.size) else load(mutable.value.path)
    }

    /**
     * The months that held what was just deleted or renamed, listed again and
     * put back where they were -- and nothing else (stratus-app#237). It was
     * the whole timeline again, the floor, the years and every month loaded,
     * one after another: forty listings for one photograph after a scroll of
     * three years. A month left empty goes.
     */
    private suspend fun relist(touched: List<DavResource>) {
        val parents = touched.map { it.path.trimEnd('/').substringBeforeLast('/') }.toSet()
        try {
            val months = mutable.value.months.mapNotNull { month ->
                if (month.path.trimEnd('/') !in parents) return@mapNotNull month
                val files = newestTakenFirst(dav.list(month.path, taken = true))
                files.takeIf { it.isNotEmpty() }?.let { TimelineMonth(month.path, it) }
            }
            mutable.value = mutable.value.copy(
                months = months, entries = months.flatMap { it.entries }, busy = false, viewing = null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: DavError) {
            mutable.value = mutable.value.copy(busy = false, failure = BrowserFailure.Listing(e))
        } catch (e: Exception) {
            mutable.value = mutable.value.copy(busy = false, failure = unreachable(e))
        }
    }

    /** The years not opened yet and the months of the open one not listed yet, newest first. */
    private val yearsLeft = ArrayDeque<String>()
    private val monthsLeft = ArrayDeque<String>()

    /**
     * Starts the timeline again from the newest month, and publishes it only
     * once [months] of them are in: a refresh is the same scroll with whatever
     * is new on top, not an empty screen that fills up again.
     */
    private suspend fun openTimeline(months: Int) {
        try {
            yearsLeft.clear()
            monthsLeft.clear()
            val years = newestFirst(dav.list(floor))
            val from = mutable.value.from
            yearsLeft.addAll(years.filter { from == null || (yearOf(it) ?: from) <= from })
            val loaded = mutableListOf<TimelineMonth>()
            while (loaded.size < maxOf(months, 1)) loaded += nextMonth() ?: break
            mutable.value = mutable.value.copy(
                months = loaded, entries = loaded.flatMap { it.entries }, more = moreLeft(), busy = false,
                years = years.mapNotNull(::yearOf),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: DavError) {
            mutable.value = mutable.value.copy(
                busy = false, months = emptyList(), entries = emptyList(), more = false, failure = BrowserFailure.Listing(e),
            )
        } catch (e: Exception) {
            mutable.value = mutable.value.copy(
                busy = false, months = emptyList(), entries = emptyList(), more = false, failure = unreachable(e),
            )
        }
    }

    /**
     * Starts the timeline at [year] rather than at the newest (stratus-app#331):
     * the months come strictly in turn, so 2015 was a scroll through every
     * month since. The years were already listed to open it, and the ones
     * after [year] are simply not walked; the newest year is the way back.
     */
    fun jumpTo(year: Int) {
        val now = mutable.value
        if (!timeline || year !in now.years) return
        running?.cancel()
        mutable.value = now.copy(
            from = year.takeUnless { it == now.years.first() },
            busy = true, failure = null, months = emptyList(), entries = emptyList(), selected = emptySet(), viewing = null,
        )
        running = scope.launch { openTimeline(1) }
    }

    /**
     * The next older month of the timeline, where the scroll has reached the
     * end of what is loaded. Does nothing while anything else is running --
     * the scroll asks again once that is done.
     */
    fun loadMore() {
        val now = mutable.value
        if (!timeline || !now.more || now.busy || running?.isActive == true) return
        mutable.value = now.copy(busy = true, failure = null)
        running = scope.launch {
            try {
                val month = nextMonth()
                val state = mutable.value
                mutable.value = state.copy(
                    months = if (month == null) state.months else state.months + month,
                    entries = if (month == null) state.entries else state.entries + month.entries,
                    more = moreLeft(),
                    busy = false,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: DavError) {
                // What is loaded stays: it is still true, and the month that
                // failed is still next for when somebody tries again.
                mutable.value = mutable.value.copy(busy = false, failure = BrowserFailure.Listing(e))
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(busy = false, failure = unreachable(e))
            }
        }
    }

    /**
     * Lists the next month with anything in it, opening years as they run
     * out, or null at the oldest. A collection is taken off the queue only
     * once it has been listed, so a failure leaves it next.
     */
    private suspend fun nextMonth(): TimelineMonth? {
        while (true) {
            val month = monthsLeft.firstOrNull()
            if (month == null) {
                val year = yearsLeft.firstOrNull() ?: return null
                monthsLeft.addAll(newestFirst(dav.list(year)))
                yearsLeft.removeFirst()
                continue
            }
            val files = newestTakenFirst(dav.list(month, taken = true))
            monthsLeft.removeFirst()
            if (files.isNotEmpty()) return TimelineMonth(month, files)
        }
    }

    private fun moreLeft() = yearsLeft.isNotEmpty() || monthsLeft.isNotEmpty()

    private fun yearOf(path: String) = path.trimEnd('/').substringAfterLast('/').toIntOrNull()

    /** A year's or a month's folders, which are numbers, newest first. */
    private fun newestFirst(listing: List<DavResource>) =
        listing.filter { it.isDirectory }.sortedByDescending { it.name.toIntOrNull() ?: -1 }.map { it.path }

    private suspend fun load(path: String) {
        try {
            val entries = dav.list(path).sortedForPeople()
            // Keyed without the slash a folder's address may or may not end in.
            listed.remove(path.trimEnd('/'))
            listed[path.trimEnd('/')] = entries
            while (listed.size > MOST_LISTED) listed.remove(listed.keys.first())
            raw = entries
            arrange { it.copy(busy = false) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DavError) {
            listed.remove(path.trimEnd('/'))
            raw = emptyList()
            mutable.value = mutable.value.copy(busy = false, entries = emptyList(), failure = BrowserFailure.Listing(e))
        } catch (e: Exception) {
            listed.remove(path.trimEnd('/'))
            raw = emptyList()
            // Cleared like any failed listing: the path has already moved,
            // and the previous folder's rows under this one's name would be
            // a listing of somewhere else.
            mutable.value = mutable.value.copy(busy = false, entries = emptyList(), failure = unreachable(e))
        }
    }

    /**
     * Orders the folder by [by], or turns it round when it already is: a
     * name from A, and a size or a date from the largest and the newest,
     * which is what somebody sorting by either is looking for. Done here over
     * the listing already in hand, so it works against any server and asks
     * nothing (stratus-app#328).
     */
    fun sortBy(by: SortBy) {
        val now = mutable.value.order
        val order = if (now.by == by) now.copy(descending = !now.descending) else ListingOrder(by, descending = by != SortBy.Name)
        mutable.value = mutable.value.copy(order = order)
        rearrange()
    }

    /** Lists only the names with [text] in them, whatever the case. */
    fun filter(text: String) {
        mutable.value = mutable.value.copy(filter = text)
        rearrange()
    }

    private fun rearrange() {
        if (timeline) return
        arranging?.cancel()
        arranging = scope.launch { arrange() }
    }

    /**
     * Publishes [raw] in the order and under the filter asked for, with
     * [also] applied in the same write. Asked again if either changed while
     * it was being sorted, which happens off this thread.
     */
    private suspend fun arrange(also: (BrowserState) -> BrowserState = { it }) {
        while (true) {
            val asked = mutable.value
            val entries = raw.arranged(asked.order, asked.filter)
            val now = mutable.value
            if (now.order == asked.order && now.filter == asked.filter) {
                mutable.value = also(now.copy(entries = entries))
                return
            }
        }
    }

    fun openFile(entry: DavResource) = transfer(entry) { name, type, body -> handoff.open(name, type, body) }

    fun saveFile(entry: DavResource) = transfer(entry) { name, type, body -> handoff.save(name, type, body) }

    fun sendFile(entry: DavResource) = transfer(entry) { name, type, body ->
        coroutineScope {
            val link = async { sharing?.linkFor(entry, ShareLife.AWeek) }
            handoff.send(name, type, body) { link.await() }
            link.cancel()
        }
    }

    /**
     * Opens [entry] in the app's own viewer, with the other pictures in
     * [among] either side of it -- the folder's rows, or a search's.
     */
    fun view(entry: DavResource, among: List<DavResource> = mutable.value.entries) {
        val pictures = among.filter(::isPicture)
        val at = pictures.indexOfFirst { it.path == entry.path }
        if (at < 0) return
        mutable.value = mutable.value.copy(viewing = Viewing(pictures, at), pending = null)
    }

    /** True when there was a photograph open. */
    fun stopViewing(): Boolean {
        if (mutable.value.viewing == null) return false
        mutable.value = mutable.value.copy(viewing = null)
        return true
    }

    /**
     * The file itself, not the server's rendering of it: a Stratus would make
     * a 1200-pixel JPEG, and any other server makes nothing. Outside [running]
     * on purpose -- the viewer asks for the photographs either side while one
     * is shown, and none of them is a reason to cancel a listing.
     */
    suspend fun original(entry: DavResource): Original {
        if ((entry.size ?: 0) > LARGEST_ORIGINAL) return Original.TooLarge
        val key = "${entry.path} ${entry.etag.orEmpty()}"
        originals.get(key)?.let { return Original.Bytes(it) }
        return try {
            dav.read(entry.path) { channel ->
                // One byte over the ceiling is how a server that reported no
                // size, or the wrong one, is caught without reading the rest.
                val bytes = channel.readRemaining(LARGEST_ORIGINAL + 1).readByteArray()
                if (bytes.size > LARGEST_ORIGINAL) Original.TooLarge else Original.Bytes(bytes)
            }.also { if (it is Original.Bytes) originals.put(key, it.bytes) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Original.Failed
        }
    }

    /**
     * A job of its own and never [running]'s: walking into a folder or pulling
     * to refresh used to end a download half way with nothing said, and a
     * second download ended the first (stratus-app#310).
     */
    private fun transfer(
        entry: DavResource,
        hand: suspend (String, String?, suspend (Sink) -> Unit) -> Unit,
    ) {
        mutable.update { it.copy(transfers = it.transfers + 1, failure = null) }
        scope.launch {
            try {
                hand(entry.name, entry.contentType) { sink ->
                    dav.read(entry.path) { channel -> channel.writeTo(sink) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutable.update { it.copy(failure = BrowserFailure.Transfer(entry.name)) }
            } finally {
                mutable.update { it.copy(transfers = it.transfers - 1) }
            }
        }
    }

    fun ask(confirmation: Confirmation) {
        mutable.value = mutable.value.copy(pending = confirmation, failure = null)
    }

    /**
     * [Confirmation.Details] for [entry], with what the server's indexer read
     * arriving after it: a file asks, since that half is one `PROPFIND` the
     * listing did not make, and a folder has none. Outside [running], like
     * [original], because nothing about a dialog is a reason to cancel a
     * listing -- and a failure leaves the half the listing knew.
     */
    fun details(entry: DavResource) {
        mutable.value = mutable.value.copy(
            pending = Confirmation.Details(entry, looking = !entry.isDirectory), failure = null,
        )
        if (entry.isDirectory) return
        scope.launch {
            val info = try {
                dav.info(entry.path)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val pending = mutable.value.pending
            if (pending is Confirmation.Details && pending.target == entry) {
                mutable.value = mutable.value.copy(pending = pending.copy(info = info, looking = false))
            }
        }
    }

    fun dismiss() {
        mutable.value = mutable.value.copy(pending = null)
    }

    /** Deletes what [ask] last put up. Does nothing if nothing was asked about. */
    fun confirmDelete() {
        val target = (mutable.value.pending as? Confirmation.Delete)?.target ?: return
        // Deleted from the viewer, the viewer stays open on the one after it,
        // as a phone's own gallery does, rather than dropping back to the grid.
        val after = mutable.value.viewing?.without(target)
        act(target, after) { dav.delete(target.deletable) }
    }

    /**
     * Mints a link for what [ask] last put up and hands it to the system.
     *
     * Nothing is sent to the server: the signature comes from the password this
     * app already holds, so making a link is arithmetic and the first time the
     * server hears about it is when somebody opens it.
     */
    fun confirmShare(life: ShareLife) {
        val target = (mutable.value.pending as? Confirmation.Share)?.target ?: return
        val sharing = sharing ?: return
        mutable.value = mutable.value.copy(pending = null)
        scope.launch {
            // Whether links work is asked of the server, anonymously, so a
            // server that is not there is an answer here too.
            val failure = when (sharing.offer(target, life)) {
                LinkAnswer.Honoured -> return@launch
                LinkAnswer.Refused -> BrowserFailure.TheServerDoesNotDoLinks
                LinkAnswer.NoAnswer -> BrowserFailure.Unreachable(timedOut = false)
            }
            mutable.value = mutable.value.copy(failure = failure)
        }
    }

    /** Ticks [entry] if it was not, and unticks it if it was. */
    fun toggle(entry: DavResource) {
        val selected = mutable.value.selected
        mutable.value = mutable.value.copy(
            selected = if (entry.path in selected) selected - entry.path else selected + entry.path,
        )
    }

    /** True when something was selected. */
    fun clearSelection(): Boolean {
        if (mutable.value.selected.isEmpty()) return false
        mutable.value = mutable.value.copy(selected = emptySet())
        return true
    }

    fun askToDeleteSelected() {
        val state = mutable.value
        val targets = state.entries.filter { it.path in state.selected }
        if (targets.isNotEmpty()) ask(Confirmation.DeleteSeveral(targets))
    }

    /** The files ticked, in the order they are listed; a folder has no bytes of its own to hand over. */
    private fun selectedFiles(): List<DavResource> {
        val state = mutable.value
        return state.entries.filter { it.path in state.selected && !it.isDirectory }
    }

    /**
     * Keeps a copy of every file ticked (stratus-app#329), one after another
     * in a job of its own like any transfer: fifty at once would be fifty
     * requests queued behind the five the client allows a host. One the
     * server refuses does not stop the rest; one it never answers does.
     */
    fun saveSelected() = transferSeveral { files ->
        for (file in files) {
            try {
                handoff.save(file.name, file.contentType, file.body)
            } catch (e: DavError) {
                mutable.update { it.copy(failure = it.failure ?: BrowserFailure.Transfer(file.name)) }
            }
        }
    }

    /** Sends every file ticked to another app at once; one alone is [sendFile], link and all. */
    fun sendSelected() {
        selectedFiles().singleOrNull()?.let {
            clearSelection()
            return sendFile(it)
        }
        transferSeveral { files -> handoff.sendSeveral(files) }
    }

    private fun transferSeveral(hand: suspend (List<Outgoing>) -> Unit) {
        val files = selectedFiles()
        if (files.isEmpty()) return
        mutable.update { it.copy(transfers = it.transfers + 1, failure = null, selected = emptySet()) }
        scope.launch {
            // Which file was on its way when it failed, for the sentence that says so.
            var going = files.first().name
            try {
                hand(
                    files.map { file ->
                        Outgoing(file.name, file.contentType) { sink ->
                            going = file.name
                            dav.read(file.path) { channel -> channel.writeTo(sink) }
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutable.update { it.copy(failure = BrowserFailure.Transfer(going)) }
            } finally {
                mutable.update { it.copy(transfers = it.transfers - 1) }
            }
        }
    }

    /**
     * One `DELETE` per file, in the order they are listed, which is what
     * WebDAV has and what makes each a line of its own in a Stratus's trash.
     * One the server refuses does not stop the rest; one it never answers
     * does, since the next would ask the same silent server.
     */
    fun confirmDeleteSeveral() {
        val targets = (mutable.value.pending as? Confirmation.DeleteSeveral)?.targets ?: return
        running?.cancel()
        mutable.value = mutable.value.copy(busy = true, pending = null, failure = null)
        running = scope.launch {
            var failure: BrowserFailure? = null
            for (target in targets) {
                try {
                    dav.delete(target.deletable)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: DavError) {
                    failure = failure ?: classify(e, target)
                } catch (e: Exception) {
                    failure = unreachable(e)
                    break
                }
            }
            mutable.value = mutable.value.let { it.copy(selected = emptySet(), changes = it.changes + 1) }
            if (timeline) relist(targets) else reload()
            if (failure != null) mutable.value = mutable.value.copy(failure = failure)
        }
    }

    /**
     * Puts a deletion back where it was taken from, or beside what has had
     * that name since, ` (2)`, as the web's Restore lands it: the server never
     * replaces on a `MOVE` out of the trash and answers 412, so the next name
     * is asked for. A folder whose parent is gone is made again on the way.
     */
    fun restore(entry: DavResource) {
        val from = entry.deletedFrom ?: return
        act(entry) {
            for (n in 1..MOST_COPIES) {
                val to = copyName(from, n)
                try {
                    dav.move(entry.path, to)
                    mutable.value = mutable.value.copy(restored = to)
                    return@act
                } catch (_: DavError.PreconditionFailed) {
                }
            }
            throw DavError.PreconditionFailed(from)
        }
    }

    fun confirmRename(to: String) {
        val target = (mutable.value.pending as? Confirmation.Rename)?.target ?: return
        val name = to.trim()
        if (name.isEmpty() || '/' in name) return
        // A rename is a rename: reducing it to one path element is what stops a
        // typed path quietly carrying the file across the tree.
        val destination = target.path.trimEnd('/').substringBeforeLast('/') + "/" + name
        act(target) { dav.move(target.path, destination) }
    }

    /** Makes a folder called [name] in the one on screen, which is a `MKCOL` (stratus-app#327). */
    fun confirmNewFolder(name: String) {
        if (mutable.value.pending !is Confirmation.NewFolder) return
        val wanted = name.trim()
        if (wanted.isEmpty() || '/' in wanted) return
        val path = mutable.value.path.trimEnd('/') + "/" + wanted
        change { dav.makeCollection(path) }
    }

    /** Opens the choice of where [targets] go, starting from the folder on screen. */
    fun askWhereTo(targets: List<DavResource>, copy: Boolean) {
        if (targets.isEmpty()) return
        look(Confirmation.Place(targets, copy, mutable.value.path.trimEnd('/') + "/"))
    }

    fun askWhereToForSelected(copy: Boolean) {
        val state = mutable.value
        askWhereTo(state.entries.filter { it.path in state.selected }, copy)
    }

    /** Walks the choice into [folder], or out to the one above with none given; the floor is as far as it goes. */
    fun lookInto(folder: DavResource?) {
        val place = mutable.value.pending as? Confirmation.Place ?: return
        val to = folder?.path ?: place.into.trimEnd('/').substringBeforeLast('/')
        if (folder == null && place.into.trimEnd('/') == floor.trimEnd('/')) return
        look(place.copy(into = to.trimEnd('/') + "/"))
    }

    private fun look(place: Confirmation.Place) {
        val asked = place.copy(folders = emptyList(), looking = true, failed = false)
        mutable.value = mutable.value.copy(pending = asked, failure = null)
        choosing?.cancel()
        choosing = scope.launch {
            val moving = if (asked.copy) emptySet() else asked.targets.map { it.path.trimEnd('/') }.toSet()
            val answer = try {
                // A folder cannot be moved into itself, so it is not somewhere to walk.
                val folders = dav.list(asked.into).filter { it.isDirectory && it.path.trimEnd('/') !in moving }
                asked.copy(folders = folders.sortedForPeople(), looking = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                asked.copy(looking = false, failed = true)
            }
            if (mutable.value.pending == asked) mutable.value = mutable.value.copy(pending = answer)
        }
    }

    /**
     * Moves or copies what was asked about into the folder chosen, a `MOVE`
     * or a `COPY` each. Neither ever replaces: a name taken there lands
     * beside it as ` (2)`, as a hand upload and a restore do. One the server
     * refuses does not stop the rest; one it never answers does.
     */
    fun confirmPlace() {
        val place = mutable.value.pending as? Confirmation.Place ?: return
        if (!place.possible) return
        choosing?.cancel()
        change {
            var refused: DavError? = null
            for (target in place.targets) {
                if (!place.copy && target.path.trimEnd('/').substringBeforeLast('/') == place.into.trimEnd('/')) continue
                try {
                    placeOne(target, place)
                } catch (e: DavError) {
                    refused = refused ?: e
                }
            }
            refused?.let { throw it }
        }
    }

    private suspend fun placeOne(target: DavResource, place: Confirmation.Place) {
        for (n in 1..MOST_COPIES) {
            val to = place.into + copyName(target.name, n)
            try {
                if (place.copy) dav.copy(target.path, to) else dav.move(target.path, to)
                return
            } catch (_: DavError.PreconditionFailed) {
            }
        }
        throw DavError.PreconditionFailed(place.into + target.name)
    }

    /** Something done to the folder on screen, which is then listed again whatever came of it. */
    private fun change(work: suspend () -> Unit) {
        running?.cancel()
        mutable.value = mutable.value.copy(busy = true, pending = null, failure = null, restored = null, selected = emptySet())
        running = scope.launch {
            val failure = try {
                work()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: DavError) {
                BrowserFailure.Operation(e)
            } catch (e: Exception) {
                unreachable(e)
            }
            // Counted either way: several are done in turn, and some may have gone through.
            mutable.update { it.copy(changes = it.changes + 1) }
            reload()
            if (failure != null) mutable.value = mutable.value.copy(failure = failure)
        }
    }

    private fun act(target: DavResource, viewing: Viewing? = null, work: suspend () -> Unit) {
        running?.cancel()
        mutable.value = mutable.value.copy(busy = true, pending = null, failure = null, restored = null)
        running = scope.launch {
            try {
                work()
                mutable.update { it.copy(changes = it.changes + 1) }
                if (timeline) relist(listOf(target)) else refresh()
                if (viewing != null && mutable.value.failure == null) {
                    mutable.value = mutable.value.copy(viewing = viewing)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: DavError) {
                mutable.value = mutable.value.copy(busy = false, failure = classify(e, target))
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(busy = false, failure = unreachable(e))
            }
        }
    }

    private fun unreachable(e: Exception) = BrowserFailure.Unreachable(
        timedOut = e is HttpRequestTimeoutException || e is SocketTimeoutException,
    )

    /**
     * A 409 on a directory is the server saying it cannot move one that still has
     * contents. It says the same 409 when a destination's parent is missing, and
     * cannot tell them apart for us -- but we know what we asked for.
     */
    private fun classify(error: DavError, target: DavResource): BrowserFailure =
        if (error is DavError.Conflict && target.isDirectory) {
            BrowserFailure.RenameNeedsAnEmptyFolder(target.name)
        } else {
            BrowserFailure.Operation(error)
        }

    /**
     * Moves the bytes across a chunk at a time.
     *
     * Never `readRemaining()` with no bound, which would put the whole file in
     * memory -- the files this app exists for are videos.
     */
    private suspend fun ByteReadChannel.writeTo(sink: Sink) {
        while (!exhausted()) {
            sink.transferFrom(readRemaining(CHUNK_BYTES))
        }
        sink.flush()
    }

    private companion object {
        const val CHUNK_BYTES = 64L * 1024

        /** A walk down a tree and back up it, and not every folder of an afternoon. */
        const val MOST_LISTED = 16
    }
}

internal const val STRATUS_HOME = "/files/"

/**
 * Whether this is a Stratus and the app is pointed at its origin, which is
 * when its collections can be told apart into sections. Pointed anywhere
 * below that, somebody chose where to be, and it is respected.
 *
 * A server that cannot be asked is not a Stratus: whatever is shown next is
 * what reports it unreachable.
 */
suspend fun DavClient.isStratusAtOrigin(): Boolean = basePath.isEmpty() && try {
    stratusVersion() != null
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    false
}

/**
 * Folders first and then by name, which is how a listing is read.
 *
 * Shared with the search results rather than written twice: two lists of the
 * same rows ordered two ways is a difference somebody has to notice and
 * explain, and there is no reason for one.
 */
internal suspend fun List<DavResource>.sortedForPeople(): List<DavResource> = withContext(Dispatchers.Default) {
    // The key made once an entry and not once a comparison, and none of it
    // on the thread that draws (stratus-app#317).
    map { it to it.name.lowercase() }
        .sortedWith(compareByDescending<Pair<DavResource, String>> { it.first.isDirectory }.thenBy { it.second })
        .map { it.first }
}

/**
 * [this], which is already folders first and by name, in another order or
 * with fewer in it. Folders stay first, and a folder has neither a size nor,
 * on most servers, a date worth comparing, so they stay by name among
 * themselves unless it is the name being turned round.
 */
internal suspend fun List<DavResource>.arranged(order: ListingOrder, filter: String): List<DavResource> {
    if (order == ListingOrder() && filter.isBlank()) return this
    return withContext(Dispatchers.Default) {
        val wanted = filter.trim().lowercase()
        val listed = if (wanted.isEmpty()) this@arranged else filter { wanted in it.name.lowercase() }
        val (folders, files) = listed.partition { it.isDirectory }
        val sorted = when (order.by) {
            SortBy.Name -> files
            SortBy.Size -> files.sortedBy { it.size ?: 0 }
            SortBy.Date -> files.sortedBy { it.lastModifiedEpochMs ?: 0 }
        }
        val byName = order.by == SortBy.Name
        (if (byName && order.descending) folders.asReversed() else folders) +
            (if (order.descending) sorted.asReversed() else sorted)
    }
}

// A Stratus's generated collections refuse every write, so a photograph seen
// under `photos/` is deleted where it really is (stratus-backend#431).
private val DavResource.deletable: String get() = source ?: path
