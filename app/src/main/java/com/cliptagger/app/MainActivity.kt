package com.cliptagger.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.concurrent.Executors

/** Setup screen: permissions, on/off switch, tag list, options. */
class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var watchSwitch: MaterialSwitch
    private lateinit var permissionsBox: LinearLayout
    private lateinit var tagList: LinearLayout
    private var settingSwitch = false
    private val bg = Executors.newSingleThreadExecutor()
    private var available: Updater.Release? = null

    private val requestRuntime = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        watchSwitch = findViewById(R.id.watch_switch)
        permissionsBox = findViewById(R.id.permissions)
        tagList = findViewById(R.id.tag_list)

        watchSwitch.setOnCheckedChangeListener { _, checked ->
            if (settingSwitch) return@setOnCheckedChangeListener
            if (checked) {
                if (requiredMissing()) {
                    setSwitch(false)
                    MediaOps.toast(this, "Grant the required permissions first")
                } else {
                    ClipWatcherService.start(this)
                }
            } else {
                ClipWatcherService.stop(this)
            }
        }

        findViewById<MaterialButton>(R.id.test_panel).setOnClickListener {
            if (requiredMissing()) {
                MediaOps.toast(this, "Grant the required permissions first")
            } else {
                if (!ClipWatcherService.running) {
                    ClipWatcherService.start(this)
                    setSwitch(true)
                }
                ClipWatcherService.showTest(this)
            }
        }
        findViewById<TextView>(R.id.version).text = "Version build ${Updater.installedBuild(this)}"
        findViewById<MaterialButton>(R.id.update).setOnClickListener { onUpdateTapped() }
        checkForUpdate(quiet = true)

        findViewById<MaterialButton>(R.id.refresh_status).setOnClickListener { refresh() }

        val newTag = findViewById<EditText>(R.id.new_tag)
        val add = { addTag(newTag) }
        findViewById<MaterialButton>(R.id.add_tag).setOnClickListener { add() }
        newTag.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { add(); true } else false
        }

        val discardSwitch = findViewById<MaterialSwitch>(R.id.discard_switch)
        discardSwitch.isChecked = prefs.discardPermanently
        discardSwitch.setOnCheckedChangeListener { _, checked -> prefs.discardPermanently = checked }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        // Restart the watcher if it should be on but the system stopped it.
        if (prefs.watcherEnabled && !ClipWatcherService.running && !requiredMissing()) {
            ClipWatcherService.start(this)
        }
        setSwitch(prefs.watcherEnabled && !requiredMissing())
        renderPermissions()
        renderTags()
        findViewById<TextView>(R.id.status).text = Diag.summary(ClipWatcherService.running)
    }

    // ---- Updates ----------------------------------------------------------

    private fun checkForUpdate(quiet: Boolean) {
        val button = findViewById<MaterialButton>(R.id.update)
        if (!quiet) { button.isEnabled = false; button.text = "Checking…" }
        bg.execute {
            val result = runCatching { Updater.fetchLatest() }
            runOnUiThread {
                button.isEnabled = true
                val latest = result.getOrNull()
                if (latest != null && latest.build > Updater.installedBuild(this)) {
                    available = latest
                    button.text = "Install build ${latest.build}"
                } else {
                    available = null
                    button.text = getString(R.string.check_update)
                    if (!quiet) {
                        MediaOps.toast(
                            this,
                            result.exceptionOrNull()?.message ?: "You're on the latest version"
                        )
                    }
                }
            }
        }
    }

    private fun onUpdateTapped() {
        val release = available ?: return checkForUpdate(quiet = false)
        if (!packageManager.canRequestPackageInstalls()) {
            MediaOps.toast(this, "Allow ClipTagger to install updates, then tap the button again")
            openSpecialAccess(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
            return
        }
        val button = findViewById<MaterialButton>(R.id.update)
        button.isEnabled = false
        button.text = "Downloading…"
        bg.execute {
            val result = runCatching { Updater.downloadAndInstall(this, release) }
            runOnUiThread {
                button.isEnabled = true
                button.text = "Install build ${release.build}"
                result.exceptionOrNull()?.let { MediaOps.toast(this, "Update failed: ${it.message}") }
            }
        }
    }

    private fun setSwitch(on: Boolean) {
        settingSwitch = true
        watchSwitch.isChecked = on
        settingSwitch = false
    }

    // ---- Permissions ------------------------------------------------------

    private fun hasVideos() = ContextCompat.checkSelfPermission(
        this,
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE
    ) == PackageManager.PERMISSION_GRANTED

    private fun hasNotifications() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

    private fun hasOverlay() = Settings.canDrawOverlays(this)
    private fun hasMediaManagement() = MediaStore.canManageMedia(this)
    private fun hasAllFiles() = Environment.isExternalStorageManager()

    private fun requiredMissing() = !hasVideos() || !hasOverlay()

    private fun requestRuntimePermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            perms += Manifest.permission.READ_MEDIA_VIDEO
            perms += Manifest.permission.POST_NOTIFICATIONS
        } else {
            perms += Manifest.permission.READ_EXTERNAL_STORAGE
        }
        requestRuntime.launch(perms.toTypedArray())
    }

    private fun openSpecialAccess(action: String) {
        val intent = Intent(action, Uri.parse("package:$packageName"))
        try {
            startActivity(intent)
        } catch (e: Exception) {
            // Some screens don't accept a package; fall back to the app's info page.
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        }
    }

    private fun renderPermissions() {
        permissionsBox.removeAllViews()
        addPermissionRow(
            "Videos", "Required. Lets the app see new clips. Choose \"Allow all\".",
            hasVideos()
        ) { requestRuntimePermissions() }
        addPermissionRow(
            "Display over other apps", "Required. Shows the tag panel on top of the camera.",
            hasOverlay()
        ) { openSpecialAccess(Settings.ACTION_MANAGE_OVERLAY_PERMISSION) }
        addPermissionRow(
            "Notifications", "Recommended. Shows that the watcher is on, with a Turn off button.",
            hasNotifications()
        ) { requestRuntimePermissions() }
        addPermissionRow(
            "Media management", "Recommended. Renames and discards without a confirm dialog each time.",
            hasMediaManagement()
        ) { openSpecialAccess(Settings.ACTION_REQUEST_MANAGE_MEDIA) }
        addPermissionRow(
            "All files access", "Optional. Saves without briefly interrupting the camera.",
            hasAllFiles()
        ) { openSpecialAccess(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION) }
    }

    private fun addPermissionRow(title: String, desc: String, granted: Boolean, onGrant: () -> Unit) {
        val row = LayoutInflater.from(this).inflate(R.layout.item_permission_row, permissionsBox, false)
        row.findViewById<TextView>(R.id.perm_title).text = title
        row.findViewById<TextView>(R.id.perm_desc).text = desc
        val btn = row.findViewById<MaterialButton>(R.id.perm_button)
        if (granted) {
            btn.text = getString(R.string.granted)
            btn.isEnabled = false
        } else {
            btn.text = getString(R.string.grant)
            btn.setOnClickListener { onGrant() }
        }
        permissionsBox.addView(row)
    }

    // ---- Tags -------------------------------------------------------------

    private fun addTag(field: EditText) {
        val text = field.text.toString()
        if (text.isBlank()) return
        if (prefs.addTag(text)) {
            field.setText("")
            renderTags()
        } else {
            MediaOps.toast(this, "That tag already exists")
        }
    }

    private fun renderTags() {
        tagList.removeAllViews()
        val tags = prefs.tags
        if (tags.isEmpty()) {
            val empty = TextView(this).apply {
                text = getString(R.string.tags_empty)
                setPadding(0, 16, 0, 16)
            }
            tagList.addView(empty)
            return
        }
        tags.forEachIndexed { i, tag ->
            val row = LayoutInflater.from(this).inflate(R.layout.item_tag_row, tagList, false)
            row.findViewById<TextView>(R.id.tag_name).text = tag
            row.findViewById<MaterialButton>(R.id.up).apply {
                isEnabled = i > 0
                setOnClickListener { prefs.moveTag(tag, -1); renderTags() }
            }
            row.findViewById<MaterialButton>(R.id.down).apply {
                isEnabled = i < tags.size - 1
                setOnClickListener { prefs.moveTag(tag, +1); renderTags() }
            }
            row.findViewById<MaterialButton>(R.id.delete).setOnClickListener {
                prefs.removeTag(tag); renderTags()
            }
            tagList.addView(row)
        }
    }
}
