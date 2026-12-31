import { User } from 'firebase/auth';
import {
  get as rtdbGet,
  onValue,
  ref as rtdbRef,
  serverTimestamp as rtdbServerTimestamp,
  set as rtdbSet,
  update as rtdbUpdate,
} from 'firebase/database';
import {
  collection,
  doc,
  getDoc,
  getDocs,
  limit,
  onSnapshot,
  orderBy,
  query,
  QueryDocumentSnapshot,
  serverTimestamp,
  setDoc,
  startAfter,
  updateDoc,
  where,
} from 'firebase/firestore';
import {
  AuditLogEntry,
  BatteryChemistry,
  BmsConfigParam,
  BmsDeviceInfo,
  BmsTelemetry,
  CommandExecutionRecord,
  HistoryPoint,
} from '../types/bms';
import { parseValidatedCycleCount } from '../protocols/jkBmsProtocol';
import {
  auth,
  db,
  FIREBASE_DATABASE_URL,
  getRtdbServerTimeOffsetMs,
  handleFirestoreError,
  handleRtdbError,
  isPermissionDeniedError,
  OperationType,
  rtdb,
} from './firebaseClient';
import {
  isFirestoreInQuotaCooldown,
  isFirestoreQuotaError,
  recordFirestoreError,
  recordFirestoreListenerEvent,
  recordFirestoreRead,
  recordFirestoreReadAvoided,
  recordFirestoreSuccess,
  recordFirestoreWrite,
  recordFirestoreWriteAvoided,
  recordOwnershipVerificationAttempt,
  recordRtdbOperation,
  registerFirestoreListener,
  registerRtdbListener,
  recordRtdbListenerCallback,
  unregisterFirestoreListener,
  unregisterRtdbListener,
} from './firestoreQuotaGuard';
import {
  computeConfigPayloadSignature,
  computeTelemetryDigest,
  estimateUtf8PayloadBytes,
  getOptimizationConfig,
  shouldSkipDuplicateConfigWrite,
  shouldSkipDuplicateTelemetryMirror,
} from './firebaseOptimization';

export function sanitizeFirestoreId(raw: string): string {
  const cleaned = raw.replace(/[^a-zA-Z0-9_-]/g, '_').slice(0, 128);
  return cleaned.length > 0 ? cleaned : 'default_jk_bms';
}

export function isDemoCloudRecord(sourceMode?: unknown, deviceId?: unknown): boolean {
  if (typeof sourceMode === 'string' && sourceMode.toLowerCase() === 'demo_sim') {
    return true;
  }
  if (typeof deviceId === 'string' && deviceId.trim().toUpperCase().startsWith('DEMO-')) {
    return true;
  }
  return false;
}

export const DEFAULT_PRIMARY_GATEWAY_ID = 'A4_C1_38_06_B8_4A';
export const DEFAULT_PRIMARY_BMS_NAME = '512261K43004816';

export function isPlaceholderGatewayId(deviceId?: unknown): boolean {
  if (typeof deviceId !== 'string') return true;
  const trimmed = deviceId.trim().toLowerCase();
  return (
    !trimmed ||
    trimmed === 'jk_bms_unit' ||
    trimmed === 'default_jk_bms' ||
    trimmed.startsWith('demo-')
  );
}

export function sanitizeInitialGatewayDeviceId(raw: string | null | undefined): string {
  const trimmed = (raw ?? '').trim();
  if (!trimmed || isPlaceholderGatewayId(trimmed) || isDemoCloudRecord('hardware_ble', trimmed)) {
    return DEFAULT_PRIMARY_GATEWAY_ID;
  }
  return sanitizeFirestoreId(trimmed);
}

export function resolveCloudDeviceId(
  _uid: string,
  rawDeviceId: string
): string {
  const base = (rawDeviceId || 'jk_bms_unit').trim();
  return sanitizeFirestoreId(base);
}

const deviceRegInFlight = new Map<string, Promise<string>>();

function requireVerifiedWebUid(expectedUid?: string): string {
  const currentUser = auth.currentUser;
  if (!currentUser) {
    throw new Error('Authentication required: sign in with Google before accessing cloud data.');
  }
  if (expectedUid && currentUser.uid !== expectedUid) {
    throw new Error('Authentication mismatch: active Firebase UID changed. Re-sign in and try again.');
  }
  if (!currentUser.emailVerified) {
    throw new Error(
      'Email verification required: verify your Google account email and refresh your session before cloud access.'
    );
  }
  return currentUser.uid;
}

export function isRecoverableCloudError(message: string | null | undefined): boolean {
  if (!message) return false;
  const lower = message.toLowerCase();
  return (
    lower.includes('permission_denied') ||
    lower.includes('permission denied') ||
    lower.includes('missing or insufficient permissions') ||
    lower.includes('ownership') ||
    lower.includes('owneruid') ||
    lower.includes('offline') ||
    lower.includes('rtdb') ||
    lower.includes('firestore') ||
    lower.includes('authentication') ||
    lower.includes('email is not verified') ||
    lower.includes('unverified') ||
    lower.includes('not registered in firestore') ||
    lower.includes('resource-exhausted') ||
    lower.includes('quota')
  );
}

export function shouldRetryListenerError(error: unknown): boolean {
  if (isPermissionDeniedError(error)) {
    return false;
  }
  const msg = (error instanceof Error ? error.message : String(error)).toLowerCase();
  if (msg.includes('not registered in firestore') || msg.includes('ownership mismatch')) {
    return false;
  }
  return true;
}

export function buildRtdbPermissionRemediationMessage(
  path: string,
  deviceId: string,
  uid: string | null | undefined
): string {
  const actor = uid || 'your signed-in UID';
  return `RTDB permission_denied at ${path} (${FIREBASE_DATABASE_URL}) for UID ${actor}. Firestore live sync stays active. Publish database.rules.json to Firebase Realtime Database Rules and verify devices/${deviceId}/ownerUid matches ${actor}.`;
}

const SESSION_CACHE_TTL_MS = 15 * 60_000;
const userProfileSyncedCache = new Map<string, { displayName: string; syncedAtMs: number }>();
const verifiedOwnershipCache = new Map<
  string,
  { result: DeviceOwnershipCheckResult; cachedAtMs: number }
>();
const discoveredDevicesCache = new Map<
  string,
  { devices: DiscoveredGatewayDevice[]; fetchedAtMs: number }
>();
const deviceMetaCache = new Map<string, { meta: RemoteDeviceMeta; fetchedAtMs: number }>();
const historyCache = new Map<
  string,
  {
    points: HistoryPoint[];
    lastDoc: QueryDocumentSnapshot | null;
    hasMore: boolean;
    fetchedAtMs: number;
  }
>();

export function clearSessionFirebaseCaches(onlyUid?: string): void {
  if (onlyUid) {
    userProfileSyncedCache.delete(onlyUid);
    discoveredDevicesCache.delete(onlyUid);
    for (const key of verifiedOwnershipCache.keys()) {
      if (key.startsWith(`${onlyUid}:`)) {
        verifiedOwnershipCache.delete(key);
      }
    }
    for (const key of historyCache.keys()) {
      if (key.startsWith(`${onlyUid}:`)) {
        historyCache.delete(key);
      }
    }
    return;
  }
  userProfileSyncedCache.clear();
  verifiedOwnershipCache.clear();
  discoveredDevicesCache.clear();
  deviceMetaCache.clear();
  historyCache.clear();
}

export function getCachedRemoteDeviceMeta(deviceId: string): RemoteDeviceMeta | null {
  const entry = deviceMetaCache.get(sanitizeFirestoreId(deviceId));
  return entry ? { ...entry.meta } : null;
}

interface SharedRtdbSubscriber {
  onData: (snapshot: import('firebase/database').DataSnapshot) => void;
  onDenied: (message: string) => void;
  onOtherError: (error: unknown) => void;
}

interface SharedRtdbEntry {
  path: string;
  subscribers: Set<SharedRtdbSubscriber>;
  lastSnapshot: import('firebase/database').DataSnapshot | null;
  lastDeniedMessage: string | null;
  teardownUnderlying: (() => void) | null;
}

const sharedRtdbStreams = new Map<string, SharedRtdbEntry>();

export function clearSharedRtdbListenersForTests(): void {
  for (const [path, entry] of sharedRtdbStreams.entries()) {
    entry.teardownUnderlying?.();
    entry.subscribers.clear();
    unregisterRtdbListener(path);
  }
  sharedRtdbStreams.clear();
}

function estimateRtdbPayloadBytes(value: unknown): number | undefined {
  return estimateUtf8PayloadBytes(value);
}

function attachResilientRtdbListener(params: {
  path: string;
  deviceId: string;
  onData: (snapshot: import('firebase/database').DataSnapshot) => void;
  onDenied: (message: string) => void;
  onOtherError: (error: unknown) => void;
}): () => void {
  const rtdbInstance = rtdb;
  if (!rtdbInstance) return () => undefined;

  const path = params.path;
  const sub: SharedRtdbSubscriber = {
    onData: params.onData,
    onDenied: params.onDenied,
    onOtherError: params.onOtherError,
  };

  let entry = sharedRtdbStreams.get(path);
  if (!entry) {
    entry = {
      path,
      subscribers: new Set([sub]),
      lastSnapshot: null,
      lastDeniedMessage: null,
      teardownUnderlying: null,
    };
    sharedRtdbStreams.set(path, entry);
    registerRtdbListener(path, path);

    let disposed = false;
    let retriedAfterTokenRefresh = false;
    let currentUnsub: (() => void) | null = null;

    const subscribeUnderlying = () => {
      if (disposed || !entry) return;
      currentUnsub?.();
      currentUnsub = onValue(
        rtdbRef(rtdbInstance, path),
        (snapshot) => {
          if (disposed || !entry) return;
          entry.lastSnapshot = snapshot;
          entry.lastDeniedMessage = null;
          recordRtdbListenerCallback(path, estimateRtdbPayloadBytes(snapshot.val()));
          for (const listener of Array.from(entry.subscribers)) {
            listener.onData(snapshot);
          }
        },
        (error) => {
          if (disposed || !entry) return;
          if (isPermissionDeniedError(error)) {
            if (!retriedAfterTokenRefresh && auth.currentUser) {
              retriedAfterTokenRefresh = true;
              void auth.currentUser
                .getIdToken(true)
                .then(() => {
                  if (!disposed) {
                    subscribeUnderlying();
                  }
                })
                .catch(() => {
                  if (disposed || !entry) return;
                  const msg = buildRtdbPermissionRemediationMessage(
                    path,
                    params.deviceId,
                    auth.currentUser?.uid
                  );
                  entry.lastDeniedMessage = msg;
                  console.warn(`[GIGAPOWERBMS RTDB] ${msg}`);
                  for (const listener of Array.from(entry.subscribers)) {
                    listener.onDenied(msg);
                  }
                });
              return;
            }
            const msg = buildRtdbPermissionRemediationMessage(
              path,
              params.deviceId,
              auth.currentUser?.uid
            );
            entry.lastDeniedMessage = msg;
            console.warn(`[GIGAPOWERBMS RTDB] ${msg}`);
            for (const listener of Array.from(entry.subscribers)) {
              listener.onDenied(msg);
            }
            return;
          }
          for (const listener of Array.from(entry.subscribers)) {
            listener.onOtherError(error);
          }
        }
      );
    };

    entry.teardownUnderlying = () => {
      disposed = true;
      currentUnsub?.();
      currentUnsub = null;
    };
    subscribeUnderlying();
  } else {
    entry.subscribers.add(sub);
    registerRtdbListener(path, path);
    if (entry.lastSnapshot) {
      queueMicrotask(() => {
        if (entry?.subscribers.has(sub) && entry.lastSnapshot) {
          sub.onData(entry.lastSnapshot);
        }
      });
    } else if (entry.lastDeniedMessage) {
      const msg = entry.lastDeniedMessage;
      queueMicrotask(() => {
        if (entry?.subscribers.has(sub)) {
          sub.onDenied(msg);
        }
      });
    }
  }

  return () => {
    const active = sharedRtdbStreams.get(path);
    if (!active) return;
    if (!active.subscribers.delete(sub)) return;
    unregisterRtdbListener(path);
    if (active.subscribers.size === 0) {
      active.teardownUnderlying?.();
      active.teardownUnderlying = null;
      sharedRtdbStreams.delete(path);
    }
  };
}

function reportListenerError(
  target: 'firestore' | 'rtdb',
  op: OperationType,
  path: string,
  error: unknown,
  onError?: (err: Error) => void
): void {
  if (target === 'firestore') {
    recordFirestoreError(error, `${op} ${path}`);
  }
  try {
    if (target === 'rtdb') {
      handleRtdbError(error, op, path);
    } else {
      handleFirestoreError(error, op, path);
    }
  } catch (wrapped) {
    const errObj = wrapped instanceof Error ? wrapped : new Error(String(wrapped));
    onError?.(errObj);
  }
}

export async function ensureUserProfile(user: User, forceRefresh = false): Promise<void> {
  requireVerifiedWebUid(user.uid);
  const displayName = (user.displayName?.trim() || user.email?.trim() || 'Operator').slice(0, 120);
  const cached = userProfileSyncedCache.get(user.uid);
  if (
    !forceRefresh &&
    cached &&
    cached.displayName === displayName &&
    Date.now() - cached.syncedAtMs < 12 * 3600_000
  ) {
    recordFirestoreReadAvoided('profile', 'session_cache');
    return;
  }
  if (isFirestoreInQuotaCooldown().inCooldown) {
    recordFirestoreReadAvoided('profile', 'quota_cooldown');
    return;
  }

  const path = `users/${user.uid}`;
  try {
    const ref = doc(db, 'users', user.uid);
    recordFirestoreRead('profile', path);
    const snap = await getDoc(ref);
    recordFirestoreSuccess();
    if (!snap.exists()) {
      await setDoc(ref, {
        uid: user.uid,
        displayName,
        email: (user.email || '').slice(0, 254),
        role: 'operator',
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
      });
    } else {
      const existingName = String(snap.data()?.displayName ?? '');
      if (existingName !== displayName) {
        await updateDoc(ref, {
          displayName,
          updatedAt: serverTimestamp(),
        });
      }
    }
    userProfileSyncedCache.set(user.uid, { displayName, syncedAtMs: Date.now() });
  } catch (error) {
    if (recordFirestoreError(error, path)) {
      // Non-fatal during daily Firestore quota exhaustion; RTDB & auth remain operational.
      return;
    }
    handleFirestoreError(error, OperationType.WRITE, path);
  }
}

export async function ensureDeviceRegistered(
  uid: string,
  deviceInfo: BmsDeviceInfo,
  telemetry: BmsTelemetry,
  chemistry: BatteryChemistry,
  explicitDeviceId?: string
): Promise<string> {
  requireVerifiedWebUid(uid);
  if (isDemoCloudRecord(telemetry.sourceMode, explicitDeviceId ?? deviceInfo.deviceId)) {
    throw new Error('Demo telemetry is blocked from cloud device registration.');
  }
  const deviceId = explicitDeviceId
    ? resolveCloudDeviceId(uid, explicitDeviceId)
    : resolveCloudDeviceId(uid, deviceInfo.deviceId);
  const flightKey = `${uid}:${deviceId}`;
  const existingFlight = deviceRegInFlight.get(flightKey);
  if (existingFlight) {
    return existingFlight;
  }

  const run = (async () => {
    const path = `devices/${deviceId}`;
    const safeCellCount = Math.round(Math.max(1, Math.min(32, Number(telemetry.cellCount) || 8)));
    const safeCapacityAh = Math.max(1, Math.min(5000, Number(telemetry.nominalCapacityAh) || 100));
    const safeDeviceName = (deviceInfo.deviceName || 'JK-BMS').trim().slice(0, 100) || 'JK-BMS';

    if (isFirestoreInQuotaCooldown().inCooldown) {
      recordFirestoreReadAvoided('metadata', 'quota_cooldown_ensure_device');
    } else {
      try {
        const ref = doc(db, 'devices', deviceId);
        recordFirestoreRead('metadata', path);
        const snap = await getDoc(ref);
        recordFirestoreSuccess();

        if (!snap.exists()) {
          await setDoc(ref, {
            deviceId,
            ownerUid: uid,
            deviceName: safeDeviceName,
            hardwareVersion: (deviceInfo.hardwareVersion || 'JK02').slice(0, 64),
            softwareVersion: (deviceInfo.softwareVersion || 'BLE').slice(0, 64),
            chemistry,
            cellCount: safeCellCount,
            nominalCapacityAh: safeCapacityAh,
            uart1Protocol: (deviceInfo.uart1Protocol || '001 - JK BMS RS485 Modbus V1.0').slice(0, 120),
            sourceMode: telemetry.sourceMode,
            createdAt: serverTimestamp(),
            updatedAt: serverTimestamp(),
          });
        } else {
          await updateDoc(ref, {
            deviceName: safeDeviceName,
            hardwareVersion: (deviceInfo.hardwareVersion || 'JK02').slice(0, 64),
            softwareVersion: (deviceInfo.softwareVersion || 'BLE').slice(0, 64),
            chemistry,
            cellCount: safeCellCount,
            nominalCapacityAh: safeCapacityAh,
            uart1Protocol: (deviceInfo.uart1Protocol || '001 - JK BMS RS485 Modbus V1.0').slice(0, 120),
            sourceMode: telemetry.sourceMode,
            updatedAt: serverTimestamp(),
          });
        }
        deviceMetaCache.set(deviceId, {
          meta: {
            deviceId,
            deviceName: safeDeviceName,
            hardwareVersion: (deviceInfo.hardwareVersion || 'JK02').slice(0, 64),
            softwareVersion: (deviceInfo.softwareVersion || 'BLE').slice(0, 64),
            uart1Protocol: (deviceInfo.uart1Protocol || '001 - JK BMS RS485 Modbus V1.0').slice(0, 120),
            nominalCapacityAh: safeCapacityAh,
            cellCount: safeCellCount,
            chemistry,
          },
          fetchedAtMs: Date.now(),
        });
      } catch (error) {
        if (recordFirestoreError(error, path)) {
          if (!rtdb) {
            deviceRegInFlight.delete(flightKey);
            handleFirestoreError(error, OperationType.WRITE, path);
          }
        } else {
          deviceRegInFlight.delete(flightKey);
          handleFirestoreError(error, OperationType.WRITE, path);
        }
      }
    }

    if (rtdb) {
      try {
        await rtdbSet(rtdbRef(rtdb, `devices/${deviceId}/ownerUid`), uid);
        recordRtdbOperation('write', estimateUtf8PayloadBytes(uid));
        const metaPayload = {
          deviceId,
          ownerUid: uid,
          deviceName: safeDeviceName,
          chemistry,
          cellCount: safeCellCount,
          nominalCapacityAh: safeCapacityAh,
          updatedAt: rtdbServerTimestamp(),
        };
        await rtdbSet(rtdbRef(rtdb, `devices/${deviceId}/meta`), metaPayload);
        recordRtdbOperation('write', estimateRtdbPayloadBytes({ ...metaPayload, updatedAt: 0 }));
      } catch (error) {
        deviceRegInFlight.delete(flightKey);
        handleRtdbError(error, OperationType.WRITE, `devices/${deviceId}/meta`);
      }
    }

    deviceRegInFlight.delete(flightKey);
    return deviceId;
  })();

  deviceRegInFlight.set(flightKey, run);
  return run;
}

