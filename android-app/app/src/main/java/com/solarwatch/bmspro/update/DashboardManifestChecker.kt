package com.solarwatch.bmspro.update

import android.content.Context
import com.solarwatch.bmspro.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class RemoteDashboardManifest(
    val schemaVersion: Int,
    val webVersion: String,
    val minAndroidVersionCode: Int,
    val latestKnownAndroidVersionCode: Int,
    val latestKnownAndroidVersionName: String,
    val commitSha: String,
    val builtAtIso: String,
    val indexHtmlSha256: String
)

sealed class DashboardManifestCheckResult {
    data class Compatible(val manifest: RemoteDashboardManifest, val fromCache: Boolean) : DashboardManifestCheckResult()
    data class Incompatible(val reason: String, val fallbackCached: RemoteDashboardManifest?) : DashboardManifestCheckResult()
    data class OfflineFallback(val reason: String, val fallbackCached: RemoteDashboardManifest?) : DashboardManifestCheckResult()
}

/**
 * Compatibility checker for independently deployed Firebase Hosting dashboard manifests.
 *
 * Strictly preserves native architecture:
 * - Never converts the app into a WebView.
 * - BLE, gateway foreground service, Firebase Auth, battery telemetry, physical BMS commands,
 *   critical alarms, and Android notifications remain 100% native.
 * - If remote fetch fails or schema is incompatible, retains the last verified cached manifest.
 */
class DashboardManifestChecker(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "gigapowerbms_dashboard_manifest"
        private const val KEY_LAST_GOOD_JSON = "last_verified_manifest_json"
        private const val SUPPORTED_SCHEMA_VERSION = 1
        private const val TIMEOUT_MS = 8_000
    }

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun loadCachedManifest(): RemoteDashboardManifest? {
        val raw = prefs.getString(KEY_LAST_GOOD_JSON, null) ?: return null
        return runCatching { parseManifest(raw) }.getOrNull()
    }

    private fun parseManifest(rawJson: String): RemoteDashboardManifest {
        val obj = JSONObject(rawJson)
        return RemoteDashboardManifest(
            schemaVersion = obj.getInt("schemaVersion"),
            webVersion = obj.optString("webVersion", "1.0.0"),
            minAndroidVersionCode = obj.optInt("minAndroidVersionCode", 1),
            latestKnownAndroidVersionCode = obj.optInt("latestKnownAndroidVersionCode", 1),
            latestKnownAndroidVersionName = obj.optString("latestKnownAndroidVersionName", "1.0.0"),
            commitSha = obj.optString("commitSha", ""),
            builtAtIso = obj.optString("builtAtIso", ""),
            indexHtmlSha256 = obj.optString("indexHtmlSha256", "")
        )
    }

    suspend fun fetchAndValidate(
        manifestUrl: String = BuildConfig.DASHBOARD_MANIFEST_URL
    ): DashboardManifestCheckResult = withContext(Dispatchers.IO) {
        val cached = loadCachedManifest()
        val parsedUrl = runCatching { URL(manifestUrl) }.getOrNull()
        if (parsedUrl == null || !parsedUrl.protocol.equals("https", ignoreCase = true)) {
            return@withContext DashboardManifestCheckResult.OfflineFallback(
                reason = "Invalid or insecure dashboard manifest URL.",
                fallbackCached = cached
            )
        }

        var conn: HttpURLConnection? = null
        try {
            conn = (parsedUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-cache")
            }
            if (conn.responseCode !in 200..299) {
                return@withContext DashboardManifestCheckResult.OfflineFallback(
                    reason = "Manifest host returned HTTP ${conn.responseCode}.",
                    fallbackCached = cached
                )
            }
            val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val manifest = parseManifest(raw)

            if (manifest.schemaVersion != SUPPORTED_SCHEMA_VERSION) {
                return@withContext DashboardManifestCheckResult.Incompatible(
                    reason = "Unsupported remote manifest schema v${manifest.schemaVersion}.",
                    fallbackCached = cached
                )
            }
            if (manifest.minAndroidVersionCode > BuildConfig.VERSION_CODE) {
                return@withContext DashboardManifestCheckResult.Incompatible(
                    reason = "Remote dashboard requires Android versionCode >= ${manifest.minAndroidVersionCode}.",
                    fallbackCached = cached
                )
            }

            prefs.edit().putString(KEY_LAST_GOOD_JSON, raw).apply()
            DashboardManifestCheckResult.Compatible(manifest = manifest, fromCache = false)
        } catch (t: Throwable) {
            DashboardManifestCheckResult.OfflineFallback(
                reason = t.message ?: "Remote dashboard manifest unreachable.",
                fallbackCached = cached
            )
        } finally {
            conn?.disconnect()
        }
    }
}
