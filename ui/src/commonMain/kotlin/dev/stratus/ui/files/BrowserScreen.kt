package dev.stratus.ui.files

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.stratus.core.cast.CastController
import dev.stratus.core.cast.clockOf
import dev.stratus.core.dav.DavError
import dev.stratus.core.dav.DavResource
import dev.stratus.core.files.BrowserController
import dev.stratus.core.files.BrowserFailure
import dev.stratus.core.files.Confirmation
import dev.stratus.core.files.FileKind
import dev.stratus.core.files.HandUpload
import dev.stratus.core.files.HandUploadState
import dev.stratus.core.files.ListingOrder
import dev.stratus.core.files.SortBy
import dev.stratus.core.files.TimelineMonth
import dev.stratus.core.files.isPicture
import dev.stratus.core.files.kindOf
import dev.stratus.core.i18n.t
import dev.stratus.core.media.hasRowPicture
import dev.stratus.core.play.MusicController
import dev.stratus.core.play.VideoController
import dev.stratus.ui.TilePictures
import dev.stratus.ui.Glyph
import dev.stratus.ui.StratusMark
import dev.stratus.ui.Symbol
import dev.stratus.ui.backup.size

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    controller: BrowserController,
    cast: CastController?,
    onOpenSettings: () -> Unit,
    /** Null where the server cannot search, which is most WebDAV servers. */
    onSearch: (() -> Unit)? = null,
    /** For a server that stopped accepting the sign-in this app holds. */
    onEditServer: () -> Unit = {},
    /** Picks files to upload into this folder; null where nothing can be put here. */
    onUpload: (() -> Unit)? = null,
    /** Drawn under the bar and above everything else: the backup strip, from App. */
    banner: @Composable () -> Unit = {},
    /** The sections of a Stratus, from App; nothing against any other server. */
    bottomBar: @Composable () -> Unit = {},
    /**
     * A folder's picture where there is one -- an album's cover -- and, when
     * this answers for the folder somebody is in, its rows are drawn as tiles.
     */
    cover: (suspend (DavResource) -> ImageBitmap?)? = null,
    /** Whether the folder at this path is shown as tiles rather than rows. */
    tiles: (String) -> Boolean = { false },
    /** A way back out of a browser opened over another screen, such as the trash. */
    onClose: (() -> Unit)? = null,
    /** Playing a track here, or null where this platform has no player. */
    music: MusicController? = null,
    /** Playing a film here, or null where this platform cannot. */
    videos: VideoController? = null,
    /** Whether tapping a track or a film plays it, which is what Music and Videos are for. */
    playOnTap: Boolean = false,
    /** The first thing in a timeline's scroll, which scrolls away with it: the people, from App. */
    header: (@Composable () -> Unit)? = null,
) {
    val state by controller.state.collectAsState()
    // Which of two indicators a listing shows: the pulled one for a pull, the
    // bar for everything else, and never both.
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(state.busy) { if (!state.busy) pulled = false }
    val selecting = state.selected.isNotEmpty()

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            // The app's own bar, and the only one that is: the mark and the name on
            // the left and the menu on the right, which is the web UI's navbar
            // (stratus-app#140). What used to be here -- the path, and an arrow to
            // climb out of it -- is a row of its own below, because a bar that
            // changes with the folder is not somewhere to put the thing that never
            // changes.
            topBar = {
                TopAppBar(
                    // Ticking rows turns the bar into the selection's own, the
                    // way the web's turns its toolbar into a delete button.
                    navigationIcon = {
                        if (selecting) {
                            IconButton(
                                onClick = { controller.clearSelection() },
                                modifier = Modifier.semantics { contentDescription = t("Clear the selection") },
                            ) { Symbol(Glyph.CLOSE, Modifier.clearAndSetSemantics {}) }
                        } else if (onClose != null) {
                            IconButton(onClick = onClose) { Symbol(Glyph.BACK) }
                        }
                    },
                    title = {
                        if (selecting) {
                            Text(t("{0} selected", state.selected.size))
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(StratusMark, contentDescription = null, Modifier.size(22.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Stratus")
                            }
                        }
                    },
                    actions = {
                        if (selecting) {
                            IconButton(
                                onClick = controller::askToDeleteSelected,
                                modifier = Modifier.semantics { contentDescription = t("Delete the selected") },
                            ) { Symbol(Glyph.DELETE, Modifier.clearAndSetSemantics {}) }
                            // One alone has its whole menu here, which is the only
                            // one a tile has (stratus-app#332). Several have what
                            // can be done to files together, so folders alone
                            // have nothing more (stratus-app#329).
                            val chosen = state.entries.filter { it.path in state.selected }
                            if (chosen.size == 1 || controller.writes || chosen.any { !it.isDirectory }) {
                                SelectionMenu(controller, cast, chosen.singleOrNull(), files = chosen.any { !it.isDirectory })
                            }
                        } else {
                            if (controller.writes) {
                                IconButton(
                                    onClick = { controller.ask(Confirmation.NewFolder) },
                                    modifier = Modifier.semantics { contentDescription = t("New folder") },
                                ) { Symbol(Glyph.NEW_FOLDER, Modifier.clearAndSetSemantics {}) }
                            }
                            if (onUpload != null) {
                                IconButton(
                                    onClick = onUpload,
                                    modifier = Modifier.semantics { contentDescription = t("Upload") },
                                ) { Symbol(Glyph.UPLOAD, Modifier.clearAndSetSemantics {}) }
                            }
                            if (onSearch != null) {
                                IconButton(onClick = onSearch) { Symbol(Glyph.SEARCH) }
                            }
                            IconButton(onClick = onOpenSettings) { Symbol(Glyph.SETTINGS) }
                        }
                    },
                )
            },
            bottomBar = bottomBar,
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                banner()
                // A timeline has no folder to say and nowhere to climb to, and
                // the next month loading shows at the end of the scroll.
                if (!controller.timeline) {
                    var filtering by remember { mutableStateOf(false) }
                    Where(
                        state.path, controller.floor, up = { controller.goUp() },
                        order = state.order, onSort = controller::sortBy, onFilter = { filtering = true },
                    )
                    if (filtering || state.filter.isNotEmpty()) {
                        OutlinedTextField(
                            value = state.filter,
                            onValueChange = controller::filter,
                            singleLine = true,
                            placeholder = { Text(t("Part of a name")) },
                            trailingIcon = {
                                IconButton(
                                    onClick = { filtering = false; controller.filter("") },
                                    modifier = Modifier.semantics { contentDescription = t("Stop filtering") },
                                ) { Symbol(Glyph.CLOSE, Modifier.clearAndSetSemantics {}) }
                            },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        )
                    }
                }
                if (state.transfers > 0 || state.busy && !pulled && !(controller.timeline && state.months.isNotEmpty())) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                state.failure?.let {
                    Text(explain(it), Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp))
                    // Without it, the only way to ask again after a server came back
                    // was to walk somewhere else and back.
                    if (it.isRejectedSignIn()) {
                        // Trying again with the same password cannot help, and the
                        // next thing somebody needs is the form to type the new one.
                        TextButton(onClick = onEditServer, Modifier.padding(horizontal = 8.dp)) { Text(t("Edit server")) }
                    } else {
                        TextButton(onClick = controller::refresh, Modifier.padding(horizontal = 8.dp)) { Text(t("Try again")) }
                    }
                }

                state.restored?.let {
                    Text(t("Restored to {0}", it.trimStart('/')), Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp))
                }

                if (cast != null) CastBar(cast)

                // The one way to see what another client added since the folder was
                // opened, short of walking out and back in (stratus-app#82).
                PullToRefreshBox(
                    isRefreshing = pulled && state.busy,
                    onRefresh = {
                        pulled = true
                        controller.refresh()
                    },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (controller.timeline && cover != null) {
                        Timeline(state.months, state.more, controller, cover, videos, state.selected, header, state.years, state.from)
                    } else if (cover != null && tiles(state.path)) {
                        LazyVerticalGrid(
                            GridCells.Adaptive(150.dp),
                            Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(state.entries, key = { it.path }) { entry ->
                                Tile(
                                    entry, controller, cover,
                                    onPlay = videos?.takeIf { it.canPlay(entry) }?.let { v -> { v.play(entry) } },
                                    selected = entry.path in state.selected,
                                    selecting = selecting,
                                )
                            }
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            // Above the listing, and gone into it once sent:
                            // the folder refreshes and the file takes its place.
                            items(state.uploads, key = { "upload:" + it.path }) { upload ->
                                Uploading(upload, onCancel = { controller.cancelUpload(upload) })
                                HorizontalDivider()
                            }
                            items(state.entries, key = { it.path }) { entry ->
                                Entry(
                                    entry, controller, cast,
                                    onPlay = music?.takeIf { it.canPlay(entry) }?.let { m -> { m.play(state.entries, entry) } }
                                        ?: videos?.takeIf { it.canPlay(entry) }?.let { v -> { v.play(entry) } },
                                    playOnTap = playOnTap,
                                    selected = entry.path in state.selected,
                                    selecting = selecting,
                                    onSelect = if (controller.trash) null else controller::toggle,
                                    picture = cover,
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }

        // Keyed, because the pager remembers where it was: a deletion opens a
        // new Viewing at the photograph after it.
        state.viewing?.let { key(it) { PhotoViewer(it, controller) } }
    }

    Pending(state.pending, controller)
}

/**
 * Whatever is being asked before it is done. Apart from the screen because a
 * row's menu asks from the search results too, where nothing drew the
 * question until the search was left (stratus-app#374).
 */
@Composable
internal fun Pending(pending: Confirmation?, controller: BrowserController) {
    when (pending) {
        is Confirmation.Delete -> DeleteDialog(pending.target, controller)
        is Confirmation.DeleteSeveral -> DeleteSeveralDialog(pending.targets, controller)
        is Confirmation.Rename -> RenameDialog(pending.target, controller)
        is Confirmation.Share -> ShareDialog(pending.target, controller)
        is Confirmation.Details -> DetailsDialog(pending, controller)
        is Confirmation.NewFolder -> NewFolderDialog(controller)
        is Confirmation.Place -> PlaceDialog(pending, controller)
        null -> {}
    }
}

/** What else can be done with what is ticked, behind the bar's three dots: [only]'s own menu when it is alone. */
@Composable
private fun SelectionMenu(controller: BrowserController, cast: CastController?, only: DavResource?, files: Boolean) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { open = true },
            modifier = Modifier.semantics { contentDescription = t("Actions on the selected") },
        ) { Symbol(Glyph.ACTIONS, Modifier.clearAndSetSemantics {}) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (only != null) {
                Actions(only, controller, cast, onPlay = null, onSelect = null, close = { open = false; controller.clearSelection() })
            } else {
                if (files) {
                    Action(Glyph.DOWNLOAD, t("Download")) { open = false; controller.saveSelected() }
                    Action(Glyph.SEND, t("Send the files")) { open = false; controller.sendSelected() }
                }
                if (controller.writes) {
                    Action(Glyph.MOVE, t("Move to…")) { open = false; controller.askWhereToForSelected(copy = false) }
                    Action(Glyph.COPY, t("Copy to…")) { open = false; controller.askWhereToForSelected(copy = true) }
                }
            }
        }
    }
}

