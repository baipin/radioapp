
package com.baipon.radio.ui.theme

import android.content.SharedPreferences
import java.util.Locale

internal const val CUSTOM_PALETTE_PREF = "radio_custom_palette"
internal const val ACCENT_COLOR_PREF = "radio_accent_color"
internal val DEFAULT_ACCENT = 0xFF6650A4.toInt()

internal fun SharedPreferences.radioAccent(): Int? =
    if (getBoolean(CUSTOM_PALETTE_PREF, false)) getInt(ACCENT_COLOR_PREF, DEFAULT_ACCENT) else null

internal fun parseAccentColor(value: String): Int? {
    val hex = value.trim().removePrefix("#")
    if (hex.length != 6 || hex.any { it !in '0'..'9' && it !in 'A'..'F' && it !in 'a'..'f' }) return null
    return hex.toInt(16) or 0xFF000000.toInt()
}

internal fun formatAccentColor(color: Int): String =
    String.format(Locale.ROOT, "#%06X", color and 0xFFFFFF)
