package com.example.util

/** Lightweight subtitle cue model kept after dropping ML Kit translation bloat. */
data class SubtitleCue(
    val fromSeconds: Float,
    val toSeconds: Float,
    val text: String,
    val translatedText: String? = null,
) {
    val fromMs: Long get() = (fromSeconds * 1000).toLong()
    val toMs: Long get() = (toSeconds * 1000).toLong()
}
