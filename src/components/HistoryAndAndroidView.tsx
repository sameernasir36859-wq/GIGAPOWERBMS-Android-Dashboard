import React, { useEffect, useMemo, useState } from 'react';
import {
  CheckCircle2,
  Code2,
  Download,
  FileArchive,
  Play,
  ShieldAlert,
} from 'lucide-react';
import { RTDB_CONFIG_STATUS, RTDB_CONFIGURED } from '../services/firebaseClient';
import { runProtocolVerificationSuite, VerificationTestResult } from '../tests/protocolVerification';
import { BleConnectionState, HistoryPoint } from '../types/bms';
import { TelemetryWaveformChart } from './TelemetryCharts';

interface SourceFileItem {
  path: string;
  content: string;
}

interface HistoryAndAndroidViewProps {
  history: HistoryPoint[];
  connectionState: BleConnectionState;
  historyLoading?: boolean;
  historyHasMore?: boolean;
  historyNotice?: string | null;
  onLoadHistory?: (options?: { forceRefresh?: boolean; loadOlder?: boolean }) => void;
}

type HistoryRange = '1h' | '6h' | '24h' | '7d' | '30d' | 'custom';

export const HistoryAndAndroidView: React.FC<HistoryAndAndroidViewProps> = ({
  history,
  connectionState,
  historyLoading = false,
  historyHasMore = false,
  historyNotice = null,
  onLoadHistory,
}) => {
  const [range, setRange] = useState<HistoryRange>('1h');
  const [customMinutes, setCustomMinutes] = useState(30);
  const [sourceFiles, setSourceFiles] = useState<SourceFileItem[]>([]);
  const [sourceLoadState, setSourceLoadState] = useState<'loading' | 'ready' | 'unavailable'>('loading');
  const [selectedFile, setSelectedFile] = useState<string>('');
  const [testResults, setTestResults] = useState<VerificationTestResult[] | null>(null);
  const [zipDownloading, setZipDownloading] = useState(false);
  const [webZipDownloading, setWebZipDownloading] = useState(false);
  const [androidZipDownloading, setAndroidZipDownloading] = useState(false);
  const [exportNotice, setExportNotice] = useState<string | null>(null);

  const staticHostingMessage =
    'Source archive downloads and the repository browser require the local Express server (npm run dev / npm start) and are unavailable on static Firebase Hosting.';

  useEffect(() => {
    let cancelled = false;
    fetch('/api/source-files', { headers: { Accept: 'application/json' } })
      .then(async (r) => {
        const contentType = (r.headers.get('content-type') || '').toLowerCase();
        if (!r.ok || !contentType.includes('application/json')) {
          return null;
        }
        return (await r.json()) as { files?: SourceFileItem[] };
      })
      .then((data) => {
        if (cancelled) return;
        if (data?.files && data.files.length > 0) {
          setSourceFiles(data.files);
          setSelectedFile(data.files[0].path);
          setSourceLoadState('ready');
        } else {
          setSourceLoadState('unavailable');
        }
      })
      .catch(() => {
        if (!cancelled) {
          setSourceLoadState('unavailable');
        }
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const filteredHistory = useMemo(() => {
    const now = Date.now();
    const windowMs =
      range === '1h'
        ? 3600_000
        : range === '6h'
        ? 6 * 3600_000
        : range === '24h'
        ? 24 * 3600_000
        : range === '7d'
        ? 7 * 86400_000
        : range === '30d'
        ? 30 * 86400_000
        : customMinutes * 60_000;
    return history.filter((pt) => now - pt.timestampMs <= windowMs);
  }, [history, range, customMinutes]);

  const handleExportCsv = () => {
    const headers = [
      'timestampIso',
      'packVoltageV',
      'packCurrentA',
      'packPowerW',
      'socPercent',
      'remainingCapacityAh',
      'cellMinV',
      'cellMaxV',
      'cellDiffMv',
      'batteryTempC',
      'mosfetTempC',
      'balancingActive',
      'alarmCount',
    ];
    const rows = filteredHistory.map((p) =>
      [
        p.timestampIso,
        p.packVoltageV,
        p.packCurrentA,
        p.packPowerW,
        p.socPercent,
        p.remainingCapacityAh,
        p.cellMinV,
        p.cellMaxV,
        p.cellDiffMv,
        p.batteryTempC,
        p.mosfetTempC,
        p.balancingActive,
        p.alarmCount,
      ].join(',')
    );
    const csv = [headers.join(','), ...rows].join('\n');
    const blob = new Blob([csv], { type: 'text/csv;charset=utf-8;' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `gigapowerbms-${range}-${Date.now()}.csv`;
    a.click();
    URL.revokeObjectURL(url);
  };

  const downloadZipFromApi = async (
    endpoint: string,
    filename: string,
    setBusy: (busy: boolean) => void
  ) => {
    setBusy(true);
    setExportNotice(null);
    try {
      const res = await fetch(endpoint, { headers: { Accept: 'application/zip' } });
      const contentType = (res.headers.get('content-type') || '').toLowerCase();
      if (!res.ok || contentType.includes('text/html') || !contentType.includes('application/zip')) {
        setExportNotice(staticHostingMessage);
        setSourceLoadState('unavailable');
        return;
      }
      const blob = await res.blob();
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = filename;
      a.click();
      URL.revokeObjectURL(url);
    } catch {
      setExportNotice(staticHostingMessage);
    } finally {
      setBusy(false);
    }
  };

  const handleDownloadZip = () =>
    downloadZipFromApi('/api/export-zip', 'GIGAPOWERBMS-Source.zip', setZipDownloading);

  const handleDownloadWebZip = () =>
    downloadZipFromApi('/api/export-web-zip', 'GIGAPOWERBMS-Web.zip', setWebZipDownloading);

  const handleDownloadAndroidZip = () =>
    downloadZipFromApi(
      '/api/export-android-zip',
      'GIGAPOWERBMS-Android-Source.zip',
      setAndroidZipDownloading
    );

  const activeSource = sourceFiles.find((f) => f.path === selectedFile);
  const hwVerified = connectionState === 'connected_verified';
  const exportsUnavailable = sourceLoadState === 'unavailable';

  return (
    <div className="space-y-6">
      <div
        className={`rounded-xl border px-4 py-2.5 text-xs font-mono flex flex-wrap items-center justify-between gap-2 ${
          history.length > 0
            ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
            : 'gp-inset gp-muted'
        }`}
      >
        <span>
          JK BMS Telemetry History · {history.length} captured real packet(s)
        </span>
        <div className="flex flex-wrap items-center gap-2">
          <span>{history.length > 0 ? 'Real BMS Packets Logged' : 'Waiting for real BMS data'}</span>
          {onLoadHistory && (
            <>
              <button
                type="button"
                disabled={historyLoading}
                onClick={() => onLoadHistory({ forceRefresh: true })}
                className="px-2.5 py-1 rounded-lg gp-accent-soft border font-semibold disabled:opacity-50 cursor-pointer"
              >
                {historyLoading ? 'Loading...' : 'Refresh Cloud History'}
              </button>
              {historyHasMore && (
                <button
                  type="button"
                  disabled={historyLoading}
                  onClick={() => onLoadHistory({ loadOlder: true })}
                  className="px-2.5 py-1 rounded-lg border gp-inset font-semibold disabled:opacity-50 cursor-pointer"
                >
                  Load Older (40)
                </button>
              )}
            </>
          )}
        </div>
      </div>

      {historyNotice && (
        <div className="rounded-xl border border-amber-500/40 bg-amber-500/10 px-4 py-2.5 text-xs font-mono text-amber-800 dark:text-amber-200 flex items-center gap-2">
          <ShieldAlert className="w-4 h-4 shrink-0" />
          <span>{historyNotice}</span>
        </div>
      )}

      <div className="gp-surface border rounded-2xl p-5 flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="font-display text-xl font-extrabold tracking-tight">
            Energy History Analytics, Export &amp; Verification
          </h1>
          <p className="text-xs gp-muted mt-0.5">
            Inspect historical waveforms, export CSV telemetry, run protocol unit tests, and
            download the complete Android Kotlin + Web source archive.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            onClick={handleDownloadZip}
            disabled={zipDownloading || exportsUnavailable}
            title={exportsUnavailable ? staticHostingMessage : undefined}
            className="inline-flex items-center gap-2 px-4 py-2 text-xs font-semibold rounded-xl bg-emerald-600 text-white hover:bg-emerald-500 disabled:opacity-50 disabled:cursor-not-allowed whitespace-nowrap cursor-pointer"
          >
            <FileArchive className="w-4 h-4" />
            <span>
              {zipDownloading
                ? 'Packaging ZIP...'
                : exportsUnavailable
                ? 'Source ZIP Unavailable on Hosting'
                : 'Download Complete Source ZIP'}
            </span>
          </button>
          <button
            type="button"
            onClick={handleDownloadWebZip}
            disabled={webZipDownloading || exportsUnavailable}
            title={exportsUnavailable ? staticHostingMessage : undefined}
            className="inline-flex items-center gap-2 px-4 py-2 text-xs font-semibold rounded-xl gp-accent-soft border hover:opacity-90 disabled:opacity-50 disabled:cursor-not-allowed whitespace-nowrap cursor-pointer"
          >
            <FileArchive className="w-4 h-4" />
            <span>
              {webZipDownloading
                ? 'Packaging Web ZIP...'
                : exportsUnavailable
                ? 'Web ZIP Unavailable on Hosting'
                : 'Download Web Dashboard ZIP'}
            </span>
          </button>
          <button
            type="button"
            onClick={handleDownloadAndroidZip}
            disabled={androidZipDownloading || exportsUnavailable}
            title={exportsUnavailable ? staticHostingMessage : undefined}
            className="inline-flex items-center gap-2 px-4 py-2 text-xs font-semibold rounded-xl bg-cyan-600 text-white hover:bg-cyan-500 disabled:opacity-50 disabled:cursor-not-allowed whitespace-nowrap cursor-pointer"
          >
            <FileArchive className="w-4 h-4" />
            <span>
              {androidZipDownloading
                ? 'Packaging Android ZIP...'
                : exportsUnavailable
                ? 'Android ZIP Unavailable on Hosting'
                : 'Download Android Source ZIP'}
            </span>
          </button>
        </div>
      </div>

      {(exportsUnavailable || exportNotice) && (
        <div className="rounded-xl border border-amber-500/40 bg-amber-500/10 px-4 py-2.5 text-xs text-amber-800 dark:text-amber-200 flex items-start gap-2">
          <ShieldAlert className="w-4 h-4 shrink-0 mt-0.5" />
          <span>{exportNotice ?? staticHostingMessage}</span>
        </div>
      )}

      {/* Historical Analytics & CSV Export */}
      <section className="gp-surface border rounded-2xl p-5 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex flex-wrap items-center gap-2.5">
            <h2 className="font-display text-sm font-bold mr-1">
              Telemetry History ({filteredHistory.length} samples)
            </h2>
            <div className="gp-inset flex items-center gap-1 p-1 rounded-xl border">
              {(['1h', '6h', '24h', '7d', '30d', 'custom'] as const).map((r) => (
                <button
                  key={r}
                  type="button"
                  onClick={() => setRange(r)}
                  className={`px-2.5 py-1 text-xs font-mono rounded-lg transition-colors cursor-pointer ${
                    range === r ? 'gp-accent-soft border font-semibold' : 'gp-muted border border-transparent'
                  }`}
                >
                  {r === 'custom' ? 'Custom' : r.toUpperCase()}
                </button>
              ))}
            </div>
            {range === 'custom' && (
              <input
                type="number"
                min={1}
                max={43200}
                value={customMinutes}
                onChange={(e) => setCustomMinutes(Math.max(1, Number(e.target.value)))}
                className="gp-inset w-20 px-2 py-1 text-xs font-mono rounded-lg border"
              />
            )}
          </div>

          <button
            type="button"
            disabled={filteredHistory.length === 0}
            onClick={handleExportCsv}
            className="gp-inset inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-semibold rounded-xl border hover:opacity-90 disabled:opacity-40 cursor-pointer"
          >
            <Download className="w-3.5 h-3.5 gp-accent-text" />
            <span>Export CSV</span>
          </button>
        </div>

        <TelemetryWaveformChart points={filteredHistory} height={240} />
      </section>

      {/* Automated Protocol & Safety Test Suite */}
      <section className="gp-surface border rounded-2xl p-5 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="font-display text-sm font-bold">
              Automated Protocol &amp; Safety Verification Suite
            </h2>
            <p className="text-xs gp-muted">
              Exercises real 20B/300B JK02 framing, checksum math, 16S/32S decoding, and safety
              conflict guards.
            </p>
          </div>
          <button
            type="button"
            onClick={() => setTestResults(runProtocolVerificationSuite())}
            className="inline-flex items-center gap-1.5 px-3.5 py-2 text-xs font-semibold rounded-xl gp-accent-btn cursor-pointer"
          >
            <Play className="w-3.5 h-3.5" />
            <span>Run Verification Suite</span>
          </button>
        </div>

        {testResults && (
          <div className="divide-y divide-[var(--gp-border)] border gp-border rounded-xl overflow-hidden">
            {testResults.map((t) => (
              <div key={t.id} className="gp-inset p-3 flex items-start justify-between gap-4 text-xs">
                <div>
                  <div className="font-semibold">{t.name}</div>
                  <div className="font-mono gp-muted mt-0.5">
                    {t.detail}
                  </div>
                </div>
                <span
                  className={`font-mono font-semibold shrink-0 ${
                    t.passed
                      ? 'text-emerald-600 dark:text-emerald-400'
                      : 'text-rose-600 dark:text-rose-400'
                  }`}
                >
                  {t.passed ? 'PASS' : 'FAIL'}
                </span>
              </div>
            ))}
          </div>
        )}
      </section>

      {/* Honest Acceptance & Hardware Verification Status */}
      <section className="gp-surface border rounded-2xl p-5 space-y-3">
        <h2 className="font-display text-sm font-bold">
          Acceptance &amp; Hardware Readiness Status
        </h2>
        <div className="grid grid-cols-1 md:grid-cols-2 gap-3 text-xs">
          {[
            {
              label: 'Web Console & JK02 Protocol Engine Built',
              done: true,
              note: 'Verified in live preview and automated protocol tests',
            },
            {
              label: 'Native Android Kotlin + Foreground Gateway Source Included',
              done: true,
              note: 'Inspectable below & packaged in Source ZIP; build APK locally with Gradle',
            },
            {
              label: 'Firebase Auth, Firestore & Security Rules Provisioned',
              done: true,
              note: 'Connected to gen-lang-client-0588372091 (Firestore named DB & Google Auth live)',
            },
            {
              label: 'Firebase Realtime Database Instance & Rules',
              done: RTDB_CONFIGURED,
              note: RTDB_CONFIGURED
                ? 'RTDB configured with dual-sync rules in database.rules.json'
                : RTDB_CONFIG_STATUS,
            },
            {
              label: 'Physical JK BMS Hardware Verification',
              done: hwVerified,
              note: hwVerified
                ? 'Active verified physical BMS session'
                : 'Awaiting physical JK BMS connection in Gateway & Diagnostics',
            },
          ].map((item) => (
            <div
              key={item.label}
              className="gp-inset border rounded-xl p-3 flex items-start gap-2.5"
            >
              {item.done ? (
                <CheckCircle2 className="w-4 h-4 text-emerald-500 shrink-0 mt-0.5" />
              ) : (
                <ShieldAlert className="w-4 h-4 text-amber-500 shrink-0 mt-0.5" />
              )}
              <div>
                <div className="font-semibold">{item.label}</div>
                <div className="gp-muted mt-0.5">{item.note}</div>
              </div>
            </div>
          ))}
        </div>
      </section>

      {/* Native Android & Firebase Source Code Browser */}
      <section className="gp-surface border rounded-2xl p-5 space-y-4">
        <div className="flex items-center gap-2">
          <Code2 className="w-4 h-4 gp-accent-text" />
          <h2 className="font-display text-sm font-bold">
            Android Kotlin, Firebase Rules &amp; Documentation Explorer
          </h2>
        </div>

        <div className="grid grid-cols-1 lg:grid-cols-4 gap-4">
          <div className="gp-inset lg:col-span-1 border rounded-xl divide-y divide-[var(--gp-border)] max-h-96 overflow-y-auto">
            {sourceFiles.map((f) => (
              <button
                key={f.path}
                type="button"
                onClick={() => setSelectedFile(f.path)}
                className={`w-full text-left px-3 py-2 text-xs font-mono truncate transition-colors cursor-pointer ${
                  selectedFile === f.path
                    ? 'gp-accent-soft font-semibold'
                    : 'gp-muted hover:opacity-90'
                }`}
              >
                {f.path}
              </button>
            ))}
          </div>

          <div className="lg:col-span-3 border gp-border rounded-xl bg-slate-950 text-slate-200 p-4 font-mono text-xs max-h-96 overflow-auto">
            <pre className="whitespace-pre-wrap break-words">
              {activeSource?.content ??
                (sourceLoadState === 'unavailable'
                  ? staticHostingMessage
                  : 'Loading repository source files...')}
            </pre>
          </div>
        </div>
      </section>
    </div>
  );
};
