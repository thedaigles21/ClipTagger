package com.cliptagger.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the watcher has been doing, shown under Troubleshooting. */
object Diag {
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile var startedAt: Long = 0
    @Volatile var baselineId: Long = -1
    @Volatile var checks: Int = 0
    @Volatile var lastCheckAt: Long = 0
    @Volatile var observerEvents: Int = 0
    @Volatile var newestSeen: String = "none"
    @Volatile var viaFolder: Int = 0
    @Volatile var viaIndex: Int = 0
    @Volatile var panelsShown: Int = 0
    @Volatile var folderWatch: String = "not started"
    @Volatile var fileEvents: Int = 0
    @Volatile var lastError: String = "none"
    @Volatile var uploaded: Int = 0
    @Volatile var moved: Int = 0

    fun error(where: String, e: Throwable) {
        lastError = "${fmt.format(Date())} $where: ${e.javaClass.simpleName}: ${e.message}"
    }

    fun summary(running: Boolean): String = buildString {
        appendLine("Watcher running: ${if (running) "yes" else "NO"}")
        if (startedAt > 0) appendLine("Started: ${fmt.format(Date(startedAt))}")
        appendLine("Folder watch: $folderWatch")
        appendLine("Folder events: $fileEvents")
        appendLine("Clips found: via folder $viaFolder, via index $viaIndex")
        appendLine("Panels shown: $panelsShown")
        appendLine("Moved out of Camera: $moved · Uploaded: $uploaded")
        appendLine("Checks: $checks (last ${if (lastCheckAt > 0) fmt.format(Date(lastCheckAt)) else "never"})")
        appendLine("Index signals: $observerEvents")
        appendLine("Newest video: $newestSeen")
        append("Last error: $lastError")
    }
}
