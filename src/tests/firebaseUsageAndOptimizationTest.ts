import assert from 'node:assert/strict';
import {
  aggregateUsageBuckets,
  computeConfigPayloadSignature,
  computeTelemetryDigest,
  DEFAULT_FIREBASE_OPTIMIZATION_CONFIG,
  estimateSavedOperations,
  estimateUtf8PayloadBytes,
  evaluateQuotaWarnings,
  FIRESTORE_QUOTA_PROFILES,
  flushUsageBucketsNow,
  getFirestoreReferenceCaps,
  HistoryBatchAccumulator,
  HOUR_MS,
  loadUsageBuckets,
  normalizeOptimizationConfig,
  recordUsageBucketDelta,
  resetUsageBucketsForTests,
  saveOptimizationConfig,
  shouldSkipDuplicateConfigWrite,
  shouldSkipDuplicateTelemetryMirror,
  shouldThrottleRtdbPublish,
  UsageBucket,
} from '../services/firebaseOptimization';
import {
  getFirestoreEfficiencySnapshot,
  recordAuthEvent,
  recordFirestoreDelete,
  recordFirestoreRead,
  recordFirestoreReadAvoided,
  recordFirestoreWrite,
  recordFirestoreWriteAvoided,
  recordRtdbListenerCallback,
  recordRtdbOperation,
  registerFirestoreListener,
  registerRtdbListener,
  resetFirestoreEfficiencyMetricsForTests,
  unregisterFirestoreListener,
  unregisterRtdbListener,
} from '../services/firestoreQuotaGuard';

