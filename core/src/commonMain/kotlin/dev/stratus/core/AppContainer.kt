package dev.stratus.core

import dev.stratus.core.calendars.CalendarHandoff
import dev.stratus.core.calendars.CalendarSetup
import dev.stratus.core.calendars.calendarSetup
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.stratus.core.backup.AssetSource
import dev.stratus.core.backup.Backup
import dev.stratus.core.backup.HandOverBudget
import dev.stratus.core.backup.BackupDatabase
import dev.stratus.core.backup.Connection
import dev.stratus.core.backup.KeptConnections
import dev.stratus.core.backup.Network
import dev.stratus.core.backup.PickedFiles
import dev.stratus.core.backup.Transport
import dev.stratus.core.cast.CastController
import dev.stratus.core.cast.Caster
import dev.stratus.core.dav.DavClient
import dev.stratus.core.dav.DavResource
import dev.stratus.core.documents.DocumentRef
import dev.stratus.core.documents.DocumentTree
import dev.stratus.core.files.BrowserController
import dev.stratus.core.play.MusicController
import dev.stratus.core.play.MusicLibrary
import dev.stratus.core.play.Player
import dev.stratus.core.play.VideoController
import dev.stratus.core.play.VideoScreen
import io.ktor.util.date.getTimeMillis
import dev.stratus.core.files.isStratusAtOrigin
import dev.stratus.core.files.FileHandoff
import dev.stratus.core.files.QueuedHandUploads
import dev.stratus.core.files.SearchController
import dev.stratus.core.media.Memory
import dev.stratus.core.media.Thumbnails
import dev.stratus.core.media.memoryOn
import dev.stratus.core.media.slideshow
import dev.stratus.core.server.Server
import dev.stratus.core.server.ServerStore
import dev.stratus.core.net.Credentials
import dev.stratus.core.net.DavProber
import dev.stratus.core.net.TrustPolicy
import dev.stratus.core.net.hostPortOf
import dev.stratus.core.net.stratusHttpClient
import dev.stratus.core.share.LinkSharing
import dev.stratus.core.share.LinkSupport
import dev.stratus.core.share.ShareKey
import dev.stratus.core.share.ShareLinks
import dev.stratus.core.share.Sharing
import dev.stratus.core.session.Ask
import dev.stratus.core.session.AskedOnce
import dev.stratus.core.session.SignedInController
import dev.stratus.core.signin.SignInController
import dev.stratus.core.store.ConsentStore
import dev.stratus.core.store.ReportingConsent
import dev.stratus.core.store.SecureStore
import dev.stratus.core.store.TrustStore
import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.Url
import kotlinx.coroutines.CoroutineScope

/**
 * Everything the app is made of, assembled where the platform pieces are known.
 *
 * It holds the one server somebody has signed in to (stratus-app#131).
 *
 * **Wiring only.** Nothing here can be tested -- it opens a database, builds
 * HTTP clients and reads the keychain -- so anything with a decision in it
 * belongs one level down, where a test can reach it. That is what [backup] is.
 */
