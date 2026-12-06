package com.example.universalnovelreader.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val WhiteColorScheme = lightColorScheme(
    primary = primaryLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD4ECFA),
    onPrimaryContainer = Color(0xFF003549),
    secondary = secondaryLight,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE3EEF5),
    onSecondaryContainer = Color(0xFF283D4A),
    tertiary = tertiaryLight,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF3DCF8),
    onTertiaryContainer = Color(0xFF431E54),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF1C1E21),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1C1E21),
    surfaceVariant = Color(0xFFF0F3F6),
    onSurfaceVariant = Color(0xFF4A5359),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7F9FB),
    surfaceContainer = Color(0xFFF1F4F7),
    surfaceContainerHigh = Color(0xFFEBEFF3),
    surfaceContainerHighest = Color(0xFFE4E9EE),
    outline = Color(0xFF737B82),
    outlineVariant = Color(0xFFD5DCE2)
)

private val SepiaColorScheme = lightColorScheme(
    primary = Color(0xFF7A5536),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEADBC8),
    onPrimaryContainer = Color(0xFF3E2612),
    secondary = Color(0xFF6B5B4B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE9E2D2),
    onSecondaryContainer = Color(0xFF3B3025),
    tertiary = Color(0xFF7B4C62),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF2DCE6),
    onTertiaryContainer = Color(0xFF472033),
    background = Color(0xFFF7F6F2),
    onBackground = Color(0xFF2C2A29),
    surface = Color(0xFFF7F6F2),
    onSurface = Color(0xFF2C2A29),
    surfaceVariant = Color(0xFFECE8DC),
    onSurfaceVariant = Color(0xFF5A534A),
    surfaceContainerLowest = Color(0xFFFAF9F5),
    surfaceContainerLow = Color(0xFFF3F1E9),
    surfaceContainer = Color(0xFFEEECE2),
    surfaceContainerHigh = Color(0xFFE8E4D8),
    surfaceContainerHighest = Color(0xFFE2DDD0),
    outline = Color(0xFF847A6C),
    outlineVariant = Color(0xFFD7D0C0)
)

private val DarkColorScheme = darkColorScheme(
    primary = primaryDark,
    onPrimary = Color(0xFF003549),
    primaryContainer = primaryContainerDark,
    onPrimaryContainer = Color(0xFFD4ECFA),
    secondary = secondaryDark,
    onSecondary = Color(0xFF1E333F),
    secondaryContainer = Color(0xFF334754),
    onSecondaryContainer = Color(0xFFD5E6F2),
    tertiary = tertiaryDark,
    onTertiary = Color(0xFF441F55),
    tertiaryContainer = Color(0xFF5B356C),
    onTertiaryContainer = Color(0xFFF6DCFF),
    background = Color(0xFF232323),
    onBackground = Color(0xFFDDDDDD),
    surface = Color(0xFF232323),
    onSurface = Color(0xFFDDDDDD),
    surfaceVariant = Color(0xFF303030),
    onSurfaceVariant = Color(0xFFB5B5B5),
    surfaceContainerLowest = Color(0xFF1C1C1C),
    surfaceContainerLow = Color(0xFF272727),
    surfaceContainer = Color(0xFF2C2C2C),
    surfaceContainerHigh = Color(0xFF323232),
    surfaceContainerHighest = Color(0xFF3A3A3A),
    outline = Color(0xFF8C8C8C),
    outlineVariant = Color(0xFF424242)
)

private val BlackColorScheme = darkColorScheme(
    primary = primaryDark,
    onPrimary = Color(0xFF003549),
    primaryContainer = Color(0xFF00455E),
    onPrimaryContainer = Color(0xFFD4ECFA),
    secondary = secondaryDark,
    onSecondary = Color(0xFF1A2D38),
    secondaryContainer = Color(0xFF22303A),
    onSecondaryContainer = Color(0xFFD5E6F2),
    tertiary = tertiaryDark,
    onTertiary = Color(0xFF441F55),
    tertiaryContainer = Color(0xFF492958),
    onTertiaryContainer = Color(0xFFF6DCFF),
    background = Color(0xFF000000),
    onBackground = Color(0xFFCCCCCC),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFCCCCCC),
    surfaceVariant = Color(0xFF161616),
    onSurfaceVariant = Color(0xFF9E9E9E),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0B0B0B),
    surfaceContainer = Color(0xFF121212),
    surfaceContainerHigh = Color(0xFF1A1A1A),
    surfaceContainerHighest = Color(0xFF222222),
    outline = Color(0xFF707070),
    outlineVariant = Color(0xFF2A2A2A)
)

private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

@Composable
fun UniversalNovelReaderTheme(
    appThemeKey: String? = null,
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val isDarkAppearance = when (appThemeKey) {
        "dark", "black" -> true
        "white", "sepia" -> false
        else -> darkTheme
    }

    val colorScheme = when (appThemeKey) {
        "white" -> WhiteColorScheme
        "sepia" -> SepiaColorScheme
        "dark" -> DarkColorScheme
        "black" -> BlackColorScheme
        else -> when {
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                val context = LocalContext.current
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            darkTheme -> DarkColorScheme
            else -> WhiteColorScheme
        }
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !isDarkAppearance
            insetsController.isAppearanceLightNavigationBars = !isDarkAppearance
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
