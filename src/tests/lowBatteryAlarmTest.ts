import assert from 'node:assert/strict';
import {
  createEmptyAlarmState,
  DEFAULT_LOW_BATTERY_REARM_ABOVE_SOC,
  DEFAULT_LOW_BATTERY_THRESHOLD_SOC,
  evaluateLowBatteryAlarmDecision,
  normalizeLowBatteryConfig,
} from '../services/lowBatteryAlarmService';

const nowMs = Date.UTC(2026, 11, 25, 12, 0, 0);
const freshIso = new Date(nowMs - 3_000).toISOString();
const staleIso = new Date(nowMs - 120_000).toISOString();

const baseConfig = normalizeLowBatteryConfig({
  enabled: true,
  thresholdSoc: DEFAULT_LOW_BATTERY_THRESHOLD_SOC,
  rearmAboveSoc: DEFAULT_LOW_BATTERY_REARM_ABOVE_SOC,
  soundEnabled: true,
  vibrationEnabled: true,
  updatedAtMs: nowMs,
});

// 1. Threshold crossing triggers once
const first = evaluateLowBatteryAlarmDecision({
  config: baseConfig,
  currentState: createEmptyAlarmState(),
  telemetry: { socPercent: 60, sourceMode: 'hardware_ble', timestampIso: freshIso },
  nowMs,
  ownerVerified: true,
});
assert.equal(first.action, 'trigger');
assert.equal(first.nextState.triggered, true);
assert.equal(first.nextState.lastAlarmSoc, 60);

// 2. Repeat prevention while still <= threshold
const repeat = evaluateLowBatteryAlarmDecision({
  config: baseConfig,
  currentState: first.nextState,
  telemetry: { socPercent: 55, sourceMode: 'hardware_ble', timestampIso: freshIso },
  nowMs,
  ownerVerified: true,
});
assert.equal(repeat.action, 'none');
assert.equal(repeat.reason, 'already_triggered');
assert.equal(repeat.nextState.triggered, true);

// 3. Hysteresis hold at 61% and 62%
for (const soc of [61, 62]) {
  const hold = evaluateLowBatteryAlarmDecision({
    config: baseConfig,
    currentState: first.nextState,
    telemetry: { socPercent: soc, sourceMode: 'hardware_ble', timestampIso: freshIso },
    nowMs,
    ownerVerified: true,
  });
  assert.equal(hold.action, 'none');
  assert.equal(hold.reason, 'hysteresis_hold');
  assert.equal(hold.nextState.triggered, true);
}

// 4. Re-arms strictly above 62%
const rearm = evaluateLowBatteryAlarmDecision({
  config: baseConfig,
  currentState: first.nextState,
  telemetry: { socPercent: 63, sourceMode: 'hardware_ble', timestampIso: freshIso },
  nowMs,
  ownerVerified: true,
});
assert.equal(rearm.action, 'rearm');
assert.equal(rearm.nextState.triggered, false);

// 5. Triggers again on a fresh discharge cycle
const secondCycle = evaluateLowBatteryAlarmDecision({
  config: baseConfig,
  currentState: rearm.nextState,
  telemetry: { socPercent: 59.5, sourceMode: 'hardware_ble', timestampIso: freshIso },
  nowMs: nowMs + 5_000,
  ownerVerified: true,
});
assert.equal(secondCycle.action, 'trigger');
assert.equal(secondCycle.nextState.triggered, true);

// 6. Rejects stale telemetry
const stale = evaluateLowBatteryAlarmDecision({
  config: baseConfig,
  currentState: createEmptyAlarmState(),
  telemetry: { socPercent: 40, sourceMode: 'hardware_ble', timestampIso: staleIso },
  nowMs,
  ownerVerified: true,
});
assert.equal(stale.action, 'none');
assert.equal(stale.reason, 'stale_telemetry');

// 7. Rejects demo/simulated telemetry
const demo = evaluateLowBatteryAlarmDecision({
  config: baseConfig,
  currentState: createEmptyAlarmState(),
  telemetry: { socPercent: 40, sourceMode: 'demo_sim', timestampIso: freshIso },
  nowMs,
  ownerVerified: true,
});
assert.equal(demo.action, 'none');
assert.equal(demo.reason, 'non_hardware_source');

// 8. Rejects unverified owner
const unverified = evaluateLowBatteryAlarmDecision({
  config: baseConfig,
  currentState: createEmptyAlarmState(),
  telemetry: { socPercent: 40, sourceMode: 'hardware_ble', timestampIso: freshIso },
  nowMs,
  ownerVerified: false,
});
assert.equal(unverified.action, 'none');
assert.equal(unverified.reason, 'owner_not_verified');

// 9. Rejects out-of-range SOC and disabled config
const invalidSoc = evaluateLowBatteryAlarmDecision({
  config: baseConfig,
  currentState: createEmptyAlarmState(),
  telemetry: { socPercent: 120, sourceMode: 'hardware_ble', timestampIso: freshIso },
  nowMs,
  ownerVerified: true,
});
assert.equal(invalidSoc.action, 'none');
assert.equal(invalidSoc.reason, 'invalid_soc');

const disabled = evaluateLowBatteryAlarmDecision({
  config: { ...baseConfig, enabled: false },
  currentState: createEmptyAlarmState(),
  telemetry: { socPercent: 40, sourceMode: 'hardware_ble', timestampIso: freshIso },
  nowMs,
  ownerVerified: true,
});
assert.equal(disabled.action, 'none');
assert.equal(disabled.reason, 'alarm_disabled');

// 10. Normalizes bounds cleanly
const norm = normalizeLowBatteryConfig({ thresholdSoc: 150, rearmAboveSoc: 10 });
assert.equal(norm.thresholdSoc, 99);
assert.equal(norm.rearmAboveSoc, 99);

console.log('PASS: all 10 Web/PWA low-battery alarm tests passed');
process.exit(0);