class AppContainer(
    private val engine: (TrustPolicy) -> HttpClientEngine,
    private val secure: SecureStore,
    private val handoff: FileHandoff,
    private val sharing: LinkSharing,
    private val caster: Caster,
    databasePath: String,
    /** Where photographs come from on this platform. */
    val assets: AssetSource,
    /**
     * Told when the server changes, for a platform that lists storage
     * locations of its own -- Android's Files app does (stratus-app#104).
     */
    serversChanged: suspend () -> Unit = {},
    /** The folders a share can be sent straight into, whenever they change (stratus-app#269). */
    private val foldersChanged: suspend (List<String>) -> Unit = {},
    /** See [Backup]'s own parameter: the one thing a platform answers differently. */
    private val transports: (suspend (Connection, Server) -> Transport)? = null,
    private val liveTransfers: (suspend () -> Set<String>)? = null,
    /** See [Backup]'s own parameter: where transfers are handed over, how many at once. */
    private val handOverAtMost: HandOverBudget? = null,
    /** What this connection costs, which only the platform knows (stratus-app#133). */
    private val network: Network = Network { false },
    /** The platform's player, or null where there is none yet. */
    private val player: Player? = null,
    /** The platform's full-screen film player, or null where there is none. */
    private val videoScreen: VideoScreen? = null,
    /** What calendars and contacts are handed to (stratus-app#185), or null where nothing takes them. */
    private val calendars: CalendarHandoff? = null,
    /** Where files picked to upload by hand are read from (stratus-app#127), or null where nothing picks one. */
    val picked: PickedFiles? = null,
) {
    private val instances = ServerStore(secure, serversChanged)

    // Opened once and kept: SQLite does not want a connection per question, and
    // the file is a cache, so losing it costs a rebuild and nothing else.
    private val database by lazy {
        BackupDatabase(BundledSQLiteDriver().open(databasePath))
    }

    /** The one place a server turns into something that can make requests. */
    private val trust = TrustStore(secure)

    // Kept because the browser and the caster both ask, and the answer belongs
    // to the server rather than to either of them.
    private var links: LinkSupport? = null

    // Kept rather than built per call, because a client is a connection pool
    // and a pool nobody keeps is a handshake per request (stratus-app#151).
    // What it may be kept across is the piece's own decision.
    private val connections = KeptConnections(
        credentials = { instances.credentials() },
        pinOf = { trust.pins()[hostPortOf(it.baseUrl)] },
        build = { instance, credentials, pin ->
            val client = stratusHttpClient(engine(TrustPolicy(pin)), credentials)
            Connection(client, DavClient(client, instance.baseUrl))
        },
    )

    val backup: Backup by lazy {
        if (transports == null) {
            Backup(instances, database, assets, connections, network = network, picked = picked, foldersChanged = foldersChanged)
        } else {
            Backup(
                instances, database, assets, connections, transports, liveTransfers, network, handOverAtMost, picked,
                foldersChanged = foldersChanged,
            )
        }
    }

    /** Whether crash reports may be sent, which the platform reads before anything else runs. */
    val reporting = ReportingConsent(secure)

    fun signIn(scope: CoroutineScope): SignInController = SignInController(
        prober = DavProber { creds, policy -> stratusHttpClient(engine(policy), creds) },
        instances = instances,
        consent = ConsentStore(secure),
        trust = trust,
        scope = scope,
    )

    fun signedIn(
        ask: ((Set<Ask>) -> Unit)?,
        /** Starts a pass now, which is the platform's to arrange. */
        backUpNow: () -> Unit = {},
        reportingChanged: (Boolean) -> Unit,
        /** Moves photographs to the system's trash, asking first; null where nothing can (stratus-app#270). */
        trash: ((List<String>) -> Unit)? = null,
    ) = SignedInController(
        instances, backup, reporting, ::signOut, ask, AskedOnce(secure, "notifications-asked"),
        reportingChanged, backUpNow, trash,
    )

    suspend fun current(): Server? = instances.instance()

    /**
     * Signs out, forgetting the server and everything cached about it.
     *
     * Both halves together, and the second is not tidying-up: signing out is
     * the only way to a different server (stratus-app#131), and a different
     * server has settled nothing -- carrying the record across would be a
     * camera roll that never gets backed up again.
     */
    suspend fun signOut() {
        backup.forgetHandUploads()
        instances.clear()
        database.clear()
        connections.clear()
        links = null
        foldersChanged(emptyList())
    }

    /**
     * How to reach the server carrying nothing at all.
     *
     * The same trust as everywhere else -- a pinned certificate is still pinned
     * -- and deliberately no credentials: a check for whether a signed link
     * works would succeed against any server if it were authenticated.
     */
    private suspend fun linkSupportFor(instance: Server): LinkSupport {
        links?.let { return it }
        val policy = TrustPolicy(trust.pins()[hostPortOf(instance.baseUrl)])
        return LinkSupport(stratusHttpClient(engine(policy), null)).also { links = it }
    }

    /**
     * What signs links for the server, with its key asked for now so the
     * first link does not wait on it. The key is the connection's, so every
     * signer made here shares one.
     */
    private suspend fun linksFor(instance: Server, credentials: Credentials): ShareLinks {
        val key = connections.to(instance)?.dav?.shareKey ?: ShareKey { null }
        key.load()
        return ShareLinks(instance.baseUrl, credentials.username, key)
    }

    /**
     * Casting for the server, or null when there is none. Built here because
     * only the composition root knows both the certificate it was trusted by
     * and the sender this phone has.
     */
    suspend fun cast(scope: CoroutineScope): CastController? {
        val instance = instances.instance() ?: return null
        val credentials = instances.credentials() ?: return null
        return CastController(
            caster = caster,
            links = linksFor(instance, credentials),
            // A television has nobody to ask about a certificate, so a server
            // vouched for by this device alone is one it cannot fetch from.
            certificateIsPinned = Url(instance.baseUrl).protocol.name == "https" &&
                hostPortOf(instance.baseUrl) in trust.pins(),
            support = linkSupportFor(instance),
            scope = scope,
        )
    }

    /** Playing music in the app, or null where this platform has no player or nobody is signed in. */
    suspend fun music(scope: CoroutineScope): MusicController? {
        val player = player ?: return null
        val instance = instances.instance() ?: return null
        val credentials = instances.credentials() ?: return null
        return MusicController(
            player,
            linksFor(instance, credentials),
            cover = { album -> thumbnails.cover(album, COVER_PIXELS) },
            trust = TrustPolicy(trust.pins()[hostPortOf(instance.baseUrl)]),
            scope = scope,
        )
    }

    /**
     * The music as a tree for a car, a watch and the Assistant
     * (stratus-app#267), with the trust the player needs to fetch from it.
     * Null when nobody is signed in.
     */
    suspend fun musicLibrary(): Pair<MusicLibrary, TrustPolicy>? {
        val instance = instances.instance() ?: return null
        val credentials = instances.credentials() ?: return null
        val connection = connections.to(instance) ?: return null
        val library = MusicLibrary(
            connection.dav,
            linksFor(instance, credentials),
            cover = { album -> thumbnails.cover(album, COVER_PIXELS) },
            stratus = connection.dav.isStratusAtOrigin(),
            now = { getTimeMillis() / 1000 },
        )
        return library to TrustPolicy(trust.pins()[hostPortOf(instance.baseUrl)])
    }

    /** Playing films in the app, or null where this platform cannot or nobody is signed in. */
    suspend fun videos(): VideoController? {
        val screen = videoScreen ?: return null
        val instance = instances.instance() ?: return null
        val credentials = instances.credentials() ?: return null
        return VideoController(
            screen,
            linksFor(instance, credentials),
            TrustPolicy(trust.pins()[hostPortOf(instance.baseUrl)]),
        )
    }

    /**
     * What the server will draw of a file, for everything that shows a grid.
     *
     * Here rather than inside one screen because the budget it keeps is the
     * server's: a picker and a listing asking at once are the same forty
     * requests (stratus-app#130).
     */
    val thumbnails = Thumbnails(instances, connections, onDisk = { database.thumbnails() })

    /**
     * The library as a tree of documents, for the platform's own file picker.
     *
     * One per process and not per request: it holds the listings the picker
     * has been given, and a second copy would answer from an empty cache and
     * fetch everything again.
     */
    fun documents(scope: CoroutineScope, changed: (DocumentRef) -> Unit): DocumentTree =
        DocumentTree(instances, connections, thumbnails, scope, changed)

    /** What setting this phone's calendars and contacts up would hand over, or null when nothing would. */
    suspend fun calendarSetup(): CalendarSetup? {
        val handoff = calendars ?: return null
        val instance = instances.instance() ?: return null
        val credentials = instances.credentials() ?: return null
        val stratus = !handoff.toDavx5 && isStratusAtOrigin()
        return calendarSetup(instance.baseUrl, credentials, handoff.toDavx5, stratus)
    }

    suspend fun openCalendars(setup: CalendarSetup) {
        calendars?.open(setup)
    }

    /** Null when nobody is signed in, which is the only state it can be built from. */
    /** Whether the server is a Stratus pointed at its origin, so the app can show its sections. */
    suspend fun isStratusAtOrigin(): Boolean {
        val instance = instances.instance() ?: return false
        return connections.to(instance)?.dav?.isStratusAtOrigin() == true
    }

    suspend fun browser(
        scope: CoroutineScope,
        floor: String = "/",
        timeline: Boolean = false,
        trash: Boolean = false,
    ): BrowserController? {
        val instance = instances.instance() ?: return null
        val connection = connections.to(instance) ?: return null
        val credentials = instances.credentials() ?: return null
        return BrowserController(
            connection.dav,
            handoff,
            scope,
            Sharing(linksFor(instance, credentials), sharing, linkSupportFor(instance)),
            floor,
            timeline,
            uploads = picked?.let { QueuedHandUploads(backup) },
            trash = trash,
        )
    }

    /** Today's photograph from an earlier year, for the home screen widget (stratus-app#266). */
    suspend fun memory(year: Int, month: Int, day: Int): Memory? {
        val instance = instances.instance() ?: return null
        val connection = connections.to(instance) ?: return null
        return memoryOn(connection.dav, year, month, day)
    }

    /** The screen saver's photographs (stratus-app#271); null signed out or on a server with no timeline. */
    suspend fun slideshow(seed: Long): List<DavResource>? {
        val instance = instances.instance() ?: return null
        val connection = connections.to(instance) ?: return null
        return slideshow(connection.dav, seed)
    }

    /** Finding a file by a word of its name, where the server has the method. */
    suspend fun search(scope: CoroutineScope): SearchController? {
        val instance = instances.instance() ?: return null
        val connection = connections.to(instance) ?: return null
        return SearchController(connection.dav, scope)
    }
}

/** Big enough for a lock screen, small enough to hand to a player with every track of an album. */
private const val COVER_PIXELS = 300
