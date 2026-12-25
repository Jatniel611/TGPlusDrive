package com.tgplusdrive.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ARCHIVO GENERADO. No editar a mano.
// Fuente: shared/design-tokens.json  ·  Regenerar: npm.cmd run android:tokens
// Estos valores son los mismos que usa el PC para que la apariencia coincida.

data class GdPalette(
    val id: String,
    val label: String,
    val accent: Color,
    val soft: Color,
    val dark: Color
)

val GdPalettes: List<GdPalette> = listOf(
    GdPalette(
        id = "blue",
        label = "Azul",
        accent = Color(0xFF1A73E8),
        soft = Color(0xFFC2E7FF),
        dark = Color(0xFF001D35)
    ),
    GdPalette(
        id = "cyan",
        label = "Celeste",
        accent = Color(0xFF0891B2),
        soft = Color(0xFFBAE6FD),
        dark = Color(0xFF082F49)
    ),
    GdPalette(
        id = "green",
        label = "Verde",
        accent = Color(0xFF059669),
        soft = Color(0xFFA7F3D0),
        dark = Color(0xFF022C22)
    ),
    GdPalette(
        id = "lime",
        label = "Lima",
        accent = Color(0xFF65A30D),
        soft = Color(0xFFD9F99D),
        dark = Color(0xFF1A2E05)
    ),
    GdPalette(
        id = "amber",
        label = "Ámbar",
        accent = Color(0xFFD97706),
        soft = Color(0xFFFDE68A),
        dark = Color(0xFF451A03)
    ),
    GdPalette(
        id = "orange",
        label = "Naranja",
        accent = Color(0xFFEA580C),
        soft = Color(0xFFFED7AA),
        dark = Color(0xFF431407)
    ),
    GdPalette(
        id = "red",
        label = "Rojo",
        accent = Color(0xFFDC2626),
        soft = Color(0xFFFECACA),
        dark = Color(0xFF450A0A)
    ),
    GdPalette(
        id = "pink",
        label = "Rosado",
        accent = Color(0xFFDB2777),
        soft = Color(0xFFFBCFE8),
        dark = Color(0xFF500724)
    ),
    GdPalette(
        id = "purple",
        label = "Morado",
        accent = Color(0xFF7C3AED),
        soft = Color(0xFFE9D5FF),
        dark = Color(0xFF2E1065)
    ),
    GdPalette(
        id = "black",
        label = "Negro",
        accent = Color(0xFF3F3F46),
        soft = Color(0xFFE4E4E7),
        dark = Color(0xFF18181B)
    )
)

fun gdPalette(id: String): GdPalette = GdPalettes.firstOrNull { it.id == id } ?: GdPalettes.first()

data class GdColors(
    val bg: Color,
    val surface: Color,
    val surfaceAlt: Color,
    val hover: Color,
    val text: Color,
    val muted: Color,
    val subtle: Color,
    val border: Color,
    val borderStrong: Color,
    val danger: Color,
    val warning: Color,
    val success: Color,
    val scrim: Color
)

val GdLight = GdColors(
    bg = Color(0xFFF8FAFD),
    surface = Color(0xFFFFFFFF),
    surfaceAlt = Color(0xFFF1F3F4),
    hover = Color(0xFFF1F3F4),
    text = Color(0xFF1F1F1F),
    muted = Color(0xFF444746),
    subtle = Color(0xFF5F6368),
    border = Color(0xFFE2E8F0),
    borderStrong = Color(0xFFCBD5E1),
    danger = Color(0xFFDC2626),
    warning = Color(0xFFF59E0B),
    success = Color(0xFF059669),
    scrim = Color(0xFF0B1220)
)

val GdDark = GdColors(
    bg = Color(0xFF12141A),
    surface = Color(0xFF20242B),
    surfaceAlt = Color(0xFF191C22),
    hover = Color(0xFF1B1F27),
    text = Color(0xFFF1F5F9),
    muted = Color(0xFF94A3B8),
    subtle = Color(0xFF64748B),
    border = Color(0xFF2A2F38),
    borderStrong = Color(0xFF3A4150),
    danger = Color(0xFFEF4444),
    warning = Color(0xFFFBBF24),
    success = Color(0xFF34D399),
    scrim = Color(0xFF000000)
)

object GdRadii {
    val card = 16.dp
    val thumb = 12.dp
    val control = 12.dp
    val pill = 999.dp
}

object GdSpacing {
    val cardPadding = 12.dp
    val gutter = 6.dp
    val page = 12.dp
    val thumbHeight = 96.dp
    val iconSize = 56.dp
    val sidebar = 240.dp
    val minTile = 140.dp
    val minTileWide = 176.dp
}

object GdType {
    val micro = 9.sp
    val badge = 11.sp
    val small = 12.sp
    val body = 14.sp
    val title = 16.sp
    val header = 20.sp
}

/** Opacidad del degradado de acento del fondo, igual que .gd-app-bg. */
object GdBackground {
    const val LIGHT_PRIMARY = 0.07f
    const val LIGHT_SECONDARY = 0.05f
    const val DARK_PRIMARY = 0.18f
    const val DARK_SECONDARY = 0.11f
}
