package dev.stratus.core.backup

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import dev.stratus.core.sql.use
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The SHA-256 of photographs already read once, for [FreeUpSpace]
 * (stratus-app#321): it hashed the whole camera roll every time its screen
 * was opened, minutes of it, to learn what it learned the time before.
 *
 * Kept by the library's id with the size and the moment beside it, so a
 * photograph edited into something else is read again. What the server
 * holds is never kept: that is asked every time.
 */
class Digests(
    private val connection: SQLiteConnection,
    private val io: CoroutineDispatcher = Dispatchers.Default,
) {
    suspend fun of(asset: Asset): String? = withContext(io) {
        connection.prepare("SELECT sha256 FROM digests WHERE local_id = ? AND size = ? AND taken_at = ?").use { statement ->
            statement.bindText(1, asset.localId)
            statement.bindLong(2, asset.sizeBytes)
            statement.bindLong(3, asset.capturedAtEpochMs)
            if (statement.step()) statement.getText(0) else null
        }
    }

    suspend fun keep(asset: Asset, sha256: String) = withContext(io) {
        connection.prepare(
            "INSERT INTO digests (local_id, size, taken_at, sha256) VALUES (?, ?, ?, ?) " +
                "ON CONFLICT (local_id) DO UPDATE SET size = excluded.size, taken_at = excluded.taken_at, sha256 = excluded.sha256",
        ).use { statement ->
            statement.bindText(1, asset.localId)
            statement.bindLong(2, asset.sizeBytes)
            statement.bindLong(3, asset.capturedAtEpochMs)
            statement.bindText(4, sha256)
            statement.step()
        }
        Unit
    }

    /** Forgets every photograph not among [localIds], which is what has left the phone. */
    suspend fun keepOnly(localIds: Set<String>) = withContext(io) {
        val gone = connection.prepare("SELECT local_id FROM digests").use { statement ->
            buildList { while (statement.step()) add(statement.getText(0)) }
        }.filterNot { it in localIds }
        if (gone.isEmpty()) return@withContext
        connection.execSQL("BEGIN")
        try {
            connection.prepare("DELETE FROM digests WHERE local_id = ?").use { statement ->
                for (id in gone) {
                    statement.bindText(1, id)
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
}
