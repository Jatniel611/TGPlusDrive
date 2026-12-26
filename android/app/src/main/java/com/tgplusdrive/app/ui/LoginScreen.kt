package com.tgplusdrive.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.tgplusdrive.app.R
import com.tgplusdrive.app.telegram.AuthState
import com.tgplusdrive.app.telegram.TdClient
import com.tgplusdrive.app.telegram.TdCredentials
import com.tgplusdrive.app.ui.components.GdGlowBackground
import com.tgplusdrive.app.ui.theme.Gd
import com.tgplusdrive.app.ui.theme.GdRadii
import com.tgplusdrive.app.ui.theme.GdSpacing
import kotlinx.coroutines.launch

/**
 * Pantalla de conexión, gemela de la del PC: primero las claves de la API
 * (api_id / api_hash), luego el teléfono con código o el QR, y la contraseña
 * de dos pasos si la cuenta la tiene.
 */
@Composable
fun LoginScreen(
    credentials: TdCredentials,
    client: TdClient,
    hasCredentials: Boolean,
    onClearCredentials: suspend () -> Unit,
    onConnected: () -> Unit,
    onCredentialsSaved: () -> Unit
) {
    val colors = Gd.colors
    val accent = Gd.accent.accent
    val scope = rememberCoroutineScope()

    var apiId by remember { mutableStateOf("") }
    var apiHash by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("+") }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var forcePhone by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    val auth by client.auth.collectAsState()
    val state = auth
    LaunchedEffect(state) {
        if (state is AuthState.Ready) onConnected()
    }

    Box(Modifier.fillMaxSize()) {
        GdGlowBackground(Gd.isDark)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = GdSpacing.page, vertical = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.logo),
                contentDescription = "TGPlusDrive",
                modifier = Modifier.height(40.dp)
            )

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Conectar con Telegram",
                    color = colors.text,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Tus archivos viven en tus Mensajes guardados.",
                    color = colors.subtle,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(GdRadii.card))
                    .background(colors.surface)
                    .border(1.dp, colors.border, RoundedCornerShape(GdRadii.card))
                    .padding(18.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when {
                        !hasCredentials -> CredentialsForm(
                            apiId = apiId,
                            apiHash = apiHash,
                            onApiId = { apiId = it.filter(Char::isDigit).take(12) },
                            onApiHash = { apiHash = it.trim().lowercase().take(32) },
                            busy = busy,
                            onSave = {
                                error = null
                                if (apiId.toIntOrNull() == null || apiHash.length != 32) {
                                    error = "Revisa el api_id (número) y el api_hash (32 caracteres)"
                                } else {
                                    credentials.save(apiId.toInt(), apiHash)
                                    onCredentialsSaved()
                                }
                            }
                        )

                        state is AuthState.WaitPhone -> PhoneForm(
                            phone = phone,
                            onPhone = { phone = it },
                            busy = busy,
                            onSubmit = {
                                busy = true
                                error = null
                                scope.launch {
                                    error = client.submitPhone(phone.replace(" ", ""))
                                    busy = false
                                }
                            },
                            onQr = {
                                busy = true
                                error = null
                                scope.launch {
                                    error = client.startQr()
                                    busy = false
                                }
                            }
                        )

                        state is AuthState.WaitCode -> {
                            Field(
                                label = "Código de Telegram",
                                value = code,
                                onValue = { code = it.filter(Char::isDigit).take(6) },
                                keyboard = KeyboardType.NumberPassword
                            )
                            PrimaryButton(
                                text = "Entrar",
                                enabled = !busy && code.length >= 4,
                                onClick = {
                                    busy = true
                                    error = null
                                    scope.launch {
                                        error = client.submitCode(code)
                                        busy = false
                                    }
                                }
                            )
                            Text(
                                text = "Lo recibirás en tu app de Telegram. Si no llega, pide el QR e inicia sesión desde el móvil.",
                                color = colors.subtle,
                                fontSize = 11.sp
                            )
                        }

                        state is AuthState.WaitPassword -> {
                            Field(
                                label = "Contraseña de dos pasos",
                                value = password,
                                onValue = { password = it },
                                keyboard = KeyboardType.Password,
                                secret = true
                            )
                            PrimaryButton(
                                text = "Entrar",
                                enabled = !busy && password.isNotEmpty(),
                                onClick = {
                                    busy = true
                                    error = null
                                    scope.launch {
                                        error = client.submitPassword(password)
                                        password = ""
                                        busy = false
                                    }
                                }
                            )
                        }

                        state is AuthState.WaitQr -> if (forcePhone) {
                            PhoneForm(
                                phone = phone,
                                onPhone = { phone = it },
                                busy = busy,
                                onSubmit = {
                                    busy = true
                                    error = null
                                    scope.launch {
                                        error = client.submitPhone(phone.replace(" ", ""))
                                        busy = false
                                        forcePhone = false
                                    }
                                },
                                onQr = null
                            )
                        } else {
                            QrBlock(
                                link = state.link,
                                onUsePhone = {
                                    error = null
                                    forcePhone = true
                                }
                            )
                        }

                        state is AuthState.Failed -> {
                            Text(
                                text = state.message,
                                color = Color(0xFFDC2626),
                                fontSize = 12.sp
                            )
                            PrimaryButton(
                                text = "Reintentar",
                                enabled = true,
                                onClick = {
                                    credentials.load()?.let { (id, hash) ->
                                        client.restart(id, hash)
                                    }
                                }
                            )
                        }

                        else -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = accent
                            )
                            Text(
                                text = "Conectando con Telegram…",
                                color = colors.muted,
                                fontSize = 12.sp
                            )
                        }
                    }

                    error?.let {
                        Text(text = it, color = Color(0xFFDC2626), fontSize = 12.sp)
                    }
                }
            }

            if (hasCredentials) {
                if (!confirmClear) {
                    SecondaryLine(text = "Usar otras credenciales") { confirmClear = true }
                } else {
                    Text(
                        text = "Se borrarán las credenciales guardadas y se cerrará la sesión activa. Tus archivos en Telegram no se tocan.",
                        color = Color(0xFFDC2626),
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(
                        onClick = {
                            busy = true
                            confirmClear = false
                            scope.launch {
                                onClearCredentials()
                                busy = false
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(GdRadii.control)
                    ) {
                        Text(text = "Sí, eliminar las credenciales", color = Color(0xFFDC2626), fontSize = 12.sp)
                    }
                    SecondaryLine(text = "Cancelar") { confirmClear = false }
                }
            }

            Text(
                text = "La sesión se guarda cifrada en el teléfono. Nada viaja a ningún servidor nuestro.",
                color = colors.subtle,
                fontSize = 10.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun CredentialsForm(
    apiId: String,
    apiHash: String,
    onApiId: (String) -> Unit,
    onApiHash: (String) -> Unit,
    busy: Boolean,
    onSave: () -> Unit
) {
    val colors = Gd.colors
    Text(
        text = "Primero, tus claves de la API de Telegram",
        color = colors.text,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold
    )
    Text(
        text = "Son tuyas, no de la app: se piden una vez y quedan guardadas en este teléfono.",
        color = colors.subtle,
        fontSize = 11.sp
    )
    listOf(
        "1. Entra en my.telegram.org con tu número.",
        "2. Abre «API development tools».",
        "3. Crea una app (nombre cualquiera, plataforma Android).",
        "4. Copia el api_id y el api_hash aquí."
    ).forEach {
        Text(text = it, color = colors.muted, fontSize = 11.sp)
    }
    Field(
        label = "api_id (solo números)",
        value = apiId,
        onValue = onApiId,
        keyboard = KeyboardType.Number
    )
    Field(
        label = "api_hash (32 caracteres)",
        value = apiHash,
        onValue = onApiHash,
        keyboard = KeyboardType.Ascii
    )
    PrimaryButton(text = "Guardar y continuar", enabled = !busy, onClick = onSave)
}

@Composable
private fun QrBlock(link: String, onUsePhone: () -> Unit) {
    val colors = Gd.colors
    val dark = Gd.isDark
    val bitmap = remember(link, dark) {
        runCatching {
            qrBitmap(
                text = link,
                size = 560,
                foreground = if (dark) 0xFFF1F5F9.toInt() else 0xFF111827.toInt(),
                background = if (dark) 0xFF20242B.toInt() else 0xFFFFFFFF.toInt()
            )
        }.getOrNull()
    }

    Text(
        text = "Escanea desde Telegram",
        color = colors.text,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold
    )
    Text(
        text = "Telegram → Ajustes → Dispositivos → Vincular dispositivo.",
        color = colors.subtle,
        fontSize = 11.sp
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(220.dp)
                .clip(RoundedCornerShape(GdRadii.control))
                .background(Color.White)
                .padding(12.dp)
        ) {
            val image = bitmap
            if (image != null) {
                Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = "Código QR para vincular el dispositivo",
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = "Generando…",
                    color = Color.Gray,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
        }
    }
    Text(
        text = "No abras el enlace del QR en el navegador: Telegram solo lo acepta si lo escanea otro dispositivo con sesión iniciada.",
        color = colors.subtle,
        fontSize = 10.sp
    )
    SecondaryLine(text = "Usar mi número de teléfono", onClick = onUsePhone)
}

@Composable
private fun Field(
    label: String,
    value: String,
    onValue: (String) -> Unit,
    keyboard: KeyboardType,
    secret: Boolean = false
) {
    val colors = Gd.colors
    val accent = Gd.accent.accent
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        label = { Text(label, fontSize = 11.sp) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(GdRadii.control),
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done),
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
private fun PrimaryButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val accent = Gd.accent.accent
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp),
        shape = RoundedCornerShape(GdRadii.control),
        colors = ButtonDefaults.buttonColors(
            containerColor = accent,
            contentColor = Color.White,
            disabledContainerColor = accent.copy(alpha = 0.4f),
            disabledContentColor = Color.White.copy(alpha = 0.7f)
        )
    ) {
        Text(text = text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SecondaryLine(text: String, onClick: () -> Unit) {
    val accent = Gd.accent.accent
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(GdRadii.control)
    ) {
        Text(text = text, color = accent, fontSize = 12.sp)
    }
}

@Composable
private fun PhoneForm(
    phone: String,
    onPhone: (String) -> Unit,
    busy: Boolean,
    onSubmit: () -> Unit,
    onQr: (() -> Unit)?
) {
    Field(
        label = "Número de teléfono",
        value = phone,
        onValue = { onPhone(it.take(20)) },
        keyboard = KeyboardType.Phone
    )
    PrimaryButton(
        text = "Recibir código",
        enabled = !busy && phone.filter(Char::isDigit).length >= 6,
        onClick = onSubmit
    )
    if (onQr != null) {
        SecondaryLine(text = "Prefiero escanear un QR", onClick = onQr)
    }
}

/** QR con el enlace `tg://login?token=…` que genera Telegram. */
private fun qrBitmap(text: String, size: Int, foreground: Int, background: Int): Bitmap {
    val hints = mapOf(EncodeHintType.MARGIN to 1, EncodeHintType.CHARACTER_SET to "UTF-8")
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
    val pixels = IntArray(size * size)
    for (y in 0 until size) {
        for (x in 0 until size) {
            pixels[y * size + x] = if (matrix.get(x, y)) foreground else background
        }
    }
    return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
        setPixels(pixels, 0, size, 0, 0, size, size)
    }
}
