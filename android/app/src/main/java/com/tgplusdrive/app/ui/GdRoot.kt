package com.tgplusdrive.app.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tgplusdrive.app.DriveRuntime
import com.tgplusdrive.app.data.DriveStore
import com.tgplusdrive.app.telegram.AuthState
import com.tgplusdrive.app.telegram.TdClient
import com.tgplusdrive.app.telegram.TdCredentials
import com.tgplusdrive.app.telegram.TdDrive
import com.tgplusdrive.app.ui.theme.GdTheme
import com.tgplusdrive.app.work.BackgroundWork
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    var credentialsVersion by remember { mutableStateOf(0) }

    val runtime = remember { DriveRuntime.get(context) }
    val credentials = runtime.credentials
    val client = runtime.client
    val drive = runtime.drive
    val tdDrive = runtime.tdDrive
    var maskedCredentials by remember { mutableStateOf(credentials.masked()) }

    // Arranca TDLib en cuanto hay claves guardadas (y lo rearranca tras cerrar sesión).
    LaunchedEffect(credentialsVersion, connected) {
        if (connected) return@LaunchedEffect
        runtime.startIfSaved()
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
        tdDrive.startIndexWatcher()
        runtime.ensureDriveLoaded()
        // Si había subidas o respaldo pendientes de un cierre anterior, reanudar.
        // La cola se procesa también aquí sin esperar a WorkManager (tras un
        // force-stop el trabajo anterior puede quedar bloqueado un tiempo).
        if (tdDrive.hasPendingUploads()) {
            tdDrive.resumePendingUploads()
            BackgroundWork.schedule(context)
        } else if (tdDrive.isAndroidBackupEnabled()) {
            BackgroundWork.schedule(context)
        }
        BackgroundWork.schedulePeriodicBackup(context, tdDrive.isAndroidBackupEnabled())
    }

    // Notificaciones de progreso en segundo plano (Android 13+).
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    LaunchedEffect(connected) {
        if (!connected) return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    // Mientras la app está visible: sincronizar al volver (ON_RESUME) y cada
    // 30 s como respaldo; los índices nuevos del PC llegan antes por el
    // watcher de TDLib (startIndexWatcher). También revisa el respaldo del
    // teléfono (con límite interno de frecuencia).
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, connected) {
        if (!connected) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                tdDrive.syncQuietly()
                runCatching { tdDrive.maybeRunAndroidBackup() }
                    .onFailure { android.util.Log.w("TGPlusDrive", "Respaldo automático: ${it.message}") }
                delay(30_000)
            }
        }
    }

    val syncIndex: () -> Unit = {
        scope.launch { tdDrive.syncNow() }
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
        BackgroundWork.schedulePeriodicBackup(context, false)
        runtime.logOut(clearCredentials = true)
        maskedCredentials = null
        connected = false
    }

    GdTheme(darkTheme = dark, accentId = accentId) {
        if (connected) {
            GdApp(
                activity = activity,
                drive = drive,
                tdDrive = tdDrive,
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
                syncing = drive.syncing,
                onSync = syncIndex,
                onSaveCredentials = { apiId, apiHash ->
                    credentials.save(apiId, apiHash)
                    maskedCredentials = credentials.masked()
                },
                onClearCredentials = clearCredentials,
                onLogOut = {
                    scope.launch {
                        BackgroundWork.schedulePeriodicBackup(context, false)
                        runtime.logOut(clearCredentials = false)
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
