import React from 'react';
import {
  AlertTriangle,
  Bluetooth,
  Cloud,
  CloudOff,
  RefreshCw,
  Terminal,
  Wifi,
} from 'lucide-react';
import {
  PipelinePathDiagnostic,
  RemoteGatewayStatusSnapshot,
} from '../services/firebaseSyncService';
import {
  BleReconnectStatus,
  TelemetryHealthEvaluation,
  WebBleJkClient,
} from '../services/webBleService';
import {
  BleConnectionState,
  BleDiagnosticLog,
  BleGattServiceInfo,
  BmsDeviceInfo,
  BmsTelemetry,
  JkProtocolPreference,
  LatencyMetrics,
} from '../types/bms';
import { PipelineDiagnosticsPanel } from './PipelineDiagnosticsPanel';
import { FirestoreReadDiagnosticsPanel } from './FirestoreReadDiagnosticsPanel';

interface GatewayDiagnosticsViewProps {
  connectionState: BleConnectionState;
  reconnectStatus: BleReconnectStatus;
  deviceInfo: BmsDeviceInfo | null;
  protocolPreference: JkProtocolPreference;
  discoveredServices: BleGattServiceInfo[];
  diagnosticLogs: BleDiagnosticLog[];
  latency: LatencyMetrics;
  cloudSyncEnabled: boolean;
  firebaseUserEmail: string | null;
  firebaseUserUid: string | null;
  firebaseEmailVerified: boolean | null;
  firebaseProjectId: string;
  rtdbConfigured: boolean;
  remoteDeviceIdInput: string;
  remoteGatewayStatus: RemoteGatewayStatusSnapshot | null;
  telemetryHealth?: TelemetryHealthEvaluation;
  pipelineDiagnostics?: PipelinePathDiagnostic[];
  lastRemoteTelemetry?: BmsTelemetry | null;
  lastTelemetrySource?: 'rtdb_onValue' | 'firestore_onSnapshot' | null;
  lastTelemetryIso?: string | null;
  onChangeRemoteDeviceId: (id: string) => void;
  onToggleCloudSync: () => void;
  onRefreshVerification?: () => void;
  onScanBle: () => void;
  onManualReconnect: () => void;
  onDisconnectBle: () => void;
  onChangeProtocolPreference: (pref: JkProtocolPreference) => void;
  onRefreshSettings: () => void;
  onClearLogs: () => void;
  onRetryFirestore?: () => void;
}

