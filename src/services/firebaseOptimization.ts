/**
 * GIGAPOWERBMS — Firebase Usage Tracking & Optimization Controls
 *
 * Pure, framework-independent module (safe to run in browser, Vite build, and Node unit tests).
 *
 * Official Cloud Firestore free-tier references (verify actual DB edition & single-DB eligibility
 * in Firebase Console; client SDKs cannot read billing/edition eligibility):
 * - Standard Edition (1 eligible DB/project): 50,000 doc reads / 20,000 doc writes / 20,000 doc deletes per day.
 * - Enterprise Edition (1 eligible DB/project, AI Studio provisioned DBs): 50,000 read units (4 KiB),
 *   40,000 write units (1 KiB; deletes count toward write units — no separate delete cap),
 *   50,000 real-time update units (4 KiB/push) per day.
 * - Unverified (DEFAULT): does NOT assume 40,000 free writes or any free-tier denominator until verified.
 *
 * Safety guarantees:
 * - Stored in dedicated localStorage keys (`gigapowerbms_firebase_opt_v1` and
 *   `gigapowerbms_firebase_usage_buckets_v1`).
 * - Generates ZERO Firebase reads, writes, listeners, or background polling.
 * - Never affects physical BLE acquisition, offline queues, or the 60% low-battery alarm.
 */

export const FIREBASE_OPT_STORAGE_KEY = 'gigapowerbms_firebase_opt_v1';
export const FIREBASE_USAGE_BUCKETS_STORAGE_KEY = 'gigapowerbms_firebase_usage_buckets_v1';

export type FirestoreReferenceQuotaProfile = 'unverified' | 'standard' | 'enterprise';

export interface FirestoreReferenceCaps {
  profile: FirestoreReferenceQuotaProfile;
  label: string;
  readLimit: number | null;
  writeLimit: number | null;
  /** Null in Enterprise (deletes billed inside Write Units) and Unverified. */
  deleteLimit: number | null;
  deletesCountInWrites: boolean;
  realtimeUpdateLimit: number | null;
  unitLabel: string;
  note: string;
}

export const FIRESTORE_QUOTA_PROFILES: Record<FirestoreReferenceQuotaProfile, FirestoreReferenceCaps> = {
  unverified: {
    profile: 'unverified',
    label: 'Unverified (do not assume free quota)',
    readLimit: null,
    writeLimit: null,
    deleteLimit: null,
    deletesCountInWrites: false,
    realtimeUpdateLimit: null,
    unitLabel: 'docs (app count)',
    note: 'Named databases only receive free quota if they are the project’s single eligible free-tier database. Select your verified edition in Optimization settings to show reference denominators.',
  },
  standard: {
    profile: 'standard',
    label: 'Standard Edition (eligible single DB)',
    readLimit: 50_000,
    writeLimit: 20_000,
    deleteLimit: 20_000,
    deletesCountInWrites: false,
    realtimeUpdateLimit: null,
    unitLabel: 'docs / day',
    note: 'Official Standard free tier (midnight Pacific reset): 50,000 reads, 20,000 writes, 20,000 deletes/day for one eligible database per project.',
  },
  enterprise: {
    profile: 'enterprise',
    label: 'Enterprise Edition (eligible single DB)',
    readLimit: 50_000,
    writeLimit: 40_000,
    deleteLimit: null,
    deletesCountInWrites: true,
    realtimeUpdateLimit: 50_000,
    unitLabel: 'units / day (approx.)',
    note: 'Official Enterprise free tier (midnight Pacific reset): 50,000 read units (4 KiB), 40,000 write units (1 KiB; deletes count toward write units), 50,000 real-time update units/day. App counts are documents, not exact KiB-billed units.',
  },
};

export function getFirestoreReferenceCaps(
  profile: FirestoreReferenceQuotaProfile
): FirestoreReferenceCaps {
  return FIRESTORE_QUOTA_PROFILES[profile] ?? FIRESTORE_QUOTA_PROFILES.unverified;
}

export const QUOTA_WARNING_THRESHOLD_LEVELS = [50, 70, 85, 95] as const;
export type QuotaWarningThreshold = (typeof QUOTA_WARNING_THRESHOLD_LEVELS)[number];