/**
 * Which folder this is, and the way out of it.
 *
 * Under the bar rather than in it, and the arrow with it: they belong to the
 * listing, and the listing is what changes. At the origin there is nowhere to
 * climb to, so there is no arrow -- the collections there are the top.
 */
@Composable
private fun Where(
    path: String,
    floor: String,
    up: () -> Unit,
    order: ListingOrder,
    onSort: (SortBy) -> Unit,
    onFilter: () -> Unit,
) {
    val top = path.trimEnd('/') == floor.trimEnd('/')
    var sorting by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = if (top) 16.dp else 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!top) {
            IconButton(onClick = up) {
                Symbol(Glyph.BACK)
            }
        }
        Text(
            path,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Here and not in the bar: how a folder is ordered belongs to the
        // listing, like the path beside it (stratus-app#328).
        Box {
            IconButton(
                onClick = { sorting = true },
                modifier = Modifier.semantics { contentDescription = t("Sort and filter") },
            ) { Symbol(Glyph.SORT, Modifier.clearAndSetSemantics {}) }
            DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                for (by in SortBy.entries) {
                    // The one in force says which way it runs; choosing it again turns it round.
                    val mark = when {
                        order.by != by -> ""
                        order.descending -> Glyph.DESCENDING
                        else -> Glyph.ASCENDING
                    }
                    val label = when (by) {
                        SortBy.Name -> t("By name")
                        SortBy.Size -> t("By size")
                        SortBy.Date -> t("By date")
                    }
                    Action(mark, label) { sorting = false; onSort(by) }
                }
                HorizontalDivider()
                Action(Glyph.FILTER, t("Filter by name")) { sorting = false; onFilter() }
            }
        }
    }
}

