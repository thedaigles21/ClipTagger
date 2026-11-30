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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputLayout
import java.util.concurrent.Executors

/** Setup screen: on/off, permissions, tags, options, updates. */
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

    private val photosConsent = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        try {
            val r = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(result.data)
            onPhotosAuthorized(r)
        } catch (e: Exception) {
            MediaOps.toast(this, "Google Photos not connected: ${e.message}")
            renderPhotos()
        }
    }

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
                    MediaOps.toast(this, "Allow the permissions below first")
                } else {
                    ClipWatcherService.start(this)
                }
            } else {
                ClipWatcherService.stop(this)
            }
            renderHero()
        }

        // Tags
        val newTag = findViewById<EditText>(R.id.new_tag)
        findViewById<TextInputLayout>(R.id.new_tag_layout).setEndIconOnClickListener { addTag(newTag) }
        newTag.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { addTag(newTag); true } else false
        }

        // Google Photos
        findViewById<MaterialButton>(R.id.photos_connect).setOnClickListener { connectPhotos() }
        findViewById<MaterialSwitch>(R.id.photos_switch).setOnCheckedChangeListener { b, checked ->
            if (settingSwitch) return@setOnCheckedChangeListener
            if (checked && !hasAllFiles()) {
                b.isChecked = false
                MediaOps.toast(this, "Needs All files access to keep clips out of the Camera folder")
                openSpecialAccess(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            } else if (checked && !prefs.photosConnected) {
                b.isChecked = false
                connectPhotos(enableAfter = true)
            } else {
                prefs.photosUpload = checked
            }
            renderPhotos()
        }
        findViewById<MaterialSwitch>(R.id.wifi_switch).apply {
            isChecked = prefs.uploadWifiOnly
            setOnCheckedChangeListener { _, checked -> prefs.uploadWifiOnly = checked }
        }

        // Options
        val discardSwitch = findViewById<MaterialSwitch>(R.id.discard_switch)
        discardSwitch.isChecked = prefs.discardPermanently
        discardSwitch.setOnCheckedChangeListener { _, checked -> prefs.discardPermanently = checked }

        // Updates
        findViewById<TextView>(R.id.version).text = "Version ${Updater.installedBuild(this)}"
        findViewById<MaterialButton>(R.id.update).setOnClickListener { onUpdateTapped() }
        checkForUpdate(quiet = true)

        // Troubleshooting (collapsed by default)
        val body = findViewById<View>(R.id.trouble_body)
        val chevron = findViewById<ImageView>(R.id.trouble_chevron)
        findViewById<View>(R.id.trouble_header).setOnClickListener {
            val open = body.visibility != View.VISIBLE
            body.visibility = if (open) View.VISIBLE else View.GONE
            chevron.animate().rotation(if (open) 180f else 0f).setDuration(200).start()
            if (open) renderStatus()
        }
        findViewById<MaterialButton>(R.id.test_panel).setOnClickListener {
            if (requiredMissing()) {
                MediaOps.toast(this, "Allow the permissions above first")
            } else {
                if (!ClipWatcherService.running) {
                    ClipWatcherService.start(this)
                    setSwitch(true)
                }
                ClipWatcherService.showTest(this)
            }
        }
        findViewById<MaterialButton>(R.id.refresh_status).setOnClickListener { renderStatus() }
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
        renderHero()
        renderPermissions()
        renderTags()
        renderPhotos()
        renderStatus()
    }

    // ---- Google Photos ----------------------------------------------------

    private var enableAfterConnect = false

    private fun connectPhotos(enableAfter: Boolean = false) {
        enableAfterConnect = enableAfter
        Identity.getAuthorizationClient(this).authorize(PhotosUploader.authRequest())
            .addOnSuccessListener { r ->
                val pi = r.pendingIntent
                if (r.hasResolution() && pi != null) {
                    photosConsent.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } else {
                    onPhotosAuthorized(r)
                }
            }
            .addOnFailureListener { e ->
                MediaOps.toast(this, "Couldn't connect: ${e.message}")
                Diag.error("photos connect", e)
            }
    }

    private fun onPhotosAuthorized(r: AuthorizationResult) {
        if (r.accessToken.isNullOrEmpty()) {
            MediaOps.toast(this, "Google Photos not connected")
        } else {
            prefs.photosConnected = true
            if (enableAfterConnect && hasAllFiles()) prefs.photosUpload = true
            MediaOps.toast(this, "Google Photos connected")
        }
        renderPhotos()
    }

    private fun renderPhotos() {
        val connected = prefs.photosConnected
        val on = prefs.photosUpload && connected && hasAllFiles()
        settingSwitch = true
        findViewById<MaterialSwitch>(R.id.photos_switch).isChecked = on
        settingSwitch = false
        findViewById<MaterialButton>(R.id.photos_connect).apply {
            text = if (connected) "Reconnect Google Photos" else getString(R.string.photos_connect)
            visibility = View.VISIBLE
        }
        findViewById<View>(R.id.wifi_switch).visibility = if (on) View.VISIBLE else View.GONE
        val status = findViewById<TextView>(R.id.photos_status)
        status.text = when {
            !connected -> "Not connected"
            !on -> "Off"
            else -> "On"
        }
        if (on) {
            bg.execute {
                val n = PhotosUploader.pendingCount(this)
                runOnUiThread {
                    if (n > 0) status.text = "On · $n uploading"
                }
            }
        }
    }

    private fun renderStatus() {
        findViewById<TextView>(R.id.status).text = Diag.summary(ClipWatcherService.running)
    }

    /** The big card at the top: colour and text follow the on/off state. */
    private fun renderHero() {
        val on = watchSwitch.isChecked
        val missing = requiredMissing()
        val (title, body) = when {
            missing -> R.string.hero_setup_title to R.string.hero_setup_body
            on -> R.string.hero_on_title to R.string.hero_on_body
            else -> R.string.hero_off_title to R.string.hero_off_body
        }
        val bgAttr = if (on) com.google.android.material.R.attr.colorPrimaryContainer
        else com.google.android.material.R.attr.colorSurfaceContainerHigh
        val fgAttr = if (on) com.google.android.material.R.attr.colorOnPrimaryContainer
        else com.google.android.material.R.attr.colorOnSurface
        val card = findViewById<MaterialCardView>(R.id.hero)
        card.setCardBackgroundColor(MaterialColors.getColor(card, bgAttr))
        val fg = MaterialColors.getColor(card, fgAttr)
        findViewById<TextView>(R.id.hero_title).apply { setText(title); setTextColor(fg) }
        findViewById<TextView>(R.id.hero_body).apply { setText(body); setTextColor(fg) }
    }

    private fun setSwitch(on: Boolean) {
        settingSwitch = true
        watchSwitch.isChecked = on
        settingSwitch = false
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
                    button.text = "Install version ${latest.build}"
                } else {
                    available = null
                    button.text = getString(R.string.check_update)
                    if (!quiet) {
                        MediaOps.toast(this, result.exceptionOrNull()?.message ?: "You're up to date")
                    }
                }
            }
        }
    }

    private fun onUpdateTapped() {
        val release = available ?: return checkForUpdate(quiet = false)
        if (!packageManager.canRequestPackageInstalls()) {
            MediaOps.toast(this, "Allow Sideline to install updates, then tap again")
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
                button.text = "Install version ${release.build}"
                result.exceptionOrNull()?.let { MediaOps.toast(this, "Update failed: ${it.message}") }
            }
        }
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
        try {
            startActivity(Intent(action, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        }
    }

    private fun renderPermissions() {
        data class Perm(val title: String, val desc: String, val granted: Boolean, val grant: () -> Unit)
        val perms = listOf(
            Perm("Videos", "Required · see new clips. Choose \"Allow all\".", hasVideos()) {
                requestRuntimePermissions()
            },
            Perm("Display over other apps", "Required · show tags over the camera", hasOverlay()) {
                openSpecialAccess(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            },
            Perm("All files access", "Makes the pop-up instant", hasAllFiles()) {
                openSpecialAccess(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            },
            Perm("Media management", "Rename and discard without asking", hasMediaManagement()) {
                openSpecialAccess(Settings.ACTION_REQUEST_MANAGE_MEDIA)
            },
            Perm("Notifications", "Shows when Sideline is on", hasNotifications()) {
                requestRuntimePermissions()
            },
        )
        // Once everything is allowed, the whole section disappears.
        val allGranted = perms.all { it.granted }
        findViewById<View>(R.id.permissions_title).visibility = if (allGranted) View.GONE else View.VISIBLE
        findViewById<View>(R.id.permissions_card).visibility = if (allGranted) View.GONE else View.VISIBLE

        permissionsBox.removeAllViews()
        perms.forEach { p ->
            val row = LayoutInflater.from(this).inflate(R.layout.item_permission_row, permissionsBox, false)
            row.findViewById<TextView>(R.id.perm_title).text = p.title
            row.findViewById<TextView>(R.id.perm_desc).text = p.desc
            val btn = row.findViewById<MaterialButton>(R.id.perm_button)
            val check = row.findViewById<ImageView>(R.id.perm_check)
            if (p.granted) {
                btn.visibility = View.GONE
                check.visibility = View.VISIBLE
            } else {
                btn.text = getString(R.string.grant)
                btn.setOnClickListener { p.grant() }
            }
            permissionsBox.addView(row)
        }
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
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                setTextColor(
                    MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
                )
                setPadding(0, 24, 0, 8)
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
