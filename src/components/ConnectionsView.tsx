import React, { useEffect, useState } from 'react';
import { Activity, Bluetooth, Cloud, Link2, RefreshCw, ShieldCheck, Smartphone, Unlink, Wifi } from 'lucide-react';
import {
  CloudDashboardStatusSummary,
  DeviceOwnershipCheckResult,
  DiscoveredGatewayDevice,
  GatewayConnectionEvaluation,
  PipelinePathDiagnostic,
  RemoteGatewayStatusSnapshot,
  WebGatewayConnectionMode,
} from '../services/firebaseSyncService';
import { TelemetryHealthEvaluation } from '../services/webBleService';
import { BmsDeviceInfo, BmsTelemetry, LatencyMetrics } from '../types/bms';
import { FirebasePathProbeReport } from '../services/firebasePathProbe';
import { PipelineDiagnosticsPanel } from './PipelineDiagnosticsPanel';
import { FirestoreReadDiagnosticsPanel } from './FirestoreReadDiagnosticsPanel';

interface ConnectionsViewProps {
  signedIn: boolean;
  onSignIn: () => void;
  gatewayConnection: GatewayConnectionEvaluation;
  cloudStatus: CloudDashboardStatusSummary;
  discoveredDevices: DiscoveredGatewayDevice[];
  selectedDeviceId: string;
  onSelectDevice: (deviceId: string) => void;
  connectionMode: WebGatewayConnectionMode;
  onChangeConnectionMode: (mode: WebGatewayConnectionMode) => void;
  cloudSessionActive: boolean;
  onConnectCloudSession: () => void;
  onDisconnectCloudSession: () => void;
  ownershipCheck: DeviceOwnershipCheckResult | null;
  ownershipCheckBusy: boolean;
  onVerifyOwnership: () => void;
  deviceInfo: BmsDeviceInfo | null;
  firebaseProjectId: string;
  rtdbConfigured: boolean;
  rtdbStatusText: string;
  firebaseSyncLabel: string;
  firebaseUserEmail: string | null;
  firebaseUserUid: string | null;
  firebaseEmailVerified: boolean | null;
  remoteGatewayStatus: RemoteGatewayStatusSnapshot | null;
  telemetryHealth: TelemetryHealthEvaluation;
  telemetryTransport: 'local_ble' | 'firebase_gateway' | 'none';
  latency: LatencyMetrics;
  cloudError: string | null;
  pipelineDiagnostics?: PipelinePathDiagnostic[];
  lastRemoteTelemetry?: BmsTelemetry | null;
  lastTelemetrySource?: 'rtdb_onValue' | 'firestore_onSnapshot' | null;
  lastTelemetryIso?: string | null;
  onRefreshVerification?: () => void;
  probeReport?: FirebasePathProbeReport | null;
  probeBusy?: boolean;
  onRunProbes?: () => void;
  onRetryFirestore?: () => void;
}

