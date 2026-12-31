import React, { useEffect, useState } from 'react';
import { Activity, AlertTriangle, Database, RefreshCw, ShieldCheck } from 'lucide-react';
import {
  FirestoreEfficiencySnapshot,
  FirestoreReadCategory,
  getFirestoreEfficiencySnapshot,
  resetFirestoreQuotaCooldown,
  subscribeFirestoreEfficiencySnapshot,
} from '../services/firestoreQuotaGuard';

interface FirestoreReadDiagnosticsPanelProps {
  onRetryFirestore?: () => void;
}

const CATEGORY_LABELS: Array<{ key: FirestoreReadCategory; label: string }> = [
  { key: 'ownership', label: 'Ownership' },
  { key: 'profile', label: 'Profile' },
  { key: 'metadata', label: 'Metadata' },
  { key: 'configuration', label: 'Config' },
  { key: 'history', label: 'History' },
  { key: 'commands', label: 'Commands' },
  { key: 'probes', label: 'Probes' },
  { key: 'connectivity', label: 'Connectivity' },
  { key: 'other', label: 'Other' },
];

function formatShortIso(iso: string | null): string {
  if (!iso) return '--';
  const parsed = Date.parse(iso);
  if (!Number.isFinite(parsed)) return '--';
  return new Date(parsed).toLocaleTimeString();
}

