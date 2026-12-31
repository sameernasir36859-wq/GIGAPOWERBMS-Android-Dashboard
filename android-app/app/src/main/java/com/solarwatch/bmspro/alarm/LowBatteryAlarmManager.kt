package com.solarwatch.bmspro.alarm

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.solarwatch.bmspro.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

data class LowBatteryAlarmConfig(
    val enabled: Boolean = true,
    val thresholdSoc: Int = DEFAULT_THRESHOLD_SOC,
    val rearmAboveSoc: Int = DEFAULT_REARM_ABOVE_SOC,
    val soundEnabled: Boolean = true,
    val vibrationEnabled: Boolean = true,
    val updatedAtMs: Long = 0L
) {
    companion object {
        const val DEFAULT_THRESHOLD_SOC = 60
        const val DEFAULT_REARM_ABOVE_SOC = 62

        fun normalized(
            enabled: Boolean = true,
            thresholdSoc: Int = DEFAULT_THRESHOLD_SOC,
            rearmAboveSoc: Int = DEFAULT_REARM_ABOVE_SOC,
            soundEnabled: Boolean = true,
            vibrationEnabled: Boolean = true,
            updatedAtMs: Long = 0L
        ): LowBatteryAlarmConfig {
            val safeThreshold = thresholdSoc.coerceIn(1, 99)
            val safeRearm = rearmAboveSoc.coerceIn(safeThreshold, 100)
            return LowBatteryAlarmConfig(
                enabled = enabled,
                thresholdSoc = safeThreshold,
                rearmAboveSoc = safeRearm,
                soundEnabled = soundEnabled,
                vibrationEnabled = vibrationEnabled,
                updatedAtMs = updatedAtMs.coerceAtLeast(0L)
            )
        }
    }
}

data class LowBatteryAlarmState(
    val triggered: Boolean = false,
    val lastEventId: String = "",
    val lastTriggeredSoc: Int? = null,
    val lastTriggeredAtMs: Long = 0L,
    val lastTriggeredSource: String = "",
    val lastRearmedAtMs: Long = 0L,
    val acknowledged: Boolean = false,
    val lastAcknowledgedAtMs: Long = 0L
)

data class AlarmVolumeInfo(
    val streamVolume: Int,
    val streamMaxVolume: Int,
    val isMutedOrZero: Boolean,
    val isLowVolume: Boolean,
    val dndActive: Boolean,
    val dndPolicyAccessGranted: Boolean,
    val guidanceText: String
)

enum class AlarmEvaluationAction {
    NONE,
    TRIGGER,
    REARM
}

data class AlarmEvaluationResult(
    val action: AlarmEvaluationAction,
    val reason: String,
    val socPercent: Int? = null,
    val nextState: LowBatteryAlarmState
)

/**
 * Pure JVM-testable low-battery alarm evaluation logic shared by Android service and unit tests.
 *
 * Strict guarantees:
 * - Only accepts genuine hardware BLE frames (rejects demo/simulated/unverified sources).
 * - Rejects stale frames older than [MAX_TELEMETRY_AGE_MS] or clock-skewed future frames.
 * - Rejects out-of-range SOC (< 0 or > 100).
 * - Triggers strictly once when SOC <= thresholdSoc while armed.
 * - Holds inside hysteresis band (thresholdSoc < SOC <= rearmAboveSoc) without re-triggering or re-arming.
 * - Re-arms strictly when SOC > rearmAboveSoc with valid fresh telemetry.
 */
object LowBatteryAlarmEvaluator {
    const val MAX_TELEMETRY_AGE_MS = 60_000L
    const val MAX_FUTURE_SKEW_MS = 30_000L

