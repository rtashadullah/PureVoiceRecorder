package com.purevoice.recorder.data

import java.io.File

data class RecordingItem(
    val file: File,
    val name: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)
