package com.cliptagger.app

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.media.ThumbnailUtils
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Size
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.DynamicColors
import java.util.ArrayDeque
import java.util.Date
import java.util.concurrent.Executors

/**
 * The floating panel shown over the camera after each clip:
 * tap tags, optionally type a word, then Save / Skip / Discard.
 * Clips recorded while the panel is open wait in a queue.
 */
class TagPanel(context: Context) {

    // Wallpaper-matched colours on Android 12+, like Pixel's own apps.
    private val ctx: Context = DynamicColors.wrapContextIfAvailable(
        ContextThemeWrapper(context, R.style.Theme_Sideline)
    )
    private val wm = context.getSystemService(WindowManager::class.java)
    private val prefs = Prefs(context)
    private val queue = ArrayDeque<Clip>()
    private val thumbExecutor = Executors.newSingleThreadExecutor()
    private val emphasized = PathInterpolator(0.05f, 0.7f, 0.1f, 1f) // Material 3 "emphasized decelerate"

    private var view: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var current: Clip? = null
    private val appContext = context.applicationContext

    /** Re-fits the panel when the phone rotates. */
    private val rotationWatcher = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            val v = view ?: return
            val lp = params ?: return
            fitToScreen(v, lp)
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

    /**
     * Sizes the panel for the current orientation: in landscape it's narrower and centred,
     * and the tag area scrolls so the Save / Skip / Discard buttons are always on screen.
     */
    private fun fitToScreen(v: View, lp: WindowManager.LayoutParams) {
        val bounds = wm.currentWindowMetrics.bounds
        val d = appContext.resources.displayMetrics.density
        val landscape = bounds.width() > bounds.height()
        val top = ((if (landscape) 12 else 40) * d).toInt()
        lp.y = top
        lp.width = if (landscape) minOf(bounds.width(), (600 * d).toInt())
        else WindowManager.LayoutParams.MATCH_PARENT
        // Room left for tags after the header (~80dp), buttons (~64dp), padding and margins.
        val fixed = ((80 + 64 + 48) * d).toInt()
        v.findViewById<MaxHeightScrollView>(R.id.middle).maxHeightPx =
            (bounds.height() - top - fixed).coerceAtLeast((96 * d).toInt())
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
        hide(animate = true)
        val clip = queue.pollFirst() ?: return
        if (!Settings.canDrawOverlays(ctx)) {
            MediaOps.toast(ctx, "Sideline needs 'Display over other apps' to show tags")
            queue.clear()
            return
        }
        current = clip
        try {
            show(clip)
            Diag.panelsShown++
        } catch (e: Exception) {
            Diag.error("panel", e)
            MediaOps.toast(ctx, "Couldn't show the panel: ${e.message}")
            view = null
            params = null
            current = null
        }
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun show(clip: Clip) {
        val v = LayoutInflater.from(ctx).inflate(R.layout.overlay_panel, null)
        val chips = v.findViewById<ChipGroup>(R.id.chips)
        val extra = v.findViewById<EditText>(R.id.extra)
        val title = v.findViewById<TextView>(R.id.title)
        val subtitle = v.findViewById<TextView>(R.id.subtitle)
        val thumb = v.findViewById<ImageView>(R.id.thumb)
        val noTags = v.findViewById<TextView>(R.id.no_tags)

        title.text = ctx.getString(R.string.panel_title_plain)
        val time = DateFormat.getTimeFormat(ctx).format(Date(clip.takenMillis))
        subtitle.text = if (clip.durationMs > 0) "$time · ${clip.durationLabel}" else time

        // Tag chips, pre-selecting whatever was used on the last clip.
        val allTags = prefs.tags
        val last = prefs.lastSelected.toSet()
        val inflater = LayoutInflater.from(ctx)
        allTags.forEach { tag ->
            val chip = inflater.inflate(R.layout.item_chip, chips, false) as Chip
            chip.text = tag
            chip.isChecked = tag in last
            chip.setOnCheckedChangeListener { _, _ -> updatePreview(v, clip) }
            chips.addView(chip)
        }
        noTags.visibility = if (allTags.isEmpty()) View.VISIBLE else View.GONE

        extra.doAfterTextChanged { updatePreview(v, clip) }
        extra.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                save(v, clip); true
            } else false
        }
        // The panel normally doesn't take key focus (so the camera's volume-key
        // shutter keeps working). Only grab focus when you tap the text box.
        extra.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) enableKeyboard(extra)
            false
        }

        v.findViewById<MaterialButton>(R.id.btn_save).setOnClickListener { save(v, clip) }
        v.findViewById<MaterialButton>(R.id.btn_skip).setOnClickListener {
            if (MediaOps.isHeld(clip)) MediaOps.uploadUntagged(ctx, clip)
            showNext()
        }
        v.findViewById<MaterialButton>(R.id.btn_discard).setOnClickListener {
            MediaOps.discard(ctx, clip)
            showNext()
        }

        updatePreview(v, clip)
        loadThumbnail(clip, thumb)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }
        fitToScreen(v, lp)
        view = v
        params = lp
        wm.addView(v, lp)
        updateQueueLabel()

        // Slide down and fade in.
        val d = ctx.resources.displayMetrics.density
        v.alpha = 0f
        v.translationY = -24 * d
        v.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(emphasized).start()
    }

    private fun enableKeyboard(field: EditText) {
        val v = view ?: return
        val lp = params ?: return
        if (lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0) {
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            wm.updateViewLayout(v, lp)
        }
        field.requestFocus()
        field.post {
            ctx.getSystemService(InputMethodManager::class.java)
                .showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun selectedTags(v: View): List<String> {
        val chips = v.findViewById<ChipGroup>(R.id.chips)
        val checked = (0 until chips.childCount)
            .map { chips.getChildAt(it) as Chip }
            .filter { it.isChecked }
            .map { it.text.toString() }
            .toSet()
        // Keep the user's tag order (e.g. kid names first), not tap order.
        return prefs.tags.filter { it in checked }
    }

    private fun updatePreview(v: View, clip: Clip) {
        val tags = selectedTags(v)
        val extra = v.findViewById<EditText>(R.id.extra).text.toString()
        v.findViewById<TextView>(R.id.preview).text = if (tags.isEmpty() && extra.isBlank()) {
            ctx.getString(R.string.preview_none)
        } else {
            ClipNamer.build(clip, tags, extra)
        }
        v.findViewById<MaterialButton>(R.id.btn_save).isEnabled = tags.isNotEmpty() || extra.isNotBlank()
    }

    private fun save(v: View, clip: Clip) {
        val tags = selectedTags(v)
        val extra = v.findViewById<EditText>(R.id.extra).text.toString()
        if (tags.isEmpty() && extra.isBlank()) return
        prefs.lastSelected = tags
        val name = ClipNamer.build(clip, tags, extra)
        if (MediaOps.isHeld(clip)) {
            val caption = (tags + extra.trim()).filter { it.isNotBlank() }.joinToString(" · ")
            MediaOps.saveAndUpload(ctx, clip, name, caption)
        } else {
            MediaOps.rename(ctx, clip, name)
        }
        showNext()
    }

    private fun loadThumbnail(clip: Clip, into: ImageView) {
        val appCtx = ctx.applicationContext
        try {
            thumbExecutor.execute {
                val size = Size(320, 180)
                val bmp = try {
                    val f = clip.file
                    if (f != null) ThumbnailUtils.createVideoThumbnail(f, size, null)
                    else appCtx.contentResolver.loadThumbnail(clip.uri, size, null)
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
            try {
                ctx.getSystemService(InputMethodManager::class.java)
                    .hideSoftInputFromWindow(v.windowToken, 0)
            } catch (_: Exception) {
            }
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
