package com.cliptagger.app

import android.content.Context
import org.json.JSONArray

/** Saved tags and settings, kept in SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("clip_tagger", Context.MODE_PRIVATE)

    /** All tags, in the order they should appear in the panel and in filenames. */
    var tags: List<String>
        get() = readList(KEY_TAGS)
        set(value) = writeList(KEY_TAGS, value)

    /** Tags selected on the last saved clip, pre-selected on the next one. */
    var lastSelected: List<String>
        get() = readList(KEY_LAST)
        set(value) = writeList(KEY_LAST, value)

    /** false = Discard moves to Trash (auto-emptied after 30 days); true = delete immediately. */
    var discardPermanently: Boolean
        get() = sp.getBoolean(KEY_DISCARD_PERM, false)
        set(value) = sp.edit().putBoolean(KEY_DISCARD_PERM, value).apply()

    /** Whether the user wants the watcher running (used to restore the switch state). */
    var watcherEnabled: Boolean
        get() = sp.getBoolean(KEY_WATCHER, false)
        set(value) = sp.edit().putBoolean(KEY_WATCHER, value).apply()

    /** Upload clips to Google Photos with tags as the caption. */
    var photosUpload: Boolean
        get() = sp.getBoolean("photos_upload", false)
        set(value) = sp.edit().putBoolean("photos_upload", value).apply()

    var uploadWifiOnly: Boolean
        get() = sp.getBoolean("upload_wifi_only", false)
        set(value) = sp.edit().putBoolean("upload_wifi_only", value).apply()

    var photosConnected: Boolean
        get() = sp.getBoolean("photos_connected", false)
        set(value) = sp.edit().putBoolean("photos_connected", value).apply()

    /** The "Sideline" album in Google Photos, once created. */
    var albumId: String?
        get() = sp.getString("album_id", null)
        set(value) = sp.edit().putString("album_id", value).apply()

    fun addTag(tag: String): Boolean {
        val clean = tag.trim()
        if (clean.isEmpty()) return false
        val current = tags
        if (current.any { it.equals(clean, ignoreCase = true) }) return false
        tags = current + clean
        return true
    }

    fun removeTag(tag: String) {
        tags = tags.filterNot { it == tag }
        lastSelected = lastSelected.filterNot { it == tag }
    }

    fun moveTag(tag: String, delta: Int) {
        val list = tags.toMutableList()
        val i = list.indexOf(tag)
        val j = i + delta
        if (i < 0 || j < 0 || j >= list.size) return
        list.removeAt(i)
        list.add(j, tag)
        tags = list
    }

    private fun readList(key: String): List<String> {
        val raw = sp.getString(key, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { arr.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writeList(key: String, value: List<String>) {
        sp.edit().putString(key, JSONArray(value).toString()).apply()
    }

    companion object {
        private const val KEY_TAGS = "tags"
        private const val KEY_LAST = "last_selected"
        private const val KEY_DISCARD_PERM = "discard_permanently"
        private const val KEY_WATCHER = "watcher_enabled"
    }
}
