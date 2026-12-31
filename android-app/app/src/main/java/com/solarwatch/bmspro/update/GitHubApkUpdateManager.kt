package com.solarwatch.bmspro.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.solarwatch.bmspro.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.coroutineContext
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.SSLException

data class ReleaseUpdateInfo(
    val versionName: String,
    val versionCode: Int,
    val tagName: String,
    val releaseTitle: String,
    val releaseNotes: String,
    val publishedAtIso: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long = -1L,
    val sha256AssetUrl: String?,
    val sidecarSha256AssetUrl: String? = null,
    val expectedSha256: String? = null
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(
        val release: ReleaseUpdateInfo,
        val sourceLabel: String = AppUpdatePreferences.DEFAULT_UPDATE_SOURCE_LABEL,
        val diagnosticDetail: String? = null
    ) : UpdateCheckResult()
    data class UpToDate(
        val installedVersionName: String,
        val installedVersionCode: Int,
        val latestVersionName: String? = null,
        val latestVersionCode: Int? = null,
        val publishedAtIso: String? = null,
        val releaseNotes: String? = null,
        val sourceLabel: String = AppUpdatePreferences.DEFAULT_UPDATE_SOURCE_LABEL,
        val diagnosticDetail: String? = null
    ) : UpdateCheckResult()
    data class Unavailable(
        val reason: String,
        val sourceLabel: String = AppUpdatePreferences.DEFAULT_UPDATE_SOURCE_LABEL,
        val diagnosticDetail: String? = null
    ) : UpdateCheckResult()
    data class Error(
        val message: String,
        val sourceLabel: String = AppUpdatePreferences.DEFAULT_UPDATE_SOURCE_LABEL,
        val diagnosticDetail: String? = null
    ) : UpdateCheckResult()
}

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val percent: Int
)

sealed class UpdateDownloadResult {
    data class VerifiedReadyToInstall(
        val apkFile: File,
        val sha256Hex: String,
        val sizeBytes: Long,
        val versionCode: Int,
        val versionName: String
    ) : UpdateDownloadResult()
    data class Failed(val reason: String) : UpdateDownloadResult()
}

data class ReleaseDiagnosticResult(
    val allPassed: Boolean,
    val tagName: String,
    val checksumOk: Boolean,
    val packageOk: Boolean,
    val versionOk: Boolean,
    val certReport: CertVerificationReport?,
    val summaryText: String
)

/**
 * Pure-Kotlin helper containing release metadata parsing, security validation, and formatting.
 * Zero Android dependencies so every rule is unit-testable directly on the JVM.
 */
object ReleaseMetadataParser {
    const val OFFICIAL_REPO_SLUG = "sameernasir36859-wq/GIGAPOWERBMS"
    const val OFFICIAL_APK_FILENAME = "GIGAPOWERBMS.apk"
    const val CHECKSUMS_FILENAME = "SHA256SUMS.txt"
    const val SIDECAR_SHA256_FILENAME = "GIGAPOWERBMS.apk.sha256"
    const val MAX_APK_BYTES = 180L * 1024L * 1024L
    const val STORAGE_BUFFER_BYTES = 16L * 1024L * 1024L

    val ALLOWED_HOSTS: Set<String> = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    private val VERSION_CODE_BODY_REGEX = Regex("""versionCode\s*=\s*(\d+)""")
    private val TAG_CODE_REGEX = Regex("""\+([0-9]+)$""")
    private val SHA256_BODY_REGEX = Regex("""SHA-?256[`*\s:=]+([a-fA-F0-9]{64})\b""", RegexOption.IGNORE_CASE)
    private val SHA256_HEX_REGEX = Regex("""\b([a-fA-F0-9]{64})\b""")
    private val REPO_SLUG_REGEX = Regex("""^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$""")

    fun isOfficialRepoSlug(slug: String?): Boolean {
        val clean = slug?.trim().orEmpty()
        return REPO_SLUG_REGEX.matches(clean) && clean.equals(OFFICIAL_REPO_SLUG, ignoreCase = true)
    }

    fun isAllowedHttpsUrl(rawUrl: String?, requireOfficialRepoPathOnGitHub: Boolean = true): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        return try {
            val uri = URL(rawUrl.trim())
            if (!uri.protocol.equals("https", ignoreCase = true)) return false
            val host = uri.host.lowercase(Locale.US)
            if (host !in ALLOWED_HOSTS) return false
            if (requireOfficialRepoPathOnGitHub) {
                val path = uri.path.lowercase(Locale.US)
                when (host) {
                    "api.github.com" -> {
                        if (!path.startsWith("/repos/${OFFICIAL_REPO_SLUG.lowercase(Locale.US)}/")) {
                            return false
                        }
                    }
                    "github.com" -> {
                        if (!path.startsWith("/${OFFICIAL_REPO_SLUG.lowercase(Locale.US)}/releases/")) {
                            return false
                        }
                    }
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun isProductionRelease(isDraft: Boolean, isPrerelease: Boolean): Boolean {
        return !isDraft && !isPrerelease
    }

    fun extractVersionCode(tagName: String, releaseNotes: String): Int? {
        val fromBody = VERSION_CODE_BODY_REGEX.find(releaseNotes)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val fromTag = TAG_CODE_REGEX.find(tagName.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()
        // Reject contradictory metadata when both body and tag specify different positive codes.
        if (fromBody != null && fromBody > 0 && fromTag != null && fromTag > 0 && fromBody != fromTag) {
            return null
        }
        if (fromBody != null && fromBody > 0) return fromBody
        if (fromTag != null && fromTag > 0) return fromTag
        return null
    }

    fun extractVersionName(tagName: String, releaseTitle: String): String {
        val fromTag = tagName.trim().removePrefix("v").substringBefore("+").trim()
        if (fromTag.isNotEmpty()) return fromTag
        return releaseTitle.trim().ifEmpty { "Unknown" }
    }

    fun isNewerVersionCode(remoteVersionCode: Int, installedVersionCode: Int): Boolean {
        return remoteVersionCode > 0 && installedVersionCode > 0 && remoteVersionCode > installedVersionCode
    }

    fun extractSha256ForAsset(checksumText: String?, assetFileName: String = OFFICIAL_APK_FILENAME): String? {
        if (checksumText.isNullOrBlank()) return null
        val targetLower = assetFileName.lowercase(Locale.US)
        val lines = checksumText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        for (line in lines) {
            if (line.lowercase(Locale.US).contains(targetLower)) {
                val match = SHA256_HEX_REGEX.find(line)?.groupValues?.getOrNull(1)
                if (match != null) return match.lowercase(Locale.US)
            }
        }
        // Accept a bare single-hash sidecar file only when the entire line is a 64-hex SHA-256 digest.
        if (lines.size == 1 && lines.first().matches(Regex("^[a-fA-F0-9]{64}$"))) {
            return lines.first().lowercase(Locale.US)
        }
        return null
    }

    fun extractSha256FromReleaseBody(releaseNotes: String?): String? {
        if (releaseNotes.isNullOrBlank()) return null
        return SHA256_BODY_REGEX.find(releaseNotes)?.groupValues?.getOrNull(1)?.lowercase(Locale.US)
    }

    fun sanitizeApkFileName(versionName: String, versionCode: Int): String {
        val cleanName = versionName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "release" }
        return "GIGAPOWERBMS-v$cleanName-$versionCode.apk"
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "Unknown size"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            String.format(Locale.US, "%.1f MB", mb)
        } else {
            val kb = bytes / 1024.0
            String.format(Locale.US, "%.0f KB", kb)
        }
    }

    fun mapNetworkError(error: Throwable, contextLabel: String): String {
        return when (error) {
            is UnknownHostException -> "No internet connection. Unable to reach GitHub Releases."
            is ConnectException -> "No internet connection or GitHub API is unreachable."
            is SocketTimeoutException -> "GitHub API timed out while $contextLabel. Please retry."
            is InterruptedIOException -> "Connection interrupted while $contextLabel. Please retry."
            is SSLException -> "Secure HTTPS connection failed while $contextLabel."
            is SecurityException -> error.message ?: "Update security check blocked this request."
            else -> error.message?.takeIf { it.isNotBlank() } ?: "Unable to complete update ($contextLabel)."
        }
    }

    fun mapHttpStatusError(status: Int): String {
        return when (status) {
            403 -> "GitHub API rate limit reached (HTTP 403). Please try again later."
            404 -> "No published GIGAPOWERBMS release found on GitHub (HTTP 404)."
            429 -> "Too many requests to GitHub API (HTTP 429). Please retry shortly."
            in 500..599 -> "GitHub API is temporarily unavailable (HTTP $status). Please retry later."
            else -> "GitHub API returned an unexpected status (HTTP $status)."
        }
    }
}

sealed class ManifestParseResult {
    data class Valid(val release: ReleaseUpdateInfo) : ManifestParseResult()
    data class Invalid(val reason: String) : ManifestParseResult()
}

/**
 * Pure-Kotlin helper for the Firebase Hosting `android-update-manifest.json` primary update source
 * and GitHub Releases API rate-limit backoff calculations.
 *
 * Uses zero Android framework classes (including no `org.json.JSONObject`) so every validation rule
 * runs cleanly inside plain JVM JUnit 4 unit tests.
 */
object UpdateManifestParser {
    const val OFFICIAL_UPDATE_MANIFEST_URL =
        "https://gen-lang-client-0588372091.web.app/android-update-manifest.json"
    const val OFFICIAL_MANIFEST_HOST = "gen-lang-client-0588372091.web.app"
    const val OFFICIAL_MANIFEST_PATH = "/android-update-manifest.json"
    const val OFFICIAL_PACKAGE_NAME = "com.solarwatch.bmspro"
    const val EXPECTED_SCHEMA_VERSION = 1

    const val SOURCE_LABEL_MANIFEST = "Firebase Hosting Manifest (APK: GitHub Releases)"
    const val SOURCE_LABEL_GITHUB_FALLBACK = "GitHub Releases API (Fallback)"
    const val SOURCE_LABEL_GITHUB_CACHED_304 = "GitHub Releases API (Cached 304)"
    const val SOURCE_LABEL_GITHUB_BACKOFF = "GitHub Releases API (Rate-Limit Backoff)"

    const val MIN_BACKOFF_MS = 60_000L
    const val MAX_BACKOFF_MS = 24L * 60L * 60L * 1000L
    const val DEFAULT_BACKOFF_MS = 15L * 60L * 1000L

    private val SHA256_REGEX = Regex("^[a-f0-9]{64}$")
    private val SHA1_REGEX = Regex("^[a-f0-9]{40}$")

    fun isAllowedManifestUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        return try {
            val uri = URL(rawUrl.trim())
            uri.protocol.equals("https", ignoreCase = true) &&
                uri.host.equals(OFFICIAL_MANIFEST_HOST, ignoreCase = true) &&
                uri.path == OFFICIAL_MANIFEST_PATH &&
                uri.userInfo == null
        } catch (_: Throwable) {
            false
        }
    }

    fun isJsonContentType(contentType: String?): Boolean {
        if (contentType.isNullOrBlank()) return false
        val mediaType = contentType.substringBefore(';').trim().lowercase(Locale.US)
        return mediaType == "application/json" || mediaType.endsWith("+json")
    }

    private fun isOfficialGitHubReleaseDownloadUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        if (!ReleaseMetadataParser.isAllowedHttpsUrl(rawUrl, requireOfficialRepoPathOnGitHub = true)) {
            return false
        }
        return try {
            val uri = URL(rawUrl.trim())
            uri.host.equals("github.com", ignoreCase = true) &&
                uri.path.lowercase(Locale.US)
                    .startsWith("/${ReleaseMetadataParser.OFFICIAL_REPO_SLUG.lowercase(Locale.US)}/releases/download/")
        } catch (_: Throwable) {
            false
        }
    }