async function runTests() {
  let passed = 0;
  const test = async (name: string, fn: () => void | Promise<void>) => {
    await fn();
    passed += 1;
    console.log(`PASS: ${name}`);
  };

  await test('official Firestore quota profiles do not assume 40,000 free writes by default', () => {
    assert.equal(DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.referenceQuotaProfile, 'unverified');

    const unverified = getFirestoreReferenceCaps('unverified');
    assert.equal(unverified.readLimit, null);
    assert.equal(unverified.writeLimit, null);
    assert.equal(unverified.deleteLimit, null);

    const standard = getFirestoreReferenceCaps('standard');
    assert.equal(standard.readLimit, 50_000);
    assert.equal(standard.writeLimit, 20_000);
    assert.equal(standard.deleteLimit, 20_000);
    assert.equal(standard.deletesCountInWrites, false);

    const enterprise = getFirestoreReferenceCaps('enterprise');
    assert.equal(enterprise.readLimit, 50_000);
    assert.equal(enterprise.writeLimit, 40_000);
    assert.equal(enterprise.deleteLimit, null); // deletes billed inside Write Units
    assert.equal(enterprise.deletesCountInWrites, true);
    assert.equal(enterprise.realtimeUpdateLimit, 50_000);
    assert.equal(Object.keys(FIRESTORE_QUOTA_PROFILES).length, 3);
  });

  await test('optimization defaults and bounds normalization', () => {
    assert.equal(DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.firestoreSyncEnabled, true);
    assert.equal(DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.historyLoadLimit, 40);
    assert.deepEqual(DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.warningThresholds, [50, 70, 85, 95]);

    const normalized = normalizeOptimizationConfig({
      rtdbPublishIntervalMs: 1200,
      firestoreMirrorIntervalMs: 500_000,
      historyLoadLimit: 95,
      warningThresholds: [50, 95, 12, 70] as unknown as Array<50 | 70 | 85 | 95>,
      referenceQuotaProfile: 'invalid' as 'unverified',
    });
    assert.equal(normalized.rtdbPublishIntervalMs, 1000);
    assert.equal(normalized.firestoreMirrorIntervalMs, 600_000);
    assert.equal(normalized.historyLoadLimit, 80);
    assert.deepEqual(normalized.warningThresholds, [50, 70, 95]);
    assert.equal(normalized.referenceQuotaProfile, 'unverified');
  });

  await test('quota warning evaluation handles null/unavailable caps and 50/70/85/95%', () => {
    const unavail = evaluateQuotaWarnings(123, null);
    assert.equal(unavail.severity, 'unavailable');
    assert.equal(unavail.percent, null);
    assert.equal(unavail.remaining, null);

    assert.equal(evaluateQuotaWarnings(10_000, 50_000).highestThresholdCrossed, null);
    assert.equal(evaluateQuotaWarnings(10_000, 50_000).severity, 'normal');
    assert.equal(evaluateQuotaWarnings(25_000, 50_000).highestThresholdCrossed, 50);
    assert.equal(evaluateQuotaWarnings(35_000, 50_000).highestThresholdCrossed, 70);
    assert.equal(evaluateQuotaWarnings(42_500, 50_000).highestThresholdCrossed, 85);
    const crit = evaluateQuotaWarnings(48_000, 50_000);
    assert.equal(crit.highestThresholdCrossed, 95);
    assert.equal(crit.severity, 'critical');
    assert.equal(crit.remaining, 2_000);
  });

  await test('duplicate config payload signature deduplication', () => {
    const sigA = computeConfigPayloadSignature({ b: 2, a: 1, nested: { y: true, x: 5 } });
    const sigB = computeConfigPayloadSignature({ a: 1, nested: { x: 5, y: true }, b: 2 });
    const sigC = computeConfigPayloadSignature({ a: 1, nested: { x: 6, y: true }, b: 2 });

    assert.equal(sigA, sigB);
    assert.notEqual(sigA, sigC);
    assert.equal(shouldSkipDuplicateConfigWrite(sigA, sigB, true), true);
    assert.equal(shouldSkipDuplicateConfigWrite(sigA, sigB, false), false);
    assert.equal(shouldSkipDuplicateConfigWrite(sigA, sigC, true), false);
    assert.equal(shouldSkipDuplicateConfigWrite(null, sigA, true), false);
  });

  await test('history batch accumulator retains failed records without data loss', async () => {
    const batcher = new HistoryBatchAccumulator<{ id: number }>(2);
    batcher.enqueue({ id: 1 });
    batcher.enqueue({ id: 2 });
    batcher.enqueue({ id: 3 });

    const failRes = await batcher.flush(1_000, async () => false);
    assert.equal(failRes.succeeded, false);
    assert.equal(batcher.getPendingCount(), 3);

    const sent: number[] = [];
    const okRes = await batcher.flush(2_000, async (batch) => {
      sent.push(...batch.map((x) => x.id));
      return true;
    });
    assert.equal(okRes.succeeded, true);
    assert.deepEqual(sent, [1, 2]);
    assert.equal(batcher.getPendingCount(), 1);
  });

  await test('hourly usage buckets persist cleanly across simulated browser restart', () => {
    const store = new Map<string, string>();
    const prevStorage = (globalThis as { localStorage?: unknown }).localStorage;
    (globalThis as { localStorage?: unknown }).localStorage = {
      getItem: (k: string) => store.get(k) ?? null,
      setItem: (k: string, v: string) => {
        store.set(k, v);
      },
      removeItem: (k: string) => {
        store.delete(k);
      },
      clear: () => store.clear(),
      key: () => null,
      length: 0,
    };

    try {
      resetUsageBucketsForTests();
      const ts = Date.UTC(2026, 11, 25, 10, 15, 0);
      recordUsageBucketDelta({ fsReads: 3, rtdbCallbacks: 7, rtdbWrites: 2, rtdbBytesEst: 420 }, ts, false);
      flushUsageBucketsNow();

      // Simulate full browser reload (clears in-memory cache)
      resetUsageBucketsForTests();
      const reloaded = loadUsageBuckets();
      assert.equal(reloaded.length, 1);
      assert.equal(reloaded[0].fsReads, 3);
      assert.equal(reloaded[0].rtdbCallbacks, 7);
      assert.equal(reloaded[0].rtdbWrites, 2);
      assert.equal(reloaded[0].rtdbBytesEst, 420);
    } finally {
      (globalThis as { localStorage?: unknown }).localStorage = prevStorage;
      resetUsageBucketsForTests();
    }
  });

  await test('24h / 7d / 30d aggregation uses real buckets and injected time-zone day boundaries', () => {
    const now = Date.UTC(2026, 11, 25, 22, 0, 0);
    const buckets: UsageBucket[] = [
      // 2026-12-25 21:00 UTC -> in UTC+5 this is already 2026-12-26 02:00 local!
      { hourStartMs: Date.UTC(2026, 11, 25, 21, 0, 0), fsReads: 10, fsWrites: 2, fsDeletes: 0, fsAvoided: 4, rtdbReads: 5, rtdbWrites: 1, rtdbCallbacks: 8, rtdbBytesEst: 512, authEvents: 1, authErrors: 0 },
      // 2026-12-25 18:00 UTC -> in UTC+5 this is 2026-12-25 23:00 local (previous local day!)
      { hourStartMs: Date.UTC(2026, 11, 25, 18, 0, 0), fsReads: 20, fsWrites: 3, fsDeletes: 1, fsAvoided: 6, rtdbReads: 0, rtdbWrites: 4, rtdbCallbacks: 12, rtdbBytesEst: 1024, authEvents: 0, authErrors: 0 },
      { hourStartMs: now - 20 * 24 * HOUR_MS, fsReads: 30, fsWrites: 5, fsDeletes: 0, fsAvoided: 0, rtdbReads: 2, rtdbWrites: 2, rtdbCallbacks: 3, rtdbBytesEst: 256, authEvents: 1, authErrors: 1 },
      { hourStartMs: now - 45 * 24 * HOUR_MS, fsReads: 999, fsWrites: 999, fsDeletes: 0, fsAvoided: 0, rtdbReads: 0, rtdbWrites: 0, rtdbCallbacks: 0, rtdbBytesEst: 0, authEvents: 0, authErrors: 0 },
    ];

    const utcPlus5DayStart = (ts: number) => {
      const shifted = ts + 5 * HOUR_MS;
      return Math.floor(shifted / (24 * HOUR_MS)) * (24 * HOUR_MS) - 5 * HOUR_MS;
    };

    const d7 = aggregateUsageBuckets(buckets, '7d', now, utcPlus5DayStart);
    assert.equal(d7.buckets.length, 2, 'UTC+5 midnight must split 18:00Z and 21:00Z into two distinct local days');
    assert.equal(d7.totals.fsReads, 30);
    assert.equal(d7.totals.rtdbCallbacks, 20);

    const d30 = aggregateUsageBuckets(buckets, '30d', now, utcPlus5DayStart);
    assert.equal(d30.totals.fsReads, 60);
    assert.equal(d30.totals.rtdbCallbacks, 23);
    assert.equal(d30.totals.authErrors, 1);
  });

  await test('distinct RTDB callbacks vs direct requests, 5-listener sharing & cleanup lifecycle', () => {
    resetUsageBucketsForTests();
    resetFirestoreEfficiencyMetricsForTests();

    const snap0 = getFirestoreEfficiencySnapshot();
    assert.equal(snap0.rtdbBytesMeasured, false, 'Unmeasured bytes must be flagged false so UI shows Unavailable');

    recordFirestoreRead('history', 'test_history', 5);
    recordFirestoreWrite('configuration', 'active', 2);
    recordFirestoreDelete('commands', 'cleanup', 1);
    recordFirestoreReadAvoided('ownership', 'cached', 3);
    recordFirestoreWriteAvoided('configuration', 'duplicate_config_payload', 4);
    recordRtdbOperation('write', 250);
    recordRtdbOperation('read', 125);
    recordAuthEvent(false);
    recordAuthEvent(true);

    // Register all 5 shared RTDB hub paths, share each twice, verify refCount & cleanup
    const fivePaths = [
      'devices/dev1/telemetry/latest',
      'devices/dev1/status/gateway',
      'devices/dev1/meta',
      'devices/dev1/configuration/active',
      'devices/dev1/commands',
    ];
    for (const p of fivePaths) {
      assert.equal(registerRtdbListener(p, p).sharedExisting, false);
      assert.equal(registerRtdbListener(p, p).sharedExisting, true);
      recordRtdbListenerCallback(p, 100);
    }
    assert.equal(getFirestoreEfficiencySnapshot().activeRtdbListenerCount, 5);
    assert.equal(getFirestoreEfficiencySnapshot().duplicateRtdbListenersShared, 5);
    assert.equal(getFirestoreEfficiencySnapshot().rtdbListenerCallbackCount, 5);

    // Unsubscribe 1st ref of each -> all 5 must stay active (no premature teardown)
    for (const p of fivePaths) unregisterRtdbListener(p);
    assert.equal(getFirestoreEfficiencySnapshot().activeRtdbListenerCount, 5);

    // Unsubscribe 2nd ref of each -> all 5 cleaned up (0 leaks)
    for (const p of fivePaths) unregisterRtdbListener(p);
    assert.equal(getFirestoreEfficiencySnapshot().activeRtdbListenerCount, 0);

    const r1 = registerFirestoreListener('cfg_key', 'devices/test/configuration/active');
    const r2 = registerFirestoreListener('cfg_key', 'devices/test/configuration/active');
    assert.equal(r1.duplicate, false);
    assert.equal(r2.duplicate, true);
    unregisterFirestoreListener('cfg_key');
    unregisterFirestoreListener('cfg_key');

    const snap = getFirestoreEfficiencySnapshot();
    assert.equal(snap.rtdbBytesMeasured, true);
    assert.equal(snap.rtdbReadsInitiated, 1);
    assert.equal(snap.rtdbWritesInitiated, 1);
    assert.equal(snap.rtdbListenerCallbackCount, 5);
    assert.equal(snap.rtdbBytesEstimated, 875); // 250 + 125 + 5*100

    const savings = estimateSavedOperations({
      readsAvoided: snap.readsAvoided,
      writesAvoided: snap.writesAvoided,
      duplicateFirestoreListenersPrevented: snap.duplicateFirestoreListenersPrevented,
      duplicateRtdbListenersShared: snap.duplicateRtdbListenersShared,
    });
    assert.equal(savings.estimatedReadsSaved, 4);
    assert.equal(savings.estimatedWritesSaved, 4);
    assert.equal(savings.totalEstimatedSaved, 13);

    resetFirestoreEfficiencyMetricsForTests();
    const resetSnap = getFirestoreEfficiencySnapshot();
    assert.equal(resetSnap.rtdbListenerCallbackCount, 0);
    assert.equal(resetSnap.rtdbBytesMeasured, false);
  });

  await test('UTF-8 payload byte estimation handles non-ASCII (accented, Urdu, emoji) accurately', () => {
    const sample = {
      name: 'GIGAPOWERBMS',
      note: 'Café · بیٹری · 🔋',
      cells: [3.31, 3.32],
    };
    const json = JSON.stringify(sample);
    const expectedUtf8 = Buffer.byteLength(json, 'utf8');
    const estimated = estimateUtf8PayloadBytes(sample);
    assert.equal(estimated, expectedUtf8);
    assert.ok(
      (estimated ?? 0) > json.length,
      `Expected UTF-8 bytes (${estimated}) > UTF-16 code units (${json.length}) for non-ASCII payload`
    );
    assert.equal(estimateUtf8PayloadBytes(null), 0);
    assert.equal(estimateUtf8PayloadBytes(undefined), 0);
  });

  await test('RTDB publish throttle enforces interval without locking on clock skew', () => {
    assert.equal(shouldThrottleRtdbPublish(0, 1_000, 1_000), false);
    assert.equal(shouldThrottleRtdbPublish(1_000, 1_400, 1_000), true);
    assert.equal(shouldThrottleRtdbPublish(1_000, 2_000, 1_000), false);
    assert.equal(shouldThrottleRtdbPublish(1_000, 2_500, 1_000), false);
    assert.equal(shouldThrottleRtdbPublish(5_000, 4_000, 1_000), false);
    assert.equal(shouldThrottleRtdbPublish(1_000, 1_100, 0), false);
  });

  await test('duplicate telemetry mirror guard skips identical digests only when enabled', () => {
    const d1 = computeTelemetryDigest({
      socPercent: 72.4,
      voltage: 52.81,
      current: -12.34,
      power: -651.7,
      mosTemp: 31.2,
      b1Temp: 28.5,
      b2Temp: 29.0,
      charging: false,
      discharging: true,
    });
    const d2 = computeTelemetryDigest({
      socPercent: 72.4,
      voltage: 52.81,
      current: -12.34,
      power: -651.7,
      mosTemp: 31.2,
      b1Temp: 28.5,
      b2Temp: 29.0,
      charging: false,
      discharging: true,
    });
    const d3 = computeTelemetryDigest({
      socPercent: 72.3,
      voltage: 52.81,
      current: -12.34,
      power: -651.7,
      mosTemp: 31.2,
      b1Temp: 28.5,
      b2Temp: 29.0,
      charging: false,
      discharging: true,
    });
    assert.equal(shouldSkipDuplicateTelemetryMirror(d1, d2, true), true);
    assert.equal(shouldSkipDuplicateTelemetryMirror(d1, d2, false), false);
    assert.equal(shouldSkipDuplicateTelemetryMirror(d1, d3, true), false);
    assert.equal(shouldSkipDuplicateTelemetryMirror(null, d1, true), false);
  });

  await test('paused autoUsageMonitoring does not record hourly buckets', () => {
    const store = new Map<string, string>();
    const prevStorage = (globalThis as { localStorage?: unknown }).localStorage;
    (globalThis as { localStorage?: unknown }).localStorage = {
      getItem: (k: string) => store.get(k) ?? null,
      setItem: (k: string, v: string) => {
        store.set(k, v);
      },
      removeItem: (k: string) => {
        store.delete(k);
      },
      clear: () => store.clear(),
      key: () => null,
      length: 0,
    };
    try {
      resetUsageBucketsForTests();
      saveOptimizationConfig({ autoUsageMonitoring: false });
      recordUsageBucketDelta({ fsReads: 10, rtdbWrites: 5 }, Date.UTC(2026, 11, 25, 12, 0, 0), true);
      assert.equal(loadUsageBuckets().length, 0);
    } finally {
      (globalThis as { localStorage?: unknown }).localStorage = prevStorage;
      resetUsageBucketsForTests();
    }
  });

  console.log(`\nALL ${passed} FIREBASE USAGE & OPTIMIZATION AUDIT TESTS PASSED.`);
}

runTests().catch((err) => {
  console.error('TEST FAILED:', err);
  process.exit(1);
});
