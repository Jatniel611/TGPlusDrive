package com.tgplusdrive.app.telegram

import android.os.Build
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Cuenta conectada, tal como la devuelve `getMe`. */
data class TgAccount(
    val id: Long,
    val name: String,
    val username: String?,
    val phone: String?
)

sealed interface AuthState {
    /** Arrancando TDLib: todavía no hay estado de autorización. */
    data object Starting : AuthState

    /** Falta el número de teléfono (o elegir QR). */
    data object WaitPhone : AuthState

    /** Telegram envió el código por SMS/app. */
    data object WaitCode : AuthState

    /** La cuenta tiene verificación en dos pasos. */
    data object WaitPassword : AuthState

    /** Esperando que se escanee el QR desde el móvil ya conectado. */
    data class WaitQr(val link: String) : AuthState

    data class Ready(val me: TgAccount) : AuthState

    data class Failed(val message: String) : AuthState

    data object Closed : AuthState
}

/**
 * Cliente TDLib mínimo.
 *
 * Una sola instancia por proceso (TDLib solo permite una base de datos por
 * carpeta). El hilo de recepción vive en `Dispatchers.IO` y reparte:
 * respuestas con `@extra` a quien preguntó, y el resto como actualizaciones.
 */
class TdClient {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var client: Long = 0
    private var loop: Job? = null
    private val extra = AtomicLong(0)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private var tdlibParameters: Map<String, Any?>? = null
    private var lastDir: File? = null
    private val closeMutex = Mutex()

    private val _auth = MutableStateFlow<AuthState>(AuthState.Starting)
    val auth: StateFlow<AuthState> = _auth.asStateFlow()

    private val _updates = MutableSharedFlow<JSONObject>(
        replay = 0,
        extraBufferCapacity = 1024
    )
    val updates: SharedFlow<JSONObject> = _updates.asSharedFlow()

    val isRunning: Boolean get() = client != 0L

