package com.cliptagger.app

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore

/** A newly recorded video found in MediaStore. */
data class Clip(
    val id: Long,
    val displayName: String,
    val takenMillis: Long,
    val durationMs: Long,
) {
    val uri: Uri
        get() = ContentUris.withAppendedId(
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), id
        )

    val extension: String
        get() = displayName.substringAfterLast('.', "mp4").ifEmpty { "mp4" }

    val durationLabel: String
        get() {
            val total = (durationMs / 1000).coerceAtLeast(0)
            return "%d:%02d".format(total / 60, total % 60)
        }
}
