import { recordUsageBucketDelta } from './firebaseOptimization';

export type FirestoreReadCategory =
  | 'ownership'
  | 'profile'
  | 'metadata'
  | 'configuration'
  | 'history'
  | 'commands'
  | 'probes'
  | 'connectivity'
  | 'other';

export interface ActiveListenerEntry {
  key: string;
  path: string;
  store: 'Firestore' | 'RTDB';
  attachedAtIso: string;
  callbackCount: number;
  lastCallbackIso: string | null;
  refCount: number;
}

export interface FirestoreEfficiencySnapshot {
  totalReadsInitiated: number;
  readsByCategory: Record<FirestoreReadCategory, number>;
  readsAvoided: number;
  avoidedByCategory: Record<FirestoreReadCategory, number>;
  activeFirestoreListenerCount: number;
  activeFirestoreListeners: ActiveListenerEntry[];
  activeRtdbListenerCount: number;
  activeRtdbListeners: ActiveListenerEntry[];
  duplicateFirestoreListenersPrevented: number;
  duplicateRtdbListenersShared: number;
  repeatedOwnershipChecksDetected: number;
  lastSuccessfulReadIso: string | null;
  lastQuotaErrorIso: string | null;
  lastQuotaErrorMessage: string | null;
  quotaErrorCount: number;
  cooldownActive: boolean;
  cooldownUntilIso: string | null;
  cooldownRemainingSeconds: number;
  lastReadDetail: string | null;
  totalWritesInitiated: number;
  writesByCategory: Record<FirestoreReadCategory, number>;
  totalDeletesInitiated: number;
  deletesByCategory: Record<FirestoreReadCategory, number>;
  writesAvoided: number;
  writesAvoidedByCategory: Record<FirestoreReadCategory, number>;
  rtdbReadsInitiated: number;
  rtdbWritesInitiated: number;
  rtdbListenerCallbackCount: number;
  rtdbBytesEstimated: number;
  rtdbBytesMeasured: boolean;
  authEventCount: number;
  authErrorCount: number;
  lastWriteDetail: string | null;
}

const ALL_CATEGORIES: FirestoreReadCategory[] = [
  'ownership',
  'profile',
  'metadata',
  'configuration',
  'history',
  'commands',
  'probes',
  'connectivity',
  'other',
];

function createEmptyCategoryMap(): Record<FirestoreReadCategory, number> {
  return {
    ownership: 0,
    profile: 0,
    metadata: 0,
    configuration: 0,
    history: 0,
    commands: 0,
    probes: 0,
    connectivity: 0,
    other: 0,
  };
}

const BASE_COOLDOWN_MS = 5 * 60_000; // 5 minutes
const MAX_COOLDOWN_MS = 15 * 60_000; // 15 minutes
const REPEATED_OWNERSHIP_WINDOW_MS = 10_000;

let totalReadsInitiated = 0;
let readsByCategory = createEmptyCategoryMap();
let readsAvoided = 0;
let avoidedByCategory = createEmptyCategoryMap();
let duplicateFirestoreListenersPrevented = 0;
let duplicateRtdbListenersShared = 0;
let repeatedOwnershipChecksDetected = 0;
let lastSuccessfulReadIso: string | null = null;
let lastQuotaErrorIso: string | null = null;
let lastQuotaErrorMessage: string | null = null;
let quotaErrorCount = 0;
let consecutiveQuotaErrors = 0;
let cooldownUntilMs: number | null = null;
let lastReadDetail: string | null = null;
let totalWritesInitiated = 0;
let writesByCategory = createEmptyCategoryMap();
let totalDeletesInitiated = 0;
let deletesByCategory = createEmptyCategoryMap();
let writesAvoided = 0;
let writesAvoidedByCategory = createEmptyCategoryMap();
let rtdbReadsInitiated = 0;
let rtdbWritesInitiated = 0;
let rtdbListenerCallbackCount = 0;
let rtdbBytesEstimated = 0;
let rtdbBytesMeasured = false;
let authEventCount = 0;
let authErrorCount = 0;
let lastWriteDetail: string | null = null;

const activeFirestoreListeners = new Map<string, ActiveListenerEntry>();
const activeRtdbListeners = new Map<string, ActiveListenerEntry>();
const ownershipAttemptHistory = new Map<string, number>();
const subscribers = new Set<(snap: FirestoreEfficiencySnapshot) => void>();