    fun evaluate(
        config: LowBatteryAlarmConfig,
        currentState: LowBatteryAlarmState,
        socPercent: Int?,
        frameTimestampWallMs: Long?,
        nowWallMs: Long,
        sourceIsHardwareBle: Boolean,
        bleConnected: Boolean,
        expectedOwnerUid: String? = null,
        actualOwnerUid: String? = null,
        eventIdFactory: () -> String = { "low_android_${nowWallMs}_${socPercent ?: -1}" }
    ): AlarmEvaluationResult {
        val safeConfig = LowBatteryAlarmConfig.normalized(
            enabled = config.enabled,
            thresholdSoc = config.thresholdSoc,
            rearmAboveSoc = config.rearmAboveSoc,
            soundEnabled = config.soundEnabled,
            vibrationEnabled = config.vibrationEnabled,
            updatedAtMs = config.updatedAtMs
        )

        if (!bleConnected) {
            return AlarmEvaluationResult(AlarmEvaluationAction.NONE, "ble_disconnected", socPercent, currentState)
        }
        if (!sourceIsHardwareBle) {
            return AlarmEvaluationResult(AlarmEvaluationAction.NONE, "non_hardware_source", socPercent, currentState)
        }
        if (expectedOwnerUid != null && expectedOwnerUid != actualOwnerUid) {
            return AlarmEvaluationResult(AlarmEvaluationAction.NONE, "owner_mismatch", socPercent, currentState)
        }
        if (socPercent == null || socPercent < 0 || socPercent > 100) {
            return AlarmEvaluationResult(AlarmEvaluationAction.NONE, "invalid_soc", socPercent, currentState)
        }
        if (frameTimestampWallMs == null || frameTimestampWallMs <= 0L) {
            return AlarmEvaluationResult(AlarmEvaluationAction.NONE, "missing_timestamp", socPercent, currentState)
        }
        val ageMs = nowWallMs - frameTimestampWallMs
        if (ageMs > MAX_TELEMETRY_AGE_MS || ageMs < -MAX_FUTURE_SKEW_MS) {
            return AlarmEvaluationResult(AlarmEvaluationAction.NONE, "stale_telemetry", socPercent, currentState)
        }

        // Re-arming always runs on fresh valid hardware telemetry above rearmAboveSoc,
        // even if the user momentarily toggled the alarm off and back on later.
        if (socPercent > safeConfig.rearmAboveSoc) {
            return if (currentState.triggered) {
                AlarmEvaluationResult(
                    action = AlarmEvaluationAction.REARM,
                    reason = "soc_above_rearm_threshold",
                    socPercent = socPercent,
                    nextState = currentState.copy(
                        triggered = false,
                        acknowledged = false,
                        lastRearmedAtMs = nowWallMs
                    )
                )
            } else {
                AlarmEvaluationResult(AlarmEvaluationAction.NONE, "armed_normal", socPercent, currentState)
            }
        }

        if (!safeConfig.enabled) {
            return AlarmEvaluationResult(AlarmEvaluationAction.NONE, "alarm_disabled", socPercent, currentState)
        }

        if (socPercent <= safeConfig.thresholdSoc) {
            return if (!currentState.triggered) {
                AlarmEvaluationResult(
                    action = AlarmEvaluationAction.TRIGGER,
                    reason = "soc_at_or_below_threshold",
                    socPercent = socPercent,
                    nextState = currentState.copy(
                        triggered = true,
                        acknowledged = false,
                        lastEventId = eventIdFactory(),
                        lastTriggeredSoc = socPercent,
                        lastTriggeredAtMs = nowWallMs,
                        lastTriggeredSource = "android_gateway"
                    )
                )
            } else {
                AlarmEvaluationResult(AlarmEvaluationAction.NONE, "already_triggered", socPercent, currentState)
            }
        }

        // Hysteresis band: thresholdSoc < socPercent <= rearmAboveSoc
        return AlarmEvaluationResult(
            action = AlarmEvaluationAction.NONE,
            reason = "hysteresis_hold",
            socPercent = socPercent,
            nextState = currentState
        )
    }

    /**
     * Evaluates the native audible low-battery SOC alarm strictly against remote Firebase
     * telemetry uploaded by the user's separate Android Gateway phone.
     *
     * Rejects offline gateways, disconnected RTDB streams, non-hardware/demo sources,
     * stale timestamps (using server-clock-adjusted nowWallMs), and owner UID mismatches.
     */
    fun evaluateRemoteGateway(
        config: LowBatteryAlarmConfig,
        currentState: LowBatteryAlarmState,
        socPercent: Int?,
        frameTimestampServerMs: Long?,
        serverNowMs: Long,
        sourceMode: String?,
        gatewayOnline: Boolean,
        rtdbConnected: Boolean,
        expectedOwnerUid: String? = null,
        actualOwnerUid: String? = null,
        eventIdFactory: () -> String = { "low_remote_${serverNowMs}_${socPercent ?: -1}" }
    ): AlarmEvaluationResult {
        if (!rtdbConnected) {
            return AlarmEvaluationResult(AlarmEvaluationAction.NONE, "rtdb_disconnected", socPercent, currentState)
        }
        if (!gatewayOnline) {
            return AlarmEvaluationResult(AlarmEvaluationAction.NONE, "gateway_offline", socPercent, currentState)
        }
        val isHardware = sourceMode?.trim().equals("hardware_ble", ignoreCase = true)
        return evaluate(
            config = config,
            currentState = currentState,
            socPercent = socPercent,
            frameTimestampWallMs = frameTimestampServerMs,
            nowWallMs = serverNowMs,
            sourceIsHardwareBle = isHardware,
            bleConnected = gatewayOnline,
            expectedOwnerUid = expectedOwnerUid,
            actualOwnerUid = actualOwnerUid,
            eventIdFactory = eventIdFactory
        )
    }
}

data class CloudAlarmDecision(
    val accept: Boolean,
    val reason: String
)

/**
 * Pure JVM-testable validation & deduplication rules for cloud-delivered Firebase alarm events
 * (RTDB `alarms/lowBattery/state`, Firestore `alarms/{alarmId}`, and FCM data messages).
 *
 * Prevents historical replay on app restart/reconnect and duplicate triggering across channels.
 */
object CloudAlarmEventEvaluator {
    const val MAX_CLOUD_ALARM_AGE_MS = 15 * 60 * 1000L
    const val MAX_FUTURE_SKEW_MS = 60_000L

