package app.nectar.desktop.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import app.nectar.desktop.DesktopPrefs
import app.nectar.desktop.ThemeMode
import app.nectar.ui.shared.DarkBrand
import app.nectar.ui.shared.LightBrand

// Windows also tints the window and surfaces; Android takes Material's defaults there.
private val LightWindow = LightBrand.copy(background = Color(0xFFFFF8F3), surface = Color(0xFFFFF8F3))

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
    MaterialTheme(colorScheme = if (isNectarDark()) DarkBrand else LightWindow, content = content)
}
