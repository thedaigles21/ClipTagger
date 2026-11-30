package com.cliptagger.app

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.media.ThumbnailUtils
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Size
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.DynamicColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.ArrayDeque
import java.util.Date
import java.util.concurrent.Executors

/**
 * Small pop-up shown over the camera after each clip: Delete or Keep.
 * It keeps the clip and hides itself after a few seconds if you don't touch it,
 * so it never gets in the way of the next shot.
 */
class ClipPrompt(context: Context) {

    private val ctx: Context = DynamicColors.wrapContextIfAvailable(
        ContextThemeWrapper(context, R.style.Theme_Sideline)
    )
    private val appContext = context.applicationContext
    private val wm = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Clip>()
    private val thumbExecutor = Executors.newSingleThreadExecutor()
    private val emphasized = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

    private var view: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var current: Clip? = null
    private val autoKeep = Runnable { showNext() }

    private val rotationWatcher = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            val v = view ?: return
            val lp = params ?: return
            fitToScreen(lp)
            try {
                wm.updateViewLayout(v, lp)
            } catch (_: Exception) {
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    init {
        appContext.registerComponentCallbacks(rotationWatcher)
    }

    fun enqueue(clip: Clip) {
        queue.addLast(clip)
        if (current == null) showNext() else updateQueueLabel()
    }

    fun dismissAll() {
        try {
            appContext.unregisterComponentCallbacks(rotationWatcher)
        } catch (_: Exception) {
        }
        queue.clear()
        hide(animate = false)
        thumbExecutor.shutdownNow()
    }

    private fun showNext() {
        main.removeCallbacks(autoKeep)
        hide(animate = true)
        val clip = queue.pollFirst() ?: return
        if (!Settings.canDrawOverlays(ctx)) {
            MediaOps.toast(ctx, "Sideline needs 'Display over other apps'")
            queue.clear()
            return
        }
        current = clip
        try {
            show(clip)
            Diag.panelsShown++
        } catch (e: Exception) {
            Diag.error("prompt", e)
            view = null
            params = null
            current = null
        }
    }

    @SuppressLint("InflateParams")
    private fun show(clip: Clip) {
        val v = LayoutInflater.from(ctx).inflate(R.layout.overlay_prompt, null)
        val time = DateFormat.getTimeFormat(ctx).format(Date(clip.takenMillis))
        v.findViewById<TextView>(R.id.subtitle).text =
            if (clip.durationMs > 0) "$time · ${clip.durationLabel}" else time

        v.findViewById<MaterialButton>(R.id.btn_delete).setOnClickListener {
            MediaOps.discard(ctx, clip)
            showNext()
        }
        v.findViewById<MaterialButton>(R.id.btn_keep).setOnClickListener { showNext() }

        loadThumbnail(clip, v.findViewById(R.id.thumb))

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        fitToScreen(lp)
        view = v
        params = lp
        wm.addView(v, lp)
        updateQueueLabel()

        val d = ctx.resources.displayMetrics.density
        v.alpha = 0f
        v.translationY = -24 * d
        v.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(emphasized).start()

        // Countdown bar, then keep the clip automatically.
        val seconds = Prefs(appContext).autoKeepSeconds
        val bar = v.findViewById<LinearProgressIndicator>(R.id.countdown)
        if (seconds > 0) {
            bar.max = 1000
            bar.progress = 1000
            android.animation.ObjectAnimator.ofInt(bar, "progress", 1000, 0).apply {
                duration = seconds * 1000L
                interpolator = LinearInterpolator()
                start()
            }
            main.postDelayed(autoKeep, seconds * 1000L)
        } else {
            bar.visibility = View.GONE
        }
    }

    /** Narrow and centred; same compact size in portrait and landscape. */
    private fun fitToScreen(lp: WindowManager.LayoutParams) {
        val bounds = wm.currentWindowMetrics.bounds
        val d = appContext.resources.displayMetrics.density
        val landscape = bounds.width() > bounds.height()
        lp.y = ((if (landscape) 12 else 40) * d).toInt()
        lp.width = minOf(bounds.width(), (440 * d).toInt())
    }

    private fun loadThumbnail(clip: Clip, into: ImageView) {
        try {
            thumbExecutor.execute {
                val size = Size(240, 135)
                val bmp = try {
                    val f = clip.file
                    if (f != null) ThumbnailUtils.createVideoThumbnail(f, size, null)
                    else appContext.contentResolver.loadThumbnail(clip.uri, size, null)
                } catch (e: Exception) {
                    null
                }
                if (bmp != null) into.post { into.setImageBitmap(bmp) }
            }
        } catch (_: Exception) {
        }
    }

    private fun updateQueueLabel() {
        val label = view?.findViewById<TextView>(R.id.queue) ?: return
        label.visibility = if (queue.isEmpty()) View.GONE else View.VISIBLE
        label.text = ctx.getString(R.string.queue_label, queue.size)
    }

    private fun hide(animate: Boolean) {
        view?.let { v ->
            val remove = {
                try {
                    wm.removeView(v)
                } catch (_: Exception) {
                }
            }
            if (animate) {
                v.animate().alpha(0f).translationY(-12 * ctx.resources.displayMetrics.density)
                    .setDuration(150).withEndAction(remove).start()
            } else {
                remove()
            }
        }
        view = null
        params = null
        current = null
    }
}
