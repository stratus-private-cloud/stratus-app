package dev.stratus.core.share

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

/**
 * The key a Stratus signs its share links with, read from the server.
 *
 * It was derived here from the password, which is what let anybody holding a
 * link test passwords against it (stratus-backend#661). The server keys it
 * with a secret of its own now and answers it, to whoever signs in, as the
 * `share-key` property of its origin. Any other server answers none, and
 * nothing is signed there -- which nothing could open anyway.
 *
 * One per connection and shared by everything that signs, so a read that
 * failed for one screen is made good for all of them by the next that asks.
 * Kept in memory only: everything a link is for needs the server reachable.
 */
class ShareKey(private val read: suspend () -> ByteArray?) {
    private val lock = Mutex()

    /** What has been read so far, for callers that cannot suspend. */
    @Volatile
    var bytes: ByteArray? = null
        private set

    /** The key, asking the server only while there is none. */
    suspend fun load(): ByteArray? = bytes ?: lock.withLock { bytes ?: read()?.also { bytes = it } }

    /**
     * Asks again, for a link the server has just refused: a database started
     * over has a new secret under the same password. Keeps the old key when
     * the server cannot be asked. True when the key changed.
     */
    suspend fun renew(): Boolean = lock.withLock {
        val fresh = read() ?: return@withLock false
        val changed = !fresh.contentEquals(bytes)
        bytes = fresh
        changed
    }

    companion object {
        /** A key already in hand. */
        fun of(bytes: ByteArray) = ShareKey { bytes }.also { it.bytes = bytes }
    }
}