export const GatewayDiagnosticsView: React.FC<GatewayDiagnosticsViewProps> = ({
  connectionState,
  reconnectStatus,
  deviceInfo,
  protocolPreference,
  discoveredServices,
  diagnosticLogs,
  latency,
  cloudSyncEnabled,
  firebaseUserEmail,
  firebaseUserUid,
  firebaseEmailVerified,
  firebaseProjectId,
  rtdbConfigured,
  remoteDeviceIdInput,
  remoteGatewayStatus,
  telemetryHealth,
  pipelineDiagnostics = [],
  lastRemoteTelemetry = null,
  lastTelemetrySource = null,
  lastTelemetryIso = null,
  onChangeRemoteDeviceId,
  onToggleCloudSync,
  onRefreshVerification,
  onScanBle,
  onManualReconnect,
  onDisconnectBle,
  onChangeProtocolPreference,
  onRefreshSettings,
  onClearLogs,
  onRetryFirestore,
}) => {
  const atDetected = diagnosticLogs.some(
    (l) => l.level === 'error' && l.message.includes('AT payload')
  );

  return (
    <div className="space-y-6">
      <div className="gp-surface rounded-2xl border gp-border p-5">
        <h1 className="font-display text-xl font-bold tracking-tight">
          Bluetooth Gateway & BLE Diagnostics
        </h1>
        <p className="text-xs gp-muted mt-0.5">
          Manage physical Web Bluetooth pairing, observe your remote Android Kotlin Firebase gateway,
          and inspect GATT characteristics and raw JK02 frames.
        </p>
      </div>

      {/* Physical Web Bluetooth Connection Management */}
      <section className="gp-surface border gp-border rounded-2xl p-5 sm:p-6 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2.5">
            <Bluetooth className="w-4 h-4 gp-accent-text" />
            <div>
              <h2 className="font-display text-sm font-semibold">
                Direct Web Bluetooth Connection
              </h2>
              <p className="font-mono text-xs gp-muted">
                Link State:{' '}
                <strong
                  className={
                    connectionState === 'connected_verified'
                      ? 'text-emerald-600 dark:text-emerald-400'
                      : connectionState === 'reconnecting'
                      ? 'text-amber-600 dark:text-amber-400'
                      : 'text-rose-600 dark:text-rose-400'
                  }
                >
                  {connectionState}
                </strong>
                {connectionState === 'reconnecting'
                  ? ` (${reconnectStatus.attempt}/${reconnectStatus.maxAttempts})`
                  : ''}{' '}
                ·{' '}
                {WebBleJkClient.isSupported()
                  ? 'Web Bluetooth API Ready'
                  : 'Web Bluetooth unavailable in this browser (use Android Chrome, Desktop Chrome/Edge, or Android APK)'}
              </p>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={onScanBle}
              className="inline-flex items-center gap-1.5 px-3.5 py-2 text-xs font-semibold rounded-xl gp-accent-btn cursor-pointer"
            >
              <Bluetooth className="w-3.5 h-3.5" />
              <span>Scan & Connect JK BMS</span>
            </button>
            {(connectionState === 'disconnected' ||
              connectionState === 'error' ||
              connectionState === 'reconnecting') && (
              <button
                type="button"
                onClick={onManualReconnect}
                className="inline-flex items-center gap-1.5 px-3 py-2 text-xs font-medium rounded-xl border gp-accent-soft hover:opacity-90 cursor-pointer"
              >
                <RefreshCw className="w-3.5 h-3.5" />
                <span>Reconnect</span>
              </button>
            )}
            {connectionState !== 'disconnected' && (
              <button
                type="button"
                onClick={onDisconnectBle}
                className="px-3 py-2 text-xs font-medium rounded-xl border gp-border gp-inset hover:opacity-90 cursor-pointer"
              >
                Disconnect
              </button>
            )}
          </div>
        </div>

        <div className="flex flex-wrap items-center justify-between gap-3 pt-3 border-t gp-border">
          <div className="flex flex-wrap items-center gap-2">
            <span className="text-xs gp-muted">JK02 Layout:</span>
            <select
              aria-label="JK02 protocol layout"
              value={protocolPreference}
              onChange={(e) => onChangeProtocolPreference(e.target.value as JkProtocolPreference)}
              className="px-2.5 py-1.5 text-xs font-mono rounded-xl border gp-border gp-inset cursor-pointer"
            >
              <option value="auto">Protocol: Auto ({deviceInfo?.protocolVariant ?? '32S'})</option>
              <option value="JK02_32S">Force JK02_32S (SW 11.x+)</option>
              <option value="JK02_24S">Force JK02_24S (SW 10.x)</option>
            </select>
            {connectionState === 'connected_verified' && (
              <button
                type="button"
                onClick={onRefreshSettings}
                className="px-3 py-1.5 text-xs font-medium rounded-xl border gp-accent-soft hover:opacity-90 cursor-pointer"
              >
                Read 0x97 Info & 0x96 Settings
              </button>
            )}
          </div>

          <div className="font-mono text-xs gp-muted">
            UART1: {deviceInfo?.uart1Protocol ?? '--'}
          </div>
        </div>
      </section>

      {/* Firebase Remote Android Gateway Stream */}
      <section className="gp-surface border gp-border rounded-2xl p-5 sm:p-6 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="font-display text-sm font-semibold">
              Android Kotlin Gateway & Firebase Synchronization
            </h2>
            <p className="text-xs gp-muted mt-0.5">
              Enter your physical JK BMS Device ID (e.g. Bluetooth MAC with underscores) to stream live
              telemetry pushed by the independent Android background gateway.
            </p>
          </div>

          {firebaseUserEmail && (
            <button
              type="button"
              onClick={onToggleCloudSync}
              className={`inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl border font-mono text-xs cursor-pointer ${
                cloudSyncEnabled
                  ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                  : 'gp-border gp-inset gp-muted'
              }`}
            >
              {cloudSyncEnabled ? (
                <Cloud className="w-3.5 h-3.5" />
              ) : (
                <CloudOff className="w-3.5 h-3.5" />
              )}
              <span>{cloudSyncEnabled ? 'Firebase Sync Active' : 'Firebase Sync Paused'}</span>
            </button>
          )}
        </div>

        <div className="grid grid-cols-1 md:grid-cols-2 gap-4 items-start">
          <div className="space-y-1.5">
            <label className="block text-xs font-medium gp-muted">
              Remote Gateway Device ID (Firestore + RTDB)
            </label>
            <input
              type="text"
              value={remoteDeviceIdInput}
              onChange={(e) => onChangeRemoteDeviceId(e.target.value)}
              placeholder="e.g. C8_47_8C_00_11_22"
              className="w-full px-3 py-2 text-xs font-mono rounded-xl border gp-border gp-inset"
            />
          </div>

          <div className="gp-inset border gp-border rounded-xl p-3.5 text-xs font-mono space-y-1.5">
            <div className="flex justify-between">
              <span className="gp-muted">Project / RTDB</span>
              <span>
                {firebaseProjectId} · {rtdbConfigured ? 'RTDB Ready' : 'RTDB Disabled'}
              </span>
            </div>
            <div className="flex justify-between gap-2">
              <span className="gp-muted">Signed-In Operator</span>
              <span className="truncate max-w-[220px]">
                {firebaseUserEmail ?? 'Not signed in'}
              </span>
            </div>
            <div className="flex justify-between gap-2">
              <span className="gp-muted">Firebase UID</span>
              <span className="truncate max-w-[220px]" title={firebaseUserUid ?? undefined}>
                {firebaseUserUid ?? '--'}
              </span>
            </div>
            <div className="flex justify-between items-center gap-2">
              <span className="gp-muted">Email Verification</span>
              <div className="flex items-center gap-2">
                <span
                  className={
                    !firebaseUserUid
                      ? 'gp-muted'
                      : firebaseEmailVerified
                      ? 'text-emerald-600 dark:text-emerald-400'
                      : 'text-amber-600 dark:text-amber-400'
                  }
                >
                  {!firebaseUserUid
                    ? '--'
                    : firebaseEmailVerified
                    ? 'Verified'
                    : 'Unverified (Sync Blocked)'}
                </span>
                {firebaseUserUid && firebaseEmailVerified === false && onRefreshVerification && (
                  <button
                    type="button"
                    onClick={onRefreshVerification}
                    className="px-2 py-0.5 rounded border border-amber-500/40 text-amber-600 dark:text-amber-300 hover:bg-amber-500/10 text-[10px] cursor-pointer"
                  >
                    Refresh
                  </button>
                )}
              </div>
            </div>
            <div className="flex justify-between gap-2">
              <span className="gp-muted">Android Gateway Link</span>
              <span
                className={
                  remoteGatewayStatus?.gatewayOnline
                    ? 'text-emerald-600 dark:text-emerald-400'
                    : 'gp-muted'
                }
              >
                {remoteGatewayStatus
                  ? `${remoteGatewayStatus.gatewayOnline ? 'ONLINE' : 'OFFLINE'} (${remoteGatewayStatus.bleState})`
                  : '--'}
              </span>
            </div>
          </div>
        </div>
      </section>

      {(pipelineDiagnostics.length > 0 || lastRemoteTelemetry !== null) && (
        <PipelineDiagnosticsPanel
          deviceId={remoteDeviceIdInput.trim() || deviceInfo?.deviceId || ''}
          diagnostics={pipelineDiagnostics}
          health={
            telemetryHealth ?? {
              status: 'WAITING',
              ageMs: null,
              ageSeconds: null,
              isLive: false,
            }
          }
          lastRemoteTelemetry={lastRemoteTelemetry}
          lastTelemetrySource={lastTelemetrySource}
          lastTelemetryIso={lastTelemetryIso}
        />
      )}

      {/* BLE Acquisition Metrics & Diagnostics */}
      <section className="gp-surface border gp-border rounded-2xl p-5 sm:p-6 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2">
            <Wifi className="w-4 h-4 gp-accent-text" />
            <h2 className="font-display text-sm font-semibold">
              BLE GATT Services, Acquisition Timing & Raw Frame Console
            </h2>
          </div>
          <button
            type="button"
            onClick={onClearLogs}
            className="px-3 py-1.5 text-xs font-medium rounded-xl border gp-border gp-inset hover:opacity-90 cursor-pointer"
          >
            Clear Logs
          </button>
        </div>

        {atDetected && (
          <div className="border border-rose-500/50 bg-rose-500/10 rounded-xl p-3 text-xs font-mono text-rose-700 dark:text-rose-300 flex items-start gap-2.5">
            <AlertTriangle className="w-4 h-4 shrink-0 mt-0.5" />
            <span>
              AT\r\n ASCII payload (41 54 0D 0A) detected on GATT characteristic. Verify FFE1 RX/TX
              channel selection before transmitting commands.
            </span>
          </div>
        )}

        <div className="grid grid-cols-2 sm:grid-cols-6 gap-3 text-xs">
          <div className="gp-inset border gp-border rounded-xl p-3">
            <div className="gp-muted">BLE Acquisition</div>
            <div className="mt-1 font-mono text-sm font-semibold">
              {latency.bleAcquisitionMs !== null ? `${latency.bleAcquisitionMs} ms` : '--'}
            </div>
          </div>
          <div className="gp-inset border gp-border rounded-xl p-3">
            <div className="gp-muted">Frame Decode</div>
            <div className="mt-1 font-mono text-sm font-semibold">
              {latency.bleDecodingMs !== null ? `${latency.bleDecodingMs} ms` : '--'}
            </div>
          </div>
          <div className="gp-inset border gp-border rounded-xl p-3">
            <div className="gp-muted">Cloud Publish / Deliv</div>
            <div className="mt-1 font-mono text-sm font-semibold">
              {latency.cloudUploadMs !== null
                ? `${latency.cloudUploadMs} ms`
                : latency.cloudDeliveryMs !== null && latency.cloudDeliveryMs !== undefined
                ? `${latency.cloudDeliveryMs} ms`
                : '--'}
            </div>
          </div>
          <div className="gp-inset border gp-border rounded-xl p-3">
            <div className="gp-muted">UI Render</div>
            <div className="mt-1 font-mono text-sm font-semibold">
              {latency.renderLatencyMs !== null ? `${latency.renderLatencyMs} ms` : '--'}
            </div>
          </div>
          <div className="gp-inset border gp-border rounded-xl p-3">
            <div className="gp-muted">Sampling Rate</div>
            <div className="mt-1 font-mono text-sm font-semibold">
              {latency.samplingHz > 0 ? `${latency.samplingHz} Hz` : '--'}
            </div>
          </div>
          <div className="gp-inset border gp-border rounded-xl p-3">
            <div className="gp-muted">Pipeline / Seq</div>
            <div className="mt-1 font-mono text-sm font-semibold">
              {latency.totalPipelineMs !== null
                ? `${latency.totalPipelineMs} ms · #${latency.packetSequence}`
                : latency.packetSequence > 0
                ? `#${latency.packetSequence}`
                : '--'}
            </div>
          </div>
        </div>

        {discoveredServices.length > 0 && (
          <div className="gp-inset border gp-border rounded-xl p-3 text-xs font-mono space-y-2">
            <div className="font-semibold">
              Discovered GATT Services ({discoveredServices.length})
            </div>
            {discoveredServices.map((svc) => (
              <div key={svc.uuid} className="pl-2 space-y-1">
                <div className="gp-accent-text">Service: {svc.uuid}</div>
                {svc.characteristics.map((ch) => (
                  <div key={ch.uuid} className="pl-4 gp-muted">
                    Char: {ch.uuid} [{ch.properties.join(', ')}]
                  </div>
                ))}
              </div>
            ))}
          </div>
        )}

        <div className="border gp-border rounded-xl bg-slate-950 text-slate-200 p-3.5 font-mono text-[11px] h-64 overflow-y-auto space-y-1">
          {diagnosticLogs.length === 0 ? (
            <div className="text-slate-400 flex items-center gap-2">
              <Terminal className="w-3.5 h-3.5" />
              <span>No BLE diagnostic frames logged yet.</span>
            </div>
          ) : (
            diagnosticLogs.map((log) => (
              <div key={log.id} className="leading-relaxed">
                <span className="text-slate-500">
                  {new Date(log.timestampIso).toLocaleTimeString()}
                </span>{' '}
                <span
                  className={
                    log.level === 'error'
                      ? 'text-rose-400'
                      : log.level === 'warn'
                      ? 'text-amber-400'
                      : log.level === 'tx_hex'
                      ? 'text-emerald-400'
                      : 'text-cyan-400'
                  }
                >
                  [{log.stage.toUpperCase()}]
                </span>{' '}
                <span>{log.message}</span>
                {log.hexPayload && (
                  <div className="text-slate-400 pl-4 break-all">{log.hexPayload}</div>
                )}
              </div>
            ))
          )}
        </div>
      </section>

      <FirestoreReadDiagnosticsPanel onRetryFirestore={onRetryFirestore} />
    </div>
  );
};
