/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * MainActivity.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.oxycblt.auxio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.oxycblt.auxio.databinding.ActivityMainBinding
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.state.DeferredPlayback
import org.oxycblt.auxio.ui.FontScale
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.ui.VisualScalePrefs
import org.oxycblt.auxio.ui.accent.Accent
import org.oxycblt.auxio.ui.accent.AccentPalette
import org.oxycblt.auxio.ui.accent.AccentThemer
import org.oxycblt.auxio.ui.effectiveFontScale
import org.oxycblt.auxio.util.UpdatePrompt
import org.oxycblt.auxio.util.isNight
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.systemBarInsetsCompat
import org.oxycblt.auxio.webdav.WebDavSyncNotificationManager
import org.oxycblt.auxio.webdav.WebDavSyncState
import timber.log.Timber as L

/**
 * Auxio's single [AppCompatActivity].
 *
 * @author Alexander Capehart (OxygenCobalt)
 *
 * TODO: Add error screens
 * TODO: Custom language support
 * TODO: Use proper material attributes (Not the weird dimen attributes I currently have)
 * TODO: Migrate to material animation system
 * TODO: Unit testing
 * TODO: Fix UID naming
 * TODO: Leverage FlexibleListAdapter more in dialogs (Disable item anims)
 * TODO: Improve multi-threading support in shared objects
 */
