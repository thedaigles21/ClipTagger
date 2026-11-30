package com.cliptagger.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Environment
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Uploads clips to Google Photos with the tags as the caption (searchable in Photos),
 * into a "Sideline" album. Google only allows captions on items an app uploads itself,
 * which is why Sideline moves new clips out of the Camera folder first: otherwise
 * Photos' own backup would upload a second, caption-less copy.
 */
object PhotosUploader {
    const val SCOPE = "https://www.googleapis.com/auth/photoslibrary.appendonly"
    const val TAG_UPLOAD = "photos-upload"
    private const val API = "https://photoslibrary.googleapis.com/v1"

    /** Where new clips are moved to. Not a Camera folder, so Photos doesn't back it up by itself. */
    val holdingDir: File
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Sideline")

    fun authRequest(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    /** True when uploads are on and Sideline can move files (needs All files access). */
    fun active(context: Context): Boolean =
        Prefs(context).photosUpload && Environment.isExternalStorageManager()

    fun enqueue(context: Context, file: File, caption: String) {
        val prefs = Prefs(context)
        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(
                Data.Builder()
                    .putString(UploadWorker.KEY_PATH, file.absolutePath)
                    .putString(UploadWorker.KEY_CAPTION, caption)
                    .build()
            )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(
                        if (prefs.uploadWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
                    )
                    .build()
            )
            .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(TAG_UPLOAD)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork("upload:${file.name}", ExistingWorkPolicy.REPLACE, request)
    }

    /** Number of uploads not finished yet. Call off the main thread. */
    fun pendingCount(context: Context): Int = try {
        WorkManager.getInstance(context).getWorkInfosByTag(TAG_UPLOAD).get()
            .count { !it.state.isFinished }
    } catch (e: Exception) {
        0
    }

    /** Gets an access token without showing anything; null if the user must reconnect. */
    fun tokenBlocking(context: Context): String? {
        val result = Tasks.await(
            Identity.getAuthorizationClient(context).authorize(authRequest()), 30, TimeUnit.SECONDS
        )
        return if (result.hasResolution()) null else result.accessToken
    }

    // ---- Google Photos API calls ------------------------------------------

    fun uploadBytes(token: String, file: File, mimeType: String): String {
        val conn = URL("$API/uploads").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setFixedLengthStreamingMode(file.length())
        conn.connectTimeout = 30_000
        conn.readTimeout = 120_000
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("Content-type", "application/octet-stream")
        conn.setRequestProperty("X-Goog-Upload-Content-Type", mimeType)
        conn.setRequestProperty("X-Goog-Upload-Protocol", "raw")
        conn.setRequestProperty("X-Goog-Upload-File-Name", URLEncoder.encode(file.name, "UTF-8"))
        try {
            file.inputStream().use { input -> conn.outputStream.use { input.copyTo(it, 1 shl 16) } }
            val code = conn.responseCode
            if (code != 200) throw HttpError(code, readError(conn))
            return conn.inputStream.bufferedReader().readText().trim()
        } finally {
            conn.disconnect()
        }
    }

    fun createMediaItem(token: String, uploadToken: String, fileName: String, caption: String, albumId: String?) {
        val item = JSONObject()
            .put("simpleMediaItem", JSONObject().put("uploadToken", uploadToken).put("fileName", fileName))
        if (caption.isNotBlank()) item.put("description", caption.take(999))
        val body = JSONObject().put("newMediaItems", JSONArray().put(item))
        if (albumId != null) body.put("albumId", albumId)
        val resp = postJson(token, "$API/mediaItems:batchCreate", body)
        val status = resp.optJSONArray("newMediaItemResults")?.optJSONObject(0)?.optJSONObject("status")
        val code = status?.optInt("code", 0) ?: 0
        if (code != 0) throw IllegalStateException("Photos refused the clip: ${status?.optString("message")}")
    }

    fun createAlbum(token: String, title: String): String {
        val resp = postJson(token, "$API/albums", JSONObject().put("album", JSONObject().put("title", title)))
        return resp.getString("id")
    }

    private fun postJson(token: String, url: String, body: JSONObject): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 30_000
        conn.readTimeout = 60_000
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("Content-type", "application/json")
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            if (code != 200) throw HttpError(code, readError(conn))
            return JSONObject(conn.inputStream.bufferedReader().readText())
        } finally {
            conn.disconnect()
        }
    }

    private fun readError(conn: HttpURLConnection): String = try {
        conn.errorStream?.bufferedReader()?.readText()?.take(300) ?: ""
    } catch (e: Exception) {
        ""
    }

    class HttpError(val code: Int, msg: String) : Exception("HTTP $code $msg")
}

