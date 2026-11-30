package com.cliptagger.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the watcher has been doing, shown on the main screen to help troubleshoot. */
object Diag {
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile var startedAt: Long = 0
    @Volatile var baselineId: Long = -1
    @Volatile var checks: Int = 0
    @Volatile var lastCheckAt: Long = 0
    @Volatile var observerEvents: Int = 0
    @Volatile var newestSeen: String = "none"
    @Volatile var clipsFound: Int = 0
    @Volatile var panelsShown: Int = 0
    @Volatile var lastError: String = "none"

    fun error(where: String, e: Throwable) {
        lastError = "${fmt.format(Date())} $where: ${e.javaClass.simpleName}: ${e.message}"
    }

    fun summary(running: Boolean): String = buildString {
        appendLine("Watcher running: ${if (running) "yes" else "NO"}")
        if (startedAt > 0) appendLine("Started: ${fmt.format(Date(startedAt))}")
        appendLine("Starting point (video id): $baselineId")
        appendLine("Checks: $checks (last ${if (lastCheckAt > 0) fmt.format(Date(lastCheckAt)) else "never"})")
        appendLine("Change signals from Android: $observerEvents")
        appendLine("Newest video seen: $newestSeen")
        appendLine("New clips found: $clipsFound")
        appendLine("Panels shown: $panelsShown")
        append("Last error: $lastError")
    }
}
