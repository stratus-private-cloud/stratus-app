package dev.stratus.core

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import android.provider.DocumentsContract
import dev.stratus.core.backup.AndroidAssetSource
import dev.stratus.core.backup.AndroidPickedFiles
import dev.stratus.core.calendars.Davx5Handoff
import dev.stratus.core.backup.AndroidNetwork
import dev.stratus.core.cast.AndroidRelay
import dev.stratus.core.cast.AndroidSsdpSocket
import dev.stratus.core.cast.Caster
import dev.stratus.core.cast.CasterProvider
import dev.stratus.core.cast.Casters
import dev.stratus.core.cast.NoCaster
import dev.stratus.core.cast.dlna.DlnaCaster
import dev.stratus.core.cast.dlna.DlnaControl
import dev.stratus.core.backup.ShareTargets
import dev.stratus.core.files.AndroidFileHandoff
import dev.stratus.core.play.AndroidPlayer
import dev.stratus.core.play.AndroidVideoScreen
import dev.stratus.core.net.MOST_AT_ONCE_PER_HOST
import dev.stratus.core.net.PinnedHostnameVerifier
import dev.stratus.core.net.PinningTrustManager
import dev.stratus.core.net.pinnedSocketFactory
import dev.stratus.core.share.AndroidLinkSharing
import dev.stratus.core.store.CachedSecureStore
import dev.stratus.core.store.AndroidSecureStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.Dispatcher
import javax.net.ssl.HttpsURLConnection

@Volatile private var shared: AppContainer? = null

/**
 * What the documents provider is declared as in the manifest, after the
 * application id. One copy, because the provider reads it and this file
 * writes to it.
 */
const val DOCUMENTS_AUTHORITY_SUFFIX = ".documents"

/**
 * Assembled here rather than in `:ui` so the engine, the keystore and the
 * Android file APIs stay out of the interface module entirely.
 *
 * One per process, because the application, the activity and the backup worker
 * all ask: three containers were three connections to one database file, and
 * the status poll met the worker's writes as `database is locked`
 * (STRATUS-APP-1). The single-thread dispatcher in
 * [dev.stratus.core.backup.BackupDatabase] only serialises one connection.
 */
fun appContainer(context: Context): AppContainer =
    shared ?: synchronized(AppContainer::class) {
        shared ?: build(context.applicationContext).also { shared = it }
    }

private fun build(application: Context): AppContainer {
    return AppContainer(
        engine = { policy ->
            OkHttp.create {
                // Both halves, because a home server usually fails both checks:
                // nothing vouches for the certificate *and* the name on it is
                // wrong, and only the second one reports through the verifier.
                val trust = PinningTrustManager(policy)
                config {
                    sslSocketFactory(pinnedSocketFactory(trust), trust)
                    hostnameVerifier(
                        PinnedHostnameVerifier(policy, HttpsURLConnection.getDefaultHostnameVerifier()),
                    )
                    // One client serves the whole app now (stratus-app#151),
                    // so the engine's own ceiling is the app's. See the
                    // constant for why five is not enough.
                    dispatcher(Dispatcher().apply { maxRequestsPerHost = MOST_AT_ONCE_PER_HOST })
                }
            }
        },
        secure = CachedSecureStore(AndroidSecureStore(application)),
        handoff = AndroidFileHandoff(application),
        sharing = AndroidLinkSharing(application),
        caster = Casters(
            listOf(
                casterFor(application),
                // A renderer is driven over plain http on the local network,
                // so its client has none of the server's pinning: nothing it
                // talks to is the server.
                DlnaCaster(
                    AndroidSsdpSocket(application),
                    DlnaControl(HttpClient(OkHttp)),
                    castScope,
                    // The server reached the way the system trusts it, as a
                    // renderer would: a pinned certificate is one the phone
                    // can check and the relay's own client cannot yet.
                    AndroidRelay(application, HttpClient(OkHttp), castScope),
                ),
            ),
            castScope,
        ),
        databasePath = application.filesDir.resolve("backup.db").absolutePath,
        assets = AndroidAssetSource(application),
        picked = AndroidPickedFiles(application),
        calendars = Davx5Handoff(application),
        network = AndroidNetwork(application),
        player = AndroidPlayer(application),
        videoScreen = AndroidVideoScreen(application),
        // Files keeps the storage locations a provider offers until something
        // tells it they moved, so a server added or removed would otherwise
        // not show up there until the next reboot (stratus-app#104).
        foldersChanged = { folders ->
            runCatching { ShareTargets.publish(application, folders) }
                .onFailure { Log.w("Stratus", "share targets not published", it) }
        },
        serversChanged = {
            runCatching {
                application.contentResolver.notifyChange(
                    DocumentsContract.buildRootsUri(application.packageName + DOCUMENTS_AUTHORITY_SUFFIX),
                    null,
                )
            }
        },
    )
}

/** Casting outlives any screen, so it has the process's own scope. */
private val castScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** The manifest entry a build that carries a Chromecast sender names it under. */
const val CASTER_PROVIDER = "dev.stratus.cast.PROVIDER"

/**
 * The Chromecast sender where the build has one, and the whole app minus the
 * Chromecasts where it has not.
 *
 * The Cast SDK is proprietary and F-Droid refuses it, so it lives in
 * `:googleCast` and only the `play` flavor links that (stratus-app#288). It is
 * found by name from the manifest, the way the SDK finds its own options,
 * because this module has no flavors to choose it with and everything that
 * asks for the container -- a worker, a provider -- asks from here.
 */
fun casterFor(context: Context): Caster {
    val provider = context.packageManager
        .getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        .metaData?.getString(CASTER_PROVIDER) ?: return NoCaster()
    return (Class.forName(provider).getDeclaredConstructor().newInstance() as CasterProvider).caster(context)
}
