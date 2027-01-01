package dev.stratus.core.files

import dev.stratus.core.dav.DavResource

/**
 * What kind of thing a row is, as the web UI's listing draws it. The type the
 * server reported first, and the name's extension where it reported none --
 * which a generic WebDAV server often does not.
 *
 * The one list of what an extension means (stratus-app#323): the screen
 * drew a row from sets of its own while the player, the film screen and the
 * viewer each kept theirs, and a kind added to one was missing from the
 * rest. Those three are narrower questions -- what this phone can play or
 * decode -- and each says what it leaves out of these.
 */
enum class FileKind { Folder, Photo, Film, Track, Pdf, Archive, Sheet, Event, Contact, Document }

fun kindOf(entry: DavResource): FileKind {
    if (entry.isDirectory) return FileKind.Folder
    val type = entry.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    val ext = entry.name.substringAfterLast('.', "").lowercase()
    return when {
        type.startsWith("image/") || ext in PHOTO_EXTENSIONS -> FileKind.Photo
        type.startsWith("video/") || ext in FILM_EXTENSIONS -> FileKind.Film
        type.startsWith("audio/") || ext in TRACK_EXTENSIONS -> FileKind.Track
        type == "application/pdf" || ext == "pdf" -> FileKind.Pdf
        ext in ARCHIVE_EXTENSIONS -> FileKind.Archive
        ext in SHEET_EXTENSIONS -> FileKind.Sheet
        ext == "ics" -> FileKind.Event
        ext == "vcf" -> FileKind.Contact
        else -> FileKind.Document
    }
}

internal val PHOTO_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "tif", "tiff", "bmp", "dng", "avif")
internal val FILM_EXTENSIONS = setOf("mp4", "m4v", "mov", "mkv", "webm", "avi", "wmv", "ts", "3gp", "mpg", "mpeg")
internal val TRACK_EXTENSIONS = setOf("mp3", "m4a", "flac", "ogg", "opus", "wav", "aac", "alac", "wma", "aiff")
private val ARCHIVE_EXTENSIONS = setOf("zip", "tar", "gz", "tgz", "bz2", "xz", "zst", "7z", "rar")
private val SHEET_EXTENSIONS = setOf("xls", "xlsx", "ods", "csv", "tsv")

/** A Stratus's collections at its origin, as paths. */
object Sections {
    const val FILES = "/files/"
    const val PHOTOS = "/photos/"
    const val MUSIC = "/music/"
    const val VIDEOS = "/videos/"

    /** The people the faces in the photographs are grouped into, a folder each (stratus-backend#519). */
    const val PEOPLE = "/people/"
    const val TRASH = "/trash/"

    /** How deep [path] is under [floor], or -1 when it is not under it. */
    fun depth(path: String, floor: String): Int {
        if (!path.startsWith(floor.trimEnd('/'))) return -1
        return path.removePrefix(floor.trimEnd('/')).trim('/').split('/').count { it.isNotEmpty() }
    }
}
