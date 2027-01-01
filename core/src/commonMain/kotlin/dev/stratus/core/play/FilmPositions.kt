package dev.stratus.core.play

import androidx.sqlite.SQLiteConnection
import dev.stratus.core.sql.use
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Where each film was left, on the phone (stratus-app#334), so that one
 * closed half way is offered from there the next time.
 *
 * By the file's path and nothing else: a film replaced under the same name
 * is offered from a moment that means nothing in it, which costs one tap on
 * "from the start". Rows in the cache database, which signing out empties,
 * and only the last [most] films left: nobody goes back to the two hundred
 * and first.
 */
class FilmPositions(
    private val connection: SQLiteConnection,
    private val io: CoroutineDispatcher = Dispatchers.Default,
    private val most: Int = MOST,
) {
    /** Where [path] was left, or null for a film never opened, barely begun or watched to its end. */
    suspend fun at(path: String): Long? = withContext(io) {
        connection.prepare("SELECT position_ms FROM film_positions WHERE path = ?").use { statement ->
            statement.bindText(1, path)
            if (statement.step()) statement.getLong(0) else null
        }
    }

    /**
     * Notes that [path] was left at [positionMs] of [durationMs], at the
     * moment [at]. One left where [resumeAt] would not take it up again is
     * forgotten instead, which is what watching to the end does.
     */
    suspend fun left(path: String, positionMs: Long, durationMs: Long?, at: Long) = withContext(io) {
        if (resumeAt(positionMs, durationMs) == null) {
            connection.prepare("DELETE FROM film_positions WHERE path = ?").use { statement ->
                statement.bindText(1, path)
                statement.step()
            }
            return@withContext
        }
        connection.prepare(
            "INSERT INTO film_positions (path, position_ms, left_at) VALUES (?, ?, ?) " +
                "ON CONFLICT (path) DO UPDATE SET position_ms = excluded.position_ms, left_at = excluded.left_at",
        ).use { statement ->
            statement.bindText(1, path)
            statement.bindLong(2, positionMs)
            statement.bindLong(3, at)
            statement.step()
        }
        connection.prepare(
            "DELETE FROM film_positions WHERE path NOT IN " +
                "(SELECT path FROM film_positions ORDER BY left_at DESC, path LIMIT ?)",
        ).use { statement ->
            statement.bindLong(1, most.toLong())
            statement.step()
        }
    }

    companion object {
        const val MOST = 200
    }
}

/**
 * Where to take a film up again, or null for one that is better started
 * over: left in its first half minute, which is somebody who looked and
 * closed it, or in its last, which is the credits.
 */
fun resumeAt(positionMs: Long, durationMs: Long?): Long? = when {
    positionMs < EDGE_MS -> null
    durationMs != null && durationMs > 0 && positionMs > durationMs - EDGE_MS -> null
    else -> positionMs
}

private const val EDGE_MS = 30_000L
