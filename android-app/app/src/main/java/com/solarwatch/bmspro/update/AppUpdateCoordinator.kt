package com.solarwatch.bmspro.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import com.solarwatch.bmspro.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

enum class UpdateCheckStatus {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    UNAVAILABLE,
    ERROR
}

enum class UpdateDownloadPhase {
    IDLE,
    DOWNLOADING,
    VERIFYING,
    READY_TO_INSTALL,
    INSTALLING,
    NEEDS_PERMISSION,
    CANCELLED,
    FAILED
}

data class AppUpdateUiState(
    val installedVersionName: String = BuildConfig.VERSION_NAME,
    val installedVersionCode: Int = BuildConfig.VERSION_CODE,
    val checkStatus: UpdateCheckStatus = UpdateCheckStatus.IDLE,
    val availableRelease: ReleaseUpdateInfo? = null,
    val latestKnownVersionName: String? = null,
    val latestKnownVersionCode: Int? = null,
    val latestPublishedAtIso: String? = null,
    val latestReleaseNotes: String? = null,
    val statusMessage: String = "Tap Check for Updates to query Firebase Hosting manifest.",
    val updateSourceLabel: String = AppUpdatePreferences.DEFAULT_UPDATE_SOURCE_LABEL,
    val lastDiagnosticSummary: String? = null,
    val downloadPhase: UpdateDownloadPhase = UpdateDownloadPhase.IDLE,
    val progressPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val verificationStatus: String = "Not yet downloaded",
    val installStatus: String = "Idle",
    val errorMessage: String? = null,
    val lastCheckedAtMs: Long = 0L,
    val lastSuccessfulCheckAtMs: Long = 0L,
    val autoCheckEnabled: Boolean = true,
    val bannerDismissedForVersionCode: Int = 0,
    val verifiedApkPath: String? = null,
    val verifiedSha256Hex: String? = null,
    val diagnosticRunning: Boolean = false,
    val diagnosticPassed: Boolean? = null,
    val diagnosticStatus: String? = null,
    val diagnosticReportText: String? = null
) {
    val shouldShowBanner: Boolean
        get() {
            val rel = availableRelease ?: return false
            if (downloadPhase == UpdateDownloadPhase.DOWNLOADING ||
                downloadPhase == UpdateDownloadPhase.VERIFYING ||
                downloadPhase == UpdateDownloadPhase.READY_TO_INSTALL ||
                downloadPhase == UpdateDownloadPhase.INSTALLING ||
                downloadPhase == UpdateDownloadPhase.NEEDS_PERMISSION
            ) {
                return true
            }
            return autoCheckEnabled && bannerDismissedForVersionCode != rel.versionCode
        }
}

/**
 * Shared singleton coordinator managing GitHub Releases update checks, downloads, verification,
 * and Android PackageInstaller handoff across Overview banner, Update Center UI, WorkManager,
 * and BroadcastReceiver callbacks.
 *
 * Strictly isolated from Firebase Auth, RTDB/Firestore, BLE, gateway, and alarm subsystems.
 */
