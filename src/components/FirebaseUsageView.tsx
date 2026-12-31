import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Activity,
  AlertTriangle,
  BarChart3,
  CheckCircle2,
  CloudOff,
  Database,
  HardDrive,
  Info,
  RefreshCw,
  RotateCcw,
  ShieldCheck,
  SlidersHorizontal,
  Users,
  Zap,
} from 'lucide-react';
import {
  aggregateUsageBuckets,
  estimateSavedOperations,
  evaluateQuotaWarnings,
  FirebaseOptimizationConfig,
  FIRESTORE_MIRROR_INTERVAL_OPTIONS_MS,
  FIRESTORE_QUOTA_PROFILES,
  FirestoreReferenceQuotaProfile,
  getFirestoreReferenceCaps,
  getOptimizationConfig,
  getUsageBuckets,
  HISTORY_BATCH_INTERVAL_OPTIONS_MS,
  HISTORY_LOAD_LIMIT_OPTIONS,
  QUOTA_WARNING_THRESHOLD_LEVELS,
  QuotaWarningThreshold,
  resetOptimizationConfig,
  RTDB_PUBLISH_INTERVAL_OPTIONS_MS,
  saveOptimizationConfig,
  subscribeOptimizationConfig,
  UsageBucket,
  UsageRangeKey,
} from '../services/firebaseOptimization';
import {
  FirestoreEfficiencySnapshot,
  getFirestoreEfficiencySnapshot,
  resetFirestoreQuotaCooldown,
  subscribeFirestoreEfficiencySnapshot,
} from '../services/firestoreQuotaGuard';
import { auth } from '../services/firebaseClient';

interface OfficialMetricsPayload {
  officialStatus: 'available' | 'unavailable' | 'unauthorized';
  projectId?: string;
  checkedAtIso?: string;
  windowHours?: number;
  reason?: string;
  prerequisites?: string[];
  metrics?: {
    firestoreReads: number | null;
    firestoreWrites: number | null;
    firestoreDeletes: number | null;
    rtdbDownloadsBytes: number | null;
    rtdbStorageBytes: number | null;
    rtdbConnections: number | null;
    rtdbLoadPercent: number | null;
    hostingBandwidthBytes: number | null;
    hostingStorageBytes: number | null;
  };
}

interface FirebaseUsageViewProps {
  firebaseUserEmail: string | null;
  firebaseProjectId: string;
  isVerifiedUser: boolean;
  localHistoryCount: number;
  onConfigChanged?: (config: FirebaseOptimizationConfig) => void;
}

type UsageSubTab = 'dashboard' | 'optimization';