    fun parseManifestJson(
        rawJson: String,
        expectedPackage: String = OFFICIAL_PACKAGE_NAME
    ): ManifestParseResult {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith("{")) {
            return ManifestParseResult.Invalid("Manifest body is not a JSON object.")
        }

        val fields = try {
            SimpleJsonObjectParser(trimmed).parseObject()
        } catch (t: Throwable) {
            return ManifestParseResult.Invalid("Manifest JSON parse error: ${t.message ?: "malformed JSON"}.")
        }

        val schemaVersion = (fields["schemaVersion"] as? Number)?.toLong()
        if (schemaVersion != EXPECTED_SCHEMA_VERSION.toLong()) {
            return ManifestParseResult.Invalid("Unsupported manifest schemaVersion=$schemaVersion.")
        }

        val pkg = (fields["packageName"] as? String)?.trim()
        if (!pkg.isNullOrEmpty() && pkg != expectedPackage) {
            return ManifestParseResult.Invalid("Manifest packageName mismatch (expected $expectedPackage, got $pkg).")
        }

        val sourceRepo = (fields["sourceRepo"] as? String)?.trim()
        if (!sourceRepo.isNullOrEmpty() && !ReleaseMetadataParser.isOfficialRepoSlug(sourceRepo)) {
            return ManifestParseResult.Invalid("Manifest sourceRepo is not the official repository.")
        }

        val versionCodeLong = (fields["versionCode"] as? Number)?.toLong()
        val versionCodeDouble = (fields["versionCode"] as? Number)?.toDouble()
        if (versionCodeLong == null || versionCodeLong <= 0L || versionCodeLong > Int.MAX_VALUE.toLong() ||
            (versionCodeDouble != null && versionCodeDouble != versionCodeLong.toDouble())
        ) {
            return ManifestParseResult.Invalid("Manifest missing valid positive integer versionCode.")
        }
        val versionCode = versionCodeLong.toInt()

        val tagName = (fields["tagName"] as? String)?.trim().orEmpty()
        if (tagName.isEmpty()) {
            return ManifestParseResult.Invalid("Manifest missing tagName.")
        }

        val releaseTitle = (fields["releaseTitle"] as? String)?.trim().orEmpty().ifEmpty { tagName }
        val releaseNotes = (fields["releaseNotes"] as? String)?.trim().orEmpty()
        val publishedAtIso = (fields["publishedAtIso"] as? String)?.trim().orEmpty()
        val versionName = (fields["versionName"] as? String)?.trim().orEmpty()
            .ifEmpty { ReleaseMetadataParser.extractVersionName(tagName, releaseTitle) }

        val sha256 = (fields["sha256"] as? String)?.trim()?.lowercase(Locale.US).orEmpty()
        if (!SHA256_REGEX.matches(sha256)) {
            return ManifestParseResult.Invalid("Manifest missing valid 64-hex APK SHA-256 checksum.")
        }

        val apkDownloadUrl = (fields["apkDownloadUrl"] as? String)?.trim().orEmpty()
        if (!isOfficialGitHubReleaseDownloadUrl(apkDownloadUrl)) {
            return ManifestParseResult.Invalid("Manifest apkDownloadUrl is not an official HTTPS GitHub Releases download URL.")
        }