export async function syncGatewayStatus(
  uid: string,
  rawDeviceId: string,
  telemetry: BmsTelemetry,
  samplingHz: number,
  deviceInfo: BmsDeviceInfo
): Promise<void> {
  requireVerifiedWebUid(uid);
  if (isDemoCloudRecord(telemetry.sourceMode, rawDeviceId)) {
    throw new Error('Demo status cannot be synchronized.');
  }
  const deviceId = resolveCloudDeviceId(uid, rawDeviceId);
  const statusPath = `devices/${deviceId}/status/gateway`;
  const connPath = `devices/${deviceId}/connection/ble`;
  const bleState = 'connected_verified';

  const writes: Promise<unknown>[] = [];
  if (!isFirestoreInQuotaCooldown().inCooldown) {
    writes.push(
      Promise.all([
        setDoc(doc(db, 'devices', deviceId, 'status', 'gateway'), {
          deviceId,
          ownerUid: uid,
          bleState,
          gatewayOnline: true,
          samplingHz,
          updatedAt: serverTimestamp(),
        }),
        setDoc(doc(db, 'devices', deviceId, 'connection', 'ble'), {
          deviceId,
          ownerUid: uid,
          protocolVariant: deviceInfo.protocolVariant.slice(0, 48),
          uptimeFormatted: deviceInfo.uptimeFormatted.slice(0, 48),
          updatedAt: serverTimestamp(),
        }),
      ]).catch((error) => {
        if (recordFirestoreError(error, `${statusPath} | ${connPath}`) && rtdb) {
          return;
        }
        handleFirestoreError(error, OperationType.WRITE, `${statusPath} | ${connPath}`);
      })
    );
  }
  if (rtdb) {
    const rtdbStatusPayload = {
      deviceId,
      ownerUid: uid,
      bleState,
      gatewayOnline: true,
      samplingHz,
      updatedAt: rtdbServerTimestamp(),
    };
    const estStatusBytes = estimateRtdbPayloadBytes({ ...rtdbStatusPayload, updatedAt: 0 });
    writes.push(
      rtdbSet(rtdbRef(rtdb, statusPath), rtdbStatusPayload)
        .then(() => {
          recordRtdbOperation('write', estStatusBytes);
        })
        .catch((error) => {
          handleRtdbError(error, OperationType.WRITE, statusPath);
        })
    );
  }

  await Promise.all(writes);
}

export const FIRESTORE_TELEMETRY_INTERVAL_MS = 15_000;

interface FsTelemetryThrottleState {
  lastAttemptWallMs: number;
  alarmSignature: string;
  chargeMosfetOn: boolean;
  dischargeMosfetOn: boolean;
  balancerEnabled: boolean;
  isBalancingActive: boolean;
  heatingActive: boolean;
  chargerPlugged: boolean | null;
  socPercent: number;
  telemetryDigest: string;
}

const fsTelemetryThrottleMap = new Map<string, FsTelemetryThrottleState>();

function buildAlarmSignature(telemetry: BmsTelemetry): string {
  const activeFlags = Object.entries(telemetry.alarms)
    .filter(([key, val]) => key !== 'activeMessages' && val === true)
    .map(([key]) => key)
    .sort()
    .join(',');
  const alarmCount = Object.values(telemetry.alarms).filter((v) => v === true).length;
  return `${alarmCount}:${activeFlags}`;
}

function shouldDispatchWebFirestoreTelemetry(
  uid: string,
  deviceId: string,
  telemetry: BmsTelemetry,
  forceFirestore: boolean
): { dispatch: boolean; skipReason?: 'mirror_interval_throttle' | 'duplicate_telemetry_digest' } {
  if (!rtdb || forceFirestore) {
    return { dispatch: true };
  }
  const key = `${uid}:${deviceId}`;
  const nowMs = Date.now();
  const telemetryDigest = computeTelemetryDigest({
    socPercent: telemetry.socPercent,
    voltage: telemetry.packVoltageV,
    current: telemetry.packCurrentA,
    power: telemetry.packPowerW,
    mosTemp: telemetry.mosfetTempC,
    b1Temp: telemetry.batteryTemp1C,
    b2Temp: telemetry.batteryTemp2C ?? undefined,
    charging: telemetry.packCurrentA > 0.1,
    discharging: telemetry.packCurrentA < -0.1,
  });
  const nextState: FsTelemetryThrottleState = {
    lastAttemptWallMs: nowMs,
    alarmSignature: buildAlarmSignature(telemetry),
    chargeMosfetOn: telemetry.chargeMosfetOn,
    dischargeMosfetOn: telemetry.dischargeMosfetOn,
    balancerEnabled: telemetry.balancerEnabled,
    isBalancingActive: telemetry.isBalancingActive,
    heatingActive: Boolean(telemetry.heatingActive),
    chargerPlugged: telemetry.chargerPlugged ?? null,
    socPercent: Math.max(0, Math.min(100, Number(telemetry.socPercent) || 0)),
    telemetryDigest,
  };

  const prev = fsTelemetryThrottleMap.get(key);
  if (!prev) {
    fsTelemetryThrottleMap.set(key, nextState);
    return { dispatch: true };
  }

  const significantChange =
    prev.alarmSignature !== nextState.alarmSignature ||
    prev.chargeMosfetOn !== nextState.chargeMosfetOn ||
    prev.dischargeMosfetOn !== nextState.dischargeMosfetOn ||
    prev.balancerEnabled !== nextState.balancerEnabled ||
    prev.isBalancingActive !== nextState.isBalancingActive ||
    prev.heatingActive !== nextState.heatingActive ||
    prev.chargerPlugged !== nextState.chargerPlugged ||
    Math.abs(nextState.socPercent - prev.socPercent) >= 5 ||
    (nextState.socPercent <= 10 && prev.socPercent > 10);

  const opt = getOptimizationConfig();
  const effectiveIntervalMs = Math.max(
    FIRESTORE_TELEMETRY_INTERVAL_MS,
    opt.firestoreMirrorIntervalMs || FIRESTORE_TELEMETRY_INTERVAL_MS
  );
  const intervalElapsed = nowMs - prev.lastAttemptWallMs >= effectiveIntervalMs;
  if (significantChange) {
    fsTelemetryThrottleMap.set(key, nextState);
    return { dispatch: true };
  }
  if (!intervalElapsed) {
    return { dispatch: false, skipReason: 'mirror_interval_throttle' };
  }
  if (shouldSkipDuplicateTelemetryMirror(prev.telemetryDigest, telemetryDigest, opt.dedupeTelemetryWrites)) {
    return { dispatch: false, skipReason: 'duplicate_telemetry_digest' };
  }
  fsTelemetryThrottleMap.set(key, nextState);
  return { dispatch: true };
}

/**
 * Unthrottled real-time RTDB push + throttled (15s) Firestore telemetry persistence.
 * Significant alarm or switch/state changes bypass the Firestore cooldown immediately.
 */
export async function pushTelemetrySnapshot(
  uid: string,
  rawDeviceId: string,
  telemetry: BmsTelemetry,
  forceFirestore = false
): Promise<{
  uploadMs: number;
  ackMs: number;
  rtdbUploadMs: number | null;
  firestoreUploadMs: number | null;
}> {
  requireVerifiedWebUid(uid);
  if (isDemoCloudRecord(telemetry.sourceMode, rawDeviceId)) {
    throw new Error('Demo telemetry cannot be synchronized to Firebase.');
  }
  const deviceId = resolveCloudDeviceId(uid, rawDeviceId);
  const latestPath = `devices/${deviceId}/telemetry/latest`;

  const tStart = performance.now();
  const alarmCount = Object.values(telemetry.alarms).filter((v) => v === true).length;
  const rawCells = telemetry.cells.slice(0, 32).map((c) => c.voltageV);
  const cellVoltagesV = rawCells.length > 0 ? rawCells : [telemetry.packVoltageV];

  const basePayload: Record<string, unknown> = {
    deviceId,
    ownerUid: uid,
    sourceMode: telemetry.sourceMode,
    socPercent: Math.max(0, Math.min(100, Number(telemetry.socPercent) || 0)),
    packVoltageV: Math.max(0, Math.min(200, Number(telemetry.packVoltageV) || 0)),
    packCurrentA: Math.max(-1000, Math.min(1000, Number(telemetry.packCurrentA) || 0)),
    packPowerW: Math.max(-100000, Math.min(100000, Number(telemetry.packPowerW) || 0)),
    remainingCapacityAh: telemetry.remainingCapacityAh,
    mosfetTempC: telemetry.mosfetTempC,
    batteryTemp1C: telemetry.batteryTemp1C,
    cellAvgV: telemetry.cellAvgV,
    cellMaxV: telemetry.cellMaxV,
    cellMinV: telemetry.cellMinV,
    cellDiffMv: telemetry.cellDiffMv,
    balancingCurrentA: telemetry.balancingCurrentA,
    chargeMosfetOn: telemetry.chargeMosfetOn,
    dischargeMosfetOn: telemetry.dischargeMosfetOn,
    balancerEnabled: telemetry.balancerEnabled,
    isBalancingActive: telemetry.isBalancingActive,
    cellVoltagesV,
    alarmCount,
  };
  if (
    typeof telemetry.sohPercent === 'number' &&
    Number.isFinite(telemetry.sohPercent) &&
    telemetry.sohPercent > 0 &&
    telemetry.sohPercent <= 100
  ) {
    basePayload.sohPercent = telemetry.sohPercent;
  }
  if (
    typeof telemetry.nominalCapacityAh === 'number' &&
    Number.isFinite(telemetry.nominalCapacityAh) &&
    telemetry.nominalCapacityAh >= 0 &&
    telemetry.nominalCapacityAh <= 5000
  ) {
    basePayload.nominalCapacityAh = telemetry.nominalCapacityAh;
  }
  const validCycleCount = parseValidatedCycleCount(telemetry.cycleCount);
  if (validCycleCount !== null) {
    basePayload.cycleCount = validCycleCount;
  }
  if (
    typeof telemetry.batteryTemp2C === 'number' &&
    Number.isFinite(telemetry.batteryTemp2C)
  ) {
    basePayload.batteryTemp2C = telemetry.batteryTemp2C;
  }

  let fsDoneMs: number | null = null;
  let rtdbDoneMs: number | null = null;

  const parallelWrites: Promise<unknown>[] = [];

  if (rtdb) {
    const rtdbPayload = {
      ...basePayload,
      updatedAt: rtdbServerTimestamp(),
    };
    const estBytes = estimateUtf8PayloadBytes({ ...basePayload, updatedAt: 0 });
    parallelWrites.push(
      rtdbSet(rtdbRef(rtdb, latestPath), rtdbPayload)
        .then(() => {
          rtdbDoneMs = performance.now();
          recordRtdbOperation('write', estBytes);
        })
        .catch((error) => {
          handleRtdbError(error, OperationType.WRITE, latestPath);
        })
    );
  }

  const opt = getOptimizationConfig();
  const canMirrorFirestore = opt.firestoreSyncEnabled || forceFirestore;
  if (!canMirrorFirestore) {
    recordFirestoreWriteAvoided('metadata', 'firestore_mirror_disabled');
  } else if (!isFirestoreInQuotaCooldown().inCooldown) {
    const decision = shouldDispatchWebFirestoreTelemetry(uid, deviceId, telemetry, forceFirestore);
    if (decision.dispatch) {
      parallelWrites.push(
        setDoc(doc(db, 'devices', deviceId, 'telemetry', 'latest'), {
          ...basePayload,
          updatedAt: serverTimestamp(),
        })
          .then(() => {
            fsDoneMs = performance.now();
            recordFirestoreWrite('metadata', latestPath, 1);
          })
          .catch((error) => {
            fsTelemetryThrottleMap.delete(`${uid}:${deviceId}`);
            if (recordFirestoreError(error, latestPath) && rtdb) {
              return;
            }
            handleFirestoreError(error, OperationType.WRITE, latestPath);
          })
      );
    } else {
      recordFirestoreWriteAvoided('metadata', decision.skipReason ?? 'mirror_interval_throttle');
    }
  }

  await Promise.all(parallelWrites);
  const tDone = performance.now();
  const firestoreUploadMs =
    fsDoneMs !== null ? Math.round((fsDoneMs - tStart) * 10) / 10 : null;
  const rtdbUploadMs =
    rtdbDoneMs !== null ? Math.round((rtdbDoneMs - tStart) * 10) / 10 : null;
  return {
    uploadMs: rtdbUploadMs ?? firestoreUploadMs ?? Math.round((tDone - tStart) * 10) / 10,
    ackMs: Math.round((tDone - tStart) * 10) / 10,
    rtdbUploadMs,
    firestoreUploadMs,
  };
}

const lastSyncedConfigSignatureMap = new Map<string, string>();

export async function syncConfigurationToCloud(
  uid: string,
  rawDeviceId: string,
  chemistry: BatteryChemistry,
  cellCount: number,
  nominalCapacityAh: number,
  params: BmsConfigParam[]
): Promise<void> {
  requireVerifiedWebUid(uid);
  const deviceId = resolveCloudDeviceId(uid, rawDeviceId);
  const path = `devices/${deviceId}/configuration/active`;
  const paramMap: Record<string, string | number | boolean> = {};
  for (const p of params.slice(0, 90)) {
    if (p.currentValue !== null) {
      paramMap[p.id] = p.currentValue;
    }
  }
  const safeCellCount = Math.round(Math.max(1, Math.min(32, Number(cellCount) || 8)));
  const safeCapacityAh = Math.max(1, Math.min(5000, Number(nominalCapacityAh) || 100));
  const signaturePayload = {
    deviceId,
    ownerUid: uid,
    chemistry,
    cellCount: safeCellCount,
    nominalCapacityAh: safeCapacityAh,
    parameters: paramMap,
  };
  const nextSignature = computeConfigPayloadSignature(signaturePayload);
  const opt = getOptimizationConfig();
  const dedupeKey = `${uid}:${deviceId}`;
  if (
    shouldSkipDuplicateConfigWrite(
      lastSyncedConfigSignatureMap.get(dedupeKey),
      nextSignature,
      opt.dedupeConfigWrites
    )
  ) {
    recordFirestoreWriteAvoided('configuration', 'duplicate_config_payload');
    return;
  }

  const fsPayload = {
    ...signaturePayload,
    updatedAt: serverTimestamp(),
  };

  const writes: Promise<unknown>[] = [];
  if (!opt.firestoreSyncEnabled) {
    recordFirestoreWriteAvoided('configuration', 'firestore_mirror_disabled');
  } else if (!isFirestoreInQuotaCooldown().inCooldown) {
    writes.push(
      setDoc(doc(db, 'devices', deviceId, 'configuration', 'active'), fsPayload)
        .then(() => {
          recordFirestoreWrite('configuration', path, 1);
        })
        .catch((error) => {
          if (recordFirestoreError(error, path) && rtdb) {
            return;
          }
          handleFirestoreError(error, OperationType.WRITE, path);
        })
    );
  }
  if (rtdb) {
    const estBytes = estimateUtf8PayloadBytes({ ...signaturePayload, updatedAt: 0 });
    writes.push(
      rtdbSet(rtdbRef(rtdb, path), {
        ...fsPayload,
        updatedAt: rtdbServerTimestamp(),
      })
        .then(() => {
          recordRtdbOperation('write', estBytes);
        })
        .catch((error) => {
          handleRtdbError(error, OperationType.WRITE, path);
        })
    );
  }
  await Promise.all(writes);
  lastSyncedConfigSignatureMap.set(dedupeKey, nextSignature);
}

export function resolveClientCommandOutcome(params: {
  sourceMode: 'hardware_ble' | string;
  localBleStatus: CommandExecutionRecord['status'];
  hasTrustedGatewayClaim?: boolean;
  readbackMatched?: boolean;
}): { status: CommandExecutionRecord['status']; hardwareVerified: boolean; note?: string } {
  if (params.sourceMode !== 'hardware_ble') {
    return {
      status: 'rejected',
      hardwareVerified: false,
      note: 'Simulated or non-hardware sources are blocked.',
    };
  }

  // Only a trusted backend-issued gateway == true claim with matched physical read-back can certify verified_readback.
  if (
    params.hasTrustedGatewayClaim === true &&
    params.localBleStatus === 'verified_readback' &&
    params.readbackMatched === true
  ) {
    return {
      status: 'verified_readback',
      hardwareVerified: true,
    };
  }

  if (params.localBleStatus === 'verified_readback') {
    if (params.readbackMatched === false) {
      return {
        status: 'rejected',
        hardwareVerified: false,
        note: 'BMS read-back value differed from requested value.',
      };
    }
    return {
      status: 'acknowledged',
      hardwareVerified: false,
      note: 'Local BLE read-back received; awaiting trusted gateway (gateway == true claim) for verified_readback attestation.',
    };
  }

  return {
    status: params.localBleStatus,
    hardwareVerified: false,
  };
}

export function buildRtdbCommandTransitionPlan(
  finalStatus: CommandExecutionRecord['status'],
  hasTrustedGatewayClaim = false
): CommandExecutionRecord['status'][] {
  // Always start every RTDB command as pending_gateway (never direct verified_readback).
  if (finalStatus === 'pending_validation' || finalStatus === 'pending_gateway') {
    return ['pending_gateway'];
  }
  if (finalStatus === 'sent_to_bms') {
    return ['pending_gateway', 'sent_to_bms'];
  }
  if (finalStatus === 'acknowledged') {
    return ['pending_gateway', 'sent_to_bms', 'acknowledged'];
  }
  if (finalStatus === 'verified_readback') {
    return hasTrustedGatewayClaim
      ? ['pending_gateway', 'sent_to_bms', 'acknowledged', 'verified_readback']
      : ['pending_gateway', 'sent_to_bms', 'acknowledged'];
  }
  // Failure terminal states can transition directly from pending_gateway.
  return ['pending_gateway', finalStatus];
}

