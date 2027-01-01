package dev.stratus.core.media

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import dev.stratus.core.sql.use
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The thumbnails already fetched, on disk (stratus-app#320): [Thumbnails]
 * remembered sixteen megabytes for as long as the process lived, so every
 * cold start downloaded the grid again.
 *
 * Rows in the cache database rather than files of their own: a tile is
 * fifteen to thirty kilobytes, which SQLite holds well, and signing out
 * already empties that file. Bounded by bytes, oldest fetched first -- not
 * least recently seen, which would be a write for every tile drawn.
 */
class KeptThumbnails(
    private val connection: SQLiteConnection,
    private val io: CoroutineDispatcher = Dispatchers.Default,
    private val most: Long = MOST_BYTES,
) {
    private var sinceTrim = 0

    suspend fun get(key: String): ByteArray? = withContext(io) {
        connection.prepare("SELECT bytes FROM thumbnails WHERE key = ?").use { statement ->
            statement.bindText(1, key)
            if (statement.step()) statement.getBlob(0) else null
        }
    }

    suspend fun put(key: String, bytes: ByteArray, at: Long) = withContext(io) {
        connection.prepare(
            "INSERT INTO thumbnails (key, size, fetched_at, bytes) VALUES (?, ?, ?, ?) " +
                "ON CONFLICT (key) DO UPDATE SET size = excluded.size, fetched_at = excluded.fetched_at, bytes = excluded.bytes",
        ).use { statement ->
            statement.bindText(1, key)
            statement.bindLong(2, bytes.size.toLong())
            statement.bindLong(3, at)
            statement.bindBlob(4, bytes)
            statement.step()
        }
        // Counting is a walk of the table, so not after every tile of a grid.
        if (++sinceTrim >= TRIM_EVERY) {
            sinceTrim = 0
            trim()
        }
    }

    private fun trim() {
        var held = connection.prepare("SELECT COALESCE(SUM(size), 0) FROM thumbnails").use { statement ->
            statement.step()
            statement.getLong(0)
        }
        if (held <= most) return
        // Down to three quarters, so the next few hundred tiles fit without another round.
        val gone = mutableListOf<String>()
        connection.prepare("SELECT key, size FROM thumbnails ORDER BY fetched_at, key").use { statement ->
            while (held > most * 3 / 4 && statement.step()) {
                gone += statement.getText(0)
                held -= statement.getLong(1)
            }
        }
        connection.execSQL("BEGIN")
        try {
            connection.prepare("DELETE FROM thumbnails WHERE key = ?").use { statement ->
                for (key in gone) {
                    statement.bindText(1, key)
                    statement.step()
                    statement.reset()
                }
            }
            connection.execSQL("COMMIT")
        } catch (e: Throwable) {
            connection.execSQL("ROLLBACK")
            throw e
        }
    }

    companion object {
        /** Some three thousand tiles: a few years of a timeline scrolled through. */
        const val MOST_BYTES = 64L * 1024 * 1024
        private const val TRIM_EVERY = 32
    }
}
