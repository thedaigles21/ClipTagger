package com.cliptagger.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.google.android.material.button.MaterialButton

/**
 * Small bar shown while a clip is recording, with a "Cancel clip" button.
 * Cancelling marks the clip; it's discarded the moment recording stops.
 */
class RecordingBar(context: Context) {
    private val ctx = ContextThemeWrapper(context, R.style.Theme_ClipTagger)
    private val wm = context.getSystemService(WindowManager::class.java)
    private var view: View? = null

    /** Read on the main thread when the finished clip arrives. */
    var isCancelled = false
        private set

    @SuppressLint("InflateParams")
    fun show() {
        if (view != null) return
        if (!Settings.canDrawOverlays(ctx)) return
        isCancelled = false
        val v = LayoutInflater.from(ctx).inflate(R.layout.overlay_recording, null)
        val label = v.findViewById<TextView>(R.id.rec_label)
        val button = v.findViewById<MaterialButton>(R.id.rec_cancel)
        fun render() {
            if (isCancelled) {
                label.text = ctx.getString(R.string.rec_will_discard)
                button.text = ctx.getString(R.string.undo)
            } else {
                label.text = ctx.getString(R.string.rec_recording)
                button.text = ctx.getString(R.string.cancel_clip)
            }
        }
        button.setOnClickListener {
            isCancelled = !isCancelled
            render()
        }
        render()

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (ctx.resources.displayMetrics.density * 40).toInt()
        }
        try {
            wm.addView(v, lp)
            view = v
        } catch (e: Exception) {
            Diag.error("recording bar", e)
        }
    }

    fun hide() {
        view?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        view = null
    }
}
