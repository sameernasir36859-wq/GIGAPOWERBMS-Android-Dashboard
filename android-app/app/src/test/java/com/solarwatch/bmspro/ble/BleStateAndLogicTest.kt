package com.solarwatch.bmspro.ble

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothProfile
import com.solarwatch.bmspro.data.offline.InMemoryOfflineTelemetryStore
import com.solarwatch.bmspro.protocol.JkTelemetryFrame
import com.solarwatch.bmspro.sync.CloudSyncState
import com.solarwatch.bmspro.sync.CloudSyncStateResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BleStateAndLogicTest {

    @Test
    fun canStartScan_onlyWhenIdle() {
        assertTrue(BleStateLogic.canStartScan(BleConnectionState.DISCONNECTED))
        assertTrue(BleStateLogic.canStartScan(BleConnectionState.DEVICE_SELECTED))
        assertFalse(BleStateLogic.canStartScan(BleConnectionState.SCANNING))
        assertFalse(BleStateLogic.canStartScan(BleConnectionState.CONNECTING))
        assertFalse(BleStateLogic.canStartScan(BleConnectionState.CONNECTED))
    }

    @Test
    fun canInitiateConnect_preventsDuplicateSimultaneousConnections() {
        assertTrue(
            BleStateLogic.canInitiateConnect(
                connectionState = BleConnectionState.DISCONNECTED,
                hasActiveGatt = false,
                requestedAddress = "C8:47:8C:12:34:56",
                activeAddress = null
            )
        )
        assertTrue(
            BleStateLogic.canInitiateConnect(
                connectionState = BleConnectionState.DEVICE_SELECTED,
                hasActiveGatt = false,
                requestedAddress = "C8:47:8C:12:34:56",
                activeAddress = "C8:47:8C:12:34:56"
            )
        )
        assertFalse(
            BleStateLogic.canInitiateConnect(
                connectionState = BleConnectionState.SCANNING,
                hasActiveGatt = false,
                requestedAddress = "C8:47:8C:12:34:56",
                activeAddress = null
            )
        )
        assertFalse(
            BleStateLogic.canInitiateConnect(
                connectionState = BleConnectionState.DISCONNECTED,
                hasActiveGatt = false,
                requestedAddress = "   ",
                activeAddress = null
            )
        )
        assertFalse(
            BleStateLogic.canInitiateConnect(
                connectionState = BleConnectionState.CONNECTING,
                hasActiveGatt = false,
                requestedAddress = "C8:47:8C:12:34:56",
                activeAddress = "C8:47:8C:12:34:56"
            )
        )
        assertFalse(
            BleStateLogic.canInitiateConnect(
                connectionState = BleConnectionState.CONNECTED,
                hasActiveGatt = true,
                requestedAddress = "AA:BB:CC:DD:EE:FF",
                activeAddress = "C8:47:8C:12:34:56"
            )
        )
    }

    @Test
    fun rssiDropFromGoodToWeak_neverDisconnectsOrCallsConnectGattAgain() {
        val guard = SingleAttemptConnectGuard()
        val gattToken = Any()
        assertEquals(BleConnectionState.DEVICE_SELECTED, guard.selectDevice("A4:C1:38:06:B8:4A", rssiDbm = -65))
        val attemptId = guard.tryBeginConnect("A4:C1:38:06:B8:4A")
        assertNotNull(attemptId)
        assertTrue(guard.attachGatt(attemptId!!, gattToken))
        assertTrue(guard.onConnected(gattToken))

        // Drop RSSI from -65 -> -85 -> -90 dBm while connected
        for (rssi in listOf(-65, -85, -90)) {
            guard.onRssiUpdated(rssi)
            assertEquals(BleConnectionState.CONNECTED, guard.state)
            assertSame(gattToken, guard.activeGattToken)
            assertEquals(1, guard.connectGattCallCount)
            assertEquals(0, guard.cleanupCount)
            if (rssi == -85) {
                assertEquals(BleSignalEvaluator.WEAK_SIGNAL_WARNING, guard.signalWarning)
            }
        }
        assertEquals(-90, guard.lastRssiDbm)
        assertEquals(BleSignalEvaluator.VERY_WEAK_SIGNAL_WARNING, guard.signalWarning)
        assertEquals(
            "CONNECTED — VERY WEAK SIGNAL (-90 dBm)",
            BleSignalEvaluator.formatConnectionStatusLabel(guard.state, guard.lastRssiDbm)
        )
    }

    @Test
    fun rssiFluctuatingAroundMinus80Dbm_causesNoConnectionLoop() {
        val guard = SingleAttemptConnectGuard()
        val gattToken = Any()
        guard.selectDevice("A4:C1:38:06:B8:4A", -79)
        val attemptId = guard.tryBeginConnect("A4:C1:38:06:B8:4A")!!
        guard.attachGatt(attemptId, gattToken)
        guard.onConnected(gattToken)

        val sequence = listOf(-78, -81, -79, -83, -80, -82, -77, -85, -76, -88)
        for (rssi in sequence) {
            val (_, warn) = guard.onRssiUpdated(rssi)
            assertEquals(BleConnectionState.CONNECTED, guard.state)
            assertEquals(1, guard.connectGattCallCount)
            assertEquals(0, guard.cleanupCount)
            if (rssi < -80) {
                assertEquals(BleSignalEvaluator.WEAK_SIGNAL_WARNING, warn)
            } else {
                assertNull(warn)
            }
        }
    }

    @Test
    fun repeatedConnectTapsWhileConnecting_allowsOnlyOneGattAttempt() {
        val guard = SingleAttemptConnectGuard()
        guard.selectDevice("A4:C1:38:06:B8:4A")

        val first = guard.tryBeginConnect("A4:C1:38:06:B8:4A")
        val second = guard.tryBeginConnect("A4:C1:38:06:B8:4A")
        val third = guard.tryBeginConnect("A4:C1:38:06:B8:4A")

        assertNotNull(first)
        assertNull(second)
        assertNull(third)
        assertEquals(BleConnectionState.CONNECTING, guard.state)
        assertEquals(1, guard.connectionAttemptCount)
        assertEquals(1, guard.connectGattCallCount)
    }

    @Test
    fun repeatedConnectTapsWhileConnected_rejectsAllDuplicateAttempts() {
        val guard = SingleAttemptConnectGuard()
        val gattToken = Any()
        guard.selectDevice("A4:C1:38:06:B8:4A")
        val attemptId = guard.tryBeginConnect("A4:C1:38:06:B8:4A")!!
        guard.attachGatt(attemptId, gattToken)
        guard.onConnected(gattToken)

        assertNull(guard.tryBeginConnect("A4:C1:38:06:B8:4A"))
        assertNull(guard.tryBeginConnect("C8:47:8C:11:22:33"))
        assertEquals(BleConnectionState.CONNECTED, guard.state)
        assertEquals(1, guard.connectionAttemptCount)
        assertEquals(1, guard.connectGattCallCount)
    }

    @Test
    fun genuineDisconnect_performsExactlyOneCleanupAndNoAutoRetry() {
        val guard = SingleAttemptConnectGuard()
        val gattToken = Any()
        guard.selectDevice("A4:C1:38:06:B8:4A", -83)
        val attemptId = guard.tryBeginConnect("A4:C1:38:06:B8:4A")!!
        guard.attachGatt(attemptId, gattToken)
        guard.onConnected(gattToken)

        assertTrue(guard.tryClaimGenuineDisconnect(gattToken))
        // Duplicate disconnect callback for same GATT handle must be ignored.
        assertFalse(guard.tryClaimGenuineDisconnect(gattToken))

        assertEquals(BleConnectionState.DEVICE_SELECTED, guard.state)
        assertEquals("A4:C1:38:06:B8:4A", guard.selectedAddress)
        assertEquals(1, guard.cleanupCount)
        assertEquals(1, guard.connectGattCallCount)
        assertEquals(-83, guard.lastRssiDbm)
    }

    @Test
    fun staleGattCallbackAfterNewSession_isIgnoredSafely() {
        val guard = SingleAttemptConnectGuard()
        val oldGatt = Any()
        val newGatt = Any()
        guard.selectDevice("A4:C1:38:06:B8:4A")

        val attempt1 = guard.tryBeginConnect("A4:C1:38:06:B8:4A")!!
        guard.attachGatt(attempt1, oldGatt)
        guard.onConnected(oldGatt)
        assertTrue(guard.tryClaimGenuineDisconnect(oldGatt))

        val attempt2 = guard.tryBeginConnect("A4:C1:38:06:B8:4A")!!
        guard.attachGatt(attempt2, newGatt)
        guard.onConnected(newGatt)

        // Late callback from oldGatt must NOT disturb newGatt.
        assertFalse(guard.isCurrentSession(oldGatt))
        assertFalse(guard.onConnected(oldGatt))
        assertFalse(guard.tryClaimGenuineDisconnect(oldGatt))
        // Late timeout from attempt1 must NOT disturb attempt2.
        val (timedOutOld, tokenOld) = guard.tryClaimConnectTimeout(attempt1)
        assertFalse(timedOutOld)
        assertNull(tokenOld)

        assertTrue(guard.isCurrentSession(newGatt))
        assertEquals(BleConnectionState.CONNECTED, guard.state)
        assertSame(newGatt, guard.activeGattToken)
    }

    @Test
    fun connectionTimeout_cleansUpOnceWithoutRetrying() {
        val guard = SingleAttemptConnectGuard()
        val pendingGatt = Any()
        guard.selectDevice("A4:C1:38:06:B8:4A", -87)
        val attemptId = guard.tryBeginConnect("A4:C1:38:06:B8:4A")!!
        guard.attachGatt(attemptId, pendingGatt)

        val (claimed, tokenToClose) = guard.tryClaimConnectTimeout(attemptId)
        assertTrue(claimed)
        assertSame(pendingGatt, tokenToClose)
        // Second timeout firing for same attempt is ignored.
        val (claimedAgain, _) = guard.tryClaimConnectTimeout(attemptId)
        assertFalse(claimedAgain)

        assertEquals(BleConnectionState.DEVICE_SELECTED, guard.state)
        assertEquals("A4:C1:38:06:B8:4A", guard.selectedAddress)
        assertNull(guard.activeGattToken)
        assertEquals(1, guard.cleanupCount)
        assertEquals(1, guard.connectGattCallCount)
    }

    @Test
    fun weakSignalDuringWifiLoss_keepsBleConnectedAndCachesTelemetry() {
        val guard = SingleAttemptConnectGuard()
        val store = InMemoryOfflineTelemetryStore()
        val gattToken = Any()
        guard.selectDevice("A4:C1:38:06:B8:4A", -86)
        val attemptId = guard.tryBeginConnect("A4:C1:38:06:B8:4A")!!
        guard.attachGatt(attemptId, gattToken)
        guard.onConnected(gattToken)

        // Wi-Fi offline while RSSI is weak (-88 dBm)
        val cloudState = CloudSyncStateResolver.resolve(
            networkAvailable = false,
            hasSignedInUser = true,
            emailVerified = true,
            bufferedCount = 1,
            isDraining = false,
            hasError = false
        )
        assertEquals(CloudSyncState.BUFFERING, cloudState)

        guard.onRssiUpdated(-88)
        val frame = JkTelemetryFrame(
            socPercent = 76,
            sohPercent = 99,
            packVoltageV = 26.6,
            packCurrentA = -5.2,
            packPowerW = -138.3,
            remainingCapacityAh = 76.0,
            nominalCapacityAh = 100.0,
            cycleCount = 10L,
            mosfetTempC = 30.0,
            batteryTemp1C = 25.0,
            batteryTemp2C = 25.0,
            balancingCurrentA = 0.0,
            chargeMosfetOn = true,
            dischargeMosfetOn = true,
            balancerEnabled = false,
            alarmMask = 0,
            cells = emptyList(),
            cellAvgV = 3.325,
            cellDiffMv = 4,
            receivedAtWallMs = 1_735_000_005_000L,
            sequenceNumber = 55L
        )
        assertTrue(store.persistIncomingPacketSync("uid_a", "A4_C1_38_06_B8_4A", frame, null, 1_735_000_005_000L))
        assertEquals(BleConnectionState.CONNECTED, guard.state)
        assertEquals(1, guard.connectGattCallCount)
        assertEquals(0, guard.cleanupCount)
        assertEquals(BleSignalEvaluator.WEAK_SIGNAL_WARNING, guard.signalWarning)
    }

    @Test
    fun canEnableNotificationsAndSendCommand_requireExactPrerequisites() {
        assertTrue(
            BleStateLogic.canEnableNotifications(
                BleConnectionState.CONNECTED,
                NotificationStatus.DISABLED,
                servicesDiscovered = true
            )
        )
        assertFalse(
            BleStateLogic.canEnableNotifications(
                BleConnectionState.CONNECTED,
                NotificationStatus.ENABLING,
                servicesDiscovered = true
            )
        )
        assertFalse(
            BleStateLogic.canEnableNotifications(
                BleConnectionState.CONNECTED,
                NotificationStatus.ENABLED,
                servicesDiscovered = true
            )
        )
        assertFalse(
            BleStateLogic.canEnableNotifications(
                BleConnectionState.CONNECTING,
                NotificationStatus.DISABLED,
                servicesDiscovered = true
            )
        )

        assertTrue(
            BleStateLogic.canSendJkCommand(
                BleConnectionState.CONNECTED,
                hasActiveGatt = true,
                hasFfe1Characteristic = true,
                notificationStatus = NotificationStatus.ENABLED
            )
        )
        assertFalse(
            BleStateLogic.canSendJkCommand(
                BleConnectionState.CONNECTED,
                hasActiveGatt = true,
                hasFfe1Characteristic = true,
                notificationStatus = NotificationStatus.ENABLING
            )
        )
        assertFalse(
            BleStateLogic.canSendJkCommand(
                BleConnectionState.CONNECTED,
                hasActiveGatt = true,
                hasFfe1Characteristic = false,
                notificationStatus = NotificationStatus.ENABLED
            )
        )
    }

    @Test
    fun genuineAndManualDisconnect_preserveSelectedDeviceAndLastRssi() {
        val connected = BleSnapshot(
            connectionState = BleConnectionState.CONNECTED,
            selectedDeviceName = "JK-B1A8S0P",
            selectedDeviceAddress = "C8:47:8C:12:34:56",
            lastRssiDbm = -84,
            signalWarning = BleSignalEvaluator.WEAK_SIGNAL_WARNING,
            servicesDiscovered = true,
            notificationStatus = NotificationStatus.ENABLED,
            notificationDetail = "CCCD GATT_SUCCESS",
            lastPacketWallMs = 1_700_000_000_000L,
            lastPacketMonoMs = 5000L,
            lastGattError = "transient"
        )

        val genuine = BleStateLogic.onGenuineDisconnect(connected)
        assertEquals(BleConnectionState.DEVICE_SELECTED, genuine.connectionState)
        assertEquals("C8:47:8C:12:34:56", genuine.selectedDeviceAddress)
        assertEquals("JK-B1A8S0P", genuine.selectedDeviceName)
        assertEquals(-84, genuine.lastRssiDbm)
        assertFalse(genuine.servicesDiscovered)
        assertEquals(NotificationStatus.DISABLED, genuine.notificationStatus)
        assertNull(genuine.lastPacketWallMs)
        assertEquals("transient", genuine.lastGattError)

        val manual = BleStateLogic.onManualDisconnect(connected)
        assertEquals(BleConnectionState.DEVICE_SELECTED, manual.connectionState)
        assertEquals("C8:47:8C:12:34:56", manual.selectedDeviceAddress)
        assertEquals("JK-B1A8S0P", manual.selectedDeviceName)
        assertEquals(NotificationStatus.DISABLED, manual.notificationStatus)
        assertEquals("Disconnected by user", manual.notificationDetail)
        assertNull(manual.lastGattError)
    }

    @Test
    fun normalizeMacAddress_validatesAndFormats() {
        assertEquals("C8:47:8C:12:34:56", BleHelpers.normalizeMacAddress("c8:47:8c:12:34:56"))
        assertEquals("C8:47:8C:12:34:56", BleHelpers.normalizeMacAddress("c8-47-8c-12-34-56"))
        assertEquals("C8:47:8C:12:34:56", BleHelpers.normalizeMacAddress("c8478c123456"))
        assertNull(BleHelpers.normalizeMacAddress("ZZ:47:8C:12:34:56"))
        assertNull(BleHelpers.normalizeMacAddress("12345"))
    }

    @Test
    fun decodeGattStatus_handles133And8AndKnownCodes() {
        assertTrue(BleHelpers.decodeGattStatus(0).contains("GATT_SUCCESS"))
        assertTrue(BleHelpers.decodeGattStatus(133).contains("133"))
        assertTrue(BleHelpers.decodeGattStatus(8).contains("TIMEOUT"))
        assertTrue(BleHelpers.decodeGattStatus(19).contains("PEER_USER"))
        assertTrue(BleHelpers.decodeGattStatus(22).contains("LOCAL_HOST"))
        assertTrue(BleHelpers.decodeGattStatus(62).contains("FAIL_ESTABLISH"))
    }

    @Test
    fun resolveDisplayNameAndUpsert_preserveKnownNamesAndSortJkFirst() {
        val (named, unnamedFlag) = BleHelpers.resolveDisplayName(null, "JK-B1A8S0P", listOf("0000FFE0-0000-1000-8000-00805F9B34FB"))
        assertEquals("JK-B1A8S0P", named)
        assertFalse(unnamedFlag)

        val (unnamedJk, isUnnamedJk) = BleHelpers.resolveDisplayName(null, null, listOf("0000FFE0-0000-1000-8000-00805F9B34FB"))
        assertEquals("Unnamed JK-BMS (FFE0)", unnamedJk)
        assertTrue(isUnnamedJk)

        val (unnamedPlain, isUnnamedPlain) = BleHelpers.resolveDisplayName("", "   ", emptyList())
        assertEquals("Unnamed BLE Device", unnamedPlain)
        assertTrue(isUnnamedPlain)

        val list1 = BleHelpers.upsertDevice(
            emptyList(),
            ScannedBleDevice("Unnamed BLE Device", "05:95:6C:98:32:81", -45, isLikelyJkBms = false, isUnnamed = true)
        )
        val list2 = BleHelpers.upsertDevice(
            list1,
            ScannedBleDevice("JK-B1A8S0P", "C8:47:8C:11:22:33", -70, listOf("0000FFE0-0000-1000-8000-00805F9B34FB"), isLikelyJkBms = true, isUnnamed = false)
        )
        assertEquals("C8:47:8C:11:22:33", list2.first().address)

        // Subsequent empty-name advertisement must NOT overwrite known device name
        val list3 = BleHelpers.upsertDevice(
            list2,
            ScannedBleDevice("Unnamed BLE Device", "c8:47:8c:11:22:33", -62, isLikelyJkBms = false, isUnnamed = true)
        )
        val updated = list3.firstOrNull { it.address == "C8:47:8C:11:22:33" }
        assertNotNull(updated)
        assertEquals("JK-B1A8S0P", updated?.name)
        assertFalse(updated?.isUnnamed ?: true)
        assertEquals(-62, updated?.rssi)
    }

    @Test
    fun isValidGattCallback_rejectsStaleOrNullGatt() {
        assertTrue(BleStateLogic.isValidGattCallback(activeGattPresent = true, sameInstance = true))
        assertFalse(BleStateLogic.isValidGattCallback(activeGattPresent = true, sameInstance = false))
        assertFalse(BleStateLogic.isValidGattCallback(activeGattPresent = false, sameInstance = true))
    }

    @Test
    fun resolveConnectionStateEvent_neverReportsConnectedOnErrorStatus133() {
        assertEquals(
            ConnectionStateDecision.CONNECTED,
            BleStateLogic.resolveConnectionStateEvent(BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        )
        assertEquals(
            ConnectionStateDecision.DISCONNECTED,
            BleStateLogic.resolveConnectionStateEvent(BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
        )
        assertEquals(
            ConnectionStateDecision.ERROR_DISCONNECT,
            BleStateLogic.resolveConnectionStateEvent(133, BluetoothProfile.STATE_CONNECTED)
        )
        assertEquals(
            ConnectionStateDecision.ERROR_DISCONNECT,
            BleStateLogic.resolveConnectionStateEvent(133, BluetoothProfile.STATE_DISCONNECTED)
        )
        assertEquals(
            ConnectionStateDecision.ERROR_DISCONNECT,
            BleStateLogic.resolveConnectionStateEvent(8, BluetoothProfile.STATE_DISCONNECTED)
        )
        assertEquals(
            ConnectionStateDecision.ERROR_DISCONNECT,
            BleStateLogic.resolveConnectionStateEvent(19, BluetoothProfile.STATE_DISCONNECTED)
        )
        assertEquals(
            ConnectionStateDecision.ERROR_DISCONNECT,
            BleStateLogic.resolveConnectionStateEvent(62, BluetoothProfile.STATE_DISCONNECTED)
        )
    }

    @Test
    fun decodeBluetoothStatusCode_decodesApi33WriteErrorCodes() {
        assertTrue(BleHelpers.decodeBluetoothStatusCode(0).contains("SUCCESS"))
        assertTrue(BleHelpers.decodeBluetoothStatusCode(2).contains("ERROR_PROFILE_SERVICE_NOT_BOUND"))
        assertTrue(BleHelpers.decodeBluetoothStatusCode(6).contains("ERROR_MISSING_BLUETOOTH_CONNECT_PERMISSION"))
        assertTrue(BleHelpers.decodeBluetoothStatusCode(9).contains("ERROR_DEVICE_NOT_CONNECTED"))
        assertTrue(BleHelpers.decodeBluetoothStatusCode(200).contains("ERROR_GATT_WRITE_NOT_ALLOWED"))
        assertTrue(BleHelpers.decodeBluetoothStatusCode(201).contains("ERROR_GATT_WRITE_REQUEST_BUSY"))
        assertTrue(BleHelpers.decodeBluetoothStatusCode(999).contains("999"))
    }

    @Test
    fun offlineManualBleWorkflow_succeedsWithoutWifiInternetFirebaseOrAuth() {
        // Cloud completely offline and unauthenticated (no Wi-Fi, no Internet, no Firebase Auth).
        assertEquals(
            CloudSyncState.OFFLINE,
            CloudSyncStateResolver.resolve(
                networkAvailable = false,
                hasSignedInUser = false,
                emailVerified = false,
                bufferedCount = 0,
                isDraining = false,
                hasError = false
            )
        )

        val guard = SingleAttemptConnectGuard()
        val store = InMemoryOfflineTelemetryStore()
        val gattToken = Any()

        // 1. Manual SCAN -> stop -> SELECT -> CONNECT while offline and unauthenticated.
        assertEquals(BleConnectionState.SCANNING, guard.setScanning(true))
        assertEquals(BleConnectionState.DISCONNECTED, guard.setScanning(false))
        assertEquals(BleConnectionState.DEVICE_SELECTED, guard.selectDevice("A4:C1:38:06:B8:4A", rssiDbm = -68))
        val attemptId = guard.tryBeginConnect("A4:C1:38:06:B8:4A")
        assertNotNull(attemptId)
        assertEquals(BleConnectionState.CONNECTING, guard.state)
        assertTrue(guard.attachGatt(attemptId!!, gattToken))

        // 2. Genuine GATT_SUCCESS + STATE_CONNECTED transitions to CONNECTED.
        assertEquals(
            ConnectionStateDecision.CONNECTED,
            BleStateLogic.resolveConnectionStateEvent(BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        )
        assertTrue(guard.onConnected(gattToken))
        assertEquals(BleConnectionState.CONNECTED, guard.state)
        assertEquals(1, guard.connectGattCallCount)
        assertEquals(0, guard.cleanupCount)

        // 3. FFE1 CCCD enablement and commands require ONLY BLE readiness (no network/auth).
        assertTrue(
            BleStateLogic.canEnableNotifications(
                guard.state,
                NotificationStatus.DISABLED,
                servicesDiscovered = true
            )
        )
        assertTrue(
            BleStateLogic.canSendJkCommand(
                guard.state,
                hasActiveGatt = true,
                hasFfe1Characteristic = true,
                notificationStatus = NotificationStatus.ENABLED
            )
        )

        // 4. Live telemetry arrives while offline and unauthenticated; persisted locally without touching BLE.
        val offlineFrame = JkTelemetryFrame(
            socPercent = 64,
            sohPercent = 99,
            packVoltageV = 26.4,
            packCurrentA = -8.5,
            packPowerW = -224.4,
            remainingCapacityAh = 64.0,
            nominalCapacityAh = 100.0,
            cycleCount = 12L,
            mosfetTempC = 31.0,
            batteryTemp1C = 26.0,
            batteryTemp2C = 25.5,
            balancingCurrentA = 0.0,
            chargeMosfetOn = true,
            dischargeMosfetOn = true,
            balancerEnabled = false,
            alarmMask = 0,
            cells = emptyList(),
            cellAvgV = 3.30,
            cellDiffMv = 5,
            receivedAtWallMs = 1_735_100_001_000L,
            sequenceNumber = 101L
        )
        assertTrue(
            store.persistIncomingPacketSync(
                ownerUid = null,
                rawDeviceId = "A4_C1_38_06_B8_4A",
                frame = offlineFrame,
                deviceInfo = null,
                nowWallMs = 1_735_100_001_000L,
                localRetainedOnly = true
            )
        )
        assertEquals(BleConnectionState.CONNECTED, guard.state)
        assertSame(gattToken, guard.activeGattToken)

        // 5. Internet returns before auth (AUTH_REQUIRED), then auth returns (ONLINE) — BLE never disconnects or restarts.
        assertEquals(
            CloudSyncState.AUTH_REQUIRED,
            CloudSyncStateResolver.resolve(
                networkAvailable = true,
                hasSignedInUser = false,
                emailVerified = false,
                bufferedCount = 0,
                isDraining = false,
                hasError = false
            )
        )
        assertEquals(
            CloudSyncState.ONLINE,
            CloudSyncStateResolver.resolve(
                networkAvailable = true,
                hasSignedInUser = true,
                emailVerified = true,
                bufferedCount = 0,
                isDraining = false,
                hasError = false
            )
        )
        assertEquals(BleConnectionState.CONNECTED, guard.state)
        assertSame(gattToken, guard.activeGattToken)
        assertEquals(1, guard.connectGattCallCount)
        assertEquals(0, guard.cleanupCount)

        // 6. Only manual DISCONNECT tears down the active GATT.
        val closedToken = guard.claimManualDisconnect()
        assertSame(gattToken, closedToken)
        assertEquals(BleConnectionState.DEVICE_SELECTED, guard.state)
        assertNull(guard.activeGattToken)
        assertEquals(1, guard.cleanupCount)
        assertEquals(1, guard.connectGattCallCount)
    }

    @Test
    fun offlineStatus133DuringConnect_cleansUpOnceWithoutAutoRetry() {
        val guard = SingleAttemptConnectGuard()
        val gattToken = Any()
        guard.selectDevice("A4:C1:38:06:B8:4A", rssiDbm = -72)
        val attemptId = guard.tryBeginConnect("A4:C1:38:06:B8:4A")!!
        assertTrue(guard.attachGatt(attemptId, gattToken))

        // Immediate GATT status 133 error while offline.
        assertEquals(
            ConnectionStateDecision.ERROR_DISCONNECT,
            BleStateLogic.resolveConnectionStateEvent(133, BluetoothProfile.STATE_CONNECTED)
        )
        assertTrue(guard.tryClaimGenuineDisconnect(gattToken))
        // Duplicate callback for same failed GATT handle is ignored.
        assertFalse(guard.tryClaimGenuineDisconnect(gattToken))

        assertEquals(BleConnectionState.DEVICE_SELECTED, guard.state)
        assertEquals("A4:C1:38:06:B8:4A", guard.selectedAddress)
        assertNull(guard.activeGattToken)
        assertEquals(1, guard.cleanupCount)
        assertEquals(1, guard.connectGattCallCount)
    }
}
