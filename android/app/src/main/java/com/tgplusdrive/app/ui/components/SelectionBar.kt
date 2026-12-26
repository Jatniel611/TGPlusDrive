package com.tgplusdrive.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tgplusdrive.app.ui.icons.LucideDownload
import com.tgplusdrive.app.ui.icons.LucideFolderOpen
import com.tgplusdrive.app.ui.icons.LucidePencil
import com.tgplusdrive.app.ui.icons.LucideStar
import com.tgplusdrive.app.ui.icons.LucideTrash2
import com.tgplusdrive.app.ui.icons.LucideX
import com.tgplusdrive.app.ui.theme.Gd
import com.tgplusdrive.app.ui.theme.GdRadii
import com.tgplusdrive.app.ui.theme.GdText

/**
 * Barra flotante de selección. El fondo es OPACO (surface), igual que se
 * corrigió en el PC en la 1.0.1: con alfa se transparentaba el contenido de
 * detrás y costaba leerla.
 */
@Composable
fun SelectionBar(
    count: Int,
    allStarred: Boolean,
    single: Boolean,
    trashed: Boolean,
    onDownload: () -> Unit,
    onStar: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit,
    onClose: () -> Unit
) {
    val colors = Gd.colors
    val accent = Gd.accent.accent
    val shape = RoundedCornerShape(GdRadii.pill)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .shadow(elevation = 16.dp, shape = shape, clip = false)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.border, shape)
            .horizontalScroll(rememberScrollState())
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = "$count seleccionado" + if (count > 1) "s" else "",
            color = accent,
            fontSize = GdText.count,
            fontWeight = FontWeight.Medium
        )

        Row(
            modifier = Modifier.padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (!trashed) {
                IconAction(LucideDownload, "Descargar", colors.muted, onDownload)
                IconAction(
                    LucideStar,
                    if (allStarred) "Quitar de destacados" else "Destacar",
                    if (allStarred) colors.warning else colors.muted,
                    onStar
                )
                if (single) {
                    IconAction(LucidePencil, "Renombrar", colors.muted, onRename)
                }
                IconAction(LucideFolderOpen, "Mover a…", colors.muted, onMove)
                IconAction(LucideTrash2, "Mover a papelera", colors.danger, onTrash)
            } else {
                IconAction(LucideDownload, "Restaurar", colors.muted, onRestore)
                IconAction(LucideTrash2, "Borrar definitivamente", colors.danger, onDeleteForever)
            }
            IconAction(LucideX, "Cerrar selección", colors.muted, onClose)
        }
    }
}

@Composable
fun IconAction(
    icon: ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
    }
}
