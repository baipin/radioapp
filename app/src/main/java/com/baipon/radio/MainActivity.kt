
package com.baipon.radio

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.preference.PreferenceManager
import com.baipon.radio.ui.theme.BaipinRadioTheme
import com.baipon.radio.ui.theme.radioAccent
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException

internal data class RadioPlayback(
    val url: String? = null,
    val name: String = "",
    val logo: String = "",
    val state: RadioPlaybackState = RadioPlaybackState.PAUSED
)

@UnstableApi
class MainActivity : AppCompatActivity() {
    private lateinit var library: RadioLibrary
    private lateinit var radioAds: RadioAds
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingStation: Station? = null
    private var startingStation: Station? = null
    private var reconnectJob: Job? = null
    private var connectionTimeout: Job? = null
    private var commandTimeout: Job? = null
    private var retriedConnection = false
    private var crashReportChecked = false
    private var playbackRequest = 0
    private var stationGrid by mutableStateOf(false)
    private var customAccent by mutableStateOf<Int?>(null)
    private var playback by mutableStateOf(RadioPlayback())
    private var migrationView: WebView? = null

    override fun attachBaseContext(newBase: Context) {
        val language = LocaleHelper.getSavedLanguage(newBase)
            ?: LocaleHelper.getCurrentLanguage(newBase).also { LocaleHelper.saveLanguage(newBase, it) }
        super.attachBaseContext(LocaleHelper.setLocale(newBase, language))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        library = RadioLibrary(this)
        radioAds = RadioAds(this)
        readDisplayPreferences()
        setContent {
            var fullScreen by rememberSaveable { mutableStateOf(false) }
            val dark = when (library.theme) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark && !fullScreen
                    isAppearanceLightNavigationBars = !dark && !fullScreen
                }
            }
            BaipinRadioTheme(darkTheme = dark, customAccent = customAccent) {
                AppUpdateCheck(automatic = savedInstanceState == null) { _, _ ->
                    RadioScreen(library, playback, dark, stationGrid, fullScreen, ::selectStation, ::togglePlayback,
                        onFullScreenChange = { fullScreen = it },
                        onSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
                        radioAds = radioAds)
                }
            }
        }
        lifecycleScope.launch {
            library.load()
            if (!library.migrated) migrateWebStorage()
            library.refresh()
        }
        radioAds.updateConsent()
    }

    override fun onStart() {
        super.onStart()
        connectPlayer()
    }

    override fun onResume() {
        super.onResume()
        readDisplayPreferences()
        if (!crashReportChecked) {
            crashReportChecked = true
            lifecycleScope.launch {
                val crashTime = withContext(Dispatchers.IO) { RadioDiagnostics.latestCrashTime(applicationContext) }
                val prefs = getPreferences(MODE_PRIVATE)
                if (crashTime > prefs.getLong("last_crash_prompt", 0L) && !isFinishing) {
                    prefs.edit().putLong("last_crash_prompt", crashTime).apply()
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(R.string.radio_crash_detected)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.radio_diagnostics_review) { _, _ ->
                            startActivity(Intent(this@MainActivity, DiagnosticsActivity::class.java))
                        }.show()
                }
            }
        }
    }

    private fun readDisplayPreferences() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        stationGrid = prefs.getBoolean(STATION_GRID_PREF, false)
        customAccent = prefs.radioAccent()
    }

    private fun connectPlayer() {
        if (controllerFuture != null || isFinishing || isDestroyed) return
        RadioDiagnostics.event("controller_connect_started")
        val future = try {
            val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
            MediaController.Builder(this, token)
                .setListener(object : MediaController.Listener {
                    override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
                        syncPlayback(controller)
                    }
                    override fun onDisconnected(controller: MediaController) {
                        if (this@MainActivity.controller !== controller) return
                        handleControllerLoss("controller_disconnected")
                    }
                }).buildAsync()
        } catch (error: RuntimeException) {
            handleControllerLoss("controller_connect_exception", error)
            return
        }
        controllerFuture = future
        connectionTimeout = lifecycleScope.launch {
            delay(10_000)
            if (controllerFuture === future && controller == null) {
                handleControllerLoss("controller_connect_timeout")
            }
        }
        future.addListener({
            if (isDestroyed || controllerFuture !== future) return@addListener
            connectionTimeout?.cancel()
            connectionTimeout = null
            try {
                val connected = future.get()
                if (!connected.isConnected) {
                    handleControllerLoss("controller_not_connected")
                    return@addListener
                }
                controller = connected
                RadioDiagnostics.event("controller_connected")
                connected.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        syncPlayback(connected)
                    }
                })
                syncPlayback(connected)
                if (canRetryPlayback()) pendingStation?.let(::requestPlayback)
            } catch (error: ExecutionException) {
                handleControllerLoss("controller_connection_failed", error)
            } catch (_: CancellationException) {
                handleControllerLoss("controller_connection_cancelled")
            } catch (error: RuntimeException) {
                handleControllerLoss("controller_setup_failed", error)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun syncPlayback(active: MediaController) {
        if (controller !== active || pendingStation != null || commandTimeout != null) return
        val item = active.currentMediaItem
        if (item == null) {
            if (startingStation == null && playback.state != RadioPlaybackState.UNAVAILABLE) playback = RadioPlayback()
            return
        }
        val metadata = item.mediaMetadata
        if (startingStation?.let { it.url != item.mediaId || it.name != metadata.title?.toString() } == true) return
        val state = radioPlaybackState(active, active.sessionExtras)
        if (state == RadioPlaybackState.PLAYING || state == RadioPlaybackState.UNAVAILABLE) {
            startingStation = null
        }
        playback = RadioPlayback(item.mediaId, metadata.title?.toString().orEmpty(),
            metadata.extras?.getString(PlaybackService.STATION_LOGO).orEmpty(),
            state)
    }

    private fun selectStation(station: Station) {
        RadioDiagnostics.event("station_selected")
        reconnectJob?.cancel()
        invalidatePlaybackCommand()
        retriedConnection = false
        requestPlayback(station)
    }

    private fun requestPlayback(station: Station) {
        val active = controller
        playback = RadioPlayback(station.url, station.name, station.logo, RadioPlaybackState.RECONNECTING)
        if (active == null) {
            pendingStation = station
            connectPlayer()
            return
        }
        pendingStation = null
        startingStation = station
        val request = ++playbackRequest
        if (!active.isConnected) {
            handleControllerLoss("playback_controller_already_disconnected")
            return
        }
        if (!active.isSessionCommandAvailable(PlaybackService.playCommand)) {
            handleControllerLoss("playback_command_not_available")
            return
        }
        RadioDiagnostics.event("playback_command_sent", request)
        val result = try {
            val forceProxy = PreferenceManager.getDefaultSharedPreferences(this).getBoolean("use_media_proxy", false)
            active.sendCustomCommand(PlaybackService.playCommand, Bundle().apply {
                putString("station", station.toJson().toString())
                putBoolean(PlaybackService.FORCE_PROXY, forceProxy)
                putInt(PlaybackService.REQUEST_ID, request)
            })
        } catch (error: RuntimeException) {
            handleControllerLoss("playback_command_exception", error)
            return
        }
        commandTimeout = lifecycleScope.launch {
            delay(8_000)
            if (controller === active && playbackRequest == request) {
                handleControllerLoss("playback_command_timeout")
            }
        }
        result.addListener({
            if (controller !== active || playbackRequest != request || isDestroyed) return@addListener
            commandTimeout?.cancel()
            commandTimeout = null
            val code = try {
                result.get().resultCode
            } catch (_: CancellationException) {
                SessionResult.RESULT_ERROR_SESSION_DISCONNECTED
            } catch (error: ExecutionException) {
                handleControllerLoss("playback_command_future_failed", error)
                return@addListener
            }
            RadioDiagnostics.event("playback_command_result", code)
            if (code == SessionResult.RESULT_ERROR_SESSION_DISCONNECTED || !active.isConnected) {
                handleControllerLoss("playback_command_disconnected")
                return@addListener
            }
            if (code != SessionResult.RESULT_SUCCESS) {
                startingStation = null
                playback = RadioPlayback(station.url, station.name, station.logo, RadioPlaybackState.UNAVAILABLE)
            } else {
                syncPlayback(active)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun handleControllerLoss(event: String, error: Throwable? = null) {
        RadioDiagnostics.event(event, error = error)
        releasePlayerController()
        val interrupted = startingStation ?: pendingStation
        startingStation = null
        if (interrupted != null && !retriedConnection && canRetryPlayback()) {
            retriedConnection = true
            pendingStation = interrupted
            playback = RadioPlayback(interrupted.url, interrupted.name, interrupted.logo,
                RadioPlaybackState.RECONNECTING)
            RadioDiagnostics.event("controller_reconnect_scheduled")
            reconnectJob = lifecycleScope.launch {
                delay(400)
                if (pendingStation != null && canRetryPlayback()) {
                    connectPlayer()
                }
            }
            return
        }
        pendingStation = null
        playback = when {
            interrupted != null -> RadioPlayback(interrupted.url, interrupted.name, interrupted.logo,
                RadioPlaybackState.UNAVAILABLE)
            playback.url != null -> playback.copy(state = RadioPlaybackState.UNAVAILABLE)
            else -> RadioPlayback()
        }
    }

    private fun canRetryPlayback(): Boolean =
        lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !isFinishing && !isDestroyed

    private fun invalidatePlaybackCommand() {
        playbackRequest++
        commandTimeout?.cancel()
        commandTimeout = null
    }

    private fun releasePlayerController() {
        connectionTimeout?.cancel()
        connectionTimeout = null
        invalidatePlaybackCommand()
        val future = controllerFuture
        controllerFuture = null
        controller = null
        try {
            future?.let(MediaController::releaseFuture)
        } catch (error: RuntimeException) {
            RadioDiagnostics.event("controller_release_failed", error = error)
        }
    }

    private fun togglePlayback() {
        val active = controller
        if (active == null && pendingStation != null) {
            reconnectJob?.cancel()
            pendingStation = null
            playback = playback.copy(state = RadioPlaybackState.PAUSED)
            return
        }
        val selected = playback.url ?: return
        if (playback.state.canPause && active != null) {
            invalidatePlaybackCommand()
            startingStation = null
            playback = playback.copy(state = RadioPlaybackState.PAUSED)
            active.pause()
        } else if (playback.state == RadioPlaybackState.UNAVAILABLE || active?.currentMediaItem == null) {
            selectStation(library.stations.firstOrNull { it.url == selected }
                ?: Station(playback.name, selected, logo = playback.logo))
        } else {
            if (active.playbackState == Player.STATE_IDLE) active.prepare()
            active.play()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun migrateWebStorage() {
        val address = "${RADIO_HOME}android-native-storage-migration"
        val view = runCatching { WebView(this) }.getOrNull() ?: return
        migrationView = view
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val html = if (request.isForMainFrame) "<!doctype html><title></title>" else ""
                return WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url != address || migrationView !== view) return
                view.evaluateJavascript("""
                    (() => {
                        const read = key => {
                            try { return JSON.parse(localStorage.getItem('bp_radios_' + key) || '[]'); }
                            catch { return []; }
                        };
                        return {custom: read('custom'), favorites: read('favs'), deleted: read('deleted'),
                            order: read('sort_order'), theme: localStorage.getItem('bp_theme_mode') || ''};
                    })()
                """.trimIndent()) { value ->
                    if (migrationView !== view) return@evaluateJavascript
                    runCatching { JSONObject(value) }.getOrNull()?.let(library::migrate)
                    releaseMigration()
                }
            }
        }
        view.loadUrl(address)
    }

    private fun releaseMigration() {
        migrationView?.destroy()
        migrationView = null
    }

    override fun onDestroy() {
        reconnectJob?.cancel()
        radioAds.dispose()
        releaseMigration()
        releasePlayerController()
        super.onDestroy()
    }

    override fun onStop() {
        reconnectJob?.cancel()
        if (pendingStation != null) {
            RadioDiagnostics.event("pending_playback_cancelled_on_stop")
            pendingStation = null
            playback = playback.copy(state = RadioPlaybackState.PAUSED)
        }
        super.onStop()
    }
}
