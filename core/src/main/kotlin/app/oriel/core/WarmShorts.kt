package app.oriel.core

/** Gets the start of the Shorts sequence, and the first of them, ready. The first batch is a single one. */
suspend fun YouTube.warmShorts() {
    val first = shorts()
    val next = first.continuation?.let { shorts(it) }
    (first.ids + next?.ids.orEmpty()).firstOrNull()?.let { shortInfo(it) }
}