export const RTDB_PUBLISH_INTERVAL_OPTIONS_MS = [500, 1_000, 2_000, 5_000, 10_000] as const;
export const FIRESTORE_MIRROR_INTERVAL_OPTIONS_MS = [60_000, 300_000, 600_000, 900_000, 1_800_000] as const;
export const HISTORY_BATCH_INTERVAL_OPTIONS_MS = [60_000, 300_000, 600_000, 900_000, 1_800_000] as const;
export const HISTORY_LOAD_LIMIT_OPTIONS = [20, 40, 80, 120] as const;

export const MAX_USAGE_BUCKETS = 720; // 30 days * 24 hours
export const HOUR_MS = 3_600_000;

export type UsageRangeKey = '24h' | '7d' | '30d';

export interface FirebaseOptimizationConfig {
  /** Desired RTDB live telemetry publish interval (ms). Default 1000 ms (1s). */
  rtdbPublishIntervalMs: number;
  /** Interval for optional Firestore telemetry mirror writes (ms). Default 300000 ms (5 min). */
  firestoreMirrorIntervalMs: number;
  /** Interval for batching historical telemetry uploads (ms). Default 300000 ms (5 min). */
  historyBatchIntervalMs: number;
  /** Enables optional Firestore telemetry/config mirror synchronization (RTDB remains primary live source). */
  firestoreSyncEnabled: boolean;
  /** Number of historical records fetched per page in the dashboard. Default 40. */
  historyLoadLimit: number;
  /** Whether automatic app-level usage monitoring & hourly bucket recording is active. */
  autoUsageMonitoring: boolean;
  /** Active warning thresholds from [50, 70, 85, 95]. */
  warningThresholds: QuotaWarningThreshold[];
  /** Skip identical Firestore `configuration/active` uploads via payload signature check. */
  dedupeConfigWrites: boolean;
  /** Skip duplicate telemetry writes when readings are unchanged within the mirror window. */
  dedupeTelemetryWrites: boolean;
  /** Use latest-wins semantics for live RTDB telemetry (never replay stale offline telemetry). */
  latestWinsLiveTelemetry: boolean;
  /** Unsubscribe / share duplicate listeners and clean up inactive listeners automatically. */
  pruneInactiveListeners: boolean;
  /** Verified DB edition reference profile; defaults to `unverified` so 40k free writes are never assumed. */
  referenceQuotaProfile: FirestoreReferenceQuotaProfile;
}

export const DEFAULT_FIREBASE_OPTIMIZATION_CONFIG: FirebaseOptimizationConfig = {
  rtdbPublishIntervalMs: 1_000,
  firestoreMirrorIntervalMs: 300_000,
  historyBatchIntervalMs: 300_000,
  firestoreSyncEnabled: true,
  historyLoadLimit: 40,
  autoUsageMonitoring: true,
  warningThresholds: [50, 70, 85, 95],
  dedupeConfigWrites: true,
  dedupeTelemetryWrites: true,
  latestWinsLiveTelemetry: true,
  pruneInactiveListeners: true,
  referenceQuotaProfile: 'unverified',
};

function pickNearestAllowed(value: unknown, allowed: readonly number[], fallback: number): number {
  const num = typeof value === 'number' && Number.isFinite(value) ? value : Number(value);
  if (!Number.isFinite(num) || num <= 0) return fallback;
  let best = allowed[0];
  let bestDiff = Math.abs(num - best);
  for (const option of allowed) {
    const diff = Math.abs(num - option);
    if (diff < bestDiff) {
      best = option;
      bestDiff = diff;
    }
  }
  return best;
}

function normalizeThresholds(value: unknown): QuotaWarningThreshold[] {
  if (!Array.isArray(value)) return [...QUOTA_WARNING_THRESHOLD_LEVELS];
  const valid = new Set<QuotaWarningThreshold>();
  for (const entry of value) {
    const num = Number(entry);
    if ((QUOTA_WARNING_THRESHOLD_LEVELS as readonly number[]).includes(num)) {
      valid.add(num as QuotaWarningThreshold);
    }
  }
  return Array.from(valid).sort((a, b) => a - b);
}

function normalizeQuotaProfile(value: unknown): FirestoreReferenceQuotaProfile {
  if (value === 'standard' || value === 'enterprise' || value === 'unverified') {
    return value;
  }
  return 'unverified';
}

