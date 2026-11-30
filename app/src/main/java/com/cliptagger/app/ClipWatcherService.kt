package com.cliptagger.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.FileObserver
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.File

/**
 * Foreground service that watches MediaStore for newly finished camera videos
 * and pops up the tag panel for each one.
 */
class ClipWatcherService : Service() {

    private lateinit var workerThread: HandlerThread
    private lateinit var worker: Handler
    private val main = Handler(Looper.getMainLooper())

    private var baselineId = 0L
    private val handled = mutableSetOf<Long>()
    private var panel: TagPanel? = null
    private var recordingBar: RecordingBar? = null

    /** The clip currently being recorded, if we've spotted one. Worker thread only. */
    private class Recording(val pendingId: Long?, val file: File?) {
        var lastAliveAt = System.currentTimeMillis()
    }
    private var recording: Recording? = null

    private val cameraDir: File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "Camera")

    /**
     * Watches the camera folder directly. Needs "All files access"; when it works it's the
     * fastest way to notice a recording starting or stopping.
     */
    private val fileObserver = object : FileObserver(
        cameraDir,
        FileObserver.CREATE or FileObserver.MOVED_TO or FileObserver.CLOSE_WRITE or
            FileObserver.DELETE or FileObserver.MOVED_FROM
    ) {
        override fun onEvent(event: Int, path: String?) {
            val name = path ?: return
            if (!isVideoName(name)) return
            Diag.fileEvents++
            val created = event and FileObserver.CREATE != 0
            worker.post {
                if (created && recording == null) {
                    startRecording(Recording(null, File(cameraDir, name)), "folder")
                }
                checkForNewClips()
            }
            // MediaStore can lag the file by a moment; look again shortly.
            worker.postDelayed(checkRunnable, 400)
        }
    }

    private val checkRunnable = Runnable { checkForNewClips() }

    /** Backup: check every few seconds in case Android's change signal is missed. */
    private val pollRunnable = object : Runnable {
        override fun run() {
            checkForNewClips()
            worker.postDelayed(this, POLL_MS)
        }
    }

    private val observer by lazy {
        object : ContentObserver(worker) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                Diag.observerEvents++
                // Camera apps fire several updates per clip; wait for them to settle.
                worker.removeCallbacks(checkRunnable)
                worker.postDelayed(checkRunnable, 150)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        workerThread = HandlerThread("clip-watcher").also { it.start() }
        worker = Handler(workerThread.looper)
        panel = TagPanel(this)
        recordingBar = RecordingBar(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Prefs(this).watcherEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }

        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        )

        if (!running) {
            running = true
            Diag.startedAt = System.currentTimeMillis()
            worker.post {
                try {
                    baselineId = queryMaxVideoId()
                    Diag.baselineId = baselineId
                    contentResolver.registerContentObserver(VIDEOS_URI, true, observer)
                    if (Environment.isExternalStorageManager() && cameraDir.isDirectory) {
                        fileObserver.startWatching()
                        Diag.folderWatch = "on (${cameraDir.path})"
                    } else {
                        Diag.folderWatch = "off (needs All files access)"
                    }
                    Log.i(TAG, "Watching for clips newer than id $baselineId")
                } catch (e: Exception) {
                    Diag.error("start", e)
                }
                worker.postDelayed(pollRunnable, POLL_MS)
            }
        }

        if (intent?.action == ACTION_TEST) {
            worker.post { showTestPanel() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        worker.removeCallbacksAndMessages(null)
        try {
            fileObserver.stopWatching()
        } catch (_: Exception) {
        }
        recordingBar?.hide()
        try {
            contentResolver.unregisterContentObserver(observer)
        } catch (_: Exception) {
        }
        panel?.dismissAll()
        workerThread.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---- MediaStore -------------------------------------------------------

    private fun queryMaxVideoId(): Long {
        contentResolver.query(
            VIDEOS_URI, arrayOf(MediaStore.Video.Media._ID), null, null,
            "${MediaStore.Video.Media._ID} DESC"
        )?.use { c -> if (c.moveToFirst()) return c.getLong(0) }
        return 0L
    }

    /** Shows the panel for the most recent camera video, even if already handled. */
    private fun showTestPanel() {
        try {
            val clip = queryClips("${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
                arrayOf("DCIM/%"), "${MediaStore.Video.Media._ID} DESC", limit = 1).firstOrNull()
            if (clip == null) {
                main.post { MediaOps.toast(this, "No camera videos found. Record one first.") }
            } else {
                handled.add(clip.id)
                main.post { panel?.enqueue(clip) }
            }
        } catch (e: Exception) {
            Diag.error("test", e)
            main.post { MediaOps.toast(this, "Test failed: ${e.message}") }
        }
    }

    private fun queryClips(selection: String, args: Array<String>, sort: String, limit: Int = 50): List<Clip> {
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_TAKEN,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DURATION,
        )
        val out = mutableListOf<Clip>()
        contentResolver.query(VIDEOS_URI, projection, selection, args, sort)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val takenCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_TAKEN)
            val addedCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val durCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            while (c.moveToNext() && out.size < limit) {
                val taken = c.getLong(takenCol).takeIf { it > 0 }
                    ?: (c.getLong(addedCol) * 1000L).takeIf { it > 0 }
                    ?: System.currentTimeMillis()
                out += Clip(
                    id = c.getLong(idCol),
                    displayName = c.getString(nameCol) ?: "clip.mp4",
                    takenMillis = taken,
                    durationMs = c.getLong(durCol),
                )
            }
        }
        return out
    }

    /** Records the newest video of any kind, so the status screen shows what Android reports. */
    private fun updateNewestSeen() {
        contentResolver.query(
            VIDEOS_URI,
            arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.RELATIVE_PATH,
                MediaStore.Video.Media.DISPLAY_NAME),
            null, null, "${MediaStore.Video.Media._ID} DESC"
        )?.use { c ->
            Diag.newestSeen = if (c.moveToFirst()) {
                "id ${c.getLong(0)} in ${c.getString(1)} (${c.getString(2)})"
            } else "no videos visible"
        }
    }

    private fun isVideoName(name: String): Boolean {
        val n = name.lowercase()
        return n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".3gp") || n.endsWith(".webm")
    }

    /** Videos the camera is still writing (IS_PENDING = 1). Not every phone exposes these. */
    private fun queryPendingIds(): List<Long> {
        val args = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Video.Media._ID} > ? AND ${MediaStore.Video.Media.RELATIVE_PATH} LIKE ? " +
                    "AND ${MediaStore.MediaColumns.IS_PENDING} = 1"
            )
            putStringArray(
                ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(baselineId.toString(), "DCIM/%")
            )
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val ids = mutableListOf<Long>()
        contentResolver.query(VIDEOS_URI, arrayOf(MediaStore.Video.Media._ID), args, null)?.use { c ->
            while (c.moveToNext()) ids += c.getLong(0)
        }
        return ids
    }

    private fun startRecording(r: Recording, via: String) {
        recording = r
        Diag.recordingStarts++
        Diag.lastStartVia = via
        main.post { recordingBar?.show() }
    }

    /** Spots a recording starting, and clears it if the camera abandoned it. */
    private fun trackRecording(finishedFound: Boolean) {
        val pending = try {
            queryPendingIds()
        } catch (e: Exception) {
            Diag.error("pending", e)
            emptyList()
        }
        Diag.pendingSeen = pending.size
        val current = recording
        if (current == null) {
            pending.firstOrNull { it !in handled }?.let { startRecording(Recording(it, null), "media") }
            return
        }
        val alive = (current.pendingId != null && current.pendingId in pending) ||
            (current.file?.exists() == true) || pending.isNotEmpty()
        if (alive) {
            current.lastAliveAt = System.currentTimeMillis()
        } else if (!finishedFound && System.currentTimeMillis() - current.lastAliveAt > 5000) {
            // Recording vanished without producing a clip (camera discarded it).
            recording = null
            main.post { recordingBar?.hide() }
        }
    }

    /** Finds finished (not pending) videos in DCIM that we haven't handled yet. */
    private fun checkForNewClips() {
        Diag.checks++
        Diag.lastCheckAt = System.currentTimeMillis()
        try {
            updateNewestSeen()
        } catch (e: Exception) {
            Diag.error("newest", e)
        }
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_TAKEN,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DURATION,
        )
        // Pending (still recording) items are excluded from queries by default.
        val selection = "${MediaStore.Video.Media._ID} > ? AND " +
            "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
        val args = arrayOf(baselineId.toString(), "DCIM/%")

        val found = mutableListOf<Clip>()
        try {
            contentResolver.query(
                VIDEOS_URI, projection, selection, args, "${MediaStore.Video.Media._ID} ASC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val takenCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_TAKEN)
                val addedCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val durCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    if (!handled.add(id)) continue
                    val taken = c.getLong(takenCol).takeIf { it > 0 }
                        ?: (c.getLong(addedCol) * 1000L).takeIf { it > 0 }
                        ?: System.currentTimeMillis()
                    found += Clip(
                        id = id,
                        displayName = c.getString(nameCol) ?: "clip.mp4",
                        takenMillis = taken,
                        durationMs = c.getLong(durCol),
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Query failed", e)
            Diag.error("check", e)
            return
        }

        trackRecording(finishedFound = found.isNotEmpty())

        if (found.isNotEmpty()) {
            Diag.clipsFound += found.size
            recording = null
            main.post {
                // If "Cancel clip" was tapped while recording, discard instead of asking.
                val cancel = recordingBar?.isCancelled == true
                recordingBar?.hide()
                found.forEachIndexed { i, clip ->
                    if (cancel && i == found.lastIndex) {
                        Diag.cancelled++
                        MediaOps.discard(this, clip)
                    } else {
                        panel?.enqueue(clip)
                    }
                }
            }
        }
    }

    // ---- Notification -----------------------------------------------------

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Clip watcher", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Shown while ClipTagger is watching for new clips" }
            )
        }
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ClipWatcherService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("ClipTagger is on")
            .setContentText("You'll be asked to tag each new video")
            .setContentIntent(openApp)
            .addAction(0, "Turn off", stop)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val TAG = "ClipWatcher"
        private const val CHANNEL_ID = "watcher"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.cliptagger.app.STOP"
        private const val ACTION_TEST = "com.cliptagger.app.TEST"
        private const val POLL_MS = 1000L
        private val VIDEOS_URI: Uri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

        @Volatile
        var running = false
            private set

        fun start(context: Context) {
            Prefs(context).watcherEnabled = true
            ContextCompat.startForegroundService(context, Intent(context, ClipWatcherService::class.java))
        }

        fun showTest(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, ClipWatcherService::class.java).setAction(ACTION_TEST)
            )
        }

        fun stop(context: Context) {
            Prefs(context).watcherEnabled = false
            context.stopService(Intent(context, ClipWatcherService::class.java))
        }
    }
}
