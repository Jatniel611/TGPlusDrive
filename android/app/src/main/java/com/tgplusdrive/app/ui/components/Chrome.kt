package com.tgplusdrive.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tgplusdrive.app.R
import com.tgplusdrive.app.ui.icons.LucideArrowDownToLine
import com.tgplusdrive.app.ui.icons.LucideHardDrive
import com.tgplusdrive.app.ui.icons.LucideHistory
import com.tgplusdrive.app.ui.icons.LucideSearch
import com.tgplusdrive.app.ui.icons.LucideSettings
import com.tgplusdrive.app.ui.icons.LucideStar
import com.tgplusdrive.app.ui.icons.LucideTrash2
import com.tgplusdrive.app.ui.icons.LucideX
import com.tgplusdrive.app.ui.theme.Gd
import com.tgplusdrive.app.ui.theme.GdBackground
import com.tgplusdrive.app.ui.theme.GdRadii
import com.tgplusdrive.app.ui.theme.GdSpacing
import com.tgplusdrive.app.ui.theme.GdText

/** Degradado de acento del fondo, igual que .gd-app-bg del PC. */
@Composable
fun GdGlowBackground(dark: Boolean) {
    val accent = Gd.accent.accent
    val colors = Gd.colors
    val primary = if (dark) GdBackground.DARK_PRIMARY else GdBackground.LIGHT_PRIMARY
    val secondary = if (dark) GdBackground.DARK_SECONDARY else GdBackground.LIGHT_SECONDARY

    Box(
        Modifier
            .fillMaxSize()
            .background(colors.bg)
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = primary), Color.Transparent),
                        center = Offset(size.width * 0.15f, 0f),
                        radius = size.width * 1.05f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = secondary), Color.Transparent),
                        center = Offset(size.width * 1.05f, size.height * 0.12f),
                        radius = size.width * 0.75f
                    )
                )
            }
    )
}

@Composable
fun GdHeader(
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenTransfers: () -> Unit,
    transfers: Int = 2
) {
    val colors = Gd.colors
    val accent = Gd.accent.accent
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = GdSpacing.page, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Image(
            painter = painterResource(id = R.drawable.logo),
            contentDescription = "TGPlusDrive",
            modifier = Modifier.height(26.dp)
        )

        Row(
            modifier = Modifier
                .weight(1f)
                .height(40.dp)
                .clip(RoundedCornerShape(GdRadii.pill))
                .background(colors.surface)
                .border(1.dp, colors.border, RoundedCornerShape(GdRadii.pill))
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = LucideSearch,
                contentDescription = null,
                tint = colors.subtle,
                modifier = Modifier.size(16.dp)
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(
                        text = "Buscar en tu unidad",
                        color = colors.subtle,
                        fontSize = GdText.count
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(color = colors.text, fontSize = GdText.count),
                    cursorBrush = SolidColor(accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        keyboard?.hide()
                        focus.clearFocus()
                    }),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (query.isNotEmpty()) {
                Icon(
                    imageVector = LucideX,
                    contentDescription = "Borrar búsqueda",
                    tint = colors.subtle,
                    modifier = Modifier
                        .size(16.dp)
                        .clickable { onQueryChange("") }
                )
            }
        }

        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(colors.surface)
                .border(1.dp, colors.border, CircleShape)
                .clickable { onOpenTransfers() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = LucideArrowDownToLine,
                contentDescription = "Transferencias",
                tint = colors.muted,
                modifier = Modifier.size(18.dp)
            )
            if (transfers > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
            }
        }
    }
}

enum class GdTab(val label: String) {
    MyDrive("Mi unidad"),
    Recent("Recientes"),
    Starred("Destacados"),
    Trash("Papelera"),
    Settings("Ajustes")
}

@Composable
fun GdBottomBar(
    current: GdTab,
    onSelect: (GdTab) -> Unit
) {
    val colors = Gd.colors
    val accent = Gd.accent.accent
    val soft = Gd.accent.soft
    val dark = Gd.isDark

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                drawLine(
                    color = colors.border,
                    start = Offset(0f, 0f),
                    end = Offset(size.width, 0f),
                    strokeWidth = 1.5f
                )
            }
            .background(colors.surface)
            .navigationBarsPadding()
            .padding(horizontal = 4.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            GdTab.entries.forEach { tab ->
                val active = current == tab
                val icon = when (tab) {
                    GdTab.MyDrive -> LucideHardDrive
                    GdTab.Recent -> LucideHistory
                    GdTab.Starred -> LucideStar
                    GdTab.Trash -> LucideTrash2
                    GdTab.Settings -> LucideSettings
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(GdRadii.control))
                        .clickable { onSelect(tab) }
                        .padding(vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .height(26.dp)
                            .width(48.dp)
                            .clip(RoundedCornerShape(GdRadii.pill))
                            .background(
                                when {
                                    active && dark -> accent.copy(alpha = 0.22f)
                                    active -> soft.copy(alpha = 0.75f)
                                    else -> Color.Transparent
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = tab.label,
                            tint = if (active) accent else colors.subtle,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Text(
                        text = tab.label,
                        color = if (active) accent else colors.subtle,
                        fontSize = 10.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