/**
 * A Stratus's photographs or recordings as one scroll, newest first, under a
 * heading per month -- the web's gallery. The next month is asked for as the
 * end comes into view; the controller ignores the ask while it is busy, and
 * what it loads changes the count, which asks again until the screen is full.
 */
@Composable
private fun Timeline(
    months: List<TimelineMonth>,
    more: Boolean,
    controller: BrowserController,
    cover: suspend (DavResource) -> ImageBitmap?,
    videos: VideoController?,
    selected: Set<String>,
    header: (@Composable () -> Unit)?,
    years: List<Int>,
    from: Int?,
) {
    // A year jumped to is another scroll, which starts at its top.
    val grid = remember(from) { LazyGridState() }
    LaunchedEffect(grid, controller) {
        snapshotFlow {
            val layout = grid.layoutInfo
            (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
        }.collect { (last, total) -> if (last >= total - AHEAD) controller.loadMore() }
    }
    Column(Modifier.fillMaxSize()) {
        // Above the scroll and not in it, so another year is one tap from
        // wherever somebody has got to (stratus-app#331).
        if (years.size > 1) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(years, key = { it }) { year ->
                    FilterChip(
                        selected = year == (from ?: years.first()),
                        onClick = { controller.jumpTo(year) },
                        label = { Text(year.toString()) },
                    )
                }
            }
        }
        LazyVerticalGrid(
            GridCells.Adaptive(104.dp),
            Modifier.fillMaxSize(),
            state = grid,
            // Flush, edge to edge and tile to tile, as the web's gallery is (stratus-backend#734).
        ) {
            if (header != null) item(key = "header", span = { GridItemSpan(maxLineSpan) }) { header() }
            months.forEach { month ->
                item(key = month.path, span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        monthName(month),
                        Modifier.padding(start = 8.dp, top = 16.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                items(month.entries, key = { it.path }) { entry ->
                    Tile(
                        entry, controller, cover,
                        onPlay = videos?.takeIf { it.canPlay(entry) }?.let { v -> { v.play(entry) } },
                        selected = entry.path in selected,
                        selecting = selected.isNotEmpty(),
                        named = false,
                    )
                }
            }
            if (more) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                    }
                }
            }
        }
    }
}