export const ConnectionsView: React.FC<ConnectionsViewProps> = ({
  signedIn,
  onSignIn,
  gatewayConnection,
  cloudStatus,
  discoveredDevices,
  selectedDeviceId,
  onSelectDevice,
  connectionMode,
  onChangeConnectionMode,
  cloudSessionActive,
  onConnectCloudSession,
  onDisconnectCloudSession,
  ownershipCheck,
  ownershipCheckBusy,
  onVerifyOwnership,
  deviceInfo,
  firebaseProjectId,
  rtdbConfigured,
  rtdbStatusText,
  firebaseSyncLabel,
  firebaseUserEmail,
  firebaseUserUid,
  firebaseEmailVerified,
  remoteGatewayStatus,
  telemetryHealth,
  telemetryTransport,
  latency,
  cloudError,
  pipelineDiagnostics = [],
  lastRemoteTelemetry = null,
  lastTelemetrySource = null,
  lastTelemetryIso = null,
  onRefreshVerification,
  probeReport = null,
  probeBusy = false,
  onRunProbes,
  onRetryFirestore,
}) => {
  const [manualIdDraft, setManualIdDraft] = useState(selectedDeviceId);

  useEffect(() => {
    setManualIdDraft(selectedDeviceId);
  }, [selectedDeviceId]);

  const selectedMeta = discoveredDevices.find((d) => d.deviceId === selectedDeviceId) ?? null;
  const connectedBmsName =
    gatewayConnection.badge === 'CONNECTED' || gatewayConnection.badge === 'CONNECTING'
      ? deviceInfo?.deviceName || selectedMeta?.deviceName || selectedDeviceId || '--'
      : selectedMeta?.deviceName || '--';

  const badgeClasses =
    cloudStatus.bmsBleState === 'CONNECTED'
      ? 'border-emerald-500 bg-emerald-500/15 text-emerald-700 dark:text-emerald-300'
      : cloudStatus.bmsBleState === 'CONNECTING'
      ? 'border-amber-500 bg-amber-500/15 text-amber-700 dark:text-amber-300'
      : 'border-rose-500 bg-rose-500/15 text-rose-700 dark:text-rose-300';

  const panelBorderClasses =
    cloudStatus.bmsBleState === 'CONNECTED'
      ? 'border-emerald-500/50'
      : cloudStatus.bmsBleState === 'CONNECTING'
      ? 'border-amber-500/50'
      : 'gp-border';

  const streamTransportLabel =
    telemetryTransport === 'local_ble'
      ? 'Direct Web Bluetooth GATT'
      : latency.deliveryTransport === 'rtdb_onValue'
      ? 'Firebase RTDB onValue'
      : latency.deliveryTransport === 'firestore_onSnapshot'
      ? 'Firestore onSnapshot'
      : telemetryTransport === 'firebase_gateway'
      ? 'Firebase Gateway Stream'
      : 'Idle';

  const formatTimestamp = (iso: string | null | undefined) => {
    if (!iso) return '--';
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return '--';
    return d.toLocaleTimeString([], {
      hour12: false,
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
    });
  };

  const firebaseTone =
    cloudStatus.firebaseState === 'CONNECTED'
      ? 'text-emerald-600 dark:text-emerald-400'
      : cloudStatus.firebaseState === 'UNVERIFIED'
      ? 'text-amber-600 dark:text-amber-400'
      : cloudStatus.firebaseState === 'DISCONNECTED'
      ? 'text-rose-600 dark:text-rose-400'
      : 'gp-muted';

  const gatewayTone =
    cloudStatus.gatewayState === 'ONLINE'
      ? 'text-emerald-600 dark:text-emerald-400'
      : cloudStatus.gatewayState === 'OFFLINE'
      ? 'text-rose-600 dark:text-rose-400'
      : 'gp-muted';

  const bmsTone =
    cloudStatus.bmsBleState === 'CONNECTED'
      ? 'text-emerald-600 dark:text-emerald-400'
      : cloudStatus.bmsBleState === 'CONNECTING'
      ? 'text-amber-600 dark:text-amber-400'
      : 'text-rose-600 dark:text-rose-400';

  return (
    <div className="space-y-6">
      <div className="gp-surface rounded-2xl border gp-border p-5">
        <h1 className="font-display text-xl font-bold tracking-tight">
          Connections
        </h1>
        <p className="text-xs gp-muted mt-0.5">
          Firebase cloud gateway session and health monitor. Physical JK BMS Bluetooth pairing runs
          independently on the Android Gateway phone.
        </p>
      </div>

      {/* Firebase Gateway Sync Overview & Dual-Mode Control */}
      <section
        className={`gp-surface rounded-2xl border ${panelBorderClasses} p-5 sm:p-6 space-y-4`}
      >
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="flex items-start gap-3">
            <div className="p-2.5 rounded-xl border gp-border gp-inset">
              <Bluetooth className="w-4 h-4 gp-accent-text" />
            </div>
            <div>
              <h2 className="font-display text-sm font-semibold">
                {connectionMode === 'automatic'
                  ? 'Automatic Firebase Cloud & Gateway Sync'
                  : 'Manual Web Cloud Session Control'}
              </h2>
              <p className="text-xs gp-muted mt-0.5">
                {connectionMode === 'manual' && !cloudSessionActive
                  ? 'Manual Mode: Web Firebase listeners paused. Click Connect Cloud Session to subscribe.'
                  : gatewayConnection.statusText}
              </p>
              <p className="font-mono text-[11px] gp-muted mt-1">
                Android Gateway (Physical BLE → Firebase) → Web Dashboard (
                {connectionMode === 'automatic' ? 'Automatic Live Sync' : 'Manual Cloud Session'})
              </p>
            </div>
          </div>

          <span
            className={`inline-flex items-center px-3 py-1.5 rounded-xl border font-mono text-xs font-bold tracking-wide whitespace-nowrap ${badgeClasses}`}
          >
            BMS BLE: {cloudStatus.bmsBleState}
          </span>
        </div>

        {/* Mode Switcher & Manual Connect/Disconnect Controls */}
        <div className="gp-inset flex flex-wrap items-center justify-between gap-3 rounded-xl border gp-border p-3">
          <div className="flex flex-wrap items-center gap-2">
            <span className="text-xs font-mono gp-muted">
              Web Sync Mode:
            </span>
            <div className="inline-flex rounded-xl border gp-border overflow-hidden text-xs font-semibold gp-surface">
              <button
                type="button"
                onClick={() => onChangeConnectionMode('automatic')}
                className={`px-3 py-1.5 transition-colors cursor-pointer ${
                  connectionMode === 'automatic'
                    ? 'gp-accent-bg'
                    : 'bg-transparent gp-muted hover:opacity-90'
                }`}
              >
                Automatic
              </button>
              <button
                type="button"
                onClick={() => onChangeConnectionMode('manual')}
                className={`px-3 py-1.5 transition-colors border-l gp-border cursor-pointer ${
                  connectionMode === 'manual'
                    ? 'gp-accent-bg'
                    : 'bg-transparent gp-muted hover:opacity-90'
                }`}
              >
                Manual
              </button>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            {connectionMode === 'manual' && signedIn && (
              cloudSessionActive ? (
                <button
                  type="button"
                  onClick={onDisconnectCloudSession}
                  className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl border border-rose-500/50 bg-rose-500/10 text-rose-700 dark:text-rose-300 hover:bg-rose-500/20 text-xs font-semibold whitespace-nowrap cursor-pointer"
                >
                  <Unlink className="w-3.5 h-3.5" />
                  <span>Disconnect Cloud Session</span>
                </button>
              ) : (
                <button
                  type="button"
                  disabled={!selectedDeviceId.trim()}
                  onClick={onConnectCloudSession}
                  className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl bg-emerald-600 hover:bg-emerald-500 text-white text-xs font-semibold disabled:opacity-50 whitespace-nowrap cursor-pointer"
                >
                  <Link2 className="w-3.5 h-3.5" />
                  <span>Connect Cloud Session</span>
                </button>
              )
            )}
            {signedIn && selectedDeviceId.trim() && (
              <button
                type="button"
                disabled={ownershipCheckBusy}
                onClick={onVerifyOwnership}
                className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl border gp-accent-soft hover:opacity-90 text-xs font-medium disabled:opacity-50 whitespace-nowrap cursor-pointer"
              >
                <RefreshCw className={`w-3.5 h-3.5 ${ownershipCheckBusy ? 'animate-spin' : ''}`} />
                <span>{ownershipCheckBusy ? 'Checking Ownership...' : 'Verify Ownership'}</span>
              </button>
            )}
          </div>
        </div>

        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3 text-xs">
          <div className="gp-inset border gp-border rounded-xl px-3.5 py-3">
            <div className="flex items-center justify-between gp-muted">
              <span>Firebase Cloud</span>
              <Cloud className="w-3.5 h-3.5" />
            </div>
            <div className={`mt-1 font-mono text-sm font-semibold ${firebaseTone}`}>
              {cloudStatus.firebaseState}
            </div>
            <div className="mt-0.5 font-mono text-[10px] gp-muted truncate">
              {firebaseProjectId}
            </div>
          </div>

          <div className="gp-inset border gp-border rounded-xl px-3.5 py-3">
            <div className="flex items-center justify-between gp-muted">
              <span>Android Gateway</span>
              <Smartphone className="w-3.5 h-3.5" />
            </div>
            <div className={`mt-1 font-mono text-sm font-semibold ${gatewayTone}`}>
              {cloudStatus.gatewayState}
            </div>
            <div className="mt-0.5 font-mono text-[10px] gp-muted truncate">
              {remoteGatewayStatus?.updatedAtIso
                ? `Heartbeat ${formatTimestamp(remoteGatewayStatus.updatedAtIso)}${
                    remoteGatewayStatus.source === 'rtdb_onValue'
                      ? ' (RTDB)'
                      : remoteGatewayStatus.source === 'firestore_onSnapshot'
                      ? ' (Firestore)'
                      : ''
                  }`
                : 'Awaiting gateway heartbeat'}
            </div>
          </div>

          <div className="gp-inset border gp-border rounded-xl px-3.5 py-3">
            <div className="flex items-center justify-between gp-muted">
              <span>Physical BMS BLE</span>
              <Bluetooth className="w-3.5 h-3.5" />
            </div>
            <div className={`mt-1 font-mono text-sm font-semibold ${bmsTone}`}>
              {cloudStatus.bmsBleState}
            </div>
            <div className="mt-0.5 font-mono text-[10px] gp-muted truncate">
              {connectedBmsName} ({selectedDeviceId || 'auto'})
            </div>
          </div>

          <div className="gp-inset border gp-border rounded-xl px-3.5 py-3">
            <div className="flex items-center justify-between gp-muted">
              <span>Last Telemetry Update</span>
              <Activity className="w-3.5 h-3.5" />
            </div>
            <div className="mt-1 font-mono text-sm font-semibold">
              {formatTimestamp(cloudStatus.lastTelemetryIso)}
            </div>
            <div className="mt-0.5 font-mono text-[10px] gp-muted truncate">
              {telemetryHealth.status === 'LIVE'
                ? 'LIVE stream active'
                : telemetryHealth.status === 'STALE'
                ? `STALE (${telemetryHealth.ageSeconds ?? '--'}s ago)`
                : telemetryHealth.status}
            </div>
          </div>
        </div>

        {ownershipCheck && (
          <div
            className={`rounded-xl border px-3.5 py-2.5 text-[11px] font-mono flex flex-wrap items-center justify-between gap-2 ${
              ownershipCheck.ok
                ? 'border-emerald-500/35 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                : 'border-rose-500/40 bg-rose-500/10 text-rose-700 dark:text-rose-300'
            }`}
          >
            <span>{ownershipCheck.message}</span>
            <span className="text-[10px] opacity-80">
              Web UID: {ownershipCheck.signedInUid ?? '--'} · FS Owner:{' '}
              {ownershipCheck.firestoreOwnerUid ?? '--'} · RTDB Owner:{' '}
              {ownershipCheck.status === 'rtdb_permission_denied'
                ? 'Unreadable (PERMISSION_DENIED)'
                : ownershipCheck.status === 'rtdb_owner_missing'
                ? 'Not initialized (null)'
                : (ownershipCheck.rtdbOwnerUid ?? '--')}
            </span>
          </div>
        )}

        {!signedIn ? (
          <div className="gp-inset flex flex-wrap items-center justify-between gap-3 border gp-border rounded-xl p-3.5">
            <span className="text-xs gp-muted">
              Sign in with your Google account once to synchronize your authorized JK BMS gateways,
              live telemetry, and history from Firebase.
            </span>
            <button
              type="button"
              onClick={onSignIn}
              className="px-3.5 py-2 rounded-xl gp-accent-btn text-xs font-semibold whitespace-nowrap cursor-pointer"
            >
              Sign In with Google
            </button>
          </div>
        ) : (
          <div className="space-y-3">
            {discoveredDevices.length > 0 && (
              <div className="space-y-1.5">
                <div className="text-xs font-mono gp-muted">
                  Authorized BMS Gateways in Firebase ({discoveredDevices.length}) — Select active gateway:
                </div>
                <div className="grid grid-cols-1 md:grid-cols-2 gap-2.5">
                  {discoveredDevices.map((dev) => {
                    const isSelected = dev.deviceId === selectedDeviceId;
                    const isThisConnected =
                      isSelected && cloudStatus.bmsBleState === 'CONNECTED' && cloudSessionActive;
                    return (
                      <button
                        key={dev.deviceId}
                        type="button"
                        onClick={() => onSelectDevice(dev.deviceId)}
                        className={`text-left rounded-xl border px-3.5 py-2.5 flex items-center justify-between gap-2 transition-colors cursor-pointer ${
                          isThisConnected
                            ? 'border-emerald-500 bg-emerald-500/10'
                            : isSelected
                            ? 'gp-accent-soft'
                            : 'gp-border gp-inset hover:opacity-90'
                        }`}
                      >
                        <div className="min-w-0">
                          <div className="text-xs font-semibold truncate">
                            {dev.deviceName}
                          </div>
                          <div className="font-mono text-[11px] gp-muted truncate">
                            {dev.deviceId} · {dev.cellCount}S {dev.chemistry} · {dev.nominalCapacityAh}Ah
                          </div>
                        </div>
                        <span
                          className={`font-mono text-[10px] font-semibold shrink-0 ${
                            isThisConnected
                              ? 'text-emerald-600 dark:text-emerald-400'
                              : isSelected
                              ? 'gp-accent-text'
                              : 'gp-muted'
                          }`}
                        >
                          {isThisConnected
                            ? 'BMS CONNECTED'
                            : isSelected
                            ? cloudSessionActive
                              ? 'ACTIVE'
                              : 'SELECTED'
                            : 'Select'}
                        </span>
                      </button>
                    );
                  })}
                </div>
              </div>
            )}

            <div className="gp-inset flex flex-wrap items-center justify-between gap-3 border gp-border rounded-xl p-3 text-xs">
              <span className="gp-muted">
                Target Gateway Device ID (e.g. A4_C1_38_06_B8_4A):
              </span>
              <div className="flex items-center gap-2">
                <input
                  type="text"
                  value={manualIdDraft}
                  onChange={(e) => setManualIdDraft(e.target.value)}
                  onBlur={() => {
                    const next = manualIdDraft.trim();
                    if (next !== selectedDeviceId) {
                      onSelectDevice(next);
                    }
                  }}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter') {
                      onSelectDevice(manualIdDraft.trim());
                    }
                  }}
                  placeholder="e.g. A4_C1_38_06_B8_4A"
                  className="px-2.5 py-1.5 font-mono text-xs rounded-lg border gp-border gp-surface"
                />
                {manualIdDraft.trim() !== selectedDeviceId && (
                  <button
                    type="button"
                    onClick={() => onSelectDevice(manualIdDraft.trim())}
                    className="px-2.5 py-1.5 rounded-lg border gp-accent-soft font-semibold cursor-pointer"
                  >
                    Watch ID
                  </button>
                )}
              </div>
            </div>
          </div>
        )}
      </section>

      {/* Firebase / Cloud Connection Status & Diagnostics */}
      <section className="grid grid-cols-1 lg:grid-cols-2 gap-5">
        <div className="gp-surface rounded-2xl border gp-border p-5 space-y-4">
          <div className="flex items-center justify-between gap-3">
            <div className="flex items-center gap-2.5">
              <Cloud className="w-4 h-4 gp-accent-text" />
              <h2 className="font-display text-sm font-semibold">
                Firebase &amp; Authentication Status
              </h2>
            </div>
            <span className={`font-mono text-[11px] font-semibold ${firebaseTone}`}>
              {firebaseSyncLabel}
            </span>
          </div>

          <div className="gp-inset border gp-border rounded-xl p-3.5 space-y-2 text-xs font-mono">
            <div className="flex justify-between gap-2">
              <span className="gp-muted">Firebase Project</span>
              <span className="truncate">{firebaseProjectId}</span>
            </div>
            <div className="flex justify-between gap-2">
              <span className="gp-muted">Realtime Database</span>
              <span
                className={
                  rtdbConfigured
                    ? 'text-emerald-600 dark:text-emerald-400'
                    : 'text-amber-600 dark:text-amber-400'
                }
              >
                {rtdbConfigured ? 'Configured & Ready' : 'Disabled'}
              </span>
            </div>
            <div className="flex justify-between gap-2">
              <span className="gp-muted">Operator Account</span>
              <span className="truncate max-w-[240px]">
                {firebaseUserEmail ?? 'Not signed in'}
              </span>
            </div>
            <div className="flex justify-between gap-2">
              <span className="gp-muted">Firebase UID</span>
              <span
                className="truncate max-w-[240px]"
                title={firebaseUserUid ?? undefined}
              >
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
                    className="inline-flex items-center gap-1 px-2 py-0.5 rounded border border-amber-500/40 text-amber-600 dark:text-amber-300 hover:bg-amber-500/10 text-[10px] cursor-pointer"
                  >
                    <RefreshCw className="w-2.5 h-2.5" />
                    <span>Refresh</span>
                  </button>
                )}
              </div>
            </div>
          </div>

          <p className="text-[11px] font-mono gp-muted truncate" title={rtdbStatusText}>
            {rtdbStatusText}
          </p>
        </div>

        <div className="gp-surface rounded-2xl border gp-border p-5 space-y-4">
          <div className="flex items-center justify-between gap-3">
            <div className="flex items-center gap-2.5">
              <Wifi className="w-4 h-4 text-emerald-500" />
              <h2 className="font-display text-sm font-semibold">
                Cloud Stream &amp; Gateway Diagnostics
              </h2>
            </div>
            <span
              className={`inline-flex items-center gap-1 font-mono text-[11px] font-semibold ${
                telemetryHealth.status === 'LIVE'
                  ? 'text-emerald-600 dark:text-emerald-400'
                  : telemetryHealth.status === 'STALE'
                  ? 'text-amber-600 dark:text-amber-400'
                  : 'gp-muted'
              }`}
            >
              <Activity className="w-3 h-3" />
              <span>
                {telemetryHealth.status === 'STALE'
                  ? `STALE (${telemetryHealth.ageSeconds ?? '--'}s)`
                  : telemetryHealth.status}
              </span>
            </span>
          </div>

          <div className="gp-inset border gp-border rounded-xl p-3.5 space-y-2 text-xs font-mono">
            <div className="flex justify-between gap-2">
              <span className="gp-muted">Telemetry Transport</span>
              <span>{streamTransportLabel}</span>
            </div>
            <div className="flex justify-between gap-2">
              <span className="gp-muted">Android Gateway Heartbeat</span>
              <span className={gatewayTone}>
                {remoteGatewayStatus
                  ? `${cloudStatus.gatewayState} · ${formatTimestamp(remoteGatewayStatus.updatedAtIso)}`
                  : '--'}
              </span>
            </div>
            <div className="flex justify-between gap-2">
              <span className="gp-muted">Stream Rate / Sequence</span>
              <span>
                {latency.samplingHz > 0 || remoteGatewayStatus?.samplingHz
                  ? `${latency.samplingHz || remoteGatewayStatus?.samplingHz} Hz · #${latency.packetSequence}`
                  : '--'}
              </span>
            </div>
            <div className="flex justify-between gap-2">
              <span className="gp-muted">Cloud Delivery / Render</span>
              <span>
                {latency.cloudDeliveryMs !== null && latency.cloudDeliveryMs !== undefined
                  ? `${latency.cloudDeliveryMs} ms`
                  : latency.cloudUploadMs !== null
                  ? `${latency.cloudUploadMs} ms`
                  : '--'}{' '}
                /{' '}
                {latency.renderLatencyMs !== null ? `${latency.renderLatencyMs} ms` : '--'}
              </span>
            </div>
            <div className="flex justify-between gap-2">
              <span className="gp-muted">Firmware / Hardware</span>
              <span className="truncate max-w-[220px]">
                {deviceInfo
                  ? `${deviceInfo.hardwareVersion || '--'} · ${deviceInfo.softwareVersion || '--'}`
                  : '--'}
              </span>
            </div>
          </div>

          {cloudError ? (
            <div className="rounded-xl border border-rose-500/40 bg-rose-500/10 px-3 py-2 text-[11px] font-mono text-rose-600 dark:text-rose-300">
              {cloudError}
            </div>
          ) : (
            <div className="flex items-center gap-1.5 text-[11px] font-mono gp-muted">
              <ShieldCheck className="w-3.5 h-3.5 text-emerald-500 shrink-0" />
              <span>Authenticated ownerUid &amp; verified email enforcement active</span>
            </div>
          )}
        </div>
      </section>

      {(signedIn || pipelineDiagnostics.length > 0 || Boolean(probeReport) || probeBusy) && (
        <PipelineDiagnosticsPanel
          deviceId={selectedDeviceId}
          diagnostics={pipelineDiagnostics}
          health={telemetryHealth}
          lastRemoteTelemetry={lastRemoteTelemetry}
          lastTelemetrySource={lastTelemetrySource}
          lastTelemetryIso={lastTelemetryIso}
          probeReport={probeReport}
          probeBusy={probeBusy}
          onRunProbes={onRunProbes}
        />
      )}

      <FirestoreReadDiagnosticsPanel onRetryFirestore={onRetryFirestore} />
    </div>
  );
};
