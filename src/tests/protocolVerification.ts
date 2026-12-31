import {
  applyDecodedSettingsToParams,
  applyRemoteConfigurationToParams,
  createUnverifiedHardwareParameters,
} from '../data/bmsParameters';
import {
  buildJk02CommandFrame,
  computeJk02Checksum,
  decodeJk02SettingsFrame,
  decodeJk02TelemetryFrame,
  encodeJk02SettingsFrame,
  encodeJk02TelemetryFrame,
  inferJk02ProtocolVariant,
  JK02_CMD,
  JkFrameAssembler,
  parseValidatedCycleCount,
  resolveBatteryCycleDisplay,
  verifyJk02Checksum,
} from '../protocols/jkBmsProtocol';
import { FIREBASE_DATABASE_URL, RTDB_CONFIGURED, validateRtdbUrl } from '../services/firebaseClient';
import {
  buildActiveProbePlan,
  diagnoseRtdbPermissionDenial,
  FORBIDDEN_WRITE_PROBE_SUBPATHS,
} from '../services/firebasePathProbe';
import {
  getFirestoreEfficiencySnapshot,
  isFirestoreInQuotaCooldown,
  isFirestoreQuotaError,
  recordFirestoreError,
  recordFirestoreRead,
  recordFirestoreReadAvoided,
  recordFirestoreSuccess,
  recordOwnershipVerificationAttempt,
  registerFirestoreListener,
  registerRtdbListener,
  resetFirestoreEfficiencyMetricsForTests,
  resetFirestoreQuotaCooldown,
  unregisterFirestoreListener,
  unregisterRtdbListener,
} from '../services/firestoreQuotaGuard';
import {
  buildRemoteTelemetryWithReason,
  buildRtdbCommandTransitionPlan,
  buildRtdbPermissionRemediationMessage,
  DEFAULT_PRIMARY_GATEWAY_ID,
  enrichTelemetryWithMeta,
  evaluateGatewayConnectionState,
  isDemoCloudRecord,
  isPlaceholderGatewayId,
  isRecoverableCloudError,
  parseCellVoltagesArray,
  parseCloudTimestampMs,
  parseRemoteConfigRecordWithReason,
  parseStrictBoolean,
  pickDefaultGatewayDeviceId,
  resolveClientCommandOutcome,
  resolveCloudDeviceId,
  resolveWebGatewaySessionActive,
  sanitizeInitialGatewayDeviceId,
  shouldAcceptRemotePacket,
  shouldAttachFirestoreOnlyFallback,
  shouldAttachRemoteDeviceSubscriptions,
  shouldRetryListenerError,
  shouldTriggerOwnershipRecheckOnTokenChange,
  summarizeCloudDashboardStatus,
} from '../services/firebaseSyncService';
import { validateParameterWrite } from '../services/safetyEngine';
import {
  computeEffectiveAgeMs,
  computeReconnectDelayMs,
  evaluateTelemetryHealth,
  isAtAsciiPayload,
  MAX_BLE_RECONNECT_ATTEMPTS,
  resolveWebBleChannels,
} from '../services/webBleService';
import {
  JK_BLE_CHAR_ALT_WRITE_UUID,
  JK_BLE_CHAR_NOTIFY_WRITE_UUID,
  JK_BLE_SERVICE_UUID,
} from '../protocols/jkBmsProtocol';

import { BmsTelemetry } from '../types/bms';

export interface VerificationTestResult {
  id: string;
  name: string;
  passed: boolean;
  detail: string;
}

function createTestBinaryFixtureTelemetry(
  cellCount: number,
  capacityAh: number,
  socPercent = 78
): BmsTelemetry {
  const cells = Array.from({ length: cellCount }, (_, i) => {
    const v = Number((3.34 + ((i % 4) - 1.5) * 0.002).toFixed(3));
    return {
      cellNumber: i + 1,
      voltageV: v,
      deltaFromAvgMv: 0,
      wireResistanceMOhm: 0.032,
      isHighest: i === 2,
      isLowest: i === 0,
      isBalancing: false,
      balanceDirection: 'idle' as const,
      status: 'nominal' as const,
      minRecordedV: v,
      maxRecordedV: v,
    };
  });
  const packV = Number(cells.reduce((acc, c) => acc + c.voltageV, 0).toFixed(3));
  const avgV = Number((packV / cellCount).toFixed(3));
  const maxV = Math.max(...cells.map((c) => c.voltageV));
  const minV = Math.min(...cells.map((c) => c.voltageV));
  return {
    sourceMode: 'hardware_ble',
    deviceId: 'TEST-JK-BMS',
    socPercent,
    sohPercent: 100,
    packVoltageV: packV,
    packCurrentA: 12.5,
    packPowerW: Number((packV * 12.5).toFixed(1)),
    remainingCapacityAh: Number(((socPercent / 100) * capacityAh).toFixed(2)),
    nominalCapacityAh: capacityAh,
    cycleCount: 10,
    cycleCapacityAh: 1000,
    mosfetTempC: 31.2,
    batteryTemp1C: 26.4,
    batteryTemp2C: 26.1,
    cellCount,
    cells,
    cellAvgV: avgV,
    cellMaxV: maxV,
    cellMinV: minV,
    cellDiffMv: Math.round((maxV - minV) * 1000),
    balancingCurrentA: 0,
    chargeMosfetOn: true,
    dischargeMosfetOn: true,
    balancerEnabled: true,
    isBalancingActive: false,
    alarms: {
      cellOverVoltage: false,
      cellUnderVoltage: false,
      chargeOverCurrent: false,
      dischargeOverCurrent: false,
      shortCircuit: false,
      chargeOverTemp: false,
      chargeUnderTemp: false,
      dischargeOverTemp: false,
      mosfetOverTemp: false,
      cellImbalanceWarning: false,
      wireResistanceWarning: false,
    },
    timestampIso: '2026-01-01T00:00:00.000Z',
  };
}

function buildMockAckFrame(statusByte: number): Uint8Array {
  const frame = new Uint8Array(20);
  frame[0] = 0xaa;
  frame[1] = 0x55;
  frame[2] = 0x90;
  frame[3] = 0xeb;
  frame[4] = JK02_CMD.ACK_REGISTER;
  frame[5] = 0x01;
  frame[6] = statusByte & 0xff;
  frame[19] = computeJk02Checksum(frame, 19);
  return frame;
}