export async function recordCloudCommandAndAudit(
  uid: string,
  rawDeviceId: string,
  cmd: CommandExecutionRecord,
  audit: AuditLogEntry
): Promise<void> {
  requireVerifiedWebUid(uid);
  if (isDemoCloudRecord(audit.sourceMode, rawDeviceId)) {
    throw new Error('Demo commands cannot be recorded.');
  }
  const deviceId = resolveCloudDeviceId(uid, rawDeviceId);
  const cmdId = sanitizeFirestoreId(cmd.commandId);
  const auditId = sanitizeFirestoreId(audit.id);
  // Web browser clients never hold the trusted backend-issued gateway == true claim.
  const safeCloudStatus: CommandExecutionRecord['status'] =
    cmd.status === 'verified_readback' ? 'acknowledged' : cmd.status;
  const safeHardwareVerified = false;
  const safeNote =
    cmd.status === 'verified_readback'
      ? (cmd.errorMessage || 'Awaiting trusted gateway (gateway == true claim) attestation.').slice(0, 240)
      : cmd.errorMessage?.slice(0, 240);

  const cmdPath = `devices/${deviceId}/commands/${cmdId}`;
  const auditPath = `devices/${deviceId}/auditLogs/${auditId}`;

  if (!isFirestoreInQuotaCooldown().inCooldown) {
    try {
      await setDoc(doc(db, 'devices', deviceId, 'commands', cmdId), {
        commandId: cmdId,
        deviceId,
        ownerUid: uid,
        createdByUid: uid,
        paramId: (cmd.paramId || 'unknown').slice(0, 80),
        targetName: (cmd.targetName || 'Parameter').slice(0, 120),
        previousValue: cmd.previousValue.slice(0, 120),
        requestedValue: (cmd.requestedValue || '—').slice(0, 120),
        verifiedValue: '',
        status: 'pending_gateway',
        expiresAtMs: Math.round(Date.now() + 120_000),
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
      });

      if (safeCloudStatus !== 'pending_gateway' && safeCloudStatus !== 'pending_validation') {
        await updateDoc(doc(db, 'devices', deviceId, 'commands', cmdId), {
          status: safeCloudStatus,
          verifiedValue: '',
          ...(safeNote ? { errorMessage: safeNote } : {}),
          updatedAt: serverTimestamp(),
        });
      }
    } catch (error) {
      if (!recordFirestoreError(error, cmdPath) || !rtdb) {
        handleFirestoreError(error, OperationType.WRITE, cmdPath);
      }
    }
  }

  const parallelSecondary: Promise<unknown>[] = [];
  if (!isFirestoreInQuotaCooldown().inCooldown) {
    parallelSecondary.push(
      setDoc(doc(db, 'devices', deviceId, 'commandResults', cmdId), {
        commandId: cmdId,
        deviceId,
        ownerUid: uid,
        status: safeCloudStatus,
        verifiedValue: '',
        latencyMs: cmd.latencyMs ?? 0,
        createdAt: serverTimestamp(),
      }).catch((error) => {
        if (recordFirestoreError(error, `devices/${deviceId}/commandResults/${cmdId}`) && rtdb) {
          return;
        }
        handleFirestoreError(error, OperationType.WRITE, `devices/${deviceId}/commandResults/${cmdId}`);
      }),
      setDoc(doc(db, 'devices', deviceId, 'auditLogs', auditId), {
        id: auditId,
        deviceId,
        ownerUid: uid,
        actorUid: uid,
        actionType: audit.actionType,
        summary: audit.summary.slice(0, 200),
        beforeValue: audit.beforeValue.slice(0, 120),
        afterValue: audit.afterValue.slice(0, 120),
        hardwareVerified: safeHardwareVerified,
        sourceMode: audit.sourceMode,
        createdAt: serverTimestamp(),
      }).catch((error) => {
        if (recordFirestoreError(error, auditPath) && rtdb) {
          return;
        }
        handleFirestoreError(error, OperationType.WRITE, auditPath);
      })
    );
  }

  if (rtdb) {
    parallelSecondary.push(
      (async () => {
        try {
          const cmdNode = rtdbRef(rtdb, cmdPath);
          const steps = buildRtdbCommandTransitionPlan(safeCloudStatus, false);
          const initialCmdPayload = {
            commandId: cmdId,
            deviceId,
            ownerUid: uid,
            paramId: (cmd.paramId || 'unknown').slice(0, 80),
            requestedValue: (cmd.requestedValue || '—').slice(0, 120),
            verifiedValue: '',
            status: steps[0],
            updatedAt: rtdbServerTimestamp(),
          };
          await rtdbSet(cmdNode, initialCmdPayload);
          recordRtdbOperation('write', estimateRtdbPayloadBytes({ ...initialCmdPayload, updatedAt: 0 }));
          for (let i = 1; i < steps.length; i += 1) {
            const isLast = i === steps.length - 1;
            const updatePayload: Record<string, unknown> = {
              status: steps[i],
              verifiedValue: '',
              updatedAt: rtdbServerTimestamp(),
            };
            if (isLast && safeNote) {
              updatePayload.errorMessage = safeNote;
            }
            await rtdbUpdate(cmdNode, updatePayload);
            recordRtdbOperation('write', estimateRtdbPayloadBytes({ ...updatePayload, updatedAt: 0 }));
          }
        } catch (error) {
          handleRtdbError(error, OperationType.WRITE, cmdPath);
        }
      })(),
      (() => {
        const auditPayload = {
          id: auditId,
          deviceId,
          ownerUid: uid,
          actorUid: uid,
          actionType: audit.actionType,
          summary: audit.summary.slice(0, 200),
          beforeValue: audit.beforeValue.slice(0, 120),
          afterValue: audit.afterValue.slice(0, 120),
          hardwareVerified: safeHardwareVerified,
          sourceMode: audit.sourceMode,
          createdAt: rtdbServerTimestamp(),
        };
        const estAuditBytes = estimateRtdbPayloadBytes({ ...auditPayload, createdAt: 0 });
        return rtdbSet(rtdbRef(rtdb, auditPath), auditPayload)
          .then(() => {
            recordRtdbOperation('write', estAuditBytes);
          })
          .catch((error) => {
            handleRtdbError(error, OperationType.WRITE, auditPath);
          });
      })()
    );
  }

  await Promise.all(parallelSecondary);
}

export async function recordCloudAuditLog(
  uid: string,
  rawDeviceId: string,
  audit: AuditLogEntry
): Promise<void> {
  requireVerifiedWebUid(uid);
  if (isDemoCloudRecord(audit.sourceMode, rawDeviceId)) {
    throw new Error('Demo audit logs cannot be recorded.');
  }
  const deviceId = resolveCloudDeviceId(uid, rawDeviceId);
  const auditId = sanitizeFirestoreId(audit.id);
  const path = `devices/${deviceId}/auditLogs/${auditId}`;
  // Browser client cannot self-attest hardwareVerified=true without backend-issued gateway == true claim.
  const safeHardwareVerified = false;
  const writes: Promise<unknown>[] = [];
  if (!isFirestoreInQuotaCooldown().inCooldown) {
    writes.push(
      setDoc(doc(db, 'devices', deviceId, 'auditLogs', auditId), {
        id: auditId,
        deviceId,
        ownerUid: uid,
        actorUid: uid,
        actionType: audit.actionType,
        summary: (audit.summary || 'Control Action').slice(0, 200),
        beforeValue: (audit.beforeValue || '').slice(0, 120),
        afterValue: (audit.afterValue || '').slice(0, 120),
        hardwareVerified: safeHardwareVerified,
        sourceMode: audit.sourceMode,
        createdAt: serverTimestamp(),
      }).catch((error) => {
        if (recordFirestoreError(error, path) && rtdb) {
          return;
        }
        handleFirestoreError(error, OperationType.WRITE, path);
      })
    );
  }

  if (rtdb) {
    const rtdbAuditPayload = {
      id: auditId,
      deviceId,
      ownerUid: uid,
      actorUid: uid,
      actionType: audit.actionType,
      summary: (audit.summary || 'Control Action').slice(0, 200),
      beforeValue: (audit.beforeValue || '').slice(0, 120),
      afterValue: (audit.afterValue || '').slice(0, 120),
      hardwareVerified: safeHardwareVerified,
      sourceMode: audit.sourceMode,
      createdAt: rtdbServerTimestamp(),
    };
    const estBytes = estimateRtdbPayloadBytes({ ...rtdbAuditPayload, createdAt: 0 });
    writes.push(
      rtdbSet(rtdbRef(rtdb, path), rtdbAuditPayload)
        .then(() => {
          recordRtdbOperation('write', estBytes);
        })
        .catch((error) => {
          handleRtdbError(error, OperationType.WRITE, path);
        })
    );
  }

  await Promise.all(writes);
}

export function subscribeToRtdbDeviceCommands(
  uid: string,
  rawDeviceId: string,
  onCommands: (items: CommandExecutionRecord[]) => void,
  onError?: (err: Error) => void
): () => void {
  try {
    requireVerifiedWebUid(uid);
  } catch (err) {
    onError?.(err instanceof Error ? err : new Error(String(err)));
    return () => undefined;
  }
  const deviceId = resolveCloudDeviceId(uid, rawDeviceId);
  if (!deviceId || isDemoCloudRecord(undefined, deviceId)) {
    return () => undefined;
  }
  if (!rtdb) {
    return subscribeToDeviceCommands(uid, rawDeviceId, onCommands, onError);
  }
  const path = `devices/${deviceId}/commands`;
  return attachResilientRtdbListener({
    path,
    deviceId,
    onData: (snapshot) => {
      const rawVal = snapshot.val() as Record<string, Record<string, unknown>> | null;
      if (!rawVal || typeof rawVal !== 'object') {
        onCommands([]);
        return;
      }
      const items: Array<{ item: CommandExecutionRecord; sortMs: number }> = [];
      for (const [key, data] of Object.entries(rawVal)) {
        if (!data || typeof data !== 'object') continue;
        const ownerUid = typeof data.ownerUid === 'string' ? data.ownerUid : '';
        if (ownerUid && ownerUid !== uid) continue;
        const updatedMs = parseCloudTimestampMs(data.updatedAt) ?? 0;
        const createdMs = parseCloudTimestampMs(data.createdAt) ?? updatedMs;
        const sortMs = Math.max(updatedMs, createdMs);
        items.push({
          sortMs,
          item: {
            commandId: String(data.commandId || key),
            deviceId: String(data.deviceId || deviceId),
            sourceMode: 'hardware_ble',
            targetName: String(data.targetName || data.paramId || 'Command'),
            paramId: String(data.paramId || ''),
            previousValue: String(data.previousValue || ''),
            requestedValue: String(data.requestedValue || ''),
            verifiedValue: data.verifiedValue ? String(data.verifiedValue) : null,
            status: (data.status || 'pending_gateway') as CommandExecutionRecord['status'],
            createdAtIso: createdMs > 0 ? new Date(createdMs).toISOString() : new Date().toISOString(),
            completedAtIso: updatedMs > 0 ? new Date(updatedMs).toISOString() : null,
            latencyMs: null,
            errorMessage: data.errorMessage ? String(data.errorMessage) : undefined,
          },
        });
      }
      items.sort((a, b) => b.sortMs - a.sortMs);
      onCommands(items.slice(0, 25).map((entry) => entry.item));
    },
    onDenied: (msg) => {
      onError?.(new Error(msg));
    },
    onOtherError: (error) => {
      reportListenerError('rtdb', OperationType.LIST, path, error, onError);
    },
  });
}

export function subscribeToDeviceCommands(
  uid: string,
  rawDeviceId: string,
  onCommands: (items: CommandExecutionRecord[]) => void,
  onError?: (err: Error) => void
): () => void {
  try {
    requireVerifiedWebUid(uid);
  } catch (err) {
    onError?.(err instanceof Error ? err : new Error(String(err)));
    return () => undefined;
  }
  if (isFirestoreInQuotaCooldown().inCooldown) {
    recordFirestoreReadAvoided('commands', 'quota_cooldown_commands_listener');
    return () => undefined;
  }
  const deviceId = resolveCloudDeviceId(uid, rawDeviceId);
  const path = `devices/${deviceId}/commands`;
  const listenerKey = `fs_commands:${uid}:${deviceId}`;
  registerFirestoreListener(listenerKey, path);
  const q = query(
    collection(db, 'devices', deviceId, 'commands'),
    where('ownerUid', '==', uid),
    limit(25)
  );
  let disposed = false;
  const unsub = onSnapshot(
    q,
    (snapshot) => {
      if (disposed) return;
      recordFirestoreListenerEvent(listenerKey);
      recordFirestoreRead('commands', path, Math.max(1, snapshot.docChanges().length));
      recordFirestoreSuccess();
      const items: CommandExecutionRecord[] = snapshot.docs.map((d) => {
        const data = d.data();
        return {
          commandId: String(data.commandId || d.id),
          deviceId: String(data.deviceId || deviceId),
          sourceMode: 'hardware_ble',
          targetName: String(data.targetName || ''),
          paramId: String(data.paramId || ''),
          previousValue: String(data.previousValue || ''),
          requestedValue: String(data.requestedValue || ''),
          verifiedValue: data.verifiedValue ? String(data.verifiedValue) : null,
          status: (data.status || 'pending_gateway') as CommandExecutionRecord['status'],
          createdAtIso: data.createdAt?.toDate ? data.createdAt.toDate().toISOString() : new Date().toISOString(),
          completedAtIso: data.updatedAt?.toDate ? data.updatedAt.toDate().toISOString() : null,
          latencyMs: null,
          errorMessage: data.errorMessage ? String(data.errorMessage) : undefined,
        };
      });
      onCommands(items);
    },
    (error) => {
      if (disposed) return;
      reportListenerError('firestore', OperationType.LIST, path, error, onError);
    }
  );
  return () => {
    disposed = true;
    unsub();
    unregisterFirestoreListener(listenerKey);
  };
}

export interface RemoteTelemetrySnapshot {
  telemetry: BmsTelemetry;
  updatedAtIso: string;
  updatedAtMs: number;
  deliverySource: 'rtdb_onValue' | 'firestore_onSnapshot';
  cloudDeliveryMs: number | null;
  fromCache: boolean;
}

export function shouldAcceptRemotePacket(
  currentLatestMs: number | null,
  incomingMs: number | null
): boolean {
  if (incomingMs === null || !Number.isFinite(incomingMs) || incomingMs <= 0) {
    return false;
  }
  if (currentLatestMs === null || !Number.isFinite(currentLatestMs)) {
    return true;
  }
  return incomingMs > currentLatestMs;
}

export interface RemoteDeviceMeta {
  deviceId: string;
  deviceName?: string;
  hardwareVersion?: string;
  softwareVersion?: string;
  uart1Protocol?: string;
  nominalCapacityAh?: number;
  cellCount?: number;
  uptimeFormatted?: string;
  protocolVariant?: 'JK02_24S' | 'JK02_32S';
  chemistry?: 'LFP' | 'NCM' | 'LTO';
}

export interface RemoteGatewayStatusSnapshot {
  bleState: string;
  gatewayOnline: boolean;
  samplingHz: number | null;
  updatedAtIso: string;
  updatedAtMs?: number;
  source?: 'rtdb_onValue' | 'firestore_onSnapshot';
}

export interface DiscoveredGatewayDevice {
  deviceId: string;
  deviceName: string;
  chemistry: string;
  cellCount: number;
  nominalCapacityAh: number;
  updatedAtIso: string | null;
}

export type WebGatewayConnectionMode = 'automatic' | 'manual';

export function resolveWebGatewaySessionActive(params: {
  mode: WebGatewayConnectionMode;
  authReady: boolean;
  verifiedSignedIn: boolean;
  deviceId: string;
  manualConnected: boolean;
}): boolean {
  if (!params.authReady || !params.verifiedSignedIn || !params.deviceId.trim()) {
    return false;
  }
  return params.mode === 'automatic' ? true : params.manualConnected;
}

export const GATEWAY_STATUS_STALE_MS = 60_000;
const GATEWAY_TELEMETRY_CORROBORATION_MAX_AGE_MS = 8_000;

export function parseStrictBoolean(raw: unknown): boolean {
  if (typeof raw === 'boolean') return raw;
  if (typeof raw === 'number') return raw === 1;
  if (typeof raw === 'string') {
    const norm = raw.trim().toLowerCase();
    return norm === 'true' || norm === '1';
  }
  return false;
}

function parseIsoOrEpochMs(iso: string | null | undefined, explicitMs?: number | null): number | null {
  if (typeof explicitMs === 'number' && Number.isFinite(explicitMs) && explicitMs > 0) {
    return explicitMs;
  }
  if (!iso) return null;
  const parsed = Date.parse(iso);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : null;
}

function evaluateLiveHardwareTelemetryCorroboration(params: {
  gw: RemoteGatewayStatusSnapshot | null;
  gwUpdatedMs: number | null;
  gwExpired: boolean;
  lastTelemetryIso?: string | null;
  lastTelemetryUpdatedAtMs?: number | null;
  lastTelemetrySourceMode?: string | null;
  telemetryHealthStatus?: string | null;
  nowServerMs: number;
}): { gatewayOnlineCorroborated: boolean; bleConnectedCorroborated: boolean } {
  const { gw, gwUpdatedMs, gwExpired } = params;
  if (!gw) {
    return { gatewayOnlineCorroborated: false, bleConnectedCorroborated: false };
  }
  if (params.lastTelemetrySourceMode !== 'hardware_ble') {
    return { gatewayOnlineCorroborated: false, bleConnectedCorroborated: false };
  }
  if (params.telemetryHealthStatus === 'DISCONNECTED' || params.telemetryHealthStatus === 'STALE') {
    return { gatewayOnlineCorroborated: false, bleConnectedCorroborated: false };
  }
  const telMs = parseIsoOrEpochMs(params.lastTelemetryIso, params.lastTelemetryUpdatedAtMs);
  if (telMs === null) {
    return { gatewayOnlineCorroborated: false, bleConnectedCorroborated: false };
  }
  const telAgeMs = Math.max(0, params.nowServerMs - telMs);
  if (telAgeMs > GATEWAY_TELEMETRY_CORROBORATION_MAX_AGE_MS) {
    return { gatewayOnlineCorroborated: false, bleConnectedCorroborated: false };
  }

  const normalizedBle = (gw.bleState || '').trim().toLowerCase();
  const bleWasActive = normalizedBle === 'connected_verified' || normalizedBle === 'connected';
  const strictlyNewerThanStatus = gwUpdatedMs !== null && telMs > gwUpdatedMs + 2_000;
  const heartbeatMissedWhileStreaming =
    gw.gatewayOnline && bleWasActive && gwExpired && gwUpdatedMs !== null && telMs > gwUpdatedMs;

  if (strictlyNewerThanStatus || heartbeatMissedWhileStreaming) {
    return { gatewayOnlineCorroborated: true, bleConnectedCorroborated: true };
  }
  return { gatewayOnlineCorroborated: false, bleConnectedCorroborated: false };
}

export type GatewayConnectionBadge = 'CONNECTED' | 'CONNECTING' | 'NOT_CONNECTED';

export interface GatewayConnectionEvaluation {
  badge: GatewayConnectionBadge;
  statusText: string;
  bleState: string;
  gatewayOnline: boolean;
}

export function evaluateGatewayConnectionState(params: {
  signedIn: boolean;
  selectedDeviceId: string;
  gatewayStatus: RemoteGatewayStatusSnapshot | null;
  pendingConnect?: boolean;
  nowMs?: number;
  serverTimeOffsetMs?: number;
  statusStaleMs?: number;
  lastTelemetryIso?: string | null;
  lastTelemetryUpdatedAtMs?: number | null;
  lastTelemetrySourceMode?: string | null;
  telemetryHealthStatus?: string | null;
}): GatewayConnectionEvaluation {
  const trimmedId = params.selectedDeviceId.trim();
  if (!params.signedIn) {
    return {
      badge: 'NOT_CONNECTED',
      statusText: 'Sign in with Google to receive Android BLE gateway status from Firebase',
      bleState: 'disconnected',
      gatewayOnline: false,
    };
  }
  if (!trimmedId) {
    return {
      badge: 'NOT_CONNECTED',
      statusText: 'No JK BMS gateway device selected',
      bleState: 'disconnected',
      gatewayOnline: false,
    };
  }
  if (params.pendingConnect) {
    return {
      badge: 'CONNECTING',
      statusText: 'Requesting Android gateway BLE connection via Firebase...',
      bleState: 'connecting',
      gatewayOnline: params.gatewayStatus?.gatewayOnline ?? false,
    };
  }
  const gw = params.gatewayStatus;
  if (!gw) {
    return {
      badge: 'NOT_CONNECTED',
      statusText: 'Waiting for Android BLE gateway status via Firebase',
      bleState: 'disconnected',
      gatewayOnline: false,
    };
  }
  const now = (params.nowMs ?? Date.now()) + (params.serverTimeOffsetMs ?? 0);
  const staleLimit = params.statusStaleMs ?? GATEWAY_STATUS_STALE_MS;
  const parsedMs = parseIsoOrEpochMs(gw.updatedAtIso, gw.updatedAtMs);
  const expired = parsedMs === null || Math.max(0, now - parsedMs) > staleLimit;
  const corroboration = evaluateLiveHardwareTelemetryCorroboration({
    gw,
    gwUpdatedMs: parsedMs,
    gwExpired: expired,
    lastTelemetryIso: params.lastTelemetryIso,
    lastTelemetryUpdatedAtMs: params.lastTelemetryUpdatedAtMs,
    lastTelemetrySourceMode: params.lastTelemetrySourceMode,
    telemetryHealthStatus: params.telemetryHealthStatus,
    nowServerMs: now,
  });

  if ((!gw.gatewayOnline || expired) && !corroboration.gatewayOnlineCorroborated) {
    return {
      badge: 'NOT_CONNECTED',
      statusText: expired
        ? 'Android gateway heartbeat timed out (offline)'
        : 'Android BLE gateway is offline',
      bleState: 'disconnected',
      gatewayOnline: false,
    };
  }

  const normalizedBle = (gw.bleState || '').trim().toLowerCase();
  if (normalizedBle === 'connected_verified' || normalizedBle === 'connected') {
    return {
      badge: 'CONNECTED',
      statusText:
        normalizedBle === 'connected_verified'
          ? 'Android BLE gateway connected to JK BMS (verified)'
          : 'Android BLE gateway connected to JK BMS',
      bleState: normalizedBle,
      gatewayOnline: true,
    };
  }

  if (corroboration.bleConnectedCorroborated) {
    return {
      badge: 'CONNECTED',
      statusText: 'Android BLE gateway streaming verified physical JK BMS telemetry',
      bleState: 'connected_verified',
      gatewayOnline: true,
    };
  }

  if (
    normalizedBle === 'connecting' ||
    normalizedBle === 'reconnecting' ||
    normalizedBle === 'scanning'
  ) {
    const label =
      normalizedBle === 'scanning'
        ? 'Android gateway scanning for JK BMS over native BLE...'
        : normalizedBle === 'reconnecting'
        ? 'Android gateway reconnecting to JK BMS...'
        : 'Android gateway connecting to JK BMS over native BLE...';
    return {
      badge: 'CONNECTING',
      statusText: label,
      bleState: normalizedBle,
      gatewayOnline: true,
    };
  }

  return {
    badge: 'NOT_CONNECTED',
    statusText:
      normalizedBle === 'error'
        ? 'Android gateway reported a BLE connection error'
        : 'JK BMS disconnected on Android gateway',
    bleState: normalizedBle || 'disconnected',
    gatewayOnline: true,
  };
}

