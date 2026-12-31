import React, { useState } from 'react';
import { AlertTriangle, CheckCircle2, Clock, Copy, Database, RefreshCw, XCircle } from 'lucide-react';
import {
  FirebasePathProbeReport,
  FirebaseProbeStatus,
} from '../services/firebasePathProbe';
import { PipelinePathDiagnostic, PipelinePathState } from '../services/firebaseSyncService';
import { TelemetryHealthEvaluation } from '../services/webBleService';
import { BmsTelemetry } from '../types/bms';

interface PipelineDiagnosticsPanelProps {
  deviceId: string;
  diagnostics: PipelinePathDiagnostic[];
  health: TelemetryHealthEvaluation;
  lastRemoteTelemetry?: BmsTelemetry | null;
  lastTelemetrySource?: 'rtdb_onValue' | 'firestore_onSnapshot' | null;
  lastTelemetryIso?: string | null;
  compact?: boolean;
  title?: string;
  onOpenConnections?: () => void;
  probeReport?: FirebasePathProbeReport | null;
  probeBusy?: boolean;
  onRunProbes?: () => void;
}

const PROBE_BADGE: Record<FirebaseProbeStatus, { label: string; cls: string }> = {
  ok: {
    label: 'SUCCESS',
    cls: 'border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300',
  },
  empty: {
    label: 'EMPTY',
    cls: 'border-amber-500/45 bg-amber-500/10 text-amber-700 dark:text-amber-300',
  },
  permission_denied: {
    label: 'DENIED',
    cls: 'border-rose-500/50 bg-rose-500/15 text-rose-700 dark:text-rose-300',
  },
  error: {
    label: 'ERROR',
    cls: 'border-rose-500/45 bg-rose-500/10 text-rose-700 dark:text-rose-300',
  },
  unconfigured: {
    label: 'DISABLED',
    cls: 'border-slate-300 dark:border-slate-700 bg-slate-100 dark:bg-slate-900 text-slate-500',
  },
  skipped: {
    label: 'SKIPPED',
    cls: 'border-slate-300 dark:border-slate-700 bg-slate-100 dark:bg-slate-900 text-slate-500',
  },
};

const STATE_BADGE: Record<
  PipelinePathState,
  { label: string; badgeClass: string }
> = {
  received: {
    label: 'RECEIVED',
    badgeClass: 'border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300',
  },
  listening: {
    label: 'LISTENING',
    badgeClass: 'border-cyan-500/35 bg-cyan-500/10 text-cyan-700 dark:text-cyan-300',
  },
  empty: {
    label: 'EMPTY',
    badgeClass: 'border-amber-500/45 bg-amber-500/10 text-amber-700 dark:text-amber-300',
  },
  parse_error: {
    label: 'PARSE ERROR',
    badgeClass: 'border-rose-500/45 bg-rose-500/10 text-rose-700 dark:text-rose-300',
  },
  permission_denied: {
    label: 'DENIED',
    badgeClass: 'border-rose-500/50 bg-rose-500/15 text-rose-700 dark:text-rose-300',
  },
  error: {
    label: 'ERROR',
    badgeClass: 'border-rose-500/45 bg-rose-500/10 text-rose-700 dark:text-rose-300',
  },
  unconfigured: {
    label: 'DISABLED',
    badgeClass: 'border-slate-300 dark:border-slate-700 bg-slate-100 dark:bg-slate-900 text-slate-500',
  },
  idle: {
    label: 'IDLE',
    badgeClass: 'border-slate-300 dark:border-slate-700 bg-slate-100 dark:bg-slate-900 text-slate-500',
  },
};

