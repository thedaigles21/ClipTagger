package com.daigle.repcoach

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.ValueCallback
import androidx.activity.result.contract.ActivityResultContracts
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Rep Coach: a full-screen window onto the Rep Coach page on claude.ai.
 * The workout app itself lives on claude.ai, so it updates without a new APK.
 */
class MainActivity : ComponentActivity() {

    companion object {
        const val APP_URL = "https://claude.ai/artifact/45cnKnNj6KNbyQDTVUS6cK"

        // Pages that stay inside the app. Everything else (how-to pages,
        // "Open in Google Drive", email links) opens in the phone's browser.
        private val IN_APP_HOSTS = listOf(
            "claude.ai", "claudeusercontent.com", "anthropic.com", "claude.com"
        )

        // Google and Apple refuse to show their sign-in pages inside apps.
        private val BLOCKED_SIGN_IN_HOSTS = listOf("accounts.google.com", "appleid.apple.com")

        fun isBlockedSignIn(uri: Uri): Boolean {
            val host = uri.host ?: return false
            return BLOCKED_SIGN_IN_HOSTS.any { host == it || host.endsWith(".$it") }
        }

        fun staysInApp(uri: Uri): Boolean {
            val host = uri.host ?: return false
            return IN_APP_HOSTS.any { host == it || host.endsWith(".$it") }
        }
    }

    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    // "Add video": film with the camera or pick a clip, then hand it to the page.
    private val pickVideo = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = res.data?.data
        fileCallback?.onReceiveValue(if (res.resultCode == RESULT_OK && uri != null) arrayOf(uri) else null)
        fileCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        root = FrameLayout(this)
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        // Keep the page clear of the status bar, navigation bar and keyboard.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        applyColors()

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true) // the app runs in a frame on another claude domain
        }

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            loadWithOverviewMode = true
            useWideViewPort = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        val fullFrame = assets.open("fullframe.js").bufferedReader().use { it.readText() }
        web.webViewClient = object : WebViewClient() {
            // Hide Claude's own top bar so the workout fills the screen (see assets/fullframe.js).
            override fun onPageFinished(view: WebView, url: String?) { view.evaluateJavascript(fullFrame, null) }
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) { view.evaluateJavascript(fullFrame, null) }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (isBlockedSignIn(uri)) { explainSignIn(); return true }
                if (uri.scheme == "https" && staysInApp(uri)) return false
                openOutside(uri)
                return true
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            // Links that open a new window (target=_blank): in-app hosts load here, the rest go to the browser.
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val probe = WebView(this@MainActivity)
                probe.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                        val uri = request.url
                        when {
                            isBlockedSignIn(uri) -> explainSignIn()
                            uri.scheme == "https" && staysInApp(uri) -> web.loadUrl(uri.toString())
                            else -> openOutside(uri)
                        }
                        v.destroy()
                        return true
                    }
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = probe
                resultMsg.sendToTarget()
                return true
            }

            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                val pick = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*")
                val film = Intent(MediaStore.ACTION_VIDEO_CAPTURE)
                val chooser = Intent.createChooser(pick, "Add exercise video").putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(film))
                return try { pickVideo.launch(chooser); true } catch (_: Exception) { fileCallback = null; false }
            }

            // Full-screen video.
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                fullscreenView?.let { onHideCustomView() }
                fullscreenView = view
                fullscreenCallback = callback
                root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                WindowInsetsControllerCompat(window, root).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }

            override fun onHideCustomView() {
                fullscreenView?.let { root.removeView(it) }
                fullscreenView = null
                fullscreenCallback?.onCustomViewHidden()
                fullscreenCallback = null
                WindowInsetsControllerCompat(window, root).show(WindowInsetsCompat.Type.systemBars())
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreenView != null -> web.webChromeClient?.onHideCustomView()
                    web.canGoBack() -> web.goBack()
                    else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })

        if (savedInstanceState != null) web.restoreState(savedInstanceState) else web.loadUrl(APP_URL)
    }

    private fun applyColors() {
        val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val bg = if (night) Color.parseColor("#0E0F10") else Color.parseColor("#F5F4F0")
        root.setBackgroundColor(bg)
        web.setBackgroundColor(bg)
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
    }

    private var signInDialog: AlertDialog? = null

    private fun explainSignIn() {
        if (signInDialog?.isShowing == true) return
        signInDialog = AlertDialog.Builder(this)
            .setTitle("Use \"Continue with email\"")
            .setMessage(
                "Google doesn't allow its sign-in inside apps.\n\n" +
                "1. Type your email and tap Continue with email.\n" +
                "2. Open the email from Claude and tap the sign-in link. It opens in Chrome and shows a 6-digit code.\n" +
                "3. Come back here and enter that code."
            )
            .setPositiveButton("OK") { _, _ ->
                if (web.url?.let { isBlockedSignIn(Uri.parse(it)) } == true) web.loadUrl(APP_URL)
            }
            .show()
    }

    private fun openOutside(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush() // keep you signed in
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