    fun start(apiId: Int, apiHash: String, dataDir: File) {
        if (client != 0L) return
        dataDir.mkdirs()
        lastDir = dataDir
        try {
            client = TdJson.create()
        } catch (e: Throwable) {
            _auth.value = AuthState.Failed(
                "No se pudo cargar TDLib (${e.message ?: "librería nativa ausente"})"
            )
            return
        }
        if (client == 0L) {
            _auth.value = AuthState.Failed("TDLib no arrancó")
            return
        }
        _auth.value = AuthState.Starting
        // TDLib pide estos parámetros con authorizationStateWaitTdlibParameters.
        // Se guardan antes de empezar a recibir para no adelantarse al estado.
        tdlibParameters = buildMap {
            put("use_test_dc", false)
            put("database_directory", File(dataDir, "db").absolutePath)
            put("files_directory", File(dataDir, "files").absolutePath)
            // Sin clave: la base vive en el almacenamiento privado de la app.
            put("database_encryption_key", "")
            put("use_file_database", true)
            put("use_chat_info_database", true)
            put("use_message_database", true)
            put("use_secret_chats", false)
            put("api_id", apiId)
            put("api_hash", apiHash)
            put("system_language_code", "es")
            put("device_model", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("system_version", "Android ${Build.VERSION.RELEASE}")
            put("application_version", "1.0.0")
        }
        loop = scope.launch { receiveLoop() }
    }

    fun stop() {
        if (client == 0L) return
        send(mapOf("@type" to "close"))
    }

    /**
     * Cierra TDLib de verdad.
     *
     * Trampa: `td_json_client_destroy` NO se puede llamar mientras el hilo de
     * recepción sigue dentro de `td_json_client_receive`; TDLib hace LOG(FATAL)
     * ("Receive is called after Client destroy...") y la app aborta con
     * SIGABRT. Por eso se cancela el bucle y se espera a que salga (su timeout
     * es 1 s) antes de destruir.
     */
    private suspend fun closeInternal() = closeMutex.withLock {
        val current = client
        if (current == 0L) return@withLock
        for ((_, deferred) in pending) {
            deferred.cancel()
        }
        pending.clear()
        val runningLoop = loop
        loop = null
        runningLoop?.cancel()
        // Espera a que el bucle salga de `receive` (su timeout es 1 s) aunque
        // la cancelación no interrumpa la llamada JNI bloqueante.
        withContext(Dispatchers.IO) {
            runningLoop?.join()
            if (client == current) {
                TdJson.destroy(current)
                client = 0L
            }
        }
        _auth.value = AuthState.Closed
    }

    fun destroy() {
        if (client == 0L) {
            scope.cancel()
            return
        }
        // `onDispose` no es suspend: el cierre real corre en segundo plano.
        CoroutineScope(Dispatchers.IO).launch {
            closeInternal()
            scope.cancel()
        }
    }

    // ---------------------------------------------------------------- peticiones

    /** Envía un método y espera su resultado (Date cuenta del `@extra`). */
    suspend fun request(
        method: String,
        params: Map<String, Any?> = emptyMap(),
        timeoutMs: Long = 30_000
    ): JSONObject? {
        if (client == 0L) return null
        val id = "gd-${extra.incrementAndGet()}"
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        try {
            send(params + mapOf("@type" to method, "@extra" to id))
            val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
            if (result != null && result.optString("@type") == "error") {
                return null
            }
            return result
        } finally {
            pending.remove(id)
        }
    }

    /** Igual que [request] pero devuelve el error cuando lo hay. */
    suspend fun requestOrError(
        method: String,
        params: Map<String, Any?> = emptyMap(),
        timeoutMs: Long = 30_000
    ): Result<JSONObject> {
        if (client == 0L) return Result.failure(IllegalStateException("TDLib sin arrancar"))
        val id = "gd-${extra.incrementAndGet()}"
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        return try {
            send(params + mapOf("@type" to method, "@extra" to id))
            val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: return Result.failure(IllegalStateException("Sin respuesta de Telegram"))
            if (result.optString("@type") == "error") {
                Result.failure(IllegalStateException(result.optString("message", "Error de Telegram")))
            } else {
                Result.success(result)
            }
        } finally {
            pending.remove(id)
        }
    }

    fun send(params: Map<String, Any?>) {
        if (client == 0L) return
        val json = JSONObject()
        for ((key, value) in params) {
            json.put(key, toJsonValue(value))
        }
        TdJson.send(client, json.toString().toByteArray(Charsets.UTF_8))
    }

    /** Convierte listas y mapas anidados a JSONArray/JSONObject. */
    private fun toJsonValue(value: Any?): Any? = when (value) {
        null -> JSONObject.NULL
        JSONObject.NULL -> JSONObject.NULL
        is JSONObject, is org.json.JSONArray -> value
        is Map<*, *> -> JSONObject().apply {
            for ((k, v) in value) {
                if (k != null) put(k.toString(), toJsonValue(v))
            }
        }
        is Collection<*> -> org.json.JSONArray(value.map { toJsonValue(it) })
        is Array<*> -> org.json.JSONArray(value.map { toJsonValue(it) })
        is Int, is Long, is Double, is Boolean, is String -> value
        else -> value.toString()
    }

    private fun handle(raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val type = json.optString("@type")
        if (type == "error") {
            Log.w(TAG, "TDLib error code=${json.optInt("code")} message=${json.optString("message")}")
        }
        val requestId = json.optString("@extra", "")
        if (requestId.isNotEmpty()) {
            pending.remove(requestId)?.complete(json)
            return
        }
        when (type) {
            "updateAuthorizationState" -> applyAuth(json.optJSONObject("authorization_state"))
            else -> _updates.tryEmit(json)
        }
    }

    private suspend fun receiveLoop() {
        while (currentCoroutineContext().isActive && client != 0L) {
            val bytes = try {
                TdJson.receive(client, 1.0)
            } catch (e: Throwable) {
                _auth.value = AuthState.Failed(e.message ?: "TDLib se detuvo")
                return
            }
            if (bytes != null) handle(String(bytes, Charsets.UTF_8))
        }
    }

    // ------------------------------------------------------------- autorización

    private fun applyAuth(state: JSONObject?) {
        val stateType = state?.optString("@type").orEmpty()
        Log.i(TAG, "auth=$stateType")
        when (stateType) {
            "authorizationStateWaitTdlibParameters" -> {
                val params = tdlibParameters
                if (params != null) {
                    send(params + mapOf("@type" to "setTdlibParameters"))
                } else {
                    _auth.value = AuthState.Failed("Faltan los datos de la aplicación")
                }
                _auth.value = AuthState.Starting
            }
            "authorizationStateWaitPhoneNumber" -> _auth.value = AuthState.WaitPhone
            "authorizationStateWaitCode" -> _auth.value = AuthState.WaitCode
            "authorizationStateWaitPassword" -> _auth.value = AuthState.WaitPassword
            "authorizationStateWaitOtherDeviceConfirmation" -> {
                _auth.value = AuthState.WaitQr(state?.optString("link").orEmpty())
            }
            "authorizationStateReady" -> {
                scope.launch { runCatching { configureAutoDownload() } }
                scope.launch { loadMe() }
            }
            // LoggingOut/Closing son transitorios: si se marcan como Closed
            // se dispara un reinicio en paralelo con el cierre en curso.
            "authorizationStateLoggingOut", "authorizationStateClosing" -> Unit
            "authorizationStateClosed" -> _auth.value = AuthState.Closed
            else -> Unit
        }
    }

    /**
     * La app pide las miniaturas y descargas explícitamente (bajo demanda).
     * Desactivar la auto-descarga de TDLib evita que fotos y archivos se
     * acumulen solos en `files/telegram/files` (varios GB con el tiempo).
     * Se reenvían los presets que devuelve TDLib para no depender de la
     * versión exacta de los campos de `autoDownloadSettings`.
     */
    private suspend fun configureAutoDownload() {
        val presets = request("getAutoDownloadSettingsPresets", timeoutMs = 15_000) ?: return
        val base = presets.optJSONObject("medium")
            ?: presets.optJSONObject("high")
            ?: presets.optJSONObject("low")
            ?: return
        val settings = JSONObject(base.toString()).apply {
            put("is_auto_download_enabled", false)
            put("max_photo_file_size", 0)
            put("max_video_file_size", 0L)
            put("max_other_file_size", 0L)
            if (has("preload_large_videos")) put("preload_large_videos", false)
            if (has("preload_next_audio")) put("preload_next_audio", false)
            if (has("preload_stories")) put("preload_stories", false)
        }
        for (type in listOf("networkTypeMobile", "networkTypeMobileRoaming", "networkTypeWiFi", "networkTypeOther")) {
            requestOrError(
                method = "setAutoDownloadSettings",
                params = mapOf(
                    "settings" to settings,
                    "type" to mapOf("@type" to type)
                ),
                timeoutMs = 10_000
            )
        }
    }

    private suspend fun loadMe() {
        val me = request("getMe") ?: run {
            _auth.value = AuthState.Failed("No se pudo leer la cuenta")
            return
        }
        val first = me.optString("first_name")
        val last = me.optString("last_name")
        val usernames = me.optJSONObject("usernames")
            ?.optJSONArray("active_usernames")
            ?.optString(0)
            ?.takeIf { it.isNotBlank() }
        _auth.value = AuthState.Ready(
            TgAccount(
                id = me.optLong("id"),
                name = listOf(first, last).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Cuenta" },
                username = usernames,
                phone = me.optString("phone_number").takeIf { it.isNotBlank() }
            )
        )
    }

    suspend fun submitPhone(phone: String): String? =
        requestOrError(
            "setAuthenticationPhoneNumber",
            mapOf(
                "phone_number" to phone,
                "settings" to mapOf(
                    "@type" to "phoneNumberAuthenticationSettings",
                    "allow_flash_call" to false,
                    "allow_missed_call" to false,
                    "is_current_phone_number" to false,
                    "has_unknown_phone_number" to false,
                    "allow_sms_retriever_api" to false
                )
            )
        ).exceptionOrNull()?.message

    suspend fun submitCode(code: String): String? =
        requestOrError("checkAuthenticationCode", mapOf("code" to code))
            .exceptionOrNull()?.message

    suspend fun submitPassword(password: String): String? =
        requestOrError("checkAuthenticationPassword", mapOf("password" to password))
            .exceptionOrNull()?.message

    suspend fun startQr(): String? =
        requestOrError("requestQrCodeAuthentication", mapOf("other_user_ids" to emptyArray<Long>()))
            .exceptionOrNull()?.message

    suspend fun logOut(): String? =
        requestOrError("logOut").exceptionOrNull()?.message

    /**
     * Cierra sesión y apaga TDLib por completo. Se usa al eliminar las
     * credenciales desde Ajustes: el siguiente arranque pide otra vez la API
     * (y el login) sin reutilizar la sesión anterior.
     */
    suspend fun logOutAndShutdown() {
        if (client == 0L) return
        runCatching { requestOrError("logOut", timeoutMs = 5_000) }
        closeInternal()
    }

    /** Cierra y vuelve a arrancar con la misma carpeta (tras un fallo). */
    fun restart(apiId: Int, apiHash: String) {
        val dir = lastDir ?: return
        scope.launch {
            closeInternal()
            start(apiId, apiHash, dir)
        }
    }

    private companion object {
        const val TAG = "TGPlusDrive"
    }
}
