package com.searchbrowser.android

import com.searchbrowser.android.design.tr

import android.app.PictureInPictureParams
import android.app.SearchManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.KeyEvent
import android.view.WindowManager
import android.webkit.ValueCallback
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.searchbrowser.android.browser.Browser
import com.searchbrowser.android.data.Address
import com.searchbrowser.android.data.OutsideFiles
import com.searchbrowser.android.data.Prefs
import com.searchbrowser.android.design.Palette
import com.searchbrowser.android.design.SearchTheme
import com.searchbrowser.android.engine.Dusk
import com.searchbrowser.android.design.Strings
import com.searchbrowser.android.ui.BrowserShell
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val browser: Browser
        get() = (application as SearchApplication).browser

    private var fileUploadCallback: ValueCallback<Array<Uri>>? = null
    private val webMediaPermissions = WebMediaPermissions(this)
    private var pendingPermCallback: ((Boolean) -> Unit)? = null

    // Any one is enough: a person may allow only an approximate location.
    private val runtimePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val cb = pendingPermCallback
        pendingPermCallback = null
        cb?.invoke(results.values.any { it })
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val cb = fileUploadCallback
        fileUploadCallback = null
        if (cb == null) return@registerForActivityResult
        val data = result.data
        val uris = when {
            result.resultCode != RESULT_OK || data == null -> null
            data.clipData != null -> {
                val clip = data.clipData!!
                List(clip.itemCount) { i -> clip.getItemAt(i).uri }
            }
            data.data != null -> listOf(data.data!!)
            else -> null
        }?.filter { it != null && OutsideFiles.accepts(it.scheme, it.authority, packageName) }
        cb.onReceiveValue(uris?.takeIf { it.isNotEmpty() }?.toTypedArray())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        Strings.appLocale = resources.configuration.locales[0]
        browser.attachActivity(this)
        wireActivityCallbacks()
        registerBackNavigation()
        if (savedInstanceState == null) handleIntent(intent)
        // What another device changed is fetched on coming back, and now and then while in use.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    browser.refreshSync()
                    delay(60_000)
                }
            }
        }

        setContent {
            LaunchedEffect(Prefs.look) {
                Prefs.look.applyNightMode()
            }
            SearchTheme(look = Prefs.look) {
                val colors = Palette.current
                val activeTab = browser.active
                val isPrivateLocked = browser.locked && activeTab?.isPrivate == true
                val onPage = !browser.editing && !browser.showingTabs &&
                    !browser.settings && !browser.showingBookmarks && !browser.showingOthers &&
                    !browser.siteSheet && activeTab?.isBlank != true && activeTab?.failure == null &&
                    !isPrivateLocked
                val edge = activeTab?.edgeColor
                val bottomEdge = activeTab?.bottomEdgeColor
                val statusDarkIcons = when {
                    browser.peek != null -> false
                    onPage && !browser.holding && edge != null -> {
                        val r = android.graphics.Color.red(edge) / 255f
                        val g = android.graphics.Color.green(edge) / 255f
                        val b = android.graphics.Color.blue(edge) / 255f
                        (0.2126f * r + 0.7152f * g + 0.0722f * b) >= 0.55f
                    }
                    else -> !colors.isDark
                }
                val navDarkIcons = when {
                    browser.peek != null -> false
                    onPage && !browser.holding && bottomEdge != null -> {
                        val r = android.graphics.Color.red(bottomEdge) / 255f
                        val g = android.graphics.Color.green(bottomEdge) / 255f
                        val b = android.graphics.Color.blue(bottomEdge) / 255f
                        (0.2126f * r + 0.7152f * g + 0.0722f * b) >= 0.55f
                    }
                    else -> !colors.isDark
                }
                // Private tabs stay out of Recents, screenshots and screen sharing.
                val secret = activeTab?.isPrivate == true || (browser.showingTabs && browser.privateView)
                SideEffect {
                    window.setFlags(if (secret) WindowManager.LayoutParams.FLAG_SECURE else 0, WindowManager.LayoutParams.FLAG_SECURE)
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.isAppearanceLightStatusBars = statusDarkIcons
                    controller.isAppearanceLightNavigationBars = navDarkIcons
                }
                BrowserShell(browser = browser)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Strings.appLocale = resources.configuration.locales[0]
    }

    private fun wireActivityCallbacks() {
        browser.mediaPermissions = webMediaPermissions
        browser.onRequestFileChooser = { callback, intent ->
            fileUploadCallback?.onReceiveValue(null)
            fileUploadCallback = callback
            runCatching { fileChooserLauncher.launch(intent) }.onFailure {
                fileUploadCallback?.onReceiveValue(null)
                fileUploadCallback = null
            }
        }
        browser.onRequestBiometricUnlock = { promptBiometricUnlock() }
        browser.onRequestRuntimePermissions = { perms, callback ->
            val granted = perms.any {
                ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
            }
            if (granted) {
                callback(true)
            } else {
                pendingPermCallback?.invoke(false)
                pendingPermCallback = callback
                runtimePermLauncher.launch(perms)
            }
        }
        browser.onFullscreenChanged = { entering ->
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (entering) {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        browser.onShareUrl = { url, title ->
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
                if (!title.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
            }
            startActivity(Intent.createChooser(shareIntent, title ?: url))
        }
        browser.onPrintTab = { tab ->
            Browser.printWebView(this, tab)
        }
    }

    private fun registerBackNavigation() {
        val callback = object : OnBackPressedCallback(browser.hasBack) {
            override fun handleOnBackPressed() = browser.goBack()
        }
        onBackPressedDispatcher.addCallback(this, callback)
        // Off when Back would leave, so Android can show the home screen behind the swipe.
        lifecycleScope.launch {
            snapshotFlow { browser.hasBack }.collect { callback.isEnabled = it }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            ACTION_NEW_TAB -> {
                Prefs.updateWelcomed(true)
                browser.dismissOverlays()
                browser.newTab(private = false)
            }
            ACTION_NEW_PRIVATE_TAB -> {
                Prefs.updateWelcomed(true)
                browser.dismissOverlays()
                browser.newTab(private = true)
            }
            Intent.ACTION_VIEW -> {
                val url = intent.dataString
                if (!url.isNullOrBlank()) {
                    Prefs.updateWelcomed(true)
                    browser.openExternal(url)
                }
            }
            Intent.ACTION_WEB_SEARCH -> {
                val query = intent.getStringExtra(SearchManager.QUERY)
                if (!query.isNullOrBlank()) {
                    Prefs.updateWelcomed(true)
                    Address.destination(query)?.let { browser.openExternal(it) }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Prefs.look.applyNightMode()
        browser.active?.webView?.let { wv ->
            wv.onResume()
            wv.resumeTimers()
        }
        browser.ensureActiveReady()
        browser.askToUnlockIfNeeded()
    }

    override fun onPause() {
        super.onPause()
        browser.rest()
    }

    override fun onStop() {
        super.onStop()
        browser.lockPrivateIfNeeded()
    }

    override fun onDestroy() {
        webMediaPermissions.close()
        pendingPermCallback?.invoke(false)
        pendingPermCallback = null
        fileUploadCallback?.onReceiveValue(null)
        fileUploadCallback = null
        super.onDestroy()
        browser.detachActivity(this)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (browser.fullscreenView != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            }
        }
    }

    private fun promptBiometricUnlock() {
        val bm = BiometricManager.from(this)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        when (bm.canAuthenticate(authenticators)) {
            BiometricManager.BIOMETRIC_SUCCESS -> Unit
            // No screen lock or biometrics at all: there is nothing to unlock with, so don't lock.
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            -> {
                browser.unlockPrivate()
                return
            }
            // Temporarily unavailable or unknown: stay locked rather than open without asking.
            else -> {
                browser.say("Can't unlock private tabs right now")
                return
            }
        }
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    browser.unlockPrivate()
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(tr("Unlock Private Tabs"))
            .setSubtitle(tr("Authenticate to view your private tabs"))
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(info)
    }

    /**
     * Hardware keyboard shortcuts matching Keys.swift (Ctrl or Meta/Command).
     * Handled in dispatchKeyEvent so focused WebView or BasicTextField does not swallow browser chords.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && (event.isCtrlPressed || event.isMetaPressed)) {
            val shift = event.isShiftPressed
            when (event.keyCode) {
                KeyEvent.KEYCODE_T -> {
                    if (shift) browser.reopen() else browser.newTab()
                    return true
                }
                KeyEvent.KEYCODE_N -> {
                    if (shift) { browser.newTab(private = true); return true }
                }
                KeyEvent.KEYCODE_W -> {
                    browser.active?.let { browser.close(it) }
                    return true
                }
                KeyEvent.KEYCODE_L -> {
                    browser.edit()
                    return true
                }
                KeyEvent.KEYCODE_R -> {
                    browser.active?.reload()
                    return true
                }
                KeyEvent.KEYCODE_PERIOD -> {
                    browser.active?.stop()
                    return true
                }
                KeyEvent.KEYCODE_LEFT_BRACKET -> {
                    browser.active?.back()
                    return true
                }
                KeyEvent.KEYCODE_RIGHT_BRACKET -> {
                    browser.active?.forward()
                    return true
                }
                KeyEvent.KEYCODE_F -> {
                    if (!browser.showingTabs && !browser.editing && browser.active?.isBlank == false) {
                        browser.startFind()
                        return true
                    }
                }
                KeyEvent.KEYCODE_BACKSLASH -> {
                    if (shift) {
                        if (!browser.showingTabs) browser.active?.capture(Dusk.frameIsDark)
                        browser.showingTabs = !browser.showingTabs
                        return true
                    }
                }
                KeyEvent.KEYCODE_TAB -> {
                    browser.stepTab(if (shift) -1 else 1)
                    return true
                }
                KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_PLUS -> {
                    browser.active?.let { browser.zoom(it, 1) }
                    return true
                }
                KeyEvent.KEYCODE_MINUS -> {
                    browser.active?.let { browser.zoom(it, -1) }
                    return true
                }
                KeyEvent.KEYCODE_0 -> {
                    browser.active?.let { browser.zoom(it, 0) }
                    return true
                }
                KeyEvent.KEYCODE_D -> {
                    browser.active?.let { tab ->
                        if (shift) {
                            if (browser.canDusk(tab)) browser.setDusk(!tab.dusked, tab)
                        } else {
                            browser.pin(tab)
                        }
                    }
                    return true
                }
                in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> {
                    if (!shift) {
                        browser.selectTabNumber(event.keyCode - KeyEvent.KEYCODE_0)
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        const val ACTION_NEW_TAB = "com.searchbrowser.android.ACTION_NEW_TAB"
        const val ACTION_NEW_PRIVATE_TAB = "com.searchbrowser.android.ACTION_NEW_PRIVATE_TAB"
    }
}