        val checksumsUrl = (fields["checksumsUrl"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        if (checksumsUrl != null && !isOfficialGitHubReleaseDownloadUrl(checksumsUrl)) {
            return ManifestParseResult.Invalid("Manifest checksumsUrl is not an official HTTPS GitHub Releases download URL.")
        }

        val sidecarUrl = (fields["sidecarSha256Url"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        if (sidecarUrl != null && !isOfficialGitHubReleaseDownloadUrl(sidecarUrl)) {
            return ManifestParseResult.Invalid("Manifest sidecarSha256Url is not an official HTTPS GitHub Releases download URL.")
        }

        val declaredCertSha256 = (fields["certSha256"] as? String)
            ?.replace(":", "")?.replace(" ", "")?.trim()?.lowercase(Locale.US)
        if (!declaredCertSha256.isNullOrEmpty()) {
            if (!SHA256_REGEX.matches(declaredCertSha256) ||
                !declaredCertSha256.equals(SigningCertificateVerifier.TRUSTED_ORIGINAL_CERT_SHA256, ignoreCase = true)
            ) {
                return ManifestParseResult.Invalid("Manifest signing certificate SHA-256 does not match pinned certificate.")
            }
        }

        val declaredCertSha1 = (fields["certSha1"] as? String)
            ?.replace(":", "")?.replace(" ", "")?.trim()?.lowercase(Locale.US)
        if (!declaredCertSha1.isNullOrEmpty()) {
            if (!SHA1_REGEX.matches(declaredCertSha1) ||
                !declaredCertSha1.equals(SigningCertificateVerifier.TRUSTED_ORIGINAL_CERT_SHA1, ignoreCase = true)
            ) {
                return ManifestParseResult.Invalid("Manifest signing certificate SHA-1 does not match pinned certificate.")
            }
        }

        val apkSizeBytes = (fields["apkSizeBytes"] as? Number)?.toLong()?.takeIf { it > 0L } ?: -1L

        return ManifestParseResult.Valid(
            ReleaseUpdateInfo(
                versionName = versionName,
                versionCode = versionCode,
                tagName = tagName,
                releaseTitle = releaseTitle,
                releaseNotes = releaseNotes,
                publishedAtIso = publishedAtIso,
                apkDownloadUrl = apkDownloadUrl,
                apkSizeBytes = apkSizeBytes,
                sha256AssetUrl = checksumsUrl ?: sidecarUrl,
                sidecarSha256AssetUrl = if (checksumsUrl != null) sidecarUrl else null,
                expectedSha256 = sha256
            )
        )
    }

    fun parseRateLimitResetMs(
        retryAfterHeader: String?,
        rateLimitResetHeader: String?,
        nowMs: Long,
        defaultBackoffMs: Long = DEFAULT_BACKOFF_MS
    ): Long {
        val retrySeconds = retryAfterHeader?.trim()?.toLongOrNull()
        if (retrySeconds != null && retrySeconds > 0L) {
            val deltaMs = (retrySeconds * 1000L).coerceIn(MIN_BACKOFF_MS, MAX_BACKOFF_MS)
            return nowMs + deltaMs
        }
        val resetEpochSeconds = rateLimitResetHeader?.trim()?.toLongOrNull()
        if (resetEpochSeconds != null && resetEpochSeconds > 0L) {
            val resetMs = resetEpochSeconds * 1000L
            if (resetMs > nowMs) {
                return (resetMs - nowMs).coerceIn(MIN_BACKOFF_MS, MAX_BACKOFF_MS) + nowMs
            }
        }
        return nowMs + defaultBackoffMs.coerceIn(MIN_BACKOFF_MS, MAX_BACKOFF_MS)
    }

    fun formatWaitDuration(remainingMs: Long): String {
        if (remainingMs < 60_000L) return "less than 1 min"
        val totalMinutes = (remainingMs + 59_999L) / 60_000L
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0L && minutes > 0L -> "$hours hr $minutes min"
            hours > 0L -> "$hours hr"
            else -> "$minutes min"
        }
    }

    /**
     * Minimal RFC 8259 recursive-descent parser returning top-level object key/value pairs.
     * Nested arrays/objects are parsed/skipped cleanly without failing on forward-compatible fields.
     */
    private class SimpleJsonObjectParser(private val src: String) {
        private var pos = 0

        fun parseObject(): Map<String, Any?> {
            skipWhitespace()
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                val ch = peek()
                if (ch == ',') {
                    pos++
                } else if (ch == '}') {
                    pos++
                    return map
                } else {
                    throw IllegalArgumentException("Expected ',' or '}' at index $pos")
                }
            }
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            return when (val ch = peek()) {
                '"' -> parseString()
                '{' -> parseObject()
                '[' -> parseArray()
                't' -> {
                    consumeLiteral("true")
                    true
                }
                'f' -> {
                    consumeLiteral("false")
                    false
                }
                'n' -> {
                    consumeLiteral("null")
                    null
                }
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char '$ch' at index $pos")
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                skipWhitespace()
                list.add(parseValue())
                skipWhitespace()
                val ch = peek()
                if (ch == ',') {
                    pos++
                } else if (ch == ']') {
                    pos++
                    return list
                } else {
                    throw IllegalArgumentException("Expected ',' or ']' at index $pos")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                if (c == '"') return sb.toString()
                if (c == '\\') {
                    if (pos >= src.length) throw IllegalArgumentException("Unterminated escape sequence")
                    when (val esc = src[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > src.length) throw IllegalArgumentException("Truncated \\u escape")
                            val hex = src.substring(pos, pos + 4)
                            sb.append(hex.toInt(16).toChar())
                            pos += 4
                        }
                        else -> throw IllegalArgumentException("Invalid escape \\$esc")
                    }
                } else {
                    sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated string literal")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (peek() == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) {
                token.toDouble()
            } else {
                token.toLongOrNull() ?: token.toDouble()
            }
        }

        private fun consumeLiteral(lit: String) {
            if (!src.startsWith(lit, pos)) {
                throw IllegalArgumentException("Expected '$lit' at index $pos")
            }
            pos += lit.length
        }

        private fun expect(ch: Char) {
            if (pos >= src.length || src[pos] != ch) {
                throw IllegalArgumentException("Expected '$ch' at index $pos")
            }
            pos++
        }

        private fun peek(): Char? = if (pos < src.length) src[pos] else null

        private fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }
    }
}

/**
 * Failure-isolated GIGAPOWERBMS APK Update Manager.
 *
 * Metadata strategy (prevents GitHub API HTTP 403 rate limits):
 * - Primary: Firebase Hosting `android-update-manifest.json` (served over HTTPS with JSON
 *   Content-Type enforcement so SPA HTML rewrites fail fast and safely).
 * - Fallback: Official GitHub Releases API ONLY when the Firebase manifest is unavailable,
 *   using conditional `ETag`/`If-None-Match` requests and persistent `Retry-After` /
 *   `X-RateLimit-Reset` backoff.
 *
 * Security & reliability guarantees:
 * - APK downloads remain strictly restricted to HTTPS official GitHub Releases assets.
 * - Rejects draft releases, prereleases, and malformed metadata.
 * - Compares Android versionCode numerically (never compares version names alphabetically).
 * - Requires a valid published SHA-256 checksum (`SHA256SUMS.txt`, `GIGAPOWERBMS.apk.sha256`, or release notes)
 *   and verifies the full downloaded APK digest before installation.
 * - Verifies downloaded byte completeness, available storage, package name, higher versionCode (prevents
 *   downgrades), and signing-certificate compatibility with the installed app.
 * - Confines temporary APK writes strictly inside `cacheDir/apk_updates/`.
 * - Never embeds GitHub tokens or modifies Firebase, BLE, gateway, or alarm state.
 */
class GitHubApkUpdateManager(
    private val context: Context,
    private val prefs: AppUpdatePreferences = AppUpdatePreferences(context)
) {

    companion object {
        private const val TAG = "GitHubApkUpdate"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 25_000
        const val UPDATES_SUBDIR = "apk_updates"
    }

    fun hasActiveNetwork(): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching false
            val network = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrDefault(false)
    }

    private fun openSafeConnection(
        rawUrl: String,
        accept: String
    ): HttpURLConnection {
        if (!ReleaseMetadataParser.isAllowedHttpsUrl(rawUrl, requireOfficialRepoPathOnGitHub = true)) {
            throw SecurityException("Blocked untrusted or non-HTTPS update URL.")
        }
        val conn = URL(rawUrl).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.setRequestProperty("Accept", accept)
        conn.setRequestProperty("User-Agent", "GIGAPOWERBMS-Android/${BuildConfig.VERSION_NAME}")
        conn.setRequestProperty("Cache-Control", "no-cache")
        return conn
    }