export function pickDefaultGatewayDeviceId(
  currentDeviceId: string,
  discovered: DiscoveredGatewayDevice[]
): string {
  const realDiscovered = discovered.filter(
    (d) => !isPlaceholderGatewayId(d.deviceId) && !isDemoCloudRecord('hardware_ble', d.deviceId)
  );
  const trimmed = currentDeviceId.trim();
  const currentIsPlaceholder = !trimmed || isPlaceholderGatewayId(trimmed);

  if (realDiscovered.length === 0) {
    return currentIsPlaceholder ? DEFAULT_PRIMARY_GATEWAY_ID : trimmed;
  }

  if (!currentIsPlaceholder) {
    const existing = realDiscovered.find((d) => d.deviceId === trimmed);
    if (existing) return existing.deviceId;
  }

  const primary = realDiscovered.find((d) => d.deviceId === DEFAULT_PRIMARY_GATEWAY_ID);
  return primary ? primary.deviceId : realDiscovered[0].deviceId;
}

export interface CloudDashboardStatusSummary {
  firebaseState: 'CONNECTED' | 'DISCONNECTED' | 'SIGNED_OUT' | 'UNVERIFIED';
  gatewayState: 'ONLINE' | 'OFFLINE' | 'UNKNOWN';
  bmsBleState: 'CONNECTED' | 'CONNECTING' | 'DISCONNECTED';
  lastTelemetryIso: string | null;
  lastTelemetryAgeSeconds: number | null;
}

export function summarizeCloudDashboardStatus(params: {
  signedIn: boolean;
  emailVerified?: boolean;
  firebaseConnected: boolean;
  selectedDeviceId: string;
  gatewayStatus: RemoteGatewayStatusSnapshot | null;
  telemetryHealth: { status: string; ageSeconds: number | null };
  lastTelemetryIso: string | null;
  lastTelemetryUpdatedAtMs?: number | null;
  lastTelemetrySourceMode?: string | null;
  nowMs?: number;
  serverTimeOffsetMs?: number;
  statusStaleMs?: number;
}): CloudDashboardStatusSummary {
  const firebaseState: CloudDashboardStatusSummary['firebaseState'] = !params.signedIn
    ? 'SIGNED_OUT'
    : params.emailVerified === false
    ? 'UNVERIFIED'
    : params.firebaseConnected
    ? 'CONNECTED'
    : 'DISCONNECTED';

  const trimmedId = params.selectedDeviceId.trim();
  const gw = params.gatewayStatus;
  let gatewayState: CloudDashboardStatusSummary['gatewayState'] = 'UNKNOWN';
  if (params.signedIn && params.emailVerified !== false && trimmedId && gw) {
    const now = (params.nowMs ?? Date.now()) + (params.serverTimeOffsetMs ?? 0);
    const staleLimit = params.statusStaleMs ?? GATEWAY_STATUS_STALE_MS;
    const parsedMs = parseIsoOrEpochMs(gw.updatedAtIso, gw.updatedAtMs);
    const expired = parsedMs === null || Math.max(0, now - parsedMs) > staleLimit;
    const corroboration = evaluateLiveHardwareTelemetryCorroboration({
      gw,
      gwUpdatedMs: parsedMs,
      gwExpired: expired,
      lastTelemetryIso: params.lastTelemetryIso,
      lastTelemetryUpdatedAtMs: params.lastTelemetryUpdatedAtMs,
      lastTelemetrySourceMode: params.lastTelemetrySourceMode,
      telemetryHealthStatus: params.telemetryHealth.status,
      nowServerMs: now,
    });
    gatewayState = (gw.gatewayOnline && !expired) || corroboration.gatewayOnlineCorroborated
      ? 'ONLINE'
      : 'OFFLINE';
  }

  const evalRes = evaluateGatewayConnectionState({
    signedIn: params.signedIn && params.emailVerified !== false,
    selectedDeviceId: trimmedId,
    gatewayStatus: gw,
    nowMs: params.nowMs,
    serverTimeOffsetMs: params.serverTimeOffsetMs,
    statusStaleMs: params.statusStaleMs,
    lastTelemetryIso: params.lastTelemetryIso,
    lastTelemetryUpdatedAtMs: params.lastTelemetryUpdatedAtMs,
    lastTelemetrySourceMode: params.lastTelemetrySourceMode,
    telemetryHealthStatus: params.telemetryHealth.status,
  });

  const bmsBleState: CloudDashboardStatusSummary['bmsBleState'] =
    evalRes.badge === 'CONNECTED'
      ? 'CONNECTED'
      : evalRes.badge === 'CONNECTING'
      ? 'CONNECTING'
      : 'DISCONNECTED';

  return {
    firebaseState,
    gatewayState,
    bmsBleState,
    lastTelemetryIso: params.lastTelemetryIso,
    lastTelemetryAgeSeconds: params.telemetryHealth.ageSeconds,
  };
}

function mapDeviceDoc(id: string, d: Record<string, unknown>): DiscoveredGatewayDevice | null {
  const candidateId = String(d.deviceId || id);
  if (isDemoCloudRecord(d.sourceMode, candidateId) || isPlaceholderGatewayId(candidateId)) {
    return null;
  }
  const updatedAtIso =
    typeof (d.updatedAt as { toDate?: () => Date } | undefined)?.toDate === 'function'
      ? (d.updatedAt as { toDate: () => Date }).toDate().toISOString()
      : null;
  return {
    deviceId: sanitizeFirestoreId(candidateId),
    deviceName: String(d.deviceName || d.deviceId || id).trim() || id,
    chemistry: String(d.chemistry || 'LFP'),
    cellCount: Number(d.cellCount || 8),
    nominalCapacityAh: Number(d.nominalCapacityAh || 100),
    updatedAtIso,
  };
}

export async function listUserGatewayDevices(
  uid: string,
  options: { forceRefresh?: boolean } = {}
): Promise<DiscoveredGatewayDevice[]> {
  if (!uid) return [];
  requireVerifiedWebUid(uid);
  const cached = discoveredDevicesCache.get(uid);
  if (
    !options.forceRefresh &&
    cached &&
    Date.now() - cached.fetchedAtMs < SESSION_CACHE_TTL_MS
  ) {
    recordFirestoreReadAvoided('metadata', 'device_list_cache');
    return cached.devices;
  }
  if (isFirestoreInQuotaCooldown().inCooldown) {
    recordFirestoreReadAvoided('metadata', 'quota_cooldown_device_list');
    return cached?.devices ?? [];
  }
  const path = 'devices';
  try {
    const q = query(
      collection(db, 'devices'),
      where('ownerUid', '==', uid),
      limit(20)
    );
    recordFirestoreRead('metadata', path);
    const snap = await getDocs(q);
    recordFirestoreSuccess();
    const devices = snap.docs
      .map((docSnap) => mapDeviceDoc(docSnap.id, docSnap.data() as Record<string, unknown>))
      .filter((item): item is DiscoveredGatewayDevice => item !== null)
      .sort((a, b) => (b.updatedAtIso ?? '').localeCompare(a.updatedAtIso ?? ''));
    discoveredDevicesCache.set(uid, { devices, fetchedAtMs: Date.now() });
    for (const d of devices) {
      const chem = ['LFP', 'NCM', 'LTO'].includes(d.chemistry.toUpperCase())
        ? (d.chemistry.toUpperCase() as 'LFP' | 'NCM' | 'LTO')
        : undefined;
      if (!deviceMetaCache.has(d.deviceId)) {
        deviceMetaCache.set(d.deviceId, {
          meta: {
            deviceId: d.deviceId,
            deviceName: d.deviceName,
            cellCount: d.cellCount,
            nominalCapacityAh: d.nominalCapacityAh,
            chemistry: chem,
          },
          fetchedAtMs: Date.now(),
        });
      }
    }
    return devices;
  } catch (error) {
    if (recordFirestoreError(error, path)) {
      return cached?.devices ?? [];
    }
    handleFirestoreError(error, OperationType.LIST, path);
  }
}

export function subscribeToUserGatewayDevices(
  uid: string,
  onDevices: (devices: DiscoveredGatewayDevice[]) => void,
  onError?: (err: Error) => void
): () => void {
  if (!uid) return () => undefined;
  try {
    requireVerifiedWebUid(uid);
  } catch (err) {
    onError?.(err instanceof Error ? err : new Error(String(err)));
    return () => undefined;
  }
  const cached = discoveredDevicesCache.get(uid);
  if (cached) {
    queueMicrotask(() => onDevices(cached.devices));
  }
  if (isFirestoreInQuotaCooldown().inCooldown) {
    recordFirestoreReadAvoided('metadata', 'quota_cooldown_device_listener');
    return () => undefined;
  }
  const path = 'devices';
  const listenerKey = `fs_devices_list:${uid}`;
  registerFirestoreListener(listenerKey, path);
  const q = query(
    collection(db, 'devices'),
    where('ownerUid', '==', uid),
    limit(20)
  );
  let disposed = false;
  const unsub = onSnapshot(
    q,
    (snapshot) => {
      if (disposed) return;
      recordFirestoreListenerEvent(listenerKey);
      recordFirestoreRead('metadata', path, Math.max(1, snapshot.docChanges().length));
      recordFirestoreSuccess();
      const items = snapshot.docs
        .map((docSnap) => mapDeviceDoc(docSnap.id, docSnap.data() as Record<string, unknown>))
        .filter((item): item is DiscoveredGatewayDevice => item !== null)
        .sort((a, b) => (b.updatedAtIso ?? '').localeCompare(a.updatedAtIso ?? ''));
      discoveredDevicesCache.set(uid, { devices: items, fetchedAtMs: Date.now() });
      onDevices(items);
    },
    (error) => {
      if (disposed) return;
      reportListenerError('firestore', OperationType.LIST, path, error, onError);
    }
  );
  return () => {
    disposed = true;
    unsub();
    unregisterFirestoreListener(listenerKey);
  };
}

const TERMINAL_COMMAND_STATUSES = new Set<string>([
  'verified_readback',
  'rejected',
  'failed_offline',
  'expired',
]);

export type DeviceOwnershipCheckStatus =
  | 'verified'
  | 'rtdb_owner_backfilled'
  | 'not_registered_firestore'
  | 'uid_mismatch_firestore'
  | 'uid_mismatch_rtdb'
  | 'rtdb_owner_missing'
  | 'rtdb_permission_denied'
  | 'rtdb_unconfigured'
  | 'auth_required';

export interface DeviceOwnershipCheckResult {
  ok: boolean;
  status: DeviceOwnershipCheckStatus;
  deviceId: string;
  signedInUid: string | null;
  firestoreOwnerUid: string | null;
  rtdbOwnerUid: string | null;
  message: string;
  secondaryMismatches?: string[];
  firestoreFromCache?: boolean;
  firestoreDegraded?: boolean;
  fromCache?: boolean;
}

export function shouldAttachRemoteDeviceSubscriptions(
  ownershipCheck: DeviceOwnershipCheckResult | null,
  targetDeviceId: string
): boolean {
  const trimmed = targetDeviceId.trim();
  if (
    !trimmed ||
    isPlaceholderGatewayId(trimmed) ||
    !ownershipCheck ||
    !ownershipCheck.ok
  ) {
    return false;
  }
  return ownershipCheck.deviceId === resolveCloudDeviceId('', trimmed);
}

/**
 * Allows read-only Firestore telemetry/configuration/history fallback strictly when
 * Firestore confirmed server ownership (not cached) and RTDB ownerUid could not be
 * read due to PERMISSION_DENIED (NOT a verified UID mismatch).
 */
export function shouldAttachFirestoreOnlyFallback(
  ownershipCheck: DeviceOwnershipCheckResult | null,
  targetDeviceId: string
): boolean {
  const trimmed = targetDeviceId.trim();
  if (
    !trimmed ||
    isPlaceholderGatewayId(trimmed) ||
    !ownershipCheck ||
    (ownershipCheck.status !== 'rtdb_permission_denied' &&
      ownershipCheck.status !== 'rtdb_owner_missing') ||
    ownershipCheck.signedInUid === null ||
    ownershipCheck.firestoreOwnerUid !== ownershipCheck.signedInUid ||
    ownershipCheck.firestoreFromCache !== false
  ) {
    return false;
  }
  return ownershipCheck.deviceId === resolveCloudDeviceId('', trimmed);
}

/**
 * Prevents `onIdTokenChanged` infinite loops when `checkAndReconcileDeviceOwnership` calls
 * `getIdTokenResult(true)`. Only re-triggers ownership checks if the auth identity/verification
 * key genuinely changed OR a transient retry is queued while no check is running and no static
 * permission/UID mismatch is already established.
 */
export function shouldTriggerOwnershipRecheckOnTokenChange(params: {
  uid: string | null;
  emailVerified: boolean;
  previousAuthKey: string | null;
  checkInFlight: boolean;
  checkOk: boolean;
  retryNeeded: boolean;
  status: DeviceOwnershipCheckResult['status'] | null;
}): boolean {
  if (!params.uid || !params.emailVerified) return false;
  const nextAuthKey = `${params.uid}:${params.emailVerified}`;
  if (params.previousAuthKey !== null && params.previousAuthKey !== nextAuthKey) {
    return true;
  }
  if (params.checkInFlight || params.checkOk) {
    return false;
  }
  if (
    params.status === 'rtdb_permission_denied' ||
    params.status === 'rtdb_owner_missing' ||
    params.status === 'uid_mismatch_firestore' ||
    params.status === 'uid_mismatch_rtdb'
  ) {
    return false;
  }
  return params.retryNeeded;
}

async function auditSecondaryRtdbOwnerFields(
  deviceId: string,
  expectedUid: string
): Promise<string[]> {
  const rtdbInstance = rtdb;
  if (!rtdbInstance) return [];
  const paths = [
    `devices/${deviceId}/meta/ownerUid`,
    `devices/${deviceId}/status/gateway/ownerUid`,
    `devices/${deviceId}/telemetry/latest/ownerUid`,
    `devices/${deviceId}/configuration/active/ownerUid`,
  ];
  const mismatches: string[] = [];
  await Promise.all(
    paths.map(async (p) => {
      try {
        const snap = await rtdbGet(rtdbRef(rtdbInstance, p));
        recordRtdbOperation('read', estimateRtdbPayloadBytes(snap.val()));
        if (snap.exists()) {
          const val = String(snap.val() ?? '').trim();
          if (val && val !== expectedUid) {
            mismatches.push(`${p}=${val}`);
          }
        }
      } catch {
        // Non-fatal: missing child nodes or transient network failures don't block primary ownership.
      }
    })
  );
  return mismatches;
}

/**
 * Verifies device ownership with RTDB as primary authority and session caching.
 * Firestore device-document reads are optional when RTDB `ownerUid` already verifies ownership,
 * so live RTDB telemetry, gateway status, config, and commands work normally even during Firestore quota exhaustion.
 * Never claims another user's device: RTDB `ownerUid` backfill is ONLY attempted if Firestore
 * confirms `devices/{deviceId}.ownerUid === uid` AND `allowMissingRtdbBackfill` is enabled.
 */
