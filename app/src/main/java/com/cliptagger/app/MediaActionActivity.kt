package com.cliptagger.app

import android.app.Activity
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Invisible screen that asks Android to approve a rename / trash / delete.
 * With "Media management" access granted, Android approves instantly with no dialog.
 */
class MediaActionActivity : ComponentActivity() {

    private lateinit var action: String
    private lateinit var clip: Clip
    private var newName: String? = null

    private val launcher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            when (action) {
                ACTION_RENAME -> {
                    val name = newName
                    if (name != null && MediaOps.tryRename(this, clip, name)) {
                        MediaOps.toast(this, "Saved: $name")
                    } else {
                        MediaOps.toast(this, "Couldn't rename the clip")
                    }
                }
                // For trash and delete, approving the request already did the work.
                ACTION_TRASH -> MediaOps.toast(this, "Clip moved to Trash")
                ACTION_DELETE -> MediaOps.toast(this, "Clip deleted")
            }
        } else {
            MediaOps.toast(this, "Clip left unchanged")
        }
        finishQuietly()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        action = intent.getStringExtra(EXTRA_ACTION) ?: return finishQuietly()
        val id = intent.getLongExtra(EXTRA_CLIP_ID, -1L)
        if (id < 0) return finishQuietly()
        clip = Clip(
            id = id,
            displayName = intent.getStringExtra(EXTRA_CLIP_NAME) ?: "clip.mp4",
            takenMillis = 0L,
            durationMs = 0L,
        )
        newName = intent.getStringExtra(EXTRA_NEW_NAME)

        // On rotation/recreation the request is already in flight.
        if (savedInstanceState != null) return

        val uris = listOf(clip.uri)
        val pending = try {
            when (action) {
                ACTION_RENAME -> MediaStore.createWriteRequest(contentResolver, uris)
                ACTION_TRASH -> MediaStore.createTrashRequest(contentResolver, uris, true)
                ACTION_DELETE -> MediaStore.createDeleteRequest(contentResolver, uris)
                else -> null
            }
        } catch (e: Exception) {
            null
        }
        if (pending == null) {
            MediaOps.toast(this, "Couldn't change the clip")
            return finishQuietly()
        }
        launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
    }

    private fun finishQuietly() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_ACTION = "action"
        const val EXTRA_CLIP_ID = "clip_id"
        const val EXTRA_CLIP_NAME = "clip_name"
        const val EXTRA_NEW_NAME = "new_name"

        const val ACTION_RENAME = "rename"
        const val ACTION_TRASH = "trash"
        const val ACTION_DELETE = "delete"
    }
}
