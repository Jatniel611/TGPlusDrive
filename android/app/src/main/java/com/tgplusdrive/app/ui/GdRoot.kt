package com.tgplusdrive.app.ui

import android.app.Activity
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import com.tgplusdrive.app.data.DriveStore
import com.tgplusdrive.app.telegram.AuthState
import com.tgplusdrive.app.telegram.TdClient
import com.tgplusdrive.app.telegram.TdCredentials
import com.tgplusdrive.app.telegram.TdIndexReader
import com.tgplusdrive.app.ui.theme.GdTheme
import kotlinx.coroutines.launch
import java.io.File

private const val PREFS = "gd-ui"

/**
 * Raíz de la app: tema guardado, credenciales de la API y sesión de Telegram.
 *
 * El orden es el del PC: claves API → login → unidad. Nada de esto se escribe en
 * el repositorio; las claves van cifradas con el Keystore del teléfono.
 */
@Composable
fun GdRoot(activity: Activity) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var dark by rememberSaveable { mutableStateOf(prefs.getString("theme", "light") == "dark") }
    var accentId by rememberSaveable { mutableStateOf(prefs.getString("accent", "blue") ?: "blue") }
    var connected by rememberSaveable { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    var credentialsVersion by remember { mutableStateOf(0) }

    val credentials = remember { TdCredentials(context) }
    val client = remember { TdClient() }
    val drive = remember { DriveStore() }
    val reader = remember { TdIndexReader(client) }
    val dataDir = remember { File(context.filesDir, "telegram") }
    var maskedCredentials by remember { mutableStateOf(credentials.masked()) }

    // Arranca TDLib en cuanto hay claves guardadas (y lo rearranca tras cerrar sesión).
    LaunchedEffect(credentialsVersion, connected) {
        if (connected) return@LaunchedEffect
        credentials.load()?.let { (apiId, apiHash) ->
            client.start(apiId, apiHash, dataDir)
        }
    }

    DisposableEffect(Unit) {
        onDispose { client.destroy() }
    }

    val auth by client.auth.collectAsState()

    // Si TDLib se cerró por su cuenta (p. ej. terminó un cierre de sesión
    // pendiente al arrancar), se vuelve a lanzar para mostrar el login.
    LaunchedEffect(auth, connected, maskedCredentials) {
        if (auth is AuthState.Closed && !connected && maskedCredentials != null && client.isRunning) {
            credentials.load()?.let { (apiId, apiHash) ->
                client.restart(apiId, apiHash)
            }
        }
    }

    // Sesión lista: nombre de la cuenta y el índice real de Mensajes guardados.
    LaunchedEffect(auth) {
        val state = auth
        if (state !is AuthState.Ready) return@LaunchedEffect
        connected = true
        drive.accountName = state.me.name
        syncing = true
        try {
            loadIndex(reader, drive)
        } finally {
            syncing = false
        }
    }

    val syncIndex: () -> Unit = {
        if (!syncing) {
            scope.launch {
                syncing = true
                try {
                    loadIndex(reader, drive)
                } finally {
                    syncing = false
                }
            }
        }
    }

    LaunchedEffect(dark) {
        val window = activity.window
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    // Igual que en el PC: al eliminar las credenciales se cierra la sesión
    // activa, se borran los datos de TDLib y se vuelve a pedir api_id/api_hash.
    val clearCredentials: suspend () -> Unit = {
        client.logOutAndShutdown()
        credentials.clear()
        maskedCredentials = null
        dataDir.deleteRecursively()
        drive.replace(emptyList())
        drive.accountName = null
        drive.error = null
        connected = false
    }

    GdTheme(darkTheme = dark, accentId = accentId) {
        if (connected) {
            GdApp(
                activity = activity,
                drive = drive,
                accountName = drive.accountName,
                dark = dark,
                accentId = accentId,
                onDarkChange = {
                    dark = it
                    prefs.edit().putString("theme", if (it) "dark" else "light").apply()
                },
                onAccentChange = {
                    accentId = it
                    prefs.edit().putString("accent", it).apply()
                },
                credentialsMasked = maskedCredentials,
                syncing = syncing,
                onSync = syncIndex,
                onSaveCredentials = { apiId, apiHash ->
                    credentials.save(apiId, apiHash)
                    maskedCredentials = credentials.masked()
                },
                onClearCredentials = clearCredentials,
                onLogOut = {
                    scope.launch {
                        client.logOutAndShutdown()
                        drive.replace(emptyList())
                        drive.accountName = null
                        drive.error = null
                        connected = false
                    }
                }
            )
        } else {
            LoginScreen(
                credentials = credentials,
                client = client,
                hasCredentials = maskedCredentials != null,
                onClearCredentials = clearCredentials,
                onConnected = { connected = true },
                onCredentialsSaved = {
                    maskedCredentials = credentials.masked()
                    credentialsVersion++
                }
            )
        }
    }
}

private suspend fun loadIndex(reader: TdIndexReader, drive: DriveStore) {
    drive.loading = true
    drive.error = null
    try {
        reader.load()
            .onSuccess { nodes ->
                drive.replace(nodes)
                Log.i("TGPlusDrive", "Índice cargado: ${nodes.size} nodos")
            }
            .onFailure { error ->
                val message = error.message ?: "error desconocido"
                drive.error = message
                Log.w("TGPlusDrive", "No se pudo cargar el índice: $message")
            }
    } finally {
        drive.loading = false
    }
}