/** Background job: uploads one clip. Retries automatically if the network drops. */
class UploadWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val path = inputData.getString(KEY_PATH) ?: return Result.failure()
        val caption = inputData.getString(KEY_CAPTION) ?: ""
        val file = File(path)
        if (!file.exists()) return Result.success() // discarded or moved away meanwhile
        if (runAttemptCount > 10) {
            Diag.lastError = "Gave up uploading ${file.name}; it's still on the phone in Movies/Sideline"
            return Result.failure()
        }

        try {
            setForegroundAsync(foregroundInfo(file.name)).get()
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't show upload notification", e)
        }

        val token = try {
            PhotosUploader.tokenBlocking(applicationContext)
        } catch (e: Exception) {
            Diag.error("photos sign-in", e)
            return Result.retry()
        }
        if (token == null) {
            Diag.lastError = "Google Photos needs reconnecting (open Sideline)"
            notifyReconnect()
            return Result.retry()
        }

        return try {
            val prefs = Prefs(applicationContext)
            val albumId = prefs.albumId ?: PhotosUploader.createAlbum(token, "Sideline").also {
                prefs.albumId = it
            }
            val mime = when (file.extension.lowercase()) {
                "mov" -> "video/quicktime"
                "3gp" -> "video/3gpp"
                "webm" -> "video/webm"
                else -> "video/mp4"
            }
            val uploadToken = PhotosUploader.uploadBytes(token, file, mime)
            try {
                PhotosUploader.createMediaItem(token, uploadToken, file.name, caption, albumId)
            } catch (e: PhotosUploader.HttpError) {
                // The saved album may have been deleted in Photos; make a new one next time.
                if (e.code == 400 || e.code == 404) prefs.albumId = null
                throw e
            }
            Diag.uploaded++
            Result.success()
        } catch (e: PhotosUploader.HttpError) {
            Diag.error("upload", e)
            if (e.code == 401 || e.code == 429 || e.code >= 500 || e.code == 400 || e.code == 404) {
                Result.retry()
            } else {
                Result.failure()
            }
        } catch (e: Exception) {
            Diag.error("upload", e)
            Result.retry()
        }
    }

    private fun ensureChannel(): NotificationManager {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Uploads", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Shown while clips upload to Google Photos" }
            )
        }
        return nm
    }

    private fun foregroundInfo(name: String): ForegroundInfo {
        ensureChannel()
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Uploading to Google Photos")
            .setContentText(name)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return ForegroundInfo(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun notifyReconnect() {
        val nm = ensureChannel()
        val open = android.app.PendingIntent.getActivity(
            applicationContext, 2,
            android.content.Intent(applicationContext, MainActivity::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE
        )
        nm.notify(
            NOTIF_ID + 1,
            NotificationCompat.Builder(applicationContext, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Reconnect Google Photos")
                .setContentText("Open Sideline to finish uploading your clips")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }

    companion object {
        const val KEY_PATH = "path"
        const val KEY_CAPTION = "caption"
        private const val CHANNEL = "uploads"
        private const val NOTIF_ID = 20
        private const val TAG = "UploadWorker"
    }
}
