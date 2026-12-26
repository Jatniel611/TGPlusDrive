package com.tgplusdrive.app.telegram

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Guarda `api_id` y `api_hash` cifrados con el **Keystore de Android**.
 *
 * Es el equivalente a DPAPI en el PC: la clave privada no sale del dispositivo
 * y no se puede exportar. Nunca se escribe nada en el repositorio ni en texto
 * plano en el teléfono.
 */
class TdCredentials(context: Context) {

    private val prefs = context.getSharedPreferences("gd-api", Context.MODE_PRIVATE)

    fun save(apiId: Int, apiHash: String) {
        val payload = "$apiId:$apiHash"
        val encrypted = encrypt(payload)
        prefs.edit().putString(KEY, encrypted).apply()
    }

    /** Devuelve (api_id, api_hash) o `null` si no hay nada guardado. */
    fun load(): Pair<Int, String>? {
        val stored = prefs.getString(KEY, null) ?: return null
        val plain = runCatching { decrypt(stored) }.getOrNull() ?: return null
        val parts = plain.split(":", limit = 2)
        if (parts.size != 2) return null
        val id = parts[0].toIntOrNull() ?: return null
        return id to parts[1]
    }

    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    val hasCredentials: Boolean get() = load() != null

    /** Solo formas parciales para mostrar en Ajustes, nunca el hash completo. */
    data class Masked(val apiIdMasked: String, val apiHashMasked: String)

    fun masked(): Masked? {
        val (apiId, apiHash) = load() ?: return null
        val id = apiId.toString()
        val idMask = if (id.length <= 4) "••••" else id.take(4) + "•".repeat(minOf(6, id.length - 4))
        val hashMask = if (apiHash.length <= 8) {
            "••••••••"
        } else {
            apiHash.take(4) + "•".repeat(8) + apiHash.takeLast(4)
        }
        return Masked(idMask, hashMask)
    }

    // ------------------------------------------------------------------ cifrado

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val packed = ByteArray(iv.size + body.size)
        iv.copyInto(packed)
        body.copyInto(packed, iv.size)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val packed = Base64.decode(stored, Base64.NO_WRAP)
        val iv = packed.copyOfRange(0, IV_SIZE)
        val body = packed.copyOfRange(IV_SIZE, packed.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "gd-telegram-api"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val KEY = "credentials"
    }
}
