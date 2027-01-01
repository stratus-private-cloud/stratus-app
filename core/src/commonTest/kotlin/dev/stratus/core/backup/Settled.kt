package dev.stratus.core.backup

// What the tests ask of the settled record. Production asks it one way only,
// `paths()` in `UploadQueue.enqueue`, and these were its other two readers
// until nothing but tests called them (stratus-app#326).

internal suspend fun BackupCache.has(path: String): Boolean = path in paths()

/** The assets with a part that is not settled, both halves of a Live Photo counting. */
internal suspend fun BackupCache.missing(layout: RemoteLayout, assets: List<Asset>): List<Asset> {
    val known = paths()
    return assets.filter { asset ->
        layout.pathFor(asset) !in known || layout.motionPathFor(asset)?.let { it !in known } == true
    }
}