export function normalizeOptimizationConfig(
  raw?: Partial<FirebaseOptimizationConfig> | null
): FirebaseOptimizationConfig {
  const source = raw ?? {};
  return {
    rtdbPublishIntervalMs: pickNearestAllowed(
      source.rtdbPublishIntervalMs,
      RTDB_PUBLISH_INTERVAL_OPTIONS_MS,
      DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.rtdbPublishIntervalMs
    ),
    firestoreMirrorIntervalMs: pickNearestAllowed(
      source.firestoreMirrorIntervalMs,
      FIRESTORE_MIRROR_INTERVAL_OPTIONS_MS,
      DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.firestoreMirrorIntervalMs
    ),
    historyBatchIntervalMs: pickNearestAllowed(
      source.historyBatchIntervalMs,
      HISTORY_BATCH_INTERVAL_OPTIONS_MS,
      DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.historyBatchIntervalMs
    ),
    firestoreSyncEnabled:
      typeof source.firestoreSyncEnabled === 'boolean'
        ? source.firestoreSyncEnabled
        : DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.firestoreSyncEnabled,
    historyLoadLimit: pickNearestAllowed(
      source.historyLoadLimit,
      HISTORY_LOAD_LIMIT_OPTIONS,
      DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.historyLoadLimit
    ),
    autoUsageMonitoring:
      typeof source.autoUsageMonitoring === 'boolean'
        ? source.autoUsageMonitoring
        : DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.autoUsageMonitoring,
    warningThresholds:
      source.warningThresholds !== undefined
        ? normalizeThresholds(source.warningThresholds)
        : [...DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.warningThresholds],
    dedupeConfigWrites:
      typeof source.dedupeConfigWrites === 'boolean'
        ? source.dedupeConfigWrites
        : DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.dedupeConfigWrites,
    dedupeTelemetryWrites:
      typeof source.dedupeTelemetryWrites === 'boolean'
        ? source.dedupeTelemetryWrites
        : DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.dedupeTelemetryWrites,
    latestWinsLiveTelemetry:
      typeof source.latestWinsLiveTelemetry === 'boolean'
        ? source.latestWinsLiveTelemetry
        : DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.latestWinsLiveTelemetry,
    pruneInactiveListeners:
      typeof source.pruneInactiveListeners === 'boolean'
        ? source.pruneInactiveListeners
        : DEFAULT_FIREBASE_OPTIMIZATION_CONFIG.pruneInactiveListeners,
    referenceQuotaProfile: normalizeQuotaProfile(source.referenceQuotaProfile),
  };
}

let cachedConfig: FirebaseOptimizationConfig | null = null;
const configListeners = new Set<(config: FirebaseOptimizationConfig) => void>();

function safeLocalStorage(): Storage | null {
  try {
    if (typeof window !== 'undefined' && window.localStorage) {
      return window.localStorage;
    }
    if (typeof globalThis !== 'undefined' && 'localStorage' in globalThis) {
      return (globalThis as { localStorage?: Storage }).localStorage ?? null;
    }
  } catch {
    return null;
  }
  return null;
}

export function loadOptimizationConfig(): FirebaseOptimizationConfig {
  const storage = safeLocalStorage();
  if (!storage) {
    cachedConfig = { ...DEFAULT_FIREBASE_OPTIMIZATION_CONFIG };
    return cachedConfig;
  }
  try {
    const raw = storage.getItem(FIREBASE_OPT_STORAGE_KEY);
    if (!raw) {
      cachedConfig = { ...DEFAULT_FIREBASE_OPTIMIZATION_CONFIG };
      return cachedConfig;
    }
    const parsed = JSON.parse(raw) as Partial<FirebaseOptimizationConfig>;
    cachedConfig = normalizeOptimizationConfig(parsed);
    return cachedConfig;
  } catch {
    cachedConfig = { ...DEFAULT_FIREBASE_OPTIMIZATION_CONFIG };
    return cachedConfig;
  }
}

export function getOptimizationConfig(): FirebaseOptimizationConfig {
  if (!cachedConfig) {
    return loadOptimizationConfig();
  }
  return cachedConfig;
}

