package dev.stratus.core.play

import dev.stratus.core.dav.DavResource
import dev.stratus.core.files.FILM_EXTENSIONS
import dev.stratus.core.net.TrustPolicy
import dev.stratus.core.share.ShareLife
import dev.stratus.core.share.ShareLinks
import io.ktor.util.date.getTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * A film for the player: the URL to try, and the one to fall back to when
 * this phone cannot decode what it was given.
 */
data class VideoSource(
    val url: String,
    val title: String,
    /** The server's HLS of the same film, where [url] is the file itself. */
    val fallback: String? = null,
    /** Where to start it, for a film taken up where it was left (stratus-app#334). */
    val startMs: Long = 0,
)

/** The platform's full-screen player, which takes over the screen until it is closed. */
fun interface VideoScreen {
    /**
     * [left] is told where the film has got to and how long it is, where
     * that is known: when it is closed at the latest, and as often before
     * that as the platform finds convenient.
     */
    fun show(source: VideoSource, trust: TrustPolicy, left: (positionMs: Long, durationMs: Long?) -> Unit)
}

/** A film with somewhere to go on from, while somebody is asked whether to. */
data class Resume(val title: String, val positionMs: Long)

/**
 * Which URL a film is played from.
 *
 * **What a phone records is played as it is**: MP4 and QuickTime are what
 * both platforms' players were built for, a range request is all a seek
 * costs, and the server does no work at all. **Everything else is the
 * server's HLS** -- Matroska, AC-3 or DTS sound -- which copies the picture
 * across and re-encodes only what the device could not decode. A file played
 * as it is keeps that HLS as its fallback, for the codec inside a familiar
 * container that the phone turns out not to have.
 *
 * Null for anything the server cannot sign a link to, which is any server
 * that is not a Stratus and anything outside its tree.
 */
fun videoSourceFor(entry: DavResource, links: ShareLinks, nowEpochSeconds: Long): VideoSource? {
    if (entry.isDirectory || !isVideo(entry)) return null
    val direct = links.link(entry.source ?: entry.path, isDirectory = false, life = ShareLife.ADay, nowEpochSeconds = nowEpochSeconds)
        ?: return null
    val hls = "$direct&$HLS"
    val title = entry.name.substringBeforeLast('.')
    return if (extensionOf(entry) in PLAYED_AS_THEY_ARE) {
        VideoSource(direct, title, fallback = hls)
    } else {
        VideoSource(hls, title)
    }
}

/**
 * Playing films in the app, through whichever [VideoScreen] the platform has.
 *
 * **A film left half way is offered from there** (stratus-app#334): where
 * [positions] and a [scope] are given, what the screen reports is written
 * down by the file's own path -- `source`, so it is the same film from Files
 * and from Videos -- and playing it again asks first, through [asking].
 */
class VideoController(
    private val screen: VideoScreen,
    private val links: ShareLinks,
    private val trust: TrustPolicy,
    private val positions: (suspend () -> FilmPositions)? = null,
    private val scope: CoroutineScope? = null,
    private val now: () -> Long = { getTimeMillis() / 1000 },
) {
    private val mutable = MutableStateFlow<Resume?>(null)

    /** The film somebody is being asked about, or null when nobody is. */
    val asking: StateFlow<Resume?> = mutable.asStateFlow()
    private var asked: DavResource? = null

    fun canPlay(entry: DavResource): Boolean =
        !entry.isDirectory && isVideo(entry) && links.signs(entry.source ?: entry.path)

    fun play(entry: DavResource) {
        if (positions == null || scope == null) return show(entry, 0)
        scope.launch {
            // A record that cannot be read is a film from the start and nothing worse.
            val at = try {
                positions().at(keyOf(entry))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (at == null) {
                show(entry, 0)
            } else {
                asked = entry
                mutable.value = Resume(entry.name.substringBeforeLast('.'), at)
            }
        }
    }

    /** Answers [asking]: from where it was left, or from the start. */
    fun resume(fromTheStart: Boolean = false) {
        val entry = asked ?: return
        val at = mutable.value?.positionMs ?: 0
        dismiss()
        show(entry, if (fromTheStart) 0 else at)
    }

    /** Leaves the question unanswered, and the film unplayed. */
    fun dismiss() {
        asked = null
        mutable.value = null
    }

    private fun show(entry: DavResource, startMs: Long) {
        val source = videoSourceFor(entry, links, now()) ?: return
        val key = keyOf(entry)
        screen.show(source.copy(startMs = startMs), trust) { position, duration ->
            if (positions != null) {
                scope?.launch {
                    try {
                        positions().left(key, position, duration, getTimeMillis())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Not remembered, which is a film from the start next time.
                    }
                }
            }
        }
    }

    private fun keyOf(entry: DavResource) = entry.source ?: entry.path
}

private fun extensionOf(entry: DavResource) = entry.name.substringAfterLast('.', "").lowercase()

private fun isVideo(entry: DavResource): Boolean {
    val type = entry.contentType?.substringBefore(';')?.trim()?.lowercase()
    if (type != null && type.startsWith("video/")) return true
    return extensionOf(entry) in VIDEO
}

private const val HLS = "hls=index.m3u8"
private val PLAYED_AS_THEY_ARE = setOf("mp4", "m4v", "mov")
private val VIDEO = FILM_EXTENSIONS
