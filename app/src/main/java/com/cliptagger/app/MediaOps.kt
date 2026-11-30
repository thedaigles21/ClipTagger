package com.cliptagger.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Renames or discards a clip, off the main thread.
 *
 * First tries directly (works with "All files access"). If Android refuses, it hands off
 * to [MediaActionActivity], which asks Android for approval. With "Media management"
 * granted that approval is automatic, though it briefly takes focus from the camera.
 */
object MediaOps {
    private const val TAG = "MediaOps"
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun rename(context: Context, clip: Clip, newName: String) {
        val app = context.applicationContext
        Handled.claim(newName) // so our own rename doesn't pop up a new panel
        io.execute {
            val resolved = ClipResolver.resolve(app, clip)
            when {
                resolved == null -> toast(app, "Couldn't find the clip to rename")
                tryRename(app, resolved, newName) -> toast(app, "Saved as $newName")
                else -> launchHelper(app, resolved, MediaActionActivity.ACTION_RENAME, newName)
            }
        }
    }

    /** True if this clip was moved to the holding folder to be uploaded by Sideline. */
    fun isHeld(clip: Clip): Boolean =
        clip.file?.parentFile?.absolutePath == PhotosUploader.holdingDir.absolutePath

    /** Renames a held clip and queues it for upload with its tags as the caption. */
    fun saveAndUpload(context: Context, clip: Clip, newName: String, caption: String) {
        val app = context.applicationContext
        Handled.claim(newName)
        io.execute {
            val src = clip.file ?: return@execute
            val dst = java.io.File(src.parentFile, newName)
            val file = if (src.renameTo(dst)) dst else src
            PhotosUploader.enqueue(app, file, caption)
            toast(app, "Saved · uploading to Google Photos")
        }
    }

    /** Skip: still back the clip up, just without a caption. */
    fun uploadUntagged(context: Context, clip: Clip) {
        val app = context.applicationContext
        io.execute { clip.file?.takeIf { it.exists() }?.let { PhotosUploader.enqueue(app, it, "") } }
    }

    fun discard(context: Context, clip: Clip) {
        val app = context.applicationContext
        val permanent = Prefs(app).discardPermanently
        io.execute {
            val resolved = ClipResolver.resolve(app, clip)
            when {
                resolved == null -> toast(app, "Couldn't find the clip to discard")
                tryDiscard(app, resolved, permanent) ->
                    toast(app, if (permanent) "Clip deleted" else "Clip moved to Trash")
                else -> launchHelper(
                    app, resolved,
                    if (permanent) MediaActionActivity.ACTION_DELETE else MediaActionActivity.ACTION_TRASH,
                    null
                )
            }
        }
    }

    fun tryRename(context: Context, clip: Clip, newName: String): Boolean = try {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }
        context.contentResolver.update(clip.uri, values, null, null) > 0
    } catch (e: SecurityException) {
        false
    } catch (e: Exception) {
        Log.w(TAG, "Rename failed", e)
        false
    }

    fun tryDiscard(context: Context, clip: Clip, permanent: Boolean): Boolean = try {
        if (permanent) {
            context.contentResolver.delete(clip.uri, null, null) > 0
        } else {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }
            context.contentResolver.update(clip.uri, values, null, null) > 0
        }
    } catch (e: SecurityException) {
        false
    } catch (e: Exception) {
        Log.w(TAG, "Discard failed", e)
        false
    }

    private fun launchHelper(context: Context, clip: Clip, action: String, newName: String?) {
        val intent = Intent(context, MediaActionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            putExtra(MediaActionActivity.EXTRA_ACTION, action)
            putExtra(MediaActionActivity.EXTRA_CLIP_ID, clip.id ?: -1L)
            putExtra(MediaActionActivity.EXTRA_CLIP_NAME, clip.displayName)
            putExtra(MediaActionActivity.EXTRA_NEW_NAME, newName)
        }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Could not start helper", e)
            toast(context, "Couldn't change the clip. Open Sideline and check permissions.")
        }
    }

    /** Safe to call from any thread. */
    fun toast(context: Context, msg: String) {
        val app = context.applicationContext
        main.post { Toast.makeText(app, msg, Toast.LENGTH_SHORT).show() }
    }
}