export function saveOptimizationConfig(
  update: Partial<FirebaseOptimizationConfig>
): FirebaseOptimizationConfig {
  const current = getOptimizationConfig();
  const next = normalizeOptimizationConfig({ ...current, ...update });
  cachedConfig = next;
  const storage = safeLocalStorage();
  if (storage) {
    try {
      storage.setItem(FIREBASE_OPT_STORAGE_KEY, JSON.stringify(next));
    } catch {
      // Ignore storage quota errors without interrupting live BMS operation
    }
  }
  configListeners.forEach((listener) => listener(next));
  return next;
}

export function resetOptimizationConfig(): FirebaseOptimizationConfig {
  const next = normalizeOptimizationConfig(DEFAULT_FIREBASE_OPTIMIZATION_CONFIG);
  cachedConfig = next;
  const storage = safeLocalStorage();
  if (storage) {
    try {
      storage.setItem(FIREBASE_OPT_STORAGE_KEY, JSON.stringify(next));
    } catch {
      // Ignore storage errors
    }
  }
  configListeners.forEach((listener) => listener(next));
  return next;
}

export function subscribeOptimizationConfig(
  listener: (config: FirebaseOptimizationConfig) => void
): () => void {
  configListeners.add(listener);
  return () => {
    configListeners.delete(listener);
  };
}

// ---------------------------------------------------------------------------
// Quota Warning Evaluation (50% / 70% / 85% / 95%)
// ---------------------------------------------------------------------------

export type QuotaWarningSeverity = 'unavailable' | 'normal' | 'info' | 'warning' | 'high' | 'critical';

export interface QuotaWarningStatus {
  used: number;
  limit: number | null;
  percent: number | null;
  remaining: number | null;
  highestThresholdCrossed: QuotaWarningThreshold | null;
  crossedThresholds: QuotaWarningThreshold[];
  severity: QuotaWarningSeverity;
  message: string;
}

export function evaluateQuotaWarnings(
  used: number,
  limit: number | null,
  enabledThresholds: readonly QuotaWarningThreshold[] = QUOTA_WARNING_THRESHOLD_LEVELS
): QuotaWarningStatus {
  const safeUsed = Math.max(0, Number.isFinite(used) ? used : 0);
  if (limit === null || !Number.isFinite(limit) || limit <= 0) {
    return {
      used: safeUsed,
      limit: null,
      percent: null,
      remaining: null,
      highestThresholdCrossed: null,
      crossedThresholds: [],
      severity: 'unavailable',
      message: 'Reference quota unavailable until database edition & eligibility are selected.',
    };
  }

  const safeLimit = Math.max(1, limit);
  const percent = (safeUsed / safeLimit) * 100;
  const remaining = Math.max(0, safeLimit - safeUsed);

  const sorted = [...enabledThresholds].sort((a, b) => a - b);
  const crossedThresholds = sorted.filter((threshold) => percent >= threshold);
  const highestThresholdCrossed =
    crossedThresholds.length > 0 ? crossedThresholds[crossedThresholds.length - 1] : null;

  let severity: QuotaWarningSeverity = 'normal';
  let message = 'Well within reference daily cap.';

  if (highestThresholdCrossed !== null) {
    if (highestThresholdCrossed >= 95) {
      severity = 'critical';
      message = 'Critical: >=95% of reference daily cap consumed.';
    } else if (highestThresholdCrossed >= 85) {
      severity = 'high';
      message = 'High usage: >=85% of reference daily cap consumed.';
    } else if (highestThresholdCrossed >= 70) {
      severity = 'warning';
      message = 'Elevated usage: >=70% of reference daily cap consumed.';
    } else if (highestThresholdCrossed >= 50) {
      severity = 'info';
      message = 'Halfway notice: >=50% of reference daily cap consumed.';
    }
  }

  return {
    used: safeUsed,
    limit: safeLimit,
    percent,
    remaining,
    highestThresholdCrossed,
    crossedThresholds,
    severity,
    message,
  };
}

// ---------------------------------------------------------------------------
// Duplicate Configuration Write Guard
// ---------------------------------------------------------------------------

function stableStringify(value: unknown): string {
  if (value === null || typeof value !== 'object') {
    return JSON.stringify(value);
  }
  if (Array.isArray(value)) {
    return `[${value.map((item) => stableStringify(item)).join(',')}]`;
  }
  const record = value as Record<string, unknown>;
  const keys = Object.keys(record).sort();
  return `{${keys
    .filter((k) => record[k] !== undefined)
    .map((k) => `${JSON.stringify(k)}:${stableStringify(record[k])}`)
    .join(',')}}`;
}