export function isFirestoreQuotaError(error: unknown): boolean {
  if (!error) return false;
  const code =
    typeof error === 'object' && 'code' in error
      ? String((error as { code?: unknown }).code ?? '').toLowerCase()
      : '';
  const msg = (error instanceof Error ? error.message : String(error)).toLowerCase();
  return (
    code.includes('resource-exhausted') ||
    code.includes('resource_exhausted') ||
    msg.includes('resource-exhausted') ||
    msg.includes('resource_exhausted') ||
    msg.includes('quota exceeded') ||
    msg.includes('daily quota') ||
    msg.includes('quota limit')
  );
}

export function isFirestoreInQuotaCooldown(nowMs = Date.now()): {
  inCooldown: boolean;
  remainingSeconds: number;
  cooldownUntilIso: string | null;
} {
  if (cooldownUntilMs === null || nowMs >= cooldownUntilMs) {
    return {
      inCooldown: false,
      remainingSeconds: 0,
      cooldownUntilIso: null,
    };
  }
  const remainingMs = Math.max(0, cooldownUntilMs - nowMs);
  return {
    inCooldown: true,
    remainingSeconds: Math.ceil(remainingMs / 1000),
    cooldownUntilIso: new Date(cooldownUntilMs).toISOString(),
  };
}

export function getFirestoreEfficiencySnapshot(nowMs = Date.now()): FirestoreEfficiencySnapshot {
  const cd = isFirestoreInQuotaCooldown(nowMs);
  return {
    totalReadsInitiated,
    readsByCategory: { ...readsByCategory },
    readsAvoided,
    avoidedByCategory: { ...avoidedByCategory },
    activeFirestoreListenerCount: activeFirestoreListeners.size,
    activeFirestoreListeners: Array.from(activeFirestoreListeners.values()).map((e) => ({ ...e })),
    activeRtdbListenerCount: activeRtdbListeners.size,
    activeRtdbListeners: Array.from(activeRtdbListeners.values()).map((e) => ({ ...e })),
    duplicateFirestoreListenersPrevented,
    duplicateRtdbListenersShared,
    repeatedOwnershipChecksDetected,
    lastSuccessfulReadIso,
    lastQuotaErrorIso,
    lastQuotaErrorMessage,
    quotaErrorCount,
    cooldownActive: cd.inCooldown,
    cooldownUntilIso: cd.cooldownUntilIso,
    cooldownRemainingSeconds: cd.remainingSeconds,
    lastReadDetail,
    totalWritesInitiated,
    writesByCategory: { ...writesByCategory },
    totalDeletesInitiated,
    deletesByCategory: { ...deletesByCategory },
    writesAvoided,
    writesAvoidedByCategory: { ...writesAvoidedByCategory },
    rtdbReadsInitiated,
    rtdbWritesInitiated,
    rtdbListenerCallbackCount,
    rtdbBytesEstimated,
    rtdbBytesMeasured,
    authEventCount,
    authErrorCount,
    lastWriteDetail,
  };
}

function notifySubscribers(): void {
  if (subscribers.size === 0) return;
  const snap = getFirestoreEfficiencySnapshot();
  for (const cb of subscribers) {
    try {
      cb(snap);
    } catch {
      // Isolate listener UI exceptions
    }
  }
}

export function subscribeFirestoreEfficiencySnapshot(
  cb: (snap: FirestoreEfficiencySnapshot) => void
): () => void {
  subscribers.add(cb);
  cb(getFirestoreEfficiencySnapshot());
  return () => {
    subscribers.delete(cb);
  };
}

export function recordFirestoreRead(
  category: FirestoreReadCategory,
  detail: string,
  docCountEstimate = 1
): void {
  const count = Math.max(1, Math.trunc(docCountEstimate));
  totalReadsInitiated += count;
  readsByCategory[category] = (readsByCategory[category] ?? 0) + count;
  lastReadDetail = `${category}: ${detail}`;
  recordUsageBucketDelta({ fsReads: count });
  notifySubscribers();
}

export function recordFirestoreReadAvoided(
  category: FirestoreReadCategory,
  reason: string,
  count = 1
): void {
  const safeCount = Math.max(1, Math.trunc(count));
  readsAvoided += safeCount;
  avoidedByCategory[category] = (avoidedByCategory[category] ?? 0) + safeCount;
  if (!lastReadDetail) {
    lastReadDetail = `avoided (${category}): ${reason}`;
  }
  recordUsageBucketDelta({ fsAvoided: safeCount });
  notifySubscribers();
}

