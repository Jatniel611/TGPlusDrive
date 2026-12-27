package com.tgplusdrive.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tgplusdrive.app.BuildConfig
import com.tgplusdrive.app.ui.icons.LucideCheckCircle2
import com.tgplusdrive.app.ui.icons.LucidePackageOpen
import com.tgplusdrive.app.ui.icons.LucideRefreshCw
import com.tgplusdrive.app.ui.theme.Gd
import com.tgplusdrive.app.ui.theme.GdRadii
import com.tgplusdrive.app.update.UpdateInfo
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Equivalente al modal "Buscar actualizaciones" del PC. */
@Composable
fun UpdateDialog(
    info: UpdateInfo?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onRecheck: () -> Unit,
    onDownload: () -> Unit,
    onOpenRelease: () -> Unit
) {
    val colors = Gd.colors
    val accent = Gd.accent.accent
    val hasUpdate = info?.hasUpdate == true
    val okGreen = Color(0xFF059669)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(colors.surface)
                .border(1.dp, colors.border, RoundedCornerShape(20.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(if (hasUpdate) accent.copy(alpha = 0.14f) else okGreen.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (hasUpdate) LucidePackageOpen else LucideCheckCircle2,
                        contentDescription = null,
                        tint = if (hasUpdate) accent else okGreen,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Text(
                    text = "Buscar actualizaciones",
                    color = colors.text,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            when {
                busy -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = accent,
                        strokeWidth = 2.dp
                    )
                    Text(
                        text = "Comprobando en GitHub…",
                        color = colors.muted,
                        fontSize = 13.sp
                    )
                }

                info?.error != null -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(GdRadii.control))
                        .background(Color(0xFFD97706).copy(alpha = 0.12f))
                        .border(1.dp, Color(0xFFD97706).copy(alpha = 0.28f), RoundedCornerShape(GdRadii.control))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = "No se pudo comprobar: ${info.error}",
                        color = Color(0xFFB45309),
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }

                hasUpdate -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Hay una versión nueva disponible: v${info?.latest} (tienes v${info?.current}).",
                        color = colors.text,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )
                    formatPublished(info?.publishedAt)?.let { date ->
                        Text(
                            text = "Publicada el $date",
                            color = colors.subtle,
                            fontSize = 11.sp
                        )
                    }
                    info?.notes?.let { notes ->
                        Text(
                            text = notes,
                            color = colors.muted,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 160.dp)
                                .clip(RoundedCornerShape(GdRadii.control))
                                .background(colors.bg)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }

                else -> Text(
                    text = "Ya tienes la última versión (v${info?.current ?: BuildConfig.VERSION_NAME}).",
                    color = colors.muted,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(GdRadii.control))
                        .clickable(enabled = !busy) { onRecheck() }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = LucideRefreshCw,
                        contentDescription = null,
                        tint = if (busy) colors.subtle else colors.muted,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Volver a comprobar",
                        color = if (busy) colors.subtle else colors.muted,
                        fontSize = 12.sp
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                UpdatePill(
                    label = "Cerrar",
                    primary = false,
                    action = onDismiss
                )
                if (hasUpdate) {
                    Spacer(Modifier.width(8.dp))
                    UpdatePill(
                        label = "Descargar",
                        primary = true,
                        action = onDownload
                    )
                } else if (!busy && info != null && info.error == null && !info.releaseUrl.isNullOrBlank()) {
                    Spacer(Modifier.width(8.dp))
                    UpdatePill(
                        label = "Ver releases",
                        primary = false,
                        action = onOpenRelease
                    )
                }
            }
        }
    }
}

@Composable
private fun UpdatePill(label: String, primary: Boolean, action: () -> Unit) {
    val colors = Gd.colors
    val accent = Gd.accent.accent
    Text(
        text = label,
        color = if (primary) Color.White else colors.text,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(GdRadii.control))
            .background(if (primary) accent else colors.bg)
            .border(
                1.dp,
                if (primary) Color.Transparent else colors.border,
                RoundedCornerShape(GdRadii.control)
            )
            .clickable { action() }
            .padding(horizontal = 14.dp, vertical = 8.dp)
    )
}

private fun formatPublished(iso: String?): String? {
    if (iso.isNullOrBlank()) return null
    return runCatching {
        val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val parsed = parser.parse(iso) ?: return@runCatching null
        SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(parsed)
    }.getOrNull() ?: iso.take(10)
}
