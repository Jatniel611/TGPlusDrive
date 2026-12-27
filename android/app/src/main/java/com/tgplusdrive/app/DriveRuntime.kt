package com.tgplusdrive.app

import android.content.Context
import com.tgplusdrive.app.data.DriveStore
import com.tgplusdrive.app.telegram.AuthState
import com.tgplusdrive.app.telegram.TdClient
import com.tgplusdrive.app.telegram.TdCredentials
import com.tgplusdrive.app.telegram.TdDrive
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * Instancia única por proceso de TDLib y de la unidad.
 *
 * La usan tanto la interfaz (MainActivity/Compose) como los workers de
 * segundo plano (WorkManager). TDLib solo permite una base de datos por
 * carpeta y un solo cliente por proceso; compartir estas instancias evita
 * sesiones duplicadas y escrituras simultáneas sobre `vfs.json`.
 */
class DriveRuntime private constructor(context: Context) {
    val context: Context = context.applicationContext
    val credentials = TdCredentials(this.context)
    val client = TdClient()
    val drive = DriveStore()
    val tdDrive = TdDrive(this.context, client, drive)
    val dataDir = File(this.context.filesDir, "telegram")

    private val readyMutex = Mutex()
    @Volatile
    var initialLoaded: Boolean = false

    /** Arranca TDLib si ya hay claves guardadas; no hace nada si ya corre. */
    fun startIfSaved(): Boolean {
        if (client.isRunning) return true
        val (apiId, apiHash) = credentials.load() ?: return false
        client.start(apiId, apiHash, dataDir)
        return true
    }

    /**
     * Para los workers: arranca TDLib si hace falta y espera a que la sesión
     * esté lista. Devuelve false si no hay credenciales o hace falta login.
     */
    suspend fun ensureConnected(timeoutMs: Long = 60_000): Boolean = readyMutex.withLock {
        if (client.isRunning && client.auth.value is AuthState.Ready) return true
        val (apiId, apiHash) = credentials.load() ?: return false
        if (!client.isRunning) client.start(apiId, apiHash, dataDir)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            when (client.auth.value) {
                is AuthState.Ready -> return true
                is AuthState.Failed, is AuthState.Closed -> return false
                else -> delay(250)
            }
        }
        false
    }

    /** Lee el índice remoto y publica el estado si aún no se había hecho. */
    suspend fun ensureDriveLoaded() {
        if (initialLoaded) return
        val loaded = synchronized(this) {
            if (initialLoaded) true else {
                initialLoaded = true
                false
            }
        }
        if (loaded) return
        tdDrive.loadInitial()
    }

    /** Cierra sesión (y opcionalmente borra credenciales y datos de TDLib). */
    suspend fun logOut(clearCredentials: Boolean) {
        tdDrive.reset()
        runCatching { client.logOutAndShutdown() }
        drive.clear()
        drive.accountName = null
        drive.error = null
        initialLoaded = false
        if (clearCredentials) {
            credentials.clear()
            dataDir.deleteRecursively()
        }
    }

    companion object {
        @Volatile
        private var instance: DriveRuntime? = null

        fun get(context: Context): DriveRuntime {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: DriveRuntime(context.applicationContext).also { instance = it }
            }
        }
    }
}