    fun shouldAcceptCloudAlarm(
        eventId: String?,
        eventTimestampMs: Long?,
        nowMs: Long,
        expectedOwnerUid: String?,
        actualOwnerUid: String?,
        processedEventIds: Set<String>,
        lastAcknowledgedAtMs: Long,
        allowIfAlreadyTriggeredSameEpisode: Boolean = false,
        currentTriggered: Boolean = false,
        currentEventId: String = ""
    ): CloudAlarmDecision {
        val cleanId = eventId?.trim().orEmpty()
        if (cleanId.isEmpty()) {
            return CloudAlarmDecision(false, "missing_event_id")
        }
        if (expectedOwnerUid != null && !actualOwnerUid.isNullOrBlank() && expectedOwnerUid != actualOwnerUid) {
            return CloudAlarmDecision(false, "owner_mismatch")
        }
        if (cleanId in processedEventIds) {
            return CloudAlarmDecision(false, "duplicate_event_id")
        }
        if (!allowIfAlreadyTriggeredSameEpisode && currentTriggered && currentEventId == cleanId) {
            return CloudAlarmDecision(false, "already_triggered_episode")
        }
        if (eventTimestampMs == null || eventTimestampMs <= 0L) {
            return CloudAlarmDecision(false, "missing_timestamp")
        }
        val ageMs = nowMs - eventTimestampMs
        if (ageMs > MAX_CLOUD_ALARM_AGE_MS || ageMs < -MAX_FUTURE_SKEW_MS) {
            return CloudAlarmDecision(false, "stale_or_historical")
        }
        if (lastAcknowledgedAtMs > 0L && eventTimestampMs <= lastAcknowledgedAtMs) {
            return CloudAlarmDecision(false, "before_last_acknowledgement")
        }
        return CloudAlarmDecision(true, "accepted")
    }
}

/**
 * Android native low-battery & BMS alarm manager.
 *
 * - Completely independent of Wi-Fi, Internet, Firebase, and Auth for local alerting.
 * - Uses 4 separate Android 8+ notification channels so Sound and Vibration toggles actually work.
 * - Persists per-device alarm config and triggered state in SharedPreferences so app restarts
 *   and device reboots never cause duplicate alerts for the same discharge episode.
 */
class LowBatteryAlarmManager(context: Context) {
    companion object {
        private const val TAG = "LowBatteryAlarmManager"
        private const val PREFS_NAME = "gigapowerbms_low_battery_alarm_prefs"
        private const val KEY_CONFIG_PREFIX = "config_"
        private const val KEY_STATE_PREFIX = "state_"
        private const val KEY_PROCESSED_EVENTS_PREFIX = "processed_events_"
        private const val KEY_ACTIVE_DEVICE_ID = "active_alarm_device_id"
        private const val KEY_AUTO_START_BOOT = "auto_start_on_boot"
        private const val KEY_DEFAULT_CONFIG = "config_default"
        private const val KEY_ALARM_SOUND_URI = "alarm_sound_uri"
        private const val KEY_ALARM_SOUND_TITLE = "alarm_sound_title"
        private const val MAX_PROCESSED_EVENTS = 80

        const val DEFAULT_SOUND_TITLE = "Default System Alarm"

        const val CHANNEL_SV = "gigapowerbms_low_battery_sv"
        const val CHANNEL_S = "gigapowerbms_low_battery_s"
        const val CHANNEL_V = "gigapowerbms_low_battery_v"
        const val CHANNEL_SILENT = "gigapowerbms_low_battery_silent"

        private const val NOTIFICATION_ID_BASE = 2060
        private const val TEST_NOTIFICATION_ID = 2099
        private val VIBRATION_PATTERN = longArrayOf(0L, 300L, 150L, 300L, 150L, 500L)

        fun channelIdFor(soundEnabled: Boolean, vibrationEnabled: Boolean): String = when {
            soundEnabled && vibrationEnabled -> CHANNEL_SV
            soundEnabled && !vibrationEnabled -> CHANNEL_S
            !soundEnabled && vibrationEnabled -> CHANNEL_V
            else -> CHANNEL_SILENT
        }

        /** Pure JVM-testable helper for honest Android alarm volume & DND guidance copy. */
        fun buildVolumeGuidance(
            streamVolume: Int,
            streamMaxVolume: Int,
            dndActive: Boolean,
            dndPolicyAccessGranted: Boolean
        ): String = when {
            dndActive && !dndPolicyAccessGranted ->
                "Do Not Disturb is active and override access is not granted — Android may silence this alarm. Allow alarms in DND settings or turn DND off."
            streamVolume <= 0 ->
                "Alarm stream volume is muted (0/$streamMaxVolume). Raise Alarm volume in phone Sound settings so the SOC alarm is audible."
            streamMaxVolume > 0 && streamVolume.toFloat() / streamMaxVolume.toFloat() < 0.4f ->
                "Alarm stream volume is low ($streamVolume/$streamMaxVolume). Increase Alarm volume for reliable audible alerts."
            dndActive && dndPolicyAccessGranted ->
                "Do Not Disturb is active (policy access granted). Verify your DND rules allow Alarms ($streamVolume/$streamMaxVolume)."
            else ->
                "Alarm volume is $streamVolume/$streamMaxVolume (uses Android USAGE_ALARM stream)."
        }
    }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    private val _config = MutableStateFlow(loadConfig(null))
    val config: StateFlow<LowBatteryAlarmConfig> = _config

    private val _state = MutableStateFlow(LowBatteryAlarmState())
    val state: StateFlow<LowBatteryAlarmState> = _state

    private val _selectedSoundUri = MutableStateFlow(loadSelectedSoundUri())
    val selectedSoundUri: StateFlow<String?> = _selectedSoundUri

    private val _selectedSoundTitle = MutableStateFlow(loadSelectedSoundTitle())
    val selectedSoundTitle: StateFlow<String> = _selectedSoundTitle

    val playbackState: StateFlow<AlarmPlaybackState> = SocAlarmAudioController.playbackState

    private val _lastSyncMessage = MutableStateFlow("Local only (ready)")
    val lastSyncMessage: StateFlow<String> = _lastSyncMessage

