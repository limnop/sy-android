package com.sy.android.data

/** Progress of a targeted (single-device) upload. Mirrors sy-linux upload state. */
data class UploadState(
    val phase: String = "idle", // idle | active | done | error
    val target: String = "",
    val name: String = "",
    val total: Long = 0,
    val sent: Long = 0,
    val error: String = "",
)