export function computeConfigPayloadSignature(payload: Record<string, unknown>): string {
  const canonical = stableStringify(payload);
  let hash = 0x811c9dc5;
  for (let i = 0; i < canonical.length; i += 1) {
    hash ^= canonical.charCodeAt(i);
    hash = Math.imul(hash, 0x01000193);
  }
  return `cfg_${canonical.length}_${(hash >>> 0).toString(16)}`;
}

export function shouldSkipDuplicateConfigWrite(
  previousSignature: string | null | undefined,
  nextSignature: string,
  dedupeEnabled = true
): boolean {
  if (!dedupeEnabled) return false;
  if (!previousSignature) return false;
  return previousSignature === nextSignature;
}

export function computeTelemetryDigest(sample: {
  socPercent?: number;
  voltage?: number;
  current?: number;
  power?: number;
  mosTemp?: number;
  b1Temp?: number;
  b2Temp?: number;
  charging?: boolean;
  discharging?: boolean;
}): string {
  const round = (v: number | undefined, decimals: number) =>
    typeof v === 'number' && Number.isFinite(v) ? v.toFixed(decimals) : 'na';
  return [
    round(sample.socPercent, 1),
    round(sample.voltage, 2),
    round(sample.current, 2),
    round(sample.power, 1),
    round(sample.mosTemp, 1),
    round(sample.b1Temp, 1),
    round(sample.b2Temp, 1),
    sample.charging ? 'C1' : 'C0',
    sample.discharging ? 'D1' : 'D0',
  ].join('|');
}

const utf8TextEncoder =
  typeof TextEncoder !== 'undefined' ? new TextEncoder() : null;

function fallbackUtf8ByteLength(str: string): number {
  let bytes = 0;
  for (let i = 0; i < str.length; i += 1) {
    const code = str.charCodeAt(i);
    if (code < 0x80) {
      bytes += 1;
    } else if (code < 0x800) {
      bytes += 2;
    } else if (code >= 0xd800 && code <= 0xdbff) {
      // Surrogate pair encodes a 4-byte UTF-8 sequence.
      if (i + 1 < str.length) {
        const next = str.charCodeAt(i + 1);
        if (next >= 0xdc00 && next <= 0xdfff) {
          bytes += 4;
          i += 1;
          continue;
        }
      }
      bytes += 3;
    } else {
      bytes += 3;
    }
  }
  return bytes;
}

/**
 * Estimates serialized JSON payload size in exact UTF-8 bytes (NOT UTF-16 JS code units).
 * Excludes TLS, HTTP/WebSocket framing, and Firebase protocol overhead.
 */
export function estimateUtf8PayloadBytes(value: unknown): number | undefined {
  if (value === null || value === undefined) return 0;
  try {
    const json = JSON.stringify(value);
    if (json === undefined) return undefined;
    return utf8TextEncoder ? utf8TextEncoder.encode(json).byteLength : fallbackUtf8ByteLength(json);
  } catch {
    return undefined;
  }
}

/**
 * Returns true when an outgoing live RTDB publish should wait for the configured interval.
 * Does not drop data when paired with a latest-wins pending slot.
 */
export function shouldThrottleRtdbPublish(
  lastPublishedMs: number,
  nowMs: number,
  intervalMs: number
): boolean {
  const safeInterval = Math.max(0, Number.isFinite(intervalMs) ? intervalMs : 0);
  if (safeInterval <= 0 || lastPublishedMs <= 0) return false;
  if (nowMs < lastPublishedMs) return false;
  return nowMs - lastPublishedMs < safeInterval;
}

/**
 * Returns true when an optional Firestore telemetry mirror write can be skipped because
 * the telemetry digest matches the previous mirrored sample.
 */
export function shouldSkipDuplicateTelemetryMirror(
  previousDigest: string | null | undefined,
  nextDigest: string,
  dedupeEnabled = true
): boolean {
  if (!dedupeEnabled) return false;
  if (!previousDigest) return false;
  return previousDigest === nextDigest;
}

// ---------------------------------------------------------------------------
// Safe Historical Upload Batch Accumulator (never discards unuploaded records)
// ---------------------------------------------------------------------------

export class HistoryBatchAccumulator<T> {
  private pending: T[] = [];
  private lastFlushAtMs = 0;
  private readonly maxBatchSize: number;

