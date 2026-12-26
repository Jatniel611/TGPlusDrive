package com.tgplusdrive.app.telegram

/**
 * Enlace con TDLib por la interfaz `tdjson` (ver `cpp/tdjson_jni.cpp`).
 *
 * Todas las peticiones y respuestas son JSON en UTF-8. Se usan `ByteArray` y no
 * `String` porque los nombres de archivo pueden llevar emojis y la conversión
 * directa de JNI los rompe.
 */
internal object TdJson {
    init {
        System.loadLibrary("tdjsonjni")
    }

    external fun create(): Long

    external fun send(client: Long, request: ByteArray)

    external fun receive(client: Long, timeout: Double): ByteArray?

    external fun execute(client: Long, request: ByteArray): ByteArray?

    external fun destroy(client: Long)
}