function formatBytesOrUnavailable(bytes: number | null | undefined, measured = true): string {
  if (!measured || bytes === null || bytes === undefined || !Number.isFinite(bytes)) {
    return 'Unavailable';
  }
  if (bytes < 1024) return `${Math.round(bytes)} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

function formatIntervalLabel(ms: number): string {
  if (ms < 1000) return `${ms} ms`;
  if (ms < 60_000) return `${ms / 1000}s`;
  return `${Math.round(ms / 60_000)} min`;
}

function SourceBadge({ kind }: { kind: 'official' | 'estimated' | 'callbacks' | 'unavailable' }) {
  if (kind === 'official') {
    return (
      <span className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[10px] font-semibold uppercase tracking-wide bg-emerald-500/15 text-emerald-700 dark:text-emerald-400 border border-emerald-500/30">
        <CheckCircle2 className="w-3 h-3" /> Official · Billed
      </span>
    );
  }
  if (kind === 'callbacks') {
    return (
      <span className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[10px] font-semibold uppercase tracking-wide bg-purple-500/15 text-purple-700 dark:text-purple-400 border border-purple-500/30">
        <Activity className="w-3 h-3" /> Listener Callbacks
      </span>
    );
  }
  if (kind === 'estimated') {
    return (
      <span className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[10px] font-semibold uppercase tracking-wide bg-sky-500/15 text-sky-700 dark:text-sky-400 border border-sky-500/30">
        <Activity className="w-3 h-3" /> App Request / Est.
      </span>
    );
  }
  return (
    <span className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[10px] font-semibold uppercase tracking-wide bg-slate-500/15 text-slate-600 dark:text-slate-400 border border-slate-500/30">
      <CloudOff className="w-3 h-3" /> Unavailable
    </span>
  );
}

function QuotaBar({
  label,
  used,
  limit,
  thresholds,
  unitLabel,
  includedInWrites = false,
  monitoringEnabled = true,
}: {
  label: string;
  used: number;
  limit: number | null;
  thresholds: readonly QuotaWarningThreshold[];
  unitLabel: string;
  includedInWrites?: boolean;
  monitoringEnabled?: boolean;
}) {
  if (!monitoringEnabled) {
    return (
      <div className="space-y-1">
        <div className="flex items-center justify-between text-xs">
          <span className="font-medium">{label}</span>
          <span className="gp-muted font-mono">Unavailable (Monitoring paused)</span>
        </div>
      </div>
    );
  }

  const status = evaluateQuotaWarnings(used, limit, thresholds);

  if (includedInWrites) {
    return (
      <div className="space-y-1">
        <div className="flex items-center justify-between text-xs">
          <span className="font-medium">{label}</span>
          <span className="gp-muted tabular-nums">
            {status.used.toLocaleString()} docs · Included in Write Units
          </span>
        </div>
        <div className="text-[11px] gp-muted">
          Enterprise Edition bills deletes inside the 40,000 daily Write Units cap (no separate 20,000 delete quota).
        </div>
      </div>
    );
  }

  if (status.limit === null || status.percent === null || status.remaining === null) {
    return (
      <div className="space-y-1">
        <div className="flex items-center justify-between text-xs">
          <span className="font-medium">{label}</span>
          <span className="gp-muted tabular-nums">
            {status.used.toLocaleString()} docs · Cap: Unavailable
          </span>
        </div>
        <div className="text-[11px] gp-muted">{status.message}</div>
      </div>
    );
  }

  const barWidth = Math.min(100, Math.max(0, status.percent));
  const barColor =
    status.severity === 'critical'
      ? 'bg-rose-500'
      : status.severity === 'high'
      ? 'bg-orange-500'
      : status.severity === 'warning'
      ? 'bg-amber-400'
      : status.severity === 'info'
      ? 'bg-sky-400'
      : 'bg-emerald-500';

  return (
    <div className="space-y-1.5">
      <div className="flex items-center justify-between text-xs">
        <span className="font-medium">{label}</span>
        <span className="gp-muted tabular-nums">
          {status.used.toLocaleString()} / {status.limit.toLocaleString()} {unitLabel} ({status.percent.toFixed(1)}%)
        </span>
      </div>
      <div className="relative h-2.5 w-full overflow-hidden rounded-full bg-slate-500/20">
        <div
          className={`h-full rounded-full transition-all duration-300 ${barColor}`}
          style={{ width: `${barWidth}%` }}
        />
        {QUOTA_WARNING_THRESHOLD_LEVELS.map((level) => (
          <div
            key={level}
            title={`Warning threshold ${level}%`}
            className={`absolute top-0 bottom-0 w-px ${
              thresholds.includes(level) ? 'bg-white/60' : 'bg-white/20'
            }`}
            style={{ left: `${level}%` }}
          />
        ))}
      </div>
      <div className="flex items-center justify-between text-[11px] gp-muted">
        <span>Remaining (est.): {status.remaining.toLocaleString()}</span>
        <span>{status.message}</span>
      </div>
    </div>
  );
}

function UsageHistoryChart({
  buckets,
  range,
  timeZone,
}: {
  buckets: UsageBucket[];
  range: UsageRangeKey;
  timeZone: string;
}) {
  if (buckets.length === 0) {
    return (
      <div className="gp-inset rounded-xl p-6 text-center text-xs gp-muted border gp-border">
        No recorded app-level usage buckets exist for this {range.toUpperCase()} window ({timeZone}) yet.
        Real hourly counters persist locally across browser restarts as GIGAPOWERBMS operates.
      </div>
    );
  }

  const width = 640;
  const height = 170;
  const padX = 28;
  const padY = 18;
  const innerW = width - padX * 2;
  const innerH = height - padY * 2;

  const maxVal = Math.max(
    1,
    ...buckets.map((b) =>
      Math.max(b.fsReads, b.fsWrites, b.rtdbReads + b.rtdbWrites, b.rtdbCallbacks, b.fsAvoided)
    )
  );

  const slotW = innerW / Math.max(1, buckets.length);
  const barW = Math.max(3, Math.min(18, slotW * 0.2));

  const formatTick = (ts: number) => {
    const d = new Date(ts);
    if (range === '24h') {
      return `${String(d.getHours()).padStart(2, '0')}:00`;
    }
    return `${d.getMonth() + 1}/${d.getDate()}`;
  };

  return (
    <div className="space-y-2">
      <div className="overflow-x-auto">
        <svg
          viewBox={`0 0 ${width} ${height}`}
          className="w-full min-w-[320px] h-44"
          role="img"
          aria-label={`Firebase usage history graph for ${range}`}
        >
          {[0, 0.5, 1].map((frac) => {
            const y = padY + innerH * (1 - frac);
            return (
              <g key={frac}>
                <line
                  x1={padX}
                  x2={width - padX}
                  y1={y}
                  y2={y}
                  stroke="currentColor"
                  strokeOpacity={0.12}
                  strokeDasharray="3 3"
                />
                <text
                  x={padX - 4}
                  y={y + 3}
                  textAnchor="end"
                  fontSize="9"
                  fill="currentColor"
                  opacity={0.5}
                >
                  {Math.round(maxVal * frac)}
                </text>
              </g>
            );
          })}

          {buckets.map((b, idx) => {
            const cx = padX + idx * slotW + slotW / 2;
            const hRead = (b.fsReads / maxVal) * innerH;
            const hWrite = (b.fsWrites / maxVal) * innerH;
            const hRtdbReq = ((b.rtdbReads + b.rtdbWrites) / maxVal) * innerH;
            const hRtdbCb = (b.rtdbCallbacks / maxVal) * innerH;
            const showLabel =
              buckets.length <= 10 ||
              idx === 0 ||
              idx === buckets.length - 1 ||
              idx % Math.ceil(buckets.length / 6) === 0;

            return (
              <g key={b.hourStartMs}>
                <rect
                  x={cx - barW * 2}
                  y={padY + innerH - hRead}
                  width={barW}
                  height={Math.max(1, hRead)}
                  rx={2}
                  fill="#38bdf8"
                  opacity={0.9}
                >
                  <title>{`${formatTick(b.hourStartMs)} · Firestore Reads: ${b.fsReads}`}</title>
                </rect>
                <rect
                  x={cx - barW * 0.9}
                  y={padY + innerH - hWrite}
                  width={barW}
                  height={Math.max(1, hWrite)}
                  rx={2}
                  fill="#10b981"
                  opacity={0.9}
                >
                  <title>{`${formatTick(b.hourStartMs)} · Firestore Writes: ${b.fsWrites}`}</title>
                </rect>
                <rect
                  x={cx + barW * 0.2}
                  y={padY + innerH - hRtdbReq}
                  width={barW}
                  height={Math.max(1, hRtdbReq)}
                  rx={2}
                  fill="#f59e0b"
                  opacity={0.9}
                >
                  <title>{`${formatTick(b.hourStartMs)} · RTDB App Requests: ${b.rtdbReads + b.rtdbWrites}`}</title>
                </rect>
                <rect
                  x={cx + barW * 1.3}
                  y={padY + innerH - hRtdbCb}
                  width={barW}
                  height={Math.max(1, hRtdbCb)}
                  rx={2}
                  fill="#a855f7"
                  opacity={0.85}
                >
                  <title>{`${formatTick(b.hourStartMs)} · RTDB Listener Callbacks: ${b.rtdbCallbacks}`}</title>
                </rect>
                {showLabel && (
                  <text
                    x={cx}
                    y={height - 4}
                    textAnchor="middle"
                    fontSize="9"
                    fill="currentColor"
                    opacity={0.6}
                  >
                    {formatTick(b.hourStartMs)}
                  </text>
                )}
              </g>
            );
          })}
        </svg>
      </div>
      <div className="flex flex-wrap items-center gap-4 text-[11px] gp-muted">
        <span className="inline-flex items-center gap-1.5">
          <span className="w-2.5 h-2.5 rounded-sm bg-sky-400" /> FS Reads
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="w-2.5 h-2.5 rounded-sm bg-emerald-500" /> FS Writes
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="w-2.5 h-2.5 rounded-sm bg-amber-500" /> RTDB Requests
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="w-2.5 h-2.5 rounded-sm bg-purple-500" /> RTDB Callbacks
        </span>
        <span className="ml-auto font-mono text-[10px]">TZ: {timeZone}</span>
      </div>
    </div>
  );
}

export const FirebaseUsageView: React.FC<FirebaseUsageViewProps> = ({
  firebaseUserEmail,
  firebaseProjectId,
  isVerifiedUser,
  localHistoryCount,
  onConfigChanged,
}) => {
  const [subTab, setSubTab] = useState<UsageSubTab>('dashboard');
  const [range, setRange] = useState<UsageRangeKey>('24h');
  const [eff, setEff] = useState<FirestoreEfficiencySnapshot>(() =>
    getFirestoreEfficiencySnapshot()
  );
  const [optConfig, setOptConfig] = useState<FirebaseOptimizationConfig>(() =>
    getOptimizationConfig()
  );
  const [buckets, setBuckets] = useState<UsageBucket[]>(() => getUsageBuckets());
  const [official, setOfficial] = useState<OfficialMetricsPayload | null>(null);
  const [officialLoading, setOfficialLoading] = useState(false);

  useEffect(() => {
    const unsubEff = subscribeFirestoreEfficiencySnapshot((snap) => {
      setEff(snap);
      setBuckets([...getUsageBuckets()]);
    });
    const unsubOpt = subscribeOptimizationConfig((cfg) => {
      setOptConfig(cfg);
      onConfigChanged?.(cfg);
    });
    return () => {
      unsubEff();
      unsubOpt();
    };
  }, [onConfigChanged]);

  const fetchOfficialMetrics = useCallback(async () => {
    const user = auth.currentUser;
    if (!user || !isVerifiedUser) {
      setOfficial({
        officialStatus: 'unauthorized',
        reason: 'Sign in with your verified Google account to check server-side Cloud Monitoring status.',
      });
      return;
    }
    setOfficialLoading(true);
    try {
      const idToken = await user.getIdToken();
      const resp = await fetch('/api/firebase-usage/official', {
        headers: { Authorization: `Bearer ${idToken}` },
      });
      const data = (await resp.json()) as OfficialMetricsPayload;
      setOfficial(data);
    } catch {
      setOfficial({
        officialStatus: 'unavailable',
        reason: 'Could not reach the authenticated monitoring endpoint. Official metrics remain unavailable.',
      });
    } finally {
      setOfficialLoading(false);
    }
  }, [isVerifiedUser]);

  useEffect(() => {
    if (subTab === 'dashboard' && isVerifiedUser && !official) {
      void fetchOfficialMetrics();
    }
  }, [subTab, isVerifiedUser, official, fetchOfficialMetrics]);

  const caps = useMemo(
    () => getFirestoreReferenceCaps(optConfig.referenceQuotaProfile),
    [optConfig.referenceQuotaProfile]
  );
  const rangeSummary = useMemo(() => aggregateUsageBuckets(buckets, range), [buckets, range]);
  const savings = useMemo(
    () =>
      estimateSavedOperations({
        readsAvoided: eff.readsAvoided,
        writesAvoided: eff.writesAvoided,
        duplicateFirestoreListenersPrevented: eff.duplicateFirestoreListenersPrevented,
        duplicateRtdbListenersShared: eff.duplicateRtdbListenersShared,
      }),
    [eff]
  );

  const readWarning = useMemo(
    () =>
      evaluateQuotaWarnings(
        eff.totalReadsInitiated,
        caps.readLimit,
        optConfig.warningThresholds
      ),
    [eff.totalReadsInitiated, caps.readLimit, optConfig.warningThresholds]
  );
  const effectiveWriteCount = caps.deletesCountInWrites
    ? eff.totalWritesInitiated + eff.totalDeletesInitiated
    : eff.totalWritesInitiated;
  const writeWarning = useMemo(
    () =>
      evaluateQuotaWarnings(
        effectiveWriteCount,
        caps.writeLimit,
        optConfig.warningThresholds
      ),
    [effectiveWriteCount, caps.writeLimit, optConfig.warningThresholds]
  );

  const updateOpt = (patch: Partial<FirebaseOptimizationConfig>) => {
    const updated = saveOptimizationConfig(patch);
    setOptConfig(updated);
    onConfigChanged?.(updated);
  };

  const toggleThreshold = (level: QuotaWarningThreshold) => {
    const exists = optConfig.warningThresholds.includes(level);
    const next = exists
      ? optConfig.warningThresholds.filter((t) => t !== level)
      : [...optConfig.warningThresholds, level].sort((a, b) => a - b);
    updateOpt({ warningThresholds: next });
  };

  return (
    <div className="space-y-4">
      {/* Header & Sub-tabs */}
      <div className="gp-surface rounded-2xl border gp-border p-4 flex flex-col sm:flex-row sm:items-center sm:justify-between gap-3">
        <div>
          <div className="flex items-center gap-2">
            <BarChart3 className="w-5 h-5 gp-accent-text" />
            <h2 className="text-lg font-bold tracking-tight">Firebase Usage & Optimization</h2>
          </div>
          <p className="text-xs gp-muted mt-0.5">
            Project <span className="font-mono">{firebaseProjectId}</span> · Monitoring generates zero Firebase traffic.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => setSubTab('dashboard')}
            className={`px-3 py-1.5 rounded-xl text-xs font-semibold border transition ${
              subTab === 'dashboard'
                ? 'gp-accent-bg text-white border-transparent'
                : 'gp-inset gp-border gp-muted hover:opacity-90'
            }`}
          >
            Usage Dashboard
          </button>
          <button
            type="button"
            onClick={() => setSubTab('optimization')}
            className={`inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl text-xs font-semibold border transition ${
              subTab === 'optimization'
                ? 'gp-accent-bg text-white border-transparent'
                : 'gp-inset gp-border gp-muted hover:opacity-90'
            }`}
          >
            <SlidersHorizontal className="w-3.5 h-3.5" /> Optimization
          </button>
        </div>
      </div>

      {/* Warning Banner when any enabled threshold is crossed */}
      {(readWarning.highestThresholdCrossed !== null ||
        writeWarning.highestThresholdCrossed !== null ||
        eff.cooldownActive) && (
        <div className="rounded-xl border border-amber-500/40 bg-amber-500/10 p-3 flex items-start gap-2.5 text-xs">
          <AlertTriangle className="w-4 h-4 text-amber-400 shrink-0 mt-0.5" />
          <div className="space-y-0.5">
            <div className="font-semibold text-amber-800 dark:text-amber-300">
              {eff.cooldownActive
                ? `Firestore Quota Cooldown Active (${eff.cooldownRemainingSeconds}s remaining)`
                : 'Usage Warning Threshold Reached'}
            </div>
            <div className="gp-muted">
              Reads: {readWarning.percent !== null ? `${readWarning.percent.toFixed(1)}%` : 'Unavailable'} · Writes:{' '}
              {writeWarning.percent !== null ? `${writeWarning.percent.toFixed(1)}%` : 'Unavailable'} of selected reference profile.
              Physical BLE acquisition, RTDB primary telemetry, and the 60% low-battery alarm remain unaffected.
            </div>
          </div>
          {eff.cooldownActive && (
            <button
              type="button"
              onClick={resetFirestoreQuotaCooldown}
              className="ml-auto px-2.5 py-1 rounded-lg bg-amber-500/20 border border-amber-500/40 text-amber-800 dark:text-amber-200 font-semibold hover:bg-amber-500/30 cursor-pointer"
            >
              Clear Cooldown
            </button>
          )}
        </div>
      )}

      {subTab === 'dashboard' ? (
        <div className="space-y-4">
          {/* Official Backend Monitoring Status Card */}
          <div className="gp-surface rounded-2xl border gp-border p-4 space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                <ShieldCheck className="w-4 h-4 gp-accent-text" />
                <h3 className="text-sm font-semibold">Official Firebase / Cloud Monitoring (Billed)</h3>
                <SourceBadge
                  kind={official?.officialStatus === 'available' ? 'official' : 'unavailable'}
                />
              </div>
              <button
                type="button"
                onClick={() => void fetchOfficialMetrics()}
                disabled={officialLoading}
                className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg text-xs border gp-border gp-inset hover:opacity-90 disabled:opacity-50"
              >
                <RefreshCw className={`w-3.5 h-3.5 ${officialLoading ? 'animate-spin' : ''}`} />
                Refresh Official
              </button>
            </div>
            <p className="text-xs gp-muted">
              {official?.reason ??
                'Official billed metrics require an authenticated backend with server-only Cloud Monitoring access. Browser and APK bundles never hold service-account keys.'}
            </p>
            <div className="grid grid-cols-2 sm:grid-cols-4 gap-2 text-xs">
              <div className="gp-inset rounded-xl p-2.5 border gp-border">
                <div className="gp-muted text-[10px] uppercase">Official Reads (24h)</div>
                <div className="font-mono font-semibold mt-0.5">
                  {official?.metrics?.firestoreReads !== null &&
                  official?.metrics?.firestoreReads !== undefined
                    ? official.metrics.firestoreReads.toLocaleString()
                    : 'Unavailable'}
                </div>
              </div>
              <div className="gp-inset rounded-xl p-2.5 border gp-border">
                <div className="gp-muted text-[10px] uppercase">Official Writes (24h)</div>
                <div className="font-mono font-semibold mt-0.5">
                  {official?.metrics?.firestoreWrites !== null &&
                  official?.metrics?.firestoreWrites !== undefined
                    ? official.metrics.firestoreWrites.toLocaleString()
                    : 'Unavailable'}
                </div>
              </div>
              <div className="gp-inset rounded-xl p-2.5 border gp-border">
                <div className="gp-muted text-[10px] uppercase">RTDB Storage</div>
                <div className="font-mono font-semibold mt-0.5">
                  {formatBytesOrUnavailable(
                    official?.metrics?.rtdbStorageBytes,
                    official?.metrics?.rtdbStorageBytes !== null &&
                      official?.metrics?.rtdbStorageBytes !== undefined
                  )}
                </div>
              </div>
              <div className="gp-inset rounded-xl p-2.5 border gp-border">
                <div className="gp-muted text-[10px] uppercase">Hosting Bandwidth</div>
                <div className="font-mono font-semibold mt-0.5">
                  {formatBytesOrUnavailable(
                    official?.metrics?.hostingBandwidthBytes,
                    official?.metrics?.hostingBandwidthBytes !== null &&
                      official?.metrics?.hostingBandwidthBytes !== undefined
                  )}
                </div>
              </div>
            </div>
          </div>

          {/* Firestore Quota & App-Level Operations */}
          <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
            <div className="gp-surface rounded-2xl border gp-border p-4 space-y-3">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex items-center gap-2">
                  <Database className="w-4 h-4 gp-accent-text" />
                  <h3 className="text-sm font-semibold">Firestore Reference Cap</h3>
                </div>
                <SourceBadge kind={caps.profile === 'unverified' ? 'unavailable' : 'estimated'} />
              </div>
              <QuotaBar
                label="Document Reads"
                used={eff.totalReadsInitiated}
                limit={caps.readLimit}
                thresholds={optConfig.warningThresholds}
                unitLabel={caps.unitLabel}
                monitoringEnabled={optConfig.autoUsageMonitoring}
              />
              <QuotaBar
                label={caps.deletesCountInWrites ? 'Document Writes + Deletes' : 'Document Writes'}
                used={effectiveWriteCount}
                limit={caps.writeLimit}
                thresholds={optConfig.warningThresholds}
                unitLabel={caps.unitLabel}
                monitoringEnabled={optConfig.autoUsageMonitoring}
              />
              <QuotaBar
                label="Document Deletes"
                used={eff.totalDeletesInitiated}
                limit={caps.deleteLimit}
                thresholds={optConfig.warningThresholds}
                unitLabel={caps.unitLabel}
                includedInWrites={caps.deletesCountInWrites}
                monitoringEnabled={optConfig.autoUsageMonitoring}
              />
              <div className="text-[11px] gp-muted flex items-start gap-1.5 pt-1">
                <Info className="w-3.5 h-3.5 shrink-0 mt-0.5" />
                <span>{caps.note}</span>
              </div>
            </div>

            {/* Distinct RTDB Listener Callbacks vs App Requests vs Payload Bytes vs Official */}
            <div className="gp-surface rounded-2xl border gp-border p-4 space-y-3">
              <div className="flex items-center justify-between">
                <div className="flex items-center gap-2">
                  <Zap className="w-4 h-4 gp-accent-text" />
                  <h3 className="text-sm font-semibold">RTDB Breakdown & Savings</h3>
                </div>
                <SourceBadge kind="estimated" />
              </div>
              <div className="grid grid-cols-2 gap-2.5 text-xs">
                <div className="gp-inset rounded-xl p-3 border gp-border">
                  <div className="gp-muted text-[10px] uppercase">Listener Callbacks</div>
                  <div className="font-mono text-base font-bold mt-0.5">
                    {optConfig.autoUsageMonitoring
                      ? eff.rtdbListenerCallbackCount.toLocaleString()
                      : 'Unavailable'}
                  </div>
                  <div className="gp-muted text-[10px]">Local onValue deliveries</div>
                </div>
                <div className="gp-inset rounded-xl p-3 border gp-border">
                  <div className="gp-muted text-[10px] uppercase">Direct App Requests</div>
                  <div className="font-mono text-base font-bold mt-0.5">
                    {optConfig.autoUsageMonitoring
                      ? (eff.rtdbReadsInitiated + eff.rtdbWritesInitiated).toLocaleString()
                      : 'Unavailable'}
                  </div>
                  <div className="gp-muted text-[10px]">
                    {optConfig.autoUsageMonitoring
                      ? `${eff.rtdbReadsInitiated} get · ${eff.rtdbWritesInitiated} set/update`
                      : 'Monitoring paused'}
                  </div>
                </div>
                <div className="gp-inset rounded-xl p-3 border gp-border">
                  <div className="gp-muted text-[10px] uppercase">Est. UTF-8 Payload</div>
                  <div className="font-mono text-base font-bold mt-0.5">
                    {optConfig.autoUsageMonitoring
                      ? formatBytesOrUnavailable(eff.rtdbBytesEstimated, eff.rtdbBytesMeasured)
                      : 'Unavailable'}
                  </div>
                  <div className="gp-muted text-[10px]">Approx. UTF-8 JSON, excludes TLS/framing</div>
                </div>
                <div className="gp-inset rounded-xl p-3 border gp-border">
                  <div className="gp-muted text-[10px] uppercase">Official RTDB Load</div>
                  <div className="font-mono text-base font-bold mt-0.5">
                    {official?.metrics?.rtdbLoadPercent !== null &&
                    official?.metrics?.rtdbLoadPercent !== undefined
                      ? `${official.metrics.rtdbLoadPercent.toFixed(1)}%`
                      : 'Unavailable'}
                  </div>
                  <div className="gp-muted text-[10px]">
                    Connections:{' '}
                    {official?.metrics?.rtdbConnections !== null &&
                    official?.metrics?.rtdbConnections !== undefined
                      ? official.metrics.rtdbConnections
                      : 'Unavailable'}
                  </div>
                </div>
              </div>

              <div className="grid grid-cols-2 gap-2.5 text-xs pt-1">
                <div className="gp-inset rounded-xl p-2.5 border gp-border flex items-center gap-2">
                  <Users className="w-4 h-4 gp-accent-text shrink-0" />
                  <div>
                    <div className="font-semibold">
                      {optConfig.autoUsageMonitoring
                        ? `Auth: ${eff.authEventCount} events (${eff.authErrorCount} err)`
                        : 'Auth: Unavailable'}
                    </div>
                    <div className="gp-muted text-[10px] truncate max-w-[160px]">
                      {firebaseUserEmail ?? 'Signed out'}
                    </div>
                  </div>
                </div>
                <div className="gp-inset rounded-xl p-2.5 border gp-border flex items-center gap-2">
                  <HardDrive className="w-4 h-4 gp-accent-text shrink-0" />
                  <div>
                    <div className="font-semibold">
                      {optConfig.autoUsageMonitoring ? 'Est. Ops Saved' : 'Est. Ops Saved: Unavailable'}
                    </div>
                    <div className="gp-muted text-[10px]">
                      {optConfig.autoUsageMonitoring
                        ? `${savings.estimatedReadsSaved} reads · ${savings.estimatedWritesSaved} writes · ${localHistoryCount} cached`
                        : `Monitoring paused · ${localHistoryCount} cached`}
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </div>

          {/* Historical Usage Graphs (24h / 7d / 30d) */}
          <div className="gp-surface rounded-2xl border gp-border p-4 space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                <h3 className="text-sm font-semibold">Historical Usage (App-Tracked Buckets)</h3>
                <SourceBadge kind="estimated" />
              </div>
              <div className="flex items-center gap-1 gp-inset rounded-xl p-1 border gp-border">
                {(['24h', '7d', '30d'] as UsageRangeKey[]).map((key) => (
                  <button
                    key={key}
                    type="button"
                    onClick={() => setRange(key)}
                    className={`px-2.5 py-1 rounded-lg text-[11px] font-semibold uppercase transition ${
                      range === key ? 'gp-accent-bg text-white' : 'gp-muted hover:opacity-90'
                    }`}
                  >
                    {key}
                  </button>
                ))}
              </div>
            </div>

            <UsageHistoryChart
              buckets={rangeSummary.buckets}
              range={range}
              timeZone={rangeSummary.timeZone}
            />

            <div className="grid grid-cols-2 sm:grid-cols-6 gap-2 text-[11px] pt-1">
              <div className="gp-inset rounded-lg p-2 border gp-border">
                <span className="gp-muted block">FS Reads</span>
                <span className="font-mono font-semibold">{rangeSummary.totals.fsReads}</span>
              </div>
              <div className="gp-inset rounded-lg p-2 border gp-border">
                <span className="gp-muted block">FS Writes</span>
                <span className="font-mono font-semibold">{rangeSummary.totals.fsWrites}</span>
              </div>
              <div className="gp-inset rounded-lg p-2 border gp-border">
                <span className="gp-muted block">FS Deletes</span>
                <span className="font-mono font-semibold">{rangeSummary.totals.fsDeletes}</span>
              </div>
              <div className="gp-inset rounded-lg p-2 border gp-border">
                <span className="gp-muted block">RTDB Req</span>
                <span className="font-mono font-semibold">
                  {rangeSummary.totals.rtdbReads + rangeSummary.totals.rtdbWrites}
                </span>
              </div>
              <div className="gp-inset rounded-lg p-2 border gp-border">
                <span className="gp-muted block">RTDB CBs</span>
                <span className="font-mono font-semibold">{rangeSummary.totals.rtdbCallbacks}</span>
              </div>
              <div className="gp-inset rounded-lg p-2 border gp-border">
                <span className="gp-muted block">Ops Avoided</span>
                <span className="font-mono font-semibold text-emerald-600 dark:text-emerald-400">
                  {rangeSummary.totals.fsAvoided}
                </span>
              </div>
            </div>
          </div>

          {/* Active Listeners Table */}
          <div className="gp-surface rounded-2xl border gp-border p-4 space-y-2.5">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <h3 className="text-sm font-semibold">
                {optConfig.autoUsageMonitoring
                  ? `Shared Active Listeners (${eff.activeFirestoreListenerCount} Firestore · ${eff.activeRtdbListenerCount} RTDB)`
                  : 'Shared Active Listeners (Unavailable — monitoring paused)'}
              </h3>
              <span className="text-[11px] gp-muted">
                {optConfig.autoUsageMonitoring
                  ? `Prevented ${eff.duplicateFirestoreListenersPrevented} duplicate FS · Shared ${eff.duplicateRtdbListenersShared} RTDB`
                  : 'Monitoring paused'}
              </span>
            </div>
            <p className="text-[11px] gp-muted">
              Tracks the 5 shared RTDB hub paths (telemetry, gateway status, meta, configuration, commands). Low-battery alarm config/state and SDK .info/* listeners are kept isolated and untouched.
            </p>
            {eff.activeFirestoreListeners.length === 0 && eff.activeRtdbListeners.length === 0 ? (
              <p className="text-xs gp-muted">No active shared listeners registered right now.</p>
            ) : (
              <div className="overflow-x-auto">
                <table className="w-full text-left text-xs">
                  <thead>
                    <tr className="border-b gp-border gp-muted text-[10px] uppercase">
                      <th className="py-1.5 pr-3">Store</th>
                      <th className="py-1.5 pr-3">Path</th>
                      <th className="py-1.5 pr-3">Refs</th>
                      <th className="py-1.5">Callbacks</th>
                    </tr>
                  </thead>
                  <tbody>
                    {[...eff.activeRtdbListeners, ...eff.activeFirestoreListeners].map((l) => (
                      <tr key={`${l.store}:${l.key}`} className="border-b gp-border/50 last:border-0">
                        <td className="py-1.5 pr-3 font-mono font-semibold">{l.store}</td>
                        <td className="py-1.5 pr-3 font-mono text-[11px] gp-muted truncate max-w-[260px]">
                          {l.path}
                        </td>
                        <td className="py-1.5 pr-3 font-mono">{l.refCount}</td>
                        <td className="py-1.5 font-mono">{l.callbackCount}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        </div>
      ) : (
        /* Optimization Settings Sub-tab */
        <div className="space-y-4">
          <div className="gp-surface rounded-2xl border gp-border p-4 space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div>
                <h3 className="text-sm font-semibold">Automatic Optimization Controls</h3>
                <p className="text-xs gp-muted">
                  Stored locally in a dedicated preference key. Never affects Bluetooth acquisition, reconnect rules, offline queues, or the 60% low-battery alarm.
                </p>
              </div>
              <button
                type="button"
                onClick={() => {
                  const def = resetOptimizationConfig();
                  setOptConfig(def);
                  onConfigChanged?.(def);
                }}
                className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl text-xs font-semibold border gp-border gp-inset hover:opacity-90"
              >
                <RotateCcw className="w-3.5 h-3.5" /> Reset Defaults
              </button>
            </div>

            {/* Verified Firestore Database Edition Profile */}
            <label className="gp-inset rounded-xl p-3 border gp-border block space-y-1.5 text-xs">
              <div className="font-semibold">Firestore Free-Tier Reference Profile</div>
              <select
                value={optConfig.referenceQuotaProfile}
                onChange={(e) =>
                  updateOpt({
                    referenceQuotaProfile: e.target.value as FirestoreReferenceQuotaProfile,
                  })
                }
                className="w-full rounded-lg border gp-border bg-transparent px-2.5 py-1.5 text-xs"
              >
                {(Object.keys(FIRESTORE_QUOTA_PROFILES) as FirestoreReferenceQuotaProfile[]).map(
                  (key) => (
                    <option key={key} value={key} className="text-slate-900">
                      {FIRESTORE_QUOTA_PROFILES[key].label}
                    </option>
                  )
                )}
              </select>
              <div className="gp-muted text-[11px]">{caps.note}</div>
            </label>

            <div className="grid grid-cols-1 md:grid-cols-2 gap-3 text-xs">
              <label className="gp-inset rounded-xl p-3 border gp-border space-y-1.5">
                <div className="font-semibold">RTDB Live Publish Interval</div>
                <select
                  value={optConfig.rtdbPublishIntervalMs}
                  onChange={(e) => updateOpt({ rtdbPublishIntervalMs: Number(e.target.value) })}
                  className="w-full rounded-lg border gp-border bg-transparent px-2.5 py-1.5 text-xs"
                >
                  {RTDB_PUBLISH_INTERVAL_OPTIONS_MS.map((ms) => (
                    <option key={ms} value={ms} className="text-slate-900">
                      {formatIntervalLabel(ms)}
                    </option>
                  ))}
                </select>
                <div className="gp-muted text-[11px]">
                  Controls cloud upload cadence only. Physical JK BMS BLE reading stays full-speed.
                </div>
              </label>

              <label className="gp-inset rounded-xl p-3 border gp-border space-y-1.5">
                <div className="font-semibold">Firestore Mirror Interval</div>
                <select
                  value={optConfig.firestoreMirrorIntervalMs}
                  onChange={(e) => updateOpt({ firestoreMirrorIntervalMs: Number(e.target.value) })}
                  className="w-full rounded-lg border gp-border bg-transparent px-2.5 py-1.5 text-xs"
                >
                  {FIRESTORE_MIRROR_INTERVAL_OPTIONS_MS.map((ms) => (
                    <option key={ms} value={ms} className="text-slate-900">
                      {formatIntervalLabel(ms)}
                    </option>
                  ))}
                </select>
                <div className="gp-muted text-[11px]">
                  Reduces Firestore write quota by spacing out optional mirrors while RTDB delivers live updates.
                </div>
              </label>

              <label className="gp-inset rounded-xl p-3 border gp-border space-y-1.5 opacity-65">
                <div className="flex items-center justify-between gap-2">
                  <div className="font-semibold">Historical Batching Interval</div>
                  <span className="text-[10px] font-semibold uppercase tracking-wide gp-muted">
                    Unavailable
                  </span>
                </div>
                <select
                  value={optConfig.historyBatchIntervalMs}
                  disabled
                  aria-disabled="true"
                  className="w-full rounded-lg border gp-border bg-transparent px-2.5 py-1.5 text-xs cursor-not-allowed"
                >
                  {HISTORY_BATCH_INTERVAL_OPTIONS_MS.map((ms) => (
                    <option key={ms} value={ms} className="text-slate-900">
                      {formatIntervalLabel(ms)}
                    </option>
                  ))}
                </select>
                <div className="gp-muted text-[11px]">
                  Unavailable in live-only mode — Web Dashboard reads paginated history on demand and does not run a background history batch uploader.
                </div>
              </label>

              <label className="gp-inset rounded-xl p-3 border gp-border space-y-1.5">
                <div className="font-semibold">History Dashboard Page Limit</div>
                <select
                  value={optConfig.historyLoadLimit}
                  onChange={(e) => updateOpt({ historyLoadLimit: Number(e.target.value) })}
                  className="w-full rounded-lg border gp-border bg-transparent px-2.5 py-1.5 text-xs"
                >
                  {HISTORY_LOAD_LIMIT_OPTIONS.map((n) => (
                    <option key={n} value={n} className="text-slate-900">
                      {n} records per page
                    </option>
                  ))}
                </select>
                <div className="gp-muted text-[11px]">
                  Caps Firestore document reads per history page request.
                </div>
              </label>
            </div>

            {/* Toggles */}
            <div className="grid grid-cols-1 md:grid-cols-2 gap-2.5 text-xs">
              {[
                {
                  key: 'firestoreSyncEnabled' as const,
                  title: 'Optional Firestore Telemetry & Config Mirror',
                  desc: 'When off, RTDB remains the live primary database and local BLE / 60% alarm continue uninterrupted.',
                },
                {
                  key: 'autoUsageMonitoring' as const,
                  title: 'Automatic Usage Monitoring',
                  desc: 'Records genuine app-level Firestore, RTDB, and Auth counters in local hourly buckets.',
                },
                {
                  key: 'dedupeConfigWrites' as const,
                  title: 'Avoid Duplicate Config Writes',
                  desc: 'Computes payload signature before writing configuration/active and skips identical uploads.',
                },
                {
                  key: 'dedupeTelemetryWrites' as const,
                  title: 'Avoid Duplicate Telemetry Writes',
                  desc: 'Skips redundant mirror writes when pack readings have not changed.',
                },
                {
                  key: 'latestWinsLiveTelemetry' as const,
                  title: 'Latest-Wins Live RTDB Telemetry',
                  desc: 'Always On (architectural invariant) — live RTDB publishes fresh values only and never replays stale offline packets.',
                  lockedOn: true,
                },
                {
                  key: 'pruneInactiveListeners' as const,
                  title: 'Share & Clean Up Inactive Listeners',
                  desc: 'Reuses identical RTDB/Firestore subscriptions and unsubscribes unused references.',
                  lockedOn: false,
                },
              ].map((item) => {
                const isLocked = 'lockedOn' in item && item.lockedOn === true;
                return (
                  <label
                    key={item.key}
                    className={`gp-inset rounded-xl p-3 border gp-border flex items-start justify-between gap-3 ${
                      isLocked ? 'opacity-75 cursor-not-allowed' : 'cursor-pointer'
                    }`}
                  >
                    <div className="space-y-0.5">
                      <div className="flex items-center gap-2">
                        <span className="font-semibold">{item.title}</span>
                        {isLocked && (
                          <span className="text-[10px] font-semibold uppercase tracking-wide gp-muted">
                            Always On
                          </span>
                        )}
                      </div>
                      <div className="gp-muted text-[11px]">{item.desc}</div>
                    </div>
                    <input
                      type="checkbox"
                      checked={isLocked ? true : optConfig[item.key]}
                      disabled={isLocked}
                      aria-disabled={isLocked || undefined}
                      onChange={(e) => {
                        if (!isLocked) {
                          updateOpt({ [item.key]: e.target.checked });
                        }
                      }}
                      className="mt-1 h-4 w-4 accent-sky-500"
                    />
                  </label>
                );
              })}
            </div>

            {/* Warning Thresholds */}
            <div className="gp-inset rounded-xl p-3 border gp-border space-y-2">
              <div className="text-xs font-semibold">Usage Warning Thresholds</div>
              <div className="flex flex-wrap gap-2">
                {QUOTA_WARNING_THRESHOLD_LEVELS.map((level) => {
                  const active = optConfig.warningThresholds.includes(level);
                  return (
                    <button
                      key={level}
                      type="button"
                      onClick={() => toggleThreshold(level)}
                      className={`px-3 py-1 rounded-lg text-xs font-semibold border transition ${
                        active
                          ? 'gp-accent-bg text-white border-transparent'
                          : 'bg-transparent gp-border gp-muted'
                      }`}
                    >
                      {level}%
                    </button>
                  );
                })}
              </div>
              <div className="text-[11px] gp-muted">
                Estimated savings this session: <span className="font-semibold text-emerald-600 dark:text-emerald-400">{savings.estimatedReadsSaved} reads</span> and{' '}
                <span className="font-semibold text-emerald-600 dark:text-emerald-400">{savings.estimatedWritesSaved} writes</span> avoided.
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
