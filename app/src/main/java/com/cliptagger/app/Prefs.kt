package com.cliptagger.app

import android.content.Context

/** Settings, kept in SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("clip_tagger", Context.MODE_PRIVATE)

    /** Seconds before the pop-up keeps the clip and hides by itself (0 = never). */
    var autoKeepSeconds: Int
        get() = sp.getInt("auto_keep_seconds", 6)
        set(value) = sp.edit().putInt("auto_keep_seconds", value).apply()

    /** false = Discard moves to Trash (auto-emptied after 30 days); true = delete immediately. */
    var discardPermanently: Boolean
        get() = sp.getBoolean(KEY_DISCARD_PERM, false)
        set(value) = sp.edit().putBoolean(KEY_DISCARD_PERM, value).apply()

    /** Whether the user wants the watcher running (used to restore the switch state). */
    var watcherEnabled: Boolean
        get() = sp.getBoolean(KEY_WATCHER, false)
        set(value) = sp.edit().putBoolean(KEY_WATCHER, value).apply()

    companion object {
        private const val KEY_DISCARD_PERM = "discard_permanently"
        private const val KEY_WATCHER = "watcher_enabled"
    }
}
