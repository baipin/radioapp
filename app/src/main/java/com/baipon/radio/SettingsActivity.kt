package com.baipon.radio

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.webkit.CookieManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.preference.PreferenceManager
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import com.baipon.radio.ui.theme.BaipinRadioTheme
import kotlin.coroutines.resume

internal const val STATION_GRID_PREF = "station_grid"

class SettingsActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        val language = LocaleHelper.getSavedLanguage(newBase) ?: LocaleHelper.getCurrentLanguage(newBase)
        super.attachBaseContext(LocaleHelper.setLocale(newBase, language))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val theme = RadioLibrary(this).theme
        val version = installedPackageInfo().versionName.orEmpty()
        setContent {
            val dark = when (theme) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            SettingsScreen(prefs, dark, version, onBack = ::finish, onLanguage = ::changeLanguage,
                onDiagnostics = { startActivity(Intent(this, DiagnosticsActivity::class.java)) })
        }
    }

    private fun changeLanguage(language: String) {
        if (language == LocaleHelper.getCurrentLanguage(this)) return
        LocaleHelper.saveLanguage(this, language)
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }
}

internal suspend fun Context.radioCacheSize(): String = withContext(Dispatchers.IO) {
    val bytes = listOfNotNull(cacheDir, externalCacheDir).sumOf { directory ->
        directory.walkTopDown().filter(File::isFile).sumOf(File::length)
    }
    Formatter.formatFileSize(this@radioCacheSize, bytes)
}

internal suspend fun Context.clearRadioCache(): Boolean {
    // Preserve WebView local storage until legacy favorites and stations have been migrated.
    val cookies = CookieManager.getInstance()
    suspendCancellableCoroutine<Unit> { waiter ->
        cookies.removeAllCookies { if (waiter.isActive) waiter.resume(Unit) }
    }
    return withContext(Dispatchers.IO) {
        cookies.flush()
        listOfNotNull(cacheDir, externalCacheDir)
            .flatMap { it.listFiles().orEmpty().asList() }
            .map { it.deleteRecursively() }
            .all { it }
    }
}