export function runProtocolVerificationSuite(): VerificationTestResult[] {
  const results: VerificationTestResult[] = [];

  // 1. Variable-length Command Frame & Checksum (len 0, 1, 2, 4 including signed values)
  try {
    const cmdQuery = buildJk02CommandFrame(JK02_CMD.REQUEST_SETTINGS);
    const cmdLen1 = buildJk02CommandFrame(0x3a, 1, -10);
    const cmdLen2 = buildJk02CommandFrame(0xa5, 2, 1);
    const cmdLen4 = buildJk02CommandFrame(0x04, 4, 3650);
    const view4 = new DataView(cmdLen4.buffer);
    const view2 = new DataView(cmdLen2.buffer);
    const valid =
      cmdQuery.length === 20 &&
      cmdQuery[0] === 0xaa &&
      cmdQuery[4] === 0x96 &&
      cmdQuery[5] === 0 &&
      cmdQuery[19] === computeJk02Checksum(cmdQuery, 19) &&
      cmdLen1[5] === 1 &&
      ((cmdLen1[6] << 24) >> 24) === -10 &&
      cmdLen1[19] === computeJk02Checksum(cmdLen1, 19) &&
      cmdLen2[5] === 2 &&
      view2.getInt16(6, true) === 1 &&
      cmdLen2[19] === computeJk02Checksum(cmdLen2, 19) &&
      cmdLen4[5] === 4 &&
      view4.getInt32(6, true) === 3650 &&
      cmdLen4[19] === computeJk02Checksum(cmdLen4, 19);

    results.push({
      id: 'cmd_checksum',
      name: 'JK02 20-byte Variable-Length Command & Checksum',
      passed: valid,
      detail: valid
        ? 'Verified len=0 (0x96), len=1 (signed int8), len=2 (int16 LE), and len=4 (int32 LE) frames.'
        : 'Invalid command frame payload encoding or checksum.',
    });
  } catch (e) {
    results.push({ id: 'cmd_checksum', name: 'JK02 Command Frame', passed: false, detail: String(e) });
  }

  // 2. Firmware software version -> JK02_24S vs JK02_32S variant inference
  try {
    const v24 = inferJk02ProtocolVariant('10.07');
    const v32a = inferJk02ProtocolVariant('11.40');
    const v32b = inferJk02ProtocolVariant('V14.20');
    const passed = v24 === 'JK02_24S' && v32a === 'JK02_32S' && v32b === 'JK02_32S';
    results.push({
      id: 'variant_inference',
      name: 'Firmware Version -> JK02_24S / JK02_32S Inference',
      passed,
      detail: passed
        ? `10.07 -> ${v24}, 11.40 -> ${v32a}, V14.20 -> ${v32b}.`
        : `Unexpected mapping: ${v24}, ${v32a}, ${v32b}.`,
    });
  } catch (e) {
    results.push({ id: 'variant_inference', name: 'Variant Inference', passed: false, detail: String(e) });
  }

  // 3. Fragmented 20-byte BLE packet reassembly + interleaved 0xC8 ACK packets
  try {
    const telemetry = createTestBinaryFixtureTelemetry(16, 280);
    const frame = encodeJk02TelemetryFrame(telemetry, 'JK02_32S');
    const ackOk = buildMockAckFrame(0x01);
    const ackRej = buildMockAckFrame(0x00);

    const stream = new Uint8Array(ackOk.length + frame.length + ackRej.length);
    stream.set(ackOk, 0);
    stream.set(frame, ackOk.length);
    stream.set(ackRej, ackOk.length + frame.length);

    const assembler = new JkFrameAssembler();
    const collectedFrames: Uint8Array[] = [];
    const collectedAcks: Array<{ accepted: boolean; rejected: boolean }> = [];

    for (let offset = 0; offset < stream.length; offset += 20) {
      const chunk = stream.slice(offset, offset + 20);
      for (const pkt of assembler.pushChunkWithAcks(chunk)) {
        if (pkt.kind === 'frame') collectedFrames.push(pkt.frame);
        else collectedAcks.push(pkt.ack);
      }
    }

    const decoded = decodeJk02TelemetryFrame(collectedFrames[0], 'TEST-16S', undefined, 'JK02_32S');
    const passed =
      collectedFrames.length === 1 &&
      collectedAcks.length === 2 &&
      collectedAcks[0].accepted &&
      collectedAcks[1].rejected &&
      verifyJk02Checksum(collectedFrames[0]) &&
      decoded.cellCount === 16 &&
      Math.abs(decoded.packVoltageV - telemetry.packVoltageV) < 0.01;

    results.push({
      id: 'fragmented_16s_and_acks',
      name: '20-Byte MTU Reassembly, 0xC8 ACK Stream & 16S Decode',
      passed,
      detail: passed
        ? `Reassembled 2 0xC8 ACKs (OK/Rejected) + ${decoded.cellCount}S telemetry (${decoded.packVoltageV.toFixed(2)}V).`
        : 'Reassembly, 0xC8 ACK parsing, or 16S decode mismatch.',
    });
  } catch (e) {
    results.push({ id: 'fragmented_16s_and_acks', name: '16S & ACK Reassembly', passed: false, detail: String(e) });
  }

  // 4. JK02_24S Telemetry Offset & Error Bitmask Decode (including bit 3 suppression)
  try {
    const telemetry = createTestBinaryFixtureTelemetry(8, 100);
    telemetry.alarms.cellUnderVoltage = true;
    telemetry.mosfetTempC = 38.4;
    const frame24 = encodeJk02TelemetryFrame(telemetry, 'JK02_24S');
    // Set bit 3 (suppressed firmware noise bit) at JK02_24S alarm mask byte 136..137 and recompute CRC
    const view24 = new DataView(frame24.buffer);
    view24.setUint16(136, view24.getUint16(136, true) | (1 << 3), true);
    frame24[299] = computeJk02Checksum(frame24, 299);

    const decoded24 = decodeJk02TelemetryFrame(frame24, 'TEST-24S', undefined, 'JK02_24S');
    const passed =
      decoded24.protocolDetected === 'JK02_24S' &&
      decoded24.cellCount === 8 &&
      Math.abs(decoded24.mosfetTempC - 38.4) < 0.11 &&
      Math.abs(decoded24.packVoltageV - telemetry.packVoltageV) < 0.01 &&
      decoded24.alarms.cellUnderVoltage &&
      !(decoded24.alarms.activeMessages ?? []).some((m) => m.toLowerCase().includes('sensor')) &&
      decoded24.chargeMosfetOn === telemetry.chargeMosfetOn &&
      decoded24.dischargeMosfetOn === telemetry.dischargeMosfetOn;

    results.push({
      id: 'jk02_24s_layout',
      name: 'JK02_24S Telemetry Offsets & Bit-3 Suppression',
      passed,
      detail: passed
        ? `Decoded JK02_24S (${decoded24.cellCount}S, MOS ${decoded24.mosfetTempC}°C, UVP alarm intact, bit 3 ignored).`
        : 'JK02_24S offset or alarm mask mismatch.',
    });
  } catch (e) {
    results.push({ id: 'jk02_24s_layout', name: 'JK02_24S Layout', passed: false, detail: String(e) });
  }

  // 5. 0x01 Settings Frame Encode/Decode Roundtrip (Negative UTP, Switches, Thresholds)
  try {
    const settingsFrame = encodeJk02SettingsFrame({
      protocolVariant: 'JK02_32S',
      cellCount: 16,
      nominalCapacityAh: 280,
      cellOvpV: 3.65,
      cellOvprV: 3.55,
      cellUvpV: 2.65,
      cellUvprV: 2.8,
      chargeUtpC: -5.5,
      chargeUtpRecoveryC: -1.5,
      dischargeUtpC: -10,
      dischargeUtpRecoveryC: -5,
      smartSleepDelayH: 36,
      heatingEnabled: true,
      displayAlwaysOn: false,
      multiplexedPortMode: 'RS485',
      balancerSwitchOn: false,
    });
    const decoded = decodeJk02SettingsFrame(settingsFrame, 'JK02_32S');
    const passed =
      decoded.cellCount === 16 &&
      Math.abs(decoded.nominalCapacityAh - 280) < 0.01 &&
      Math.abs(decoded.cellOvpV - 3.65) < 0.001 &&
      Math.abs(decoded.chargeUtpC - -5.5) < 0.11 &&
      decoded.dischargeUtpC === -10 &&
      decoded.smartSleepDelayH === 36 &&
      decoded.heatingEnabled === true &&
      decoded.displayAlwaysOn === false &&
      decoded.multiplexedPortMode === 'RS485' &&
      decoded.balancerSwitchOn === false;

    results.push({
      id: 'settings_0x01_roundtrip',
      name: '0x01 Settings Frame Decode (Signed Temps & Control Bits)',
      passed,
      detail: passed
        ? `Decoded 16S/280Ah, OVP ${decoded.cellOvpV}V, Charge UTP ${decoded.chargeUtpC}°C, Discharge UTP ${decoded.dischargeUtpC}°C.`
        : 'Settings 0x01 roundtrip mismatch.',
    });
  } catch (e) {
    results.push({ id: 'settings_0x01_roundtrip', name: '0x01 Settings Roundtrip', passed: false, detail: String(e) });
  }

  // 6. 32S dynamic cell scaling
  try {
    const telemetry = createTestBinaryFixtureTelemetry(32, 100);
    const frame = encodeJk02TelemetryFrame(telemetry, 'JK02_32S');
    const decoded = decodeJk02TelemetryFrame(frame, 'TEST-32S', undefined, 'JK02_32S');
    const passed = decoded.cellCount === 32 && decoded.cells.length === 32;
    results.push({
      id: 'scale_32s',
      name: 'Dynamic 32-Cell String Decoding',
      passed,
      detail: passed ? 'Decoded all 32 series cell voltages accurately.' : `Got ${decoded.cellCount} cells.`,
    });
  } catch (e) {
    results.push({ id: 'scale_32s', name: '32S Cell Scaling', passed: false, detail: String(e) });
  }

  // 7. Safety conflict blocking (OVP <= OVPR)
  try {
    const settingsFrame = encodeJk02SettingsFrame({
      protocolVariant: 'JK02_32S',
      cellCount: 8,
      nominalCapacityAh: 100,
      cellOvpV: 3.65,
      cellOvprV: 3.55,
      cellUvpV: 2.6,
      cellUvprV: 2.8,
    });
    const decodedSettings = decodeJk02SettingsFrame(settingsFrame, 'JK02_32S');
    const params = applyDecodedSettingsToParams(createUnverifiedHardwareParameters(), decodedSettings);
    const ovp = params.find((p) => p.id === 'cell_ovp')!;
    const badRes = validateParameterWrite(ovp, 3.4, params); // below readback OVPR 3.55V
    const passed = !badRes.valid && badRes.severity === 'blocked' && badRes.conflicts.length > 0;
    results.push({
      id: 'safety_conflict',
      name: 'Safety Engine Blocks OVP <= OVPR Conflict',
      passed,
      detail: passed ? badRes.conflicts[0] : 'Failed to block unsafe threshold inversion.',
    });
  } catch (e) {
    results.push({ id: 'safety_conflict', name: 'Safety Conflict', passed: false, detail: String(e) });
  }

  // 8. Read-only parameter protection
  try {
    const params = createUnverifiedHardwareParameters();
    const batId = params.find((p) => p.id === 'battery_id')!;
    const res = validateParameterWrite(batId, 'FAKE-ID', params);
    const passed = !res.valid && res.severity === 'blocked';
    results.push({
      id: 'readonly_guard',
      name: 'Read-Only Hardware Identifier Write Guard',
      passed,
      detail: passed ? res.messages[0] : 'Read-only field was writable.',
    });
  } catch (e) {
    results.push({ id: 'readonly_guard', name: 'Read-Only Guard', passed: false, detail: String(e) });
  }

  // 9. Strict boolean alarm counting (bitmaskHex / activeMessages must never trigger false warnings)
  try {
    const telemetry = createTestBinaryFixtureTelemetry(16, 200);
    const frame = encodeJk02TelemetryFrame(telemetry, 'JK02_32S');
    const decoded = decodeJk02TelemetryFrame(frame, 'TEST-CLEAN', undefined, 'JK02_32S');
    const activeFlags = Object.entries(decoded.alarms).filter(([, v]) => v === true);
    const passed =
      activeFlags.length === 0 &&
      decoded.alarms.bitmaskHex === '0x00000000' &&
      (decoded.alarms.activeMessages?.length ?? 0) === 0;
    results.push({
      id: 'alarm_strict_boolean',
      name: 'Strict Boolean Alarm Check (Zero False Warnings)',
      passed,
      detail: passed
        ? `Nominal 16S pack reports ${activeFlags.length} active alarms (${decoded.alarms.bitmaskHex}).`
        : `Unexpected alarm flags: ${activeFlags.map(([k]) => k).join(', ')}`,
    });
  } catch (e) {
    results.push({ id: 'alarm_strict_boolean', name: 'Alarm Check', passed: false, detail: String(e) });
  }

  // 10. Unverified hardware parameter separation & 0x01/0x03 population
  try {
    const hwBlank = createUnverifiedHardwareParameters();
    const hasNoFabricatedValues = hwBlank.every(
      (p) => p.currentValue === null && p.proposedValue === null
    );
    const settingsFrame = encodeJk02SettingsFrame({
      protocolVariant: 'JK02_32S',
      cellCount: 16,
      nominalCapacityAh: 304,
      cellOvpV: 3.62,
      cellUvpV: 2.75,
    });
    const decodedSettings = decodeJk02SettingsFrame(settingsFrame, 'JK02_32S');
    const populated = applyDecodedSettingsToParams(hwBlank, decodedSettings, {
      serialNumber: 'JK-HW-9901',
      uart1Protocol: '001 - JK BMS RS485 Modbus V1.0',
    });
    const cCount = populated.find((p) => p.id === 'cell_count')?.currentValue;
    const cap = populated.find((p) => p.id === 'battery_capacity')?.currentValue;
    const ovp = populated.find((p) => p.id === 'cell_ovp')?.currentValue;
    const serial = populated.find((p) => p.id === 'battery_id')?.currentValue;
    const passed =
      hasNoFabricatedValues &&
      cCount === 16 &&
      Math.abs(Number(cap) - 304) < 0.01 &&
      Math.abs(Number(ovp) - 3.62) < 0.001 &&
      serial === 'JK-HW-9901';
    results.push({
      id: 'hw_param_population',
      name: 'Unverified Hardware Params & 0x01/0x03 Readback Sync',
      passed,
      detail: passed
        ? `Hardware params start null, then populate ${cCount}S/${cap}Ah, OVP ${ovp}V, SN ${serial}.`
        : 'Hardware parameter initialization or readback sync failed.',
    });
  } catch (e) {
    results.push({ id: 'hw_param_population', name: 'HW Param Readback', passed: false, detail: String(e) });
  }

  // 11. Idempotent Cloud Device ID Resolution & Demo Record Rejection
  try {
    const uid = 'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2';
    const hwId = resolveCloudDeviceId(uid, 'C8:47:8C:11:22:33');
    const hwId2 = resolveCloudDeviceId(uid, hwId);
    const rejectsDemoMode = isDemoCloudRecord('demo_sim', 'JK-B1A8S0P');
    const rejectsDemoPrefix = isDemoCloudRecord('hardware_ble', 'DEMO-11D4H6M53S');
    const acceptsReal = !isDemoCloudRecord('hardware_ble', 'C8_47_8C_11_22_33');

    const passed =
      hwId === 'C8_47_8C_11_22_33' &&
      hwId2 === 'C8_47_8C_11_22_33' &&
      rejectsDemoMode &&
      rejectsDemoPrefix &&
      acceptsReal;

    results.push({
      id: 'idempotent_cloud_id',
      name: 'Cloud Device ID Sanitization & Demo Record Rejection',
      passed,
      detail: passed
        ? `Sanitizes hardware MAC (${hwId}) and blocks demo_sim / DEMO- records.`
        : `Guard mismatch: hwId=${hwId}, rejectsDemoMode=${rejectsDemoMode}, rejectsDemoPrefix=${rejectsDemoPrefix}.`,
    });
  } catch (e) {
    results.push({ id: 'idempotent_cloud_id', name: 'Cloud Device ID', passed: false, detail: String(e) });
  }

  // 12. Stale telemetry detection & LIVE/STALE/RECONNECTING/DISCONNECTED state machine
  try {
    const baseMs = 1_700_000_000_000;
    const live = evaluateTelemetryHealth({
      sourceMode: 'hardware_ble',
      connectionState: 'connected_verified',
      hasTelemetry: true,
      lastPacketWallMs: baseMs - 600,
      nowMs: baseMs,
    });
    const stale = evaluateTelemetryHealth({
      sourceMode: 'hardware_ble',
      connectionState: 'connected_verified',
      hasTelemetry: true,
      lastPacketWallMs: baseMs - 5200,
      nowMs: baseMs,
    });
    const reconnecting = evaluateTelemetryHealth({
      sourceMode: 'hardware_ble',
      connectionState: 'reconnecting',
      hasTelemetry: true,
      lastPacketWallMs: baseMs - 2000,
      nowMs: baseMs,
    });
    const disconnected = evaluateTelemetryHealth({
      sourceMode: 'hardware_ble',
      connectionState: 'disconnected',
      hasTelemetry: true,
      lastPacketWallMs: baseMs - 500,
      nowMs: baseMs,
    });
    const waiting = evaluateTelemetryHealth({
      sourceMode: 'hardware_ble',
      connectionState: 'connected_verified',
      hasTelemetry: false,
      lastPacketWallMs: null,
      nowMs: baseMs,
    });
    const passed =
      live.status === 'LIVE' &&
      live.isLive &&
      stale.status === 'STALE' &&
      !stale.isLive &&
      reconnecting.status === 'RECONNECTING' &&
      !reconnecting.isLive &&
      disconnected.status === 'DISCONNECTED' &&
      !disconnected.isLive &&
      waiting.status === 'WAITING';

    results.push({
      id: 'stale_telemetry_detection',
      name: 'Stale Telemetry Detection & Link Health States',
      passed,
      detail: passed
        ? `LIVE (0.6s) -> STALE (${stale.ageSeconds}s) -> RECONNECTING -> DISCONNECTED -> WAITING verified.`
        : `Unexpected health states: ${live.status}, ${stale.status}, ${reconnecting.status}, ${disconnected.status}, ${waiting.status}.`,
    });
  } catch (e) {
    results.push({ id: 'stale_telemetry_detection', name: 'Stale Telemetry', passed: false, detail: String(e) });
  }

  // 13. Web Bluetooth exponential backoff reconnection schedule
  try {
    const d1 = computeReconnectDelayMs(1);
    const d2 = computeReconnectDelayMs(2);
    const d3 = computeReconnectDelayMs(3);
    const d4 = computeReconnectDelayMs(4);
    const d5 = computeReconnectDelayMs(5);
    const dCap = computeReconnectDelayMs(10);
    const passed =
      MAX_BLE_RECONNECT_ATTEMPTS === 5 &&
      d1 === 500 &&
      d2 === 1000 &&
      d3 === 2000 &&
      d4 === 4000 &&
      d5 === 8000 &&
      dCap === 15000;
    results.push({
      id: 'ble_reconnect_backoff',
      name: 'Web BLE Bounded Exponential Backoff Reconnection',
      passed,
      detail: passed
        ? `Max ${MAX_BLE_RECONNECT_ATTEMPTS} retries · Delays: ${d1}/${d2}/${d3}/${d4}/${d5}ms (cap ${dCap}ms).`
        : `Unexpected backoff delays: ${d1},${d2},${d3},${d4},${d5},${dCap}.`,
    });
  } catch (e) {
    results.push({ id: 'ble_reconnect_backoff', name: 'BLE Reconnect Backoff', passed: false, detail: String(e) });
  }

  // 14. RTDB URL validation (rejects empty, placeholder, insecure HTTP; accepts valid Firebase hosts)
  try {
    const valid1 = validateRtdbUrl('https://gen-lang-client-0588372091-default-rtdb.firebaseio.com/');
    const valid2 = validateRtdbUrl('https://gen-lang-client-0588372091-default-rtdb.asia-southeast1.firebasedatabase.app');
    const emptyRes = validateRtdbUrl('');
    const placeholderRes = validateRtdbUrl('https://REPLACE_WITH_PROJECT-default-rtdb.firebaseio.com');
    const insecureRes = validateRtdbUrl('http://gen-lang-client-0588372091-default-rtdb.firebaseio.com');
    const bogusHostRes = validateRtdbUrl('https://example.com');
    const passed =
      valid1.valid &&
      valid2.valid &&
      !emptyRes.valid &&
      !placeholderRes.valid &&
      !insecureRes.valid &&
      !bogusHostRes.valid;
    results.push({
      id: 'rtdb_config_validation',
      name: 'RTDB URL Validation & Honest Provisioning Guard',
      passed,
      detail: passed
        ? `Accepted valid HTTPS Firebase hosts; rejected empty/placeholder/HTTP/non-Firebase URLs. Live RTDB configured: ${RTDB_CONFIGURED ? 'YES' : 'NO'} (${FIREBASE_DATABASE_URL || 'none'}).`
        : 'RTDB URL validation failed expected pass/reject rules.',
    });
  } catch (e) {
    results.push({ id: 'rtdb_config_validation', name: 'RTDB Config Validation', passed: false, detail: String(e) });
  }

  // 15. Non-hardware / simulated sources must always be rejected
  try {
    const rejectedOutcome = resolveClientCommandOutcome({
      sourceMode: 'demo_sim',
      localBleStatus: 'verified_readback',
      hasTrustedGatewayClaim: true,
      readbackMatched: true,
    });
    const passed =
      rejectedOutcome.hardwareVerified === false && rejectedOutcome.status === 'rejected';
    results.push({
      id: 'non_hardware_rejected',
      name: 'Non-Hardware / Simulated Command Source Rejection',
      passed,
      detail: passed
        ? `Blocked simulated source: status=${rejectedOutcome.status}, hardwareVerified=${rejectedOutcome.hardwareVerified}.`
        : `Simulated source leaked: ${JSON.stringify(rejectedOutcome)}.`,
    });
  } catch (e) {
    results.push({ id: 'non_hardware_rejected', name: 'Simulated Command Guard', passed: false, detail: String(e) });
  }

  // 16. Web command always starts as pending_gateway & enforces sequential progression
  try {
    const ackPlan = buildRtdbCommandTransitionPlan('acknowledged', false);
    const untrustedVerifiedPlan = buildRtdbCommandTransitionPlan('verified_readback', false);
    const trustedVerifiedPlan = buildRtdbCommandTransitionPlan('verified_readback', true);
    const sentPlan = buildRtdbCommandTransitionPlan('sent_to_bms', false);
    const failedPlan = buildRtdbCommandTransitionPlan('failed_offline', false);
    const expiredPlan = buildRtdbCommandTransitionPlan('expired', false);
    const passed =
      ackPlan.join('>') === 'pending_gateway>sent_to_bms>acknowledged' &&
      untrustedVerifiedPlan.join('>') === 'pending_gateway>sent_to_bms>acknowledged' &&
      trustedVerifiedPlan.join('>') === 'pending_gateway>sent_to_bms>acknowledged>verified_readback' &&
      sentPlan.join('>') === 'pending_gateway>sent_to_bms' &&
      failedPlan[0] === 'pending_gateway' &&
      expiredPlan[0] === 'pending_gateway';
    results.push({
      id: 'rtdb_command_transition_plan',
      name: 'Pending-Gateway-First & Sequential Command Progression',
      passed,
      detail: passed
        ? `Untrusted verified plan capped at [${untrustedVerifiedPlan.join(' -> ')}]; trusted gateway reaches verified_readback.`
        : 'Command transition plan violated pending_gateway-first or gateway-claim gating.',
    });
  } catch (e) {
    results.push({ id: 'rtdb_command_transition_plan', name: 'Command Transition Plan', passed: false, detail: String(e) });
  }

  // 17. Gateway-only verified_readback & read-back mismatch rejection
  try {
    const untrustedClient = resolveClientCommandOutcome({
      sourceMode: 'hardware_ble',
      localBleStatus: 'verified_readback',
      hasTrustedGatewayClaim: false,
      readbackMatched: true,
    });
    const mismatchOutcome = resolveClientCommandOutcome({
      sourceMode: 'hardware_ble',
      localBleStatus: 'verified_readback',
      hasTrustedGatewayClaim: false,
      readbackMatched: false,
    });
    const trustedMatched = resolveClientCommandOutcome({
      sourceMode: 'hardware_ble',
      localBleStatus: 'verified_readback',
      hasTrustedGatewayClaim: true,
      readbackMatched: true,
    });
    const trustedMismatch = resolveClientCommandOutcome({
      sourceMode: 'hardware_ble',
      localBleStatus: 'verified_readback',
      hasTrustedGatewayClaim: true,
      readbackMatched: false,
    });
    const passed =
      untrustedClient.status === 'acknowledged' &&
      !untrustedClient.hardwareVerified &&
      mismatchOutcome.status === 'rejected' &&
      !mismatchOutcome.hardwareVerified &&
      trustedMatched.status === 'verified_readback' &&
      trustedMatched.hardwareVerified &&
      trustedMismatch.status === 'rejected' &&
      !trustedMismatch.hardwareVerified;
    results.push({
      id: 'gateway_only_readback_verification',
      name: 'Gateway-Only verified_readback & Mismatch Rejection',
      passed,
      detail: passed
        ? 'Untrusted BLE downgraded to acknowledged; mismatch rejected; only gateway==true + matched read-back certified.'
        : 'Unexpected outcome in gateway/mismatch matrix.',
    });
  } catch (e) {
    results.push({ id: 'gateway_only_readback_verification', name: 'Gateway Verification', passed: false, detail: String(e) });
  }

  // 18. BLE disconnect, timeout, rejected/unsupported & ack_only power/restart commands
  try {
    const offline = resolveClientCommandOutcome({ sourceMode: 'hardware_ble', localBleStatus: 'failed_offline' });
    const timeout = resolveClientCommandOutcome({ sourceMode: 'hardware_ble', localBleStatus: 'expired' });
    const rejected = resolveClientCommandOutcome({ sourceMode: 'hardware_ble', localBleStatus: 'rejected' });
    const sentOnly = resolveClientCommandOutcome({ sourceMode: 'hardware_ble', localBleStatus: 'sent_to_bms' });
    const ackOnly = resolveClientCommandOutcome({
      sourceMode: 'hardware_ble',
      localBleStatus: 'acknowledged',
      hasTrustedGatewayClaim: true,
      readbackMatched: false,
    });
    const passed =
      offline.status === 'failed_offline' &&
      !offline.hardwareVerified &&
      timeout.status === 'expired' &&
      !timeout.hardwareVerified &&
      rejected.status === 'rejected' &&
      !rejected.hardwareVerified &&
      sentOnly.status === 'sent_to_bms' &&
      !sentOnly.hardwareVerified &&
      ackOnly.status === 'acknowledged' &&
      !ackOnly.hardwareVerified;
    results.push({
      id: 'disconnect_timeout_ack_only_guard',
      name: 'Disconnect, Timeout, Unsupported & Power/Restart Safety Guard',
      passed,
      detail: passed
        ? 'failed_offline, expired, rejected, sent_to_bms, and ack_only never report hardwareVerified=true.'
        : 'Unsafe verification leaked on error/timeout/ack_only path.',
    });
  } catch (e) {
    results.push({ id: 'disconnect_timeout_ack_only_guard', name: 'Error/Timeout Guard', passed: false, detail: String(e) });
  }

  // 19. Live configured RTDB URL matches provisioned Asia-Southeast1 instance
  try {
    const expectedUrl =
      'https://gen-lang-client-0588372091-default-rtdb.asia-southeast1.firebasedatabase.app';
    const passed = RTDB_CONFIGURED && FIREBASE_DATABASE_URL === expectedUrl;
    results.push({
      id: 'configured_rtdb_url_match',
      name: 'Configured Live RTDB URL Exact Match',
      passed,
      detail: passed
        ? `RTDB initialized against ${FIREBASE_DATABASE_URL}.`
        : `Expected ${expectedUrl}, got ${FIREBASE_DATABASE_URL || 'empty'} (configured=${RTDB_CONFIGURED}).`,
    });
  } catch (e) {
    results.push({ id: 'configured_rtdb_url_match', name: 'RTDB URL Match', passed: false, detail: String(e) });
  }

  // 20. Web BLE GATT Channel Resolution (FFE1 priority over blind FFE2 & AT\r\n detection)
  try {
    const planDual = resolveWebBleChannels([
      {
        uuid: JK_BLE_SERVICE_UUID,
        characteristics: [
          {
            uuid: JK_BLE_CHAR_NOTIFY_WRITE_UUID,
            properties: ['read', 'notify', 'writeWithoutResponse'],
          },
          {
            uuid: JK_BLE_CHAR_ALT_WRITE_UUID,
            properties: ['write'],
          },
        ],
      },
    ]);
    const planSplit = resolveWebBleChannels([
      {
        uuid: JK_BLE_SERVICE_UUID,
        characteristics: [
          { uuid: JK_BLE_CHAR_NOTIFY_WRITE_UUID, properties: ['notify'] },
          { uuid: JK_BLE_CHAR_ALT_WRITE_UUID, properties: ['write'] },
        ],
      },
    ]);
    const atDetected = isAtAsciiPayload(new Uint8Array([0x41, 0x54, 0x0d, 0x0a]));
    const jkNotAt = isAtAsciiPayload(new Uint8Array([0x55, 0xaa, 0xeb, 0x90, 0x02]));
    const passed =
      planDual !== null &&
      planDual.rxCharUuid === JK_BLE_CHAR_NOTIFY_WRITE_UUID &&
      planDual.txCharUuid === JK_BLE_CHAR_NOTIFY_WRITE_UUID &&
      planDual.preferWriteWithoutResponse === true &&
      planSplit !== null &&
      planSplit.rxCharUuid === JK_BLE_CHAR_NOTIFY_WRITE_UUID &&
      planSplit.txCharUuid === JK_BLE_CHAR_ALT_WRITE_UUID &&
      planSplit.preferWriteWithoutResponse === false &&
      atDetected &&
      !jkNotAt;

    results.push({
      id: 'web_ble_channel_resolver',
      name: 'Web BLE GATT Channel Selection (FFE1 vs FFE2) & AT Detection',
      passed,
      detail: passed
        ? 'FFE1 selected for RX+TX when writable; split FFE2 fallback verified; 41 54 0D 0A flagged.'
        : 'GATT channel resolver or AT ASCII payload detector failed.',
    });
  } catch (e) {
    results.push({ id: 'web_ble_channel_resolver', name: 'GATT Channel Resolver', passed: false, detail: String(e) });
  }

  // 21. JK-B1A8S0P 8S 24V 100Ah LFP Full Frame Roundtrip (24S & 32S)
  try {
    const telemetry = createTestBinaryFixtureTelemetry(8, 100);
    const f32 = encodeJk02TelemetryFrame(telemetry, 'JK02_32S');
    const f24 = encodeJk02TelemetryFrame(telemetry, 'JK02_24S');
    const d32 = decodeJk02TelemetryFrame(f32, 'JK-B1A8S0P', undefined, 'JK02_32S');
    const d24 = decodeJk02TelemetryFrame(f24, 'JK-B1A8S0P', undefined, 'JK02_24S');
    const passed =
      d32.cellCount === 8 &&
      d24.cellCount === 8 &&
      Math.abs(d32.nominalCapacityAh - 100) < 0.01 &&
      Math.abs(d24.nominalCapacityAh - 100) < 0.01 &&
      Math.abs(d32.packVoltageV - d24.packVoltageV) < 0.01;
    results.push({
      id: 'jk_b1a8s0p_8s_24v_100ah',
      name: 'JK-B1A8S0P 8S 24V 100Ah LFP Frame Decode (JK02_24S & JK02_32S)',
      passed,
      detail: passed
        ? `8S ${d32.packVoltageV.toFixed(2)}V / ${d32.nominalCapacityAh}Ah decoded cleanly under both JK02 variants.`
        : '8S 24V 100Ah decode mismatch.',
    });
  } catch (e) {
    results.push({ id: 'jk_b1a8s0p_8s_24v_100ah', name: '8S 24V 100Ah LFP', passed: false, detail: String(e) });
  }

  // 22. Web Dashboard Gateway Connection Badge (never green CONNECTED unless gatewayOnline + connected_verified)
  try {
    const baseMs = 1_700_000_000_000;
    const freshIso = new Date(baseMs - 5_000).toISOString();
    const expiredIso = new Date(baseMs - 75_000).toISOString();

    const signedOut = evaluateGatewayConnectionState({
      signedIn: false,
      selectedDeviceId: 'C8_47_8C_00_11_22',
      gatewayStatus: {
        bleState: 'connected_verified',
        gatewayOnline: true,
        samplingHz: 2,
        updatedAtIso: freshIso,
      },
      nowMs: baseMs,
    });
    const connecting = evaluateGatewayConnectionState({
      signedIn: true,
      selectedDeviceId: 'C8_47_8C_00_11_22',
      gatewayStatus: {
        bleState: 'connecting',
        gatewayOnline: true,
        samplingHz: 0,
        updatedAtIso: freshIso,
      },
      nowMs: baseMs,
    });
    const connected = evaluateGatewayConnectionState({
      signedIn: true,
      selectedDeviceId: 'C8_47_8C_00_11_22',
      gatewayStatus: {
        bleState: 'connected_verified',
        gatewayOnline: true,
        samplingHz: 2,
        updatedAtIso: freshIso,
      },
      nowMs: baseMs,
    });
    const disconnected = evaluateGatewayConnectionState({
      signedIn: true,
      selectedDeviceId: 'C8_47_8C_00_11_22',
      gatewayStatus: {
        bleState: 'disconnected',
        gatewayOnline: true,
        samplingHz: 0,
        updatedAtIso: freshIso,
      },
      nowMs: baseMs,
    });
    const expiredHeartbeat = evaluateGatewayConnectionState({
      signedIn: true,
      selectedDeviceId: 'C8_47_8C_00_11_22',
      gatewayStatus: {
        bleState: 'connected_verified',
        gatewayOnline: true,
        samplingHz: 2,
        updatedAtIso: expiredIso,
      },
      nowMs: baseMs,
    });

    const passed =
      signedOut.badge === 'NOT_CONNECTED' &&
      connecting.badge === 'CONNECTING' &&
      connected.badge === 'CONNECTED' &&
      disconnected.badge === 'NOT_CONNECTED' &&
      expiredHeartbeat.badge === 'NOT_CONNECTED';

    results.push({
      id: 'web_gateway_connection_badge',
      name: 'Web Gateway Connection Badge (Firebase-Only State Transitions)',
      passed,
      detail: passed
        ? 'CONNECTED only when signed in + gatewayOnline + connected_verified + fresh heartbeat; CONNECTING/NOT_CONNECTED verified.'
        : `Unexpected badge results: signedOut=${signedOut.badge}, connecting=${connecting.badge}, connected=${connected.badge}, disconnected=${disconnected.badge}, expired=${expiredHeartbeat.badge}.`,
    });
  } catch (e) {
    results.push({ id: 'web_gateway_connection_badge', name: 'Gateway Connection Badge', passed: false, detail: String(e) });
  }

  // 23. Firebase Gateway telemetry immediately clears to DISCONNECTED when gateway bleState is disconnected
  try {
    const baseMs = 1_700_000_000_000;
    const gwDisconnected = evaluateTelemetryHealth({
      transport: 'firebase_gateway',
      connectionState: 'disconnected',
      hasTelemetry: true,
      lastPacketWallMs: baseMs - 1000,
      gatewayOnline: true,
      gatewayBleState: 'disconnected',
      nowMs: baseMs,
    });
    const gwLive = evaluateTelemetryHealth({
      transport: 'firebase_gateway',
      connectionState: 'disconnected',
      hasTelemetry: true,
      lastPacketWallMs: baseMs - 1000,
      gatewayOnline: true,
      gatewayBleState: 'connected_verified',
      nowMs: baseMs,
    });
    const passed =
      gwDisconnected.status === 'DISCONNECTED' &&
      !gwDisconnected.isLive &&
      gwLive.status === 'LIVE' &&
      gwLive.isLive;
    results.push({
      id: 'gateway_ble_disconnect_clears_telemetry',
      name: 'Firebase Gateway BLE Disconnect Transition',
      passed,
      detail: passed
        ? 'Gateway bleState=disconnected forces DISCONNECTED health so Web telemetry resets to --; connected_verified is LIVE.'
        : `Unexpected health: gwDisconnected=${gwDisconnected.status}, gwLive=${gwLive.status}.`,
    });
  } catch (e) {
    results.push({ id: 'gateway_ble_disconnect_clears_telemetry', name: 'Gateway Disconnect Health', passed: false, detail: String(e) });
  }

  // 24. Monotonic remote packet ordering (faster RTDB onValue never overwritten by stale/cached Firestore)
  try {
    const firstAccepted = shouldAcceptRemotePacket(null, 1_700_000_001_000);
    const sameTsRejected = shouldAcceptRemotePacket(1_700_000_001_000, 1_700_000_001_000);
    const olderTsRejected = shouldAcceptRemotePacket(1_700_000_001_000, 1_700_000_000_500);
    const missingTsRejected = shouldAcceptRemotePacket(1_700_000_001_000, null);
    const newerAccepted = shouldAcceptRemotePacket(1_700_000_001_000, 1_700_000_001_250);
    const passed =
      firstAccepted &&
      !sameTsRejected &&
      !olderTsRejected &&
      !missingTsRejected &&
      newerAccepted;
    results.push({
      id: 'monotonic_remote_packet_guard',
      name: 'Monotonic Remote Packet Guard (No Stale Overwrites)',
      passed,
      detail: passed
        ? 'Accepts strictly newer server timestamps only; rejects duplicate/older/missing timestamps.'
        : 'Monotonic remote packet freshness guard failed.',
    });
  } catch (e) {
    results.push({ id: 'monotonic_remote_packet_guard', name: 'Monotonic Packet Guard', passed: false, detail: String(e) });
  }

  // 25. Gateway telemetry transitions to STALE & non-live when stream pauses >8s (no stale reuse)
  try {
    const baseMs = 1_700_000_000_000;
    const gwFresh = evaluateTelemetryHealth({
      transport: 'firebase_gateway',
      connectionState: 'disconnected',
      hasTelemetry: true,
      lastPacketWallMs: baseMs - 650,
      gatewayOnline: true,
      gatewayBleState: 'connected_verified',
      nowMs: baseMs,
    });
    const gwStale = evaluateTelemetryHealth({
      transport: 'firebase_gateway',
      connectionState: 'disconnected',
      hasTelemetry: true,
      lastPacketWallMs: baseMs - 8500,
      gatewayOnline: true,
      gatewayBleState: 'connected_verified',
      nowMs: baseMs,
    });
    const passed =
      gwFresh.status === 'LIVE' &&
      gwFresh.isLive &&
      gwStale.status === 'STALE' &&
      !gwStale.isLive;
    results.push({
      id: 'gateway_stale_clears_values',
      name: 'Real-Time Gateway Staleness Detection (>8s clears live values)',
      passed,
      detail: passed
        ? `LIVE at 0.65s -> STALE (isLive=false) at ${gwStale.ageSeconds}s so UI renders -- instead of frozen values.`
        : `Unexpected health: fresh=${gwFresh.status}, stale=${gwStale.status}.`,
    });
  } catch (e) {
    results.push({ id: 'gateway_stale_clears_values', name: 'Gateway Staleness Guard', passed: false, detail: String(e) });
  }

  // 26. Remote Firebase Gateway configuration snapshot population & 24S unsupported filtering
  try {
    const blank = createUnverifiedHardwareParameters();
    const synced32 = applyRemoteConfigurationToParams(
      blank,
      {
        chemistry: 'LFP',
        cellCount: 8,
        nominalCapacityAh: 100,
        parameters: {
          cell_ovp: 3.65,
          cell_uvp: 2.6,
          balancer_enabled: true,
          smart_sleep_enabled: false,
          uart1_protocol: '001 - JK BMS RS485 Modbus V1.0',
        },
        updatedAtIso: '2026-12-22T00:00:00.000Z',
      },
      'JK02_32S'
    );
    const synced24 = applyRemoteConfigurationToParams(
      blank,
      {
        chemistry: 'LFP',
        cellCount: 8,
        nominalCapacityAh: 100,
        parameters: { cell_ovp: 3.65 },
      },
      'JK02_24S'
    );
    const ovp32 = synced32.find((p) => p.id === 'cell_ovp');
    const chem32 = synced32.find((p) => p.id === 'battery_chemistry');
    const bal32 = synced32.find((p) => p.id === 'balancer_enabled');
    const rcv24 = synced24.find((p) => p.id === 'cell_rcv');
    const passed =
      ovp32?.currentValue === 3.65 &&
      ovp32.access === 'writable' &&
      chem32?.currentValue === 'LFP' &&
      bal32?.currentValue === true &&
      rcv24?.access === 'unsupported';
    results.push({
      id: 'remote_gateway_config_sync',
      name: 'Remote Firebase Gateway Config Snapshot Sync & 24S Filtering',
      passed,
      detail: passed
        ? 'Populates Web ConfigCenter params from Android gateway configuration/active and disables 32S-only registers on JK02_24S.'
        : 'Remote gateway configuration parameter mapping failed.',
    });
  } catch (e) {
    results.push({ id: 'remote_gateway_config_sync', name: 'Remote Config Sync', passed: false, detail: String(e) });
  }

  // 27. Bidirectional JK02 control & calibration safety contract (chemistry preset + ack_only)
  try {
    const chemFrameLfp = buildJk02CommandFrame(JK02_CMD.LOAD_PRESET_LFP, 0, 0);
    const chemFrameNcm = buildJk02CommandFrame(JK02_CMD.LOAD_PRESET_LIION, 0, 0);
    const calVoltFrame = buildJk02CommandFrame(0x64, 4, 26720);
    const calVoltView = new DataView(calVoltFrame.buffer);
    const ackOnlyOutcome = resolveClientCommandOutcome({
      sourceMode: 'hardware_ble',
      localBleStatus: 'acknowledged',
      hasTrustedGatewayClaim: true,
      readbackMatched: true,
    });
    const passed =
      chemFrameLfp[4] === 0x69 &&
      chemFrameLfp[5] === 0 &&
      chemFrameNcm[4] === 0x68 &&
      calVoltView.getInt32(6, true) === 26720 &&
      calVoltFrame.length === 20 &&
      calVoltFrame[19] === computeJk02Checksum(calVoltFrame, 19) &&
      ackOnlyOutcome.status === 'acknowledged' &&
      !ackOnlyOutcome.hardwareVerified;
    results.push({
      id: 'bidirectional_control_and_ack_only',
      name: 'Bidirectional Chemistry Presets, Calibration Encoding & ACK-Only Guard',
      passed,
      detail: passed
        ? '0x69/0x68 presets & 0x64 mV calibration encoded cleanly; ack_only never escalates to verified_readback.'
        : 'Chemistry preset, calibration frame, or ack_only guard failed.',
    });
  } catch (e) {
    results.push({ id: 'bidirectional_control_and_ack_only', name: 'Bidirectional Control Contract', passed: false, detail: String(e) });
  }

  // 28. Automatic default gateway selection on Firebase sign-in (preserves valid selection, picks newest when empty/stale)
  try {
    const discovered = [
      {
        deviceId: 'A4_C1_38_06_B8_4A',
        deviceName: '512261K43004816',
        chemistry: 'LFP',
        cellCount: 8,
        nominalCapacityAh: 100,
        updatedAtIso: '2026-12-24T04:00:00.000Z',
      },
      {
        deviceId: 'C8_47_8C_00_11_22',
        deviceName: 'Backup-Pack',
        chemistry: 'LFP',
        cellCount: 16,
        nominalCapacityAh: 280,
        updatedAtIso: '2026-12-23T12:00:00.000Z',
      },
    ];
    const autoPickWhenEmpty = pickDefaultGatewayDeviceId('', discovered);
    const keepValidChoice = pickDefaultGatewayDeviceId('C8_47_8C_00_11_22', discovered);
    const replaceStaleChoice = pickDefaultGatewayDeviceId('OLD_UNKNOWN_ID', discovered);
    const keepWhenNoneDiscovered = pickDefaultGatewayDeviceId('CUSTOM_ID', []);

    const passed =
      autoPickWhenEmpty === 'A4_C1_38_06_B8_4A' &&
      keepValidChoice === 'C8_47_8C_00_11_22' &&
      replaceStaleChoice === 'A4_C1_38_06_B8_4A' &&
      keepWhenNoneDiscovered === 'CUSTOM_ID';

    results.push({
      id: 'auto_gateway_device_selection',
      name: 'Automatic Firebase Gateway Discovery & Selection',
      passed,
      detail: passed
        ? 'Auto-selects newest synced gateway when empty/stale while preserving valid active selection.'
        : `Unexpected selection: empty=${autoPickWhenEmpty}, valid=${keepValidChoice}, stale=${replaceStaleChoice}, none=${keepWhenNoneDiscovered}.`,
    });
  } catch (e) {
    results.push({ id: 'auto_gateway_device_selection', name: 'Auto Gateway Selection', passed: false, detail: String(e) });
  }

  // 29. Separated cloud dashboard status summary (Firebase vs Android Gateway vs Physical BMS BLE vs Last Update)
  try {
    const baseMs = 1_700_000_000_000;
    const freshIso = new Date(baseMs - 4_000).toISOString();
    const expiredIso = new Date(baseMs - 90_000).toISOString();

    const onlineAll = summarizeCloudDashboardStatus({
      signedIn: true,
      emailVerified: true,
      firebaseConnected: true,
      selectedDeviceId: 'A4_C1_38_06_B8_4A',
      gatewayStatus: {
        bleState: 'connected_verified',
        gatewayOnline: true,
        samplingHz: 2,
        updatedAtIso: freshIso,
      },
      telemetryHealth: { status: 'LIVE', ageSeconds: 1 },
      lastTelemetryIso: freshIso,
      nowMs: baseMs,
    });

    const bmsDisconnectedGatewayOnline = summarizeCloudDashboardStatus({
      signedIn: true,
      emailVerified: true,
      firebaseConnected: true,
      selectedDeviceId: 'A4_C1_38_06_B8_4A',
      gatewayStatus: {
        bleState: 'disconnected',
        gatewayOnline: true,
        samplingHz: 0,
        updatedAtIso: freshIso,
      },
      telemetryHealth: { status: 'DISCONNECTED', ageSeconds: null },
      lastTelemetryIso: freshIso,
      nowMs: baseMs,
    });

    const gatewayOffline = summarizeCloudDashboardStatus({
      signedIn: true,
      emailVerified: true,
      firebaseConnected: true,
      selectedDeviceId: 'A4_C1_38_06_B8_4A',
      gatewayStatus: {
        bleState: 'connected_verified',
        gatewayOnline: true,
        samplingHz: 2,
        updatedAtIso: expiredIso,
      },
      telemetryHealth: { status: 'STALE', ageSeconds: 90 },
      lastTelemetryIso: expiredIso,
      nowMs: baseMs,
    });

    const firebaseOffline = summarizeCloudDashboardStatus({
      signedIn: true,
      emailVerified: true,
      firebaseConnected: false,
      selectedDeviceId: 'A4_C1_38_06_B8_4A',
      gatewayStatus: null,
      telemetryHealth: { status: 'WAITING', ageSeconds: null },
      lastTelemetryIso: null,
      nowMs: baseMs,
    });

    const passed =
      onlineAll.firebaseState === 'CONNECTED' &&
      onlineAll.gatewayState === 'ONLINE' &&
      onlineAll.bmsBleState === 'CONNECTED' &&
      bmsDisconnectedGatewayOnline.firebaseState === 'CONNECTED' &&
      bmsDisconnectedGatewayOnline.gatewayState === 'ONLINE' &&
      bmsDisconnectedGatewayOnline.bmsBleState === 'DISCONNECTED' &&
      gatewayOffline.firebaseState === 'CONNECTED' &&
      gatewayOffline.gatewayState === 'OFFLINE' &&
      gatewayOffline.bmsBleState === 'DISCONNECTED' &&
      gatewayOffline.lastTelemetryAgeSeconds === 90 &&
      firebaseOffline.firebaseState === 'DISCONNECTED';

    results.push({
      id: 'separated_cloud_gateway_bms_status',
      name: 'Separated Firebase / Android Gateway / Physical BMS BLE Status',
      passed,
      detail: passed
        ? 'Correctly separates Firebase CONNECTED/DISCONNECTED, Gateway ONLINE/OFFLINE, Physical BMS BLE CONNECTED/DISCONNECTED, and last update age.'
        : 'Status separation summary returned unexpected states.',
    });
  } catch (e) {
    results.push({ id: 'separated_cloud_gateway_bms_status', name: 'Status Separation Summary', passed: false, detail: String(e) });
  }

  // 30. Server clock-skew compensation prevents false gateway timeout and stale telemetry alerts
  try {
    const serverNowMs = 1_700_000_000_000;
    const skewedClientNowMs = serverNowMs + 95_000; // client clock 95s ahead of Firebase server clock
    const serverOffsetMs = serverNowMs - skewedClientNowMs; // -95_000
    const recentPacketIso = new Date(serverNowMs - 3_000).toISOString();

    const effectiveAgeMs = computeEffectiveAgeMs(skewedClientNowMs, serverNowMs - 3_000, serverOffsetMs);
    const health = evaluateTelemetryHealth({
      transport: 'firebase_gateway',
      connectionState: 'connected_verified',
      hasTelemetry: true,
      lastPacketWallMs: serverNowMs - 3_000,
      gatewayOnline: true,
      gatewayBleState: 'connected_verified',
      nowMs: skewedClientNowMs,
      serverTimeOffsetMs: serverOffsetMs,
    });
    const gatewayEval = evaluateGatewayConnectionState({
      signedIn: true,
      selectedDeviceId: 'A4_C1_38_06_B8_4A',
      gatewayStatus: {
        bleState: 'connected_verified',
        gatewayOnline: true,
        samplingHz: 2,
        updatedAtIso: recentPacketIso,
      },
      nowMs: skewedClientNowMs,
      serverTimeOffsetMs: serverOffsetMs,
    });
    const summaryWithSkew = summarizeCloudDashboardStatus({
      signedIn: true,
      emailVerified: true,
      firebaseConnected: true,
      selectedDeviceId: 'A4_C1_38_06_B8_4A',
      gatewayStatus: {
        bleState: 'connected_verified',
        gatewayOnline: true,
        samplingHz: 2,
        updatedAtIso: recentPacketIso,
      },
      telemetryHealth: health,
      lastTelemetryIso: recentPacketIso,
      nowMs: skewedClientNowMs,
      serverTimeOffsetMs: serverOffsetMs,
    });

    const passed =
      effectiveAgeMs === 3_000 &&
      health.status === 'LIVE' &&
      health.ageSeconds === 3 &&
      gatewayEval.gatewayOnline &&
      gatewayEval.badge === 'CONNECTED' &&
      summaryWithSkew.gatewayState === 'ONLINE' &&
      summaryWithSkew.bmsBleState === 'CONNECTED' &&
      summaryWithSkew.lastTelemetryAgeSeconds === 3;

    results.push({
      id: 'rtdb_clock_skew_compensation',
      name: 'RTDB Server-Time Offset Compensation (No False Offline/Stale Alerts)',
      passed,
      detail: passed
        ? '95s client/server clock skew compensated cleanly; telemetry remains LIVE and gateway stays ONLINE.'
        : `Unexpected skew result: ageMs=${effectiveAgeMs}, health=${health.status}/${health.ageSeconds}, gwOnline=${gatewayEval.gatewayOnline}, badge=${gatewayEval.badge}, summary=${summaryWithSkew.gatewayState}/${summaryWithSkew.lastTelemetryAgeSeconds}.`,
    });
  } catch (e) {
    results.push({ id: 'rtdb_clock_skew_compensation', name: 'Clock-Skew Compensation', passed: false, detail: String(e) });
  }

  // 31. Dual-mode Web cloud session gating (Automatic vs Manual Connect/Disconnect)
  try {
    const autoReady = resolveWebGatewaySessionActive({
      mode: 'automatic',
      authReady: true,
      verifiedSignedIn: true,
      deviceId: 'A4_C1_38_06_B8_4A',
      manualConnected: false,
    });
    const manualDisconnected = resolveWebGatewaySessionActive({
      mode: 'manual',
      authReady: true,
      verifiedSignedIn: true,
      deviceId: 'A4_C1_38_06_B8_4A',
      manualConnected: false,
    });
    const manualConnected = resolveWebGatewaySessionActive({
      mode: 'manual',
      authReady: true,
      verifiedSignedIn: true,
      deviceId: 'A4_C1_38_06_B8_4A',
      manualConnected: true,
    });
    const unverifiedBlocked = resolveWebGatewaySessionActive({
      mode: 'automatic',
      authReady: true,
      verifiedSignedIn: false,
      deviceId: 'A4_C1_38_06_B8_4A',
      manualConnected: true,
    });
    const emptyDeviceBlocked = resolveWebGatewaySessionActive({
      mode: 'automatic',
      authReady: true,
      verifiedSignedIn: true,
      deviceId: '   ',
      manualConnected: true,
    });

    const passed =
      autoReady === true &&
      manualDisconnected === false &&
      manualConnected === true &&
      unverifiedBlocked === false &&
      emptyDeviceBlocked === false;

    results.push({
      id: 'dual_mode_web_session_gating',
      name: 'Automatic vs Manual Web Gateway Cloud Session Gating',
      passed,
      detail: passed
        ? 'Automatic mode attaches immediately upon verified sign-in + target gateway; Manual mode obeys Connect/Disconnect Cloud Session.'
        : `Unexpected gating: auto=${autoReady}, manOff=${manualDisconnected}, manOn=${manualConnected}, unverified=${unverifiedBlocked}, emptyDev=${emptyDeviceBlocked}.`,
    });
  } catch (e) {
    results.push({ id: 'dual_mode_web_session_gating', name: 'Dual-Mode Web Session Gating', passed: false, detail: String(e) });
  }

  // 32. Production gateway ID default & strict ownership-gated subscription guard
  try {
    const blockedWhenPending = shouldAttachRemoteDeviceSubscriptions(null, DEFAULT_PRIMARY_GATEWAY_ID);
    const blockedWhenMismatch = shouldAttachRemoteDeviceSubscriptions(
      {
        ok: false,
        status: 'uid_mismatch_rtdb',
        deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
        signedInUid: 'uid-web',
        firestoreOwnerUid: 'uid-web',
        rtdbOwnerUid: 'other-uid',
        message: 'Mismatch',
      },
      DEFAULT_PRIMARY_GATEWAY_ID
    );
    const blockedWhenWrongTarget = shouldAttachRemoteDeviceSubscriptions(
      {
        ok: true,
        status: 'verified',
        deviceId: 'OTHER_GATEWAY',
        signedInUid: 'uid-web',
        firestoreOwnerUid: 'uid-web',
        rtdbOwnerUid: 'uid-web',
        message: 'Verified',
      },
      DEFAULT_PRIMARY_GATEWAY_ID
    );
    const allowedWhenVerified = shouldAttachRemoteDeviceSubscriptions(
      {
        ok: true,
        status: 'rtdb_owner_backfilled',
        deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
        signedInUid: 'uid-web',
        firestoreOwnerUid: 'uid-web',
        rtdbOwnerUid: 'uid-web',
        message: 'Verified',
      },
      `  ${DEFAULT_PRIMARY_GATEWAY_ID}  `
    );

    const passed =
      DEFAULT_PRIMARY_GATEWAY_ID === 'A4_C1_38_06_B8_4A' &&
      !blockedWhenPending &&
      !blockedWhenMismatch &&
      !blockedWhenWrongTarget &&
      allowedWhenVerified;

    results.push({
      id: 'ownership_gated_remote_subscriptions',
      name: 'Production Gateway Target & Strict Ownership-Gated Subscriptions',
      passed,
      detail: passed
        ? 'Targets A4_C1_38_06_B8_4A and blocks config/history/telemetry listeners until Firestore + RTDB ownership verifies.'
        : 'Ownership-gated subscription guard allowed or blocked an unexpected state.',
    });
  } catch (e) {
    results.push({ id: 'ownership_gated_remote_subscriptions', name: 'Ownership-Gated Subscriptions', passed: false, detail: String(e) });
  }

  // 33. Placeholder/demo gateway ID rejection & canonical gateway selection
  try {
    const legacyRejected =
      isPlaceholderGatewayId('jk_bms_unit') &&
      isPlaceholderGatewayId('default_jk_bms') &&
      isPlaceholderGatewayId('DEMO-1234') &&
      isPlaceholderGatewayId('   ') &&
      !isPlaceholderGatewayId(DEFAULT_PRIMARY_GATEWAY_ID);

    const sanitizedLegacy = sanitizeInitialGatewayDeviceId('jk_bms_unit');
    const sanitizedDefault = sanitizeInitialGatewayDeviceId('default_jk_bms');
    const sanitizedDemo = sanitizeInitialGatewayDeviceId('DEMO-999');
    const sanitizedColonMac = sanitizeInitialGatewayDeviceId('A4:C1:38:06:B8:4A');

    const pickedFromList = pickDefaultGatewayDeviceId('jk_bms_unit', [
      {
        deviceId: 'C8_47_8C_00_11_22',
        deviceName: 'Secondary',
        chemistry: 'LFP',
        cellCount: 16,
        nominalCapacityAh: 280,
        updatedAtIso: '2026-12-24T05:00:00.000Z',
      },
      {
        deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
        deviceName: '512261K43004816',
        chemistry: 'LFP',
        cellCount: 8,
        nominalCapacityAh: 100,
        updatedAtIso: '2026-12-24T04:00:00.000Z',
      },
    ]);

    const passed =
      legacyRejected &&
      sanitizedLegacy === DEFAULT_PRIMARY_GATEWAY_ID &&
      sanitizedDefault === DEFAULT_PRIMARY_GATEWAY_ID &&
      sanitizedDemo === DEFAULT_PRIMARY_GATEWAY_ID &&
      sanitizedColonMac === DEFAULT_PRIMARY_GATEWAY_ID &&
      pickedFromList === DEFAULT_PRIMARY_GATEWAY_ID;

    results.push({
      id: 'placeholder_gateway_id_rejection',
      name: 'Placeholder Gateway ID Rejection & Canonical Gateway Selection',
      passed,
      detail: passed
        ? `Rejects jk_bms_unit/default_jk_bms/DEMO-* and selects canonical ${DEFAULT_PRIMARY_GATEWAY_ID}.`
        : `Sanitize/pick mismatch: legacy=${sanitizedLegacy}, default=${sanitizedDefault}, demo=${sanitizedDemo}, picked=${pickedFromList}.`,
    });
  } catch (e) {
    results.push({ id: 'placeholder_gateway_id_rejection', name: 'Placeholder Gateway Rejection', passed: false, detail: String(e) });
  }

  // 34. Recoverable cloud error classification (clears obsolete auth/permission/ownership/network banners, keeps real hardware faults)
  try {
    const clearsPermission = isRecoverableCloudError('RTDB PERMISSION_DENIED reading devices/A4_C1_38_06_B8_4A/ownerUid');
    const clearsOwnership = isRecoverableCloudError('Firestore belongs to abc, but RTDB ownerUid already belongs to another Google account.');
    const clearsOffline = isRecoverableCloudError('Failed to get document because the client is offline.');
    const clearsAuth = isRecoverableCloudError('Authentication required: sign in with Google.');
    const preservesHardwareFault = !isRecoverableCloudError('BLE GATT write failed: characteristic FFE1 not found.');
    const preservesSafetyBlock = !isRecoverableCloudError('Safety check blocked: OVP <= OVPR.');

    const passed =
      clearsPermission &&
      clearsOwnership &&
      clearsOffline &&
      clearsAuth &&
      preservesHardwareFault &&
      preservesSafetyBlock;

    results.push({
      id: 'recoverable_cloud_error_clearing',
      name: 'Obsolete Cloud Auth/Ownership Error Auto-Clearing Guard',
      passed,
      detail: passed
        ? 'Clears stale PERMISSION_DENIED/ownerUid/RTDB/Firestore/offline/auth banners on recovery while preserving hardware/safety errors.'
        : 'Recoverable cloud error predicate misclassified an error.',
    });
  } catch (e) {
    results.push({ id: 'recoverable_cloud_error_clearing', name: 'Recoverable Cloud Error Guard', passed: false, detail: String(e) });
  }

  // 35. Placeholder subscription blocking & non-blocking secondary RTDB ownerUid diagnostics
  try {
    const placeholderCheck = {
      ok: true,
      status: 'verified' as const,
      deviceId: 'jk_bms_unit',
      signedInUid: 'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2',
      firestoreOwnerUid: 'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2',
      rtdbOwnerUid: 'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2',
      message: 'Verified',
    };
    const verifiedWithSecondaryDiagnostics = {
      ok: true,
      status: 'verified' as const,
      deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      signedInUid: 'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2',
      firestoreOwnerUid: 'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2',
      rtdbOwnerUid: 'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2',
      secondaryMismatches: [`devices/${DEFAULT_PRIMARY_GATEWAY_ID}/meta/ownerUid=legacy_uid`],
      message: 'Primary verified with secondary mismatch diagnostic',
    };

    const blocksPlaceholder = !shouldAttachRemoteDeviceSubscriptions(placeholderCheck, 'jk_bms_unit');
    const allowsPrimaryWithSecondaryDiagnostic = shouldAttachRemoteDeviceSubscriptions(
      verifiedWithSecondaryDiagnostics,
      DEFAULT_PRIMARY_GATEWAY_ID
    );

    const passed = blocksPlaceholder && allowsPrimaryWithSecondaryDiagnostic;
    results.push({
      id: 'secondary_owner_diagnostic_non_blocking',
      name: 'Placeholder Subscription Guard & Non-Blocking Secondary Owner Diagnostics',
      passed,
      detail: passed
        ? 'Blocks jk_bms_unit subscriptions even if mocked ok, while allowing live sync when primary UID matches despite secondary node diagnostics.'
        : `Unexpected result: blocksPlaceholder=${blocksPlaceholder}, allowsPrimary=${allowsPrimaryWithSecondaryDiagnostic}.`,
    });
  } catch (e) {
    results.push({ id: 'secondary_owner_diagnostic_non_blocking', name: 'Secondary Owner Diagnostics Guard', passed: false, detail: String(e) });
  }

  // 36. parseCellVoltagesArray handles both Array and RTDB numeric-keyed plain objects
  try {
    const fromArray = parseCellVoltagesArray([3.321, 3.325, 3.32, 3.324, 3.322, 3.323, 3.319, 3.326]);
    const fromRtdbObj = parseCellVoltagesArray({
      '7': 3.326,
      '0': 3.321,
      '2': 3.32,
      '1': 3.325,
      '3': 3.324,
      '4': 3.322,
      '5': 3.323,
      '6': 3.319,
    });
    const filtersInvalid = parseCellVoltagesArray({ '0': 3.31, '1': 0, '2': -1, '3': 12.5, bad: 3.3 });
    const passed =
      fromArray.length === 8 &&
      fromRtdbObj.length === 8 &&
      fromRtdbObj[0] === 3.321 &&
      fromRtdbObj[7] === 3.326 &&
      filtersInvalid.length === 1 &&
      filtersInvalid[0] === 3.31;

    results.push({
      id: 'rtdb_cell_voltages_parsing',
      name: 'RTDB Cell Voltages Array & Numeric-Object Parsing',
      passed,
      detail: passed
        ? 'Parses contiguous JS arrays and RTDB numeric-keyed objects in index order while filtering out-of-range/invalid cells.'
        : `Unexpected cell parse: arrayLen=${fromArray.length}, objLen=${fromRtdbObj.length}, obj0=${fromRtdbObj[0]}, obj7=${fromRtdbObj[7]}, filtered=${JSON.stringify(filtersInvalid)}.`,
    });
  } catch (e) {
    results.push({ id: 'rtdb_cell_voltages_parsing', name: 'RTDB Cell Voltages Parsing', passed: false, detail: String(e) });
  }

  // 37. parseCloudTimestampMs accepts Firestore Timestamp, epoch ms, numeric strings, ISO strings
  try {
    const baseMs = 1_766_500_000_123;
    const fromNum = parseCloudTimestampMs(baseMs);
    const fromToDate = parseCloudTimestampMs({ toDate: () => new Date(baseMs) });
    const fromSecondsNanos = parseCloudTimestampMs({ seconds: 1_766_500_000, nanoseconds: 123_000_000 });
    const fromNumStr = parseCloudTimestampMs(String(baseMs));
    const fromIso = parseCloudTimestampMs(new Date(baseMs).toISOString());
    const fromInvalid = parseCloudTimestampMs('not-a-date');
    const fromZero = parseCloudTimestampMs(0);

    const passed =
      fromNum === baseMs &&
      fromToDate === baseMs &&
      fromSecondsNanos === baseMs &&
      fromNumStr === baseMs &&
      fromIso === baseMs &&
      fromInvalid === null &&
      fromZero === null;

    results.push({
      id: 'cloud_timestamp_parsing',
      name: 'Multi-Format Cloud Timestamp Parsing',
      passed,
      detail: passed
        ? 'Handles epoch ms, Firestore Timestamp.toDate(), {seconds,nanoseconds}, numeric strings, and ISO strings cleanly.'
        : `Unexpected timestamp parse: num=${fromNum}, toDate=${fromToDate}, secNanos=${fromSecondsNanos}, str=${fromNumStr}, iso=${fromIso}, inv=${fromInvalid}, zero=${fromZero}.`,
    });
  } catch (e) {
    results.push({ id: 'cloud_timestamp_parsing', name: 'Cloud Timestamp Parsing', passed: false, detail: String(e) });
  }

  // 38. buildRemoteTelemetryWithReason parses valid RTDB payload and rejects demo/empty payloads with reason
  try {
    const iso = '2026-12-24T06:00:00.000Z';
    const valid = buildRemoteTelemetryWithReason(
      DEFAULT_PRIMARY_GATEWAY_ID,
      {
        deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
        sourceMode: 'hardware_ble',
        socPercent: 78,
        sohPercent: 99,
        packCurrentA: 12.5,
        remainingCapacityAh: 78,
        cellVoltagesV: { '0': 3.31, '1': 3.32, '2': 3.315, '3': 3.318, '4': 3.312, '5': 3.319, '6': 3.314, '7': 3.316 },
        mosfetTempC: 31.2,
        batteryTemp1C: 27.5,
        batteryTemp2C: 28.0,
        cycleCount: 14,
        chargeMosfetOn: true,
        dischargeMosfetOn: true,
        balancerEnabled: true,
        isBalancingActive: false,
      },
      iso
    );
    const demoBlocked = buildRemoteTelemetryWithReason(
      DEFAULT_PRIMARY_GATEWAY_ID,
      { sourceMode: 'demo_sim', cellVoltagesV: [3.3, 3.3] },
      iso
    );
    const missingCells = buildRemoteTelemetryWithReason(
      DEFAULT_PRIMARY_GATEWAY_ID,
      { sourceMode: 'hardware_ble', socPercent: 50, cellVoltagesV: [] },
      iso
    );

    const passed =
      valid.telemetry !== null &&
      valid.rejectionReason === null &&
      valid.telemetry.cellCount === 8 &&
      valid.telemetry.packVoltageV > 26 &&
      valid.telemetry.packPowerW > 300 &&
      valid.telemetry.batteryTemp2C === 28 &&
      valid.telemetry.cycleCount === 14 &&
      demoBlocked.telemetry === null &&
      Boolean(demoBlocked.rejectionReason?.includes('simulated/demo')) &&
      missingCells.telemetry === null &&
      Boolean(missingCells.rejectionReason?.includes('cellVoltagesV'));

    results.push({
      id: 'remote_telemetry_parse_with_reason',
      name: 'Remote Telemetry Parsing & Diagnostic Rejection Reasons',
      passed,
      detail: passed
        ? 'Parses real RTDB-shaped telemetry (including derived pack V/W, temp2, cycleCount) and explains rejected demo or empty-cell payloads.'
        : `Unexpected parse: valid=${Boolean(valid.telemetry)}, demoReason=${demoBlocked.rejectionReason}, emptyReason=${missingCells.rejectionReason}.`,
    });
  } catch (e) {
    results.push({ id: 'remote_telemetry_parse_with_reason', name: 'Remote Telemetry Parse Diagnostics', passed: false, detail: String(e) });
  }

  // 39. parseRemoteConfigRecordWithReason + applyRemoteConfigurationToParams hydration
  try {
    const parsedCfg = parseRemoteConfigRecordWithReason(
      DEFAULT_PRIMARY_GATEWAY_ID,
      {
        deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
        sourceMode: 'hardware_ble',
        chemistry: 'LFP',
        cellCount: 8,
        nominalCapacityAh: 100,
        parameters: {
          battery_chemistry: 'LFP',
          cell_count: 8,
          battery_capacity: 100,
          cell_ovp: 3.65,
          cell_uvp: 2.5,
          uart1_protocol: '01 - JIKONG RS485 Modbus',
        },
      },
      1_766_500_000_000
    );
    const missingParams = parseRemoteConfigRecordWithReason(
      DEFAULT_PRIMARY_GATEWAY_ID,
      { sourceMode: 'hardware_ble', chemistry: 'LFP' },
      1_766_500_000_000
    );
    const hydrated = parsedCfg.config
      ? applyRemoteConfigurationToParams(createUnverifiedHardwareParameters(), parsedCfg.config, 'JK02_32S')
      : [];
    const ovp = hydrated.find((p) => p.id === 'cell_ovp');
    const cap = hydrated.find((p) => p.id === 'battery_capacity');
    const count = hydrated.find((p) => p.id === 'cell_count');
    const chem = hydrated.find((p) => p.id === 'battery_chemistry');
    const uart = hydrated.find((p) => p.id === 'uart1_protocol');

    const passed =
      parsedCfg.config !== null &&
      missingParams.config === null &&
      Boolean(missingParams.rejectionReason?.includes('parameters')) &&
      ovp?.currentValue === 3.65 &&
      cap?.currentValue === 100 &&
      count?.currentValue === 8 &&
      chem?.currentValue === 'LFP' &&
      uart?.currentValue === '01 - JIKONG RS485 Modbus';

    results.push({
      id: 'remote_config_parse_and_hydrate',
      name: 'Remote BMS Configuration Parsing & Parameter Hydration',
      passed,
      detail: passed
        ? 'Parses configuration/active, rejects missing parameters map with reason, and hydrates chemistry, capacity, cells, OVP, and UART1 protocol.'
        : `Unexpected config hydration: cfg=${Boolean(parsedCfg.config)}, ovp=${ovp?.currentValue}, cap=${cap?.currentValue}, count=${count?.currentValue}, chem=${chem?.currentValue}, uart=${uart?.currentValue}.`,
    });
  } catch (e) {
    results.push({ id: 'remote_config_parse_and_hydrate', name: 'Remote Config Hydration', passed: false, detail: String(e) });
  }

  // 40. enrichTelemetryWithMeta backfills nominalCapacityAh from metadata when telemetry/latest omits it
  try {
    const base = buildRemoteTelemetryWithReason(
      DEFAULT_PRIMARY_GATEWAY_ID,
      {
        deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
        sourceMode: 'hardware_ble',
        socPercent: 0,
        remainingCapacityAh: 0,
        cellVoltagesV: [3.1, 3.1, 3.1, 3.1, 3.1, 3.1, 3.1, 3.1],
      },
      '2026-12-24T06:00:00.000Z'
    ).telemetry!;

    const enriched = enrichTelemetryWithMeta(base, { nominalCapacityAh: 100, cellCount: 8 });
    const unchanged = enrichTelemetryWithMeta(base, { nominalCapacityAh: 0 });
    const passed =
      base.nominalCapacityAh === 0 &&
      enriched.nominalCapacityAh === 100 &&
      unchanged === base;

    results.push({
      id: 'telemetry_meta_capacity_enrichment',
      name: 'Metadata Nominal Capacity Enrichment (0% SOC / Stripped Rules Field)',
      passed,
      detail: passed
        ? 'Backfills nominalCapacityAh=100Ah from device/meta/config when telemetry/latest omits it, and leaves unchanged when metadata is absent.'
        : `Unexpected enrichment: base=${base.nominalCapacityAh}, enriched=${enriched.nominalCapacityAh}.`,
    });
  } catch (e) {
    results.push({ id: 'telemetry_meta_capacity_enrichment', name: 'Metadata Capacity Enrichment', passed: false, detail: String(e) });
  }

  // 41. shouldRetryListenerError prevents 6s teardown loop on RTDB permission_denied while retrying transient failures
  try {
    const remediation = buildRtdbPermissionRemediationMessage(
      `devices/${DEFAULT_PRIMARY_GATEWAY_ID}/telemetry/latest`,
      DEFAULT_PRIMARY_GATEWAY_ID,
      'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2'
    );
    const noRetryOnPerm = !shouldRetryListenerError(new Error('permission_denied at /devices/A4_C1_38_06_B8_4A/telemetry/latest'));
    const noRetryOnRemediation = !shouldRetryListenerError(new Error(remediation));
    const noRetryOnMissingDoc = !shouldRetryListenerError(new Error('Device is not registered in Firestore yet.'));
    const retriesOffline = shouldRetryListenerError(new Error('Failed to get document because the client is offline.'));
    const retriesNetwork = shouldRetryListenerError(new Error('Network request failed'));

    const passed =
      noRetryOnPerm &&
      noRetryOnRemediation &&
      noRetryOnMissingDoc &&
      retriesOffline &&
      retriesNetwork &&
      remediation.includes('database.rules.json') &&
      remediation.includes('aQ4ry5qJhuf0forJm9m1Mf6Lh6t2') &&
      remediation.includes(DEFAULT_PRIMARY_GATEWAY_ID);

    results.push({
      id: 'rtdb_permission_no_retry_storm',
      name: 'RTDB Permission Denied Non-Looping Guard & Remediation Message',
      passed,
      detail: passed
        ? 'Prevents 6s Firestore/RTDB teardown storms on static permission_denied while retrying transient network failures.'
        : `Unexpected guard result: perm=${noRetryOnPerm}, rem=${noRetryOnRemediation}, offline=${retriesOffline}, net=${retriesNetwork}.`,
    });
  } catch (e) {
    results.push({ id: 'rtdb_permission_no_retry_storm', name: 'RTDB Permission Retry Guard', passed: false, detail: String(e) });
  }

  // 42. shouldAttachFirestoreOnlyFallback allows read-only Firestore fallback strictly on rtdb_permission_denied with server-verified Firestore owner
  try {
    const rtdbDeniedVerifiedFs = {
      ok: false,
      status: 'rtdb_permission_denied' as const,
      deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      signedInUid: 'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2',
      firestoreOwnerUid: 'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2',
      rtdbOwnerUid: null,
      firestoreFromCache: false,
      message: 'RTDB PERMISSION_DENIED',
    };
    const rtdbDeniedCachedFs = { ...rtdbDeniedVerifiedFs, firestoreFromCache: true };
    const rtdbDeniedWrongFs = { ...rtdbDeniedVerifiedFs, firestoreOwnerUid: 'other-uid' };
    const verifiedMismatch = {
      ...rtdbDeniedVerifiedFs,
      status: 'uid_mismatch_rtdb' as const,
      rtdbOwnerUid: 'actual-other-uid',
    };
    const placeholderDenied = { ...rtdbDeniedVerifiedFs, deviceId: 'jk_bms_unit' };

    const fullSubStaysStrict = !shouldAttachRemoteDeviceSubscriptions(rtdbDeniedVerifiedFs, DEFAULT_PRIMARY_GATEWAY_ID);
    const allowsFallback = shouldAttachFirestoreOnlyFallback(rtdbDeniedVerifiedFs, DEFAULT_PRIMARY_GATEWAY_ID);
    const blocksCached = !shouldAttachFirestoreOnlyFallback(rtdbDeniedCachedFs, DEFAULT_PRIMARY_GATEWAY_ID);
    const blocksWrongFs = !shouldAttachFirestoreOnlyFallback(rtdbDeniedWrongFs, DEFAULT_PRIMARY_GATEWAY_ID);
    const blocksRealMismatch = !shouldAttachFirestoreOnlyFallback(verifiedMismatch, DEFAULT_PRIMARY_GATEWAY_ID);
    const blocksPlaceholder = !shouldAttachFirestoreOnlyFallback(placeholderDenied, 'jk_bms_unit');

    const passed =
      fullSubStaysStrict &&
      allowsFallback &&
      blocksCached &&
      blocksWrongFs &&
      blocksRealMismatch &&
      blocksPlaceholder;

    results.push({
      id: 'rtdb_permission_firestore_fallback_guard',
      name: 'Strict Firestore-Only Fallback Guard on RTDB PERMISSION_DENIED',
      passed,
      detail: passed
        ? 'Enables read-only Firestore fallback strictly when Firestore server read verifies owner and RTDB ownerUid is unreadable; keeps commands/full RTDB gated and blocks mismatches/cache/placeholders.'
        : `Unexpected fallback guard: strict=${fullSubStaysStrict}, allow=${allowsFallback}, noCache=${blocksCached}, noWrongFs=${blocksWrongFs}, noMismatch=${blocksRealMismatch}, noPlaceholder=${blocksPlaceholder}.`,
    });
  } catch (e) {
    results.push({ id: 'rtdb_permission_firestore_fallback_guard', name: 'Firestore Fallback Guard', passed: false, detail: String(e) });
  }

  // 43. Missing heartbeat yields UNKNOWN (never ONLINE from Firestore registration), while fresh heartbeat reports ONLINE with separate BLE state
  try {
    const nowMs = Date.parse('2026-12-24T12:00:30.000Z');
    const noHeartbeat = summarizeCloudDashboardStatus({
      signedIn: true,
      emailVerified: true,
      firebaseConnected: true,
      selectedDeviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      gatewayStatus: null,
      telemetryHealth: { status: 'WAITING', ageSeconds: null },
      lastTelemetryIso: null,
      nowMs,
    });
    const staleHeartbeat = summarizeCloudDashboardStatus({
      signedIn: true,
      emailVerified: true,
      firebaseConnected: true,
      selectedDeviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      gatewayStatus: {
        bleState: 'connected_verified',
        gatewayOnline: true,
        samplingHz: 1,
        updatedAtIso: '2026-12-24T11:59:00.000Z',
        source: 'rtdb_onValue',
      },
      telemetryHealth: { status: 'STALE', ageSeconds: 90 },
      lastTelemetryIso: '2026-12-24T11:59:00.000Z',
      nowMs,
    });
    const liveServiceBleDisconnected = summarizeCloudDashboardStatus({
      signedIn: true,
      emailVerified: true,
      firebaseConnected: true,
      selectedDeviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      gatewayStatus: {
        bleState: 'disconnected',
        gatewayOnline: true,
        samplingHz: 0,
        updatedAtIso: '2026-12-24T12:00:20.000Z',
        source: 'rtdb_onValue',
      },
      telemetryHealth: { status: 'WAITING', ageSeconds: null },
      lastTelemetryIso: null,
      nowMs,
    });

    const passed =
      noHeartbeat.firebaseState === 'CONNECTED' &&
      noHeartbeat.gatewayState === 'UNKNOWN' &&
      noHeartbeat.bmsBleState === 'DISCONNECTED' &&
      staleHeartbeat.gatewayState === 'OFFLINE' &&
      staleHeartbeat.bmsBleState === 'DISCONNECTED' &&
      liveServiceBleDisconnected.firebaseState === 'CONNECTED' &&
      liveServiceBleDisconnected.gatewayState === 'ONLINE' &&
      liveServiceBleDisconnected.bmsBleState === 'DISCONNECTED';

    results.push({
      id: 'heartbeat_honesty_separation',
      name: 'Heartbeat Honesty & Separate Firebase / Gateway / BLE States',
      passed,
      detail: passed
        ? 'Reports UNKNOWN without heartbeat, OFFLINE when heartbeat expires (>60s), and ONLINE + BLE DISCONNECTED when gateway service is alive without physical BLE.'
        : `Unexpected states: none=${noHeartbeat.gatewayState}/${noHeartbeat.bmsBleState}, stale=${staleHeartbeat.gatewayState}/${staleHeartbeat.bmsBleState}, liveNoBle=${liveServiceBleDisconnected.gatewayState}/${liveServiceBleDisconnected.bmsBleState}.`,
    });
  } catch (e) {
    results.push({ id: 'heartbeat_honesty_separation', name: 'Heartbeat Honesty Separation', passed: false, detail: String(e) });
  }

  // 44. Active Firebase path probe plan covers all required RTDB/Firestore read targets and isolates diagnostic writes
  try {
    const plan = buildActiveProbePlan(DEFAULT_PRIMARY_GATEWAY_ID);
    const readPaths = new Set(
      plan.filter((p) => p.kind === 'read').map((p) => `${p.store}:${p.path}`)
    );
    const requiredReads = [
      `RTDB:devices/${DEFAULT_PRIMARY_GATEWAY_ID}`,
      `RTDB:devices/${DEFAULT_PRIMARY_GATEWAY_ID}/ownerUid`,
      `RTDB:devices/${DEFAULT_PRIMARY_GATEWAY_ID}/status`,
      `RTDB:devices/${DEFAULT_PRIMARY_GATEWAY_ID}/status/gateway`,
      `RTDB:devices/${DEFAULT_PRIMARY_GATEWAY_ID}/telemetry`,
      `RTDB:devices/${DEFAULT_PRIMARY_GATEWAY_ID}/telemetry/latest`,
      `RTDB:devices/${DEFAULT_PRIMARY_GATEWAY_ID}/configuration`,
      `RTDB:devices/${DEFAULT_PRIMARY_GATEWAY_ID}/configuration/active`,
      `RTDB:devices/${DEFAULT_PRIMARY_GATEWAY_ID}/commands`,
      `Firestore:devices/${DEFAULT_PRIMARY_GATEWAY_ID}`,
    ];
    const allReadsPresent = requiredReads.every((r) => readPaths.has(r));
    const writeTargets = plan.filter((p) => p.kind === 'write_read_delete');
    const writesIsolated =
      writeTargets.length === 2 &&
      writeTargets.every((w) => {
        const sub = w.path.replace(`devices/${DEFAULT_PRIMARY_GATEWAY_ID}/`, '').split('/')[0];
        return (
          w.path.startsWith(`devices/${DEFAULT_PRIMARY_GATEWAY_ID}/diagnostics/`) &&
          !(FORBIDDEN_WRITE_PROBE_SUBPATHS as readonly string[]).includes(sub)
        );
      });

    const passed = allReadsPresent && writesIsolated;
    results.push({
      id: 'active_firebase_path_probe_plan',
      name: 'Active Firebase Path Probe Coverage & Non-Destructive Write Isolation',
      passed,
      detail: passed
        ? 'Covers all 10 required RTDB/Firestore read paths and restricts write/read-back/delete checks strictly to diagnostics/webProbe.'
        : `Unexpected probe plan: allReadsPresent=${allReadsPresent}, writesIsolated=${writesIsolated}.`,
    });
  } catch (e) {
    results.push({ id: 'active_firebase_path_probe_plan', name: 'Active Probe Plan', passed: false, detail: String(e) });
  }

  // 45. Missing or zero SOH is NEVER invented as 100%, and optional telemetry fields map verbatim
  try {
    const basePayload = {
      deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      sourceMode: 'hardware_ble',
      socPercent: 64,
      packVoltageV: 26.52,
      packCurrentA: 4.5,
      packPowerW: 119.3,
      remainingCapacityAh: 64.0,
      nominalCapacityAh: 100,
      cycleCount: 18,
      mosfetTempC: 31.2,
      batteryTemp1C: 27.8,
      batteryTemp2C: 28.4,
      cellVoltagesV: [3.315, 3.316, 3.314, 3.315, 3.316, 3.315, 3.314, 3.315],
    };
    const missingSoh = buildRemoteTelemetryWithReason(
      DEFAULT_PRIMARY_GATEWAY_ID,
      basePayload,
      '2026-12-24T12:00:00.000Z'
    );
    const zeroSoh = buildRemoteTelemetryWithReason(
      DEFAULT_PRIMARY_GATEWAY_ID,
      { ...basePayload, sohPercent: 0 },
      '2026-12-24T12:00:01.000Z'
    );
    const validSoh = buildRemoteTelemetryWithReason(
      DEFAULT_PRIMARY_GATEWAY_ID,
      { ...basePayload, sohPercent: 97 },
      '2026-12-24T12:00:02.000Z'
    );

    const passed =
      missingSoh.telemetry !== null &&
      missingSoh.telemetry.sohPercent === null &&
      missingSoh.telemetry.nominalCapacityAh === 100 &&
      missingSoh.telemetry.cycleCount === 18 &&
      missingSoh.telemetry.batteryTemp2C === 28.4 &&
      missingSoh.telemetry.cells.length === 8 &&
      zeroSoh.telemetry !== null &&
      zeroSoh.telemetry.sohPercent === null &&
      validSoh.telemetry !== null &&
      validSoh.telemetry.sohPercent === 97;

    results.push({
      id: 'soh_no_invention_and_optional_fields',
      name: 'Honest SOH Handling & Optional Telemetry Field Mapping',
      passed,
      detail: passed
        ? 'Missing/zero SOH stays null (never invented 100%), valid SOH=97% preserved, and nominalCapacityAh/cycleCount/batteryTemp2C/8 cells map verbatim.'
        : `Unexpected mapping: missing=${missingSoh.telemetry?.sohPercent}, zero=${zeroSoh.telemetry?.sohPercent}, valid=${validSoh.telemetry?.sohPercent}, cap=${missingSoh.telemetry?.nominalCapacityAh}, cycles=${missingSoh.telemetry?.cycleCount}, temp2=${missingSoh.telemetry?.batteryTemp2C}.`,
    });
  } catch (e) {
    results.push({ id: 'soh_no_invention_and_optional_fields', name: 'SOH Honesty', passed: false, detail: String(e) });
  }

  // 46. onIdTokenChanged guard prevents infinite ownership-check loop during getIdTokenResult(true)
  try {
    const uid = 'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2';
    const blocksWhileInFlight = !shouldTriggerOwnershipRecheckOnTokenChange({
      uid,
      emailVerified: true,
      previousAuthKey: `${uid}:true`,
      checkInFlight: true,
      checkOk: false,
      retryNeeded: true,
      status: null,
    });
    const blocksStaticRtdbDenied = !shouldTriggerOwnershipRecheckOnTokenChange({
      uid,
      emailVerified: true,
      previousAuthKey: `${uid}:true`,
      checkInFlight: false,
      checkOk: false,
      retryNeeded: false,
      status: 'rtdb_permission_denied',
    });
    const blocksUidMismatch = !shouldTriggerOwnershipRecheckOnTokenChange({
      uid,
      emailVerified: true,
      previousAuthKey: `${uid}:true`,
      checkInFlight: false,
      checkOk: false,
      retryNeeded: true,
      status: 'uid_mismatch_rtdb',
    });
    const allowsEmailVerifiedFlip = shouldTriggerOwnershipRecheckOnTokenChange({
      uid,
      emailVerified: true,
      previousAuthKey: `${uid}:false`,
      checkInFlight: false,
      checkOk: false,
      retryNeeded: false,
      status: 'rtdb_permission_denied',
    });
    const allowsTransientRetry = shouldTriggerOwnershipRecheckOnTokenChange({
      uid,
      emailVerified: true,
      previousAuthKey: `${uid}:true`,
      checkInFlight: false,
      checkOk: false,
      retryNeeded: true,
      status: 'not_registered_firestore',
    });

    const passed =
      blocksWhileInFlight &&
      blocksStaticRtdbDenied &&
      blocksUidMismatch &&
      allowsEmailVerifiedFlip &&
      allowsTransientRetry;

    results.push({
      id: 'token_change_no_ownership_loop',
      name: 'Token-Refresh Loop Guard on Ownership Checks',
      passed,
      detail: passed
        ? 'Blocks self-retriggering loops on in-flight checks, rtdb_permission_denied, and uid_mismatch, while allowing genuine auth-claim changes and transient retries.'
        : `Guard mismatch: inFlight=${blocksWhileInFlight}, rtdbDenied=${blocksStaticRtdbDenied}, mismatch=${blocksUidMismatch}, claimFlip=${allowsEmailVerifiedFlip}, retry=${allowsTransientRetry}.`,
    });
  } catch (e) {
    results.push({ id: 'token_change_no_ownership_loop', name: 'Token Loop Guard', passed: false, detail: String(e) });
  }

  // 47. Device ID guard rejects placeholders/demo IDs and never auto-selects unrelated gateway 5E_FB_68_38_28_AD
  try {
    const rejectsPlaceholders =
      isPlaceholderGatewayId('jk_bms_unit') &&
      isPlaceholderGatewayId('default_jk_bms') &&
      isPlaceholderGatewayId('DEMO-001') &&
      !isPlaceholderGatewayId(DEFAULT_PRIMARY_GATEWAY_ID);
    const chosenPrimary = pickDefaultGatewayDeviceId('', [
      {
        deviceId: '5E_FB_68_38_28_AD',
        deviceName: 'Other Unit',
        chemistry: 'LFP',
        cellCount: 8,
        nominalCapacityAh: 100,
        updatedAtIso: '2026-12-24T12:00:00.000Z',
      },
      {
        deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
        deviceName: '512261K43004816',
        chemistry: 'LFP',
        cellCount: 8,
        nominalCapacityAh: 100,
        updatedAtIso: '2026-12-24T12:00:00.000Z',
      },
    ]);
    const passed = rejectsPlaceholders && chosenPrimary === DEFAULT_PRIMARY_GATEWAY_ID;
    results.push({
      id: 'device_id_guard_no_placeholder_or_wrong_gateway',
      name: 'Gateway Device ID Guard & Primary Gateway Selection',
      passed,
      detail: passed
        ? 'Rejects jk_bms_unit, default_jk_bms, and DEMO-001; prioritizes A4_C1_38_06_B8_4A over unrelated devices.'
        : `Unexpected selection: rejectsPlaceholders=${rejectsPlaceholders}, chosenPrimary=${chosenPrimary}.`,
    });
  } catch (e) {
    results.push({ id: 'device_id_guard_no_placeholder_or_wrong_gateway', name: 'Gateway ID Guard', passed: false, detail: String(e) });
  }

  // 48. JK02 binary parser preserves raw zero SOH as null instead of inventing 100%
  try {
    const base = createTestBinaryFixtureTelemetry(8, 100, 64);
    const zeroFrame = encodeJk02TelemetryFrame({ ...base, sohPercent: null }, 'JK02_32S');
    const parsed = decodeJk02TelemetryFrame(zeroFrame, DEFAULT_PRIMARY_GATEWAY_ID, undefined, 'JK02_32S');
    const passed = parsed.sohPercent === null;
    results.push({
      id: 'jk02_parser_honest_zero_soh',
      name: 'JK02 Protocol Parser Preserves Unavailable SOH as Null',
      passed,
      detail: passed
        ? 'JK02 byte 158+32 == 0 decodes to sohPercent=null rather than fabricated 100%.'
        : `Expected sohPercent=null, got ${parsed.sohPercent}.`,
    });
  } catch (e) {
    results.push({ id: 'jk02_parser_honest_zero_soh', name: 'JK02 Zero SOH', passed: false, detail: String(e) });
  }

  // 49. RTDB SDK vs REST cross-check deterministically classifies every PERMISSION_DENIED root cause
  try {
    const uid = 'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2';
    const proj = 'gen-lang-client-0588372091';
    const stale = diagnoseRtdbPermissionDenial({
      projectId: proj,
      authUid: uid,
      tokenEmailVerified: true,
      tokenAud: proj,
      sdkOwnerStatus: 'permission_denied',
      restHttpStatus: 200,
      restBody: uid,
    });
    const missing = diagnoseRtdbPermissionDenial({
      projectId: proj,
      authUid: uid,
      tokenEmailVerified: true,
      tokenAud: proj,
      sdkOwnerStatus: 'permission_denied',
      restHttpStatus: 200,
      restBody: null,
    });
    const mismatch = diagnoseRtdbPermissionDenial({
      projectId: proj,
      authUid: uid,
      tokenEmailVerified: true,
      tokenAud: proj,
      sdkOwnerStatus: 'permission_denied',
      restHttpStatus: 200,
      restBody: 'OTHER_ACCOUNT_UID',
    });
    const unverified = diagnoseRtdbPermissionDenial({
      projectId: proj,
      authUid: uid,
      tokenEmailVerified: false,
      tokenAud: proj,
      sdkOwnerStatus: 'permission_denied',
      restHttpStatus: 403,
      restBody: { error: 'Permission denied' },
    });
    const wrongProj = diagnoseRtdbPermissionDenial({
      projectId: proj,
      authUid: uid,
      tokenEmailVerified: true,
      tokenAud: 'wrong-project-id',
      sdkOwnerStatus: 'permission_denied',
      restHttpStatus: 401,
      restBody: { error: 'Unauthorized' },
    });
    const rules403 = diagnoseRtdbPermissionDenial({
      projectId: proj,
      authUid: uid,
      tokenEmailVerified: true,
      tokenAud: proj,
      sdkOwnerStatus: 'permission_denied',
      restHttpStatus: 403,
      restBody: { error: 'Permission denied' },
    });
    const passed =
      stale.cause === 'sdk_token_stale' &&
      missing.cause === 'owner_node_missing' &&
      mismatch.cause === 'owner_uid_mismatch' &&
      unverified.cause === 'token_claim_unverified' &&
      wrongProj.cause === 'token_project_mismatch' &&
      rules403.cause === 'deployed_rules_or_protected_owner_403';
    results.push({
      id: 'rtdb_permission_root_cause_classifier',
      name: 'RTDB SDK vs REST Permission-Denied Root-Cause Classifier',
      passed,
      detail: passed
        ? 'Accurately separates stale SDK auth token, missing ownerUid, real UID mismatch, unverified email claim, wrong project aud, and deployed-rule 403.'
        : `Unexpected causes: stale=${stale.cause}, missing=${missing.cause}, mismatch=${mismatch.cause}, unverified=${unverified.cause}, wrongProj=${wrongProj.cause}, rules403=${rules403.cause}.`,
    });
  } catch (e) {
    results.push({ id: 'rtdb_permission_root_cause_classifier', name: 'RTDB Diagnosis Classifier', passed: false, detail: String(e) });
  }

  // 50. Firestore Quota Guard tracks read counters, avoided reads, and shared RTDB refCounting
  try {
    resetFirestoreEfficiencyMetricsForTests();
    recordFirestoreRead('ownership', 'test ownership read', 1);
    recordFirestoreReadAvoided('history', 'cached history hit', 40);
    recordOwnershipVerificationAttempt('uid_1', DEFAULT_PRIMARY_GATEWAY_ID, false);
    recordOwnershipVerificationAttempt('uid_1', DEFAULT_PRIMARY_GATEWAY_ID, false);
    const fs1 = registerFirestoreListener('fs:test', 'devices/A4/commands');
    const fs2 = registerFirestoreListener('fs:test', 'devices/A4/commands');
    const rt1 = registerRtdbListener('rtdb:test', 'devices/A4/telemetry/latest');
    const rt2 = registerRtdbListener('rtdb:test', 'devices/A4/telemetry/latest');
    const midSnap = getFirestoreEfficiencySnapshot();
    unregisterFirestoreListener('fs:test');
    unregisterFirestoreListener('fs:test');
    unregisterRtdbListener('rtdb:test');
    unregisterRtdbListener('rtdb:test');
    const endSnap = getFirestoreEfficiencySnapshot();

    const passed =
      !fs1.duplicate &&
      fs2.duplicate &&
      !rt1.sharedExisting &&
      rt2.sharedExisting &&
      midSnap.totalReadsInitiated === 1 &&
      midSnap.readsByCategory.ownership === 1 &&
      midSnap.readsAvoided === 40 &&
      midSnap.avoidedByCategory.history === 40 &&
      midSnap.duplicateFirestoreListenersPrevented === 1 &&
      midSnap.duplicateRtdbListenersShared === 1 &&
      midSnap.repeatedOwnershipChecksDetected === 1 &&
      endSnap.activeFirestoreListenerCount === 0 &&
      endSnap.activeRtdbListenerCount === 0;

    resetFirestoreEfficiencyMetricsForTests();

    results.push({
      id: 'firestore_quota_guard_counters_and_refcounts',
      name: 'Firestore Quota Guard Counters & Shared Listener RefCounting',
      passed,
      detail: passed
        ? 'Accurately tracks reads initiated/avoided, prevents duplicate listeners, refCounts shared RTDB streams to zero on unmount, and flags rapid uncached ownership checks.'
        : `Unexpected counters: mid=${JSON.stringify(midSnap)}, endFs=${endSnap.activeFirestoreListenerCount}, endRt=${endSnap.activeRtdbListenerCount}.`,
    });
  } catch (e) {
    resetFirestoreEfficiencyMetricsForTests();
    results.push({ id: 'firestore_quota_guard_counters_and_refcounts', name: 'Quota Guard Counters', passed: false, detail: String(e) });
  }

  // 51. Firestore Quota Circuit Breaker activates 5-15m exponential cooldown on resource-exhausted and recovers
  try {
    resetFirestoreEfficiencyMetricsForTests();
    const recognizesCode = isFirestoreQuotaError({ code: 'resource-exhausted', message: 'Quota exceeded.' });
    const ignoresPermDenied = !isFirestoreQuotaError({ code: 'permission-denied', message: 'Missing permissions' });
    const triggered1 = recordFirestoreError({ code: 'resource-exhausted', message: 'Daily quota exceeded' }, 'history');
    const cd1 = isFirestoreInQuotaCooldown();
    const triggered2 = recordFirestoreError({ code: 'resource-exhausted', message: 'Daily quota exceeded' }, 'ownership');
    const cd2 = isFirestoreInQuotaCooldown();
    const snapCooldown = getFirestoreEfficiencySnapshot();
    recordFirestoreSuccess();
    const cdAfterSuccess = isFirestoreInQuotaCooldown();
    resetFirestoreQuotaCooldown();

    const passed =
      recognizesCode &&
      ignoresPermDenied &&
      triggered1 &&
      triggered2 &&
      cd1.inCooldown &&
      cd1.remainingSeconds >= 250 &&
      cd1.remainingSeconds <= 305 &&
      cd2.inCooldown &&
      cd2.remainingSeconds >= 550 &&
      snapCooldown.quotaErrorCount === 2 &&
      !cdAfterSuccess.inCooldown &&
      isRecoverableCloudError('FirebaseError: [code=resource-exhausted]: Quota exceeded');

    resetFirestoreEfficiencyMetricsForTests();

    results.push({
      id: 'firestore_quota_circuit_breaker_backoff',
      name: 'Firestore Quota Cooldown Circuit Breaker & Recovery',
      passed,
      detail: passed
        ? 'Enters 5m -> 10m exponential cooldown on resource-exhausted without breaking recoverable error classification, and clears cleanly on recovery.'
        : `Cooldown mismatch: recognizesCode=${recognizesCode}, cd1=${cd1.remainingSeconds}s, cd2=${cd2.remainingSeconds}s, after=${cdAfterSuccess.inCooldown}.`,
    });
  } catch (e) {
    resetFirestoreEfficiencyMetricsForTests();
    results.push({ id: 'firestore_quota_circuit_breaker_backoff', name: 'Quota Cooldown Circuit Breaker', passed: false, detail: String(e) });
  }

  // 52. RTDB Primary Subscriptions remain active even when Firestore is quota-degraded
  try {
    const uid = 'aQ4ry5qJhuf0forJm9m1Mf6Lh6t2';
    const rtdbVerifiedDegradedFs = {
      ok: true,
      status: 'verified' as const,
      deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      signedInUid: uid,
      firestoreOwnerUid: null,
      rtdbOwnerUid: uid,
      firestoreDegraded: true,
      message: 'Verified via RTDB ownerUid while Firestore is in quota cooldown.',
    };
    const attachRtdb = shouldAttachRemoteDeviceSubscriptions(
      rtdbVerifiedDegradedFs,
      DEFAULT_PRIMARY_GATEWAY_ID
    );
    const firestoreOnlyFallback = shouldAttachFirestoreOnlyFallback(
      rtdbVerifiedDegradedFs,
      DEFAULT_PRIMARY_GATEWAY_ID
    );
    const txPlan = buildRtdbCommandTransitionPlan('acknowledged', true);
    const probePlan = buildActiveProbePlan(DEFAULT_PRIMARY_GATEWAY_ID);
    const rtdbTargets = probePlan.filter((target) => target.store === 'RTDB');
    const passed =
      attachRtdb &&
      !firestoreOnlyFallback &&
      txPlan.length === 3 &&
      txPlan[0] === 'pending_gateway' &&
      txPlan[1] === 'sent_to_bms' &&
      txPlan[2] === 'acknowledged' &&
      rtdbTargets.length >= 4 &&
      FORBIDDEN_WRITE_PROBE_SUBPATHS.length > 0;

    results.push({
      id: 'rtdb_primary_no_firestore_fallback_stream',
      name: 'RTDB Primary Streams Succeed Independently When Firestore Quota Degraded',
      passed,
      detail: passed
        ? 'Verified RTDB ownership + telemetry streams attach even when Firestore is degraded, Firestore-only fallback stays off, and RTDB probe plan covers all hardware paths.'
        : `Unexpected result: attachRtdb=${attachRtdb}, firestoreOnlyFallback=${firestoreOnlyFallback}, txPlan=${txPlan.join('->')}, rtdbTargets=${rtdbTargets.length}.`,
    });
  } catch (e) {
    results.push({ id: 'rtdb_primary_no_firestore_fallback_stream', name: 'RTDB Primary Streams', passed: false, detail: String(e) });
  }

  // 53. Live hardware_ble telemetry corroborates ONLINE/CONNECTED when status/gateway is expired or pre-connect, while newer BMS disconnect still forces DISCONNECTED
  try {
    const nowMs = 1_700_100_000_000;
    const freshTelMs = nowMs - 1_500;
    const freshTelIso = new Date(freshTelMs).toISOString();
    const expiredGwMs = nowMs - 75_000;
    const expiredGwIso = new Date(expiredGwMs).toISOString();
    const stalePreConnectGwMs = nowMs - 12_000;
    const stalePreConnectGwIso = new Date(stalePreConnectGwMs).toISOString();
    const newerDisconnectGwMs = nowMs - 500;
    const newerDisconnectGwIso = new Date(newerDisconnectGwMs).toISOString();

    // Case A: Heartbeat missed/expired (>60s) while real hardware_ble telemetry arrives <8s old after last heartbeat
    const missedHeartbeatHealth = evaluateTelemetryHealth({
      sourceMode: 'hardware_ble',
      transport: 'firebase_gateway',
      connectionState: 'disconnected',
      hasTelemetry: true,
      lastPacketWallMs: freshTelMs,
      gatewayOnline: true,
      gatewayBleState: 'connected_verified',
      gatewayStatusUpdatedAtMs: expiredGwMs,
      nowMs,
    });
    const missedHeartbeatSummary = summarizeCloudDashboardStatus({
      signedIn: true,
      emailVerified: true,
      firebaseConnected: true,
      selectedDeviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      gatewayStatus: {
        bleState: 'connected_verified',
        gatewayOnline: true,
        samplingHz: 1,
        updatedAtIso: expiredGwIso,
        updatedAtMs: expiredGwMs,
        source: 'rtdb_onValue',
      },
      telemetryHealth: missedHeartbeatHealth,
      lastTelemetryIso: freshTelIso,
      lastTelemetryUpdatedAtMs: freshTelMs,
      lastTelemetrySourceMode: 'hardware_ble',
      nowMs,
    });

    // Case B: Older pre-connect status/gateway ('disconnected' / false) while strictly newer (>2s) hardware_ble telemetry streams
    const preConnectHealth = evaluateTelemetryHealth({
      sourceMode: 'hardware_ble',
      transport: 'firebase_gateway',
      connectionState: 'disconnected',
      hasTelemetry: true,
      lastPacketWallMs: freshTelMs,
      gatewayOnline: false,
      gatewayBleState: 'disconnected',
      gatewayStatusUpdatedAtMs: stalePreConnectGwMs,
      nowMs,
    });
    const preConnectSummary = summarizeCloudDashboardStatus({
      signedIn: true,
      emailVerified: true,
      firebaseConnected: true,
      selectedDeviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      gatewayStatus: {
        bleState: 'disconnected',
        gatewayOnline: false,
        samplingHz: 0,
        updatedAtIso: stalePreConnectGwIso,
        updatedAtMs: stalePreConnectGwMs,
        source: 'rtdb_onValue',
      },
      telemetryHealth: preConnectHealth,
      lastTelemetryIso: freshTelIso,
      lastTelemetryUpdatedAtMs: freshTelMs,
      lastTelemetrySourceMode: 'hardware_ble',
      nowMs,
    });

    // Case C: Genuine BMS disconnect reported AFTER telemetry -> stays ONLINE + BLE DISCONNECTED
    const realDisconnectHealth = evaluateTelemetryHealth({
      sourceMode: 'hardware_ble',
      transport: 'firebase_gateway',
      connectionState: 'disconnected',
      hasTelemetry: true,
      lastPacketWallMs: freshTelMs,
      gatewayOnline: true,
      gatewayBleState: 'disconnected',
      gatewayStatusUpdatedAtMs: newerDisconnectGwMs,
      nowMs,
    });
    const realDisconnectSummary = summarizeCloudDashboardStatus({
      signedIn: true,
      emailVerified: true,
      firebaseConnected: true,
      selectedDeviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      gatewayStatus: {
        bleState: 'disconnected',
        gatewayOnline: true,
        samplingHz: 0,
        updatedAtIso: newerDisconnectGwIso,
        updatedAtMs: newerDisconnectGwMs,
        source: 'rtdb_onValue',
      },
      telemetryHealth: realDisconnectHealth,
      lastTelemetryIso: freshTelIso,
      lastTelemetryUpdatedAtMs: freshTelMs,
      lastTelemetrySourceMode: 'hardware_ble',
      nowMs,
    });

    // Case D: Firebase CONNECTED with null gateway status NEVER marks BLE CONNECTED
    const firebaseOnlySummary = summarizeCloudDashboardStatus({
      signedIn: true,
      emailVerified: true,
      firebaseConnected: true,
      selectedDeviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      gatewayStatus: null,
      telemetryHealth: { status: 'WAITING', ageSeconds: null },
      lastTelemetryIso: null,
      lastTelemetryUpdatedAtMs: null,
      lastTelemetrySourceMode: null,
      nowMs,
    });

    const passed =
      missedHeartbeatHealth.status === 'LIVE' &&
      missedHeartbeatSummary.gatewayState === 'ONLINE' &&
      missedHeartbeatSummary.bmsBleState === 'CONNECTED' &&
      preConnectHealth.status === 'LIVE' &&
      preConnectSummary.gatewayState === 'ONLINE' &&
      preConnectSummary.bmsBleState === 'CONNECTED' &&
      realDisconnectHealth.status === 'DISCONNECTED' &&
      realDisconnectSummary.gatewayState === 'ONLINE' &&
      realDisconnectSummary.bmsBleState === 'DISCONNECTED' &&
      firebaseOnlySummary.firebaseState === 'CONNECTED' &&
      firebaseOnlySummary.gatewayState === 'UNKNOWN' &&
      firebaseOnlySummary.bmsBleState === 'DISCONNECTED';

    results.push({
      id: 'live_hardware_telemetry_corroboration_and_disconnect_honesty',
      name: 'Live Hardware Telemetry Corroboration vs Genuine BMS Disconnect',
      passed,
      detail: passed
        ? 'Fresh hardware_ble telemetry promotes missed/pre-connect gateway states to ONLINE + CONNECTED, while newer genuine BMS disconnects remain ONLINE + DISCONNECTED and Firebase-only never fakes BLE.'
        : `Unexpected states: missed=${missedHeartbeatSummary.gatewayState}/${missedHeartbeatSummary.bmsBleState}, pre=${preConnectSummary.gatewayState}/${preConnectSummary.bmsBleState}, disc=${realDisconnectSummary.gatewayState}/${realDisconnectSummary.bmsBleState}, fbOnly=${firebaseOnlySummary.gatewayState}/${firebaseOnlySummary.bmsBleState}.`,
    });
  } catch (e) {
    results.push({ id: 'live_hardware_telemetry_corroboration_and_disconnect_honesty', name: 'Telemetry Corroboration', passed: false, detail: String(e) });
  }

  // 54. Strict gateway boolean parsing & case-insensitive bleState normalization
  try {
    const strictOk =
      parseStrictBoolean(true) &&
      parseStrictBoolean(1) &&
      parseStrictBoolean('true') &&
      parseStrictBoolean(' TRUE ') &&
      !parseStrictBoolean('false') &&
      !parseStrictBoolean('0') &&
      !parseStrictBoolean(false) &&
      !parseStrictBoolean(null);

    const nowMs = 1_700_200_000_000;
    const upperConnecting = evaluateGatewayConnectionState({
      signedIn: true,
      selectedDeviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      gatewayStatus: {
        bleState: ' CONNECTING ',
        gatewayOnline: true,
        samplingHz: 0,
        updatedAtIso: new Date(nowMs - 2_000).toISOString(),
      },
      nowMs,
    });
    const upperConnected = evaluateGatewayConnectionState({
      signedIn: true,
      selectedDeviceId: DEFAULT_PRIMARY_GATEWAY_ID,
      gatewayStatus: {
        bleState: 'CONNECTED_VERIFIED',
        gatewayOnline: true,
        samplingHz: 1,
        updatedAtIso: new Date(nowMs - 2_000).toISOString(),
      },
      nowMs,
    });

    const passed =
      strictOk &&
      upperConnecting.badge === 'CONNECTING' &&
      upperConnecting.bleState === 'connecting' &&
      upperConnected.badge === 'CONNECTED' &&
      upperConnected.bleState === 'connected_verified';

    results.push({
      id: 'strict_gateway_boolean_and_state_normalization',
      name: 'Strict Gateway Boolean Parsing & BLE State Normalization',
      passed,
      detail: passed
        ? 'Rejects string "false"/"0" as offline and normalizes mixed-case/padded bleState values cleanly.'
        : `Unexpected normalization: strictOk=${strictOk}, connecting=${upperConnecting.badge}/${upperConnecting.bleState}, connected=${upperConnected.badge}/${upperConnected.bleState}.`,
    });
  } catch (e) {
    results.push({ id: 'strict_gateway_boolean_and_state_normalization', name: 'Gateway Normalization', passed: false, detail: String(e) });
  }

  // 55. Physical JK BMS 0x02 (JK02_32S / V19.27) Battery Cycle Count decoding & RTDB honesty
  try {
    const raw = new Uint8Array(300);
    raw.set([0x55, 0xaa, 0xeb, 0x90], 0);
    raw[4] = 0x02;
    const view = new DataView(raw.buffer);
    for (let i = 0; i < 8; i++) {
      view.setUint16(6 + i * 2, 3330 + i, true);
    }
    view.setUint32(70, 0xff, true);
    view.setUint32(150, 26668, true);
    view.setInt32(158, 12000, true);
    raw[173] = 84; // SOC 84%
    view.setUint32(174, 84000, true); // Remaining Ah
    view.setUint32(178, 100000, true); // Nominal Ah 100Ah
    view.setUint32(182, 47, true); // Real physical cycle count at 150 + 32 = byte 182..185
    view.setUint32(186, 4850000, true); // Cycle capacity Ah (NOT cycle count) at byte 186..189
    raw[190] = 99; // SOH 99%
    raw[299] = computeJk02Checksum(raw, 299);

    const decodedValid = decodeJk02TelemetryFrame(raw, 'DEV_1927', undefined, 'JK02_32S');

    // Genuine 0 cycle count (brand new pack)
    const rawZero = new Uint8Array(raw);
    new DataView(rawZero.buffer).setUint32(182, 0, true);
    rawZero[299] = computeJk02Checksum(rawZero, 299);
    const decodedZero = decodeJk02TelemetryFrame(rawZero, 'DEV_1927', undefined, 'JK02_32S');

    // Invalid sentinel 0xFFFFFFFF -> null (never 0 or 4294967295)
    const rawSentinel = new Uint8Array(raw);
    new DataView(rawSentinel.buffer).setUint32(182, 0xffffffff, true);
    rawSentinel[299] = computeJk02Checksum(rawSentinel, 299);
    const decodedSentinel = decodeJk02TelemetryFrame(rawSentinel, 'DEV_1927', undefined, 'JK02_32S');

    // RTDB missing vs 0 vs invalid
    const rtdbMissingCycle = buildRemoteTelemetryWithReason(
      DEFAULT_PRIMARY_GATEWAY_ID,
      {
        deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
        sourceMode: 'hardware_ble',
        socPercent: 75,
        cellVoltagesV: [3.32, 3.32, 3.32, 3.32, 3.32, 3.32, 3.32, 3.32],
      },
      '2026-12-26T10:00:00.000Z'
    );
    const rtdbZeroCycle = buildRemoteTelemetryWithReason(
      DEFAULT_PRIMARY_GATEWAY_ID,
      {
        deviceId: DEFAULT_PRIMARY_GATEWAY_ID,
        sourceMode: 'hardware_ble',
        socPercent: 100,
        cycleCount: 0,
        cellVoltagesV: [3.35, 3.35, 3.35, 3.35, 3.35, 3.35, 3.35, 3.35],
      },
      '2026-12-26T10:00:01.000Z'
    );

    const passed =
      inferJk02ProtocolVariant('V19.27') === 'JK02_32S' &&
      decodedValid.cycleCount === 47 &&
      decodedZero.cycleCount === 0 &&
      decodedSentinel.cycleCount === null &&
      parseValidatedCycleCount(undefined) === null &&
      parseValidatedCycleCount(0xffffffff) === null &&
      rtdbMissingCycle.telemetry?.cycleCount === null &&
      rtdbZeroCycle.telemetry?.cycleCount === 0;

    results.push({
      id: 'physical_jk_bms_cycle_count_0x02_decode',
      name: 'Physical JK BMS 0x02 (V19.27) Battery Cycle Count Decode & Validation',
      passed,
      detail: passed
        ? 'Decodes uint32 LE cycleCount at byte 182..185 (150+offset2) for JK02_32S/V19.27, distinguishes 0 from missing/0xFFFFFFFF -> null.'
        : `Unexpected decode: v47=${decodedValid.cycleCount}, v0=${decodedZero.cycleCount}, sentinel=${decodedSentinel.cycleCount}, rtdbMissing=${rtdbMissingCycle.telemetry?.cycleCount}, rtdbZero=${rtdbZeroCycle.telemetry?.cycleCount}.`,
    });
  } catch (e) {
    results.push({ id: 'physical_jk_bms_cycle_count_0x02_decode', name: 'Cycle Count 0x02 Decode', passed: false, detail: String(e) });
  }

  // 56. Battery Cycle Display 4-State Resolver (Live vs Last Known vs Unavailable vs Comms Failure)
  try {
    const live = resolveBatteryCycleDisplay({
      isLiveTelemetry: true,
      liveCycleCount: 47,
      lastKnownCycleCount: 46,
      communicationFailure: false,
    });
    const liveZero = resolveBatteryCycleDisplay({
      isLiveTelemetry: true,
      liveCycleCount: 0,
      lastKnownCycleCount: null,
      communicationFailure: false,
    });
    const lastKnownOnDisconnect = resolveBatteryCycleDisplay({
      isLiveTelemetry: false,
      liveCycleCount: null,
      lastKnownCycleCount: 47,
      communicationFailure: false,
    });
    const unavailable = resolveBatteryCycleDisplay({
      isLiveTelemetry: true,
      liveCycleCount: null,
      lastKnownCycleCount: null,
      communicationFailure: false,
    });
    const commsFailNoHistory = resolveBatteryCycleDisplay({
      isLiveTelemetry: false,
      liveCycleCount: null,
      lastKnownCycleCount: null,
      communicationFailure: true,
    });
    const commsFailWithHistory = resolveBatteryCycleDisplay({
      isLiveTelemetry: false,
      liveCycleCount: null,
      lastKnownCycleCount: 47,
      communicationFailure: true,
    });

    const passed =
      live.statusKind === 'actual_live' &&
      live.valueText === '47' &&
      live.sourceCaption === 'Source: JK BMS' &&
      liveZero.statusKind === 'actual_live' &&
      liveZero.valueText === '0' &&
      lastKnownOnDisconnect.statusKind === 'last_known' &&
      lastKnownOnDisconnect.valueText === '47' &&
      unavailable.statusKind === 'unavailable' &&
      unavailable.valueText === 'Unavailable' &&
      commsFailNoHistory.statusKind === 'communication_failure' &&
      commsFailNoHistory.valueText === 'Unavailable' &&
      commsFailWithHistory.statusKind === 'communication_failure' &&
      commsFailWithHistory.valueText === '47';

    results.push({
      id: 'battery_cycle_display_four_states',
      name: 'Battery Life Cycles 4-State Status Resolution',
      passed,
      detail: passed
        ? 'Cleanly distinguishes Actual physical BMS reading (including 0), Last known reading, Unavailable reading, and Communication failure.'
        : `Unexpected states: live=${live.statusKind}/${live.valueText}, zero=${liveZero.statusKind}/${liveZero.valueText}, last=${lastKnownOnDisconnect.statusKind}/${lastKnownOnDisconnect.valueText}, unavail=${unavailable.statusKind}/${unavailable.valueText}, fail=${commsFailNoHistory.statusKind}/${commsFailNoHistory.valueText}.`,
    });
  } catch (e) {
    results.push({ id: 'battery_cycle_display_four_states', name: 'Cycle Display States', passed: false, detail: String(e) });
  }

  return results;
}