/** Tiles still to come below the screen when the next month is asked for. */
private const val AHEAD = 12

private fun months() = listOf(
    t("January"), t("February"), t("March"), t("April"), t("May"), t("June"),
    t("July"), t("August"), t("September"), t("October"), t("November"), t("December"),
)

// A sentence of its own, because a language may put a word between the two.
private fun monthName(month: TimelineMonth) =
    t("{0} {1}", months().getOrNull(month.month - 1) ?: month.month, month.year)

/**
 * A folder as a square: its picture, or its mark where it has none, and its
 * name under it -- the web's album grid. Tapping walks in, as a row does.
 */
@Composable
private fun Tile(
    entry: DavResource,
    controller: BrowserController,
    cover: suspend (DavResource) -> ImageBitmap?,
    onPlay: (() -> Unit)? = null,
    selected: Boolean = false,
    selecting: Boolean = false,
    /** Whether the name is written under it, which a timeline's tiles are not, as the web's are not. */
    named: Boolean = true,
) {
    val picture by produceState<ImageBitmap?>(TilePictures.peek(entry), entry.path) { value = cover(entry) }
    val shape = if (named) RoundedCornerShape(8.dp) else RectangleShape
    Column(
        Modifier.combinedClickable(
            onClick = {
                when {
                    selecting -> controller.toggle(entry)
                    entry.isDirectory -> controller.enter(entry)
                    onPlay != null -> onPlay()
                    isPicture(entry) -> controller.view(entry)
                    else -> controller.openFile(entry)
                }
            },
            onLongClick = { controller.toggle(entry) },
        ),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).clip(shape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .border(if (selected) 3.dp else 0.dp, MaterialTheme.colorScheme.primary, shape),
            contentAlignment = Alignment.Center,
        ) {
            val shown = picture
            if (shown != null) {
                Image(shown, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Symbol(markOf(entry), Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.displaySmall)
            }
            if (!named && onPlay != null) {
                Symbol(
                    Glyph.PLAY,
                    Modifier.align(Alignment.BottomStart).padding(4.dp).clearAndSetSemantics {},
                    color = Color.White,
                )
                entry.durationMs?.let { ms ->
                    Text(
                        clockOf(ms / 1000),
                        Modifier.align(Alignment.BottomEnd).padding(4.dp)
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            if (selected) {
                Symbol(
                    Glyph.SELECTED,
                    Modifier.align(Alignment.TopEnd).padding(6.dp).clearAndSetSemantics {},
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (named) {
            Text(entry.name, Modifier.padding(top = 6.dp), maxLines = 2, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * One file or folder, with everything that can be done to it.
 *
 * Internal rather than private because the search results are these rows
 * (stratus-app#143): a file found is the same file, and a second kind of row
 * would be a second set of things it can do. [onEnter] is what tapping a
 * folder does, which differs by where the row is -- in a listing it walks in,
 * and in a result it leaves the search behind first.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Entry(
    entry: DavResource,
    controller: BrowserController,
    cast: CastController?,
    onEnter: (DavResource) -> Unit = controller::enter,
    /** Plays this track and what follows it, where it is one. */
    onPlay: (() -> Unit)? = null,
    playOnTap: Boolean = false,
    /** Opens this photograph in the viewer, among the listing's others unless told otherwise. */
    onView: () -> Unit = { controller.view(entry) },
    selected: Boolean = false,
    selecting: Boolean = false,
    /** Ticks or unticks this row; null where rows cannot be selected, such as search results. */
    onSelect: ((DavResource) -> Unit)? = null,
    /** The picture a Stratus has of a photograph or a recording in its tree (stratus-app#333). */
    picture: (suspend (DavResource) -> ImageBitmap?)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    // Asked only for a row that can have one: every other row would start a
    // coroutine to be told no.
    val shown = if (picture != null && hasRowPicture(entry)) {
        produceState<ImageBitmap?>(TilePictures.peek(entry), entry.path) { value = picture(entry) }.value
    } else {
        null
    }

    // The web UI's row: the kind on the left and every action behind one
    // gear on the right. Tapping and holding the row still open the same menu,
    // since the gear is a small target and the row is the whole width.
    ListItem(
        leadingContent = {
            when {
                selected -> Symbol(Glyph.SELECTED, color = MaterialTheme.colorScheme.primary)
                shown != null -> Image(
                    shown, contentDescription = null,
                    Modifier.size(40.dp).clip(RoundedCornerShape(4.dp)), contentScale = ContentScale.Crop,
                )
                else -> Symbol(markOf(entry))
            }
        },
        colors = ListItemDefaults.colors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else ListItemDefaults.containerColor,
        ),
        headlineContent = { Text(entry.name) },
        supportingContent = { Text(if (entry.isDirectory) t("Folder") else describe(entry)) },
        trailingContent = {
            // Anchored to the button rather than the row, so the menu opens
            // where the finger is, as the web's opens under its button.
            Box {
                // Named by its description and not by its text, which is a
                // private-use character nobody can read out.
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.semantics { contentDescription = t("Actions on {0}", entry.name) },
                ) { Symbol(Glyph.ACTIONS, Modifier.clearAndSetSemantics {}) }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    Actions(entry, controller, cast, onPlay, onSelect, close = { menuOpen = false })
                }
            }
        },
        // A folder's menu had no way of opening at all, because tapping one
        // walks into it -- so renaming or deleting a folder was unreachable.
        // Holding is the gesture for "not the obvious thing", everywhere.
        modifier = Modifier.combinedClickable(
            onClick = {
                when {
                    selecting && onSelect != null -> onSelect(entry)
                    entry.isDirectory -> onEnter(entry)
                    playOnTap && onPlay != null -> onPlay()
                    isPicture(entry) -> onView()
                    else -> menuOpen = true
                }
            },
            // Holding selects, as it does in every Android file manager, where
            // there is a selection to make; the menu is the three dots.
            onLongClick = { if (onSelect != null) onSelect(entry) else menuOpen = true },
        ),
    )
}

/** A file picked by hand on its way into this folder (stratus-app#127). */
@Composable
private fun Uploading(upload: HandUpload, onCancel: () -> Unit) {
    val fraction = if (upload.size > 0) (upload.sent.toFloat() / upload.size).coerceIn(0f, 1f) else 0f
    ListItem(
        leadingContent = { Symbol(Glyph.UPLOAD) },
        headlineContent = { Text(upload.name) },
        supportingContent = {
            Column {
                Text(uploadingLine(upload))
                if (upload.state == HandUploadState.Sending) {
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            }
        },
        trailingContent = {
            IconButton(
                onClick = onCancel,
                modifier = Modifier.semantics { contentDescription = t("Cancel the upload of {0}", upload.name) },
            ) { Symbol(Glyph.CLOSE, Modifier.clearAndSetSemantics {}) }
        },
    )
}

internal fun uploadingLine(upload: HandUpload): String = when (val state = upload.state) {
    HandUploadState.Waiting -> t("Waiting to upload")
    HandUploadState.Sending ->
        if (upload.size > 0) t("Uploading… {0} %", upload.sent * 100 / upload.size) else t("Uploading…")
    is HandUploadState.Retrying -> t("Will try again") + (state.detail?.let { ": $it" } ?: "")
    is HandUploadState.Failed -> t("Could not upload") + (state.detail?.let { ": $it" } ?: "")
}

@Composable
private fun Actions(
    entry: DavResource,
    controller: BrowserController,
    cast: CastController?,
    onPlay: (() -> Unit)?,
    onSelect: ((DavResource) -> Unit)?,
    close: () -> Unit,
) {
    if (onPlay != null) Action(Glyph.PLAY, t("Play")) { close(); onPlay() }
    if (onSelect != null) Action(Glyph.SELECTED, t("Select")) { close(); onSelect(entry) }
    if (!entry.isDirectory) {
        // Two different things: one shows the file, the other keeps it.
        Action(Glyph.OPEN, t("Open")) { close(); controller.openFile(entry) }
        Action(Glyph.DOWNLOAD, t("Download")) { close(); controller.saveFile(entry) }
        Action(Glyph.SEND, t("Send the file")) { close(); controller.sendFile(entry) }
    }
    if (cast?.canCast(entry) == true) {
        Action(Glyph.SCREEN, t("Cast to a screen")) { close(); cast.offer(entry) }
    }
    Action(Glyph.DETAILS, t("Details")) { close(); controller.details(entry) }
    if (controller.trash) {
        // A deletion is put back or destroyed whole; what is inside one is
        // only read (stratus-app#179).
        if (entry.deletedFrom != null) {
            Action(Glyph.RESTORE, t("Restore")) { close(); controller.restore(entry) }
            HorizontalDivider()
            Action(Glyph.DELETE, t("Delete for good"), danger = true) { close(); controller.ask(Confirmation.Delete(entry)) }
        }
        return
    }
    if (controller.canShare) {
        Action(Glyph.SHARE, t("Share a link")) { close(); controller.ask(Confirmation.Share(entry)) }
    }
    if (controller.writes && entry.source == null) {
        Action(Glyph.MOVE, t("Move to…")) { close(); controller.askWhereTo(listOf(entry), copy = false) }
        Action(Glyph.COPY, t("Copy to…")) { close(); controller.askWhereTo(listOf(entry), copy = true) }
    }
    // A generated collection refuses a rename: what it lists is named by the server.
    if (entry.source == null) Action(Glyph.RENAME, t("Rename")) { close(); controller.ask(Confirmation.Rename(entry)) }
    HorizontalDivider()
    Action(Glyph.DELETE, t("Delete"), danger = true) { close(); controller.ask(Confirmation.Delete(entry)) }
}

/** A menu line: the mark, then the words, which are what a test and a screen reader go by. */
@Composable
private fun Action(glyph: String, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val colour = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    DropdownMenuItem(
        leadingIcon = { Symbol(glyph, Modifier.clearAndSetSemantics {}, color = colour) },
        text = { Text(label, color = colour) },
        onClick = onClick,
    )
}

private fun describe(entry: DavResource): String = entry.size?.let { size(it) } ?: entry.contentType ?: ""

private fun BrowserFailure.isRejectedSignIn() =
    (this is BrowserFailure.Listing && error is DavError.Unauthorized) ||
        (this is BrowserFailure.Operation && error is DavError.Unauthorized)

/** The glyph a row is drawn with, by what core says the row is. */
internal fun markOf(entry: DavResource): String = when (kindOf(entry)) {
    FileKind.Folder -> Glyph.FOLDER
    FileKind.Photo -> Glyph.PHOTO
    FileKind.Film -> Glyph.FILM
    FileKind.Track -> Glyph.TRACK
    FileKind.Pdf -> Glyph.PDF
    FileKind.Archive -> Glyph.ARCHIVE
    FileKind.Sheet -> Glyph.SHEET
    FileKind.Event -> Glyph.EVENT
    FileKind.Contact -> Glyph.CONTACT
    FileKind.Document -> Glyph.DOCUMENT
}
