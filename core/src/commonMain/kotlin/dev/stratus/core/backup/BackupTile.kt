package dev.stratus.core.backup

import dev.stratus.core.i18n.t

/**
 * What a Quick Settings tile says about the backup (stratus-app#265).
 *
 * The strip's answer, cut to what fits under a tile's label, and with what a
 * tap does decided here rather than in the service: a tap that cannot start a
 * useful pass opens the app instead, where the reason can be read.
 */
data class BackupTile(val subtitle: String, val look: Look, val tap: Tap) {
    // Active is "the backup is on", as any tile's on means: one lit only
    // while a pass ran read as off with the backup set up. No unavailable
    // look: Android sends no click to one, and the tiles that would be one
    // are the ones whose tap has to open the app.
    enum class Look { Active, Inactive }
    enum class Tap { BackUpNow, OpenTheApp }
}

/** The tile for [state], or for a backup with nothing to back up to when null. */
fun backupTile(state: BackupState?): BackupTile = when (state) {
    null -> BackupTile(t("Not set up"), BackupTile.Look.Inactive, BackupTile.Tap.OpenTheApp)

    BackupState.NeverRun -> BackupTile(t("Not run yet"), BackupTile.Look.Active, BackupTile.Tap.BackUpNow)

    is BackupState.Idle -> BackupTile(t("Up to date"), BackupTile.Look.Active, BackupTile.Tap.BackUpNow)

    is BackupState.Working -> BackupTile(t("{0} to go", state.left), BackupTile.Look.Active, BackupTile.Tap.BackUpNow)

    is BackupState.Waiting -> BackupTile(
        when (state.reason) {
            WaitingReason.ForWifi -> t("Waiting for wifi")
            WaitingReason.InTheSystemsHands -> t("{0} sending", state.left)
            WaitingReason.ForARetry, WaitingReason.ForTheNextPass -> t("{0} waiting", state.left)
        },
        BackupTile.Look.Active,
        BackupTile.Tap.BackUpNow,
    )

    is BackupState.NeedsYou -> when (state.reason) {
        AttentionReason.TheLibraryIsNotReadable ->
            BackupTile(t("No photo access"), BackupTile.Look.Inactive, BackupTile.Tap.OpenTheApp)
        is AttentionReason.SomethingWillNotSend ->
            BackupTile(t("{0} won't upload", state.affected), BackupTile.Look.Inactive, BackupTile.Tap.OpenTheApp)
    }
}

/** What the tile says between a tap and the pass it started being seen. */
val startingTile get() = BackupTile(t("Starting…"), BackupTile.Look.Active, BackupTile.Tap.BackUpNow)
