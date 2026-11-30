package com.cliptagger.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.Uri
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
 * Foreground service that spots each finished camera video and pops up Delete / Keep.
 *
 * Fastest path: watch the camera folder for a video file finishing (needs "All files
 * access"). Backup paths: Android's media-index change signal, and a check every second.
 */
class ClipWatcherService : Service() {

    private lateinit var workerThread: HandlerThread
    private lateinit var worker: Handler
    private val main = Handler(Looper.getMainLooper())

    private var baselineId = 0L
    private val handledIds = mutableSetOf<Long>()
    private var panel: ClipPrompt? = null

    private val cameraDir: File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "Camera")

    private val checkRunnable = Runnable { checkIndex() }

    private val pollRunnable = object : Runnable {
        override fun run() {
            checkIndex()
            worker.postDelayed(this, POLL_MS)
        }
    }

    private val observer by lazy {
        object : ContentObserver(worker) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                Diag.observerEvents++
                worker.removeCallbacks(checkRunnable)
                worker.postDelayed(checkRunnable, 100)
            }
        }
    }

    /** Fires the moment the camera finishes writing a video file. */
    private val folderObserver = object : FileObserver(
        cameraDir, FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO
    ) {
        override fun onEvent(event: Int, path: String?) {
            val name = path ?: return
            // Hidden names are in-progress (".pending-…") or trashed (".trashed-…") files.
            if (name.startsWith(".") || !isVideoName(name)) return
            Diag.fileEvents++
            onFileFinished(name)
        }
    }

    override fun onCreate() {
        super.onCreate()
        workerThread = HandlerThread("clip-watcher").also { it.start() }
        worker = Handler(workerThread.looper)
        panel = ClipPrompt(this)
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
                } catch (e: Exception) {
                    Diag.error("start", e)
                }
                if (Environment.isExternalStorageManager() && cameraDir.isDirectory) {
                    try {
                        returnHeldClips()
                    } catch (e: Exception) {
                        Diag.error("return held", e)
                    }
                    folderObserver.startWatching()
                    Diag.folderWatch = "on"
                } else {
                    Diag.folderWatch = "off (grant All files access for instant pop-ups)"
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
            folderObserver.stopWatching()
        } catch (_: Exception) {
        }
        try {
            contentResolver.unregisterContentObserver(observer)
        } catch (_: Exception) {
        }
        panel?.dismissAll()
        workerThread.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---- Spotting clips ----------------------------------------------------

    private fun isVideoName(name: String): Boolean {
        val n = name.lowercase()
        return n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".3gp") || n.endsWith(".webm")
    }

    /** Called on the folder-watch thread; shows the panel straight away. */
    private fun onFileFinished(name: String) {
        val file = File(cameraDir, name)
        if (!file.exists() || file.length() == 0L) return
        if (!Handled.claim(name)) return
        Diag.viaFolder++
        val clip = Clip(
            id = null,
            displayName = name,
            takenMillis = file.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis(),
            durationMs = 0,
            file = file,
        )
        main.post { panel?.enqueue(clip) }
    }

    /**
     * Earlier versions could hold clips in Movies/Sideline for uploading. Put any that are
     * left back in the Camera folder so Google Photos backs them up as usual.
     */
    private fun returnHeldClips() {
        val held = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Sideline")
        val files = held.listFiles() ?: return
        for (f in files) {
            if (!f.isFile || !isVideoName(f.name)) continue
            Handled.claim(f.name) // don't prompt for these
            if (!f.renameTo(File(cameraDir, f.name))) Diag.lastError = "Couldn't move back ${f.name}"
        }
        if (held.listFiles()?.isEmpty() == true) held.delete()
    }

    private fun queryMaxVideoId(): Long {
        contentResolver.query(
            VIDEOS_URI, arrayOf(MediaStore.Video.Media._ID), null, null,
            "${MediaStore.Video.Media._ID} DESC"
        )?.use { c -> if (c.moveToFirst()) return c.getLong(0) }
        return 0L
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
            while (c.moveToNext() && out.size < limit) {
                val taken = c.getLong(2).takeIf { it > 0 }
                    ?: (c.getLong(3) * 1000L).takeIf { it > 0 }
                    ?: System.currentTimeMillis()
                out += Clip(
                    id = c.getLong(0),
                    displayName = c.getString(1) ?: "clip.mp4",
                    takenMillis = taken,
                    durationMs = c.getLong(4),
                )
            }
        }
        return out
    }

    /** Backup path: new finished videos in DCIM according to Android's media index. */
    private fun checkIndex() {
        Diag.checks++
        Diag.lastCheckAt = System.currentTimeMillis()
        val found = try {
            queryClips(
                "${MediaStore.Video.Media._ID} > ? AND ${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
                arrayOf(baselineId.toString(), "DCIM/%"),
                "${MediaStore.Video.Media._ID} ASC"
            )
        } catch (e: Exception) {
            Log.w(TAG, "Query failed", e)
            Diag.error("check", e)
            return
        }
        found.lastOrNull()?.let { Diag.newestSeen = it.displayName }

        val fresh = found.filter { handledIds.add(it.id!!) && Handled.claim(it.displayName) }
        if (fresh.isNotEmpty()) {
            Diag.viaIndex += fresh.size
            main.post { fresh.forEach { panel?.enqueue(it) } }
        }
    }

    /** Shows the panel for the most recent camera video, for testing. */
    private fun showTestPanel() {
        try {
            val clip = queryClips(
                "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?", arrayOf("DCIM/%"),
                "${MediaStore.Video.Media._ID} DESC", limit = 1
            ).firstOrNull()
            if (clip == null) {
                main.post { MediaOps.toast(this, "No camera videos found. Record one first.") }
            } else {
                handledIds.add(clip.id!!)
                main.post { panel?.enqueue(clip) }
            }
        } catch (e: Exception) {
            Diag.error("test", e)
        }
    }

    // ---- Notification -----------------------------------------------------

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Clip watcher", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Shown while Sideline is watching for new clips" }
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
            .setContentTitle("Sideline is on")
            .setContentText("Stop a recording to keep or delete it")
            .setContentIntent(openApp)
            .addAction(0, "Turn off", stop)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val TAG = "Sideline"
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
