package com.solarwatch.bmspro.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.solarwatch.bmspro.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Snapshot of real native Android audible alarm playback state.
 * Shared between SocAlarmAudioService, LowBatteryAlarmManager, and Jetpack Compose UI.
 */
data class AlarmPlaybackState(
    val isPlaying: Boolean = false,
    val isTest: Boolean = false,
    val activeDeviceId: String = "",
    val activeSocPercent: Int? = null,
    val soundTitle: String = "",
    val usedFallbackSound: Boolean = false,
    val statusMessage: String = "Idle",
    val startedAtMs: Long = 0L
)

/**
 * Single-owner audio playback engine using Android USAGE_ALARM audio attributes.
 *
 * Ensures:
 * - Zero duplicate overlapping alarm playback.
 * - Proper AudioFocus handling with USAGE_ALARM attributes.
 * - Safe fallback chain: saved URI -> default ALARM -> default RINGTONE -> default NOTIFICATION.
 * - Optional looping vibration with USAGE_ALARM attributes on Android 10+.
 * - Clean resource release on Stop / Acknowledge / onDestroy.
 */
object SocAlarmAudioController {
    private const val TAG = "SocAlarmAudioCtrl"
    private const val MAX_ALARM_WAKELOCK_MS = 10 * 60 * 1000L // 10-minute safety cap
    private const val TEST_AUTO_STOP_MS = 8_000L
    private val VIBRATION_PATTERN = longArrayOf(0L, 600L, 400L)

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var mediaPlayer: MediaPlayer? = null
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeLockRenewJob: Job? = null
    private var vibrator: Vibrator? = null
    private var autoStopJob: Job? = null

    private val _playbackState = MutableStateFlow(AlarmPlaybackState())
    val playbackState: StateFlow<AlarmPlaybackState> = _playbackState

    fun play(
        context: Context,
        preferredUri: Uri?,
        soundTitle: String,
        deviceId: String,
        socPercent: Int?,
        vibrationEnabled: Boolean,
        isTest: Boolean,
        alertSummary: String? = null,
        onAutoStopped: (() -> Unit)? = null
    ): Boolean = synchronized(lock) {
        val appCtx = context.applicationContext
        val current = _playbackState.value

        // Prevent duplicate overlapping alarm playback for the same active non-test alarm episode.
        if (current.isPlaying && !current.isTest && !isTest) {
            Log.i(TAG, "Audible alarm already playing; ignoring duplicate start request.")
            return true
        }

        // Stop any previous test or stale playback cleanly before starting.
        stopLocked()

        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        audioManager = am

        // Request alarm audio focus (Android 10+ always supports AudioFocusRequest).
        val alarmAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        if (am != null) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(alarmAttrs)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener { /* Keep alarm audible unless user explicitly stops it */ }
                .build()
            focusRequest = req
            runCatching { am.requestAudioFocus(req) }
        }