function formatShortTime(iso: string | null | undefined): string {
  if (!iso) return '--';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '--';
  return d.toLocaleTimeString([], {
    hour12: false,
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
}

export const PipelineDiagnosticsPanel: React.FC<PipelineDiagnosticsPanelProps> = ({
  deviceId,
  diagnostics,
  health,
  lastRemoteTelemetry,
  lastTelemetrySource,
  lastTelemetryIso,
  compact = false,
  title = 'Firebase Live Data Pipeline Diagnostics',
  onOpenConnections,
  probeReport = null,
  probeBusy = false,
  onRunProbes,
}) => {
  const [copiedProbe, setCopiedProbe] = useState(false);

  const handleCopyProbe = async () => {
    if (!probeReport) return;
    try {
      await navigator.clipboard.writeText(JSON.stringify(probeReport, null, 2));
      setCopiedProbe(true);
      window.setTimeout(() => setCopiedProbe(false), 1800);
    } catch {
      // Clipboard unavailable in restricted context
    }
  };
  const ordered = [...diagnostics].sort((a, b) => a.key.localeCompare(b.key));
  const hasIssue = ordered.some(
    (d) =>
      d.state === 'empty' ||
      d.state === 'parse_error' ||
      d.state === 'permission_denied' ||
      d.state === 'error'
  );

  return (
    <section className="gp-surface rounded-2xl border gp-border p-4 sm:p-5 space-y-3.5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <Database className="w-4 h-4 gp-accent-text shrink-0" />
          <h3 className="font-display text-sm font-semibold">
            {title}
          </h3>
          {deviceId && (
            <span className="font-mono text-[11px] px-2 py-0.5 rounded-md border gp-border gp-inset gp-muted">
              {deviceId}
            </span>
          )}
        </div>
        <div className="flex items-center gap-2">
          {hasIssue ? (
            <span className="inline-flex items-center gap-1 font-mono text-[11px] text-amber-600 dark:text-amber-300">
              <AlertTriangle className="w-3.5 h-3.5" />
              <span>Missing / Delayed Paths Detected</span>
            </span>
          ) : ordered.length > 0 ? (
            <span className="inline-flex items-center gap-1 font-mono text-[11px] text-emerald-600 dark:text-emerald-400">
              <CheckCircle2 className="w-3.5 h-3.5" />
              <span>All Listeners Healthy</span>
            </span>
          ) : null}
          {onOpenConnections && (
            <button
              type="button"
              onClick={onOpenConnections}
              className="px-2.5 py-1 rounded-lg border gp-border gp-inset text-[11px] font-medium hover:opacity-90 cursor-pointer"
            >
              Manage Gateway
            </button>
          )}
        </div>
      </div>

      {health.status === 'STALE' && lastRemoteTelemetry && (
        <div className="rounded-lg border border-amber-500/45 bg-amber-500/10 px-3.5 py-2.5 space-y-1.5 text-xs font-mono">
          <div className="flex flex-wrap items-center justify-between gap-2 text-amber-800 dark:text-amber-200 font-semibold">
            <span className="inline-flex items-center gap-1.5">
              <Clock className="w-3.5 h-3.5" />
              LAST RECEIVED CLOUD TELEMETRY (STALE · {health.ageSeconds ?? '--'}s ago)
            </span>
            <span>
              {lastTelemetrySource === 'rtdb_onValue' ? 'RTDB' : 'Firestore'} @{' '}
              {formatShortTime(lastTelemetryIso ?? lastRemoteTelemetry.timestampIso)}
            </span>
          </div>
          <div className="text-[11px] text-amber-900/90 dark:text-amber-100/90">
            SOC {lastRemoteTelemetry.socPercent}% · SOH{' '}
            {lastRemoteTelemetry.sohPercent !== null ? `${lastRemoteTelemetry.sohPercent}%` : '--%'} ·{' '}
            {lastRemoteTelemetry.packVoltageV.toFixed(2)} V ·{' '}
            {lastRemoteTelemetry.packCurrentA.toFixed(1)} A · Cells{' '}
            {lastRemoteTelemetry.cellMinV.toFixed(3)}–{lastRemoteTelemetry.cellMaxV.toFixed(3)} V (Δ{' '}
            {lastRemoteTelemetry.cellDiffMv} mV) · Temp {lastRemoteTelemetry.batteryTemp1C.toFixed(1)}°C /
            MOS {lastRemoteTelemetry.mosfetTempC.toFixed(1)}°C
          </div>
          <div className="text-[10px] text-amber-700/90 dark:text-amber-300/80">
            Live gauges are cleared to -- whenever telemetry is older than 8s. Ensure Android
            Gateway is pushing real-time RTDB/Firestore packets.
          </div>
        </div>
      )}

      {ordered.length === 0 ? (
        <div className="gp-inset rounded-xl border gp-border px-3 py-2.5 text-xs font-mono gp-muted">
          No active listener diagnostics yet. Live RTDB &amp; Firestore streams attach once ownership
          checks complete for {deviceId || 'A4_C1_38_06_B8_4A'}.
        </div>
      ) : (
        <div className={`grid grid-cols-1 ${compact ? 'md:grid-cols-2' : 'xl:grid-cols-2'} gap-2.5`}>
          {ordered.map((d) => {
            const meta = STATE_BADGE[d.state];
            return (
              <div
                key={d.key}
                className="gp-inset rounded-xl border gp-border px-3.5 py-2.5 text-xs space-y-1"
              >
                <div className="flex items-center justify-between gap-2">
                  <div className="flex items-center gap-1.5 min-w-0">
                    {d.state === 'permission_denied' || d.state === 'error' || d.state === 'parse_error' ? (
                      <XCircle className="w-3.5 h-3.5 text-rose-500 shrink-0" />
                    ) : d.state === 'received' ? (
                      <CheckCircle2 className="w-3.5 h-3.5 text-emerald-500 shrink-0" />
                    ) : (
                      <AlertTriangle className="w-3.5 h-3.5 text-amber-500 shrink-0" />
                    )}
                    <span className="font-semibold truncate">
                      {d.label}
                    </span>
                  </div>
                  <span
                    className={`px-1.5 py-0.5 rounded border font-mono text-[10px] font-semibold shrink-0 ${meta.badgeClass}`}
                  >
                    {meta.label}
                  </span>
                </div>
                <div className="font-mono text-[10px] gp-muted flex items-center justify-between gap-2">
                  <span className="truncate" title={`${d.store}: ${d.path}`}>
                    {d.store}: {d.path}
                  </span>
                  <span className="shrink-0">{formatShortTime(d.updatedAtIso)}</span>
                </div>
                <div className="font-mono text-[11px] gp-muted break-words">
                  {d.detail}
                </div>
              </div>
            );
          })}
        </div>
      )}

      {(probeReport || probeBusy || onRunProbes) && (
        <div className="pt-3 border-t gp-border space-y-2.5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="space-y-0.5">
              <div className="text-xs font-semibold">
                Active Authenticated Path Probes
              </div>
              {probeReport && (
                <div className="font-mono text-[10px] gp-muted">
                  UID: {probeReport.authUid ?? '--'} · Email Verified:{' '}
                  {probeReport.emailVerified === null ? '--' : String(probeReport.emailVerified)} ·
                  Token Claim:{' '}
                  {probeReport.tokenEmailVerified === null
                    ? '--'
                    : String(probeReport.tokenEmailVerified)}
                  {probeReport.tokenClaims?.aud ? ` · aud: ${probeReport.tokenClaims.aud}` : ''}
                  {probeReport.tokenClaims?.signInProvider
                    ? ` · provider: ${probeReport.tokenClaims.signInProvider}`
                    : ''}{' '}
                  · Ran: {probeReport.executedAtIso}
                </div>
              )}
              {probeReport?.rtdbDiagnosis && probeReport.rtdbDiagnosis.cause !== 'ok' && (
                <div className="mt-1.5 rounded-xl border border-amber-500/45 bg-amber-500/10 px-3 py-2 font-mono text-[11px] space-y-0.5 text-amber-900 dark:text-amber-200">
                  <div className="font-semibold">
                    RTDB Diagnosis: {probeReport.rtdbDiagnosis.cause.toUpperCase()}
                    {probeReport.rtdbDiagnosis.restHttpStatus !== null
                      ? ` (REST HTTP ${probeReport.rtdbDiagnosis.restHttpStatus}${
                          probeReport.rtdbDiagnosis.restBodyPreview
                            ? `: ${probeReport.rtdbDiagnosis.restBodyPreview}`
                            : ''
                        })`
                      : ''}
                  </div>
                  <div>{probeReport.rtdbDiagnosis.summary}</div>
                  <div className="text-[10px] text-amber-800 dark:text-amber-300">
                    Next action: {probeReport.rtdbDiagnosis.nextAction}
                  </div>
                </div>
              )}
            </div>
            <div className="flex items-center gap-2">
              {probeReport && (
                <button
                  type="button"
                  onClick={() => void handleCopyProbe()}
                  className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg border gp-border gp-inset text-[11px] font-medium hover:opacity-90 cursor-pointer"
                >
                  <Copy className="w-3 h-3" />
                  <span>{copiedProbe ? 'Copied JSON' : 'Copy Probe JSON'}</span>
                </button>
              )}
              {onRunProbes && (
                <button
                  type="button"
                  disabled={probeBusy}
                  onClick={onRunProbes}
                  className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg border gp-accent-soft text-[11px] font-semibold hover:opacity-90 disabled:opacity-50 cursor-pointer"
                >
                  <RefreshCw className={`w-3 h-3 ${probeBusy ? 'animate-spin' : ''}`} />
                  <span>{probeBusy ? 'Running Probes...' : 'Re-run Path Probes'}</span>
                </button>
              )}
            </div>
          </div>

          {probeBusy && !probeReport && (
            <div className="rounded-xl border gp-accent-soft px-3 py-2 text-xs font-mono">
              Executing authenticated RTDB &amp; Firestore path probes for {deviceId}...
            </div>
          )}

          {probeReport && (
            <div className="overflow-x-auto rounded-xl border gp-border">
              <table className="w-full text-left border-collapse text-[11px] font-mono">
                <thead className="gp-inset gp-muted">
                  <tr>
                    <th className="px-2.5 py-1.5 font-semibold">Path</th>
                    <th className="px-2.5 py-1.5 font-semibold">Result</th>
                    <th className="px-2.5 py-1.5 font-semibold">Data / Exact Error</th>
                    <th className="px-2.5 py-1.5 font-semibold whitespace-nowrap">UID / Time</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-[var(--gp-border)]">
                  {probeReport.entries.map((entry) => {
                    const badge = PROBE_BADGE[entry.status];
                    return (
                      <tr key={entry.id} className="gp-surface align-top">
                        <td className="px-2.5 py-2 whitespace-nowrap">
                          <div className="font-semibold">
                            {entry.store}: {entry.path}
                          </div>
                          <div className="text-[10px] gp-muted">
                            {entry.label} ({entry.kind === 'write_read_delete' ? 'diag W/R/D' : 'read'} ·{' '}
                            {entry.durationMs}ms)
                          </div>
                        </td>
                        <td className="px-2.5 py-2 whitespace-nowrap">
                          <span
                            className={`inline-block px-1.5 py-0.5 rounded border text-[10px] font-semibold ${badge.cls}`}
                          >
                            {badge.label}
                          </span>
                          {entry.cleanupStatus && entry.cleanupStatus !== 'not_written' && (
                            <div className="text-[10px] gp-muted mt-0.5">
                              cleanup: {entry.cleanupStatus}
                            </div>
                          )}
                        </td>
                        <td className="px-2.5 py-2 max-w-[380px] break-words">
                          {entry.error ? (
                            <span className="text-rose-600 dark:text-rose-300">{entry.error}</span>
                          ) : (
                            <span>{entry.dataPreview ?? 'null'}</span>
                          )}
                        </td>
                        <td className="px-2.5 py-2 whitespace-nowrap text-[10px] gp-muted">
                          <div>{entry.authUid ?? '--'}</div>
                          <div>{entry.timestampIso}</div>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
        </div>
      )}
    </section>
  );
};
