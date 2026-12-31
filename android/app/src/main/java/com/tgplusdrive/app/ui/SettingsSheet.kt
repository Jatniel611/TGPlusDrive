package com.tgplusdrive.app.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tgplusdrive.app.BuildConfig
import com.tgplusdrive.app.telegram.TdCredentials
import com.tgplusdrive.app.telegram.allocatedFileBytes
import com.tgplusdrive.app.ui.icons.LucideCheck
import com.tgplusdrive.app.ui.icons.LucideCloudUpload
import com.tgplusdrive.app.ui.icons.LucideFolderSync
import com.tgplusdrive.app.ui.icons.LucideHardDrive
import com.tgplusdrive.app.ui.icons.LucideHeart
import com.tgplusdrive.app.ui.icons.LucideKeyRound
import com.tgplusdrive.app.ui.icons.LucideMoon
import com.tgplusdrive.app.ui.icons.LucidePackageOpen
import com.tgplusdrive.app.ui.icons.LucideSun
import com.tgplusdrive.app.ui.theme.Gd
import com.tgplusdrive.app.ui.theme.GdPalettes
import com.tgplusdrive.app.ui.theme.GdRadii
import com.tgplusdrive.app.ui.theme.GdSpacing
import com.tgplusdrive.app.ui.theme.GdText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val DONATION_URL = "https://www.paypal.com/donate/?hosted_button_id=JRW79EKXDN5MW"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet(
    dark: Boolean,
    accentId: String,
    accountName: String?,
    nodesCount: Int,
    syncing: Boolean,
    onSync: () -> Unit,
    onClearCache: suspend () -> Long,
    backupEnabled: Boolean,
    backupFolderName: String?,
    backupSourceDir: String?,
    backupFiles: Int,
    backupSkipped: Int,
    onResetSkipped: () -> Unit,
    androidBackupEnabled: Boolean,
    androidBackupPaused: Boolean,
    androidBackupFolderName: String?,
    androidBackupSourceValid: Boolean,
    androidBackupFiles: Int,
    androidBackupSkipped: Int,
    androidBackupLastScanAt: Long,
    androidBackupLastError: String?,
    androidBackupUploading: Boolean,
    androidBackupCurrentFile: String?,
    androidBackupCurrentIndex: Int,
    androidBackupCurrentTotal: Int,
    onPickAndroidBackupFolder: () -> Unit,
    onEnableAndroidBackup: () -> Unit,
    onSyncAndroidBackup: () -> Unit,
    onPauseAndroidBackup: () -> Unit,
    onResumeAndroidBackup: () -> Unit,
    onDisableAndroidBackup: () -> Unit,
    onResetAndroidBackupSkipped: () -> Unit,
    credentialsMasked: TdCredentials.Masked?,
    onDarkChange: (Boolean) -> Unit,
    onAccentChange: (String) -> Unit,
    onSaveCredentials: (Int, String) -> Unit,
    onClearCredentials: suspend () -> Unit,
    onLogOut: () -> Unit,
    onCheckUpdates: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = Gd.colors
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // Caché de TDLib + copias propias de miniaturas, visor y archivos unidos.
    val cacheDirs = remember {
        listOf(
            File(context.filesDir, "telegram/files"),
            File(context.cacheDir, "thumbs"),
            File(context.cacheDir, "files"),
            File(context.cacheDir, "open")
        )
    }
    fun currentCacheBytes(): Long = cacheDirs.sumOf { dirSize(it) }
    var cacheBytes by remember { mutableStateOf(0L) }
    var clearingCache by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        cacheBytes = withContext(Dispatchers.IO) { currentCacheBytes() }
    }
    LaunchedEffect(syncing) {
        if (!syncing) cacheBytes = withContext(Dispatchers.IO) { currentCacheBytes() }
    }

    var replaceOpen by remember { mutableStateOf(false) }
    var newApiId by remember { mutableStateOf("") }
    var newApiHash by remember { mutableStateOf("") }
    var credsError by remember { mutableStateOf<String?>(null) }
    var credsNotice by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.bg
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = GdSpacing.page)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Configuración",
                color = colors.text,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold
            )

            SectionLabel("Cuenta y credenciales")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(GdRadii.control))
                    .background(colors.surface)
                    .border(1.dp, colors.border, RoundedCornerShape(GdRadii.control))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Gd.accent.soft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = LucideKeyRound,
                            contentDescription = null,
                            tint = Gd.accent.accent,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Credenciales de la API",
                            color = colors.text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        if (credentialsMasked == null) {
                            Text(
                                text = "No hay credenciales guardadas.",
                                color = colors.muted,
                                fontSize = 11.sp
                            )
                        } else {
                            Text(
                                text = "api_id ${credentialsMasked.apiIdMasked}",
                                color = colors.muted,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "api_hash ${credentialsMasked.apiHashMasked}",
                                color = colors.muted,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    if (credentialsMasked != null && !replaceOpen && !confirmDelete) {
                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            PillButton("Reemplazar") {
                                replaceOpen = true
                                credsError = null
                                credsNotice = null
                            }
                            PillButton("Eliminar", danger = true) {
                                confirmDelete = true
                                credsError = null
                                credsNotice = null
                            }
                        }
                    }
                }

                credsNotice?.let {
                    Text(
                        text = it,
                        color = Color(0xFF059669),
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }

                if (replaceOpen) {
                    HorizontalDivider(color = colors.border)
                    Text(
                        text = "Escribe unas nuevas. Las cuentas ya conectadas siguen funcionando hasta que cierres sesión.",
                        color = colors.muted,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                    CredentialField(
                        label = "api_id (solo números)",
                        value = newApiId,
                        onValue = { newApiId = it.filter(Char::isDigit).take(12) },
                        keyboard = KeyboardType.Number
                    )
                    CredentialField(
                        label = "api_hash (32 caracteres)",
                        value = newApiHash,
                        onValue = { newApiHash = it.trim().lowercase().take(32) },
                        keyboard = KeyboardType.Ascii,
                        mono = true
                    )
                    credsError?.let {
                        Text(text = it, color = Color(0xFFDC2626), fontSize = 11.sp)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SheetActionButton(
                            text = "Cancelar",
                            primary = false,
                            enabled = true,
                            modifier = Modifier.weight(1f)
                        ) {
                            replaceOpen = false
                            credsError = null
                            newApiId = ""
                            newApiHash = ""
                        }
                        SheetActionButton(
                            text = "Guardar",
                            primary = true,
                            enabled = true,
                            modifier = Modifier.weight(1f)
                        ) {
                            val id = newApiId.trim().toIntOrNull()
                            val hash = newApiHash.trim().lowercase()
                            val hashOk = hash.length == 32 &&
                                hash.all { it in '0'..'9' || it in 'a'..'f' }
                            when {
                                id == null || id <= 0 ->
                                    credsError = "El api_id solo tiene números"
                                !hashOk ->
                                    credsError = "El api_hash son 32 caracteres (letras a-f y números)"
                                else -> {
                                    onSaveCredentials(id, hash)
                                    newApiId = ""
                                    newApiHash = ""
                                    replaceOpen = false
                                    credsError = null
                                    credsNotice = "Credenciales guardadas. Se usarán en el próximo inicio de sesión."
                                }
                            }
                        }
                    }
                }

                if (confirmDelete) {
                    HorizontalDivider(color = colors.border)
                    Text(
                        text = "Se borrarán el api_id y api_hash guardados y se cerrará la sesión activa. Tus archivos en Telegram no se tocan.",
                        color = Color(0xFFDC2626),
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SheetActionButton(
                            text = "Cancelar",
                            primary = false,
                            enabled = !deleting,
                            modifier = Modifier.weight(1f)
                        ) { confirmDelete = false }
                        SheetActionButton(
                            text = if (deleting) "Eliminando…" else "Eliminar y cerrar sesión",
                            primary = true,
                            danger = true,
                            enabled = !deleting,
                            modifier = Modifier.weight(1.3f)
                        ) {
                            deleting = true
                            scope.launch {
                                try {
                                    onClearCredentials()
                                    onDismiss()
                                } finally {
                                    deleting = false
                                }
                            }
                        }
                    }
                }
            }

            SectionLabel("Apariencia")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeChoice("Claro", LucideSun, !dark, colors.surface, colors.text) { onDarkChange(false) }
                ThemeChoice("Oscuro", LucideMoon, dark, colors.surface, colors.text) { onDarkChange(true) }
            }
            Text(
                text = "Color de la app",
                color = colors.muted,
                fontSize = 12.sp
            )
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

            SectionLabel("Respaldo y almacenamiento")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(GdRadii.control))
                    .background(colors.surface)
                    .border(1.dp, colors.border, RoundedCornerShape(GdRadii.control))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SettingsActionRow(
                    icon = LucideCloudUpload,
                    title = "Índice y archivos en Telegram",
                    description = "$nodesCount elementos · sincroniza con el PC, escanea archivos nuevos y retira los borrados en Mensajes guardados",
                    actionLabel = if (syncing) "Escaneando…" else "Sincronizar",
                    enabled = !syncing,
                    onClick = onSync
                )
                HorizontalDivider(color = colors.border)
                SettingsActionRow(
                    icon = LucideFolderSync,
                    title = "Respaldo automático del PC",
                    description = if (!backupEnabled) {
                        "Desactivado o sin configurar. Se activa desde el PC."
                    } else {
                        buildString {
                            append(backupFolderName ?: "Carpeta de respaldo")
                            append(" · $backupFiles archivos")
                            if (backupSkipped > 0) append(" · $backupSkipped omitidos")
                            if (!backupSourceDir.isNullOrBlank()) append("\nOrigen en el PC: $backupSourceDir")
                            append("\nLa carpeta está protegida contra borrado y movimiento desde el teléfono.")
                        }
                    },
                    actionLabel = when {
                        backupSkipped > 0 -> "Reincluir"
                        backupEnabled -> "Activo"
                        else -> "—"
                    },
                    enabled = backupEnabled && backupSkipped > 0,
                    onClick = onResetSkipped
                )
                HorizontalDivider(color = colors.border)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Gd.accent.soft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = LucideFolderSync,
                                contentDescription = null,
                                tint = Gd.accent.accent,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Respaldo del teléfono (carpeta)",
                                color = colors.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = if (androidBackupFolderName == null) {
                                    "Sin configurar. Elige una carpeta del teléfono para subirla automáticamente a Mensajes guardados."
                                } else {
                                    buildString {
                                        append(androidBackupFolderName)
                                        append(
                                            when {
                                                androidBackupEnabled && androidBackupPaused -> " · En pausa"
                                                androidBackupEnabled -> " · Activo"
                                                else -> " · Desactivado"
                                            }
                                        )
                                        if (androidBackupEnabled) append(" · $androidBackupFiles archivos")
                                        if (androidBackupSkipped > 0) append(" · $androidBackupSkipped omitidos")
                                        if (androidBackupEnabled && !androidBackupSourceValid) {
                                            append("\nLa carpeta ya no es accesible. Vuelve a elegirla o revisa el permiso.")
                                        }
                                        if (androidBackupEnabled && androidBackupLastScanAt > 0) {
                                            append("\nÚltimo escaneo: ${formatLastScan(androidBackupLastScanAt)}")
                                        }
                                        append(
                                            if (androidBackupEnabled) {
                                                "\nSe sube lo nuevo o cambiado; lo que borres en el teléfono no se borra en Telegram. La carpeta está protegida."
                                            } else {
                                                "\nSe sube lo nuevo o cambiado; lo que borres en el teléfono no se borra en Telegram."
                                            }
                                        )
                                    }
                                },
                                color = colors.muted,
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            )
                            if (androidBackupUploading) {
                                val total = androidBackupCurrentTotal
                                val position = if (total > 0) " (${androidBackupCurrentIndex}/$total)" else ""
                                val current = androidBackupCurrentFile?.let { " · $it" }.orEmpty()
                                Text(
                                    text = "Subiendo respaldo$position$current",
                                    color = Gd.accent.accent,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp
                                )
                            }
                            androidBackupLastError?.let { error ->
                                Text(
                                    text = "Último error: $error",
                                    color = Color(0xFFDC2626),
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp
                                )
                            }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (androidBackupFolderName == null) {
                            PillButton("Elegir carpeta") { onPickAndroidBackupFolder() }
                        } else {
                            if (!androidBackupEnabled) {
                                PillButton("Activar") { onEnableAndroidBackup() }
                            }
                            if (androidBackupEnabled && !androidBackupPaused) {
                                PillButton("Sincronizar ahora") { onSyncAndroidBackup() }
                                PillButton("Pausar") { onPauseAndroidBackup() }
                            }
                            if (androidBackupEnabled && androidBackupPaused) {
                                PillButton("Reanudar") { onResumeAndroidBackup() }
                            }
                            if (androidBackupSkipped > 0) {
                                PillButton("Reincluir") { onResetAndroidBackupSkipped() }
                            }
                            PillButton("Cambiar carpeta") { onPickAndroidBackupFolder() }
                            if (androidBackupEnabled) {
                                PillButton("Desactivar", danger = true) { onDisableAndroidBackup() }
                            }
                        }
                    }
                }
                HorizontalDivider(color = colors.border)
                SettingsActionRow(
                    icon = LucideHardDrive,
                    title = "Caché local",
                    description = "${formatBytes(cacheBytes)} en miniaturas y temporales (límite automático). No borra tus archivos de Telegram.",
                    actionLabel = if (clearingCache) "Limpiando…" else "Liberar",
                    enabled = !clearingCache && cacheBytes > 0,
                    onClick = {
                        clearingCache = true
                        scope.launch {
                            try {
                                onClearCache()
                                cacheBytes = withContext(Dispatchers.IO) { currentCacheBytes() }
                            } finally {
                                clearingCache = false
                            }
                        }
                    }
                )
            }

            SectionLabel("Cuenta")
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
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Gd.accent.soft),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = (accountName ?: "?").take(1).uppercase(),
                        color = Gd.accent.accent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = accountName ?: "Sin conectar",
                        color = colors.text,
                        fontSize = GdText.count,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Mensajes guardados de Telegram",
                        color = colors.subtle,
                        fontSize = 10.sp
                    )
                }
                Text(
                    text = "Cerrar sesión",
                    color = Color(0xFFDC2626),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(GdRadii.control))
                        .clickable { onLogOut() }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }

            SectionLabel("Acerca de")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(GdRadii.control))
                    .background(colors.surface)
                    .border(1.dp, colors.border, RoundedCornerShape(GdRadii.control))
                    .padding(12.dp)
            ) {
                SettingsActionRow(
                    icon = LucidePackageOpen,
                    title = "Actualizaciones",
                    description = "Comprueba si hay una versión nueva publicada en GitHub.",
                    actionLabel = "Buscar",
                    enabled = true,
                    onClick = onCheckUpdates
                )
            }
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
                    imageVector = LucideHeart,
                    contentDescription = null,
                    tint = Color(0xFFD97706),
                    modifier = Modifier.size(18.dp)
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Apoyar el proyecto",
                        color = colors.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "TGPlusDrive es gratis y sin anuncios. Una donación voluntaria ayuda a mantenerlo.",
                        color = colors.muted,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
                Text(
                    text = "Donar",
                    color = Color(0xFFD97706),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(GdRadii.control))
                        .background(Color(0xFFD97706).copy(alpha = 0.12f))
                        .clickable {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DONATION_URL)))
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }

            Spacer(Modifier.height(2.dp))
            Text(
                text = "TGPlusDrive para Android · ${BuildConfig.VERSION_NAME} · TDLib",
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
private fun SettingsActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    actionLabel: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colors = Gd.colors
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Gd.accent.accent,
            modifier = Modifier.size(18.dp)
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                color = colors.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = description,
                color = colors.muted,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }
        Text(
            text = actionLabel,
            color = if (enabled) colors.text else colors.subtle,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(RoundedCornerShape(GdRadii.control))
                .background(colors.bg)
                .clickable(enabled = enabled) { onClick() }
                .padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

private fun dirSize(dir: File): Long {
    if (!dir.exists()) return 0L
    return runCatching {
        dir.walkBottomUp().filter { it.isFile }.sumOf { allocatedFileBytes(it) }
    }.getOrDefault(0L)
}

private fun formatLastScan(ms: Long): String {
    if (ms <= 0) return "—"
    val diff = System.currentTimeMillis() - ms
    return when {
        diff < 60_000 -> "hace un momento"
        diff < 3_600_000 -> "hace ${diff / 60_000} min"
        diff < 86_400_000 -> "hace ${diff / 3_600_000} h"
        else -> java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ms))
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = listOf("B", "KB", "MB", "GB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.size - 1) {
        value /= 1024
        unit++
    }
    return if (unit == 0) "$bytes B" else "%.1f %s".format(value, units[unit])
}