  constructor(maxBatchSize = 25) {
    this.maxBatchSize = Math.max(1, maxBatchSize);
  }

  enqueue(item: T): void {
    this.pending.push(item);
  }

  getPendingCount(): number {
    return this.pending.length;
  }

  snapshotPending(): T[] {
    return [...this.pending];
  }

  shouldFlush(nowMs: number, intervalMs: number): boolean {
    if (this.pending.length === 0) return false;
    if (this.pending.length >= this.maxBatchSize) return true;
    if (this.lastFlushAtMs === 0) return nowMs >= intervalMs;
    return nowMs - this.lastFlushAtMs >= Math.max(1_000, intervalMs);
  }

  async flush(
    nowMs: number,
    uploader: (batch: T[]) => Promise<boolean>
  ): Promise<{ flushedCount: number; remainingCount: number; succeeded: boolean }> {
    if (this.pending.length === 0) {
      return { flushedCount: 0, remainingCount: 0, succeeded: true };
    }
    const batch = this.pending.slice(0, this.maxBatchSize);
    try {
      const ok = await uploader(batch);
      if (ok) {
        this.pending.splice(0, batch.length);
        this.lastFlushAtMs = nowMs;
        return { flushedCount: batch.length, remainingCount: this.pending.length, succeeded: true };
      }
      return { flushedCount: 0, remainingCount: this.pending.length, succeeded: false };
    } catch {
      return { flushedCount: 0, remainingCount: this.pending.length, succeeded: false };
    }
  }
}

// ---------------------------------------------------------------------------
// Persisted Real Hourly Usage Buckets (24h / 7d / 30d, local TZ calendar days)
// ---------------------------------------------------------------------------

export interface UsageBucket {
  /** UTC epoch milliseconds rounded down to the start of the hour. */
  hourStartMs: number;
  fsReads: number;
  fsWrites: number;
  fsDeletes: number;
  fsAvoided: number;
  /** Direct RTDB SDK read requests (rtdbGet). */
  rtdbReads: number;
  /** Direct RTDB SDK write requests (rtdbSet / rtdbUpdate). */
  rtdbWrites: number;
  /** RTDB onValue listener callback deliveries (distinct from app requests & billed usage). */
  rtdbCallbacks: number;
  /** Approximate serialized JSON payload bytes measured client-side (not billed wire bytes). */
  rtdbBytesEst: number;
  authEvents: number;
  authErrors: number;
}

export type UsageBucketDelta = Partial<Omit<UsageBucket, 'hourStartMs'>>;

export interface UsageRangeSummary {
  range: UsageRangeKey;
  timeZone: string;
  buckets: UsageBucket[];
  totals: {
    fsReads: number;
    fsWrites: number;
    fsDeletes: number;
    fsAvoided: number;
    rtdbReads: number;
    rtdbWrites: number;
    rtdbCallbacks: number;
    rtdbBytesEst: number;
    authEvents: number;
    authErrors: number;
  };
  bucketCount: number;
}

function emptyBucket(hourStartMs: number): UsageBucket {
  return {
    hourStartMs,
    fsReads: 0,
    fsWrites: 0,
    fsDeletes: 0,
    fsAvoided: 0,
    rtdbReads: 0,
    rtdbWrites: 0,
    rtdbCallbacks: 0,
    rtdbBytesEst: 0,
    authEvents: 0,
    authErrors: 0,
  };
}

let inMemoryBuckets: UsageBucket[] | null = null;
let bucketsDirty = false;
let lastBucketPersistAt = 0;
let lifecycleHooksAttached = false;

export function getHourBucketStart(timestampMs: number): number {
  return Math.floor(timestampMs / HOUR_MS) * HOUR_MS;
}

/**
 * Returns the epoch ms for local calendar midnight of the date containing `timestampMs`.
 * Handles DST transitions cleanly without UTC-midnight drift.
 */
export function getLocalDayStart(timestampMs: number): number {
  const d = new Date(timestampMs);
  return new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
}

export function getLocalTimeZoneName(): string {
  try {
    return Intl.DateTimeFormat().resolvedOptions().timeZone || 'Local';
  } catch {
    return 'Local';
  }
}

