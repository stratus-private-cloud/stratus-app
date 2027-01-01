package dev.stratus.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import dev.stratus.core.i18n.t
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.stratus.core.files.Sections
import dev.stratus.core.media.tile
import dev.stratus.core.AppContainer
import dev.stratus.core.calendars.CalendarSetup
import dev.stratus.core.session.Ask
import dev.stratus.core.cast.CastController
import dev.stratus.core.cast.clockOf
import dev.stratus.core.files.BrowserController
import dev.stratus.core.files.SearchController
import dev.stratus.core.files.bannerPeople
import dev.stratus.core.dav.DavResource
import dev.stratus.core.media.Thumbnail
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.clearAndSetSemantics
import dev.stratus.core.signin.SignInState
import dev.stratus.ui.backup.BackupScreen
import dev.stratus.ui.backup.BackupStrip
import dev.stratus.ui.backup.oneLine
import dev.stratus.ui.files.BrowserScreen
import dev.stratus.ui.files.MiniPlayer
import dev.stratus.ui.files.PeopleStrip
import dev.stratus.core.play.MusicController
import dev.stratus.core.play.VideoController
import androidx.compose.foundation.layout.Column
import dev.stratus.ui.files.SearchScreen
import dev.stratus.ui.server.ServerScreen
import dev.stratus.ui.server.SourcesScreen
import dev.stratus.ui.settings.SettingsScreen
import dev.stratus.ui.signin.SignInScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where in the app somebody is. A handful of places, so a sealed type rather than flags. */
private sealed interface Screen {
    data object Browser : Screen
    data object Search : Screen
    data object Settings : Screen
    data object Backup : Screen
    data object Server : Screen
    data object Sources : Screen
    data object Trash : Screen
    data object People : Screen
}

/**
 * The parts of a Stratus the bottom bar moves between, each a browser that
 * cannot climb out of its own collection. Against any other server there is
 * one browser at the root and no bar.
 */
private enum class Part(val glyph: String, val floor: String, val timeline: Boolean = false) {
    Files(Glyph.FILES, Sections.FILES),
    Photos(Glyph.PHOTOS, Sections.PHOTOS, timeline = true),
    Music(Glyph.MUSIC, Sections.MUSIC),
    Videos(Glyph.VIDEOS, Sections.VIDEOS, timeline = true),
    ;

    // Asked for when it is drawn, so it is in the language the phone has then.
    val label: String
        get() = when (this) {
            Files -> t("Files")
            Photos -> t("Photos")
            Music -> t("Music")
            Videos -> t("Videos")
        }
}