export async function checkAndReconcileDeviceOwnership(
  uid: string,
  rawDeviceId: string,
  options: { allowMissingRtdbBackfill?: boolean; forceRefresh?: boolean; skipFirestore?: boolean } = {}
): Promise<DeviceOwnershipCheckResult> {
  const trimmedInput = rawDeviceId.trim();
  const deviceId = resolveCloudDeviceId(uid, trimmedInput);
  const currentUser = auth.currentUser;
  if (!uid || !currentUser || currentUser.uid !== uid) {
    return {
      ok: false,
      status: 'auth_required',
      deviceId,
      signedInUid: currentUser?.uid ?? null,
      firestoreOwnerUid: null,
      rtdbOwnerUid: null,
      message: 'Authentication mismatch: sign in with Google before verifying device ownership.',
    };
  }
  if (!currentUser.emailVerified) {
    return {
      ok: false,
      status: 'auth_required',
      deviceId,
      signedInUid: uid,
      firestoreOwnerUid: null,
      rtdbOwnerUid: null,
      message: 'Signed-in Google account must have a verified email before verifying ownership.',
    };
  }
  if (!trimmedInput || isPlaceholderGatewayId(trimmedInput) || isPlaceholderGatewayId(deviceId)) {
    return {
      ok: false,
      status: 'not_registered_firestore',
      deviceId,
      signedInUid: uid,
      firestoreOwnerUid: null,
      rtdbOwnerUid: null,
      message: `Placeholder/demo gateway ID '${trimmedInput || deviceId}' is rejected. Select your physical gateway ID (e.g. ${DEFAULT_PRIMARY_GATEWAY_ID}).`,
    };
  }

  const cacheKey = `${uid}:${deviceId}`;
  const cachedOwnership = verifiedOwnershipCache.get(cacheKey);
  if (
    !options.forceRefresh &&
    !options.allowMissingRtdbBackfill &&
    cachedOwnership &&
    cachedOwnership.result.ok &&
    Date.now() - cachedOwnership.cachedAtMs < SESSION_CACHE_TTL_MS
  ) {
    recordOwnershipVerificationAttempt(uid, deviceId, true);
    recordFirestoreReadAvoided('ownership', 'session_cache');
    return {
      ...cachedOwnership.result,
      fromCache: true,
    };
  }

  recordOwnershipVerificationAttempt(uid, deviceId, false);

  let tokenEmailVerified: boolean | null = null;
  try {
    const tokenRes = await currentUser.getIdTokenResult(false);
    tokenEmailVerified = tokenRes.claims?.email_verified === true;
  } catch {
    // Non-fatal if offline/cached
  }

  const readFirestoreOwnership = async (): Promise<{
    exists: boolean;
    ownerUid: string | null;
    fromCache: boolean;
    permissionDenied: boolean;
    degradedError: string | null;
  }> => {
    if (options.skipFirestore || isFirestoreInQuotaCooldown().inCooldown) {
      recordFirestoreReadAvoided('ownership', isFirestoreInQuotaCooldown().inCooldown ? 'quota_cooldown' : 'skip_firestore');
      return {
        exists: false,
        ownerUid: null,
        fromCache: false,
        permissionDenied: false,
        degradedError: isFirestoreInQuotaCooldown().inCooldown
          ? 'Firestore is in quota cooldown; RTDB ownership remains primary.'
          : 'Firestore check skipped.',
      };
    }

    const devPath = `devices/${deviceId}`;
    try {
      const devRef = doc(db, 'devices', deviceId);
      recordFirestoreRead('ownership', devPath);
      const fsSnap = await getDoc(devRef);
      const fromCache = Boolean(fsSnap.metadata.fromCache);
      recordFirestoreSuccess();
      if (!fsSnap.exists()) {
        return {
          exists: false,
          ownerUid: null,
          fromCache,
          permissionDenied: false,
          degradedError: null,
        };
      }
      const d = fsSnap.data() as Record<string, unknown>;
      const fsOwnerUid = String(d.ownerUid ?? '').trim() || null;
      if (fsOwnerUid === uid) {
        const chem =
          typeof d.chemistry === 'string' && ['LFP', 'NCM', 'LTO'].includes(d.chemistry.toUpperCase())
            ? (d.chemistry.toUpperCase() as 'LFP' | 'NCM' | 'LTO')
            : undefined;
        deviceMetaCache.set(deviceId, {
          meta: {
            deviceId,
            deviceName: typeof d.deviceName === 'string' ? d.deviceName : undefined,
            hardwareVersion: typeof d.hardwareVersion === 'string' ? d.hardwareVersion : undefined,
            softwareVersion: typeof d.softwareVersion === 'string' ? d.softwareVersion : undefined,
            uart1Protocol: typeof d.uart1Protocol === 'string' ? d.uart1Protocol : undefined,
            nominalCapacityAh:
              typeof d.nominalCapacityAh === 'number' && Number.isFinite(d.nominalCapacityAh)
                ? d.nominalCapacityAh
                : undefined,
            cellCount:
              typeof d.cellCount === 'number' && Number.isFinite(d.cellCount)
                ? d.cellCount
                : undefined,
            chemistry: chem,
          },
          fetchedAtMs: Date.now(),
        });
      }
      return {
        exists: true,
        ownerUid: fsOwnerUid,
        fromCache,
        permissionDenied: false,
        degradedError: null,
      };
    } catch (error) {
      if (isPermissionDeniedError(error)) {
        return {
          exists: false,
          ownerUid: null,
          fromCache: false,
          permissionDenied: true,
          degradedError: null,
        };
      }
      recordFirestoreError(error, devPath);
      return {
        exists: false,
        ownerUid: null,
        fromCache: false,
        permissionDenied: false,
        degradedError: error instanceof Error ? error.message : String(error),
      };
    }
  };

  if (rtdb) {
    const rtdbOwnerPath = `devices/${deviceId}/ownerUid`;
    const ownerNodeRef = rtdbRef(rtdb, rtdbOwnerPath);
    const readRtdbOwnerOnce = async (): Promise<string> => {
      const snap = await rtdbGet(ownerNodeRef);
      recordRtdbOperation('read', estimateRtdbPayloadBytes(snap.val()));
      return snap.exists() ? String(snap.val() ?? '').trim() : '';
    };

    let rtdbOwnerVal = '';
    let rtdbPermError: unknown = null;
    try {
      rtdbOwnerVal = await readRtdbOwnerOnce();
    } catch (firstErr) {
      if (isPermissionDeniedError(firstErr)) {
        try {
          const refreshedRes = await currentUser.getIdTokenResult(true);
          tokenEmailVerified = refreshedRes.claims?.email_verified === true;
          rtdbOwnerVal = await readRtdbOwnerOnce();
        } catch (retryErr) {
          rtdbPermError = retryErr;
        }
      } else {
        throw firstErr;
      }
    }

    if (rtdbOwnerVal === uid) {
      const secondaryMismatches = await auditSecondaryRtdbOwnerFields(deviceId, uid);
      let fsOwnerUid: string | null = cachedOwnership?.result.firestoreOwnerUid ?? null;
      let firestoreFromCache = cachedOwnership?.result.firestoreFromCache ?? false;
      let firestoreDegraded = false;

      if (!deviceMetaCache.has(deviceId) && !options.skipFirestore) {
        const fsCheck = await readFirestoreOwnership();
        if (fsCheck.permissionDenied) {
          // Firestore rules deny reading devices/{deviceId} either if owned by another UID or not yet registered.
          // Do not grant Firestore fallback if denied, and check if we should treat this as non-blocking or mismatch:
          // Since Firestore could hold another owner, mark firestoreDegraded cleanly only on quota/transient errors.
          return {
            ok: false,
            status: 'uid_mismatch_firestore',
            deviceId,
            signedInUid: uid,
            firestoreOwnerUid: null,
            rtdbOwnerUid: rtdbOwnerVal,
            secondaryMismatches,
            firestoreFromCache: false,
            message: `Firestore PERMISSION_DENIED reading devices/${deviceId}: signed-in UID (${uid}) does not match Firestore device owner or record is missing.`,
          };
        }
        if (fsCheck.exists) {
          fsOwnerUid = fsCheck.ownerUid;
          firestoreFromCache = fsCheck.fromCache;
          if (fsOwnerUid && fsOwnerUid !== uid) {
            return {
              ok: false,
              status: 'uid_mismatch_firestore',
              deviceId,
              signedInUid: uid,
              firestoreOwnerUid: fsOwnerUid,
              rtdbOwnerUid: rtdbOwnerVal,
              secondaryMismatches,
              firestoreFromCache,
              message: `Firestore ownership mismatch on '${deviceId}': web UID (${uid}) != Firestore ownerUid (${fsOwnerUid}).`,
            };
          }
        } else if (fsCheck.degradedError) {
          firestoreDegraded = true;
        }
      } else {
        recordFirestoreReadAvoided('ownership', 'meta_cached_skip_firestore');
      }

      const verifiedResult: DeviceOwnershipCheckResult = {
        ok: true,
        status: 'verified',
        deviceId,
        signedInUid: uid,
        firestoreOwnerUid: fsOwnerUid,
        rtdbOwnerUid: rtdbOwnerVal,
        secondaryMismatches,
        firestoreFromCache,
        firestoreDegraded,
        fromCache: false,
        message: firestoreDegraded
          ? `RTDB ownership verified for ${deviceId} (UID ${uid}); Firestore metadata unavailable (quota/network), live RTDB stream active.`
          : secondaryMismatches.length > 0
          ? `Primary RTDB ownership verified for ${deviceId} (UID ${uid}); secondary RTDB field mismatch noted (${secondaryMismatches.join(', ')}).`
          : `RTDB & device ownership verified for ${deviceId} (UID ${uid}).`,
      };
      verifiedOwnershipCache.set(cacheKey, { result: verifiedResult, cachedAtMs: Date.now() });
      return verifiedResult;
    }

    if (rtdbOwnerVal && rtdbOwnerVal !== uid) {
      return {
        ok: false,
        status: 'uid_mismatch_rtdb',
        deviceId,
        signedInUid: uid,
        firestoreOwnerUid: null,
        rtdbOwnerUid: rtdbOwnerVal,
        message: `RTDB ownership mismatch on '${deviceId}' (${FIREBASE_DATABASE_URL}): signed-in UID (${uid}) != RTDB ownerUid (${rtdbOwnerVal}).`,
      };
    }

    // RTDB ownerUid is either missing ('') or returned PERMISSION_DENIED after token refresh.
    // Consult Firestore to see if device is registered and/or eligible for backfill.
    const fsFallback = await readFirestoreOwnership();
    if (fsFallback.permissionDenied) {
      return {
        ok: false,
        status: 'uid_mismatch_firestore',
        deviceId,
        signedInUid: uid,
        firestoreOwnerUid: null,
        rtdbOwnerUid: null,
        message: `Firestore PERMISSION_DENIED reading devices/${deviceId}: signed-in UID (${uid}) does not match device owner.`,
      };
    }
    if (fsFallback.degradedError) {
      const tokenClaimLabel = tokenEmailVerified === null ? 'unknown' : String(tokenEmailVerified);
      return {
        ok: false,
        status: rtdbPermError ? 'rtdb_permission_denied' : 'rtdb_owner_missing',
        deviceId,
        signedInUid: uid,
        firestoreOwnerUid: null,
        rtdbOwnerUid: null,
        firestoreDegraded: true,
        message: rtdbPermError
          ? `RTDB PERMISSION_DENIED at ${rtdbOwnerPath} (token.email_verified=${tokenClaimLabel}) and Firestore unavailable (${fsFallback.degradedError}).`
          : `RTDB ownerUid missing at ${rtdbOwnerPath} and Firestore unavailable (${fsFallback.degradedError}).`,
      };
    }
    if (!fsFallback.exists) {
      return {
        ok: false,
        status: 'not_registered_firestore',
        deviceId,
        signedInUid: uid,
        firestoreOwnerUid: null,
        rtdbOwnerUid: null,
        firestoreFromCache: fsFallback.fromCache,
        message: `Device '${deviceId}' is not initialized in RTDB or Firestore yet. Sign into the Android gateway with ${currentUser.email ?? uid} and connect to the BMS first.`,
      };
    }
    if (fsFallback.ownerUid !== uid) {
      return {
        ok: false,
        status: 'uid_mismatch_firestore',
        deviceId,
        signedInUid: uid,
        firestoreOwnerUid: fsFallback.ownerUid,
        rtdbOwnerUid: null,
        firestoreFromCache: fsFallback.fromCache,
        message: `Firestore ownership mismatch on '${deviceId}': web UID (${uid}) != Firestore ownerUid (${fsFallback.ownerUid || 'unknown'}).`,
      };
    }

    // Firestore confirms ownership === uid; attempt RTDB ownerUid backfill if allowed
    if (options.allowMissingRtdbBackfill && !fsFallback.fromCache) {
      try {
        await rtdbSet(ownerNodeRef, uid);
        recordRtdbOperation('write', estimateUtf8PayloadBytes(uid));
        const secondaryMismatches = await auditSecondaryRtdbOwnerFields(deviceId, uid);
        const backfilledResult: DeviceOwnershipCheckResult = {
          ok: true,
          status: 'rtdb_owner_backfilled',
          deviceId,
          signedInUid: uid,
          firestoreOwnerUid: fsFallback.ownerUid,
          rtdbOwnerUid: uid,
          secondaryMismatches,
          firestoreFromCache: fsFallback.fromCache,
          message: `Initialized missing RTDB ownerUid on ${deviceId} for verified Firestore owner (${uid}).`,
        };
        verifiedOwnershipCache.set(cacheKey, { result: backfilledResult, cachedAtMs: Date.now() });
        return backfilledResult;
      } catch (writeErr) {
        if (isPermissionDeniedError(writeErr)) {
          const tokenClaimLabel = tokenEmailVerified === null ? 'unknown' : String(tokenEmailVerified);
          const detail = writeErr instanceof Error ? writeErr.message : String(writeErr);
          return {
            ok: false,
            status: 'rtdb_permission_denied',
            deviceId,
            signedInUid: uid,
            firestoreOwnerUid: fsFallback.ownerUid,
            rtdbOwnerUid: null,
            firestoreFromCache: fsFallback.fromCache,
            message: `RTDB PERMISSION_DENIED on ${rtdbOwnerPath} (${FIREBASE_DATABASE_URL}): auth.uid=${uid}, token.email_verified=${tokenClaimLabel}, writeDenied=${detail}. Firestore ownership is server-verified for ${uid}.`,
          };
        }
        throw writeErr;
      }
    }

    const tokenClaimLabel = tokenEmailVerified === null ? 'unknown' : String(tokenEmailVerified);
    return {
      ok: false,
      status: rtdbPermError ? 'rtdb_permission_denied' : 'rtdb_owner_missing',
      deviceId,
      signedInUid: uid,
      firestoreOwnerUid: fsFallback.ownerUid,
      rtdbOwnerUid: null,
      firestoreFromCache: fsFallback.fromCache,
      message: rtdbPermError
        ? `RTDB PERMISSION_DENIED reading ${rtdbOwnerPath} (${FIREBASE_DATABASE_URL}): auth.uid=${uid}, token.email_verified=${tokenClaimLabel}. Firestore ownership is ${fsFallback.fromCache ? 'cached' : 'server-verified'} for ${uid}.`
        : `RTDB ownerUid is not initialized yet at ${rtdbOwnerPath} (${FIREBASE_DATABASE_URL}). Firestore ownership is ${fsFallback.fromCache ? 'cached' : 'server-verified'} for ${uid}.`,
    };
  }

  // RTDB unconfigured fallback
  const fsOnly = await readFirestoreOwnership();
  if (fsOnly.permissionDenied || (fsOnly.exists && fsOnly.ownerUid !== uid)) {
    return {
      ok: false,
      status: 'uid_mismatch_firestore',
      deviceId,
      signedInUid: uid,
      firestoreOwnerUid: fsOnly.ownerUid,
      rtdbOwnerUid: null,
      firestoreFromCache: fsOnly.fromCache,
      message: `Firestore ownership check failed for '${deviceId}' and UID ${uid}.`,
    };
  }
  return {
    ok: false,
    status: 'rtdb_unconfigured',
    deviceId,
    signedInUid: uid,
    firestoreOwnerUid: fsOnly.ownerUid,
    rtdbOwnerUid: null,
    firestoreFromCache: fsOnly.fromCache,
    message: 'Realtime Database is not configured; cannot verify RTDB device ownership.',
  };
}

/**
 * Pre-dispatch ownership check across RTDB (and cached session ownership).
 * Never claims another user's device; only initializes missing RTDB ownerUid when needed.
 */
export async function verifyDeviceOwnershipInFirestoreAndRtdb(
  uid: string,
  rawDeviceId: string
): Promise<string> {
  let res = await checkAndReconcileDeviceOwnership(uid, rawDeviceId, {
    allowMissingRtdbBackfill: false,
  });
  if (!res.ok && (res.status === 'rtdb_owner_missing' || res.status === 'rtdb_permission_denied')) {
    res = await checkAndReconcileDeviceOwnership(uid, rawDeviceId, {
      allowMissingRtdbBackfill: true,
    });
  }
  if (res.ok) {
    return res.deviceId;
  }
  if (res.status === 'uid_mismatch_firestore' || res.status === 'not_registered_firestore') {
    handleFirestoreError(
      new Error(res.message),
      OperationType.GET,
      `devices/${res.deviceId}`
    );
  }
  handleRtdbError(
    new Error(res.message),
    OperationType.GET,
    `devices/${res.deviceId}/ownerUid`,
    res.message
  );
}

async function writeRtdbCommandNode(params: {
  deviceId: string;
  cmdId: string;
  uid: string;
  paramId: string;
  requestedValue: string;
  expiresAtMs: number;
}): Promise<void> {
  if (!rtdb) return;
  const cmdPath = `devices/${params.deviceId}/commands/${params.cmdId}`;
  const nodeRef = rtdbRef(rtdb, cmdPath);
  const basePayload = {
    commandId: params.cmdId,
    deviceId: params.deviceId,
    ownerUid: params.uid,
    paramId: params.paramId,
    requestedValue: params.requestedValue,
    verifiedValue: '',
    status: 'pending_gateway' as const,
    updatedAt: rtdbServerTimestamp(),
  };

  try {
    await rtdbSet(nodeRef, {
      ...basePayload,
      expiresAtMs: params.expiresAtMs,
    });
    recordRtdbOperation('write', estimateRtdbPayloadBytes({ ...basePayload, expiresAtMs: params.expiresAtMs, updatedAt: 0 }));
  } catch (error) {
    // Compatibility fallback if deployed RTDB rules do not yet whitelist optional expiresAtMs
    if (isPermissionDeniedError(error)) {
      console.warn(
        `[GIGAPOWERBMS RTDB] Write to ${cmdPath} with expiresAtMs was denied; retrying without expiresAtMs (deploy updated database.rules.json to persist expiresAtMs in RTDB).`
      );
      try {
        await rtdbSet(nodeRef, basePayload);
        recordRtdbOperation('write', estimateRtdbPayloadBytes({ ...basePayload, updatedAt: 0 }));
        return;
      } catch (retryError) {
        handleRtdbError(
          retryError,
          OperationType.WRITE,
          cmdPath,
          `RTDB PERMISSION_DENIED writing ${cmdPath} (check database.rules.json and ownerUid).`
        );
      }
    }
    handleRtdbError(error, OperationType.WRITE, cmdPath);
  }
}

async function bestEffortRejectOrphanedFirestoreCommand(
  deviceId: string,
  cmdId: string,
  reason: string
): Promise<void> {
  if (isFirestoreInQuotaCooldown().inCooldown) return;
  const fsPath = `devices/${deviceId}/commands/${cmdId}`;
  try {
    const ref = doc(db, 'devices', deviceId, 'commands', cmdId);
    recordFirestoreRead('commands', fsPath);
    const snap = await getDoc(ref);
    recordFirestoreSuccess();
    if (!snap.exists()) return;
    const status = String(snap.data()?.status ?? '');
    if (TERMINAL_COMMAND_STATUSES.has(status)) return;
    await updateDoc(ref, {
      status: 'rejected',
      verifiedValue: '',
      errorMessage: reason.slice(0, 240),
      updatedAt: serverTimestamp(),
    });
  } catch (err) {
    recordFirestoreError(err, fsPath);
  }
}

export async function expireRemoteCommandInFirestoreAndRtdb(
  deviceId: string,
  cmdId: string,
  reason: string
): Promise<void> {
  const safeReason = reason.slice(0, 240);
  const fsPath = `devices/${deviceId}/commands/${cmdId}`;

  const fsExpire = (async () => {
    if (isFirestoreInQuotaCooldown().inCooldown) {
      recordFirestoreReadAvoided('commands', 'quota_cooldown_expire_command');
      return;
    }
    try {
      const ref = doc(db, 'devices', deviceId, 'commands', cmdId);
      recordFirestoreRead('commands', fsPath);
      const snap = await getDoc(ref);
      recordFirestoreSuccess();
      if (!snap.exists()) return;
      const status = String(snap.data()?.status ?? '');
      if (TERMINAL_COMMAND_STATUSES.has(status)) return;
      await updateDoc(ref, {
        status: 'expired',
        verifiedValue: '',
        errorMessage: safeReason,
        updatedAt: serverTimestamp(),
      });
    } catch (error) {
      recordFirestoreError(error, fsPath);
      console.warn(`[GIGAPOWERBMS Firestore] Failed to mark ${fsPath} expired:`, error);
    }
  })();

  const rtdbExpire = (async () => {
    if (!rtdb) return;
    const rtdbPath = `devices/${deviceId}/commands/${cmdId}`;
    try {
      const nodeRef = rtdbRef(rtdb, rtdbPath);
      const snap = await rtdbGet(nodeRef);
      recordRtdbOperation('read', estimateRtdbPayloadBytes(snap.val()));
      if (!snap.exists()) return;
      const val = snap.val() as Record<string, unknown> | null;
      if (!val || typeof val.commandId !== 'string' || typeof val.deviceId !== 'string') return;
      const status = String(val.status ?? '');
      if (TERMINAL_COMMAND_STATUSES.has(status)) return;
      const expPayload = {
        status: 'expired',
        verifiedValue: '',
        errorMessage: safeReason,
        updatedAt: rtdbServerTimestamp(),
      };
      await rtdbUpdate(nodeRef, expPayload);
      recordRtdbOperation('write', estimateRtdbPayloadBytes({ ...expPayload, updatedAt: 0 }));
    } catch (error) {
      console.warn(`[GIGAPOWERBMS RTDB] Failed to mark ${rtdbPath} expired:`, error);
    }
  })();

  await Promise.all([fsExpire, rtdbExpire]);
}