export function flushUsageBucketsNow(): void {
  if (!bucketsDirty || !inMemoryBuckets) return;
  const storage = safeLocalStorage();
  if (!storage) return;
  try {
    storage.setItem(FIREBASE_USAGE_BUCKETS_STORAGE_KEY, JSON.stringify(inMemoryBuckets));
    bucketsDirty = false;
    lastBucketPersistAt = Date.now();
  } catch {
    // Ignore storage quota errors silently
  }
}

function attachBrowserLifecycleFlushHooks(): void {
  if (lifecycleHooksAttached) return;
  if (typeof window === 'undefined' || typeof document === 'undefined') return;
  lifecycleHooksAttached = true;
  window.addEventListener('pagehide', () => flushUsageBucketsNow());
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden') {
      flushUsageBucketsNow();
    }
  });
}

export function loadUsageBuckets(): UsageBucket[] {
  attachBrowserLifecycleFlushHooks();
  const storage = safeLocalStorage();
  if (!storage) {
    inMemoryBuckets = [];
    return inMemoryBuckets;
  }
  try {
    const raw = storage.getItem(FIREBASE_USAGE_BUCKETS_STORAGE_KEY);
    if (!raw) {
      inMemoryBuckets = [];
      return inMemoryBuckets;
    }
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) {
      inMemoryBuckets = [];
      return inMemoryBuckets;
    }
    const valid = parsed
      .filter(
        (b): b is Partial<UsageBucket> & { hourStartMs: number } =>
          b &&
          typeof b === 'object' &&
          typeof b.hourStartMs === 'number' &&
          Number.isFinite(b.hourStartMs)
      )
      .map((b) => ({
        hourStartMs: b.hourStartMs,
        fsReads: Math.max(0, Number(b.fsReads) || 0),
        fsWrites: Math.max(0, Number(b.fsWrites) || 0),
        fsDeletes: Math.max(0, Number(b.fsDeletes) || 0),
        fsAvoided: Math.max(0, Number(b.fsAvoided) || 0),
        rtdbReads: Math.max(0, Number(b.rtdbReads) || 0),
        rtdbWrites: Math.max(0, Number(b.rtdbWrites) || 0),
        rtdbCallbacks: Math.max(0, Number(b.rtdbCallbacks) || 0),
        rtdbBytesEst: Math.max(0, Number(b.rtdbBytesEst) || 0),
        authEvents: Math.max(0, Number(b.authEvents) || 0),
        authErrors: Math.max(0, Number(b.authErrors) || 0),
      }))
      .sort((a, b) => a.hourStartMs - b.hourStartMs)
      .slice(-MAX_USAGE_BUCKETS);
    inMemoryBuckets = valid;
    bucketsDirty = false;
    return valid;
  } catch {
    inMemoryBuckets = [];
    return inMemoryBuckets;
  }
}

export function getUsageBuckets(): UsageBucket[] {
  if (!inMemoryBuckets) {
    return loadUsageBuckets();
  }
  return inMemoryBuckets;
}

function persistBuckets(force = false): void {
  bucketsDirty = true;
  const now = Date.now();
  if (!force && now - lastBucketPersistAt < 2_000) return;
  flushUsageBucketsNow();
}

export function recordUsageBucketDelta(
  delta: UsageBucketDelta,
  timestampMs = Date.now(),
  forcePersist = false
): void {
  if (!getOptimizationConfig().autoUsageMonitoring) return;
  const buckets = getUsageBuckets();
  const hourStartMs = getHourBucketStart(timestampMs);
  let target = buckets.find((b) => b.hourStartMs === hourStartMs);
  if (!target) {
    target = emptyBucket(hourStartMs);
    buckets.push(target);
    buckets.sort((a, b) => a.hourStartMs - b.hourStartMs);
    while (buckets.length > MAX_USAGE_BUCKETS) {
      buckets.shift();
    }
  }
  if (delta.fsReads) target.fsReads += Math.max(0, delta.fsReads);
  if (delta.fsWrites) target.fsWrites += Math.max(0, delta.fsWrites);
  if (delta.fsDeletes) target.fsDeletes += Math.max(0, delta.fsDeletes);
  if (delta.fsAvoided) target.fsAvoided += Math.max(0, delta.fsAvoided);
  if (delta.rtdbReads) target.rtdbReads += Math.max(0, delta.rtdbReads);
  if (delta.rtdbWrites) target.rtdbWrites += Math.max(0, delta.rtdbWrites);
  if (delta.rtdbCallbacks) target.rtdbCallbacks += Math.max(0, delta.rtdbCallbacks);
  if (delta.rtdbBytesEst) target.rtdbBytesEst += Math.max(0, delta.rtdbBytesEst);
  if (delta.authEvents) target.authEvents += Math.max(0, delta.authEvents);
  if (delta.authErrors) target.authErrors += Math.max(0, delta.authErrors);

  persistBuckets(forcePersist);
}