    init {
        ensureNotificationChannels()
    }

    private fun safeKey(deviceId: String?): String {
        val raw = deviceId?.trim().orEmpty()
        if (raw.isEmpty()) return "default"
        return raw.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(128).ifEmpty { "default" }
    }

    fun loadConfig(deviceId: String?): LowBatteryAlarmConfig = synchronized(lock) {
        val key = if (deviceId.isNullOrBlank()) KEY_DEFAULT_CONFIG else "$KEY_CONFIG_PREFIX${safeKey(deviceId)}"
        val raw = prefs.getString(key, null) ?: prefs.getString(KEY_DEFAULT_CONFIG, null)
        if (raw.isNullOrBlank()) {
            return LowBatteryAlarmConfig()
        }
        return runCatching {
            val obj = JSONObject(raw)
            LowBatteryAlarmConfig.normalized(
                enabled = obj.optBoolean("enabled", true),
                thresholdSoc = obj.optInt("thresholdSoc", LowBatteryAlarmConfig.DEFAULT_THRESHOLD_SOC),
                rearmAboveSoc = obj.optInt("rearmAboveSoc", LowBatteryAlarmConfig.DEFAULT_REARM_ABOVE_SOC),
                soundEnabled = obj.optBoolean("soundEnabled", true),
                vibrationEnabled = obj.optBoolean("vibrationEnabled", true),
                updatedAtMs = obj.optLong("updatedAtMs", 0L)
            )
        }.getOrDefault(LowBatteryAlarmConfig())
    }

    fun loadState(deviceId: String?): LowBatteryAlarmState = synchronized(lock) {
        val raw = prefs.getString("$KEY_STATE_PREFIX${safeKey(deviceId)}", null)
        if (raw.isNullOrBlank()) {
            return LowBatteryAlarmState()
        }
        return runCatching {
            val obj = JSONObject(raw)
            LowBatteryAlarmState(
                triggered = obj.optBoolean("triggered", false),
                lastEventId = obj.optString("lastEventId", ""),
                lastTriggeredSoc = if (obj.has("lastTriggeredSoc") && !obj.isNull("lastTriggeredSoc")) obj.optInt("lastTriggeredSoc") else null,
                lastTriggeredAtMs = obj.optLong("lastTriggeredAtMs", 0L),
                lastTriggeredSource = obj.optString("lastTriggeredSource", ""),
                lastRearmedAtMs = obj.optLong("lastRearmedAtMs", 0L),
                acknowledged = obj.optBoolean("acknowledged", false),
                lastAcknowledgedAtMs = obj.optLong("lastAcknowledgedAtMs", 0L)
            )
        }.getOrDefault(LowBatteryAlarmState())
    }

    fun saveConfig(deviceId: String?, newConfig: LowBatteryAlarmConfig): LowBatteryAlarmConfig {
        val normalized = LowBatteryAlarmConfig.normalized(
            enabled = newConfig.enabled,
            thresholdSoc = newConfig.thresholdSoc,
            rearmAboveSoc = newConfig.rearmAboveSoc,
            soundEnabled = newConfig.soundEnabled,
            vibrationEnabled = newConfig.vibrationEnabled,
            updatedAtMs = if (newConfig.updatedAtMs > 0L) newConfig.updatedAtMs else System.currentTimeMillis()
        )
        val json = JSONObject()
            .put("enabled", normalized.enabled)
            .put("thresholdSoc", normalized.thresholdSoc)
            .put("rearmAboveSoc", normalized.rearmAboveSoc)
            .put("soundEnabled", normalized.soundEnabled)
            .put("vibrationEnabled", normalized.vibrationEnabled)
            .put("updatedAtMs", normalized.updatedAtMs)
            .toString()

        synchronized(lock) {
            val editor = prefs.edit().putString(KEY_DEFAULT_CONFIG, json)
            if (!deviceId.isNullOrBlank()) {
                editor.putString("$KEY_CONFIG_PREFIX${safeKey(deviceId)}", json)
            }
            editor.apply()
            _config.value = normalized
        }
        return normalized
    }

    fun saveState(deviceId: String?, newState: LowBatteryAlarmState) {
        val json = JSONObject()
            .put("triggered", newState.triggered)
            .put("lastEventId", newState.lastEventId)
            .put("lastTriggeredSoc", newState.lastTriggeredSoc ?: JSONObject.NULL)
            .put("lastTriggeredAtMs", newState.lastTriggeredAtMs)
            .put("lastTriggeredSource", newState.lastTriggeredSource)
            .put("lastRearmedAtMs", newState.lastRearmedAtMs)
            .put("acknowledged", newState.acknowledged)
            .put("lastAcknowledgedAtMs", newState.lastAcknowledgedAtMs)
            .toString()

        synchronized(lock) {
            prefs.edit().putString("$KEY_STATE_PREFIX${safeKey(deviceId)}", json).apply()
            _state.value = newState
        }
    }

    fun loadSelectedSoundUri(): String? = synchronized(lock) {
        prefs.getString(KEY_ALARM_SOUND_URI, null)?.takeIf { it.isNotBlank() }
    }

    fun loadSelectedSoundTitle(): String = synchronized(lock) {
        val saved = prefs.getString(KEY_ALARM_SOUND_TITLE, null)?.takeIf { it.isNotBlank() }
        if (saved != null) return saved
        val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        resolveSoundTitle(defaultUri)
    }