export async function dispatchGatewayBleCommand(
  uid: string,
  rawDeviceId: string,
  action: 'ble_scan' | 'ble_connect' | 'ble_disconnect',
  targetValue?: string
): Promise<string> {
  if (isDemoCloudRecord('hardware_ble', rawDeviceId)) {
    throw new Error('Demo devices are blocked.');
  }
  const deviceId = await verifyDeviceOwnershipInFirestoreAndRtdb(uid, rawDeviceId);
  const cmdId = `CMD-${Date.now().toString(36).toUpperCase()}-${Math.random()
    .toString(36)
    .slice(2, 6)
    .toUpperCase()}`;
  const reqVal = (targetValue || deviceId).slice(0, 120) || 'auto';
  const targetName =
    action === 'ble_scan'
      ? 'Gateway BLE Scan'
      : action === 'ble_connect'
      ? 'Gateway BLE Connect'
      : 'Gateway BLE Disconnect';
  const expiresAtMs = Math.round(Date.now() + 90_000);
  const path = `devices/${deviceId}/commands/${cmdId}`;

  let rtdbWritten = false;
  if (rtdb) {
    await writeRtdbCommandNode({
      deviceId,
      cmdId,
      uid,
      paramId: action,
      requestedValue: reqVal,
      expiresAtMs,
    });
    rtdbWritten = true;
  }

  if (!isFirestoreInQuotaCooldown().inCooldown) {
    try {
      await setDoc(doc(db, 'devices', deviceId, 'commands', cmdId), {
        commandId: cmdId,
        deviceId,
        ownerUid: uid,
        createdByUid: uid,
        paramId: action,
        targetName,
        previousValue: 'web_dashboard',
        requestedValue: reqVal,
        verifiedValue: '',
        status: 'pending_gateway',
        expiresAtMs,
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
      });
    } catch (error) {
      if (recordFirestoreError(error, path) && rtdbWritten) {
        return cmdId;
      }
      if (!rtdbWritten) {
        handleFirestoreError(error, OperationType.WRITE, path);
      }
    }
  } else if (!rtdbWritten) {
    throw new Error('Firestore is in quota cooldown and RTDB is not configured.');
  }

  return cmdId;
}

export type PipelinePathState =
  | 'idle'
  | 'listening'
  | 'empty'
  | 'received'
  | 'parse_error'
  | 'permission_denied'
  | 'error'
  | 'unconfigured';

export interface PipelinePathDiagnostic {
  key: string;
  label: string;
  store: 'RTDB' | 'Firestore';
  path: string;
  state: PipelinePathState;
  updatedAtIso: string | null;
  detail: string;
}

export function parseCloudTimestampMs(raw: unknown): number | null {
  if (typeof raw === 'number' && Number.isFinite(raw) && raw > 0) {
    return raw;
  }
  if (raw && typeof raw === 'object') {
    const maybeToDate = raw as { toDate?: () => Date; seconds?: unknown; nanoseconds?: unknown };
    if (typeof maybeToDate.toDate === 'function') {
      const dt = maybeToDate.toDate();
      const ms = dt instanceof Date ? dt.getTime() : NaN;
      return Number.isFinite(ms) && ms > 0 ? ms : null;
    }
    if (typeof maybeToDate.seconds === 'number' && Number.isFinite(maybeToDate.seconds)) {
      const nanos =
        typeof maybeToDate.nanoseconds === 'number' && Number.isFinite(maybeToDate.nanoseconds)
          ? maybeToDate.nanoseconds
          : 0;
      const ms = Math.round(maybeToDate.seconds * 1000 + nanos / 1_000_000);
      return ms > 0 ? ms : null;
    }
  }
  if (typeof raw === 'string') {
    const trimmed = raw.trim();
    if (!trimmed) return null;
    if (/^\d+$/.test(trimmed)) {
      const num = Number(trimmed);
      return Number.isFinite(num) && num > 0 ? num : null;
    }
    const parsed = Date.parse(trimmed);
    return Number.isFinite(parsed) && parsed > 0 ? parsed : null;
  }
  return null;
}

export function parseCellVoltagesArray(raw: unknown): number[] {
  let rawItems: unknown[] = [];
  if (Array.isArray(raw)) {
    rawItems = raw;
  } else if (raw && typeof raw === 'object') {
    // RTDB frequently serializes contiguous numeric-keyed arrays as plain objects {"0":3.32,"1":3.33,...}
    const entries = Object.entries(raw as Record<string, unknown>)
      .map(([k, v]) => ({ idx: Number(k), val: v }))
      .filter((e) => Number.isInteger(e.idx) && e.idx >= 0 && e.idx < 64)
      .sort((a, b) => a.idx - b.idx);
    rawItems = entries.map((e) => e.val);
  }
  return rawItems
    .map((v) => Number(v))
    .filter((v) => Number.isFinite(v) && v > 0 && v <= 10);
}

export function buildRemoteTelemetryWithReason(
  deviceId: string,
  d: Record<string, unknown>,
  updatedAtIso: string
): { telemetry: BmsTelemetry | null; rejectionReason: string | null } {
  if (isDemoCloudRecord(d.sourceMode, d.deviceId ?? deviceId)) {
    return {
      telemetry: null,
      rejectionReason: `Blocked simulated/demo record (sourceMode=${String(d.sourceMode ?? 'unknown')}, deviceId=${String(d.deviceId ?? deviceId)})`,
    };
  }

  const cellVoltages = parseCellVoltagesArray(d.cellVoltagesV);
  if (cellVoltages.length === 0) {
    return {
      telemetry: null,
      rejectionReason: 'Telemetry payload is missing valid positive cellVoltagesV entries',
    };
  }

  const rawMax = Number(d.cellMaxV);
  const rawMin = Number(d.cellMinV);
  const rawAvg = Number(d.cellAvgV);
  const cellMaxV = Number.isFinite(rawMax) && rawMax > 0 ? rawMax : Math.max(...cellVoltages);
  const cellMinV = Number.isFinite(rawMin) && rawMin > 0 ? rawMin : Math.min(...cellVoltages);
  const cellAvgV =
    Number.isFinite(rawAvg) && rawAvg > 0
      ? rawAvg
      : cellVoltages.reduce((a, b) => a + b, 0) / cellVoltages.length;
  const rawDiff = Number(d.cellDiffMv);
  const cellDiffMv = Number.isFinite(rawDiff)
    ? rawDiff
    : Math.round((cellMaxV - cellMinV) * 1000);
  const balActive = Boolean(d.isBalancingActive);

  const cells = cellVoltages.map((v, i) => {
    const isHigh = Math.abs(v - cellMaxV) < 0.0005 && cellVoltages.length > 1;
    const isLow = Math.abs(v - cellMinV) < 0.0005 && cellVoltages.length > 1 && !isHigh;
    return {
      cellNumber: i + 1,
      voltageV: v,
      deltaFromAvgMv: Math.round((v - cellAvgV) * 1000),
      wireResistanceMOhm: null,
      isHighest: isHigh,
      isLowest: isLow,
      isBalancing: balActive && (isHigh || isLow),
      balanceDirection: balActive
        ? isHigh
          ? ('discharging' as const)
          : isLow
          ? ('charging' as const)
          : ('idle' as const)
        : ('idle' as const),
      status:
        v >= 3.65 || v <= 2.65
          ? ('critical' as const)
          : cellDiffMv > 50
          ? ('warning' as const)
          : ('nominal' as const),
      minRecordedV: v,
      maxRecordedV: v,
    };
  });

  const alarmCount = Number.isFinite(Number(d.alarmCount)) ? Number(d.alarmCount) : 0;
  const remainingAh = Number.isFinite(Number(d.remainingCapacityAh))
    ? Number(d.remainingCapacityAh)
    : 0;
  const rawSoc = Number(d.socPercent ?? 0);
  const socPercent = Number.isFinite(rawSoc) ? Math.max(0, Math.min(100, rawSoc)) : 0;
  const rawSohVal = d.sohPercent;
  const parsedSoh =
    typeof rawSohVal === 'number' && Number.isFinite(rawSohVal)
      ? rawSohVal
      : typeof rawSohVal === 'string' && rawSohVal.trim() !== '' && Number.isFinite(Number(rawSohVal))
      ? Number(rawSohVal)
      : null;
  const sohPercent =
    parsedSoh !== null && parsedSoh > 0 ? Math.max(0, Math.min(100, parsedSoh)) : null;
  const rawNominal = Number(d.nominalCapacityAh);
  const derivedNominalAh =
    Number.isFinite(rawNominal) && rawNominal > 0
      ? rawNominal
      : socPercent > 0 && remainingAh > 0
      ? Math.round((remainingAh / (socPercent / 100)) * 10) / 10
      : 0;

  const packVoltageV = Number.isFinite(Number(d.packVoltageV))
    ? Number(d.packVoltageV)
    : Number(cellVoltages.reduce((a, b) => a + b, 0).toFixed(3));
  const packCurrentA = Number.isFinite(Number(d.packCurrentA)) ? Number(d.packCurrentA) : 0;
  const packPowerW = Number.isFinite(Number(d.packPowerW))
    ? Number(d.packPowerW)
    : Number((packVoltageV * packCurrentA).toFixed(1));
  const temp2Raw = d.batteryTemp2C;
  const batteryTemp2C =
    typeof temp2Raw === 'number' && Number.isFinite(temp2Raw) ? temp2Raw : null;
  const cycleCount = parseValidatedCycleCount(d.cycleCount);

  return {
    telemetry: {
      sourceMode: 'hardware_ble',
      deviceId: sanitizeFirestoreId(String(d.deviceId || deviceId)),
      socPercent,
      sohPercent,
      packVoltageV,
      packCurrentA,
      packPowerW,
      remainingCapacityAh: remainingAh,
      nominalCapacityAh: derivedNominalAh,
      cycleCount,
      cycleCapacityAh: 0,
      mosfetTempC: Number.isFinite(Number(d.mosfetTempC)) ? Number(d.mosfetTempC) : 0,
      batteryTemp1C: Number.isFinite(Number(d.batteryTemp1C)) ? Number(d.batteryTemp1C) : 0,
      batteryTemp2C,
      cellCount: cellVoltages.length,
      cells,
      cellAvgV,
      cellMaxV,
      cellMinV,
      cellDiffMv,
      balancingCurrentA: Number.isFinite(Number(d.balancingCurrentA))
        ? Number(d.balancingCurrentA)
        : 0,
      chargeMosfetOn: Boolean(d.chargeMosfetOn),
      dischargeMosfetOn: Boolean(d.dischargeMosfetOn),
      balancerEnabled: Boolean(d.balancerEnabled),
      isBalancingActive: balActive,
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
        cellImbalanceWarning: cellDiffMv > 50,
        wireResistanceWarning: false,
        activeMessages: alarmCount > 0 ? [`${alarmCount} BMS protection flag(s) active`] : [],
      },
      timestampIso: updatedAtIso,
    },
    rejectionReason: null,
  };
}

function buildRemoteTelemetry(
  deviceId: string,
  d: Record<string, unknown>,
  updatedAtIso: string
): BmsTelemetry | null {
  return buildRemoteTelemetryWithReason(deviceId, d, updatedAtIso).telemetry;
}

export function enrichTelemetryWithMeta(
  telemetry: BmsTelemetry,
  meta?: { nominalCapacityAh?: number; cellCount?: number } | null
): BmsTelemetry {
  const metaNominal =
    meta?.nominalCapacityAh && Number.isFinite(meta.nominalCapacityAh) && meta.nominalCapacityAh > 0
      ? meta.nominalCapacityAh
      : 0;
  const effectiveNominal = metaNominal > 0 ? metaNominal : telemetry.nominalCapacityAh;
  if (effectiveNominal === telemetry.nominalCapacityAh) {
    return telemetry;
  }
  return {
    ...telemetry,
    nominalCapacityAh: effectiveNominal,
  };
}

