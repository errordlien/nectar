package app.nectar.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.prefs.AppPrefs
import app.nectar.prefs.ThemeMode
import app.nectar.ui.shared.DarkBrand
import app.nectar.ui.shared.LightBrand

@Composable
fun NectarTheme(content: @Composable () -> Unit) {
    val prefs by AppPrefs.get(LocalContext.current).state.collectAsStateWithLifecycle()
    val dark = when (prefs.theme) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        dark -> DarkBrand
        else -> LightBrand
    }
    MaterialTheme(colorScheme = colors, content = content)
}