export function recordFirestoreWrite(
  category: FirestoreReadCategory,
  detail: string,
  docCountEstimate = 1
): void {
  const count = Math.max(1, Math.trunc(docCountEstimate));
  totalWritesInitiated += count;
  writesByCategory[category] = (writesByCategory[category] ?? 0) + count;
  lastWriteDetail = `${category}: ${detail}`;
  recordUsageBucketDelta({ fsWrites: count });
  notifySubscribers();
}

export function recordFirestoreDelete(
  category: FirestoreReadCategory,
  detail: string,
  docCountEstimate = 1
): void {
  const count = Math.max(1, Math.trunc(docCountEstimate));
  totalDeletesInitiated += count;
  deletesByCategory[category] = (deletesByCategory[category] ?? 0) + count;
  lastWriteDetail = `delete ${category}: ${detail}`;
  recordUsageBucketDelta({ fsDeletes: count });
  notifySubscribers();
}

export function recordFirestoreWriteAvoided(
  category: FirestoreReadCategory,
  reason: string,
  count = 1
): void {
  const safeCount = Math.max(1, Math.trunc(count));
  writesAvoided += safeCount;
  writesAvoidedByCategory[category] = (writesAvoidedByCategory[category] ?? 0) + safeCount;
  if (!lastWriteDetail) {
    lastWriteDetail = `avoided write (${category}): ${reason}`;
  }
  recordUsageBucketDelta({ fsAvoided: safeCount });
  notifySubscribers();
}

export function recordRtdbOperation(
  type: 'read' | 'write',
  bytesEstimate?: number
): void {
  const hasBytes = typeof bytesEstimate === 'number' && Number.isFinite(bytesEstimate) && bytesEstimate >= 0;
  const safeBytes = hasBytes ? Math.round(bytesEstimate) : 0;
  if (hasBytes) {
    rtdbBytesEstimated += safeBytes;
    rtdbBytesMeasured = true;
  }
  if (type === 'read') {
    rtdbReadsInitiated += 1;
    recordUsageBucketDelta({ rtdbReads: 1, rtdbBytesEst: safeBytes });
  } else {
    rtdbWritesInitiated += 1;
    recordUsageBucketDelta({ rtdbWrites: 1, rtdbBytesEst: safeBytes });
  }
  notifySubscribers();
}

export function recordAuthEvent(isError = false): void {
  authEventCount += 1;
  if (isError) {
    authErrorCount += 1;
    recordUsageBucketDelta({ authEvents: 1, authErrors: 1 }, Date.now(), true);
  } else {
    recordUsageBucketDelta({ authEvents: 1 });
  }
  notifySubscribers();
}

export function recordFirestoreSuccess(): void {
  lastSuccessfulReadIso = new Date().toISOString();
  consecutiveQuotaErrors = 0;
  if (cooldownUntilMs !== null) {
    cooldownUntilMs = null;
  }
  notifySubscribers();
}

export function recordFirestoreError(error: unknown, context?: string): boolean {
  if (!isFirestoreQuotaError(error)) {
    return false;
  }
  const nowMs = Date.now();
  quotaErrorCount += 1;
  consecutiveQuotaErrors += 1;
  lastQuotaErrorIso = new Date(nowMs).toISOString();
  const rawMsg = error instanceof Error ? error.message : String(error);
  lastQuotaErrorMessage = context ? `${context}: ${rawMsg}` : rawMsg;
  const backoffMultiplier = Math.min(3, Math.max(1, consecutiveQuotaErrors));
  const durationMs = Math.min(MAX_COOLDOWN_MS, BASE_COOLDOWN_MS * backoffMultiplier);
  cooldownUntilMs = nowMs + durationMs;
  notifySubscribers();
  return true;
}

export function resetFirestoreQuotaCooldown(): void {
  cooldownUntilMs = null;
  consecutiveQuotaErrors = 0;
  notifySubscribers();
}

export function recordOwnershipVerificationAttempt(
  uid: string,
  deviceId: string,
  fromCache: boolean
): void {
  const key = `${uid}:${deviceId}`;
  const nowMs = Date.now();
  const prevMs = ownershipAttemptHistory.get(key);
  ownershipAttemptHistory.set(key, nowMs);
  if (!fromCache && prevMs !== undefined && nowMs - prevMs < REPEATED_OWNERSHIP_WINDOW_MS) {
    repeatedOwnershipChecksDetected += 1;
    notifySubscribers();
  }
}

