package com.tgplusdrive.app.update

import android.os.Build
import com.tgplusdrive.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/** Mismo contrato que `UpdateInfo` del PC (`src/shared/types.ts`). */
data class UpdateInfo(
    val current: String = BuildConfig.VERSION_NAME,
    val latest: String? = null,
    val hasUpdate: Boolean = false,
    val releaseUrl: String? = null,
    val downloadUrl: String? = null,
    val publishedAt: String? = null,
    val notes: String? = null,
    val error: String? = null
)

/**
 * Comprueba en GitHub Releases si hay una versión más nueva, igual que el PC
 * (`app:checkForUpdates`). Elige el APK de la ABI del teléfono y, si no existe,
 * el universal o la página del release.
 */
object UpdateChecker {
    private const val REPO_SLUG = "Jatniel611/TGPlusDrive"
    private const val RELEASES_URL = "https://github.com/$REPO_SLUG/releases"
    private const val CACHE_MS = 10 * 60 * 1000L

    @Volatile
    private var cache: Pair<Long, UpdateInfo>? = null

    suspend fun check(force: Boolean = false): UpdateInfo = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cached = cache
        if (!force && cached != null && now - cached.first < CACHE_MS) {
            return@withContext cached.second
        }
        val info = fetch()
        cache = now to info
        info
    }

    private data class Release(
        val tag: String,
        val htmlUrl: String,
        val body: String,
        val publishedAt: String?,
        val assets: List<Pair<String, String>>
    )

    private fun fetch(): UpdateInfo {
        val current = BuildConfig.VERSION_NAME
        var connection: HttpURLConnection? = null
        try {
            val url = URL("https://api.github.com/repos/$REPO_SLUG/releases?per_page=10")
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "TGPlusDrive-Android/$current")
            }
            val code = connection.responseCode
            if (code == 403 || code == 429) {
                return UpdateInfo(current = current, error = "GitHub limitó las comprobaciones. Inténtalo más tarde.")
            }
            if (code !in 200..299) {
                return UpdateInfo(current = current, error = "GitHub respondió $code.")
            }
            val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONArray(text)
            val usable = ArrayList<Release>()
            for (i in 0 until json.length()) {
                val item = json.optJSONObject(i) ?: continue
                if (item.optBoolean("draft", false)) continue
                val tag = item.optString("tag_name").trim()
                if (tag.isEmpty()) continue
                val assets = ArrayList<Pair<String, String>>()
                val assetArray = item.optJSONArray("assets")
                if (assetArray != null) {
                    for (j in 0 until assetArray.length()) {
                        val asset = assetArray.optJSONObject(j) ?: continue
                        val name = asset.optString("name").trim()
                        val download = asset.optString("browser_download_url").trim()
                        if (name.isNotEmpty() && download.isNotEmpty()) assets.add(name to download)
                    }
                }
                usable.add(
                    Release(
                        tag = tag.removePrefix("v").removePrefix("V"),
                        htmlUrl = item.optString("html_url").ifBlank { RELEASES_URL },
                        body = item.optString("body"),
                        publishedAt = item.optString("published_at").ifBlank { null },
                        assets = assets
                    )
                )
            }
            if (usable.isEmpty()) {
                return UpdateInfo(current = current, error = "No hay versiones publicadas todavía.")
            }
            val newest = usable.reduce { best, candidate ->
                if (isNewerVersion(candidate.tag, best.tag)) candidate else best
            }
            return UpdateInfo(
                current = current,
                latest = newest.tag,
                hasUpdate = isNewerVersion(newest.tag, current),
                releaseUrl = newest.htmlUrl,
                downloadUrl = pickDownloadAsset(newest.assets) ?: newest.htmlUrl,
                publishedAt = newest.publishedAt,
                notes = newest.body.take(1200).ifBlank { null }
            )
        } catch (err: Exception) {
            return UpdateInfo(
                current = current,
                error = err.message?.ifBlank { null } ?: "Sin conexión con GitHub."
            )
        } finally {
            connection?.disconnect()
        }
    }

    /** Prioriza el APK de la ABI del dispositivo; si no, el universal o cualquiera de Android. */
    private fun pickDownloadAsset(assets: List<Pair<String, String>>): String? {
        val abis = Build.SUPPORTED_ABIS ?: emptyArray()
        for (abi in abis) {
            assets.firstOrNull { (name, _) ->
                name.contains("android", ignoreCase = true) && name.endsWith("-$abi.apk", ignoreCase = true)
            }?.let { return it.second }
        }
        assets.firstOrNull { (name, _) ->
            name.contains("android", ignoreCase = true) && name.endsWith("-universal.apk", ignoreCase = true)
        }?.let { return it.second }
        return assets.firstOrNull { (name, _) ->
            name.contains("android", ignoreCase = true) && name.endsWith(".apk", ignoreCase = true)
        }?.second
    }

    private fun versionParts(version: String): List<Int> =
        version.replace(Regex("^[vV]"), "")
            .split(Regex("[.+-]"))
            .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }

    /** true si `candidate` es estrictamente más nueva que `current`. */
    private fun isNewerVersion(candidate: String, current: String): Boolean {
        val a = versionParts(candidate)
        val b = versionParts(current)
        val length = maxOf(a.size, b.size)
        for (i in 0 until length) {
            val left = a.getOrElse(i) { 0 }
            val right = b.getOrElse(i) { 0 }
            if (left > right) return true
            if (left < right) return false
        }
        return false
    }
}
