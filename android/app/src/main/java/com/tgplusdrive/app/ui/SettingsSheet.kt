package com.tgplusdrive.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tgplusdrive.app.ui.icons.LucideCheck
import com.tgplusdrive.app.ui.icons.LucideCloudUpload
import com.tgplusdrive.app.ui.icons.LucideMoon
import com.tgplusdrive.app.ui.icons.LucideSun
import com.tgplusdrive.app.ui.theme.Gd
import com.tgplusdrive.app.ui.theme.GdPalettes
import com.tgplusdrive.app.ui.theme.GdRadii
import com.tgplusdrive.app.ui.theme.GdSpacing
import com.tgplusdrive.app.ui.theme.GdText

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet(
    dark: Boolean,
    accentId: String,
    onDarkChange: (Boolean) -> Unit,
    onAccentChange: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = Gd.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.bg
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = GdSpacing.page)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Ajustes",
                color = colors.text,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold
            )

            SectionLabel("Tema")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeChoice("Claro", LucideSun, !dark, colors.surface, colors.text) { onDarkChange(false) }
                ThemeChoice("Oscuro", LucideMoon, dark, colors.surface, colors.text) { onDarkChange(true) }
            }

            SectionLabel("Color de acento")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GdPalettes.forEach { palette ->
                    PaletteSwatch(
                        color = palette.accent,
                        label = palette.label,
                        selected = palette.id == accentId,
                        onClick = { onAccentChange(palette.id) }
                    )
                }
            }

            Spacer(Modifier.height(2.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(GdRadii.control))
                    .background(colors.surface)
                    .border(1.dp, colors.border, RoundedCornerShape(GdRadii.control))
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = LucideCloudUpload,
                    contentDescription = null,
                    tint = Gd.accent.accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Los mismos colores de la versión de PC: las dos apps leen shared/design-tokens.json.",
                    color = colors.muted,
                    fontSize = GdText.small,
                    lineHeight = 16.sp
                )
            }

            Text(
                text = "TGPlusDrive para Android · vista previa 0.1.0",
                color = colors.subtle,
                fontSize = 11.sp
            )
            Text(
                text = "GPL-3.0-or-later · Hecho con ♥ por Jatniel",
                color = colors.subtle,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = Gd.colors.subtle,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold
    )
}

@Composable
private fun ThemeChoice(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    surface: Color,
    textColor: Color,
    onClick: () -> Unit
) {
    val accent = Gd.accent.accent
    val colors = Gd.colors
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(GdRadii.control))
            .background(if (selected) accent.copy(alpha = 0.12f) else surface)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) accent else colors.border,
                shape = RoundedCornerShape(GdRadii.control)
            )
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) accent else colors.muted,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            color = if (selected) accent else textColor,
            fontSize = GdText.count,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
        )
    }
}

@Composable
private fun PaletteSwatch(
    color: Color,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = Gd.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(color)
                .border(
                    width = if (selected) 2.dp else 0.dp,
                    color = if (selected) colors.text.copy(alpha = 0.55f) else Color.Transparent,
                    shape = CircleShape
                )
                .clickable { onClick() },
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Icon(
                    imageVector = LucideCheck,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Text(
            text = label,
            color = if (selected) colors.text else colors.subtle,
            fontSize = 9.sp
        )
    }
}
