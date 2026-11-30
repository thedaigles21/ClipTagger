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
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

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
                worker.postDelayed(checkRunnable, 600)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        workerThread = HandlerThread("clip-watcher").also { it.start() }
        worker = Handler(workerThread.looper)
        panel = TagPanel(this)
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

        if (found.isNotEmpty()) {
            Diag.clipsFound += found.size
            main.post { found.forEach { panel?.enqueue(it) } }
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
        private const val POLL_MS = 3000L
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
