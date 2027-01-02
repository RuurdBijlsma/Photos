package dev.ruurd.photos.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme = darkColorScheme(
    primary = Purple80,
    secondary = PurpleGrey80,
    tertiary = Pink80,
)

private val LightColorScheme = lightColorScheme(
    primary = Purple40,
    secondary = PurpleGrey40,
    tertiary = Pink40,
)

@Composable
fun photosColorScheme(
    darkTheme: Boolean,
    dynamicColor: Boolean = true,
): ColorScheme = when {
    dynamicColor -> {
        val context = LocalContext.current
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }

    darkTheme -> DarkColorScheme

    else -> LightColorScheme
}

@Composable
fun RuurdPhotosTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = photosColorScheme(darkTheme = darkTheme, dynamicColor = dynamicColor)

    val semanticColors = if (darkTheme) {
        SemanticColors(
            offline = SemanticOfflineDark,
            syncing = SemanticSyncingDark,
            error = SemanticErrorDark,
        )
    } else {
        SemanticColors(
            offline = SemanticOfflineLight,
            syncing = SemanticSyncingLight,
            error = SemanticErrorLight,
        )
    }

    CompositionLocalProvider(
        LocalSemanticColors provides semanticColors,
        LocalContentColor provides colorScheme.onBackground,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = PhotosShapes,
            content = content,
        )
    }
}
