package dev.stratus.core.backup

import androidx.sqlite.SQLiteConnection
import dev.stratus.core.media.KeptThumbnails
import dev.stratus.core.play.FilmPositions
import dev.stratus.core.sql.use
import androidx.sqlite.execSQL
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The one database file, and the schema in it.
 *
 * Separate from [BackupCache] because the schema belongs to the file while a
 * cache belongs to the work: the stores over it are narrow views of the same
 * connection.
 */
class BackupDatabase(
    private val connection: SQLiteConnection,
    // One thread at a time, because the connection is shared and SQLite's is
    // not safe to use from two at once: the status poll and a resume reading
    // together was a SIGSEGV in the native library, found by the end-to-end
    // suite (stratus-app#78).
    private val io: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
) {
    private val schema = Mutex()
    private var migrated = false

    /**
     * Applies the schema once, before anything is handed out.
     *
     * Every accessor does this rather than trusting a caller to have called
     * [migrate] first. That rule was kept by memory in five places and the sixth
     * would have been a missing table at runtime, on somebody's phone, in a
     * background pass nobody is watching.
     */
    private suspend fun ready() {
        if (migrated) return
        schema.withLock { if (!migrated) { migrate(); migrated = true } }
    }

    suspend fun cache(): BackupCache {
        ready()
        return BackupCache(connection, io)
    }

    suspend fun pending(): PendingStore {
        ready()
        return PendingStore(connection, io)
    }

    suspend fun journal(): BackupJournal {
        ready()
        return BackupJournal(connection, io)
    }

    suspend fun mark(): BackupMark {
        ready()
        return BackupMark(connection, io)
    }

    suspend fun digests(): Digests {
        ready()
        return Digests(connection, io)
    }

    suspend fun thumbnails(): KeptThumbnails {
        ready()
        return KeptThumbnails(connection, io)
    }

    suspend fun filmPositions(): FilmPositions {
        ready()
        return FilmPositions(connection, io)
    }

    suspend fun recentFolders(): RecentFolders {
        ready()
        return RecentFolders(connection, io)
    }

    /**
     * Writes the schema, throwing away anything older.
     *
     * **One schema, rewritten rather than migrated** (stratus-app#131). The six
     * stepped versions this replaces carried an `instance` column through every
     * table, and the app holds one server now -- so there was a choice between
     * keeping that column forever at one value and dropping it. Nothing is
     * deployed anywhere but a test phone, and this file is a cache: what is in
     * it is rebuildable by walking the server, and what is not -- the queue --
     * is a pass away from being queued again. So an older file is dropped.
     *
     * The rule from here is the ordinary one: a migration is added, never
     * edited, and the next number is 14.
     */
    suspend fun migrate() = withContext(io) {
        if (version() < 7) rewrite()
        if (version() < 8) {
            // Files picked by hand share the queue with the camera roll
            // (stratus-app#127): where a row's bytes are, and which numbered
            // copy of its name it is trying while that is not settled yet.
            connection.execSQL("ALTER TABLE pending ADD COLUMN origin TEXT NOT NULL DEFAULT 'Library'")
            connection.execSQL("ALTER TABLE pending ADD COLUMN numbered INTEGER")
            connection.execSQL("PRAGMA user_version = 8")
        }
        if (version() < 9) {
            connection.execSQL("CREATE TABLE recent_folders (path TEXT PRIMARY KEY, used_at INTEGER NOT NULL)")
            connection.execSQL("PRAGMA user_version = 9")
        }
        if (version() < 10) {
            // What is sent next is asked once a file, newest first, and the
            // primary key alone made each of those a scan and a sort of the
            // whole queue -- fifty thousand rows of it on a first backup
            // (stratus-app#314). A ticket is looked up when the system
            // answers, and almost no row has one.
            connection.execSQL("CREATE INDEX pending_newest ON pending (taken_at DESC, path)")
            connection.execSQL("CREATE INDEX pending_ticket ON pending (ticket) WHERE ticket IS NOT NULL")
            connection.execSQL("PRAGMA user_version = 10")
        }
        if (version() < 11) {
            // What a photograph hashes to, so that Free up space reads each
            // one once (stratus-app#321).
            connection.execSQL(
                "CREATE TABLE digests (local_id TEXT PRIMARY KEY, size INTEGER NOT NULL, " +
                    "taken_at INTEGER NOT NULL, sha256 TEXT NOT NULL)",
            )
            connection.execSQL("PRAGMA user_version = 11")
        }
        if (version() < 12) {
            // The server's pictures of files, kept across a restart
            // (stratus-app#320). A table with a rowid on purpose: the blobs
            // are what is large, and they are better off the key's own tree.
            connection.execSQL(
                "CREATE TABLE thumbnails (key TEXT PRIMARY KEY, size INTEGER NOT NULL, " +
                    "fetched_at INTEGER NOT NULL, bytes BLOB NOT NULL)",
            )
            connection.execSQL("PRAGMA user_version = 12")
        }
        if (version() < 13) {
            // Where each film was left, to be offered from there (stratus-app#334).
            connection.execSQL(
                "CREATE TABLE film_positions (path TEXT PRIMARY KEY, position_ms INTEGER NOT NULL, left_at INTEGER NOT NULL)",
            )
            connection.execSQL("PRAGMA user_version = 13")
        }
    }

    private fun rewrite() {
        for (table in listOf("uploaded", "settled", "pending", "journal", "marks", "recent_folders", "digests", "thumbnails", "film_positions")) {
            connection.execSQL("DROP TABLE IF EXISTS $table")
        }

        // What has been settled rather than what the server holds
        // (stratus-app#124). The two are not the same question and only one of
        // them can answer "was this deleted on purpose?".
        connection.execSQL("CREATE TABLE settled (path TEXT PRIMARY KEY)")

        // Work that has not finished. It lives in the file rather than in
        // memory because on iOS the system kills the app between transfers and
        // relaunches it to report the result -- a queue that only exists while
        // the app runs is a queue that does not exist. `ticket` is which upload
        // the system is carrying (stratus-app#20): a row with one is in flight
        // and nobody may pick it up until whoever has it says what happened.
        connection.execSQL(
            """
            CREATE TABLE pending (
                path         TEXT    PRIMARY KEY,
                local_id     TEXT    NOT NULL,
                part         TEXT    NOT NULL,
                size         INTEGER NOT NULL,
                content_type TEXT,
                taken_at     TEXT    NOT NULL,
                offset_at    INTEGER NOT NULL DEFAULT 0,
                handle       TEXT,
                attempts     INTEGER NOT NULL DEFAULT 0,
                next_at      INTEGER NOT NULL DEFAULT 0,
                last_error   TEXT,
                ticket       TEXT
            )
            """.trimIndent(),
        )

        // What a pass did, so a screen can tell "stopped" from "broken".
        // Nothing here is a source of truth about work outstanding -- that is
        // `pending`, and a second count would eventually disagree with it.
        //
        // One row, which the primary key is what enforces: a second would be a
        // second opinion about the one pass there is.
        connection.execSQL(
            """
            CREATE TABLE journal (
                id           INTEGER PRIMARY KEY CHECK (id = 0),
                running      INTEGER NOT NULL DEFAULT 0,
                started_at   INTEGER NOT NULL DEFAULT 0,
                finished_at  INTEGER NOT NULL DEFAULT 0,
                outcome      TEXT,
                uploaded     INTEGER NOT NULL DEFAULT 0,
                failed       INTEGER NOT NULL DEFAULT 0,
                current_path TEXT
            )
            """.trimIndent(),
        )

        // How far into the camera roll a pass has to look. A bound and not an
        // authority -- see BackupMark -- which is why it may sit in a file a
        // migration is allowed to throw away. One row, like the journal.
        connection.execSQL(
            """
            CREATE TABLE marks (
                id            INTEGER PRIMARY KEY CHECK (id = 0),
                added_through INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )

        connection.execSQL("PRAGMA user_version = 7")
    }

    /**
     * Drops everything, for when somebody signs out.
     *
     * Signing out is the only way to a different server (stratus-app#131), and
     * a different server has settled nothing -- so carrying this across would
     * be a camera roll that never gets backed up again.
     */
    suspend fun clear() {
        ready()
        withContext(io) {
            for (table in listOf("settled", "pending", "journal", "marks", "recent_folders", "thumbnails", "film_positions")) {
                connection.prepare("DELETE FROM $table").use { statement -> statement.step() }
            }
        }
    }

    /**
     * Forgets what has been settled and how far back a pass looks, and
     * nothing else (stratus-app#126): the next pass enumerates the whole
     * library, walks the server as a cold start does and queues whatever it
     * does not hold -- including what was deleted there on purpose, which is
     * what somebody asking for this is told first.
     */
    suspend fun forgetSettled() {
        ready()
        withContext(io) {
            for (table in listOf("settled", "marks")) {
                connection.prepare("DELETE FROM $table").use { statement -> statement.step() }
            }
        }
    }

    private fun version(): Int =
        connection.prepare("PRAGMA user_version").use { statement ->
            if (statement.step()) statement.getLong(0).toInt() else 0
        }

}