@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    private val playbackModel: PlaybackViewModel by viewModels()
    private val musicModel: MusicViewModel by viewModels()
    @Inject lateinit var uiSettings: UISettings
    @Inject lateinit var privacyStore: org.oxycblt.auxio.privacy.PrivacyStore
    @Inject lateinit var webDavSyncNotificationManager: WebDavSyncNotificationManager
    private var systemFontScale = 1.0f
    private var appFontScale = FontScale.DEFAULT
    private var requestedSyncNotificationPermission = false
    private var updateCheckedThisSession = false
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                webDavSyncNotificationManager.repostIfActive()
            }
        }

    override fun attachBaseContext(newBase: Context) {
        // attachBaseContext runs before Hilt injection; read directly from SharedPreferences.
        systemFontScale = newBase.resources.configuration.fontScale
        appFontScale = VisualScalePrefs.readFontScale(newBase)
        val config =
            Configuration(newBase.resources.configuration).apply {
                fontScale = effectiveFontScale(systemFontScale, appFontScale)
            }
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun applyOverrideConfiguration(overrideConfiguration: Configuration?) {
        if (overrideConfiguration != null) {
            overrideConfiguration.fontScale = effectiveFontScale(systemFontScale, appFontScale)
        }
        super.applyOverrideConfiguration(overrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            privacyStore.recentsBlur.collect { enabled ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    setRecentsScreenshotEnabled(!enabled)
                }
                if (!enabled) {
                    applyRecentsPrivacyBlur(false)
                }
            }
        }
        setupTheme()
        // Inflate the views after setting up the theme so that the theme attributes are applied.
        val binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupEdgeToEdge(binding.root)
        observeWebDavSyncCompletion()
        L.d("Activity created")
    }

    private fun observeWebDavSyncCompletion() {
        lifecycleScope.launch {
            // Sync may finish while the app is in the background, so defer reporting until the
            // activity is visible again. This keeps the result visible no matter which page the
            // user is on when the sync completes.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    musicModel.webDavSyncState.collect { state ->
                        if (
                            state is WebDavSyncState.Indexing &&
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                !requestedSyncNotificationPermission &&
                                ContextCompat.checkSelfPermission(
                                    this@MainActivity,
                                    Manifest.permission.POST_NOTIFICATIONS,
                                ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            requestedSyncNotificationPermission = true
                            notificationPermissionLauncher.launch(
                                Manifest.permission.POST_NOTIFICATIONS
                            )
                        }
                    }
                }
                launch {
                    musicModel.webDavSyncCompletion.flow.collect { state ->
                        if (state == null) return@collect
                        val error = state.error
                        if (error != null) {
                            val errMsg = error.localizedMessage ?: error.message ?: ""
                            showToast(getString(R.string.msg_webdav_sync_failed, errMsg))
                        } else {
                            showToast(
                                getString(
                                    R.string.msg_webdav_sync_incremental,
                                    state.totalSongs,
                                    state.updated,
                                    state.unchanged,
                                    state.scanDurationSec,
                                )
                            )
                        }
                        musicModel.webDavSyncCompletion.consume()
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (updateCheckedThisSession) return
        updateCheckedThisSession = true
        // Silent, throttled check for a newer public release. Defer slightly past the first-frame
        // startup window so cold launch never contends with update checks.
        lifecycleScope.launch {
            kotlinx.coroutines.delay(2500L)
            when (val result = UpdatePrompt.check(this@MainActivity, manual = false)) {
                is UpdatePrompt.Result.Available ->
                    if (!isFinishing && !isDestroyed) {
                        UpdatePrompt.showDialog(this@MainActivity, result.info)
                    }
                else -> Unit
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applyRecentsPrivacyBlur(false)

        try {
            startService(
                Intent(this, AuxioService::class.java)
                    .setAction(AuxioService.ACTION_START)
                    .putExtra(AuxioService.INTENT_KEY_START_ID, IntegerTable.START_ID_ACTIVITY)
            )
        } catch (e: IllegalStateException) {
            // Android 8/9 may dispatch onResume while the device is still locked / backgrounded.
            L.w("Skipping AuxioService start in background/locked state: ${e.message}")
        }

        if (!startIntentAction(intent)) {
            // No intent action to do, just restore the previously saved state.
            playbackModel.playDeferred(DeferredPlayback.RestoreState(false))
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyRecentsPrivacyBlur(false)
        } else if (privacyStore.recentsBlur.value && !hasVisibleInAppDialog()) {
            applyRecentsPrivacyBlur(true)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (privacyStore.recentsBlur.value) {
            applyRecentsPrivacyBlur(true)
        }
    }

    override fun onPause() {
        if (privacyStore.recentsBlur.value) {
            applyRecentsPrivacyBlur(true)
        }
        super.onPause()
    }

    private fun hasVisibleInAppDialog(): Boolean {
        fun check(fm: androidx.fragment.app.FragmentManager): Boolean {
            for (f in fm.fragments) {
                if (f is androidx.fragment.app.DialogFragment && f.dialog?.isShowing == true) {
                    return true
                }
                if (f.isAdded && check(f.childFragmentManager)) return true
            }
            return false
        }
        return check(supportFragmentManager)
    }

    private fun applyRecentsPrivacyBlur(blur: Boolean) {
        val target = window?.decorView ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            target.setRenderEffect(
                if (blur) {
                    android.graphics.RenderEffect.createBlurEffect(
                        56f,
                        56f,
                        android.graphics.Shader.TileMode.CLAMP,
                    )
                } else {
                    null
                }
            )
        } else {
            target.alpha = if (blur) 0.06f else 1f
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startIntentAction(intent)
    }

    private fun setupTheme() {
        // Apply the theme configuration.
        AppCompatDelegate.setDefaultNightMode(uiSettings.theme)
        // Apply the color scheme. The black theme requires it's own set of themes since
        // it's not possible to modify the themes at run-time.
        val useBlack = isNight && uiSettings.useBlackTheme
        if (useBlack) {
            L.d("Applying black theme [accent ${uiSettings.accent}]")
            setTheme(uiSettings.accent.blackTheme)
        } else {
            L.d("Applying normal theme [accent ${uiSettings.accent}]")
            setTheme(uiSettings.accent.theme)
        }

        // Apply the 4-layer palette override (for all 4-layer presets and custom 4-layer themes).
        // Dynamic accent leaves the system wallpaper colors intact.
        val layers = AccentThemer.resolveLayers(uiSettings, isNight)
        if (layers != null) {
            val palette = AccentPalette.deriveScheme(layers, dark = isNight, black = useBlack)
            L.d("Applying 4-layer palette [accent=${uiSettings.accent.index} night=$isNight black=$useBlack]")
            val applied = AccentThemer.applyPalette(this, palette)
            if (!applied && uiSettings.accent.isCustom) {
                AccentThemer.apply(this, layers.primary)
            }
        }
    }

    private fun setupEdgeToEdge(contentView: View) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes =
                window.attributes.apply {
                    layoutInDisplayCutoutMode =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                        } else {
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                        }
                }
        }
        // Keep root full-bleed so backgrounds, scrims, and playback sheets span edge-to-edge;
        // child containers consume systemBars + displayCutout left/right insets individually.
        contentView.requestApplyInsets()
    }

    /**
     * Transform an [Intent] given to [MainActivity] into a [DeferredPlayback] that can be used in
     * the playback system.
     *
     * @param intent The (new) [Intent] given to this [MainActivity], or null if there is no intent.
     * @return true If the analogous [DeferredPlayback] to the given [Intent] was started, false
     *   otherwise.
     */
    private fun startIntentAction(intent: Intent?): Boolean {
        if (intent == null) {
            // Nothing to do.
            L.d("No intent to handle")
            return false
        }

        if (intent.getBooleanExtra(KEY_INTENT_USED, false)) {
            // Don't commit the action, but also return that the intent was applied.
            // This is because onStart can run multiple times, and thus we really don't
            // want to return false and override the original delayed action with a
            // RestoreState action.
            L.d("Already used this intent")
            return true
        }
        intent.putExtra(KEY_INTENT_USED, true)

        val action =
            when (intent.action) {
                Intent.ACTION_VIEW -> DeferredPlayback.Open(intent.data ?: return false)
                Auxio.INTENT_KEY_SHORTCUT_SHUFFLE -> DeferredPlayback.ShuffleAll
                else -> {
                    L.w("Unexpected intent ${intent.action}")
                    return false
                }
            }
        L.d("Translated intent to $action")
        playbackModel.playDeferred(action)
        return true
    }

    private companion object {
        const val KEY_INTENT_USED = BuildConfig.APPLICATION_ID + ".key.FILE_INTENT_USED"
    }
}
