package com.cliptagger.app

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.util.Collections

/**
 * A newly recorded video. When spotted straight from the camera folder, [id] is null
 * until Android's media index catches up; [ClipResolver] fills it in when needed.
 */
data class Clip(
    val id: Long?,
    val displayName: String,
    val takenMillis: Long,
    val durationMs: Long,
    val file: File? = null,
) {
    val uri: Uri
        get() = ContentUris.withAppendedId(
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            id ?: error("Clip not resolved yet")
        )

    val extension: String
        get() = displayName.substringAfterLast('.', "mp4").ifEmpty { "mp4" }

    val durationLabel: String
        get() {
            val total = (durationMs / 1000).coerceAtLeast(0)
            return "%d:%02d".format(total / 60, total % 60)
        }
}

/** File names already shown (or produced by our own renames), so nothing pops up twice. */
object Handled {
    private val names = Collections.synchronizedSet(mutableSetOf<String>())
    fun claim(name: String): Boolean = names.add(name)
}

object ClipResolver {
    /** Finds the clip's media entry, waiting up to ~4 s for Android to index it. Background thread. */
    fun resolve(context: Context, clip: Clip): Clip? {
        if (clip.id != null) return clip
        val uri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        repeat(40) {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DURATION),
                "${MediaStore.Video.Media.DISPLAY_NAME} = ? AND " +
                    "(${MediaStore.Video.Media.RELATIVE_PATH} LIKE ? OR ${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?)",
                arrayOf(clip.displayName, "DCIM/%", "Movies/Sideline%"),
                null
            )?.use { c ->
                if (c.moveToFirst()) return clip.copy(id = c.getLong(0), durationMs = c.getLong(1))
            }
            Thread.sleep(100)
        }
        return null
    }
}
