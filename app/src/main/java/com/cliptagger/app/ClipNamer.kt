package com.cliptagger.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds names like "2026-11-29 091402 Emma Soccer Goal.mp4".
 * The date+time prefix keeps clips in order and keeps every name unique.
 */
object ClipNamer {
    private val stampFormat = SimpleDateFormat("yyyy-MM-dd HHmmss", Locale.US)

    fun build(clip: Clip, tagsInOrder: List<String>, extra: String): String {
        val words = (tagsInOrder + extra.trim())
            .map { sanitize(it) }
            .filter { it.isNotEmpty() }
        val stamp = stampFormat.format(Date(clip.takenMillis))
        val base = (listOf(stamp) + words).joinToString(" ").take(180).trim()
        return "$base.${clip.extension}"
    }

    /** Letters, numbers, spaces and dashes only; collapses repeated spaces. */
    private fun sanitize(s: String): String =
        s.replace(Regex("[^\\p{L}\\p{N} \\-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
