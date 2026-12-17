
package com.baipon.radio

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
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
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.preference.PreferenceManager
import com.baipon.radio.ui.theme.BaipinRadioTheme
import com.baipon.radio.ui.theme.radioAccent
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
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
    private var stationGrid by mutableStateOf(false)
    private var customAccent by mutableStateOf<Int?>(null)
    private var playback by mutableStateOf(RadioPlayback())
    private var migrationView: WebView? = null
    private val updateJsonUrl = "${RADIO_HOME}android.json"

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
                RadioScreen(library, playback, dark, stationGrid, fullScreen, ::selectStation, ::togglePlayback,
                    onFullScreenChange = { fullScreen = it },
                    onSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
                    onCheckUpdate = { checkUpdate(isManual = true) },
                    radioAds = radioAds)
            }
        }
        lifecycleScope.launch {
            library.load()
            if (!library.migrated) migrateWebStorage()
            library.refresh()
        }
        if (savedInstanceState == null) checkUpdate(isManual = false)
        radioAds.updateConsent()
    }

    override fun onStart() {
        super.onStart()
        connectPlayer()
    }

    override fun onResume() {
        super.onResume()
        readDisplayPreferences()
    }

    private fun readDisplayPreferences() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        stationGrid = prefs.getBoolean(STATION_GRID_PREF, false)
        customAccent = prefs.radioAccent()
    }

    private fun connectPlayer() {
        if (controllerFuture != null) return
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token)
            .setListener(object : MediaController.Listener {
                override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
                    syncPlayback(controller)
                }
                override fun onDisconnected(controller: MediaController) {
                    if (this@MainActivity.controller !== controller) return
                    this@MainActivity.controller = null
                    controllerFuture = null
                    playback = RadioPlayback()
                }
            }).buildAsync()
        controllerFuture = future
        future.addListener({
            if (isDestroyed || controllerFuture !== future) return@addListener
            try {
                val connected = future.get()
                controller = connected
                connected.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        syncPlayback(connected)
                    }
                })
                syncPlayback(connected)
                pendingStation?.let(::selectStation)
            } catch (_: ExecutionException) {
                controllerFuture = null
                pendingStation = null
                playback = playback.copy(state = RadioPlaybackState.UNAVAILABLE)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun syncPlayback(active: MediaController) {
        val item = active.currentMediaItem
        if (item == null) {
            if (pendingStation == null) playback = RadioPlayback()
            return
        }
        playback = RadioPlayback(item.mediaId, active.mediaMetadata.title?.toString().orEmpty(),
            active.mediaMetadata.artworkUri?.toString().orEmpty(),
            radioPlaybackState(active, active.sessionExtras))
    }

    private fun selectStation(station: Station) {
        val active = controller
        if (active == null) {
            pendingStation = station
            playback = RadioPlayback(station.url, station.name, station.logo, RadioPlaybackState.RECONNECTING)
            connectPlayer()
            return
        }
        pendingStation = null
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("asked_notifications", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked_notifications", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        active.sendCustomCommand(PlaybackService.playCommand, Bundle().apply {
            putString("station", station.toJson().toString())
        })
    }

    private fun togglePlayback() {
        val active = controller
        if (active == null && pendingStation != null) {
            pendingStation = null
            playback = playback.copy(state = RadioPlaybackState.PAUSED)
            return
        }
        val selected = playback.url ?: return
        if (playback.state.canPause && active != null) {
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("check_update", false)) checkUpdate(isManual = true)
    }

    override fun onDestroy() {
        radioAds.dispose()
        releaseMigration()
        controllerFuture?.let(MediaController::releaseFuture)
        controllerFuture = null
        controller = null
        super.onDestroy()
    }

    private fun checkUpdate(isManual: Boolean) {
        if (isManual) Toast.makeText(this, getString(R.string.checking_update), Toast.LENGTH_SHORT).show()

        val currentCode = try {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pInfo.longVersionCode else @Suppress("DEPRECATION") pInfo.versionCode.toLong()
        } catch (_: Exception) { 1L }

        Thread {
            try {
                val connection = URL(updateJsonUrl).openConnection() as HttpURLConnection
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                val data = try { connection.inputStream.bufferedReader().use { it.readText() } } finally { connection.disconnect() }
                val json = JSONObject(data)
                val serverCode = json.getLong("versionCode")
                val serverName = json.getString("versionName")

                val downloadUrl = json.getString("downloadUrl")

                val updateLog = getUpdateLogByLanguage(json)

                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    if (serverCode > currentCode) {
                        showUpdateDialog(serverName, updateLog, downloadUrl)
                    } else if (isManual) {
                        Toast.makeText(this, getString(R.string.already_latest), Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                if (isManual) runOnUiThread {
                    Toast.makeText(this, getString(R.string.update_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun getUpdateLogByLanguage(jsonObject: JSONObject): String {
        return try {
            if (jsonObject.has("updateLog")) {
                val updateLogObj = jsonObject.getJSONObject("updateLog")

                val currentLang = LocaleHelper.getCurrentLanguage(this)

                val logText = when (currentLang) {
                    "zh-CN" -> updateLogObj.optString("zh-CN", "")
                    "zh-TW" -> updateLogObj.optString("zh-TW", "")
                    "zh-HK" -> updateLogObj.optString("zh-HK", "")
                    "en" -> updateLogObj.optString("en", "")
                    else -> updateLogObj.optString("en", "")
                }

                if (logText.isEmpty()) {
                    val fallback = updateLogObj.optString("en", "")
                    if (fallback.isNotEmpty()) fallback else updateLogObj.optString("zh-CN", getString(R.string.new_version_found))
                } else {
                    logText
                }
            } else {
                jsonObject.getString("updateLog")
            }
        } catch (e: Exception) {
            e.printStackTrace()
            jsonObject.optString("updateLog", getString(R.string.new_version_found))
        }
    }

    private fun showUpdateDialog(newName: String, log: String, url: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.new_version_found) + ": $newName")
            .setMessage(log)
            .setPositiveButton(getString(R.string.download_now)) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
                } catch (_: Exception) {
                    Toast.makeText(this, getString(R.string.cannot_open_link), Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(getString(R.string.later), null)
            .show()
    }

}