class AppUpdateCoordinator private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = AppUpdatePreferences(appContext)
    private val manager = GitHubApkUpdateManager(appContext, prefs)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var activeCheckJob: Job? = null
    private var activeDownloadJob: Job? = null
    private var activeDiagnosticJob: Job? = null

    private val _state = MutableStateFlow(buildInitialState())
    val state: StateFlow<AppUpdateUiState> = _state.asStateFlow()

    private fun buildInitialState(): AppUpdateUiState {
        val autoEnabled = prefs.isAutoCheckEnabled()
        val lastChecked = prefs.getLastCheckedAtMs()
        val lastSuccess = prefs.getLastSuccessfulCheckAtMs()
        val lastSource = prefs.getLastUpdateSource()
        val lastDiag = prefs.getLastUpdateDiagnostic()
        val cachedLatest = prefs.loadCachedLatestMeta()
        val cached = prefs.loadCachedRelease()
        val validCached = cached?.takeIf {
            ReleaseMetadataParser.isNewerVersionCode(it.versionCode, BuildConfig.VERSION_CODE)
        }
        if (cached != null && validCached == null) {
            // App has already been upgraded past cached release — clean up stale APK cache only.
            prefs.clearCachedRelease()
            manager.cleanupCacheDir()
        }
        return if (validCached != null) {
            AppUpdateUiState(
                checkStatus = UpdateCheckStatus.UPDATE_AVAILABLE,
                availableRelease = validCached,
                latestKnownVersionName = validCached.versionName,
                latestKnownVersionCode = validCached.versionCode,
                latestPublishedAtIso = validCached.publishedAtIso,
                latestReleaseNotes = validCached.releaseNotes,
                statusMessage = "New update v${validCached.versionName} (code ${validCached.versionCode}) available.",
                updateSourceLabel = lastSource,
                lastDiagnosticSummary = lastDiag,
                lastCheckedAtMs = lastChecked,
                lastSuccessfulCheckAtMs = lastSuccess,
                autoCheckEnabled = autoEnabled
            )
        } else {
            AppUpdateUiState(
                checkStatus = if (lastSuccess > 0L) UpdateCheckStatus.UP_TO_DATE else UpdateCheckStatus.IDLE,
                latestKnownVersionName = cachedLatest?.versionName,
                latestKnownVersionCode = cachedLatest?.versionCode,
                latestPublishedAtIso = cachedLatest?.publishedAtIso,
                latestReleaseNotes = cachedLatest?.releaseNotes,
                statusMessage = if (lastSuccess > 0L) "No new version available." else "Not checked yet.",
                updateSourceLabel = lastSource,
                lastDiagnosticSummary = lastDiag,
                lastCheckedAtMs = lastChecked,
                lastSuccessfulCheckAtMs = lastSuccess,
                autoCheckEnabled = autoEnabled
            )
        }
    }

    fun setAutoCheckEnabled(enabled: Boolean) {
        prefs.setAutoCheckEnabled(enabled)
        _state.update { it.copy(autoCheckEnabled = enabled) }
        AppUpdateCheckWorker.syncSchedule(appContext, enabled)
    }

    fun dismissBannerForCurrentRelease() {
        val code = _state.value.availableRelease?.versionCode ?: return
        _state.update { it.copy(bannerDismissedForVersionCode = code) }
    }

    /**
     * Non-blocking update check safe to invoke from Application/Activity startup or manual button.
     * Automatic checks respect a 30-minute cooldown and skip when the user disabled auto checks.
     */
    fun checkForUpdates(manual: Boolean) {
        if (!manual && !prefs.isAutoCheckEnabled()) return
        val now = System.currentTimeMillis()
        if (!manual && now - prefs.getLastCheckedAtMs() < AppUpdatePreferences.AUTO_CHECK_COOLDOWN_MS) {
            return
        }
        if (activeCheckJob?.isActive == true) return

        activeCheckJob = scope.launch {
            performCheckInternal(manual = manual)
        }
    }

    /**
     * Suspend variant used directly by WorkManager so background work completes deterministically.
     */
    suspend fun checkForUpdatesBlocking(manual: Boolean = false): UpdateCheckResult {
        if (!manual && !prefs.isAutoCheckEnabled()) {
            return UpdateCheckResult.Unavailable("Automatic update checks are disabled.")
        }
        return performCheckInternal(manual = manual)
    }

    private suspend fun performCheckInternal(manual: Boolean): UpdateCheckResult {
        _state.update {
            it.copy(
                checkStatus = UpdateCheckStatus.CHECKING,
                statusMessage = "Checking Firebase Hosting update manifest…",
                errorMessage = if (manual) null else it.errorMessage
            )
        }

        val now = System.currentTimeMillis()
        val result = manager.checkLatestRelease()

        when (result) {
            is UpdateCheckResult.UpdateAvailable -> {
                val rel = result.release
                prefs.recordCheckAttempt(now, succeeded = true)
                prefs.saveCachedRelease(rel)
                prefs.setLastUpdateSource(result.sourceLabel)
                prefs.setLastUpdateDiagnostic(result.diagnosticDetail)
                _state.update { cur ->
                    val samePending = cur.availableRelease?.versionCode == rel.versionCode
                    cur.copy(
                        checkStatus = UpdateCheckStatus.UPDATE_AVAILABLE,
                        availableRelease = rel,
                        latestKnownVersionName = rel.versionName,
                        latestKnownVersionCode = rel.versionCode,
                        latestPublishedAtIso = rel.publishedAtIso,
                        latestReleaseNotes = rel.releaseNotes,
                        statusMessage = "NEW GIGAPOWERBMS UPDATE AVAILABLE: v${rel.versionName} (code ${rel.versionCode})",
                        updateSourceLabel = result.sourceLabel,
                        lastDiagnosticSummary = result.diagnosticDetail,
                        errorMessage = null,
                        lastCheckedAtMs = now,
                        lastSuccessfulCheckAtMs = now,
                        downloadPhase = if (samePending) cur.downloadPhase else UpdateDownloadPhase.IDLE,
                        verifiedApkPath = if (samePending) cur.verifiedApkPath else null,
                        verifiedSha256Hex = if (samePending) cur.verifiedSha256Hex else null
                    )
                }
            }

            is UpdateCheckResult.UpToDate -> {
                prefs.recordCheckAttempt(now, succeeded = true)
                prefs.clearCachedRelease()
                prefs.setLastUpdateSource(result.sourceLabel)
                prefs.setLastUpdateDiagnostic(result.diagnosticDetail)
                manager.cleanupCacheDir()
                _state.update {
                    it.copy(
                        checkStatus = UpdateCheckStatus.UP_TO_DATE,
                        availableRelease = null,
                        latestKnownVersionName = result.latestVersionName ?: result.installedVersionName,
                        latestKnownVersionCode = result.latestVersionCode ?: result.installedVersionCode,
                        latestPublishedAtIso = result.publishedAtIso,
                        latestReleaseNotes = result.releaseNotes,
                        statusMessage = "Up to date (v${result.installedVersionName}, code ${result.installedVersionCode}).",
                        updateSourceLabel = result.sourceLabel,
                        lastDiagnosticSummary = result.diagnosticDetail,
                        downloadPhase = UpdateDownloadPhase.IDLE,
                        progressPercent = 0,
                        downloadedBytes = 0L,
                        totalBytes = -1L,
                        verificationStatus = "No update pending",
                        installStatus = "Idle",
                        errorMessage = null,
                        lastCheckedAtMs = now,
                        lastSuccessfulCheckAtMs = now,
                        verifiedApkPath = null,
                        verifiedSha256Hex = null
                    )
                }
            }

            is UpdateCheckResult.Unavailable -> {
                prefs.recordCheckAttempt(now, succeeded = false)
                prefs.setLastUpdateSource(result.sourceLabel)
                prefs.setLastUpdateDiagnostic(result.diagnosticDetail)
                _state.update {
                    it.copy(
                        checkStatus = UpdateCheckStatus.UNAVAILABLE,
                        statusMessage = result.reason,
                        updateSourceLabel = result.sourceLabel,
                        lastDiagnosticSummary = result.diagnosticDetail,
                        errorMessage = result.reason,
                        lastCheckedAtMs = now
                    )
                }
            }

            is UpdateCheckResult.Error -> {
                prefs.recordCheckAttempt(now, succeeded = false)
                prefs.setLastUpdateSource(result.sourceLabel)
                prefs.setLastUpdateDiagnostic(result.diagnosticDetail)
                _state.update {
                    it.copy(
                        checkStatus = UpdateCheckStatus.ERROR,
                        statusMessage = "Update check failed.",
                        updateSourceLabel = result.sourceLabel,
                        lastDiagnosticSummary = result.diagnosticDetail,
                        errorMessage = result.message,
                        lastCheckedAtMs = now
                    )
                }
            }
        }
        return result
    }

    /**
     * One-click download, verify, and initiate Android installation confirmation when ready.
     */
    fun startDownloadAndInstall(onRequestPermission: () -> Unit) {
        val release = _state.value.availableRelease
        if (release == null) {
            checkForUpdates(manual = true)
            return
        }
        if (activeDownloadJob?.isActive == true) return

        // If the exact release APK is already verified on disk, proceed directly to installation.
        val existingPath = _state.value.verifiedApkPath
        if (!existingPath.isNullOrBlank()) {
            val existingFile = File(existingPath)
            if (existingFile.exists() && existingFile.length() > 0L) {
                initiateInstallation(existingFile, onRequestPermission)
                return
            }
        }

        activeDownloadJob = scope.launch {
            _state.update {
                it.copy(
                    downloadPhase = UpdateDownloadPhase.DOWNLOADING,
                    progressPercent = 0,
                    downloadedBytes = 0L,
                    totalBytes = release.apkSizeBytes,
                    verificationStatus = "Waiting for download completion…",
                    installStatus = "Preparing update…",
                    errorMessage = null
                )
            }

            try {
                val res = manager.downloadAndVerifyApk(
                    release = release,
                    onProgress = { progress ->
                        _state.update {
                            it.copy(
                                downloadPhase = UpdateDownloadPhase.DOWNLOADING,
                                progressPercent = progress.percent,
                                downloadedBytes = progress.downloadedBytes,
                                totalBytes = progress.totalBytes
                            )
                        }
                    },
                    onPhaseMessage = { msg ->
                        _state.update {
                            val isVerifying = msg.startsWith("Verifying", ignoreCase = true)
                            it.copy(
                                downloadPhase = if (isVerifying) UpdateDownloadPhase.VERIFYING else UpdateDownloadPhase.DOWNLOADING,
                                verificationStatus = msg
                            )
                        }
                    }
                )

                when (res) {
                    is UpdateDownloadResult.VerifiedReadyToInstall -> {
                        _state.update {
                            it.copy(
                                downloadPhase = UpdateDownloadPhase.READY_TO_INSTALL,
                                progressPercent = 100,
                                downloadedBytes = res.sizeBytes,
                                totalBytes = res.sizeBytes,
                                verificationStatus = "Verified: SHA-256, package, versionCode ${res.versionCode} & signing cert matched",
                                installStatus = "Ready to install",
                                errorMessage = null,
                                verifiedApkPath = res.apkFile.absolutePath,
                                verifiedSha256Hex = res.sha256Hex
                            )
                        }
                        withContext(Dispatchers.Main) {
                            initiateInstallation(res.apkFile, onRequestPermission)
                        }
                    }

                    is UpdateDownloadResult.Failed -> {
                        _state.update {
                            it.copy(
                                downloadPhase = UpdateDownloadPhase.FAILED,
                                verificationStatus = "Verification failed",
                                installStatus = "Update aborted",
                                errorMessage = res.reason,
                                verifiedApkPath = null,
                                verifiedSha256Hex = null
                            )
                        }
                    }
                }
            } catch (_: CancellationException) {
                _state.update {
                    it.copy(
                        downloadPhase = UpdateDownloadPhase.CANCELLED,
                        verificationStatus = "Cancelled",
                        installStatus = "Download cancelled",
                        errorMessage = null
                    )
                }
            }
        }
    }

    fun cancelDownload() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
    }

    /**
     * Runs the read-only Build 4 diagnostic verification (downloads v1.1.0+4 into a temporary cache
     * file, validates checksum, package identity, version metadata, and signing certificate, and
     * deletes the temp file without ever installing).
     */
    fun runBuild4Diagnostic() {
        if (activeDiagnosticJob?.isActive == true || activeDownloadJob?.isActive == true) return
        activeDiagnosticJob = scope.launch {
            _state.update {
                it.copy(
                    diagnosticRunning = true,
                    diagnosticPassed = null,
                    diagnosticStatus = "Starting Build 4 read-only diagnostic…",
                    diagnosticReportText = null
                )
            }
            try {
                val res = manager.runReadOnlyReleaseDiagnostic(
                    tagName = "v1.1.0+4",
                    onStatus = { status ->
                        _state.update { it.copy(diagnosticStatus = status) }
                    }
                )
                _state.update {
                    it.copy(
                        diagnosticRunning = false,
                        diagnosticPassed = res.allPassed,
                        diagnosticStatus = if (res.allPassed) {
                            "Build 4 diagnostic passed (no install attempted)"
                        } else {
                            "Build 4 diagnostic reported failure (no install attempted)"
                        },
                        diagnosticReportText = res.summaryText
                    )
                }
            } catch (_: CancellationException) {
                _state.update {
                    it.copy(
                        diagnosticRunning = false,
                        diagnosticPassed = null,
                        diagnosticStatus = "Diagnostic cancelled."
                    )
                }
            }
        }
    }

    fun clearDiagnosticReport() {
        if (activeDiagnosticJob?.isActive == true) return
        _state.update {
            it.copy(
                diagnosticPassed = null,
                diagnosticStatus = null,
                diagnosticReportText = null
            )
        }
    }

    fun retryInstallIfReady(onRequestPermission: () -> Unit) {
        val path = _state.value.verifiedApkPath
        if (!path.isNullOrBlank()) {
            val f = File(path)
            if (f.exists() && f.length() > 0L) {
                initiateInstallation(f, onRequestPermission)
                return
            }
        }
        startDownloadAndInstall(onRequestPermission)
    }

    fun buildInstallPermissionIntent(): Intent = manager.buildInstallUnknownAppsSettingsIntent()

    fun canRequestPackageInstalls(): Boolean = manager.canRequestPackageInstalls()

    private fun initiateInstallation(verifiedApkFile: File, onRequestPermission: () -> Unit) {
        if (!manager.canRequestPackageInstalls()) {
            _state.update {
                it.copy(
                    downloadPhase = UpdateDownloadPhase.NEEDS_PERMISSION,
                    installStatus = "Install permission required",
                    errorMessage = "Allow \"Install unknown apps\" for GIGAPOWERBMS to complete the update."
                )
            }
            onRequestPermission()
            return
        }

        _state.update {
            it.copy(
                downloadPhase = UpdateDownloadPhase.INSTALLING,
                installStatus = "Opening Android installer…",
                errorMessage = null
            )
        }

        scope.launch {
            val sessionStarted = tryInstallViaPackageInstaller(verifiedApkFile)
            if (!sessionStarted) {
                withContext(Dispatchers.Main) {
                    runCatching {
                        appContext.startActivity(manager.buildInstallApkIntent(verifiedApkFile))
                        _state.update {
                            it.copy(
                                installStatus = "Confirm installation in the Android system dialog.",
                                errorMessage = null
                            )
                        }
                    }.onFailure { err ->
                        _state.update {
                            it.copy(
                                downloadPhase = UpdateDownloadPhase.FAILED,
                                installStatus = "Installation failed",
                                errorMessage = "Unable to launch Android installer: ${err.message ?: "unknown error"}."
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Streams the verified APK into an Android PackageInstaller session so the OS displays
     * its standard user confirmation screen and reports exact success/cancel/failure callbacks
     * back to [AppUpdateInstallReceiver].
     */
    private fun tryInstallViaPackageInstaller(verifiedApkFile: File): Boolean {
        var session: PackageInstaller.Session? = null
        return try {
            val installer = appContext.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(appContext.packageName)
                setSize(verifiedApkFile.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
            }
            val sessionId = installer.createSession(params)
            session = installer.openSession(sessionId)

            FileInputStream(verifiedApkFile).use { input ->
                session.openWrite(ReleaseMetadataParser.OFFICIAL_APK_FILENAME, 0L, verifiedApkFile.length()).use { out ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                    }
                    session.fsync(out)
                }
            }

            val callbackIntent = Intent(appContext, AppUpdateInstallReceiver::class.java).apply {
                action = AppUpdateInstallReceiver.ACTION_INSTALL_STATUS
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                sessionId,
                callbackIntent,
                flags
            )

            session.commit(pendingIntent.intentSender)
            session.close()
            _state.update {
                it.copy(
                    downloadPhase = UpdateDownloadPhase.INSTALLING,
                    installStatus = "Waiting for Android installation confirmation…",
                    errorMessage = null
                )
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "PackageInstaller session failed, will fallback to FileProvider: ${t.message}")
            runCatching { session?.abandon() }
            runCatching { session?.close() }
            false
        }
    }

    internal fun onInstallResult(status: Int, message: String?) {
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                prefs.clearCachedRelease()
                manager.cleanupCacheDir()
                _state.update {
                    it.copy(
                        downloadPhase = UpdateDownloadPhase.IDLE,
                        installStatus = "Update installed successfully.",
                        errorMessage = null,
                        verifiedApkPath = null,
                        verifiedSha256Hex = null
                    )
                }
            }

            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                _state.update {
                    it.copy(
                        downloadPhase = UpdateDownloadPhase.CANCELLED,
                        installStatus = "Installation cancelled.",
                        errorMessage = "Installation was cancelled. You can tap Install Verified APK to retry."
                    )
                }
            }

            else -> {
                val friendly = when (status) {
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                        "Installation failed: APK is incompatible with this device or signing certificate."
                    PackageInstaller.STATUS_FAILURE_STORAGE ->
                        "Installation failed: insufficient storage space on this device."
                    PackageInstaller.STATUS_FAILURE_CONFLICT ->
                        "Installation failed: package signature or version conflicts with installed app."
                    PackageInstaller.STATUS_FAILURE_INVALID ->
                        "Installation failed: APK package is invalid or corrupted."
                    PackageInstaller.STATUS_FAILURE_BLOCKED ->
                        "Installation blocked by Android security policy or device settings."
                    else ->
                        "Installation failed${if (!message.isNullOrBlank()) ": $message" else "."}"
                }
                val shouldDiscardApk = status == PackageInstaller.STATUS_FAILURE_INVALID ||
                    status == PackageInstaller.STATUS_FAILURE_CONFLICT ||
                    status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE
                if (shouldDiscardApk) {
                    manager.cleanupCacheDir()
                }
                _state.update {
                    it.copy(
                        downloadPhase = UpdateDownloadPhase.FAILED,
                        installStatus = "Installation failed",
                        errorMessage = friendly,
                        verifiedApkPath = if (shouldDiscardApk) null else it.verifiedApkPath,
                        verifiedSha256Hex = if (shouldDiscardApk) null else it.verifiedSha256Hex
                    )
                }
            }
        }
    }

    internal fun markNotifiedVersion(versionCode: Int) {
        prefs.setLastNotifiedVersionCode(versionCode)
    }

    internal fun shouldPostNotificationFor(versionCode: Int): Boolean {
        return prefs.isAutoCheckEnabled() && versionCode > prefs.getLastNotifiedVersionCode()
    }

    companion object {
        private const val TAG = "AppUpdateCoordinator"

        @Volatile
        private var instance: AppUpdateCoordinator? = null

        fun getInstance(context: Context): AppUpdateCoordinator {
            return instance ?: synchronized(this) {
                instance ?: AppUpdateCoordinator(context.applicationContext).also { instance = it }
            }
        }
    }
}
