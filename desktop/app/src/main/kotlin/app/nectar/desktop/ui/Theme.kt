package app.nectar.desktop.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import app.nectar.desktop.DesktopPrefs
import app.nectar.desktop.ThemeMode

// Same honey-amber brand colours as the Android app's fallback scheme.
private val LightBrand = lightColorScheme(
    primary = Color(0xFF8A5100),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDCBE),
    onPrimaryContainer = Color(0xFF2C1600),
    secondary = Color(0xFF725A42),
    secondaryContainer = Color(0xFFFFDCBE),
    onSecondaryContainer = Color(0xFF291806),
    tertiary = Color(0xFF58633A),
    background = Color(0xFFFFF8F3),
    surface = Color(0xFFFFF8F3),
)
private val DarkBrand = darkColorScheme(
    primary = Color(0xFFFFB870),
    onPrimary = Color(0xFF4A2800),
    primaryContainer = Color(0xFF693C00),
    onPrimaryContainer = Color(0xFFFFDCBE),
    secondary = Color(0xFFE1C1A4),
    secondaryContainer = Color(0xFF59422C),
    onSecondaryContainer = Color(0xFFFFDCBE),
    tertiary = Color(0xFFC0CC9A),
)

/** Follows the Windows light/dark app mode, unless the person picked one. */
@Composable
fun isNectarDark(): Boolean {
    val settings by DesktopPrefs.general.collectAsState()
    return when (settings.theme) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
}

@Composable
fun NectarTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isNectarDark()) DarkBrand else LightBrand, content = content)
}