        // Hold partial WakeLock so audio stays active while screen is locked until manual stop.
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GigaPowerBMS:SocAlarmWakeLock").apply {
                setReferenceCounted(false)
                runCatching { acquire(MAX_ALARM_WAKELOCK_MS) }
            }
        }

        // Build ordered fallback URI list so playback succeeds even if a custom sound was deleted.
        val candidates = buildList<Pair<Uri, Boolean>> {
            if (preferredUri != null) add(preferredUri to false)
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)?.let { add(it to (preferredUri != null && it != preferredUri)) }
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)?.let { add(it to true) }
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)?.let { add(it to true) }
        }.distinctBy { it.first.toString() }

        var startedPlayer: MediaPlayer? = null
        var usedFallback = false
        var lastError: String? = null

        for ((candidateUri, isFallback) in candidates) {
            val attempt = runCatching {
                MediaPlayer().apply {
                    setAudioAttributes(alarmAttrs)
                    setDataSource(appCtx, candidateUri)
                    isLooping = true
                    prepare()
                    start()
                }
            }
            if (attempt.isSuccess) {
                startedPlayer = attempt.getOrNull()
                usedFallback = isFallback
                break
            } else {
                lastError = attempt.exceptionOrNull()?.message
                Log.w(TAG, "Unable to play URI $candidateUri: $lastError")
            }
        }

        if (startedPlayer == null) {
            stopLocked()
            _playbackState.value = AlarmPlaybackState(
                isPlaying = false,
                isTest = isTest,
                activeDeviceId = deviceId,
                activeSocPercent = socPercent,
                soundTitle = soundTitle,
                usedFallbackSound = false,
                statusMessage = "Audio playback failed: ${lastError ?: "no valid alarm sound URI"}",
                startedAtMs = 0L
            )
            return false
        }

        mediaPlayer = startedPlayer

        if (vibrationEnabled) {
            startVibrationLocked(appCtx)
        }

        val statusMsg = when {
            !alertSummary.isNullOrBlank() && !isTest -> alertSummary
            isTest && usedFallback -> "Playing fallback alarm sound (test, auto-stops in 8s)"
            isTest -> "Playing test alarm sound (auto-stops in 8s)"
            usedFallback -> "Alarm sounding (fallback tone — saved sound unavailable)"
            else -> "Alarm sounding (USAGE_ALARM)"
        }

        _playbackState.value = AlarmPlaybackState(
            isPlaying = true,
            isTest = isTest,
            activeDeviceId = deviceId,
            activeSocPercent = socPercent,
            soundTitle = soundTitle.ifBlank { "System Alarm Sound" },
            usedFallbackSound = usedFallback,
            statusMessage = statusMsg,
            startedAtMs = System.currentTimeMillis()
        )

        if (isTest) {
            autoStopJob = scope.launch {
                delay(TEST_AUTO_STOP_MS)
                stop()
                onAutoStopped?.invoke()
            }
        } else {
            // Renew partial WakeLock every 4 minutes while real alarm sounds so screen-lock cannot silence it.
            wakeLockRenewJob = scope.launch {
                while (true) {
                    delay(4 * 60 * 1000L)
                    synchronized(lock) {
                        if (!_playbackState.value.isPlaying) return@launch
                        runCatching { wakeLock?.acquire(MAX_ALARM_WAKELOCK_MS) }
                    }
                }
            }
        }

        return true
    }

    fun stop(statusMessage: String = "Stopped") = synchronized(lock) {
        stopLocked(statusMessage)
    }

    private fun stopLocked(statusMessage: String = "Stopped") {
        autoStopJob?.cancel()
        autoStopJob = null
        wakeLockRenewJob?.cancel()
        wakeLockRenewJob = null

        mediaPlayer?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
        mediaPlayer = null

        vibrator?.let { v ->
            runCatching { v.cancel() }
        }
        vibrator = null

        focusRequest?.let { req ->
            runCatching { audioManager?.abandonAudioFocusRequest(req) }
        }
        focusRequest = null

        wakeLock?.let { wl ->
            if (wl.isHeld) runCatching { wl.release() }
        }
        wakeLock = null

        if (_playbackState.value.isPlaying || statusMessage != "Stopped") {
            _playbackState.value = AlarmPlaybackState(
                isPlaying = false,
                isTest = false,
                activeDeviceId = "",
                activeSocPercent = null,
                soundTitle = _playbackState.value.soundTitle,
                usedFallbackSound = false,
                statusMessage = statusMessage,
                startedAtMs = 0L
            )
        }
    }

    private fun startVibrationLocked(context: Context) {
        runCatching {
            val vib: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vib != null && vib.hasVibrator()) {
                vibrator = vib
                val effect = VibrationEffect.createWaveform(VIBRATION_PATTERN, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val attrs = VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_ALARM)
                        .build()
                    vib.vibrate(effect, attrs)
                } else {
                    @Suppress("DEPRECATION")
                    val audioAttrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    @Suppress("DEPRECATION")
                    vib.vibrate(effect, audioAttrs)
                }
            }
        }
    }
}

/**
 * Dedicated Android foreground service for audible low-battery SOC / BMS alarm playback.
 *
 * Uses foregroundServiceType="mediaPlayback" so alarm audio continues reliably while
 * the app is backgrounded or the phone screen is locked, and posts an ongoing high-priority
 * notification with a direct Stop Alarm action button backed by SocAlarmActionReceiver.
 */