@Composable
fun App(
    container: AppContainer,
    back: BackRequests = BackRequests(),
    onBackUpNow: (() -> Unit)? = null,
    /** Asks the system for these permissions, in one request; null where nothing can ask yet. */
    onAsk: ((Set<Ask>) -> Unit)? = null,
    /** Moves these photographs to the system's trash, asking first; null where nothing can (stratus-app#270). */
    onTrash: ((List<String>) -> Unit)? = null,
    shortcuts: Shortcuts = Shortcuts(),
    /**
     * Opens the system's picker to upload into this folder, which only the
     * platform can do; null where it cannot (stratus-app#127).
     */
    onUpload: ((String) -> Unit)? = null,
) {
    // Pinned to the main thread rather than left on the composition's own
    // dispatcher. A controller publishes state a screen reads, and a snapshot
    // written off the main thread is applied there -- which under the test
    // clock means the recomposition runs there too, and a composition on a
    // worker thread either builds a Dialog it cannot build or leaves the slot
    // table torn (stratus-app#85). Publishing UI state on the UI thread is
    // the right shape regardless of who is driving the clock.
    val scope = rememberCoroutineScope { Dispatchers.Main.immediate }
    val signIn = remember { container.signIn(scope) }
    val state by signIn.state.collectAsState()
    val editing by signIn.editing.collectAsState()
    val canGoBack by signIn.canGoBack.collectAsState()

    MainEffect(Unit) { signIn.restore() }

    StratusTheme {
        // Android has drawn edge to edge without asking since targetSdk 35, and
        // iOS has a notch: without this the first thing on a screen sits under
        // the status bar, which is where the sign-in form's server address was.
        // Applied once at the root and consumed here, so the browser's Scaffold
        // does not pad a second time.
        //
        // The top and the sides only. `safeDrawing` counts the keyboard too,
        // and padding the root for it shrinks whatever is on screen instead of
        // letting it scroll under -- which would have traded a field hidden at
        // the top for one squeezed off the bottom.
        Box(
            Modifier.windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            ),
        ) {
            when (val current = state) {
                is SignInState.Done -> SignedIn(
                    container = container,
                    back = back,
                    onBackUpNow = onBackUpNow,
                    onAsk = onAsk,
                    onTrash = onTrash,
                    shortcuts = shortcuts,
                    onUpload = onUpload,
                    baseUrl = current.baseUrl,
                    onEdit = { scope.launch { signIn.edit() } },
                    onInstancesChanged = { signIn.restore() },
                )

                else -> {
                    // Opened from inside the app -- editing the server --
                    // the form has a way back, the system gesture included.
                    DisposableEffect(canGoBack) {
                        back.onBack = if (canGoBack) { { scope.launch { signIn.back() }; true } } else null
                        onDispose { back.onBack = null }
                    }
                    SignInScreen(
                        current,
                        onSubmit = signIn::submit,
                        onAnswer = signIn::answer,
                        initial = editing?.form,
                        onBack = if (canGoBack) { { scope.launch { signIn.back() } } } else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun SignedIn(
    container: AppContainer,
    back: BackRequests,
    onBackUpNow: (() -> Unit)?,
    onAsk: ((Set<Ask>) -> Unit)?,
    onTrash: ((List<String>) -> Unit)?,
    shortcuts: Shortcuts,
    onUpload: ((String) -> Unit)?,
    baseUrl: String,
    onEdit: () -> Unit,
    onInstancesChanged: suspend () -> Unit,
) {
    // The main thread, for the reason the other one says.
    val scope = rememberCoroutineScope { Dispatchers.Main.immediate }
    val signedIn = remember {
        container.signedIn(
            onAsk,
            backUpNow = { onBackUpNow?.invoke() },
            reportingChanged = { on -> if (on) CrashReports.start() else CrashReports.stop() },
            trash = onTrash,
        )
    }
    val state by signedIn.state.collectAsState()
    // A stack and not a current screen, because the same screen is now reached
    // from two places: the strip opens Backup over the browser, the menu opens
    // it over Settings, and back has to answer the way it was come to.
    var stack by remember { mutableStateOf(listOf<Screen>(Screen.Browser)) }
    val screen = stack.last()
    fun go(next: Screen) { stack = stack + next }
    fun leave(): Boolean {
        if (stack.size == 1) return false
        stack = stack.dropLast(1)
        return true
    }
    var browser by remember { mutableStateOf<BrowserController?>(null) }
    var parts by remember { mutableStateOf<Map<Part, BrowserController>>(emptyMap()) }
    var part by remember { mutableStateOf(Part.Files) }
    var trash by remember { mutableStateOf<BrowserController?>(null) }
    var people by remember { mutableStateOf<BrowserController?>(null) }
    // The last listing of people/ itself, so the gallery's strip stays put
    // while the people screen is inside one of them.
    var faces by remember { mutableStateOf(emptyList<DavResource>()) }
    var peopleListed by remember { mutableStateOf(false) }
    // A part is listed the first time it is opened rather than at sign-in:
    // three listings for one screen would be two nobody asked for.
    val listed = remember { mutableSetOf<Part>() }
    fun show(next: Part) {
        part = next
        browser = parts[next]?.also { if (listed.add(next)) it.start() }
        // Listed with the gallery, which is where the strip is drawn.
        if (next == Part.Photos && !peopleListed) people?.let { peopleListed = true; it.start() }
    }
    var search by remember { mutableStateOf<SearchController?>(null) }
    var cast by remember { mutableStateOf<CastController?>(null) }
    var music by remember { mutableStateOf<MusicController?>(null) }
    var videos by remember { mutableStateOf<VideoController?>(null) }
    // Collected rather than read off the flow where the bar is drawn. Reading
    // `.value` in composition subscribes to nothing, so the glyph appeared
    // only if something else happened to recompose after the probe answered
    // -- which the emulator caught and no JVM test could have.
    var canSearch by remember { mutableStateOf(false) }
    var calendars by remember { mutableStateOf<CalendarSetup?>(null) }

    MainEffect(Unit) { signedIn.start() }

    // The part a shortcut asked for, taken once it can be shown. Opened from
    // the launcher the app arrives before the server has said which parts it
    // has, so the set-up below asks too, after it has.
    fun takeOpened(): Part? {
        val wanted = Part.entries.firstOrNull { it.name.lowercase() == shortcuts.opened.value } ?: return null
        if (wanted !in parts) return null
        shortcuts.opened.value = null
        return wanted
    }
    val opened by shortcuts.opened.collectAsState()
    MainEffect(opened) { takeOpened()?.let(::show) }

    // Rebuilt when the server changes, and only then -- which excludes the
    // moment before the controller has read it: built then as well, the root
    // was listed twice on every sign-in and redrawn under the finger of
    // whoever tapped first.
    // Taken away when this screen goes, which is signing out and editing the
    // server alike: either way the parts are not known until it comes back.
    DisposableEffect(Unit) { onDispose { shortcuts.offer(emptyList()) } }

    // Keyed on who the server is and not on the whole record, which carries
    // the backup's settings too: ticking a folder threw the screen back to
    // the root and built every controller again (stratus-app#303).
    MainEffect(baseUrl, state.server?.username) {
        if (state.server == null) return@MainEffect
        listed.clear()
        part = Part.Files
        parts = if (container.isStratusAtOrigin()) {
            Part.entries.mapNotNull { p -> container.browser(scope, p.floor, p.timeline)?.let { p to it } }.toMap()
        } else {
            container.browser(scope)?.let { mapOf(Part.Files to it) }.orEmpty()
        }
        trash = if (parts.size > 1) container.browser(scope, Sections.TRASH, trash = true) else null
        people = if (parts.size > 1) container.browser(scope, Sections.PEOPLE) else null
        faces = emptyList()
        peopleListed = false
        show(takeOpened() ?: Part.Files)
        shortcuts.offer(if (parts.size > 1) parts.keys.map { Shortcuts.Section(it.name.lowercase(), it.label) } else emptyList())
        // Asked once, here, rather than when the screen opens: whether the
        // server has SEARCH at all decides whether the bar offers it, and a
        // glyph that appeared a second after the listing did would be worse
        // than either answer.
        search = container.search(scope)?.also { it.start() }
        cast = container.cast(scope)
        music = container.music(scope)
        videos = container.videos(scope)
        calendars = container.calendarSetup()
    }

    MainEffect(people) {
        people?.state?.collect { s ->
            if (s.path.trimEnd('/') == Sections.PEOPLE.trimEnd('/') && !s.busy && s.failure == null) faces = bannerPeople(s.entries)
        }
    }

    MainEffect(search) {
        canSearch = false
        search?.state?.collect { canSearch = it.offered == true }
    }

    // Polled rather than pushed: the backup runs in another process, and reading
    // the same tables it writes is the only way this cannot end up claiming
    // something the queue would disagree with.
    //
    // Only while the app is in front. A LaunchedEffect outlives the activity
    // being stopped, so without this it went on polling every second for as
    // long as the process lived. Coming back is also when a permission can have
    // changed -- in the system settings, or the dialog, which pauses the app
    // while it is up -- which is what resumed() is for (stratus-app#75).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    MainEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            signedIn.resumed()
            while (true) {
                delay(1_000)
                signedIn.refresh()
            }
        }
    }

    videos?.let { ResumeDialog(it) }

    DisposableEffect(screen, browser) {
        back.onBack = when (screen) {
            is Screen.Browser -> browser?.let { { it.goUp() } } ?: { false }
            is Screen.Trash -> { { trash?.goUp() == true || leave() } }
            is Screen.People -> { { people?.goUp() == true || leave() } }
            // A photograph opened from a result is shown over this screen.
            is Screen.Search -> { { browser?.stopViewing() == true || leave() } }
            else -> { { leave() } }
        }
        onDispose { back.onBack = null }
    }

    when (screen) {
        is Screen.Settings -> SettingsScreen(
            serverAddress = state.server?.baseUrl.orEmpty(),
            backupSummary = oneLine(state.backupState),
            onServer = { go(Screen.Server) },
            onBackup = { go(Screen.Backup) },
            // Listed again each time it is opened: what is in it changes with
            // every delete made since.
            onTrash = trash?.let { bin -> { bin.start(); go(Screen.Trash) } },
            reporting = state.reporting.takeIf { CrashReports.available },
            onReporting = { on -> scope.launch { signedIn.setReporting(on) } },
            onClose = { leave() },
        )

        is Screen.Backup -> BackupScreen(
            state = state.backupState,
            failures = state.failures,
            chosenFolders = state.server?.sources?.size ?: 0,
            onChooseFolders = { go(Screen.Sources) },
            onlyOnWifi = state.server?.onlyOnWifi ?: true,
            onOnlyOnWifi = { only -> scope.launch { signedIn.setOnlyOnWifi(only) } },
            onBackUpNow = onBackUpNow,
            onCheckAgain = { scope.launch { signedIn.checkEverythingAgain() } },
            freeing = state.freeing,
            onFreeUp = if (signedIn.canFreeUpSpace) { { scope.launch { signedIn.findFreeable() } } } else null,
            onTrash = signedIn::trashFound,
            onDismissFreeing = signedIn::dismissFreeing,
            onClose = { leave() },
        )

        is Screen.Server -> state.server?.let { server ->
            ServerScreen(
                server = server,
                onSignOut = {
                    scope.launch {
                        signedIn.signOut()
                        // Another server has other pictures at the same paths.
                        TilePictures.clear()
                        onInstancesChanged()
                        stack = listOf(Screen.Browser)
                    }
                },
                onEdit = onEdit,
                calendars = calendars,
                onCalendars = { setup -> scope.launch { container.openCalendars(setup) } },
                onClose = { leave() },
            )
        }

        is Screen.Sources -> {
            MainEffect(Unit) { signedIn.openingFolders() }
            SourcesScreen(
                available = state.folders,
                access = state.access,
                onRequestAccess = onAsk?.let { { signedIn.askForPhotos() } },
                chosen = state.server?.sources.orEmpty(),
                onSave = { chosen ->
                    scope.launch {
                        signedIn.chooseSources(chosen)
                        leave()
                    }
                },
                onClose = { leave() },
            )
        }

        is Screen.Trash -> trash?.let { bin ->
            BrowserScreen(bin, cast = null, onOpenSettings = { leave() }, onClose = { leave() })
        }

        is Screen.People -> people?.let { all ->
            BrowserScreen(
                all, cast,
                onOpenSettings = { go(Screen.Settings) },
                onClose = { leave() },
                cover = { entry -> pictureOf(container, entry) },
                // Everybody, and each one's photographs, are grids as the web's are.
                tiles = { path -> Sections.depth(path, Sections.PEOPLE) in 0..1 },
                videos = videos,
            )
        }

        is Screen.Search -> {
            val finding = search
            val open = browser
            if (finding != null && open != null) {
                SearchScreen(
                    finding,
                    open,
                    cast,
                    onOpenFolder = { folder ->
                        // Out of the search and into the folder: what somebody
                        // wants from a folder they found is to be in it.
                        open.enter(folder)
                        stack = listOf(Screen.Browser)
                    },
                    onClose = { leave() },
                    picture = if (parts.size > 1) { { entry -> pictureOf(container, entry, rows = true) } } else null,
                )
            }
        }

        is Screen.Browser -> {
            // A condition and not `?: return`, which is what this was.
            //
            // An early return out of a composable is legal and the compiler
            // balances the groups for it, but this one leaves and re-enters a
            // branch holding two `SubcomposeLayout`s -- a Scaffold and a lazy
            // list -- every time the controller is rebuilt, and that is the
            // shape the slot table was found corrupted in at dispose
            // (stratus-app#85). Written this way there is nothing to balance,
            // and it says the same thing.
            val open = browser
            if (open != null) {
                // The strip goes through the screen rather than above it: the
                // app's bar has to be the top of the app, and a banner sitting
                // over it made the bar look like part of the listing
                // (stratus-app#140).
                BrowserScreen(
                    open,
                    cast,
                    onOpenSettings = { go(Screen.Settings) },
                    // Offered only where the server answers it, which is the
                    // ordinary negotiation this app makes everywhere: a button
                    // that explained itself on every tap would be a button
                    // most servers could not honour.
                    onSearch = if (canSearch) {
                        {
                            // Read here and not in composition: a tap is a
                            // moment, and the folder somebody is standing in
                            // when they tap is the one the search is offered.
                            search?.opened(open.state.value.path)
                            go(Screen.Search)
                        }
                    } else {
                        null
                    },
                    onEditServer = onEdit,
                    // Files only: Photos, Music and Videos are what a Stratus
                    // generates, and nothing can be put in them.
                    onUpload = if (onUpload != null && part == Part.Files) {
                        { onUpload(open.state.value.path) }
                    } else {
                        null
                    },
                    banner = { BackupStrip(state.backupState) { go(Screen.Backup) } },
                    bottomBar = {
                        Column {
                            music?.let { MiniPlayer(it) }
                            if (parts.size > 1) Parts(part, ::show)
                        }
                    },
                    music = music,
                    videos = videos,
                    playOnTap = part == Part.Music || part == Part.Videos,
                    // A row in the tree has a picture only on a Stratus, which
                    // is the server with more than one part (stratus-app#333).
                    cover = { entry -> pictureOf(container, entry, rows = parts.size > 1) },
                    // Albums under an artist, the other place the web draws a
                    // grid; Photos and Videos are timelines, which always are.
                    tiles = { path -> Sections.depth(path, Part.Music.floor) == 1 },
                    header = if (part == Part.Photos && faces.isNotEmpty()) {
                        {
                            PeopleStrip(
                                faces,
                                picture = { entry -> pictureOf(container, entry) },
                                onPerson = { person -> people?.let { it.enter(person); go(Screen.People) } },
                                onAll = { people?.let { it.enter(DavResource(Sections.PEOPLE, isDirectory = true)); go(Screen.People) } },
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

/** A film left half way: from there, or from the start (stratus-app#334). */
@Composable
private fun ResumeDialog(videos: VideoController) {
    val asking by videos.asking.collectAsState()
    asking?.let { film ->
        AlertDialog(
            onDismissRequest = videos::dismiss,
            title = { Text(film.title) },
            text = { Text(t("You left it at {0}.", clockOf(film.positionMs / 1000))) },
            confirmButton = { TextButton(onClick = { videos.resume() }) { Text(t("Continue")) } },
            dismissButton = { TextButton(onClick = { videos.resume(fromTheStart = true) }) { Text(t("From the start")) } },
        )
    }
}

@Composable
private fun Parts(current: Part, onSelect: (Part) -> Unit) {
    NavigationBar {
        Part.entries.forEach { p ->
            NavigationBarItem(
                selected = p == current,
                onClick = { onSelect(p) },
                // Cleared so that the label is the item's name: the same
                // mark is a row's mark and a menu's action elsewhere.
                icon = { Symbol(p.glyph, Modifier.clearAndSetSemantics {}) },
                label = { Text(p.label) },
            )
        }
    }
}

/** An album's cover, or a photograph's or a recording's thumbnail; nothing for anything else. */
private suspend fun pictureOf(container: AppContainer, entry: DavResource, rows: Boolean = false): ImageBitmap? {
    TilePictures.peek(entry)?.let { return it }
    var answer = container.thumbnails.tile(entry, TILE_PIXELS, rows)
    // A refusal is not an absence: the server was busy, and the tile kept
    // its icon until it left the screen and came back (stratus-app#320).
    // Whoever asked stops this by going away.
    var asked = 1
    while (answer is Thumbnail.NotNow && asked++ < TILE_TRIES) {
        delay(answer.afterMs)
        answer = container.thumbnails.tile(entry, TILE_PIXELS, rows)
    }
    // Decoded off the main thread, which is where a tile asks from: a grid
    // binds dozens at once (stratus-app#236).
    return (answer as? Thumbnail.Picture)
        ?.let { withContext(Dispatchers.Default) { decodePicture(it.bytes) } }
        ?.also { TilePictures.keep(entry, it) }
}

private const val TILE_TRIES = 4

// 300 and not a pixel more: a Stratus rounds up to 96, 300 or 1200 and makes
// only the first two ahead, so 320 was a 1200-pixel decode per film on demand
// -- seconds on one CPU, and the tile gave up before it arrived.
private const val TILE_PIXELS = 300

// A LaunchedEffect runs on the composition's own dispatcher and resumes
// wherever its I/O ended, so the state it writes afterwards is written there
// -- and under the test clock that is where the next frame is composed
// (stratus-app#206, the half #85 left). Pinned for the reason the scopes are.
@Composable
private fun MainEffect(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    LaunchedEffect(*keys) { withContext(Dispatchers.Main.immediate, block) }
}
