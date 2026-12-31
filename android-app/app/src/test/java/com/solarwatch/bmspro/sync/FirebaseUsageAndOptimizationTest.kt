package com.solarwatch.bmspro.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class FirebaseUsageAndOptimizationTest {

    @Test
    fun officialFirestoreProfilesDoNotAssume40kWritesByDefault() {
        val defaults = FirebaseOptimizationConfig()
        assertEquals(FirestoreQuotaProfile.UNVERIFIED, defaults.referenceQuotaProfile)
        assertNull(FirestoreQuotaProfile.UNVERIFIED.readLimit)
        assertNull(FirestoreQuotaProfile.UNVERIFIED.writeLimit)
        assertNull(FirestoreQuotaProfile.UNVERIFIED.deleteLimit)

        assertEquals(50_000L, FirestoreQuotaProfile.STANDARD.readLimit)
        assertEquals(20_000L, FirestoreQuotaProfile.STANDARD.writeLimit)
        assertEquals(20_000L, FirestoreQuotaProfile.STANDARD.deleteLimit)
        assertFalse(FirestoreQuotaProfile.STANDARD.deletesCountInWrites)

        assertEquals(50_000L, FirestoreQuotaProfile.ENTERPRISE.readLimit)
        assertEquals(40_000L, FirestoreQuotaProfile.ENTERPRISE.writeLimit)
        assertNull(FirestoreQuotaProfile.ENTERPRISE.deleteLimit)
        assertTrue(FirestoreQuotaProfile.ENTERPRISE.deletesCountInWrites)
        assertEquals(50_000L, FirestoreQuotaProfile.ENTERPRISE.realtimeUpdateLimit)
    }

    @Test
    fun quotaWarningsHandleUnavailableNullCapsAndThresholds() {
        val unavail = QuotaWarningEvaluator.evaluate(100L, null)
        assertEquals(QuotaSeverity.UNAVAILABLE, unavail.severity)
        assertNull(unavail.percent)
        assertNull(unavail.remaining)

        assertNull(QuotaWarningEvaluator.evaluate(10_000L, 50_000L).highestThresholdCrossed)
        assertEquals(50, QuotaWarningEvaluator.evaluate(25_000L, 50_000L).highestThresholdCrossed)
        assertEquals(70, QuotaWarningEvaluator.evaluate(35_000L, 50_000L).highestThresholdCrossed)
        assertEquals(85, QuotaWarningEvaluator.evaluate(42_500L, 50_000L).highestThresholdCrossed)

        val crit = QuotaWarningEvaluator.evaluate(48_000L, 50_000L)
        assertEquals(95, crit.highestThresholdCrossed)
        assertEquals(QuotaSeverity.CRITICAL, crit.severity)
        assertEquals(2_000L, crit.remaining)
    }

    @Test
    fun configDeduplicatorSkipsUnchangedSignaturesOnly() {
        val sig1 = ConfigWriteDeduplicator.computeSignature(mapOf("b" to "2", "a" to "1"))
        val sig2 = ConfigWriteDeduplicator.computeSignature(mapOf("a" to "1", "b" to "2"))
        val sig3 = ConfigWriteDeduplicator.computeSignature(mapOf("a" to "1", "b" to "3"))

        assertEquals(sig1, sig2)
        assertTrue(ConfigWriteDeduplicator.shouldSkip(sig1, sig2, dedupeEnabled = true))
        assertFalse(ConfigWriteDeduplicator.shouldSkip(sig1, sig2, dedupeEnabled = false))
        assertFalse(ConfigWriteDeduplicator.shouldSkip(sig1, sig3, dedupeEnabled = true))
    }

    @Test
    fun historyBatcherRetainsFailedUploads() = runBlocking {
        val batcher = HistoryUploadBatcher<Int>(maxBatchSize = 2)
        batcher.enqueue(1)
        batcher.enqueue(2)
        batcher.enqueue(3)

        val failed = batcher.flush(nowMs = 1_000L) { false }
        assertFalse(failed)
        assertEquals(3, batcher.pendingCount())

        val sent = mutableListOf<Int>()
        val ok = batcher.flush(nowMs = 2_000L) { batch ->
            sent.addAll(batch)
            true
        }
        assertTrue(ok)
        assertEquals(listOf(1, 2), sent)
        assertEquals(1, batcher.pendingCount())
    }

    @Test
    fun trackerDistinguishesCallbacksRequestsBytesAndTimeZoneBoundaries() {
        val tracker = FirebaseUsageTracker(context = null)
        assertFalse(tracker.snapshot.value.rtdbBytesMeasured)

        // 2026-12-25 18:00 UTC and 21:00 UTC split across midnight in UTC+5
        val tz = TimeZone.getTimeZone("GMT+05:00")
        val ts1 = 1_798_221_600_000L // 2026-12-25 18:00:00 UTC -> Dec 25 23:00 GMT+5
        val ts2 = 1_798_232_400_000L // 2026-12-25 21:00:00 UTC -> Dec 26 02:00 GMT+5

        tracker.recordFirestoreRead(5L, nowMs = ts1)
        tracker.recordFirestoreWrite(2L, nowMs = ts2)
        tracker.recordWriteAvoided(4L, nowMs = ts2)
        tracker.recordRtdbWrite(300L, nowMs = ts1)
        tracker.recordRtdbRead(100L, nowMs = ts1)
        tracker.recordRtdbListenerCallback(150L, nowMs = ts2)
        tracker.recordAuthEvent(isError = true, nowMs = ts2)
        tracker.setListenerCounts(firestoreCount = 1, rtdbCount = 2, duplicatesPreventedDelta = 3L)

        val d7 = tracker.aggregate(UsageRange.D7, nowMs = ts2, timeZone = tz)
        assertEquals(2, d7.buckets.size)
        assertEquals(5L, d7.totalFsReads)
        assertEquals(2L, d7.totalFsWrites)
        assertEquals(2L, d7.totalRtdbRequests)
        assertEquals(1L, d7.totalRtdbCallbacks)

        val snap = tracker.snapshot.value
        assertTrue(snap.rtdbBytesMeasured)
        assertEquals(550L, snap.rtdbBytesEstimated)
        assertEquals(3L, snap.estimatedReadsSaved)
        assertEquals(4L, snap.estimatedWritesSaved)
    }

    @Test
    fun utf8EstimatorCountsMultiByteCharactersAccurately() {
        val label = "Café · بیٹری · 🔋"
        val payload = mapOf("name" to "GIGAPOWERBMS", "note" to label)
        val est = Utf8PayloadEstimator.estimateBytes(payload)
        assertTrue(est != null && est > 0L)
        val naiveLength = "{\"name\":\"GIGAPOWERBMS\",\"note\":\"$label\"}".length.toLong()
        assertTrue("Expected UTF-8 bytes ($est) > UTF-16 length ($naiveLength)", est!! > naiveLength)
    }

    @Test
    fun rtdbPublishThrottleRespectsIntervalAndClockSkew() {
        assertFalse(RtdbPublishThrottle.shouldThrottle(0L, 1_000L, 1_000L))
        assertTrue(RtdbPublishThrottle.shouldThrottle(1_000L, 1_450L, 1_000L))
        assertFalse(RtdbPublishThrottle.shouldThrottle(1_000L, 2_000L, 1_000L))
        assertFalse(RtdbPublishThrottle.shouldThrottle(5_000L, 4_000L, 1_000L))
        assertFalse(RtdbPublishThrottle.shouldThrottle(1_000L, 1_200L, 0L))
    }

    @Test
    fun telemetryMirrorDeduplicatorSkipsIdenticalDigestsWhenEnabled() {
        val d1 = TelemetryMirrorDeduplicator.computeDigest(
            socPercent = 72,
            packVoltageV = 52.81,
            packCurrentA = -12.34,
            packPowerW = -651.7,
            mosfetTempC = 31.2,
            batteryTemp1C = 28.5,
            batteryTemp2C = 29.0,
            chargeMosfetOn = true,
            dischargeMosfetOn = true,
            alarmMask = 0
        )
        val d2 = TelemetryMirrorDeduplicator.computeDigest(
            socPercent = 72,
            packVoltageV = 52.81,
            packCurrentA = -12.34,
            packPowerW = -651.7,
            mosfetTempC = 31.2,
            batteryTemp1C = 28.5,
            batteryTemp2C = 29.0,
            chargeMosfetOn = true,
            dischargeMosfetOn = true,
            alarmMask = 0
        )
        val d3 = TelemetryMirrorDeduplicator.computeDigest(
            socPercent = 72,
            packVoltageV = 52.81,
            packCurrentA = -12.34,
            packPowerW = -651.7,
            mosfetTempC = 31.2,
            batteryTemp1C = 28.5,
            batteryTemp2C = 29.0,
            chargeMosfetOn = false,
            dischargeMosfetOn = true,
            alarmMask = 0
        )
        assertTrue(TelemetryMirrorDeduplicator.shouldSkip(d1, d2, dedupeEnabled = true))
        assertFalse(TelemetryMirrorDeduplicator.shouldSkip(d1, d2, dedupeEnabled = false))
        assertFalse(TelemetryMirrorDeduplicator.shouldSkip(d1, d3, dedupeEnabled = true))
        assertFalse(TelemetryMirrorDeduplicator.shouldSkip(null, d1, dedupeEnabled = true))
    }

    @Test
    fun pausedMonitoringDoesNotIncrementCountersOrBuckets() {
        val tracker = FirebaseUsageTracker(context = null)
        tracker.updateConfig { it.copy(autoUsageMonitoring = false) }
        tracker.recordFirestoreRead(5L)
        tracker.recordFirestoreWrite(3L)
        tracker.recordRtdbWrite(250L)
        tracker.recordRtdbRead(100L)
        tracker.recordRtdbListenerCallback(80L)
        tracker.recordAuthEvent(isError = true)

        val snap = tracker.snapshot.value
        assertEquals(0L, snap.fsReads)
        assertEquals(0L, snap.fsWrites)
        assertEquals(0L, snap.rtdbReads)
        assertEquals(0L, snap.rtdbWrites)
        assertEquals(0L, snap.rtdbCallbacks)
        assertEquals(0L, snap.authEvents)
        assertFalse(snap.rtdbBytesMeasured)
        assertTrue(snap.buckets.isEmpty())
    }

    @Test
    fun unmeasuredRtdbBytesStayFlaggedFalseAndListenerCountsDoNotDoubleCount() {
        val tracker = FirebaseUsageTracker(context = null)
        tracker.recordRtdbWrite(bytesEst = null)
        assertFalse(tracker.snapshot.value.rtdbBytesMeasured)
        assertEquals(1L, tracker.snapshot.value.rtdbWrites)

        tracker.setListenerCounts(firestoreCount = 1, rtdbCount = 2)
        tracker.setListenerCounts(firestoreCount = 1, rtdbCount = 2)
        assertEquals(1, tracker.snapshot.value.activeFirestoreListeners)
        assertEquals(2, tracker.snapshot.value.activeRtdbListeners)
    }
}
