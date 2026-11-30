package com.cliptagger.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.util.Size
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import java.util.ArrayDeque
import java.util.concurrent.Executors

/**
 * The floating panel shown over the camera after each clip:
 * tap tags, optionally type a word, then Save / Skip / Discard.
 * Clips recorded while the panel is open wait in a queue.
 */
class TagPanel(context: Context) {

    private val ctx = ContextThemeWrapper(context, R.style.Theme_ClipTagger)
    private val wm = context.getSystemService(WindowManager::class.java)
    private val prefs = Prefs(context)
    private val queue = ArrayDeque<Clip>()
    private val thumbExecutor = Executors.newSingleThreadExecutor()

    private var view: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var current: Clip? = null

    fun enqueue(clip: Clip) {
        queue.addLast(clip)
        if (current == null) showNext() else updateQueueLabel()
    }

    fun dismissAll() {
        queue.clear()
        hide()
        thumbExecutor.shutdownNow()
    }

    private fun showNext() {
        hide()
        val clip = queue.pollFirst() ?: return
        if (!Settings.canDrawOverlays(ctx)) {
            MediaOps.toast(ctx, "ClipTagger needs 'Display over other apps' to show tags")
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
        val thumb = v.findViewById<ImageView>(R.id.thumb)
        val noTags = v.findViewById<TextView>(R.id.no_tags)

        title.text = if (clip.durationMs > 0) ctx.getString(R.string.panel_title, clip.durationLabel)
        else ctx.getString(R.string.panel_title_plain)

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
        v.findViewById<MaterialButton>(R.id.btn_skip).setOnClickListener { showNext() }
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
            gravity = Gravity.TOP
            // Leaves room above for the recording bar if you start filming again.
            y = (ctx.resources.displayMetrics.density * 104).toInt()
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }
        view = v
        params = lp
        wm.addView(v, lp)
        updateQueueLabel()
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
        val preview = v.findViewById<TextView>(R.id.preview)
        preview.text = if (tags.isEmpty() && extra.isBlank()) {
            ctx.getString(R.string.preview_none)
        } else {
            ClipNamer.build(clip, tags, extra)
        }
    }

    private fun save(v: View, clip: Clip) {
        val tags = selectedTags(v)
        val extra = v.findViewById<EditText>(R.id.extra).text.toString()
        prefs.lastSelected = tags
        if (tags.isNotEmpty() || extra.isNotBlank()) {
            MediaOps.rename(ctx, clip, ClipNamer.build(clip, tags, extra))
        }
        showNext()
    }

    private fun loadThumbnail(clip: Clip, into: ImageView) {
        val appCtx = ctx.applicationContext
        try {
            thumbExecutor.execute {
                val bmp = try {
                    appCtx.contentResolver.loadThumbnail(clip.uri, Size(320, 180), null)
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

    private fun hide() {
        view?.let { v ->
            try {
                ctx.getSystemService(InputMethodManager::class.java)
                    .hideSoftInputFromWindow(v.windowToken, 0)
                wm.removeView(v)
            } catch (_: Exception) {
            }
        }
        view = null
        params = null
        current = null
    }
}
