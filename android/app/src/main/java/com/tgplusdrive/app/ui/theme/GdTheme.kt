package com.tgplusdrive.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Paleta de colores de la app (no depende del acento elegido). */
val LocalGdColors = staticCompositionLocalOf { GdLight }
val LocalGdPalette = staticCompositionLocalOf { GdPalettes.first() }
val LocalGdDark = staticCompositionLocalOf { false }

object Gd {
    val colors: GdColors
        @Composable @ReadOnlyComposable get() = LocalGdColors.current

    val accent: GdPalette
        @Composable @ReadOnlyComposable get() = LocalGdPalette.current

    /** Tema oscuro activo (puede ser manual, no solo el del sistema). */
    val isDark: Boolean
        @Composable @ReadOnlyComposable get() = LocalGdDark.current
}

private val GdTypography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = GdType.header, fontWeight = FontWeight.SemiBold),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = GdType.header, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = GdType.body, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = GdType.body),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = GdType.body),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = GdType.small),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = GdType.small, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = GdType.badge),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = GdType.micro)
)

@Composable
fun GdTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    accentId: String = "blue",
    content: @Composable () -> Unit
) {
    val colors = if (darkTheme) GdDark else GdLight
    val palette = gdPalette(accentId)

    val scheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = androidx.compose.ui.graphics.Color.White,
            secondary = palette.accent,
            background = colors.bg,
            onBackground = colors.text,
            surface = colors.surface,
            onSurface = colors.text,
            surfaceVariant = colors.surfaceAlt,
            onSurfaceVariant = colors.muted,
            outline = colors.border,
            error = colors.danger
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = androidx.compose.ui.graphics.Color.White,
            secondary = palette.accent,
            background = colors.bg,
            onBackground = colors.text,
            surface = colors.surface,
            onSurface = colors.text,
            surfaceVariant = colors.surfaceAlt,
            onSurfaceVariant = colors.muted,
            outline = colors.border,
            error = colors.danger
        )
    }

    CompositionLocalProvider(
        LocalGdColors provides colors,
        LocalGdPalette provides palette,
        LocalGdDark provides darkTheme
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = GdTypography,
            content = content
        )
    }
}

/** Tamaños de letra sueltos que no encajan en MaterialTheme (badges, contadores). */
object GdText {
    val micro = GdType.micro
    val badge = GdType.badge
    val small = GdType.small
    val tileName = 13.sp
    val tileMeta = 10.sp
    val count = 13.sp
}