export function subscribeToRemoteLatestTelemetry(
  rawDeviceId: string,
  onRemoteTelemetry: (snapshot: RemoteTelemetrySnapshot) => void,
  onDeviceMeta?: (meta: RemoteDeviceMeta) => void,
  onGatewayStatus?: (status: RemoteGatewayStatusSnapshot) => void,
  onError?: (err: Error) => void,
  onDiagnostic?: (diag: PipelinePathDiagnostic) => void,
  options?: { disableRtdb?: boolean }
): () => void {
  try {
    requireVerifiedWebUid();
  } catch (err) {
    onError?.(err instanceof Error ? err : new Error(String(err)));
    return () => undefined;
  }
  const deviceId = sanitizeFirestoreId(rawDeviceId);
  if (isDemoCloudRecord(undefined, deviceId)) {
    return () => undefined;
  }

  const cachedMeta = deviceMetaCache.get(deviceId)?.meta;
  let latestAcceptedMs: number | null = null;
  let latestStatusAcceptedMs: number | null = null;
  let latestMeta: RemoteDeviceMeta = cachedMeta ? { ...cachedMeta, deviceId } : { deviceId };

  if (cachedMeta && onDeviceMeta) {
    queueMicrotask(() => onDeviceMeta({ ...cachedMeta, deviceId }));
  }

  const emitDiag = (
    key: string,
    label: string,
    store: 'RTDB' | 'Firestore',
    path: string,
    state: PipelinePathState,
    detail: string,
    updatedAtIso: string | null = null
  ) => {
    onDiagnostic?.({
      key,
      label,
      store,
      path,
      state,
      updatedAtIso,
      detail,
    });
  };

  const emitMergedMeta = (patch: Partial<RemoteDeviceMeta>) => {
    latestMeta = { ...latestMeta, ...patch, deviceId };
    deviceMetaCache.set(deviceId, { meta: latestMeta, fetchedAtMs: Date.now() });
    onDeviceMeta?.(latestMeta);
  };

  const emitStatusIfNewer = (updatedAtMs: number, status: RemoteGatewayStatusSnapshot) => {
    if (!onGatewayStatus) return;
    if (!shouldAcceptRemotePacket(latestStatusAcceptedMs, updatedAtMs)) return;
    latestStatusAcceptedMs = updatedAtMs;
    onGatewayStatus(status);
  };

  const computeCloudDeliveryMs = (packetServerMs: number, fromCache: boolean): number | null => {
    if (fromCache) return null;
    const estServerNowMs = Date.now() + getRtdbServerTimeOffsetMs();
    const delta = Math.max(1, Math.round(estServerNowMs - packetServerMs));
    // Old stored snapshots from previous sessions (>60s) reflect packet age, not live delivery latency
    return delta <= 60_000 ? delta : null;
  };

  const telemetryPath = `devices/${deviceId}/telemetry/latest`;
  const devicePath = `devices/${deviceId}`;
  const rtdbMetaPath = `devices/${deviceId}/meta`;
  const statusPath = `devices/${deviceId}/status/gateway`;
  const connPath = `devices/${deviceId}/connection/ble`;

  const useRtdbPrimary = Boolean(rtdb) && !options?.disableRtdb;

  let unsubFirestore: () => void = () => undefined;
  let unsubDeviceDoc: (() => void) | null = null;
  let unsubConnDoc: (() => void) | null = null;
  let unsubStatusDoc: (() => void) | null = null;

  if (useRtdbPrimary) {
    recordFirestoreReadAvoided('metadata', 'rtdb_primary_telemetry_stream', 4);
    emitDiag(
      'fs_telemetry_latest',
      'Firestore Telemetry',
      'Firestore',
      telemetryPath,
      'idle',
      'Offloaded to RTDB primary stream (0 Firestore reads)'
    );
    if (onDeviceMeta) {
      emitDiag(
        'fs_device_doc',
        'Firestore Device Meta',
        'Firestore',
        devicePath,
        'idle',
        'Served via RTDB meta stream & session cache (0 Firestore reads)'
      );
      emitDiag(
        'fs_connection_ble',
        'Firestore BLE Link Meta',
        'Firestore',
        connPath,
        'idle',
        'Offloaded to RTDB gateway stream (0 Firestore reads)'
      );
    }
    if (onGatewayStatus) {
      emitDiag(
        'fs_status_gateway',
        'Firestore Gateway Status',
        'Firestore',
        statusPath,
        'idle',
        'Offloaded to RTDB primary gateway status stream (0 Firestore reads)'
      );
    }
  } else if (isFirestoreInQuotaCooldown().inCooldown) {
    recordFirestoreReadAvoided('metadata', 'quota_cooldown_fallback_listeners', 4);
    emitDiag(
      'fs_telemetry_latest',
      'Firestore Telemetry',
      'Firestore',
      telemetryPath,
      'error',
      'Firestore in quota cooldown; fallback listeners paused cleanly.'
    );
  } else {
    emitDiag('fs_telemetry_latest', 'Firestore Telemetry', 'Firestore', telemetryPath, 'listening', 'Subscribed to onSnapshot (fallback mode)');
    if (onDeviceMeta) {
      emitDiag('fs_device_doc', 'Firestore Device Meta', 'Firestore', devicePath, 'listening', 'Subscribed to onSnapshot (fallback mode)');
      emitDiag('fs_connection_ble', 'Firestore BLE Link Meta', 'Firestore', connPath, 'listening', 'Subscribed to onSnapshot (fallback mode)');
    }
    if (onGatewayStatus) {
      emitDiag('fs_status_gateway', 'Firestore Gateway Status', 'Firestore', statusPath, 'listening', 'Subscribed to onSnapshot (fallback mode)');
    }

    const telKey = `fs_tel_latest:${deviceId}`;
    registerFirestoreListener(telKey, telemetryPath);
    let telDisposed = false;
    const rawUnsubTel = onSnapshot(
      doc(db, 'devices', deviceId, 'telemetry', 'latest'),
      (snap) => {
        if (telDisposed || snap.metadata.hasPendingWrites) return;
        recordFirestoreListenerEvent(telKey);
        recordFirestoreRead('metadata', telemetryPath);
        recordFirestoreSuccess();
        if (!snap.exists()) {
          emitDiag(
            'fs_telemetry_latest',
            'Firestore Telemetry',
            'Firestore',
            telemetryPath,
            'empty',
            'Document does not exist yet — waiting for Android gateway telemetry/latest write'
          );
          return;
        }
        const d = snap.data() as Record<string, unknown>;
        const updatedAtMs = parseCloudTimestampMs(d.updatedAt);
        if (updatedAtMs === null) {
          emitDiag(
            'fs_telemetry_latest',
            'Firestore Telemetry',
            'Firestore',
            telemetryPath,
            'parse_error',
            `Document exists cleanly in Firestore but updatedAt (${typeof d.updatedAt}) could not be parsed`
          );
          return;
        }
        const updatedAtIso = new Date(updatedAtMs).toISOString();
        const { telemetry, rejectionReason } = buildRemoteTelemetryWithReason(deviceId, d, updatedAtIso);
        if (!telemetry) {
          emitDiag(
            'fs_telemetry_latest',
            'Firestore Telemetry',
            'Firestore',
            telemetryPath,
            'parse_error',
            rejectionReason || 'Invalid Firestore telemetry payload',
            updatedAtIso
          );
          return;
        }
        const fromCache = Boolean(snap.metadata.fromCache);
        emitDiag(
          'fs_telemetry_latest',
          'Firestore Telemetry',
          'Firestore',
          telemetryPath,
          'received',
          `SOC ${telemetry.socPercent}% · ${telemetry.packVoltageV.toFixed(2)}V · ${telemetry.cellCount}S (${fromCache ? 'cache' : 'server'})`,
          updatedAtIso
        );
        if (!shouldAcceptRemotePacket(latestAcceptedMs, updatedAtMs)) return;

        latestAcceptedMs = updatedAtMs;
        onRemoteTelemetry({
          telemetry,
          updatedAtIso,
          updatedAtMs,
          deliverySource: 'firestore_onSnapshot',
          cloudDeliveryMs: computeCloudDeliveryMs(updatedAtMs, fromCache),
          fromCache,
        });
      },
      (error) => {
        if (telDisposed) return;
        const msg = error instanceof Error ? error.message : String(error);
        emitDiag(
          'fs_telemetry_latest',
          'Firestore Telemetry',
          'Firestore',
          telemetryPath,
          isPermissionDeniedError(error) ? 'permission_denied' : 'error',
          msg
        );
        reportListenerError('firestore', OperationType.GET, telemetryPath, error, onError);
      }
    );
    unsubFirestore = () => {
      telDisposed = true;
      rawUnsubTel();
      unregisterFirestoreListener(telKey);
    };

    if (onDeviceMeta) {
      const devKey = `fs_device_doc:${deviceId}`;
      registerFirestoreListener(devKey, devicePath);
      let devDisposed = false;
      const rawUnsubDev = onSnapshot(
        doc(db, 'devices', deviceId),
        (snap) => {
          if (devDisposed) return;
          recordFirestoreListenerEvent(devKey);
          recordFirestoreRead('metadata', devicePath);
          recordFirestoreSuccess();
          if (!snap.exists()) {
            emitDiag(
              'fs_device_doc',
              'Firestore Device Meta',
              'Firestore',
              devicePath,
              'empty',
              'Document devices/{deviceId} missing'
            );
            return;
          }
          const d = snap.data() as Record<string, unknown>;
          if (isDemoCloudRecord(d.sourceMode, d.deviceId ?? deviceId)) return;
          const updatedAtMs = parseCloudTimestampMs(d.updatedAt);
          const updatedAtIso = updatedAtMs ? new Date(updatedAtMs).toISOString() : null;
          emitDiag(
            'fs_device_doc',
            'Firestore Device Meta',
            'Firestore',
            devicePath,
            'received',
            `${String(d.deviceName || deviceId)} · ${String(d.cellCount ?? '--')}S · ${String(d.nominalCapacityAh ?? '--')}Ah`,
            updatedAtIso
          );
          emitMergedMeta({
            deviceName: typeof d.deviceName === 'string' ? d.deviceName : undefined,
            hardwareVersion: typeof d.hardwareVersion === 'string' ? d.hardwareVersion : undefined,
            softwareVersion: typeof d.softwareVersion === 'string' ? d.softwareVersion : undefined,
            uart1Protocol: typeof d.uart1Protocol === 'string' ? d.uart1Protocol : undefined,
            nominalCapacityAh:
              typeof d.nominalCapacityAh === 'number' && Number.isFinite(d.nominalCapacityAh)
                ? d.nominalCapacityAh
                : undefined,
            cellCount:
              typeof d.cellCount === 'number' && Number.isFinite(d.cellCount)
                ? d.cellCount
                : undefined,
            chemistry:
              typeof d.chemistry === 'string' && ['LFP', 'NCM', 'LTO'].includes(d.chemistry)
                ? (d.chemistry as 'LFP' | 'NCM' | 'LTO')
                : undefined,
          });
        },
        (error) => {
          if (devDisposed) return;
          const msg = error instanceof Error ? error.message : String(error);
          emitDiag(
            'fs_device_doc',
            'Firestore Device Meta',
            'Firestore',
            devicePath,
            isPermissionDeniedError(error) ? 'permission_denied' : 'error',
            msg
          );
          reportListenerError('firestore', OperationType.GET, devicePath, error, onError);
        }
      );
      unsubDeviceDoc = () => {
        devDisposed = true;
        rawUnsubDev();
        unregisterFirestoreListener(devKey);
      };

      const connKey = `fs_connection_ble:${deviceId}`;
      registerFirestoreListener(connKey, connPath);
      let connDisposed = false;
      const rawUnsubConn = onSnapshot(
        doc(db, 'devices', deviceId, 'connection', 'ble'),
        (snap) => {
          if (connDisposed || snap.metadata.hasPendingWrites) return;
          recordFirestoreListenerEvent(connKey);
          recordFirestoreRead('metadata', connPath);
          recordFirestoreSuccess();
          if (!snap.exists()) {
            emitDiag(
              'fs_connection_ble',
              'Firestore BLE Link Meta',
              'Firestore',
              connPath,
              'empty',
              'Document connection/ble missing'
            );
            return;
          }
          const d = snap.data() as Record<string, unknown>;
          const rawVariant = typeof d.protocolVariant === 'string' ? d.protocolVariant : undefined;
          const protocolVariant =
            rawVariant === 'JK02_24S' || rawVariant === 'JK02_32S' ? rawVariant : undefined;
          const uptimeFormatted =
            typeof d.uptimeFormatted === 'string' && d.uptimeFormatted.trim()
              ? d.uptimeFormatted.trim()
              : undefined;
          const updatedAtMs = parseCloudTimestampMs(d.updatedAt);
          emitDiag(
            'fs_connection_ble',
            'Firestore BLE Link Meta',
            'Firestore',
            connPath,
            'received',
            `${protocolVariant ?? 'JK02'} · Uptime ${uptimeFormatted ?? '--'}`,
            updatedAtMs ? new Date(updatedAtMs).toISOString() : null
          );
          emitMergedMeta({ protocolVariant, uptimeFormatted });
        },
        (error) => {
          if (connDisposed) return;
          const msg = error instanceof Error ? error.message : String(error);
          emitDiag(
            'fs_connection_ble',
            'Firestore BLE Link Meta',
            'Firestore',
            connPath,
            isPermissionDeniedError(error) ? 'permission_denied' : 'error',
            msg
          );
          if (isPermissionDeniedError(error)) {
            reportListenerError('firestore', OperationType.GET, connPath, error, onError);
          }
        }
      );
      unsubConnDoc = () => {
        connDisposed = true;
        rawUnsubConn();
        unregisterFirestoreListener(connKey);
      };
    }

    if (onGatewayStatus) {
      const statusKey = `fs_status_gateway:${deviceId}`;
      registerFirestoreListener(statusKey, statusPath);
      let statusDisposed = false;
      const rawUnsubStatus = onSnapshot(
        doc(db, 'devices', deviceId, 'status', 'gateway'),
        (snap) => {
          if (statusDisposed || snap.metadata.hasPendingWrites) return;
          recordFirestoreListenerEvent(statusKey);
          recordFirestoreRead('metadata', statusPath);
          recordFirestoreSuccess();
          if (!snap.exists()) {
            emitDiag(
              'fs_status_gateway',
              'Firestore Gateway Status',
              'Firestore',
              statusPath,
              'empty',
              'Document status/gateway missing'
            );
            return;
          }
          const d = snap.data() as Record<string, unknown>;
          const updatedAtMs = parseCloudTimestampMs(d.updatedAt);
          if (updatedAtMs === null) {
            emitDiag(
              'fs_status_gateway',
              'Firestore Gateway Status',
              'Firestore',
              statusPath,
              'parse_error',
              'status/gateway updatedAt is missing or invalid'
            );
            return;
          }
          const updatedAtIso = new Date(updatedAtMs).toISOString();
          const bleState = String(d.bleState ?? 'disconnected').trim().toLowerCase() || 'disconnected';
          const gatewayOnline = parseStrictBoolean(d.gatewayOnline);
          emitDiag(
            'fs_status_gateway',
            'Firestore Gateway Status',
            'Firestore',
            statusPath,
            'received',
            `gatewayOnline=${gatewayOnline}, bleState=${bleState}`,
            updatedAtIso
          );
          emitStatusIfNewer(updatedAtMs, {
            bleState,
            gatewayOnline,
            samplingHz: typeof d.samplingHz === 'number' && Number.isFinite(d.samplingHz) ? d.samplingHz : null,
            updatedAtIso,
            updatedAtMs,
            source: 'firestore_onSnapshot',
          });
        },
        (error) => {
          if (statusDisposed) return;
          const msg = error instanceof Error ? error.message : String(error);
          emitDiag(
            'fs_status_gateway',
            'Firestore Gateway Status',
            'Firestore',
            statusPath,
            isPermissionDeniedError(error) ? 'permission_denied' : 'error',
            msg
          );
          reportListenerError('firestore', OperationType.GET, statusPath, error, onError);
        }
      );
      unsubStatusDoc = () => {
        statusDisposed = true;
        rawUnsubStatus();
        unregisterFirestoreListener(statusKey);
      };
    }
  }

  let unsubRtdb: (() => void) | null = null;
  let unsubRtdbStatus: (() => void) | null = null;
  let unsubRtdbMeta: (() => void) | null = null;
  if (options?.disableRtdb) {
    const fallbackNote =
      'RTDB skipped (Firestore-only fallback active while RTDB ownerUid returns PERMISSION_DENIED). Publish database.rules.json to restore live RTDB stream.';
    emitDiag('rtdb_telemetry_latest', 'RTDB Telemetry', 'RTDB', telemetryPath, 'permission_denied', fallbackNote);
    if (onGatewayStatus) {
      emitDiag('rtdb_status_gateway', 'RTDB Gateway Status', 'RTDB', statusPath, 'permission_denied', fallbackNote);
    }
    if (onDeviceMeta) {
      emitDiag('rtdb_device_meta', 'RTDB Device Meta', 'RTDB', rtdbMetaPath, 'permission_denied', fallbackNote);
    }
  } else if (rtdb) {
    emitDiag('rtdb_telemetry_latest', 'RTDB Telemetry', 'RTDB', telemetryPath, 'listening', 'Subscribed to shared RTDB onValue');
    if (onGatewayStatus) {
      emitDiag('rtdb_status_gateway', 'RTDB Gateway Status', 'RTDB', statusPath, 'listening', 'Subscribed to shared RTDB onValue');
    }
    if (onDeviceMeta) {
      emitDiag('rtdb_device_meta', 'RTDB Device Meta', 'RTDB', rtdbMetaPath, 'listening', 'Subscribed to shared RTDB onValue');
    }

    unsubRtdb = attachResilientRtdbListener({
      path: telemetryPath,
      deviceId,
      onData: (snapshot) => {
        const d = snapshot.val() as Record<string, unknown> | null;
        if (!d) {
          emitDiag(
            'rtdb_telemetry_latest',
            'RTDB Telemetry',
            'RTDB',
            telemetryPath,
            'empty',
            'RTDB path is empty (no telemetry/latest node written yet)'
          );
          return;
        }
        const updatedAtMs = parseCloudTimestampMs(d.updatedAt);
        if (updatedAtMs === null) {
          emitDiag(
            'rtdb_telemetry_latest',
            'RTDB Telemetry',
            'RTDB',
            telemetryPath,
            'parse_error',
            `RTDB telemetry/latest updatedAt (${typeof d.updatedAt}) is invalid`
          );
          return;
        }
        const updatedAtIso = new Date(updatedAtMs).toISOString();
        const { telemetry, rejectionReason } = buildRemoteTelemetryWithReason(deviceId, d, updatedAtIso);
        if (!telemetry) {
          emitDiag(
            'rtdb_telemetry_latest',
            'RTDB Telemetry',
            'RTDB',
            telemetryPath,
            'parse_error',
            rejectionReason || 'Invalid RTDB telemetry payload',
            updatedAtIso
          );
          return;
        }
        emitDiag(
          'rtdb_telemetry_latest',
          'RTDB Telemetry',
          'RTDB',
          telemetryPath,
          'received',
          `SOC ${telemetry.socPercent}% · ${telemetry.packVoltageV.toFixed(2)}V · ${telemetry.cellCount}S`,
          updatedAtIso
        );
        if (!shouldAcceptRemotePacket(latestAcceptedMs, updatedAtMs)) return;

        latestAcceptedMs = updatedAtMs;
        onRemoteTelemetry({
          telemetry,
          updatedAtIso,
          updatedAtMs,
          deliverySource: 'rtdb_onValue',
          cloudDeliveryMs: computeCloudDeliveryMs(updatedAtMs, false),
          fromCache: false,
        });
      },
      onDenied: (msg) => {
        emitDiag(
          'rtdb_telemetry_latest',
          'RTDB Telemetry',
          'RTDB',
          telemetryPath,
          'permission_denied',
          msg
        );
        onError?.(new Error(msg));
      },
      onOtherError: (error) => {
        const msg = error instanceof Error ? error.message : String(error);
        emitDiag(
          'rtdb_telemetry_latest',
          'RTDB Telemetry',
          'RTDB',
          telemetryPath,
          'error',
          msg
        );
        reportListenerError('rtdb', OperationType.GET, telemetryPath, error, onError);
      },
    });

    if (onGatewayStatus) {
      unsubRtdbStatus = attachResilientRtdbListener({
        path: statusPath,
        deviceId,
        onData: (snapshot) => {
          const d = snapshot.val() as Record<string, unknown> | null;
          if (!d) {
            emitDiag(
              'rtdb_status_gateway',
              'RTDB Gateway Status',
              'RTDB',
              statusPath,
              'empty',
              'RTDB status/gateway path is empty'
            );
            return;
          }
          const updatedAtMs = parseCloudTimestampMs(d.updatedAt);
          if (updatedAtMs === null) {
            emitDiag(
              'rtdb_status_gateway',
              'RTDB Gateway Status',
              'RTDB',
              statusPath,
              'parse_error',
              'RTDB status/gateway updatedAt is invalid'
            );
            return;
          }
          const updatedAtIso = new Date(updatedAtMs).toISOString();
          const bleState = String(d.bleState ?? 'disconnected').trim().toLowerCase() || 'disconnected';
          const gatewayOnline = parseStrictBoolean(d.gatewayOnline);
          emitDiag(
            'rtdb_status_gateway',
            'RTDB Gateway Status',
            'RTDB',
            statusPath,
            'received',
            `gatewayOnline=${gatewayOnline}, bleState=${bleState}`,
            updatedAtIso
          );
          emitStatusIfNewer(updatedAtMs, {
            bleState,
            gatewayOnline,
            samplingHz: typeof d.samplingHz === 'number' && Number.isFinite(d.samplingHz) ? d.samplingHz : null,
            updatedAtIso,
            updatedAtMs,
            source: 'rtdb_onValue',
          });
        },
        onDenied: (msg) => {
          emitDiag(
            'rtdb_status_gateway',
            'RTDB Gateway Status',
            'RTDB',
            statusPath,
            'permission_denied',
            msg
          );
          onError?.(new Error(msg));
        },
        onOtherError: (error) => {
          const msg = error instanceof Error ? error.message : String(error);
          emitDiag(
            'rtdb_status_gateway',
            'RTDB Gateway Status',
            'RTDB',
            statusPath,
            'error',
            msg
          );
          reportListenerError('rtdb', OperationType.GET, statusPath, error, onError);
        },
      });
    }

    if (onDeviceMeta) {
      unsubRtdbMeta = attachResilientRtdbListener({
        path: rtdbMetaPath,
        deviceId,
        onData: (snapshot) => {
          const d = snapshot.val() as Record<string, unknown> | null;
          if (!d) {
            emitDiag(
              'rtdb_device_meta',
              'RTDB Device Meta',
              'RTDB',
              rtdbMetaPath,
              'empty',
              'RTDB meta path is empty'
            );
            return;
          }
          const updatedAtMs = parseCloudTimestampMs(d.updatedAt);
          emitDiag(
            'rtdb_device_meta',
            'RTDB Device Meta',
            'RTDB',
            rtdbMetaPath,
            'received',
            `${String(d.deviceName || deviceId)} · ${String(d.cellCount ?? '--')}S · ${String(d.nominalCapacityAh ?? '--')}Ah`,
            updatedAtMs ? new Date(updatedAtMs).toISOString() : null
          );
          const chem =
            typeof d.chemistry === 'string' && ['LFP', 'NCM', 'LTO'].includes(d.chemistry.toUpperCase())
              ? (d.chemistry.toUpperCase() as 'LFP' | 'NCM' | 'LTO')
              : undefined;
          emitMergedMeta({
            deviceName: typeof d.deviceName === 'string' ? d.deviceName : undefined,
            nominalCapacityAh:
              typeof d.nominalCapacityAh === 'number' && Number.isFinite(d.nominalCapacityAh)
                ? d.nominalCapacityAh
                : undefined,
            cellCount:
              typeof d.cellCount === 'number' && Number.isFinite(d.cellCount)
                ? d.cellCount
                : undefined,
            chemistry: chem,
          });
        },
        onDenied: (msg) => {
          emitDiag(
            'rtdb_device_meta',
            'RTDB Device Meta',
            'RTDB',
            rtdbMetaPath,
            'permission_denied',
            msg
          );
        },
        onOtherError: (error) => {
          const msg = error instanceof Error ? error.message : String(error);
          emitDiag(
            'rtdb_device_meta',
            'RTDB Device Meta',
            'RTDB',
            rtdbMetaPath,
            'error',
            msg
          );
        },
      });
    }
  } else {
    emitDiag('rtdb_telemetry_latest', 'RTDB Telemetry', 'RTDB', telemetryPath, 'unconfigured', 'RTDB URL not configured');
  }

  return () => {
    unsubFirestore();
    unsubDeviceDoc?.();
    unsubConnDoc?.();
    unsubStatusDoc?.();
    unsubRtdb?.();
    unsubRtdbStatus?.();
    unsubRtdbMeta?.();
  };
}

export interface PaginatedTelemetryHistoryResult {
  points: HistoryPoint[];
  hasMore: boolean;
  fromCache: boolean;
  quotaLimited: boolean;
  errorMessage: string | null;
}

const HISTORY_CACHE_TTL_MS = 5 * 60_000;

