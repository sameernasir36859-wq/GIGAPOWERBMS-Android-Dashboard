package com.solarwatch.bmspro.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LowBatteryAlarmTest {
    private val nowMs = 1_760_000_000_000L
    private val defaultConfig = LowBatteryAlarmConfig(
        enabled = true,
        thresholdSoc = 60,
        rearmAboveSoc = 62,
        soundEnabled = true,
        vibrationEnabled = true
    )

    @Test
    fun triggersOnceAtThresholdAndPreventsRepeatedAlerts() {
        val armed = LowBatteryAlarmState(triggered = false)

        val first = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = armed,
            socPercent = 60,
            frameTimestampWallMs = nowMs - 2_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = true
        )
        assertEquals(AlarmEvaluationAction.TRIGGER, first.action)
        assertTrue(first.nextState.triggered)
        assertEquals(60, first.nextState.lastTriggeredSoc)
        assertEquals("android_gateway", first.nextState.lastTriggeredSource)

        val repeat = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = first.nextState,
            socPercent = 58,
            frameTimestampWallMs = nowMs - 1_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = true
        )
        assertEquals(AlarmEvaluationAction.NONE, repeat.action)
        assertEquals("already_triggered", repeat.reason)
        assertTrue(repeat.nextState.triggered)
    }

    @Test
    fun holdsInsideHysteresisBandAndRearmsStrictlyAboveRearmThreshold() {
        val triggeredState = LowBatteryAlarmState(triggered = true, lastTriggeredSoc = 59)

        val at61 = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = triggeredState,
            socPercent = 61,
            frameTimestampWallMs = nowMs - 1_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = true
        )
        assertEquals(AlarmEvaluationAction.NONE, at61.action)
        assertEquals("hysteresis_hold", at61.reason)
        assertTrue(at61.nextState.triggered)

        val at62 = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = triggeredState,
            socPercent = 62,
            frameTimestampWallMs = nowMs - 1_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = true
        )
        assertEquals(AlarmEvaluationAction.NONE, at62.action)
        assertEquals("hysteresis_hold", at62.reason)
        assertTrue(at62.nextState.triggered)

        val at63 = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = triggeredState,
            socPercent = 63,
            frameTimestampWallMs = nowMs - 1_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = true
        )
        assertEquals(AlarmEvaluationAction.REARM, at63.action)
        assertFalse(at63.nextState.triggered)
        assertEquals(nowMs, at63.nextState.lastRearmedAtMs)

        // Subsequent drop back to 60% triggers a fresh episode.
        val nextEpisode = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = at63.nextState,
            socPercent = 60,
            frameTimestampWallMs = nowMs,
            nowWallMs = nowMs + 10_000L,
            sourceIsHardwareBle = true,
            bleConnected = true
        )
        assertEquals(AlarmEvaluationAction.TRIGGER, nextEpisode.action)
        assertTrue(nextEpisode.nextState.triggered)
    }

    @Test
    fun rejectsStaleTelemetryDisconnectedDemoAndOwnerMismatch() {
        val armed = LowBatteryAlarmState(triggered = false)

        val stale = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = armed,
            socPercent = 50,
            frameTimestampWallMs = nowMs - 120_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = true
        )
        assertEquals(AlarmEvaluationAction.NONE, stale.action)
        assertEquals("stale_telemetry", stale.reason)

        val disconnected = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = armed,
            socPercent = 50,
            frameTimestampWallMs = nowMs - 1_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = false
        )
        assertEquals(AlarmEvaluationAction.NONE, disconnected.action)
        assertEquals("ble_disconnected", disconnected.reason)

        val demo = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = armed,
            socPercent = 50,
            frameTimestampWallMs = nowMs - 1_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = false,
            bleConnected = true
        )
        assertEquals(AlarmEvaluationAction.NONE, demo.action)
        assertEquals("non_hardware_source", demo.reason)

        val wrongOwner = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = armed,
            socPercent = 50,
            frameTimestampWallMs = nowMs - 1_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = true,
            expectedOwnerUid = "owner_a",
            actualOwnerUid = "owner_b"
        )
        assertEquals(AlarmEvaluationAction.NONE, wrongOwner.action)
        assertEquals("owner_mismatch", wrongOwner.reason)
    }

    @Test
    fun normalizesConfigAndRespectsDisabledFlagAndOfflineIndependence() {
        val normalized = LowBatteryAlarmConfig.normalized(
            enabled = true,
            thresholdSoc = 150,
            rearmAboveSoc = 10
        )
        assertEquals(99, normalized.thresholdSoc)
        assertEquals(99, normalized.rearmAboveSoc)

        val disabled = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig.copy(enabled = false),
            currentState = LowBatteryAlarmState(triggered = false),
            socPercent = 45,
            frameTimestampWallMs = nowMs - 1_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = true
        )
        assertEquals(AlarmEvaluationAction.NONE, disabled.action)
        assertEquals("alarm_disabled", disabled.reason)

        // Offline local evaluation passes without any ownerUid or cloud connectivity.
        val offlineTrigger = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = LowBatteryAlarmState(triggered = false),
            socPercent = 59,
            frameTimestampWallMs = nowMs - 1_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = true,
            expectedOwnerUid = null,
            actualOwnerUid = null
        )
        assertEquals(AlarmEvaluationAction.TRIGGER, offlineTrigger.action)
    }

    @Test
    fun selectsDistinctAndroid8NotificationChannelForEachSoundVibrationCombo() {
        assertEquals(LowBatteryAlarmManager.CHANNEL_SV, LowBatteryAlarmManager.channelIdFor(true, true))
        assertEquals(LowBatteryAlarmManager.CHANNEL_S, LowBatteryAlarmManager.channelIdFor(true, false))
        assertEquals(LowBatteryAlarmManager.CHANNEL_V, LowBatteryAlarmManager.channelIdFor(false, true))
        assertEquals(LowBatteryAlarmManager.CHANNEL_SILENT, LowBatteryAlarmManager.channelIdFor(false, false))
    }

    @Test
    fun preservesAcknowledgedFlagUntilRearmAndClearsOnRecovery() {
        val acked = LowBatteryAlarmState(
            triggered = true,
            acknowledged = true,
            lastTriggeredSoc = 59,
            lastAcknowledgedAtMs = nowMs - 5_000L
        )

        val stillLow = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = acked,
            socPercent = 58,
            frameTimestampWallMs = nowMs - 1_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = true
        )
        assertEquals(AlarmEvaluationAction.NONE, stillLow.action)
        assertTrue(stillLow.nextState.triggered)
        assertTrue(stillLow.nextState.acknowledged)

        val hysteresis = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = acked,
            socPercent = 62,
            frameTimestampWallMs = nowMs - 1_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = true
        )
        assertEquals(AlarmEvaluationAction.NONE, hysteresis.action)
        assertTrue(hysteresis.nextState.acknowledged)

        val recovered = LowBatteryAlarmEvaluator.evaluate(
            config = defaultConfig,
            currentState = acked,
            socPercent = 63,
            frameTimestampWallMs = nowMs - 1_000L,
            nowWallMs = nowMs,
            sourceIsHardwareBle = true,
            bleConnected = true
        )
        assertEquals(AlarmEvaluationAction.REARM, recovered.action)
        assertFalse(recovered.nextState.triggered)
        assertFalse(recovered.nextState.acknowledged)
    }

    @Test
    fun reportsHonestAlarmVolumeAndDndGuidance() {
        val dndBlocked = LowBatteryAlarmManager.buildVolumeGuidance(
            streamVolume = 5,
            streamMaxVolume = 7,
            dndActive = true,
            dndPolicyAccessGranted = false
        )
        assertTrue(dndBlocked.contains("Do Not Disturb", ignoreCase = true))
        assertTrue(dndBlocked.contains("not granted", ignoreCase = true))

        val muted = LowBatteryAlarmManager.buildVolumeGuidance(
            streamVolume = 0,
            streamMaxVolume = 7,
            dndActive = false,
            dndPolicyAccessGranted = false
        )
        assertTrue(muted.contains("muted", ignoreCase = true))

        val low = LowBatteryAlarmManager.buildVolumeGuidance(
            streamVolume = 2,
            streamMaxVolume = 7,
            dndActive = false,
            dndPolicyAccessGranted = false
        )
        assertTrue(low.contains("low", ignoreCase = true))

        val ready = LowBatteryAlarmManager.buildVolumeGuidance(
            streamVolume = 6,
            streamMaxVolume = 7,
            dndActive = false,
            dndPolicyAccessGranted = false
        )
        assertTrue(ready.contains("6/7"))
    }

    @Test
    fun remoteGatewayAlarmTriggersOnlyOnFreshHardwareRtdbTelemetry() {
        val armed = LowBatteryAlarmState(triggered = false)

        val rtdbDown = LowBatteryAlarmEvaluator.evaluateRemoteGateway(
            config = defaultConfig,
            currentState = armed,
            socPercent = 52,
            frameTimestampServerMs = nowMs - 2_000L,
            serverNowMs = nowMs,
            sourceMode = "hardware_ble",
            gatewayOnline = true,
            rtdbConnected = false,
            expectedOwnerUid = "owner_1",
            actualOwnerUid = "owner_1"
        )
        assertEquals(AlarmEvaluationAction.NONE, rtdbDown.action)
        assertEquals("rtdb_disconnected", rtdbDown.reason)

        val gatewayOffline = LowBatteryAlarmEvaluator.evaluateRemoteGateway(
            config = defaultConfig,
            currentState = armed,
            socPercent = 52,
            frameTimestampServerMs = nowMs - 2_000L,
            serverNowMs = nowMs,
            sourceMode = "hardware_ble",
            gatewayOnline = false,
            rtdbConnected = true,
            expectedOwnerUid = "owner_1",
            actualOwnerUid = "owner_1"
        )
        assertEquals(AlarmEvaluationAction.NONE, gatewayOffline.action)
        assertEquals("gateway_offline", gatewayOffline.reason)

        val demoBlocked = LowBatteryAlarmEvaluator.evaluateRemoteGateway(
            config = defaultConfig,
            currentState = armed,
            socPercent = 52,
            frameTimestampServerMs = nowMs - 2_000L,
            serverNowMs = nowMs,
            sourceMode = "demo_sim",
            gatewayOnline = true,
            rtdbConnected = true,
            expectedOwnerUid = "owner_1",
            actualOwnerUid = "owner_1"
        )
        assertEquals(AlarmEvaluationAction.NONE, demoBlocked.action)
        assertEquals("non_hardware_source", demoBlocked.reason)

        val staleRemote = LowBatteryAlarmEvaluator.evaluateRemoteGateway(
            config = defaultConfig,
            currentState = armed,
            socPercent = 52,
            frameTimestampServerMs = nowMs - 90_000L,
            serverNowMs = nowMs,
            sourceMode = "hardware_ble",
            gatewayOnline = true,
            rtdbConnected = true,
            expectedOwnerUid = "owner_1",
            actualOwnerUid = "owner_1"
        )
        assertEquals(AlarmEvaluationAction.NONE, staleRemote.action)
        assertEquals("stale_telemetry", staleRemote.reason)

        val validRemote = LowBatteryAlarmEvaluator.evaluateRemoteGateway(
            config = defaultConfig,
            currentState = armed,
            socPercent = 58,
            frameTimestampServerMs = nowMs - 4_000L,
            serverNowMs = nowMs,
            sourceMode = "hardware_ble",
            gatewayOnline = true,
            rtdbConnected = true,
            expectedOwnerUid = "owner_1",
            actualOwnerUid = "owner_1"
        )
        assertEquals(AlarmEvaluationAction.TRIGGER, validRemote.action)
        assertTrue(validRemote.nextState.triggered)
        assertEquals(58, validRemote.nextState.lastTriggeredSoc)
    }

    @Test
    fun cloudAlarmEvaluatorRejectsHistoricalDuplicateAndOwnerMismatchEvents() {
        val processed = setOf("low_dev1_old", "alarm_fw_001")

        val staleHistory = CloudAlarmEventEvaluator.shouldAcceptCloudAlarm(
            eventId = "low_dev1_very_old",
            eventTimestampMs = nowMs - (CloudAlarmEventEvaluator.MAX_CLOUD_ALARM_AGE_MS + 5_000L),
            nowMs = nowMs,
            expectedOwnerUid = "owner_1",
            actualOwnerUid = "owner_1",
            processedEventIds = processed,
            lastAcknowledgedAtMs = 0L
        )
        assertFalse(staleHistory.accept)
        assertEquals("stale_or_historical", staleHistory.reason)

        val duplicate = CloudAlarmEventEvaluator.shouldAcceptCloudAlarm(
            eventId = "alarm_fw_001",
            eventTimestampMs = nowMs - 5_000L,
            nowMs = nowMs,
            expectedOwnerUid = "owner_1",
            actualOwnerUid = "owner_1",
            processedEventIds = processed,
            lastAcknowledgedAtMs = 0L
        )
        assertFalse(duplicate.accept)
        assertEquals("duplicate_event_id", duplicate.reason)

        val beforeAck = CloudAlarmEventEvaluator.shouldAcceptCloudAlarm(
            eventId = "low_dev1_new_id",
            eventTimestampMs = nowMs - 10_000L,
            nowMs = nowMs,
            expectedOwnerUid = "owner_1",
            actualOwnerUid = "owner_1",
            processedEventIds = processed,
            lastAcknowledgedAtMs = nowMs - 5_000L
        )
        assertFalse(beforeAck.accept)
        assertEquals("before_last_acknowledgement", beforeAck.reason)

        val wrongOwner = CloudAlarmEventEvaluator.shouldAcceptCloudAlarm(
            eventId = "low_dev1_fresh",
            eventTimestampMs = nowMs - 2_000L,
            nowMs = nowMs,
            expectedOwnerUid = "owner_1",
            actualOwnerUid = "owner_2",
            processedEventIds = processed,
            lastAcknowledgedAtMs = 0L
        )
        assertFalse(wrongOwner.accept)
        assertEquals("owner_mismatch", wrongOwner.reason)

        val accepted = CloudAlarmEventEvaluator.shouldAcceptCloudAlarm(
            eventId = "low_dev1_fresh",
            eventTimestampMs = nowMs - 2_000L,
            nowMs = nowMs,
            expectedOwnerUid = "owner_1",
            actualOwnerUid = "owner_1",
            processedEventIds = processed,
            lastAcknowledgedAtMs = nowMs - 60_000L
        )
        assertTrue(accepted.accept)
        assertEquals("accepted", accepted.reason)
    }
}