    private fun followGitHubRedirects(
        initialUrl: String,
        accept: String,
        maxHops: Int = 4
    ): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(maxHops) {
            val conn = openSafeConnection(currentUrl, accept = accept)
            val code = conn.responseCode
            if (code in 301..308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (!ReleaseMetadataParser.isAllowedHttpsUrl(location, requireOfficialRepoPathOnGitHub = true)) {
                    throw SecurityException("Update redirect rejected (unsupported host, repo, or scheme).")
                }
                currentUrl = location!!
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects while contacting GitHub Releases.")
    }

    private fun openManifestConnection(rawUrl: String): HttpURLConnection {
        if (!UpdateManifestParser.isAllowedManifestUrl(rawUrl)) {
            throw SecurityException("Blocked untrusted or non-HTTPS update manifest URL.")
        }
        val conn = URL(rawUrl).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("User-Agent", "GIGAPOWERBMS-Android/${BuildConfig.VERSION_NAME}")
        conn.setRequestProperty("Cache-Control", "no-cache")
        return conn
    }

    private fun openSafeConnectionWithHeaders(
        rawUrl: String,
        accept: String,
        ifNoneMatch: String? = null
    ): HttpURLConnection {
        val conn = openSafeConnection(rawUrl, accept = accept)
        if (!ifNoneMatch.isNullOrBlank()) {
            conn.setRequestProperty("If-None-Match", ifNoneMatch.trim())
        }
        return conn
    }

    private fun followGitHubRedirectsWithEtag(
        initialUrl: String,
        accept: String,
        ifNoneMatch: String?,
        maxHops: Int = 4
    ): HttpURLConnection {
        var currentUrl = initialUrl
        var sendEtag = ifNoneMatch
        repeat(maxHops) {
            val conn = openSafeConnectionWithHeaders(currentUrl, accept = accept, ifNoneMatch = sendEtag)
            sendEtag = null
            val code = conn.responseCode
            if (code in 301..308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (!ReleaseMetadataParser.isAllowedHttpsUrl(location, requireOfficialRepoPathOnGitHub = true)) {
                    throw SecurityException("Update redirect rejected (unsupported host, repo, or scheme).")
                }
                currentUrl = location!!
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects while contacting GitHub Releases.")
    }

    private sealed class ManifestFetchOutcome {
        data class Success(val release: ReleaseUpdateInfo, val diagnostic: String) : ManifestFetchOutcome()
        data class Failure(val diagnostic: String) : ManifestFetchOutcome()
    }

    private fun fetchFirebaseHostingManifest(): ManifestFetchOutcome {
        var conn: HttpURLConnection? = null
        return try {
            conn = openManifestConnection(UpdateManifestParser.OFFICIAL_UPDATE_MANIFEST_URL)
            val status = conn.responseCode
            val contentType = conn.contentType.orEmpty().ifBlank { "missing" }
            if (status !in 200..299) {
                val diag = "Manifest HTTP $status (Content-Type=$contentType)"
                Log.w(TAG, "Primary update source unavailable: $diag; will fallback to GitHub Releases API.")
                return ManifestFetchOutcome.Failure(diag)
            }
            if (!UpdateManifestParser.isJsonContentType(contentType)) {
                val hint = if (contentType.contains("html", ignoreCase = true)) " (SPA rewrite)" else ""
                val diag = "Manifest HTTP $status returned non-JSON Content-Type=$contentType$hint"
                Log.w(TAG, "Primary update source rejected: $diag; will fallback to GitHub Releases API.")
                return ManifestFetchOutcome.Failure(diag)
            }
            val bodyText = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            when (val parsed = UpdateManifestParser.parseManifestJson(bodyText, context.packageName)) {
                is ManifestParseResult.Valid -> {
                    val rel = parsed.release
                    val diag = "Manifest HTTP $status (JSON, v${rel.versionName} code ${rel.versionCode})"
                    Log.i(TAG, "Primary update source succeeded: $diag")
                    ManifestFetchOutcome.Success(rel, diag)
                }
                is ManifestParseResult.Invalid -> {
                    val diag = "Manifest HTTP $status invalid: ${parsed.reason}"
                    Log.w(TAG, "Primary update source rejected: $diag; will fallback to GitHub Releases API.")
                    ManifestFetchOutcome.Failure(diag)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val diag = "Manifest error: ${t.javaClass.simpleName}: ${t.message ?: "unreachable"}"
            Log.w(TAG, "Primary update source failed: $diag; will fallback to GitHub Releases API.")
            ManifestFetchOutcome.Failure(diag)
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun checkLatestRelease(
        repoSlug: String = BuildConfig.GITHUB_REPO.ifBlank { ReleaseMetadataParser.OFFICIAL_REPO_SLUG }
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        if (!hasActiveNetwork()) {
            return@withContext UpdateCheckResult.Error(
                message = "No internet connection. Connect to Wi-Fi or mobile data to check for updates.",
                sourceLabel = UpdateManifestParser.SOURCE_LABEL_MANIFEST,
                diagnosticDetail = "Offline (no validated active network)"
            )
        }
        if (!ReleaseMetadataParser.isOfficialRepoSlug(repoSlug)) {
            return@withContext UpdateCheckResult.Error(
                message = "Blocked update check: repository must be ${ReleaseMetadataParser.OFFICIAL_REPO_SLUG}.",
                sourceLabel = UpdateManifestParser.SOURCE_LABEL_MANIFEST,
                diagnosticDetail = "Blocked untrusted repository slug"
            )
        }

        // 1. Primary source: Firebase Hosting android-update-manifest.json (no GitHub API quota cost).
        val manifestOutcome = fetchFirebaseHostingManifest()
        if (manifestOutcome is ManifestFetchOutcome.Success) {
            val rel = manifestOutcome.release
            prefs.saveCachedLatestMeta(
                versionName = rel.versionName,
                versionCode = rel.versionCode,
                publishedAtIso = rel.publishedAtIso,
                releaseNotes = rel.releaseNotes
            )
            return@withContext if (!ReleaseMetadataParser.isNewerVersionCode(rel.versionCode, BuildConfig.VERSION_CODE)) {
                UpdateCheckResult.UpToDate(
                    installedVersionName = BuildConfig.VERSION_NAME,
                    installedVersionCode = BuildConfig.VERSION_CODE,
                    latestVersionName = rel.versionName,
                    latestVersionCode = rel.versionCode,
                    publishedAtIso = rel.publishedAtIso,
                    releaseNotes = rel.releaseNotes,
                    sourceLabel = UpdateManifestParser.SOURCE_LABEL_MANIFEST,
                    diagnosticDetail = manifestOutcome.diagnostic
                )
            } else {
                UpdateCheckResult.UpdateAvailable(
                    release = rel,
                    sourceLabel = UpdateManifestParser.SOURCE_LABEL_MANIFEST,
                    diagnosticDetail = manifestOutcome.diagnostic
                )
            }
        }

        val manifestFailure = (manifestOutcome as ManifestFetchOutcome.Failure).diagnostic

        // 2. Fallback source: GitHub Releases API (guarded by persistent rate-limit backoff + ETag).
        val nowMs = System.currentTimeMillis()
        val backoffUntil = prefs.getGitHubRateLimitUntilMs()
        if (backoffUntil > nowMs) {
            val waitText = UpdateManifestParser.formatWaitDuration(backoffUntil - nowMs)
            val diag = "$manifestFailure; GitHub fallback paused for $waitText (rate-limit backoff active)"
            Log.w(TAG, diag)
            return@withContext UpdateCheckResult.Error(
                message = "Firebase update manifest is not yet available, and GitHub API fallback is rate-limited. Retry in $waitText.",
                sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_BACKOFF,
                diagnosticDetail = diag
            )
        }

        val apiUrl = "https://api.github.com/repos/${ReleaseMetadataParser.OFFICIAL_REPO_SLUG}/releases/latest"
        val cachedEtag = prefs.getGitHubApiEtag()
        var conn: HttpURLConnection? = null
        try {
            conn = followGitHubRedirectsWithEtag(
                initialUrl = apiUrl,
                accept = "application/vnd.github+json",
                ifNoneMatch = cachedEtag
            )
            val status = conn.responseCode
            val contentType = conn.contentType.orEmpty().ifBlank { "missing" }
            val responseEtag = conn.getHeaderField("ETag")
            val rateRemaining = conn.getHeaderField("X-RateLimit-Remaining")
            val rateReset = conn.getHeaderField("X-RateLimit-Reset")
            val retryAfter = conn.getHeaderField("Retry-After")
            val apiMeta = "GitHub HTTP $status (Content-Type=$contentType, " +
                "etagSent=${cachedEtag != null}, etagReceived=${!responseEtag.isNullOrBlank()}, " +
                "rateRemaining=${rateRemaining ?: "n/a"}, rateReset=${rateReset ?: "n/a"}, retryAfter=${retryAfter ?: "n/a"})"

            if (status == HttpURLConnection.HTTP_NOT_MODIFIED) {
                prefs.clearGitHubRateLimitBackoff()
                val diag = "$manifestFailure; $apiMeta — 304 Not Modified"
                Log.i(TAG, "Update check fallback used cached state: $diag")
                val cachedRelease = prefs.loadCachedRelease()
                if (cachedRelease != null &&
                    ReleaseMetadataParser.isNewerVersionCode(cachedRelease.versionCode, BuildConfig.VERSION_CODE)
                ) {
                    return@withContext UpdateCheckResult.UpdateAvailable(
                        release = cachedRelease,
                        sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_CACHED_304,
                        diagnosticDetail = diag
                    )
                }
                val latestMeta = prefs.loadCachedLatestMeta()
                return@withContext UpdateCheckResult.UpToDate(
                    installedVersionName = BuildConfig.VERSION_NAME,
                    installedVersionCode = BuildConfig.VERSION_CODE,
                    latestVersionName = latestMeta?.versionName ?: BuildConfig.VERSION_NAME,
                    latestVersionCode = latestMeta?.versionCode ?: BuildConfig.VERSION_CODE,
                    publishedAtIso = latestMeta?.publishedAtIso,
                    releaseNotes = latestMeta?.releaseNotes,
                    sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_CACHED_304,
                    diagnosticDetail = diag
                )
            }

            if (status == HttpURLConnection.HTTP_FORBIDDEN || status == 429) {
                val resetUntil = UpdateManifestParser.parseRateLimitResetMs(
                    retryAfterHeader = retryAfter,
                    rateLimitResetHeader = rateReset,
                    nowMs = nowMs
                )
                prefs.setGitHubRateLimitUntilMs(resetUntil)
                val waitText = UpdateManifestParser.formatWaitDuration(resetUntil - nowMs)
                val diag = "$manifestFailure; $apiMeta — backoff set for $waitText"
                Log.w(TAG, diag)
                return@withContext UpdateCheckResult.Error(
                    message = "GitHub API rate limit reached (HTTP $status) while Firebase manifest was unavailable. Automatic fallback paused for $waitText.",
                    sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_BACKOFF,
                    diagnosticDetail = diag
                )
            }

            if (status == 404) {
                val diag = "$manifestFailure; $apiMeta"
                Log.w(TAG, diag)
                return@withContext UpdateCheckResult.Unavailable(
                    reason = ReleaseMetadataParser.mapHttpStatusError(status),
                    sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_FALLBACK,
                    diagnosticDetail = diag
                )
            }
            if (status !in 200..299) {
                val diag = "$manifestFailure; $apiMeta"
                Log.w(TAG, diag)
                return@withContext UpdateCheckResult.Error(
                    message = ReleaseMetadataParser.mapHttpStatusError(status),
                    sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_FALLBACK,
                    diagnosticDetail = diag
                )
            }

            prefs.clearGitHubRateLimitBackoff()
            if (!responseEtag.isNullOrBlank()) {
                prefs.setGitHubApiEtag(responseEtag)
            }
            val diag = "$manifestFailure; $apiMeta"
            Log.i(TAG, "Update check succeeded via GitHub fallback: $diag")

            val bodyText = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(bodyText)

            val isDraft = json.optBoolean("draft", false)
            val isPrerelease = json.optBoolean("prerelease", false)
            if (!ReleaseMetadataParser.isProductionRelease(isDraft, isPrerelease)) {
                return@withContext UpdateCheckResult.Unavailable(
                    reason = "Latest GitHub release is a draft or prerelease and was skipped for safety.",
                    sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_FALLBACK,
                    diagnosticDetail = diag
                )
            }

            val tagName = json.optString("tag_name", "").trim()
            val releaseTitle = json.optString("name", tagName).trim()
            val releaseNotes = json.optString("body", "").trim()
            val publishedAt = json.optString("published_at", "").trim()

            if (tagName.isEmpty()) {
                return@withContext UpdateCheckResult.Error(
                    message = "Malformed release metadata: missing tag_name.",
                    sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_FALLBACK,
                    diagnosticDetail = diag
                )
            }

            val assets = json.optJSONArray("assets")
            var apkUrl: String? = null
            var apkSize = -1L
            var checksumsTxtUrl: String? = null
            var sidecarShaUrl: String? = null

            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "").trim()
                    val url = asset.optString("browser_download_url", "").trim()
                    if (!ReleaseMetadataParser.isAllowedHttpsUrl(url, requireOfficialRepoPathOnGitHub = true)) {
                        continue
                    }
                    when {
                        name.equals(ReleaseMetadataParser.OFFICIAL_APK_FILENAME, ignoreCase = true) -> {
                            apkUrl = url
                            apkSize = asset.optLong("size", -1L)
                        }
                        name.equals(ReleaseMetadataParser.CHECKSUMS_FILENAME, ignoreCase = true) -> {
                            checksumsTxtUrl = url
                        }
                        name.equals(ReleaseMetadataParser.SIDECAR_SHA256_FILENAME, ignoreCase = true) -> {
                            sidecarShaUrl = url
                        }
                    }
                }
            }

            if (apkUrl == null) {
                return@withContext UpdateCheckResult.Unavailable(
                    reason = "Latest GitHub Release does not contain the official ${ReleaseMetadataParser.OFFICIAL_APK_FILENAME} asset.",
                    sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_FALLBACK,
                    diagnosticDetail = diag
                )
            }

            val remoteCode = ReleaseMetadataParser.extractVersionCode(tagName, releaseNotes)
                ?: return@withContext UpdateCheckResult.Error(
                    message = "Malformed release metadata: missing valid numeric versionCode.",
                    sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_FALLBACK,
                    diagnosticDetail = diag
                )

            val versionName = ReleaseMetadataParser.extractVersionName(tagName, releaseTitle)
            val bodySha = ReleaseMetadataParser.extractSha256FromReleaseBody(releaseNotes)
            prefs.saveCachedLatestMeta(
                versionName = versionName,
                versionCode = remoteCode,
                publishedAtIso = publishedAt,
                releaseNotes = releaseNotes
            )

            if (!ReleaseMetadataParser.isNewerVersionCode(remoteCode, BuildConfig.VERSION_CODE)) {
                return@withContext UpdateCheckResult.UpToDate(
                    installedVersionName = BuildConfig.VERSION_NAME,
                    installedVersionCode = BuildConfig.VERSION_CODE,
                    latestVersionName = versionName,
                    latestVersionCode = remoteCode,
                    publishedAtIso = publishedAt,
                    releaseNotes = releaseNotes,
                    sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_FALLBACK,
                    diagnosticDetail = diag
                )
            }

            UpdateCheckResult.UpdateAvailable(
                release = ReleaseUpdateInfo(
                    versionName = versionName,
                    versionCode = remoteCode,
                    tagName = tagName,
                    releaseTitle = releaseTitle,
                    releaseNotes = releaseNotes,
                    publishedAtIso = publishedAt,
                    apkDownloadUrl = apkUrl,
                    apkSizeBytes = apkSize,
                    sha256AssetUrl = checksumsTxtUrl ?: sidecarShaUrl,
                    sidecarSha256AssetUrl = if (checksumsTxtUrl != null) sidecarShaUrl else null,
                    expectedSha256 = bodySha
                ),
                sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_FALLBACK,
                diagnosticDetail = diag
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val diag = "$manifestFailure; GitHub fallback error: ${t.javaClass.simpleName}: ${t.message ?: "unknown"}"
            Log.w(TAG, diag)
            UpdateCheckResult.Error(
                message = ReleaseMetadataParser.mapNetworkError(t, "checking for updates"),
                sourceLabel = UpdateManifestParser.SOURCE_LABEL_GITHUB_FALLBACK,
                diagnosticDetail = diag
            )
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun downloadAndVerifyApk(
        release: ReleaseUpdateInfo,
        onProgress: ((DownloadProgress) -> Unit)? = null,
        onPhaseMessage: ((String) -> Unit)? = null
    ): UpdateDownloadResult = withContext(Dispatchers.IO) {
        if (!hasActiveNetwork()) {
            return@withContext UpdateDownloadResult.Failed(
                "No internet connection. Download cancelled."
            )
        }
        if (!ReleaseMetadataParser.isAllowedHttpsUrl(release.apkDownloadUrl, requireOfficialRepoPathOnGitHub = true)) {
            return@withContext UpdateDownloadResult.Failed(
                "Blocked APK download URL: not an official HTTPS GitHub release asset."
            )
        }
        if (!ReleaseMetadataParser.isNewerVersionCode(release.versionCode, BuildConfig.VERSION_CODE)) {
            return@withContext UpdateDownloadResult.Failed(
                "Refusing downgrade or same-version install (remote code ${release.versionCode} <= installed ${BuildConfig.VERSION_CODE})."
            )
        }

        val updatesDir = File(context.cacheDir, UPDATES_SUBDIR).apply { mkdirs() }
        val canonicalBase = updatesDir.canonicalPath + File.separator
        val safeFileName = ReleaseMetadataParser.sanitizeApkFileName(release.versionName, release.versionCode)
        val partFile = File(updatesDir, "$safeFileName.part")
        val verifyFile = File(updatesDir, "${safeFileName.removeSuffix(".apk")}.verify.apk")
        val targetFile = File(updatesDir, safeFileName)
        if (!partFile.canonicalPath.startsWith(canonicalBase) ||
            !verifyFile.canonicalPath.startsWith(canonicalBase) ||
            !targetFile.canonicalPath.startsWith(canonicalBase)
        ) {
            return@withContext UpdateDownloadResult.Failed("Invalid APK cache destination.")
        }

        onPhaseMessage?.invoke("Fetching SHA-256 release checksum…")
        val expectedSha = release.sha256AssetUrl?.let { fetchExpectedSha256(it) }
            ?: release.sidecarSha256AssetUrl?.let { fetchExpectedSha256(it) }
            ?: release.expectedSha256?.trim()?.lowercase(Locale.US)

        if (expectedSha.isNullOrBlank() || !expectedSha.matches(Regex("^[a-f0-9]{64}$"))) {
            return@withContext UpdateDownloadResult.Failed(
                "Invalid or missing SHA-256 checksum in release metadata. Refusing unverified APK installation."
            )
        }

        // Pre-check available storage before starting download.
        val estimatedSize = if (release.apkSizeBytes > 0L) release.apkSizeBytes else 16L * 1024L * 1024L
        if (updatesDir.usableSpace < estimatedSize + ReleaseMetadataParser.STORAGE_BUFFER_BYTES) {
            return@withContext UpdateDownloadResult.Failed(
                "Insufficient storage space to download and verify GIGAPOWERBMS.apk."
            )
        }

        var conn: HttpURLConnection? = null
        try {
            if (partFile.exists()) partFile.delete()
            if (verifyFile.exists()) verifyFile.delete()
            if (targetFile.exists()) targetFile.delete()

            onPhaseMessage?.invoke("Downloading ${ReleaseMetadataParser.OFFICIAL_APK_FILENAME}…")
            conn = followGitHubRedirects(
                initialUrl = release.apkDownloadUrl,
                accept = "application/octet-stream"
            )
            val status = conn.responseCode
            if (status !in 200..299) {
                return@withContext UpdateDownloadResult.Failed(
                    "APK download failed: ${ReleaseMetadataParser.mapHttpStatusError(status)}"
                )
            }

            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            if (totalBytes > ReleaseMetadataParser.MAX_APK_BYTES) {
                return@withContext UpdateDownloadResult.Failed("APK exceeds maximum permitted download size.")
            }
            if (totalBytes > 0L && updatesDir.usableSpace < totalBytes + ReleaseMetadataParser.STORAGE_BUFFER_BYTES) {
                return@withContext UpdateDownloadResult.Failed(
                    "Insufficient storage space (${ReleaseMetadataParser.formatBytes(totalBytes)} required)."
                )
            }

            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastReportedPct = -1
            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > ReleaseMetadataParser.MAX_APK_BYTES) {
                            throw IllegalStateException("Downloaded APK exceeded safety size limit.")
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        val pct = if (totalBytes > 0L) {
                            ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                        } else {
                            0
                        }
                        if (pct != lastReportedPct || downloaded == totalBytes) {
                            lastReportedPct = pct
                            onProgress?.invoke(DownloadProgress(downloaded, totalBytes, pct))
                        }
                    }
                    output.flush()
                }
            }

            if (downloaded <= 0L) {
                partFile.delete()
                return@withContext UpdateDownloadResult.Failed("Download interrupted: received empty APK file.")
            }
            if (totalBytes > 0L && downloaded != totalBytes) {
                partFile.delete()
                return@withContext UpdateDownloadResult.Failed(
                    "Download interrupted or incomplete (${ReleaseMetadataParser.formatBytes(downloaded)} of ${ReleaseMetadataParser.formatBytes(totalBytes)})."
                )
            }

            onPhaseMessage?.invoke("Verifying SHA-256 checksum, versionCode & signing certificate…")
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                partFile.delete()
                return@withContext UpdateDownloadResult.Failed(
                    "Invalid SHA-256 checksum: downloaded APK integrity check failed and file was discarded."
                )
            }

            // Rename from .part to a genuine .apk extension before invoking PackageManager, because
            // some Android 10-15 PackageParser implementations fail to extract signing certificates
            // from files without an .apk suffix.
            if (verifyFile.exists()) verifyFile.delete()
            if (!partFile.renameTo(verifyFile)) {
                partFile.copyTo(verifyFile, overwrite = true)
                partFile.delete()
            }

            val identityFailure = verifyApkIdentityVersionAndSignature(
                apkFile = verifyFile,
                expectedVersionCode = release.versionCode
            )
            if (identityFailure != null) {
                verifyFile.delete()
                return@withContext UpdateDownloadResult.Failed(identityFailure)
            }

            if (!verifyFile.renameTo(targetFile)) {
                verifyFile.copyTo(targetFile, overwrite = true)
                verifyFile.delete()
            }

            UpdateDownloadResult.VerifiedReadyToInstall(
                apkFile = targetFile,
                sha256Hex = actualSha,
                sizeBytes = downloaded,
                versionCode = release.versionCode,
                versionName = release.versionName
            )
        } catch (ce: CancellationException) {
            partFile.delete()
            verifyFile.delete()
            targetFile.delete()
            throw ce
        } catch (t: Throwable) {
            partFile.delete()
            verifyFile.delete()
            targetFile.delete()
            UpdateDownloadResult.Failed(ReleaseMetadataParser.mapNetworkError(t, "downloading update"))
        } finally {
            conn?.disconnect()
        }
    }

    private fun fetchExpectedSha256(url: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = followGitHubRedirects(url, accept = "text/plain")
            if (conn.responseCode !in 200..299) return null
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            ReleaseMetadataParser.extractSha256ForAsset(text, ReleaseMetadataParser.OFFICIAL_APK_FILENAME)
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Read-only diagnostic helper: downloads an official GitHub release APK (e.g. `v1.1.0+4`) into
     * an isolated temp file inside `cacheDir/apk_updates/`, runs full SHA-256 checksum, package
     * identity, version metadata, and signing-certificate verification, returns the full safe
     * [CertVerificationReport], and ALWAYS deletes the temporary APK.
     *
     * Never attempts installation and never alters or bypasses production OTA checks.
     */
    suspend fun runReadOnlyReleaseDiagnostic(
        tagName: String = "v1.1.0+4",
        onStatus: ((String) -> Unit)? = null
    ): ReleaseDiagnosticResult = withContext(Dispatchers.IO) {
        val cleanTag = tagName.trim()
        if (!cleanTag.matches(Regex("^[A-Za-z0-9._+-]+$"))) {
            return@withContext ReleaseDiagnosticResult(
                allPassed = false,
                tagName = cleanTag,
                checksumOk = false,
                packageOk = false,
                versionOk = false,
                certReport = null,
                summaryText = "Diagnostic aborted: invalid release tag '$cleanTag'."
            )
        }
        if (!hasActiveNetwork()) {
            return@withContext ReleaseDiagnosticResult(
                allPassed = false,
                tagName = cleanTag,
                checksumOk = false,
                packageOk = false,
                versionOk = false,
                certReport = null,
                summaryText = "Diagnostic aborted: no internet connection."
            )
        }

        val updatesDir = File(context.cacheDir, UPDATES_SUBDIR).apply { mkdirs() }
        val canonicalBase = updatesDir.canonicalPath + File.separator
        val diagFile = File(updatesDir, "diag-${System.currentTimeMillis()}.verify.apk")
        if (!diagFile.canonicalPath.startsWith(canonicalBase)) {
            return@withContext ReleaseDiagnosticResult(
                allPassed = false,
                tagName = cleanTag,
                checksumOk = false,
                packageOk = false,
                versionOk = false,
                certReport = null,
                summaryText = "Diagnostic aborted: invalid cache destination."
            )
        }

        val encodedTag = cleanTag.replace("+", "%2B")
        val apiUrl = "https://api.github.com/repos/${ReleaseMetadataParser.OFFICIAL_REPO_SLUG}/releases/tags/$encodedTag"
        var metaConn: HttpURLConnection? = null
        var apkConn: HttpURLConnection? = null
        try {
            onStatus?.invoke("Fetching $cleanTag release metadata…")
            metaConn = followGitHubRedirects(apiUrl, accept = "application/vnd.github+json")
            val metaStatus = metaConn.responseCode
            if (metaStatus !in 200..299) {
                return@withContext ReleaseDiagnosticResult(
                    allPassed = false,
                    tagName = cleanTag,
                    checksumOk = false,
                    packageOk = false,
                    versionOk = false,
                    certReport = null,
                    summaryText = "Diagnostic failed: ${ReleaseMetadataParser.mapHttpStatusError(metaStatus)}"
                )
            }

            val json = JSONObject(metaConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
            if (!ReleaseMetadataParser.isProductionRelease(json.optBoolean("draft", false), json.optBoolean("prerelease", false))) {
                return@withContext ReleaseDiagnosticResult(
                    allPassed = false,
                    tagName = cleanTag,
                    checksumOk = false,
                    packageOk = false,
                    versionOk = false,
                    certReport = null,
                    summaryText = "Diagnostic aborted: $cleanTag is a draft or prerelease."
                )
            }

            val releaseNotes = json.optString("body", "").trim()
            val expectedCode = ReleaseMetadataParser.extractVersionCode(cleanTag, releaseNotes)
            val assets = json.optJSONArray("assets")
            var apkUrl: String? = null
            var apkSize = -1L
            var checksumsTxtUrl: String? = null
            var sidecarShaUrl: String? = null

            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "").trim()
                    val url = asset.optString("browser_download_url", "").trim()
                    if (!ReleaseMetadataParser.isAllowedHttpsUrl(url, requireOfficialRepoPathOnGitHub = true)) continue
                    when {
                        name.equals(ReleaseMetadataParser.OFFICIAL_APK_FILENAME, ignoreCase = true) -> {
                            apkUrl = url
                            apkSize = asset.optLong("size", -1L)
                        }
                        name.equals(ReleaseMetadataParser.CHECKSUMS_FILENAME, ignoreCase = true) -> checksumsTxtUrl = url
                        name.equals(ReleaseMetadataParser.SIDECAR_SHA256_FILENAME, ignoreCase = true) -> sidecarShaUrl = url
                    }
                }
            }

            if (apkUrl == null) {
                return@withContext ReleaseDiagnosticResult(
                    allPassed = false,
                    tagName = cleanTag,
                    checksumOk = false,
                    packageOk = false,
                    versionOk = false,
                    certReport = null,
                    summaryText = "Diagnostic failed: $cleanTag does not contain ${ReleaseMetadataParser.OFFICIAL_APK_FILENAME}."
                )
            }

            onStatus?.invoke("Fetching $cleanTag SHA-256 checksum…")
            val expectedSha = checksumsTxtUrl?.let { fetchExpectedSha256(it) }
                ?: sidecarShaUrl?.let { fetchExpectedSha256(it) }
                ?: ReleaseMetadataParser.extractSha256FromReleaseBody(releaseNotes)

            if (expectedSha.isNullOrBlank() || !expectedSha.matches(Regex("^[a-f0-9]{64}$"))) {
                return@withContext ReleaseDiagnosticResult(
                    allPassed = false,
                    tagName = cleanTag,
                    checksumOk = false,
                    packageOk = false,
                    versionOk = false,
                    certReport = null,
                    summaryText = "Diagnostic failed: missing or invalid published SHA-256 checksum for $cleanTag."
                )
            }

            val estSize = if (apkSize > 0L) apkSize else 16L * 1024L * 1024L
            if (updatesDir.usableSpace < estSize + ReleaseMetadataParser.STORAGE_BUFFER_BYTES) {
                return@withContext ReleaseDiagnosticResult(
                    allPassed = false,
                    tagName = cleanTag,
                    checksumOk = false,
                    packageOk = false,
                    versionOk = false,
                    certReport = null,
                    summaryText = "Diagnostic aborted: insufficient storage space."
                )
            }

            onStatus?.invoke("Downloading $cleanTag APK for read-only verification…")
            apkConn = followGitHubRedirects(apkUrl, accept = "application/octet-stream")
            val apkStatus = apkConn.responseCode
            if (apkStatus !in 200..299) {
                return@withContext ReleaseDiagnosticResult(
                    allPassed = false,
                    tagName = cleanTag,
                    checksumOk = false,
                    packageOk = false,
                    versionOk = false,
                    certReport = null,
                    summaryText = "Diagnostic download failed: ${ReleaseMetadataParser.mapHttpStatusError(apkStatus)}"
                )
            }

            val totalBytes = apkConn.contentLengthLong.takeIf { it > 0L } ?: apkSize
            if (totalBytes > ReleaseMetadataParser.MAX_APK_BYTES) {
                return@withContext ReleaseDiagnosticResult(
                    allPassed = false,
                    tagName = cleanTag,
                    checksumOk = false,
                    packageOk = false,
                    versionOk = false,
                    certReport = null,
                    summaryText = "Diagnostic aborted: APK exceeds safety size limit."
                )
            }

            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastPct = -1
            apkConn.inputStream.use { input ->
                FileOutputStream(diagFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > ReleaseMetadataParser.MAX_APK_BYTES) {
                            throw IllegalStateException("Diagnostic APK exceeded safety size limit.")
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        val pct = if (totalBytes > 0L) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
                        if (pct != lastPct && (pct % 10 == 0 || downloaded == totalBytes)) {
                            lastPct = pct
                            onStatus?.invoke("Downloading $cleanTag… $pct%")
                        }
                    }
                    output.flush()
                }
            }

            onStatus?.invoke("Running checksum, identity, version & cert verification…")
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            val sizeOk = downloaded > 0L && (totalBytes <= 0L || downloaded == totalBytes)
            val checksumOk = sizeOk && actualSha.equals(expectedSha, ignoreCase = true)

            val pm = context.packageManager
            val archiveInfo = queryArchivePackageInfo(pm, diagFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                ?: queryArchivePackageInfo(pm, diagFile.absolutePath, 0)
            val installedInfo = queryInstalledPackageInfo(pm, context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)

            val actualPkg = archiveInfo?.packageName
            val packageOk = actualPkg == context.packageName

            val archiveCode = archiveInfo?.longVersionCode
            val installedCode = installedInfo?.longVersionCode
            val versionOk = archiveCode != null && (expectedCode == null || archiveCode == expectedCode.toLong())

            val certReport = if (archiveInfo != null && installedInfo != null) {
                val installedTrace = resolveInstalledCertTrace(pm, installedInfo)
                val archiveTrace = resolveArchiveCertTrace(pm, archiveInfo, diagFile)
                SigningCertificateVerifier.verifySignerDigestsDetailed(
                    installedTrace = installedTrace,
                    archiveTrace = archiveTrace
                )
            } else {
                null
            }

            val allPassed = checksumOk && packageOk && versionOk && (certReport?.isValid == true)
            val versionNote = when {
                archiveCode == null || installedCode == null -> "Unavailable"
                archiveCode == installedCode -> "same-version (install blocked by production OTA)"
                archiveCode < installedCode -> "older than installed (downgrade blocked)"
                else -> "newer than installed"
            }

            val reportText = buildString {
                append("BUILD 4 READ-ONLY DIAGNOSTIC — ").append(if (allPassed) "PASS" else "FAIL")
                append("\nInstall attempted: NO (temp APK deleted)")
                append("\nRelease Tag: ").append(cleanTag)
                append("\nBytes: ").append(downloaded).append(" / expected ").append(if (totalBytes > 0L) totalBytes else "unknown")
                append("\nSHA-256 Checksum: ").append(if (checksumOk) "PASS" else "FAIL")
                append("\n  Expected: ").append(expectedSha.lowercase(Locale.US))
                append("\n  Actual:   ").append(actualSha.lowercase(Locale.US))
                append("\nPackage Identity: ").append(if (packageOk) "PASS" else "FAIL")
                    .append(" (expected ").append(context.packageName)
                    .append(", got ").append(actualPkg ?: "null").append(")")
                append("\nVersion Metadata: ").append(if (versionOk) "PASS" else "FAIL")
                    .append(" (expectedCode=").append(expectedCode ?: "null")
                    .append(", archiveCode=").append(archiveCode ?: "null")
                    .append(", installedCode=").append(installedCode ?: "null")
                    .append(", ").append(versionNote).append(")")
                if (certReport != null) {
                    append("\n").append(SigningCertificateVerifier.formatDiagnosticReport(certReport))
                    val noteLine = certReport.userMessage?.lineSequence()
                        ?.firstOrNull { it.startsWith("Note:") }
                    if (!noteLine.isNullOrBlank()) {
                        append("\n").append(noteLine)
                    }
                } else {
                    append("\nCert Check: FAIL (unable to load PackageInfo for archive or installed app)")
                }
            }

            if (allPassed) {
                Log.i(TAG, reportText)
            } else {
                Log.w(TAG, reportText)
            }

            ReleaseDiagnosticResult(
                allPassed = allPassed,
                tagName = cleanTag,
                checksumOk = checksumOk,
                packageOk = packageOk,
                versionOk = versionOk,
                certReport = certReport,
                summaryText = reportText
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val msg = "Diagnostic error: ${ReleaseMetadataParser.mapNetworkError(t, "running Build 4 diagnostic")}"
            Log.w(TAG, msg)
            ReleaseDiagnosticResult(
                allPassed = false,
                tagName = cleanTag,
                checksumOk = false,
                packageOk = false,
                versionOk = false,
                certReport = null,
                summaryText = msg
            )
        } finally {
            metaConn?.disconnect()
            apkConn?.disconnect()
            runCatching { if (diagFile.exists()) diagFile.delete() }
        }
    }

    private fun verifyApkIdentityVersionAndSignature(
        apkFile: File,
        expectedVersionCode: Int
    ): String? {
        if (!apkFile.exists() || !apkFile.canRead()) {
            return "Unable to read downloaded APK for verification."
        }
        val pm = context.packageManager
        val archiveInfo = queryArchivePackageInfo(pm, apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: queryArchivePackageInfo(pm, apkFile.absolutePath, 0)
            ?: return "Downloaded file is not a valid Android APK package."

        if (archiveInfo.packageName != context.packageName) {
            return "Incorrect package identity: expected ${context.packageName}, got ${archiveInfo.packageName}."
        }

        val installedInfo = queryInstalledPackageInfo(pm, context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return "Unable to inspect installed application metadata."

        val installedVersionCode = installedInfo.longVersionCode
        val archiveVersionCode = archiveInfo.longVersionCode
        if (archiveVersionCode <= installedVersionCode) {
            return "Downgrade or duplicate blocked: APK versionCode $archiveVersionCode is not newer than installed $installedVersionCode."
        }
        if (archiveVersionCode != expectedVersionCode.toLong()) {
            return "APK versionCode mismatch: release metadata specified $expectedVersionCode, APK contains $archiveVersionCode."
        }

        val installedTrace = resolveInstalledCertTrace(pm, installedInfo)
        val archiveTrace = resolveArchiveCertTrace(pm, archiveInfo, apkFile)

        val report = SigningCertificateVerifier.verifySignerDigestsDetailed(
            installedTrace = installedTrace,
            archiveTrace = archiveTrace
        )

        if (report.isValid) {
            Log.i(
                TAG,
                "APK signing verification PASSED. pinnedSha256=${report.pinnedSha256} " +
                    "pinnedSha1=${report.pinnedSha1} " +
                    "installedSource=${installedTrace.sourceMethod} " +
                    "archiveSource=${archiveTrace.sourceMethod} " +
                    "v2v3Tried=${archiveTrace.v2v3FallbackAttempted}"
            )
            return null
        }

        Log.w(
            TAG,
            "APK signing verification FAILED [stage=${report.failureStage}]:\n${report.userMessage}"
        )
        return report.userMessage
    }

    private data class PackageInfoExtraction(
        val digests: Set<CertificateDigest>,
        val sourceMethod: String,
        val hasMultipleSigners: Boolean?
    )

    private fun resolveInstalledCertTrace(
        pm: PackageManager,
        primaryInfo: PackageInfo
    ): CertExtractionTrace {
        val fromPrimary = extractCertDigestsFromPackageInfo(primaryInfo, "GET_SIGNING_CERTIFICATES")
        if (fromPrimary.digests.isNotEmpty()) {
            return CertExtractionTrace(
                label = "Installed",
                digests = fromPrimary.digests,
                pmQuerySucceeded = true,
                sourceMethod = fromPrimary.sourceMethod,
                hasMultipleSigners = fromPrimary.hasMultipleSigners
            )
        }

        // Separate legacy GET_SIGNATURES query (avoids OEM flag-combination bugs).
        @Suppress("DEPRECATION")
        val legacyInfo = queryInstalledPackageInfo(pm, context.packageName, PackageManager.GET_SIGNATURES)
        if (legacyInfo != null) {
            val fromLegacy = extractCertDigestsFromPackageInfo(legacyInfo, "GET_SIGNATURES")
            if (fromLegacy.digests.isNotEmpty()) {
                return CertExtractionTrace(
                    label = "Installed",
                    digests = fromLegacy.digests,
                    pmQuerySucceeded = true,
                    sourceMethod = fromLegacy.sourceMethod,
                    hasMultipleSigners = fromPrimary.hasMultipleSigners
                )
            }
        }

        // Final cryptographic fallback against the installed base APK itself.
        val sourceApk = context.applicationInfo?.sourceDir?.takeIf { it.isNotBlank() }?.let { File(it) }
        val fallback = sourceApk?.let {
            SigningCertificateVerifier.extractVerifiedSignerCertsFromApkDetailed(it, Build.VERSION.SDK_INT)
        } ?: ApkBlockVerificationResult(emptyList(), "none", "source_apk_unavailable")
        val fallbackDigests = fallback.certs
            .map { der -> SigningCertificateVerifier.digestCertificateDer(der) }
            .toSet()

        return CertExtractionTrace(
            label = "Installed",
            digests = fallbackDigests,
            pmQuerySucceeded = legacyInfo != null,
            sourceMethod = if (fallbackDigests.isNotEmpty()) "v2v3Fallback:${fallback.schemeUsed}" else "none",
            hasMultipleSigners = fromPrimary.hasMultipleSigners,
            v2v3FallbackAttempted = true,
            v2v3FallbackResult = fallback.detail
        )
    }

    private fun resolveArchiveCertTrace(
        pm: PackageManager,
        primaryInfo: PackageInfo,
        apkFile: File
    ): CertExtractionTrace {
        val fromPrimary = extractCertDigestsFromPackageInfo(primaryInfo, "GET_SIGNING_CERTIFICATES")
        if (fromPrimary.digests.isNotEmpty()) {
            return CertExtractionTrace(
                label = "Archive",
                digests = fromPrimary.digests,
                pmQuerySucceeded = true,
                sourceMethod = fromPrimary.sourceMethod,
                hasMultipleSigners = fromPrimary.hasMultipleSigners
            )
        }

        // Separate legacy GET_SIGNATURES query for Android 10-15 ROMs where getPackageArchiveInfo
        // leaves signingInfo null when queried only with GET_SIGNING_CERTIFICATES.
        @Suppress("DEPRECATION")
        val legacyInfo = queryArchivePackageInfo(pm, apkFile.absolutePath, PackageManager.GET_SIGNATURES)
        if (legacyInfo != null) {
            val fromLegacy = extractCertDigestsFromPackageInfo(legacyInfo, "GET_SIGNATURES")
            if (fromLegacy.digests.isNotEmpty()) {
                return CertExtractionTrace(
                    label = "Archive",
                    digests = fromLegacy.digests,
                    pmQuerySucceeded = true,
                    sourceMethod = fromLegacy.sourceMethod,
                    hasMultipleSigners = fromPrimary.hasMultipleSigners
                )
            }
        }

        // Cryptographically verify APK Signature Scheme v3/v2 block directly (no unverified trust).
        val fallback = SigningCertificateVerifier.extractVerifiedSignerCertsFromApkDetailed(
            apkFile = apkFile,
            runtimeSdkInt = Build.VERSION.SDK_INT
        )
        val fallbackDigests = fallback.certs
            .map { der -> SigningCertificateVerifier.digestCertificateDer(der) }
            .toSet()

        return CertExtractionTrace(
            label = "Archive",
            digests = fallbackDigests,
            pmQuerySucceeded = legacyInfo != null,
            sourceMethod = if (fallbackDigests.isNotEmpty()) "v2v3Fallback:${fallback.schemeUsed}" else "none",
            hasMultipleSigners = fromPrimary.hasMultipleSigners,
            v2v3FallbackAttempted = true,
            v2v3FallbackResult = fallback.detail
        )
    }

    private fun extractCertDigestsFromPackageInfo(
        info: PackageInfo,
        queryLabel: String
    ): PackageInfoExtraction {
        val signingInfo = info.signingInfo
        if (signingInfo != null) {
            val isMulti = signingInfo.hasMultipleSigners()
            val activeSigners = signingInfo.apkContentsSigners
            val historySigners = if (!isMulti) signingInfo.signingCertificateHistory else null

            val (chosenSigners, chosenField) = when {
                isMulti -> activeSigners to "$queryLabel:apkContentsSigners"
                !activeSigners.isNullOrEmpty() -> activeSigners to "$queryLabel:apkContentsSigners"
                !historySigners.isNullOrEmpty() -> arrayOf(historySigners.last()) to "$queryLabel:signingCertificateHistory"
                else -> null to "$queryLabel:signingInfoEmpty"
            }

            val digests = chosenSigners
                ?.mapNotNull { sig ->
                    runCatching { SigningCertificateVerifier.digestCertificateDer(sig.toByteArray()) }.getOrNull()
                }
                ?.toSet()
                .orEmpty()
            if (digests.isNotEmpty()) {
                return PackageInfoExtraction(
                    digests = digests,
                    sourceMethod = chosenField,
                    hasMultipleSigners = isMulti
                )
            }
        }

        @Suppress("DEPRECATION")
        val legacyDigests = info.signatures
            ?.mapNotNull { sig ->
                runCatching { SigningCertificateVerifier.digestCertificateDer(sig.toByteArray()) }.getOrNull()
            }
            ?.toSet()
            .orEmpty()

        return PackageInfoExtraction(
            digests = legacyDigests,
            sourceMethod = if (legacyDigests.isNotEmpty()) "$queryLabel:signatures" else "$queryLabel:empty",
            hasMultipleSigners = signingInfo?.hasMultipleSigners()
        )
    }

    private fun queryArchivePackageInfo(
        pm: PackageManager,
        apkPath: String,
        flags: Int
    ): PackageInfo? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(apkPath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkPath, flags)
            }
        }.getOrNull()
    }

    private fun queryInstalledPackageInfo(
        pm: PackageManager,
        packageName: String,
        flags: Int
    ): PackageInfo? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, flags)
            }
        }.getOrNull()
    }

    fun cleanupCacheDir(keepFileName: String? = null) {
        runCatching {
            val dir = File(context.cacheDir, UPDATES_SUBDIR)
            if (!dir.exists()) return
            dir.listFiles()?.forEach { file ->
                if (keepFileName == null || file.name != keepFileName) {
                    file.delete()
                }
            }
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return context.packageManager.canRequestPackageInstalls()
    }

    fun buildInstallUnknownAppsSettingsIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun buildInstallApkIntent(verifiedApkFile: File): Intent {
        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            verifiedApkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