@Composable
private fun PillButton(
    label: String,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val colors = Gd.colors
    Text(
        text = label,
        color = if (danger) Color(0xFFDC2626) else colors.text,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(GdRadii.control))
            .background(
                if (danger) Color(0xFFDC2626).copy(alpha = 0.10f) else colors.bg
            )
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    )
}

@Composable
private fun SheetActionButton(
    text: String,
    primary: Boolean,
    danger: Boolean = false,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = Gd.colors
    val background = when {
        !primary -> colors.bg
        danger -> Color(0xFFDC2626)
        else -> Gd.accent.accent
    }
    val content = when {
        !primary -> colors.text
        else -> Color.White
    }
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(GdRadii.control))
            .background(background.copy(alpha = if (enabled) 1f else 0.5f))
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = content.copy(alpha = if (enabled) 1f else 0.7f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun CredentialField(
    label: String,
    value: String,
    onValue: (String) -> Unit,
    keyboard: KeyboardType,
    mono: Boolean = false
) {
    val colors = Gd.colors
    val accent = Gd.accent.accent
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        label = { Text(label, fontSize = 11.sp) },
        singleLine = true,
        textStyle = androidx.compose.ui.text.TextStyle(
            fontSize = 12.sp,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default
        ),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(GdRadii.control),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = accent,
            unfocusedBorderColor = colors.border,
            focusedTextColor = colors.text,
            unfocusedTextColor = colors.text,
            focusedLabelColor = accent,
            unfocusedLabelColor = colors.subtle,
            cursorColor = accent
        )
    )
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