export function aggregateUsageBuckets(
  buckets: readonly UsageBucket[],
  range: UsageRangeKey,
  nowMs = Date.now(),
  dayStartFn: (ts: number) => number = getLocalDayStart
): UsageRangeSummary {
  const windowMs =
    range === '24h' ? 24 * HOUR_MS : range === '7d' ? 7 * 24 * HOUR_MS : 30 * 24 * HOUR_MS;
  const cutoffMs = nowMs - windowMs;

  const filtered = buckets
    .filter((b) => b.hourStartMs >= cutoffMs && b.hourStartMs <= nowMs + HOUR_MS)
    .sort((a, b) => a.hourStartMs - b.hourStartMs);

  const grouped = new Map<number, UsageBucket>();

  for (const bucket of filtered) {
    const key = range === '24h' ? getHourBucketStart(bucket.hourStartMs) : dayStartFn(bucket.hourStartMs);
    const existing = grouped.get(key) ?? emptyBucket(key);
    existing.fsReads += bucket.fsReads;
    existing.fsWrites += bucket.fsWrites;
    existing.fsDeletes += bucket.fsDeletes;
    existing.fsAvoided += bucket.fsAvoided;
    existing.rtdbReads += bucket.rtdbReads;
    existing.rtdbWrites += bucket.rtdbWrites;
    existing.rtdbCallbacks += bucket.rtdbCallbacks ?? 0;
    existing.rtdbBytesEst += bucket.rtdbBytesEst;
    existing.authEvents += bucket.authEvents;
    existing.authErrors += bucket.authErrors;
    grouped.set(key, existing);
  }

  const aggregated = Array.from(grouped.values()).sort((a, b) => a.hourStartMs - b.hourStartMs);
  const totals = aggregated.reduce(
    (acc, b) => {
      acc.fsReads += b.fsReads;
      acc.fsWrites += b.fsWrites;
      acc.fsDeletes += b.fsDeletes;
      acc.fsAvoided += b.fsAvoided;
      acc.rtdbReads += b.rtdbReads;
      acc.rtdbWrites += b.rtdbWrites;
      acc.rtdbCallbacks += b.rtdbCallbacks;
      acc.rtdbBytesEst += b.rtdbBytesEst;
      acc.authEvents += b.authEvents;
      acc.authErrors += b.authErrors;
      return acc;
    },
    {
      fsReads: 0,
      fsWrites: 0,
      fsDeletes: 0,
      fsAvoided: 0,
      rtdbReads: 0,
      rtdbWrites: 0,
      rtdbCallbacks: 0,
      rtdbBytesEst: 0,
      authEvents: 0,
      authErrors: 0,
    }
  );

  return {
    range,
    timeZone: getLocalTimeZoneName(),
    buckets: aggregated,
    totals,
    bucketCount: aggregated.length,
  };
}

export function resetUsageBucketsForTests(): void {
  inMemoryBuckets = null;
  bucketsDirty = false;
  lastBucketPersistAt = 0;
  cachedConfig = { ...DEFAULT_FIREBASE_OPTIMIZATION_CONFIG };
}

export function estimateSavedOperations(input: {
  readsAvoided: number;
  writesAvoided: number;
  duplicateFirestoreListenersPrevented: number;
  duplicateRtdbListenersShared: number;
}): {
  estimatedReadsSaved: number;
  estimatedWritesSaved: number;
  totalEstimatedSaved: number;
} {
  const estimatedReadsSaved =
    Math.max(0, input.readsAvoided) + Math.max(0, input.duplicateFirestoreListenersPrevented);
  const estimatedWritesSaved = Math.max(0, input.writesAvoided);
  return {
    estimatedReadsSaved,
    estimatedWritesSaved,
    totalEstimatedSaved:
      estimatedReadsSaved +
      estimatedWritesSaved +
      Math.max(0, input.duplicateRtdbListenersShared),
  };
}
