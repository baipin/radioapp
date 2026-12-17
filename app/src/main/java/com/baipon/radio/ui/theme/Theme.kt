
package com.baipon.radio.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors

private val DarkColorScheme = darkColorScheme(
    primary = Purple80,
    secondary = PurpleGrey80,
    tertiary = Pink80
)

private val LightColorScheme = lightColorScheme(
    primary = Purple40,
    secondary = PurpleGrey40,
    tertiary = Pink40
)

@Composable
fun BaipinRadioTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    customAccent: Int? = null,
    typography: androidx.compose.material3.Typography = Typography,
    content: @Composable () -> Unit
) {
    val colorScheme = remember(darkTheme, customAccent) {
        val base = if (darkTheme) DarkColorScheme else LightColorScheme
        customAccent?.let { withAccent(base, it, darkTheme) } ?: base
    }

    MaterialTheme(colorScheme = colorScheme, typography = typography, content = content)
}

private fun withAccent(base: ColorScheme, seed: Int, dark: Boolean): ColorScheme {
    val primary = MaterialColors.getColorRoles(seed, !dark)
    val mutedSeed = ColorUtils.blendARGB(seed, android.graphics.Color.GRAY, 0.65f)
    val secondary = MaterialColors.getColorRoles(mutedSeed, !dark)
    val tertiarySeed = MaterialColors.harmonize(base.tertiary.toArgb(), seed)
    val tertiary = MaterialColors.getColorRoles(tertiarySeed, !dark)
    val tint = Color(seed)
    return base.copy(
        primary = Color(primary.accent),
        onPrimary = Color(primary.onAccent),
        primaryContainer = Color(primary.accentContainer),
        onPrimaryContainer = Color(primary.onAccentContainer),
        inversePrimary = Color(MaterialColors.getColorRoles(seed, dark).accent),
        secondary = Color(secondary.accent),
        onSecondary = Color(secondary.onAccent),
        secondaryContainer = Color(secondary.accentContainer),
        onSecondaryContainer = Color(secondary.onAccentContainer),
        tertiary = Color(tertiary.accent),
        onTertiary = Color(tertiary.onAccent),
        tertiaryContainer = Color(tertiary.accentContainer),
        onTertiaryContainer = Color(tertiary.onAccentContainer),
        surfaceTint = Color(primary.accent),
        surfaceContainerLow = lerp(base.surfaceContainerLow, tint, 0.04f),
        surfaceContainer = lerp(base.surfaceContainer, tint, 0.06f),
        surfaceContainerHigh = lerp(base.surfaceContainerHigh, tint, 0.08f)
    )
}
