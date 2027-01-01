package dev.stratus.core.backup

import dev.stratus.core.crypto.fastSha256
import dev.stratus.core.dav.DavClient
import dev.stratus.core.dav.DavError
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.readByteArray

/** What can leave the phone: [localIds] verified byte for byte, and how much space they hold. */
data class Freeable(
    val localIds: List<String>,
    val bytes: Long,
    /** On the server at the right size, under an ETag that is not a SHA-256: nothing here can say it is the same file. */
    val unverifiable: Int,
)

/**
 * Which photographs the phone can let go of (stratus-app#270): the ones the
 * server holds **now**, byte for byte.
 *
 * Not the settled record, which says what was sent once and only ever grows:
 * a file deleted on the server since is settled for ever. So each candidate's
 * month is listed again, and a file is offered only where the server's ETag is
 * a SHA-256 and the phone's bytes hash to it -- which is what a Stratus's ETag
 * is. A server whose ETag is anything else offers nothing, because a file the
 * same size is not the same file.
 *
 * A Live Photo is left alone: its two halves would both have to be proved,
 * and only iOS has them, where this does not run.
 */
class FreeUpSpace(
    private val assets: AssetSource,
    private val layout: RemoteLayout,
    private val dav: DavClient,
    /** What was hashed before, or null to read everything every time. */
    private val digests: Digests? = null,
) {
    /** [checked] is told the bytes hashed so far and of how many. */
    suspend fun find(
        sources: Set<String>,
        queued: Set<String>,
        checked: (done: Long, of: Long) -> Unit = { _, _ -> },
    ): Freeable {
        val library = assets.assets(sources)
        digests?.keepOnly(library.mapTo(mutableSetOf()) { it.localId })
        val candidates = library.filter { it.motion == null && it.localId !in queued }
        val byFolder = candidates.groupBy { layout.directoryFor(it) }

        val toHash = mutableListOf<Pair<Asset, String>>()
        var unverifiable = 0
        for ((folder, inIt) in byFolder) {
            val held = try {
                dav.list(folder).associateBy { it.path.trim('/') }
            } catch (_: DavError.NotFound) {
                emptyMap()
            }
            for (asset in inIt) {
                val there = held[layout.pathFor(asset).trim('/')] ?: continue
                if (there.isDirectory || there.size != asset.sizeBytes) continue
                val etag = there.etag?.lowercase()
                if (etag == null || !SHA256_HEX.matches(etag)) unverifiable++ else toHash += asset to etag
            }
        }

        val of = toHash.sumOf { it.first.sizeBytes }
        var done = 0L
        val verified = mutableListOf<Asset>()
        for ((asset, etag) in toHash) {
            val digest = digests?.of(asset) ?: assets.open(asset.localId, AssetPart.Still).use { source ->
                hashOf(source) { read -> checked(done + read, of) }
            }.also { digests?.keep(asset, it) }
            done += asset.sizeBytes
            checked(done, of)
            if (digest == etag) verified += asset
        }
        return Freeable(verified.map { it.localId }, verified.sumOf { it.sizeBytes }, unverifiable)
    }

    private fun hashOf(source: RawSource, read: (Long) -> Unit): String {
        val sha = fastSha256()
        val buffer = Buffer()
        var total = 0L
        while (true) {
            val n = source.readAtMostTo(buffer, CHUNK)
            if (n < 0) break
            val bytes = buffer.readByteArray()
            sha.update(bytes)
            total += bytes.size
            read(total)
        }
        return sha.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    private companion object {
        val SHA256_HEX = Regex("[0-9a-f]{64}")
        const val CHUNK = 256L * 1024
    }
}