class SocAlarmAudioService : Service() {
    companion object {
        private const val TAG = "SocAlarmAudioService"
        const val ACTION_START_ALARM = "com.solarwatch.bmspro.action.START_SOC_ALARM"
        const val ACTION_TEST_ALARM = "com.solarwatch.bmspro.action.TEST_SOC_ALARM"
        const val ACTION_STOP_ALARM = "com.solarwatch.bmspro.action.STOP_SOC_ALARM"

        const val EXTRA_DEVICE_ID = "extra_device_id"
        const val EXTRA_SOC_PERCENT = "extra_soc_percent"
        const val EXTRA_THRESHOLD_SOC = "extra_threshold_soc"
        const val EXTRA_PACK_VOLTAGE = "extra_pack_voltage"
        const val EXTRA_SOUND_URI = "extra_sound_uri"
        const val EXTRA_SOUND_TITLE = "extra_sound_title"
        const val EXTRA_VIBRATION = "extra_vibration"
        const val EXTRA_ALARM_TITLE = "extra_alarm_title"
        const val EXTRA_ALARM_BODY = "extra_alarm_body"

        const val CHANNEL_AUDIBLE_ONGOING = "gigapowerbms_soc_alarm_ongoing"
        const val NOTIFICATION_ID = 2077
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureOngoingChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = com.solarwatch.bmspro.ble.BleGatewayRuntime.lowBatteryAlarmManager(applicationContext)

        // If Android restarts this START_STICKY service after temporary process kill with a null Intent,
        // NEVER silently stop/acknowledge an unacknowledged alarm — recover it immediately.
        if (intent == null) {
            val active = manager.findUnacknowledgedActiveAlarm()
            if (active == null) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            val (activeDev, activeState, cfg) = active
            val uri = manager.effectiveAlarmUri()
            val title = manager.loadSelectedSoundTitle()
            val notification = buildOngoingNotification(
                deviceId = activeDev,
                socPercent = activeState.lastTriggeredSoc,
                thresholdSoc = cfg.thresholdSoc,
                packVoltageV = null,
                soundTitle = title,
                isTest = false,
                customTitle = null,
                customBody = null
            )
            runCatching { startForeground(NOTIFICATION_ID, notification) }
            if (cfg.soundEnabled) {
                SocAlarmAudioController.play(
                    context = applicationContext,
                    preferredUri = uri,
                    soundTitle = title,
                    deviceId = activeDev,
                    socPercent = activeState.lastTriggeredSoc,
                    vibrationEnabled = cfg.vibrationEnabled,
                    isTest = false
                )
            }
            return START_STICKY
        }

        val action = intent.action ?: ACTION_STOP_ALARM

        if (action == ACTION_STOP_ALARM) {
            val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID)
                ?: SocAlarmAudioController.playbackState.value.activeDeviceId.ifEmpty { null }
            SocAlarmAudioController.stop("Alarm stopped by user")
            manager.markAlarmAcknowledged(deviceId)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val isTest = action == ACTION_TEST_ALARM
        val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID).orEmpty().ifBlank { "GIGAPOWERBMS" }
        val socPercent = if (intent.hasExtra(EXTRA_SOC_PERCENT)) {
            intent.getIntExtra(EXTRA_SOC_PERCENT, -1).takeIf { it in 0..100 }
        } else {
            null
        }
        val thresholdSoc = intent.getIntExtra(EXTRA_THRESHOLD_SOC, LowBatteryAlarmConfig.DEFAULT_THRESHOLD_SOC)
        val packVoltageV = if (intent.hasExtra(EXTRA_PACK_VOLTAGE)) {
            val v = intent.getDoubleExtra(EXTRA_PACK_VOLTAGE, Double.NaN)
            if (v.isFinite()) v else null
        } else {
            null
        }
        val soundUriStr = intent.getStringExtra(EXTRA_SOUND_URI)
        val preferredUri = soundUriStr?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val soundTitle = intent.getStringExtra(EXTRA_SOUND_TITLE).orEmpty().ifBlank { "System Alarm Sound" }
        val vibrationEnabled = intent.getBooleanExtra(EXTRA_VIBRATION, true)
        val customTitle = intent.getStringExtra(EXTRA_ALARM_TITLE)?.takeIf { it.isNotBlank() }
        val customBody = intent.getStringExtra(EXTRA_ALARM_BODY)?.takeIf { it.isNotBlank() }

