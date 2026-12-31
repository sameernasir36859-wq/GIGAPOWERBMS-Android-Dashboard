package com.solarwatch.bmspro.alarm

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.solarwatch.bmspro.service.RemoteFirebaseMonitorService
import com.solarwatch.bmspro.sync.RemoteFirebaseDashboardRepository
import com.solarwatch.bmspro.sync.RemoteFreshnessEvaluator
import kotlin.math.roundToInt

/**
 * High-priority Firebase Cloud Messaging service for background / killed-app alarm wakeup.
 *
 * Receives high-priority data-only FCM alarm payloads from Firebase Cloud Functions
 * (`onBatteryTelemetryLowAlarm`) even when MainActivity or the app process was closed,
 * verifies owner identity + deduplication + recency, wakes RemoteFirebaseMonitorService,
 * and launches native USAGE_ALARM audio playback via SocAlarmAudioService.
 */
class GigaPowerFcmService : FirebaseMessagingService() {
    companion object {
        private const val TAG = "GigaPowerFcmSvc"
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.i(TAG, "FCM token refreshed (len=${token.length})")
        runCatching {
            RemoteFirebaseDashboardRepository.getInstance(applicationContext).onFcmTokenRefreshed(token)
        }.onFailure { err ->
            Log.w(TAG, "Failed to sync refreshed FCM token: ${err.message}")
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        val data = remoteMessage.data
        if (data.isEmpty()) {
            Log.d(TAG, "Ignoring empty FCM message")
            return
        }

        val type = data["type"]?.trim().orEmpty()
        if (type.isNotEmpty() && type != "low_battery_alarm" && type != "bms_alarm") {
            Log.d(TAG, "Ignoring non-alarm FCM payload type=$type")
            return
        }

        val repo = RemoteFirebaseDashboardRepository.getInstance(applicationContext)
        val alarmManager = repo.alarmManager

        val deviceId = data["deviceId"]?.trim().orEmpty()
            .ifBlank { repo.getPersistedSelectedDeviceId().orEmpty() }
        if (deviceId.isBlank() || RemoteFreshnessEvaluator.isDemoOrPlaceholderId(null, deviceId)) {
            Log.w(TAG, "Rejecting FCM alarm without valid deviceId ($deviceId)")
            return
        }

        val authUser = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
        val cachedOwnerUid = repo.getCachedVerifiedOwnerUid(deviceId)
        val expectedOwnerUid: String? = when {
            authUser != null && authUser.isEmailVerified -> authUser.uid
            authUser != null -> {
                Log.w(TAG, "Ignoring FCM alarm because Firebase user email is unverified")
                return
            }
            !cachedOwnerUid.isNullOrBlank() -> cachedOwnerUid
            else -> {
                Log.w(TAG, "Ignoring FCM alarm because no verified owner UID is cached")
                return
            }
        }

        val payloadOwnerUid = data["ownerUid"]?.trim()?.takeIf { it.isNotEmpty() }
        val eventId = data["eventId"]?.trim().orEmpty()
            .ifBlank { remoteMessage.messageId?.trim().orEmpty() }
            .ifBlank { "fcm_${deviceId}_${data["timestampMs"] ?: remoteMessage.sentTime}" }

        val timestampMs = data["timestampMs"]?.toLongOrNull()
            ?: remoteMessage.sentTime.takeIf { it > 0L }
        val socPercent = data["socPercent"]?.toDoubleOrNull()?.roundToInt()?.coerceIn(0, 100)
        val packVoltageV = data["packVoltageV"]?.toDoubleOrNull()?.takeIf { it.isFinite() }

        val decision = alarmManager.tryClaimCloudAlarmTrigger(
            deviceId = deviceId,
            eventId = eventId,
            eventTimestampMs = timestampMs,
            nowMs = System.currentTimeMillis(),
            expectedOwnerUid = expectedOwnerUid,
            actualOwnerUid = payloadOwnerUid,
            socPercent = socPercent,
            sourceLabel = "fcm_push"
        )
        if (!decision.accept) {
            Log.i(TAG, "Suppressed FCM alarm $eventId on $deviceId: ${decision.reason}")
            return
        }

        // Ensure background Firebase monitor service is revived to continue tracking recovery.
        RemoteFirebaseMonitorService.ensureStarted(applicationContext)
        runCatching { repo.start() }

        val cfg = alarmManager.loadConfig(deviceId)
        if (!cfg.enabled && type != "bms_alarm") {
            Log.i(TAG, "Low-battery alarm disabled in local config; skipping sound for $eventId")
            return
        }

        if (type == "bms_alarm") {
            val title = data["title"]?.trim().orEmpty()
                .ifBlank { "GIGAPOWERBMS — Hardware Alarm ($deviceId)" }
            val body = data["body"]?.trim().orEmpty()
                .ifBlank { "Active BMS hardware alarm on $deviceId." }
            alarmManager.startBmsCloudAlarm(
                deviceId = deviceId,
                alarmTitle = title,
                alarmBody = body,
                socPercent = socPercent,
                config = cfg
            )
        } else {
            alarmManager.startAudibleSocAlarm(
                deviceId = deviceId,
                socPercent = socPercent ?: cfg.thresholdSoc,
                packVoltageV = packVoltageV,
                config = cfg
            )
        }
    }
}