export function registerFirestoreListener(key: string, path: string): { duplicate: boolean } {
  const existing = activeFirestoreListeners.get(key);
  if (existing) {
    duplicateFirestoreListenersPrevented += 1;
    existing.refCount += 1;
    notifySubscribers();
    return { duplicate: true };
  }
  activeFirestoreListeners.set(key, {
    key,
    path,
    store: 'Firestore',
    attachedAtIso: new Date().toISOString(),
    callbackCount: 0,
    lastCallbackIso: null,
    refCount: 1,
  });
  notifySubscribers();
  return { duplicate: false };
}

export function recordFirestoreListenerEvent(key: string): void {
  const entry = activeFirestoreListeners.get(key);
  if (!entry) return;
  entry.callbackCount += 1;
  entry.lastCallbackIso = new Date().toISOString();
  notifySubscribers();
}

export function unregisterFirestoreListener(key: string): void {
  const entry = activeFirestoreListeners.get(key);
  if (!entry) return;
  if (entry.refCount > 1) {
    entry.refCount -= 1;
  } else {
    activeFirestoreListeners.delete(key);
  }
  notifySubscribers();
}

export function registerRtdbListener(key: string, path: string): { sharedExisting: boolean } {
  const existing = activeRtdbListeners.get(key);
  if (existing) {
    duplicateRtdbListenersShared += 1;
    existing.refCount += 1;
    notifySubscribers();
    return { sharedExisting: true };
  }
  activeRtdbListeners.set(key, {
    key,
    path,
    store: 'RTDB',
    attachedAtIso: new Date().toISOString(),
    callbackCount: 0,
    lastCallbackIso: null,
    refCount: 1,
  });
  notifySubscribers();
  return { sharedExisting: false };
}

export function recordRtdbListenerCallback(key: string, bytesEstimate?: number): void {
  rtdbListenerCallbackCount += 1;
  const hasBytes = typeof bytesEstimate === 'number' && Number.isFinite(bytesEstimate) && bytesEstimate >= 0;
  const safeBytes = hasBytes ? Math.round(bytesEstimate) : 0;
  if (hasBytes) {
    rtdbBytesEstimated += safeBytes;
    rtdbBytesMeasured = true;
  }
  const entry = activeRtdbListeners.get(key);
  if (entry) {
    entry.callbackCount += 1;
    entry.lastCallbackIso = new Date().toISOString();
  }
  recordUsageBucketDelta({ rtdbCallbacks: 1, rtdbBytesEst: safeBytes });
  notifySubscribers();
}

export function unregisterRtdbListener(key: string): void {
  const entry = activeRtdbListeners.get(key);
  if (!entry) return;
  if (entry.refCount > 1) {
    entry.refCount -= 1;
  } else {
    activeRtdbListeners.delete(key);
  }
  notifySubscribers();
}

export function resetFirestoreEfficiencyMetricsForTests(): void {
  totalReadsInitiated = 0;
  readsByCategory = createEmptyCategoryMap();
  readsAvoided = 0;
  avoidedByCategory = createEmptyCategoryMap();
  duplicateFirestoreListenersPrevented = 0;
  duplicateRtdbListenersShared = 0;
  repeatedOwnershipChecksDetected = 0;
  lastSuccessfulReadIso = null;
  lastQuotaErrorIso = null;
  lastQuotaErrorMessage = null;
  quotaErrorCount = 0;
  consecutiveQuotaErrors = 0;
  cooldownUntilMs = null;
  lastReadDetail = null;
  totalWritesInitiated = 0;
  writesByCategory = createEmptyCategoryMap();
  totalDeletesInitiated = 0;
  deletesByCategory = createEmptyCategoryMap();
  writesAvoided = 0;
  writesAvoidedByCategory = createEmptyCategoryMap();
  rtdbReadsInitiated = 0;
  rtdbWritesInitiated = 0;
  rtdbListenerCallbackCount = 0;
  rtdbBytesEstimated = 0;
  rtdbBytesMeasured = false;
  authEventCount = 0;
  authErrorCount = 0;
  lastWriteDetail = null;
  activeFirestoreListeners.clear();
  activeRtdbListeners.clear();
  ownershipAttemptHistory.clear();
  for (const cat of ALL_CATEGORIES) {
    readsByCategory[cat] = 0;
    avoidedByCategory[cat] = 0;
    writesByCategory[cat] = 0;
    deletesByCategory[cat] = 0;
    writesAvoidedByCategory[cat] = 0;
  }
  notifySubscribers();
}