        // Always enter foreground immediately to satisfy Android 10-15 foreground service contract.
        val notification = buildOngoingNotification(
            deviceId = deviceId,
            socPercent = socPercent,
            thresholdSoc = thresholdSoc,
            packVoltageV = packVoltageV,
            soundTitle = soundTitle,
            isTest = isTest,
            customTitle = customTitle,
            customBody = customBody
        )
        val startedFg = runCatching {
            startForeground(NOTIFICATION_ID, notification)
            true
        }.onFailure { err ->
            Log.e(TAG, "Unable to enter alarm foreground service: ${err.message}", err)
        }.getOrDefault(false)

        val played = SocAlarmAudioController.play(
            context = applicationContext,
            preferredUri = preferredUri,
            soundTitle = soundTitle,
            deviceId = deviceId,
            socPercent = socPercent,
            vibrationEnabled = vibrationEnabled,
            isTest = isTest,
            alertSummary = customTitle,
            onAutoStopped = {
                serviceScope.launch {
                    runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                    stopSelf()
                }
            }
        )

        if (!startedFg || !played) {
            if (!startedFg) {
                Log.w(TAG, "Alarm audio service could not enter foreground; playback=$played")
            }
            if (!played) {
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                stopSelf()
                return START_NOT_STICKY
            }
        }

        // Keep sticky only for genuine active alarms, never for 8-second tests.
        return if (isTest) START_NOT_STICKY else START_STICKY
    }

    override fun onDestroy() {
        SocAlarmAudioController.stop("Alarm service stopped")
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureOngoingChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val existing = nm.getNotificationChannel(CHANNEL_AUDIBLE_ONGOING)
        if (existing != null) return
        val ch = NotificationChannel(
            CHANNEL_AUDIBLE_ONGOING,
            "GIGAPOWERBMS Active Audible Alarm",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Persistent alert displayed while the audible SOC alarm is sounding. Audio plays via Android alarm stream."
            // Sound & vibration are handled directly by SocAlarmAudioController using USAGE_ALARM.
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setBypassDnd(false)
        }
        runCatching { nm.createNotificationChannel(ch) }
    }

    private fun buildOngoingNotification(
        deviceId: String,
        socPercent: Int?,
        thresholdSoc: Int,
        packVoltageV: Double?,
        soundTitle: String,
        isTest: Boolean,
        customTitle: String?,
        customBody: String?
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopReceiverIntent = Intent(this, SocAlarmActionReceiver::class.java).apply {
            action = SocAlarmActionReceiver.ACTION_STOP_ALARM
            putExtra(SocAlarmActionReceiver.EXTRA_DEVICE_ID, deviceId)
        }
        val stopPending = PendingIntent.getBroadcast(
            this,
            NOTIFICATION_ID + 2,
            stopReceiverIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val voltageSuffix = if (packVoltageV != null && packVoltageV.isFinite()) {
            " • ${String.format(java.util.Locale.US, "%.2f", packVoltageV)} V"
        } else {
            ""
        }
        val socText = socPercent?.let { "$it%" } ?: "--"

        val title = when {
            isTest -> "GIGAPOWERBMS — Testing Alarm Sound"
            !customTitle.isNullOrBlank() -> customTitle
            else -> "LOW BATTERY SOC ALARM: $socText"
        }
        val body = when {
            isTest -> "Playing '$soundTitle' on alarm stream (auto-stops in 8s). Tap Stop Alarm to silence immediately."
            !customBody.isNullOrBlank() -> "$customBody Sound: $soundTitle."
            else -> "Battery SOC reached $socText (threshold $thresholdSoc%)$voltageSuffix on $deviceId. Sound: $soundTitle."
        }

        return NotificationCompat.Builder(this, CHANNEL_AUDIBLE_ONGOING)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_pause, "Stop Alarm", stopPending)
            .build()
    }
}