    fun resolveSoundTitle(uri: Uri?): String {
        if (uri == null) return DEFAULT_SOUND_TITLE
        return runCatching {
            RingtoneManager.getRingtone(appContext, uri)?.getTitle(appContext)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: DEFAULT_SOUND_TITLE
    }

    fun saveSelectedSound(uri: Uri?, title: String? = null) {
        val resolvedTitle = title?.takeIf { it.isNotBlank() } ?: resolveSoundTitle(uri)
        val uriString = uri?.toString()
        synchronized(lock) {
            val editor = prefs.edit().putString(KEY_ALARM_SOUND_TITLE, resolvedTitle)
            if (uriString.isNullOrBlank()) {
                editor.remove(KEY_ALARM_SOUND_URI)
            } else {
                editor.putString(KEY_ALARM_SOUND_URI, uriString)
            }
            editor.apply()
            _selectedSoundUri.value = uriString
            _selectedSoundTitle.value = resolvedTitle
        }
    }

    fun effectiveAlarmUri(): Uri? {
        val savedStr = loadSelectedSoundUri()
        if (!savedStr.isNullOrBlank()) {
            val parsed = runCatching { Uri.parse(savedStr) }.getOrNull()
            if (parsed != null) return parsed
        }
        return RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
    }

    fun resolveAlarmVolumeInfo(): AlarmVolumeInfo {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nm = appContext.getSystemService(NotificationManager::class.java)
        val maxVol = (am?.getStreamMaxVolume(AudioManager.STREAM_ALARM) ?: 0).coerceAtLeast(0)
        val curVol = (am?.getStreamVolume(AudioManager.STREAM_ALARM) ?: 0).coerceAtLeast(0)
        val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        val dndActive = filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        val policyGranted = nm?.isNotificationPolicyAccessGranted == true
        return AlarmVolumeInfo(
            streamVolume = curVol,
            streamMaxVolume = maxVol,
            isMutedOrZero = curVol <= 0,
            isLowVolume = maxVol > 0 && curVol.toFloat() / maxVol.toFloat() < 0.4f,
            dndActive = dndActive,
            dndPolicyAccessGranted = policyGranted,
            guidanceText = buildVolumeGuidance(curVol, maxVol, dndActive, policyGranted)
        )
    }

    fun refreshActiveDevice(deviceId: String?) {
        _config.value = loadConfig(deviceId)
        _state.value = loadState(deviceId)
    }

    fun applyCloudConfig(deviceId: String, remoteConfig: LowBatteryAlarmConfig) {
        val current = loadConfig(deviceId)
        // Prefer whichever update is newer so offline edits are preserved until synced.
        if (remoteConfig.updatedAtMs >= current.updatedAtMs) {
            saveConfig(deviceId, remoteConfig)
            _lastSyncMessage.value = "Synced with Firebase RTDB"
        }
    }

    fun applyCloudState(deviceId: String, remoteState: LowBatteryAlarmState) {
        saveState(deviceId, remoteState)
    }

    fun setSyncStatus(message: String) {
        _lastSyncMessage.value = message
    }

    fun hasNotificationPermission(): Boolean {
        val osEnabled = NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        if (!osEnabled) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun ensureNotificationChannels() {
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val channels = listOf(
            NotificationChannel(CHANNEL_SV, "GIGAPOWERBMS Low Battery (Sound + Vibrate)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "High-priority low-battery alerts with sound and vibration."
                setSound(soundUri, audioAttrs)
                enableVibration(true)
                vibrationPattern = VIBRATION_PATTERN
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            },
            NotificationChannel(CHANNEL_S, "GIGAPOWERBMS Low Battery (Sound Only)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "High-priority low-battery alerts with sound."
                setSound(soundUri, audioAttrs)
                enableVibration(false)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            },
            NotificationChannel(CHANNEL_V, "GIGAPOWERBMS Low Battery (Vibrate Only)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "High-priority low-battery alerts with vibration."
                setSound(null, null)
                enableVibration(true)
                vibrationPattern = VIBRATION_PATTERN
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            },
            NotificationChannel(CHANNEL_SILENT, "GIGAPOWERBMS Low Battery (Silent)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "High-priority silent low-battery alerts."
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
        )
        channels.forEach { ch -> runCatching { nm.createNotificationChannel(ch) } }
    }

    fun evaluateLiveTelemetry(
        deviceId: String,
        socPercent: Int,
        packVoltageV: Double?,
        frameTimestampWallMs: Long,
        bleConnected: Boolean
    ): AlarmEvaluationResult {
        val currentConfig = loadConfig(deviceId)
        val currentState = loadState(deviceId)
        val result = LowBatteryAlarmEvaluator.evaluate(
            config = currentConfig,
            currentState = currentState,
            socPercent = socPercent,
            frameTimestampWallMs = frameTimestampWallMs,
            nowWallMs = System.currentTimeMillis(),
            sourceIsHardwareBle = true,
            bleConnected = bleConnected
        )
        _config.value = currentConfig
        _state.value = currentState
        return result
    }

    fun showLowBatteryNotification(
        deviceId: String,
        socPercent: Int,
        thresholdSoc: Int,
        packVoltageV: Double?,
        config: LowBatteryAlarmConfig,
        isTest: Boolean = false
    ): Boolean {
        ensureNotificationChannels()
        if (!hasNotificationPermission()) {
            Log.w(TAG, "Notification permission missing; cannot display low-battery alert")
            return false
        }
        val channelId = channelIdFor(config.soundEnabled, config.vibrationEnabled)
        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            appContext,
            if (isTest) TEST_NOTIFICATION_ID else NOTIFICATION_ID_BASE,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val voltageSuffix = if (packVoltageV != null && packVoltageV.isFinite()) {
            " • ${String.format(java.util.Locale.US, "%.2f", packVoltageV)} V"
        } else {
            ""
        }
        val title = if (isTest) {
            "GIGAPOWERBMS — Test Battery Alarm"
        } else {
            "GIGAPOWERBMS — Low Battery Alert"
        }
        val body = if (isTest) {
            "Alarm test successful. Threshold is $thresholdSoc% (re-arm > ${config.rearmAboveSoc}%). Live SOC: $socPercent%$voltageSuffix."
        } else {
            "Battery SOC dropped to $socPercent% (threshold $thresholdSoc%)$voltageSuffix. Device: $deviceId."
        }

        val stopReceiverIntent = Intent(appContext, SocAlarmActionReceiver::class.java).apply {
            action = SocAlarmActionReceiver.ACTION_STOP_ALARM
            putExtra(SocAlarmActionReceiver.EXTRA_DEVICE_ID, deviceId)
        }
        val stopPending = PendingIntent.getBroadcast(
            appContext,
            NOTIFICATION_ID_BASE + (safeKey(deviceId).hashCode() and 0x0FFF) + 1000,
            stopReceiverIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop Alarm", stopPending)

        if (!config.soundEnabled && !config.vibrationEnabled) {
            builder.setSilent(true)
        } else {
            var defaults = 0
            if (config.soundEnabled) defaults = defaults or NotificationCompat.DEFAULT_SOUND
            if (config.vibrationEnabled) {
                defaults = defaults or NotificationCompat.DEFAULT_VIBRATE
                builder.setVibrate(VIBRATION_PATTERN)
            }
            if (defaults != 0) builder.setDefaults(defaults)
        }

        val notifId = if (isTest) TEST_NOTIFICATION_ID else NOTIFICATION_ID_BASE + (safeKey(deviceId).hashCode() and 0x0FFF)
        return runCatching {
            appContext.getSystemService(NotificationManager::class.java)?.notify(notifId, builder.build())
            true
        }.onFailure { err ->
            Log.e(TAG, "Failed to post notification: ${err.message}", err)
        }.getOrDefault(false)
    }

    fun isAutoStartOnBootEnabled(): Boolean = synchronized(lock) {
        prefs.getBoolean(KEY_AUTO_START_BOOT, true)
    }

    fun setAutoStartOnBootEnabled(enabled: Boolean) {
        synchronized(lock) {
            prefs.edit().putBoolean(KEY_AUTO_START_BOOT, enabled).apply()
        }
    }

    private fun loadProcessedEventIdsLocked(deviceId: String?): MutableList<String> {
        val raw = prefs.getString("$KEY_PROCESSED_EVENTS_PREFIX${safeKey(deviceId)}", null) ?: return mutableListOf()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            val list = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optString(i, "").trim()
                if (item.isNotEmpty()) list.add(item)
            }
            list
        }.getOrDefault(mutableListOf())
    }

    private fun saveProcessedEventIdsLocked(deviceId: String?, ids: List<String>) {
        val arr = org.json.JSONArray()
        ids.takeLast(MAX_PROCESSED_EVENTS).forEach { arr.put(it) }
        prefs.edit().putString("$KEY_PROCESSED_EVENTS_PREFIX${safeKey(deviceId)}", arr.toString()).apply()
    }

    fun markEventIdProcessed(deviceId: String?, eventId: String) {
        val clean = eventId.trim()
        if (clean.isEmpty()) return
        synchronized(lock) {
            val ids = loadProcessedEventIdsLocked(deviceId)
            if (clean !in ids) {
                ids.add(clean)
                saveProcessedEventIdsLocked(deviceId, ids)
            }
        }
    }

    fun hasProcessedEventId(deviceId: String?, eventId: String): Boolean {
        val clean = eventId.trim()
        if (clean.isEmpty()) return false
        return synchronized(lock) {
            clean in loadProcessedEventIdsLocked(deviceId)
        }
    }

    /**
     * Atomically evaluates, deduplicates, and claims a Firebase/FCM cloud alarm event so
     * RTDB telemetry, RTDB alarm state, Firestore alarms, and FCM never double-trigger or replay old history.
     */
    fun tryClaimCloudAlarmTrigger(
        deviceId: String,
        eventId: String,
        eventTimestampMs: Long?,
        nowMs: Long,
        expectedOwnerUid: String?,
        actualOwnerUid: String?,
        socPercent: Int?,
        sourceLabel: String
    ): CloudAlarmDecision = synchronized(lock) {
        val currentState = loadState(deviceId)
        val processed = loadProcessedEventIdsLocked(deviceId).toSet()
        val decision = CloudAlarmEventEvaluator.shouldAcceptCloudAlarm(
            eventId = eventId,
            eventTimestampMs = eventTimestampMs,
            nowMs = nowMs,
            expectedOwnerUid = expectedOwnerUid,
            actualOwnerUid = actualOwnerUid,
            processedEventIds = processed,
            lastAcknowledgedAtMs = currentState.lastAcknowledgedAtMs,
            allowIfAlreadyTriggeredSameEpisode = false,
            currentTriggered = currentState.triggered,
            currentEventId = currentState.lastEventId
        )
        if (!decision.accept) return@synchronized decision

        val cleanId = eventId.trim()
        val updatedIds = processed.toMutableList().apply { add(cleanId) }
        saveProcessedEventIdsLocked(deviceId, updatedIds)
        prefs.edit().putString(KEY_ACTIVE_DEVICE_ID, deviceId).apply()

        saveState(
            deviceId,
            currentState.copy(
                triggered = true,
                acknowledged = false,
                lastEventId = cleanId,
                lastTriggeredSoc = socPercent ?: currentState.lastTriggeredSoc,
                lastTriggeredAtMs = eventTimestampMs ?: nowMs,
                lastTriggeredSource = sourceLabel
            )
        )
        decision
    }

    fun findUnacknowledgedActiveAlarm(): Triple<String, LowBatteryAlarmState, LowBatteryAlarmConfig>? = synchronized(lock) {
        val candidate = prefs.getString(KEY_ACTIVE_DEVICE_ID, null)?.takeIf { it.isNotBlank() } ?: return@synchronized null
        val state = loadState(candidate)
        if (!state.triggered || state.acknowledged) return@synchronized null
        Triple(candidate, state, loadConfig(candidate))
    }

    fun sendTestNotification(deviceId: String?, currentSocPercent: Int?, packVoltageV: Double?): Boolean {
        val cfg = loadConfig(deviceId)
        return showLowBatteryNotification(
            deviceId = deviceId ?: "GIGAPOWERBMS",
            socPercent = currentSocPercent ?: cfg.thresholdSoc,
            thresholdSoc = cfg.thresholdSoc,
            packVoltageV = packVoltageV,
            config = cfg,
            isTest = true
        )
    }

    /**
     * Starts real audible SOC alarm playback via SocAlarmAudioService (USAGE_ALARM foreground service).
     * Falls back to in-process SocAlarmAudioController playback if Android blocks foreground start.
     */
    fun startAudibleSocAlarm(
        deviceId: String,
        socPercent: Int,
        packVoltageV: Double?,
        config: LowBatteryAlarmConfig
    ): Boolean {
        synchronized(lock) {
            prefs.edit().putString(KEY_ACTIVE_DEVICE_ID, deviceId).apply()
        }
        if (!config.soundEnabled) {
            return showLowBatteryNotification(
                deviceId = deviceId,
                socPercent = socPercent,
                thresholdSoc = config.thresholdSoc,
                packVoltageV = packVoltageV,
                config = config,
                isTest = false
            )
        }
        val uri = effectiveAlarmUri()
        val title = loadSelectedSoundTitle()
        val intent = Intent(appContext, SocAlarmAudioService::class.java).apply {
            action = SocAlarmAudioService.ACTION_START_ALARM
            putExtra(SocAlarmAudioService.EXTRA_DEVICE_ID, deviceId)
            putExtra(SocAlarmAudioService.EXTRA_SOC_PERCENT, socPercent)
            putExtra(SocAlarmAudioService.EXTRA_THRESHOLD_SOC, config.thresholdSoc)
            if (packVoltageV != null && packVoltageV.isFinite()) {
                putExtra(SocAlarmAudioService.EXTRA_PACK_VOLTAGE, packVoltageV)
            }
            if (uri != null) {
                putExtra(SocAlarmAudioService.EXTRA_SOUND_URI, uri.toString())
            }
            putExtra(SocAlarmAudioService.EXTRA_SOUND_TITLE, title)
            putExtra(SocAlarmAudioService.EXTRA_VIBRATION, config.vibrationEnabled)
        }
        val startedService = runCatching {
            ContextCompat.startForegroundService(appContext, intent)
            true
        }.onFailure { err ->
            Log.e(TAG, "Failed to start SocAlarmAudioService: ${err.message}", err)
        }.getOrDefault(false)

        if (startedService) return true

        val played = SocAlarmAudioController.play(
            context = appContext,
            preferredUri = uri,
            soundTitle = title,
            deviceId = deviceId,
            socPercent = socPercent,
            vibrationEnabled = config.vibrationEnabled,
            isTest = false
        )
        showLowBatteryNotification(deviceId, socPercent, config.thresholdSoc, packVoltageV, config, isTest = false)
        return played
    }

    /**
     * Triggers native mobile audible alarm for a genuine cloud BMS hardware/threshold alarm
     * arriving from Firestore (`devices/{deviceId}/alarms`).
     */
    fun startBmsCloudAlarm(
        deviceId: String,
        alarmTitle: String,
        alarmBody: String,
        socPercent: Int?,
        config: LowBatteryAlarmConfig
    ): Boolean {
        synchronized(lock) {
            prefs.edit().putString(KEY_ACTIVE_DEVICE_ID, deviceId).apply()
        }
        if (!config.soundEnabled) {
            return showLowBatteryNotification(
                deviceId = deviceId,
                socPercent = socPercent ?: 0,
                thresholdSoc = config.thresholdSoc,
                packVoltageV = null,
                config = config,
                isTest = false
            )
        }
        val uri = effectiveAlarmUri()
        val title = loadSelectedSoundTitle()
        val intent = Intent(appContext, SocAlarmAudioService::class.java).apply {
            action = SocAlarmAudioService.ACTION_START_ALARM
            putExtra(SocAlarmAudioService.EXTRA_DEVICE_ID, deviceId)
            if (socPercent != null) putExtra(SocAlarmAudioService.EXTRA_SOC_PERCENT, socPercent)
            putExtra(SocAlarmAudioService.EXTRA_THRESHOLD_SOC, config.thresholdSoc)
            if (uri != null) putExtra(SocAlarmAudioService.EXTRA_SOUND_URI, uri.toString())
            putExtra(SocAlarmAudioService.EXTRA_SOUND_TITLE, title)
            putExtra(SocAlarmAudioService.EXTRA_VIBRATION, config.vibrationEnabled)
            putExtra(SocAlarmAudioService.EXTRA_ALARM_TITLE, alarmTitle)
            putExtra(SocAlarmAudioService.EXTRA_ALARM_BODY, alarmBody)
        }
        val startedService = runCatching {
            ContextCompat.startForegroundService(appContext, intent)
            true
        }.onFailure { err ->
            Log.e(TAG, "Failed to start BMS cloud alarm audio service: ${err.message}", err)
        }.getOrDefault(false)
        if (startedService) return true

        val played = SocAlarmAudioController.play(
            context = appContext,
            preferredUri = uri,
            soundTitle = title,
            deviceId = deviceId,
            socPercent = socPercent,
            vibrationEnabled = config.vibrationEnabled,
            isTest = false,
            alertSummary = alarmTitle
        )
        showLowBatteryNotification(deviceId, socPercent ?: 0, config.thresholdSoc, null, config, isTest = false)
        return played
    }

    /**
     * Plays the user's selected native phone alarm sound for 8 seconds via SocAlarmAudioService.
     */
    fun startTestAlarmSound(
        deviceId: String?,
        currentSocPercent: Int?,
        packVoltageV: Double?
    ): Boolean {
        val cfg = loadConfig(deviceId)
        val dev = deviceId?.ifBlank { null } ?: "GIGAPOWERBMS"
        val uri = effectiveAlarmUri()
        val title = loadSelectedSoundTitle()
        val intent = Intent(appContext, SocAlarmAudioService::class.java).apply {
            action = SocAlarmAudioService.ACTION_TEST_ALARM
            putExtra(SocAlarmAudioService.EXTRA_DEVICE_ID, dev)
            if (currentSocPercent != null) {
                putExtra(SocAlarmAudioService.EXTRA_SOC_PERCENT, currentSocPercent)
            }
            putExtra(SocAlarmAudioService.EXTRA_THRESHOLD_SOC, cfg.thresholdSoc)
            if (packVoltageV != null && packVoltageV.isFinite()) {
                putExtra(SocAlarmAudioService.EXTRA_PACK_VOLTAGE, packVoltageV)
            }
            if (uri != null) {
                putExtra(SocAlarmAudioService.EXTRA_SOUND_URI, uri.toString())
            }
            putExtra(SocAlarmAudioService.EXTRA_SOUND_TITLE, title)
            putExtra(SocAlarmAudioService.EXTRA_VIBRATION, cfg.vibrationEnabled)
        }
        val started = runCatching {
            ContextCompat.startForegroundService(appContext, intent)
            true
        }.onFailure { err ->
            Log.e(TAG, "Failed to start test alarm service: ${err.message}", err)
        }.getOrDefault(false)

        if (started) return true

        return SocAlarmAudioController.play(
            context = appContext,
            preferredUri = uri,
            soundTitle = title,
            deviceId = dev,
            socPercent = currentSocPercent,
            vibrationEnabled = cfg.vibrationEnabled,
            isTest = true
        )
    }

    fun stopActiveAlarm(deviceId: String?, markAcknowledged: Boolean = true) {
        val targetDevice = deviceId?.ifBlank { null }
            ?: SocAlarmAudioController.playbackState.value.activeDeviceId.ifBlank { null }
            ?: prefs.getString(KEY_ACTIVE_DEVICE_ID, null)?.takeIf { it.isNotBlank() }
        SocAlarmAudioController.stop("Alarm stopped by user")
        if (markAcknowledged && targetDevice != null) {
            markAlarmAcknowledged(targetDevice)
        }
        runCatching {
            val nm = appContext.getSystemService(NotificationManager::class.java)
            if (targetDevice != null) {
                nm?.cancel(NOTIFICATION_ID_BASE + (safeKey(targetDevice).hashCode() and 0x0FFF))
            }
            nm?.cancel(TEST_NOTIFICATION_ID)
            nm?.cancel(SocAlarmAudioService.NOTIFICATION_ID)
        }
        runCatching {
            val stopIntent = Intent(appContext, SocAlarmAudioService::class.java).apply {
                action = SocAlarmAudioService.ACTION_STOP_ALARM
                if (targetDevice != null) {
                    putExtra(SocAlarmAudioService.EXTRA_DEVICE_ID, targetDevice)
                }
            }
            appContext.stopService(stopIntent)
        }
    }

    fun markAlarmAcknowledged(deviceId: String?) {
        val key = deviceId?.ifBlank { null } ?: return
        val cur = loadState(key)
        val now = System.currentTimeMillis()
        if (cur.lastEventId.isNotBlank()) {
            markEventIdProcessed(key, cur.lastEventId)
        }
        if (cur.triggered || !cur.acknowledged) {
            saveState(
                key,
                cur.copy(
                    triggered = cur.triggered,
                    acknowledged = true,
                    lastAcknowledgedAtMs = now
                )
            )
        }
    }
}
