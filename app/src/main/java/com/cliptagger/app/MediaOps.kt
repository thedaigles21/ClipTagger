package com.cliptagger.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast

/**
 * Renames or discards a clip.
 *
 * First tries directly (works when "All files access" is granted). If Android
 * refuses, it hands off to [MediaActionActivity], which asks Android for
 * permission. With "Media management" granted that approval is automatic
 * (no dialog), it just briefly takes focus from the camera.
 */
object MediaOps {
    private const val TAG = "MediaOps"

    fun rename(context: Context, clip: Clip, newName: String) {
        if (tryRename(context, clip, newName)) {
            toast(context, "Saved: $newName")
        } else {
            launchHelper(context, clip, MediaActionActivity.ACTION_RENAME, newName)
        }
    }

    fun discard(context: Context, clip: Clip) {
        val permanent = Prefs(context).discardPermanently
        if (tryDiscard(context, clip, permanent)) {
            toast(context, if (permanent) "Clip deleted" else "Clip moved to Trash")
        } else {
            launchHelper(
                context, clip,
                if (permanent) MediaActionActivity.ACTION_DELETE else MediaActionActivity.ACTION_TRASH,
                null
            )
        }
    }

    /** Returns true if the rename went through. */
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
            putExtra(MediaActionActivity.EXTRA_CLIP_ID, clip.id)
            putExtra(MediaActionActivity.EXTRA_CLIP_NAME, clip.displayName)
            putExtra(MediaActionActivity.EXTRA_NEW_NAME, newName)
        }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Could not start helper", e)
            toast(context, "Couldn't change the clip. Open ClipTagger and check permissions.")
        }
    }

    fun toast(context: Context, msg: String) {
        Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show()
    }
}