export async function fetchPaginatedTelemetryHistory(
  uid: string,
  rawDeviceId: string,
  options: { pageSize?: number; forceRefresh?: boolean; loadOlder?: boolean } = {}
): Promise<PaginatedTelemetryHistoryResult> {
  if (!uid) {
    return { points: [], hasMore: false, fromCache: false, quotaLimited: false, errorMessage: null };
  }
  requireVerifiedWebUid(uid);
  const deviceId = sanitizeFirestoreId(rawDeviceId);
  if (!rawDeviceId.trim() || isDemoCloudRecord(undefined, deviceId)) {
    return { points: [], hasMore: false, fromCache: false, quotaLimited: false, errorMessage: null };
  }
  const cacheKey = `${uid}:${deviceId}`;
  const cached = historyCache.get(cacheKey);
  const pageSize = Math.min(60, Math.max(10, Math.trunc(options.pageSize ?? 40)));

  if (
    !options.forceRefresh &&
    !options.loadOlder &&
    cached &&
    Date.now() - cached.fetchedAtMs < HISTORY_CACHE_TTL_MS
  ) {
    recordFirestoreReadAvoided('history', 'session_history_cache');
    return {
      points: cached.points,
      hasMore: cached.hasMore,
      fromCache: true,
      quotaLimited: false,
      errorMessage: null,
    };
  }

  if (isFirestoreInQuotaCooldown().inCooldown) {
    recordFirestoreReadAvoided('history', 'quota_cooldown_history');
    return {
      points: cached?.points ?? [],
      hasMore: cached?.hasMore ?? false,
      fromCache: Boolean(cached),
      quotaLimited: true,
      errorMessage: 'Firestore is temporarily in quota cooldown. Showing cached history only.',
    };
  }

  const path = `devices/${deviceId}/telemetry`;
  const cursorDoc = options.loadOlder ? cached?.lastDoc ?? null : null;

  try {
    let snap;
    try {
      const orderedQ = cursorDoc
        ? query(
            collection(db, 'devices', deviceId, 'telemetry'),
            where('ownerUid', '==', uid),
            orderBy('updatedAt', 'desc'),
            startAfter(cursorDoc),
            limit(pageSize)
          )
        : query(
            collection(db, 'devices', deviceId, 'telemetry'),
            where('ownerUid', '==', uid),
            orderBy('updatedAt', 'desc'),
            limit(pageSize)
          );
      recordFirestoreRead('history', `${path} (limit=${pageSize})`);
      snap = await getDocs(orderedQ);
      recordFirestoreSuccess();
    } catch (orderedErr) {
      const errCode =
        orderedErr && typeof orderedErr === 'object' && 'code' in orderedErr
          ? String((orderedErr as { code?: unknown }).code ?? '').toLowerCase()
          : '';
      // Only fall back to unordered bounded query when composite index is missing ('failed-precondition').
      // Never retry on quota exhaustion ('resource-exhausted') or permission denial.
      if (!errCode.includes('failed-precondition') || cursorDoc) {
        throw orderedErr;
      }
      const unorderedQ = query(
        collection(db, 'devices', deviceId, 'telemetry'),
        where('ownerUid', '==', uid),
        limit(pageSize)
      );
      recordFirestoreRead('history', `${path} (unordered fallback limit=${pageSize})`);
      snap = await getDocs(unorderedQ);
      recordFirestoreSuccess();
    }

    const byIso = new Map<string, HistoryPoint>();
    if (options.loadOlder && cached) {
      for (const pt of cached.points) {
        byIso.set(pt.timestampIso, pt);
      }
    }

    for (const docSnap of snap.docs) {
      if (docSnap.id === 'latest') continue;
      const d = docSnap.data() as Record<string, unknown>;
      const updatedAtMs = parseCloudTimestampMs(d.updatedAt);
      if (updatedAtMs === null) continue;
      const updatedAtIso = new Date(updatedAtMs).toISOString();
      const telemetry = buildRemoteTelemetry(deviceId, d, updatedAtIso);
      if (!telemetry) continue;

      byIso.set(updatedAtIso, {
        timestampMs: updatedAtMs,
        timestampIso: updatedAtIso,
        packVoltageV: telemetry.packVoltageV,
        packCurrentA: telemetry.packCurrentA,
        packPowerW: telemetry.packPowerW,
        socPercent: telemetry.socPercent,
        remainingCapacityAh: telemetry.remainingCapacityAh,
        cellMinV: telemetry.cellMinV,
        cellMaxV: telemetry.cellMaxV,
        cellDiffMv: telemetry.cellDiffMv,
        batteryTempC: telemetry.batteryTemp1C,
        mosfetTempC: telemetry.mosfetTempC,
        balancingActive: telemetry.isBalancingActive,
        alarmCount: Number(d.alarmCount ?? 0),
        cellVoltagesV: telemetry.cells.map((c) => c.voltageV),
      });
    }

    const sortedPoints = Array.from(byIso.values()).sort((a, b) => a.timestampMs - b.timestampMs);
    const lastDoc = snap.docs.length > 0 ? snap.docs[snap.docs.length - 1] : cached?.lastDoc ?? null;
    const hasMore = snap.docs.length >= pageSize;
    historyCache.set(cacheKey, {
      points: sortedPoints,
      lastDoc,
      hasMore,
      fetchedAtMs: Date.now(),
    });

    return {
      points: sortedPoints,
      hasMore,
      fromCache: false,
      quotaLimited: false,
      errorMessage: null,
    };
  } catch (error) {
    if (recordFirestoreError(error, path)) {
      return {
        points: cached?.points ?? [],
        hasMore: cached?.hasMore ?? false,
        fromCache: Boolean(cached),
        quotaLimited: true,
        errorMessage: 'Daily Firestore read quota reached. Historical telemetry will resume automatically after reset.',
      };
    }
    handleFirestoreError(error, OperationType.LIST, path);
  }
}

export async function fetchRecentTelemetryHistory(
  uid: string,
  rawDeviceId: string,
  maxItems = 40
): Promise<HistoryPoint[]> {
  const res = await fetchPaginatedTelemetryHistory(uid, rawDeviceId, {
    pageSize: Math.min(60, Math.max(10, maxItems)),
    forceRefresh: false,
    loadOlder: false,
  });
  return res.points.slice(-Math.max(1, maxItems));
}

export interface RemoteConfigurationSnapshot {
  deviceId: string;
  chemistry: BatteryChemistry;
  cellCount: number;
  nominalCapacityAh: number;
  parameters: Record<string, string | number | boolean>;
  updatedAtIso: string;
  updatedAtMs: number;
}

export function parseRemoteConfigRecordWithReason(
  deviceId: string,
  d: Record<string, unknown>,
  updatedAtMs: number
): { config: RemoteConfigurationSnapshot | null; rejectionReason: string | null } {
  if (isDemoCloudRecord(d.sourceMode, d.deviceId ?? deviceId)) {
    return { config: null, rejectionReason: 'Blocked simulated/demo configuration record' };
  }
  const rawParams = d.parameters;
  if (!rawParams || typeof rawParams !== 'object' || Array.isArray(rawParams)) {
    return { config: null, rejectionReason: 'Configuration payload is missing parameters map' };
  }
  const cleanParams: Record<string, string | number | boolean> = {};
  for (const [k, v] of Object.entries(rawParams as Record<string, unknown>)) {
    if (typeof v === 'string' || typeof v === 'number' || typeof v === 'boolean') {
      cleanParams[k] = v;
    }
  }
  const rawChem = typeof d.chemistry === 'string' ? d.chemistry.toUpperCase() : 'LFP';
  const chemistry: BatteryChemistry =
    rawChem === 'NCM' || rawChem === 'LTO' ? rawChem : 'LFP';
  const rawCellCount = Number(d.cellCount ?? cleanParams.cell_count ?? 8);
  const rawNominalAh = Number(d.nominalCapacityAh ?? cleanParams.battery_capacity ?? 100);
  return {
    config: {
      deviceId: sanitizeFirestoreId(String(d.deviceId || deviceId)),
      chemistry,
      cellCount: Number.isFinite(rawCellCount) ? Math.max(1, Math.min(32, rawCellCount)) : 8,
      nominalCapacityAh: Number.isFinite(rawNominalAh)
        ? Math.max(1, Math.min(5000, rawNominalAh))
        : 100,
      parameters: cleanParams,
      updatedAtIso: new Date(updatedAtMs).toISOString(),
      updatedAtMs,
    },
    rejectionReason: null,
  };
}

export function subscribeToRemoteConfiguration(
  rawDeviceId: string,
  onConfig: (config: RemoteConfigurationSnapshot) => void,
  onError?: (err: Error) => void,
  onDiagnostic?: (diag: PipelinePathDiagnostic) => void,
  options?: { disableRtdb?: boolean }
): () => void {
  try {
    requireVerifiedWebUid();
  } catch (err) {
    onError?.(err instanceof Error ? err : new Error(String(err)));
    return () => undefined;
  }
  const deviceId = sanitizeFirestoreId(rawDeviceId);
  if (!deviceId || isDemoCloudRecord(undefined, deviceId)) {
    return () => undefined;
  }

  let latestAcceptedMs: number | null = null;
  const configPath = `devices/${deviceId}/configuration/active`;

  const emitConfigDiag = (
    key: string,
    store: 'RTDB' | 'Firestore',
    state: PipelinePathState,
    detail: string,
    updatedAtIso: string | null = null
  ) => {
    onDiagnostic?.({
      key,
      label: `${store} BMS Configuration`,
      store,
      path: configPath,
      state,
      updatedAtIso,
      detail,
    });
  };

  const useRtdbPrimary = Boolean(rtdb) && !options?.disableRtdb;
  let unsubFs: () => void = () => undefined;

  if (useRtdbPrimary) {
    recordFirestoreReadAvoided('configuration', 'rtdb_primary_config_stream');
    emitConfigDiag(
      'fs_configuration_active',
      'Firestore',
      'idle',
      'Offloaded to RTDB primary configuration/active stream (0 Firestore reads)'
    );
  } else if (isFirestoreInQuotaCooldown().inCooldown) {
    recordFirestoreReadAvoided('configuration', 'quota_cooldown_config_listener');
    emitConfigDiag(
      'fs_configuration_active',
      'Firestore',
      'error',
      'Firestore in quota cooldown; configuration fallback paused.'
    );
  } else {
    emitConfigDiag('fs_configuration_active', 'Firestore', 'listening', 'Subscribed to configuration/active (fallback mode)');
    const cfgKey = `fs_config_active:${deviceId}`;
    registerFirestoreListener(cfgKey, configPath);
    let cfgDisposed = false;
    const rawUnsubFs = onSnapshot(
      doc(db, 'devices', deviceId, 'configuration', 'active'),
      (snap) => {
        if (cfgDisposed || snap.metadata.hasPendingWrites) return;
        recordFirestoreListenerEvent(cfgKey);
        recordFirestoreRead('configuration', configPath);
        recordFirestoreSuccess();
        if (!snap.exists()) {
          emitConfigDiag(
            'fs_configuration_active',
            'Firestore',
            'empty',
            'No configuration/active doc uploaded yet by Android gateway'
          );
          return;
        }
        const d = snap.data() as Record<string, unknown>;
        const updatedAtMs = parseCloudTimestampMs(d.updatedAt);
        if (updatedAtMs === null) {
          emitConfigDiag(
            'fs_configuration_active',
            'Firestore',
            'parse_error',
            'Firestore configuration/active updatedAt could not be parsed'
          );
          return;
        }
        const { config, rejectionReason } = parseRemoteConfigRecordWithReason(deviceId, d, updatedAtMs);
        if (!config) {
          emitConfigDiag(
            'fs_configuration_active',
            'Firestore',
            'parse_error',
            rejectionReason || 'Invalid Firestore configuration payload',
            new Date(updatedAtMs).toISOString()
          );
          return;
        }
        emitConfigDiag(
          'fs_configuration_active',
          'Firestore',
          'received',
          `${Object.keys(config.parameters).length} BMS settings (${config.cellCount}S ${config.chemistry})`,
          config.updatedAtIso
        );
        if (!shouldAcceptRemotePacket(latestAcceptedMs, updatedAtMs)) return;
        latestAcceptedMs = updatedAtMs;
        onConfig(config);
      },
      (error) => {
        if (cfgDisposed) return;
        const msg = error instanceof Error ? error.message : String(error);
        emitConfigDiag(
          'fs_configuration_active',
          'Firestore',
          isPermissionDeniedError(error) ? 'permission_denied' : 'error',
          msg
        );
        reportListenerError('firestore', OperationType.GET, configPath, error, onError);
      }
    );
    unsubFs = () => {
      cfgDisposed = true;
      rawUnsubFs();
      unregisterFirestoreListener(cfgKey);
    };
  }

  let unsubRtdb: (() => void) | null = null;
  if (options?.disableRtdb) {
    emitConfigDiag(
      'rtdb_configuration_active',
      'RTDB',
      'permission_denied',
      'RTDB skipped (Firestore-only fallback active while RTDB ownerUid returns PERMISSION_DENIED).'
    );
  } else if (rtdb) {
    emitConfigDiag('rtdb_configuration_active', 'RTDB', 'listening', 'Subscribed to configuration/active');
    unsubRtdb = attachResilientRtdbListener({
      path: configPath,
      deviceId,
      onData: (snapshot) => {
        const d = snapshot.val() as Record<string, unknown> | null;
        if (!d) {
          emitConfigDiag(
            'rtdb_configuration_active',
            'RTDB',
            'empty',
            'RTDB configuration/active path is empty'
          );
          return;
        }
        const updatedAtMs = parseCloudTimestampMs(d.updatedAt);
        if (updatedAtMs === null) {
          emitConfigDiag(
            'rtdb_configuration_active',
            'RTDB',
            'parse_error',
            'RTDB configuration/active updatedAt could not be parsed'
          );
          return;
        }
        const { config, rejectionReason } = parseRemoteConfigRecordWithReason(deviceId, d, updatedAtMs);
        if (!config) {
          emitConfigDiag(
            'rtdb_configuration_active',
            'RTDB',
            'parse_error',
            rejectionReason || 'Invalid RTDB configuration payload',
            new Date(updatedAtMs).toISOString()
          );
          return;
        }
        emitConfigDiag(
          'rtdb_configuration_active',
          'RTDB',
          'received',
          `${Object.keys(config.parameters).length} BMS settings (${config.cellCount}S ${config.chemistry})`,
          config.updatedAtIso
        );
        if (!shouldAcceptRemotePacket(latestAcceptedMs, updatedAtMs)) return;
        latestAcceptedMs = updatedAtMs;
        onConfig(config);
      },
      onDenied: (msg) => {
        emitConfigDiag(
          'rtdb_configuration_active',
          'RTDB',
          'permission_denied',
          msg
        );
        onError?.(new Error(msg));
      },
      onOtherError: (error) => {
        const msg = error instanceof Error ? error.message : String(error);
        emitConfigDiag(
          'rtdb_configuration_active',
          'RTDB',
          'error',
          msg
        );
        reportListenerError('rtdb', OperationType.GET, configPath, error, onError);
      },
    });
  } else {
    emitConfigDiag('rtdb_configuration_active', 'RTDB', 'unconfigured', 'RTDB URL not configured');
  }

  return () => {
    unsubFs();
    unsubRtdb?.();
  };
}

export interface RemoteCommandDispatchResult {
  commandId: string;
  ok: boolean;
  verified: boolean;
  status: CommandExecutionRecord['status'];
  verifiedValue: string | null;
  message: string;
}

export async function dispatchRemoteBmsCommandAndAwait(params: {
  uid: string;
  rawDeviceId: string;
  paramId: string;
  targetName: string;
  previousValue: string;
  requestedValue: string;
  timeoutMs?: number;
  onProgress?: (status: CommandExecutionRecord['status'], note?: string) => void;
}): Promise<RemoteCommandDispatchResult> {
  const { uid, rawDeviceId, paramId, targetName, previousValue, requestedValue } = params;
  if (isDemoCloudRecord('hardware_ble', rawDeviceId)) {
    throw new Error('Demo devices cannot receive hardware commands.');
  }
  const deviceId = await verifyDeviceOwnershipInFirestoreAndRtdb(uid, rawDeviceId);
  const cmdId = `CMD-${Date.now().toString(36).toUpperCase()}-${Math.random()
    .toString(36)
    .slice(2, 6)
    .toUpperCase()}`;
  const timeoutMs = params.timeoutMs ?? 16_000;
  const expiresAtMs = Math.round(Date.now() + 90_000);
  const safeParamId = paramId.slice(0, 80);
  const safeReqVal = requestedValue.slice(0, 120);
  const path = `devices/${deviceId}/commands/${cmdId}`;

  let rtdbWritten = false;
  if (rtdb) {
    await writeRtdbCommandNode({
      deviceId,
      cmdId,
      uid,
      paramId: safeParamId,
      requestedValue: safeReqVal,
      expiresAtMs,
    });
    rtdbWritten = true;
  }

  if (!isFirestoreInQuotaCooldown().inCooldown) {
    try {
      await setDoc(doc(db, 'devices', deviceId, 'commands', cmdId), {
        commandId: cmdId,
        deviceId,
        ownerUid: uid,
        createdByUid: uid,
        paramId: safeParamId,
        targetName: targetName.slice(0, 120),
        previousValue: previousValue.slice(0, 120),
        requestedValue: safeReqVal,
        verifiedValue: '',
        status: 'pending_gateway',
        expiresAtMs,
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
      });
    } catch (error) {
      if (!recordFirestoreError(error, path) || !rtdbWritten) {
        if (!rtdbWritten) {
          handleFirestoreError(error, OperationType.WRITE, path);
        }
      }
    }
  } else if (!rtdbWritten) {
    throw new Error('Firestore is in quota cooldown and RTDB is not configured.');
  }

  params.onProgress?.('pending_gateway', `Queued ${cmdId} for Android BLE gateway`);

  return await new Promise<RemoteCommandDispatchResult>((resolve) => {
    let settled = false;
    let unsubFs: (() => void) | null = null;
    let unsubRtdb: (() => void) | null = null;
    let timer: number | null = null;

    const cleanup = () => {
      unsubFs?.();
      unsubRtdb?.();
      if (timer !== null) {
        window.clearTimeout(timer);
        timer = null;
      }
    };

    const finish = (result: RemoteCommandDispatchResult) => {
      if (settled) return;
      settled = true;
      cleanup();
      resolve(result);
    };

    const handleUpdate = (d: Record<string, unknown> | null | undefined) => {
      if (!d || settled) return;
      const st = String(d.status || 'pending_gateway') as CommandExecutionRecord['status'];
      const note = typeof d.errorMessage === 'string' && d.errorMessage.trim() ? d.errorMessage.trim() : undefined;
      const verifiedVal =
        typeof d.verifiedValue === 'string' && d.verifiedValue.trim()
          ? d.verifiedValue.trim()
          : null;

      if (st === 'pending_gateway' || st === 'sent_to_bms' || st === 'pending_validation') {
        params.onProgress?.(st, note);
        return;
      }

      if (st === 'verified_readback') {
        finish({
          commandId: cmdId,
          ok: true,
          verified: true,
          status: 'verified_readback',
          verifiedValue: verifiedVal,
          message: `${targetName} verified via physical BMS read-back (${verifiedVal ?? requestedValue}).`,
        });
        return;
      }

      if (st === 'acknowledged') {
        const localReadbackMatched =
          Boolean(note?.includes('Physical read-back matched locally')) ||
          (verifiedVal !== null && verifiedVal.toLowerCase() === requestedValue.trim().toLowerCase());

        if (localReadbackMatched) {
          finish({
            commandId: cmdId,
            ok: true,
            verified: true,
            status: 'verified_readback',
            verifiedValue: verifiedVal ?? requestedValue,
            message: `${targetName} verified via physical BMS read-back (${verifiedVal ?? requestedValue}).`,
          });
          return;
        }

        // Pure GATT write ACK or Firebase ACK without physical read-back confirmation
        finish({
          commandId: cmdId,
          ok: true,
          verified: false,
          status: 'acknowledged',
          verifiedValue: verifiedVal,
          message:
            note ??
            `${targetName} write acknowledged (GATT 0xC8 OK); physical read-back verification pending or not exposed by hardware.`,
        });
        return;
      }

      finish({
        commandId: cmdId,
        ok: false,
        verified: false,
        status: st,
        verifiedValue: null,
        message: note ?? `${targetName} failed with gateway status '${st}'.`,
      });
    };

    if (rtdb) {
      unsubRtdb = onValue(
        rtdbRef(rtdb, path),
        (snapshot) => {
          handleUpdate(snapshot.val() as Record<string, unknown> | null);
        },
        (error) => {
          console.warn(`[GIGAPOWERBMS RTDB] Command watcher error for ${path}:`, error);
        }
      );
    } else if (!isFirestoreInQuotaCooldown().inCooldown) {
      const cmdWatchKey = `fs_cmd_watch:${cmdId}`;
      registerFirestoreListener(cmdWatchKey, path);
      const rawUnsubFs = onSnapshot(
        doc(db, 'devices', deviceId, 'commands', cmdId),
        (snap) => {
          if (!snap.exists() || snap.metadata.hasPendingWrites) return;
          recordFirestoreListenerEvent(cmdWatchKey);
          recordFirestoreRead('commands', path);
          recordFirestoreSuccess();
          handleUpdate(snap.data() as Record<string, unknown>);
        },
        (error) => {
          recordFirestoreError(error, path);
          console.warn(`[GIGAPOWERBMS Firestore] Command watcher error for ${path}:`, error);
        }
      );
      unsubFs = () => {
        rawUnsubFs();
        unregisterFirestoreListener(cmdWatchKey);
      };
    }

    timer = window.setTimeout(() => {
      const timeoutMsg = `Timed out after ${Math.round(timeoutMs / 1000)}s waiting for Android gateway read-back for ${targetName} (${cmdId}).`;
      void expireRemoteCommandInFirestoreAndRtdb(deviceId, cmdId, timeoutMsg);
      finish({
        commandId: cmdId,
        ok: false,
        verified: false,
        status: 'expired',
        verifiedValue: null,
        message: timeoutMsg,
      });
    }, timeoutMs);
  });
}

export { rtdbUpdate };