export const FirestoreReadDiagnosticsPanel: React.FC<FirestoreReadDiagnosticsPanelProps> = ({
  onRetryFirestore,
}) => {
  const [snap, setSnap] = useState<FirestoreEfficiencySnapshot>(() =>
    getFirestoreEfficiencySnapshot()
  );

  useEffect(() => {
    return subscribeFirestoreEfficiencySnapshot(setSnap);
  }, []);

  const handleRetry = () => {
    resetFirestoreQuotaCooldown();
    onRetryFirestore?.();
  };

  return (
    <section className="gp-surface rounded-2xl border gp-border p-5 space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-2.5">
          <Database className="w-4 h-4 gp-accent-text" />
          <div>
            <h2 className="font-display text-sm font-semibold">
              Firebase Read &amp; Listener Efficiency Diagnostics
            </h2>
            <p className="text-[11px] gp-muted">
              Live RTDB stream sharing, session cache hits, and application-initiated Firestore SDK counters.
            </p>
          </div>
        </div>

        <div className="flex items-center gap-2">
          <span
            className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg border font-mono text-[11px] font-semibold ${
              snap.cooldownActive
                ? 'border-amber-500/40 bg-amber-500/10 text-amber-700 dark:text-amber-300'
                : 'border-emerald-500/35 bg-emerald-500/10 text-emerald-700 dark:text-emerald-400'
            }`}
          >
            {snap.cooldownActive ? (
              <>
                <AlertTriangle className="w-3 h-3" />
                <span>QUOTA COOLDOWN ({snap.cooldownRemainingSeconds}s)</span>
              </>
            ) : (
              <>
                <ShieldCheck className="w-3 h-3" />
                <span>SPARK OPTIMIZED</span>
              </>
            )}
          </span>

          {(snap.cooldownActive || snap.quotaErrorCount > 0) && (
            <button
              type="button"
              onClick={handleRetry}
              className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg border gp-accent-soft hover:opacity-90 font-mono text-[11px] font-semibold cursor-pointer"
            >
              <RefreshCw className="w-3 h-3" />
              <span>Retry Firestore</span>
            </button>
          )}
        </div>
      </div>

      {/* Primary KPI Grid */}
      <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 text-xs font-mono">
        <div className="gp-inset rounded-xl border gp-border p-3.5">
          <div className="text-[11px] gp-muted">
            App-Initiated FS Reads
          </div>
          <div className="mt-1 text-lg font-bold tabular-nums">
            {snap.totalReadsInitiated}
          </div>
          <div className="text-[10px] gp-muted mt-0.5 truncate">
            Last OK: {formatShortIso(snap.lastSuccessfulReadIso)}
          </div>
        </div>

        <div className="gp-inset rounded-xl border gp-border p-3.5">
          <div className="text-[11px] gp-muted">
            FS Reads Avoided
          </div>
          <div className="mt-1 text-lg font-bold text-emerald-600 dark:text-emerald-400 tabular-nums">
            {snap.readsAvoided}
          </div>
          <div className="text-[10px] gp-muted mt-0.5">
            Cache + RTDB offload
          </div>
        </div>

        <div className="gp-inset rounded-xl border gp-border p-3.5">
          <div className="text-[11px] gp-muted">
            Active Listeners (FS / RTDB)
          </div>
          <div className="mt-1 text-lg font-bold tabular-nums">
            {snap.activeFirestoreListenerCount} / {snap.activeRtdbListenerCount}
          </div>
          <div className="text-[10px] gp-muted mt-0.5">
            Dupes saved: {snap.duplicateFirestoreListenersPrevented + snap.duplicateRtdbListenersShared}
          </div>
        </div>

        <div className="gp-inset rounded-xl border gp-border p-3.5">
          <div className="text-[11px] gp-muted">
            Quota Errors / Dup Owners
          </div>
          <div
            className={`mt-1 text-lg font-bold tabular-nums ${
              snap.quotaErrorCount > 0
                ? 'text-amber-600 dark:text-amber-400'
                : ''
            }`}
          >
            {snap.quotaErrorCount} / {snap.repeatedOwnershipChecksDetected}
          </div>
          <div className="text-[10px] gp-muted mt-0.5 truncate">
            Last quota: {formatShortIso(snap.lastQuotaErrorIso)}
          </div>
        </div>
      </div>

      {/* Category Breakdown */}
      <div className="gp-inset rounded-xl border gp-border p-3.5 space-y-2">
        <div className="text-[11px] font-mono uppercase tracking-wider gp-muted">
          Initiated Firestore Reads by Category (Session)
        </div>
        <div className="grid grid-cols-3 sm:grid-cols-5 lg:grid-cols-9 gap-2 text-xs font-mono">
          {CATEGORY_LABELS.map((cat) => {
            const count = snap.readsByCategory[cat.key] ?? 0;
            const avoided = snap.avoidedByCategory[cat.key] ?? 0;
            return (
              <div
                key={cat.key}
                className="gp-surface rounded-lg border gp-border px-2.5 py-1.5"
              >
                <div className="text-[10px] gp-muted truncate">
                  {cat.label}
                </div>
                <div className="font-semibold tabular-nums">
                  {count}
                  {avoided > 0 && (
                    <span className="text-[10px] text-emerald-500 ml-1">(-{avoided})</span>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      </div>

      {/* Active Listeners Tables */}
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-3 text-xs font-mono">
        <div className="gp-inset rounded-xl border gp-border p-3.5 space-y-2">
          <div className="flex items-center justify-between text-[11px] gp-muted">
            <span>Shared RTDB Listeners ({snap.activeRtdbListenerCount})</span>
            <Activity className="w-3.5 h-3.5 text-emerald-500" />
          </div>
          {snap.activeRtdbListeners.length === 0 ? (
            <div className="text-[11px] gp-muted">No active RTDB listeners.</div>
          ) : (
            <div className="space-y-1.5 max-h-36 overflow-y-auto">
              {snap.activeRtdbListeners.map((l) => (
                <div
                  key={l.key}
                  className="flex items-center justify-between gap-2 text-[11px] border-b gp-border pb-1 last:border-b-0 last:pb-0"
                >
                  <span className="truncate" title={l.path}>
                    {l.path}
                  </span>
                  <span className="shrink-0 gp-muted tabular-nums">
                    ref:{l.refCount} · cb:{l.callbackCount} · {formatShortIso(l.lastCallbackIso)}
                  </span>
                </div>
              ))}
            </div>
          )}
        </div>

        <div className="gp-inset rounded-xl border gp-border p-3.5 space-y-2">
          <div className="flex items-center justify-between text-[11px] gp-muted">
            <span>Active Firestore Listeners ({snap.activeFirestoreListenerCount})</span>
            <Database className="w-3.5 h-3.5 gp-accent-text" />
          </div>
          {snap.activeFirestoreListeners.length === 0 ? (
            <div className="text-[11px] text-emerald-600 dark:text-emerald-400">
              0 active Firestore listeners (offloaded to RTDB)
            </div>
          ) : (
            <div className="space-y-1.5 max-h-36 overflow-y-auto">
              {snap.activeFirestoreListeners.map((l) => (
                <div
                  key={l.key}
                  className="flex items-center justify-between gap-2 text-[11px] border-b gp-border pb-1 last:border-b-0 last:pb-0"
                >
                  <span className="truncate" title={l.path}>
                    {l.path}
                  </span>
                  <span className="shrink-0 gp-muted tabular-nums">
                    ref:{l.refCount} · cb:{l.callbackCount}
                  </span>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>

      {snap.lastQuotaErrorMessage && (
        <div className="rounded-xl border border-amber-500/35 bg-amber-500/10 px-3 py-2 text-[11px] font-mono text-amber-800 dark:text-amber-200 break-words">
          Last Quota Notice ({formatShortIso(snap.lastQuotaErrorIso)}): {snap.lastQuotaErrorMessage}
        </div>
      )}

      <p className="text-[11px] gp-muted leading-relaxed">
        Note: Counters track application-initiated Web SDK read requests in this browser session.
        Actual Firebase Console billed reads also include server-side security rule{' '}
        <code className="font-mono">get()</code>/<code className="font-mono">exists()</code>{' '}
        evaluations, minimum 1-read list query charges when empty, and native Android gateway reads.
      </p>
    </section>
  );
};
