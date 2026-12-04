package com.github.andreyasadchy.xtra.ui.player.cast

/** Snapshot returned by the DLNA renderer, not inferred from Xtra's local player. */
internal data class DlnaCastingPlaybackStatus(
    val transportState: String?,
    val position: DlnaPlaybackPosition?
)
