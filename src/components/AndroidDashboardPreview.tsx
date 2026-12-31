import React, { useMemo, useState } from 'react';
import {
  Activity,
  BarChart3,
  Bell,
  BellRing,
  Cloud,
  CloudOff,
  Copy,
  Download,
  Grid3X3,
  History,
  Info,
  LayoutDashboard,
  Loader2,
  LogIn,
  LogOut,
  Maximize2,
  Menu,
  Monitor,
  MoreHorizontal,
  Power,
  RefreshCw,
  Router,
  Share2,
  Sliders,
  Smartphone,
  Sun,
  Moon,
  Tablet,
  Volume2,
  Wifi,
  X,
} from 'lucide-react';
import {
  AuditLogEntry,
  BleConnectionState,
  BmsConfigParam,
  BmsDeviceInfo,
  BmsTelemetry,
  CommandExecutionRecord,
  ConfigBackup,
  DashboardWidgetConfig,
  HistoryPoint,
  LatencyMetrics,
  UserPreferences,
} from '../types/bms';
import {
  CloudDashboardStatusSummary,
  DeviceOwnershipCheckResult,
  DiscoveredGatewayDevice,
  GatewayConnectionEvaluation,
  PipelinePathDiagnostic,
  RemoteGatewayStatusSnapshot,
  RemoteTelemetrySnapshot,
  WebGatewayConnectionMode,
} from '../services/firebaseSyncService';
import { FirebasePathProbeReport } from '../services/firebasePathProbe';
import { TelemetryHealthEvaluation } from '../services/webBleService';
import {
  LowBatteryAlarmConfig,
  LowBatteryAlarmState,
  WebPushReadiness,
} from '../services/lowBatteryAlarmService';
import {
  BMS_THEMES,
  BmsThemeId,
  ChargingLedConfig,
  ClockConfig,
  getThemeDefinition,
  GraphPreferences,
} from '../theme/bmsThemes';
import { DashboardView } from './DashboardView';
import { CellMonitorView } from './CellMonitorView';
import { HistoryAndAndroidView } from './HistoryAndAndroidView';
import { ControlsCenterView } from './ControlsCenterView';
import { ConfigCenterView } from './ConfigCenterView';
import { ConnectionsView } from './ConnectionsView';
import { FirebaseUsageView } from './FirebaseUsageView';
import { BatteryAlarmPanel } from './BatteryAlarmPanel';
import { AppearanceSettingsPanel } from './AppearanceSettingsPanel';
import { PipelineDiagnosticsPanel } from './PipelineDiagnosticsPanel';
import { FirestoreReadDiagnosticsPanel } from './FirestoreReadDiagnosticsPanel';

export type AndroidSectionId =
  | 'overview'
  | 'cells'
  | 'history'
  | 'controls'
  | 'config'
  | 'connections'
  | 'gateway'
  | 'usage'
  | 'alarms';

type PreviewFrameMode = 'phone' | 'tablet' | 'expanded';

type ControlAction =
  | 'toggle_charge'
  | 'toggle_discharge'
  | 'toggle_balancer'
  | 'emergency_cutoff'
  | 'restart_bms'
  | 'power_off_bms';

interface AndroidDashboardPreviewProps {
  onOpenFullWebDashboard: () => void;

  // Theme & preferences
  themeId: BmsThemeId;
  onSelectTheme: (next: BmsThemeId) => void;
  clockConfig: ClockConfig;
  onUpdateClock: (next: ClockConfig) => void;
  chargingLedConfig?: ChargingLedConfig;
  onUpdateChargingLed?: (next: ChargingLedConfig) => void;
  graphPrefs: GraphPreferences;
  onUpdateGraphPrefs: (next: GraphPreferences) => void;
  widgets: DashboardWidgetConfig[];
  onUpdateWidgets: (next: DashboardWidgetConfig[]) => void;
  preferences: UserPreferences;
  onTogglePowerUnit: () => void;
  onToggleTempUnit: () => void;

  // Auth & Firebase
  authReady: boolean;
  authActionBusy: boolean;
  signedIn: boolean;
  emailVerified: boolean | null;
  firebaseUserEmail: string | null;
  firebaseUserUid: string | null;
  firebaseProjectId: string;
  rtdbConfigured: boolean;
  rtdbStatusText: string;
  rtdbConnected: boolean;
  rtdbOffsetMs: number;
  firebaseSyncLabel: string;
  cloudError: string | null;
  quotaCooldownActive: boolean;
  quotaCooldownRemainingSeconds: number;
  onDismissCloudError: () => void;
  onSignIn: () => void;
  onSignOut: () => void;
  onRefreshVerification: () => void;
  onRetryFirestore: () => void;

  // Discovery, session & ownership
  gatewayConnection: GatewayConnectionEvaluation;
  discoveredDevices: DiscoveredGatewayDevice[];
  selectedDeviceId: string;
  onSelectDeviceId: (id: string) => void;
  connectionMode: WebGatewayConnectionMode;
  onChangeConnectionMode: (mode: WebGatewayConnectionMode) => void;
  cloudSessionActive: boolean;
  onConnectCloudSession: () => void;
  onDisconnectCloudSession: () => void;
  ownershipCheck: DeviceOwnershipCheckResult | null;
  ownershipCheckBusy: boolean;
  onVerifyOwnership: () => void;

  // Live telemetry & gateway state
  bleState: BleConnectionState;
  visibleTelemetry: BmsTelemetry | null;
  activeTelemetry: BmsTelemetry | null;
  enrichedRemoteTelemetry: BmsTelemetry | null;
  activeDeviceInfo: BmsDeviceInfo | null;
  isDisplayableTelemetry: boolean;
  telemetryHealth: TelemetryHealthEvaluation;
  cloudStatus: CloudDashboardStatusSummary;
  remoteGatewayStatus: RemoteGatewayStatusSnapshot | null;
  remoteTelemetrySnapshot: RemoteTelemetrySnapshot | null;
  lastKnownCycleCount: number | null;
  communicationFailure: boolean;
  latency: LatencyMetrics;
  controlTransport: 'local_ble' | 'firebase_gateway' | 'offline';
  telemetryTransport: 'local_ble' | 'firebase_gateway' | 'none';

  // History & Exports
  history: HistoryPoint[];
  historyLoading: boolean;
  historyHasMore: boolean;
  historyNotice: string | null;
  onLoadHistory: (opts?: { forceRefresh?: boolean; loadOlder?: boolean }) => void;

  // Configuration & Controls
  params: BmsConfigParam[];
  commandHistory: CommandExecutionRecord[];
  auditLogs: AuditLogEntry[];
  backups: ConfigBackup[];
  onProposeChange: (paramId: string, value: number | boolean | string) => void;
  onCommitParameter: (
    param: BmsConfigParam,
    nextValue: number | boolean | string,
    onProgress?: (status: CommandExecutionRecord['status'], note?: string) => void
  ) => Promise<{ ok: boolean; verified?: boolean; status?: string; message: string }>;
  onExecuteControl: (
    action: ControlAction
  ) => Promise<{ ok: boolean; verified: boolean; status: string; message: string }>;
  onCreateBackup: () => void;
  onRestoreBackup: (backup: ConfigBackup) => Promise<{ ok: boolean; message: string }>;
  onImportBackupJson: (rawJson: string) => Promise<{ ok: boolean; message: string }>;

  // Alarms
  alarmConfig: LowBatteryAlarmConfig;
  alarmState: LowBatteryAlarmState;
  alarmDeviceId: string;
  alarmOwnerVerified: boolean;
  webPushReadiness: WebPushReadiness;
  alarmSyncMessage: string;
  onUpdateAlarmConfig: (next: LowBatteryAlarmConfig) => void;
  onEnableAlarmNotifications: () => Promise<{ ok: boolean; message: string }>;
  onDisableAlarmPush: () => Promise<void>;
  onSendTestAlarm: () => boolean;

  // Diagnostics & Probes
  pipelineDiagnostics: PipelinePathDiagnostic[];
  probeReport: FirebasePathProbeReport | null;
  probeBusy: boolean;
  onRunProbes: () => void;
}

const SECTION_ITEMS: Array<{
  id: AndroidSectionId;
  label: string;
  shortLabel: string;
  group: 'Monitor' | 'Control' | 'System';
  icon: React.FC<{ className?: string }>;
}> = [
  { id: 'overview', label: 'Overview', shortLabel: 'Overview', group: 'Monitor', icon: LayoutDashboard },
  { id: 'cells', label: 'Cell Matrix', shortLabel: 'Cells', group: 'Monitor', icon: Grid3X3 },
  { id: 'history', label: 'History & Exports', shortLabel: 'History', group: 'Monitor', icon: History },
  { id: 'controls', label: 'Controls', shortLabel: 'Controls', group: 'Control', icon: Power },
  { id: 'config', label: 'Configuration', shortLabel: 'Config', group: 'Control', icon: Sliders },
  { id: 'connections', label: 'Connection', shortLabel: 'Connect', group: 'System', icon: Wifi },
  { id: 'gateway', label: 'Gateway & Cloud', shortLabel: 'Gateway', group: 'System', icon: Router },
  { id: 'usage', label: 'Firebase Usage', shortLabel: 'Usage', group: 'System', icon: BarChart3 },
  { id: 'alarms', label: 'Alarm Settings', shortLabel: 'Alarms', group: 'System', icon: Bell },
];

const PRIMARY_BOTTOM_TABS: AndroidSectionId[] = ['overview', 'cells', 'history', 'controls', 'config'];

function fmtTime(iso: string | null | undefined): string {
  if (!iso) return 'Never';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleTimeString([], {
    hour12: false,
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
}

export const AndroidDashboardPreview: React.FC<AndroidDashboardPreviewProps> = ({
  onOpenFullWebDashboard,
  themeId,
  onSelectTheme,
  clockConfig,
  onUpdateClock,
  chargingLedConfig,
  onUpdateChargingLed,
  graphPrefs,
  onUpdateGraphPrefs,
  widgets,
  onUpdateWidgets,
  preferences,
  onTogglePowerUnit,
  onToggleTempUnit,
  authReady,
  authActionBusy,
  signedIn,
  emailVerified,
  firebaseUserEmail,
  firebaseUserUid,
  firebaseProjectId,
  rtdbConfigured,
  rtdbStatusText,
  rtdbConnected,
  rtdbOffsetMs,
  firebaseSyncLabel,
  cloudError,
  quotaCooldownActive,
  quotaCooldownRemainingSeconds,
  onDismissCloudError,
  onSignIn,
  onSignOut,
  onRefreshVerification,
  onRetryFirestore,
  gatewayConnection,
  discoveredDevices,
  selectedDeviceId,
  onSelectDeviceId,
  connectionMode,
  onChangeConnectionMode,
  cloudSessionActive,
  onConnectCloudSession,
  onDisconnectCloudSession,
  ownershipCheck,
  ownershipCheckBusy,
  onVerifyOwnership,
  bleState,
  visibleTelemetry,
  activeTelemetry,
  enrichedRemoteTelemetry,
  activeDeviceInfo,
  isDisplayableTelemetry,
  telemetryHealth,
  cloudStatus,
  remoteGatewayStatus,
  remoteTelemetrySnapshot,
  lastKnownCycleCount,
  communicationFailure,
  latency,
  controlTransport,
  telemetryTransport,
  history,
  historyLoading,
  historyHasMore,
  historyNotice,
  onLoadHistory,
  params,
  commandHistory,
  auditLogs,
  backups,
  onProposeChange,
  onCommitParameter,
  onExecuteControl,
  onCreateBackup,
  onRestoreBackup,
  onImportBackupJson,
  alarmConfig,
  alarmState,
  alarmDeviceId,
  alarmOwnerVerified,
  webPushReadiness,
  alarmSyncMessage,
  onUpdateAlarmConfig,
  onEnableAlarmNotifications,
  onDisableAlarmPush,
  onSendTestAlarm,
  pipelineDiagnostics,
  probeReport,
  probeBusy,
  onRunProbes,
}) => {
  const [activeSection, setActiveSection] = useState<AndroidSectionId>('overview');
  const [drawerOpen, setDrawerOpen] = useState<boolean>(false);
  const [frameMode, setFrameMode] = useState<PreviewFrameMode>('expanded');
  const [diagToast, setDiagToast] = useState<string | null>(null);
  const [localClockText, setLocalClockText] = useState<string>(() =>
    new Date().toLocaleTimeString([], { hour12: false, hour: '2-digit', minute: '2-digit' })
  );
  const contentScrollRef = React.useRef<HTMLDivElement | null>(null);

  React.useEffect(() => {
    const id = window.setInterval(() => {
      setLocalClockText(
        new Date().toLocaleTimeString([], { hour12: false, hour: '2-digit', minute: '2-digit' })
      );
    }, 15000);
    return () => window.clearInterval(id);
  }, []);

  const navigateTo = (section: AndroidSectionId) => {
    setActiveSection(section);
    setDrawerOpen(false);
    if (contentScrollRef.current) {
      contentScrollRef.current.scrollTo({ top: 0, behavior: 'smooth' });
    }
  };

  const activeTheme = getThemeDefinition(themeId);
  const isVerifiedSignedIn = signedIn && emailVerified !== false;
  const gatewayOnline = cloudStatus.gatewayState === 'ONLINE';
  const activeMeta = SECTION_ITEMS.find((s) => s.id === activeSection) ?? SECTION_ITEMS[0];

  const handleCycleTheme = () => {
    const idx = BMS_THEMES.findIndex((t) => t.id === themeId);
    onSelectTheme(BMS_THEMES[(idx + 1) % BMS_THEMES.length].id);
  };

  const freshnessLabel = isDisplayableTelemetry
    ? 'LIVE DATA'
    : telemetryHealth.status === 'STALE'
    ? 'STALE'
    : isVerifiedSignedIn && gatewayOnline
    ? 'WAITING'
    : 'OFFLINE';

  const freshnessClass = isDisplayableTelemetry
    ? 'text-emerald-500 border-emerald-500/40 bg-emerald-500/10'
    : telemetryHealth.status === 'STALE'
    ? 'text-amber-500 border-amber-500/40 bg-amber-500/10'
    : 'gp-muted border-[var(--gp-border)] gp-inset';

  const remoteControlTransport: 'local_ble' | 'firebase_gateway' | 'offline' =
    controlTransport === 'firebase_gateway' ? 'firebase_gateway' : 'offline';

  const diagnosticReportText = useMemo(() => {
    const lastCmd = commandHistory[0] ?? null;
    return [
      'GIGAPOWERBMS Android Remote Dashboard Diagnostics',
      `Generated: ${new Date().toISOString()}`,
      `Project: ${firebaseProjectId}`,
      `Auth Signed In: ${signedIn ? 'YES' : 'NO'}`,
      `Auth Email: ${firebaseUserEmail ?? 'None'}`,
      `Auth UID: ${firebaseUserUid ?? 'None'}`,
      `Email Verified: ${emailVerified === null ? 'Unknown' : emailVerified ? 'YES' : 'NO'}`,
      `RTDB Configured: ${rtdbConfigured ? 'YES' : 'NO'}`,
      `RTDB Connected: ${rtdbConnected ? 'YES' : 'NO'}`,
      `RTDB Server Offset: ${rtdbOffsetMs} ms`,
      `Gateway Device ID: ${selectedDeviceId || 'None'}`,
      `Gateway Status: ${cloudStatus.gatewayState}`,
      `Gateway BMS Link: ${remoteGatewayStatus?.bleState ?? 'Unknown'}`,
      `Last Heartbeat: ${remoteGatewayStatus?.updatedAtIso ?? 'Never'}`,
      `Last Telemetry Packet: ${remoteTelemetrySnapshot?.updatedAtIso ?? 'Never'}`,
      `Delivery Source: ${remoteTelemetrySnapshot?.deliverySource ?? 'none'}`,
      `Freshness: ${telemetryHealth.status} (${telemetryHealth.ageSeconds ?? '--'}s)`,
      `Control Transport: ${remoteControlTransport}`,
      `Last Command: ${
        lastCmd
          ? `${lastCmd.targetName} → ${lastCmd.requestedValue} [${lastCmd.status}] verified=${lastCmd.verifiedValue ?? 'none'}`
          : 'None'
      }`,
      `Cloud Error: ${cloudError ?? 'None'}`,
    ].join('\n');
  }, [
    firebaseProjectId,
    signedIn,
    firebaseUserEmail,
    firebaseUserUid,
    emailVerified,
    rtdbConfigured,
    rtdbConnected,
    rtdbOffsetMs,
    selectedDeviceId,
    cloudStatus.gatewayState,
    remoteGatewayStatus,
    remoteTelemetrySnapshot,
    telemetryHealth,
    remoteControlTransport,
    commandHistory,
    cloudError,
  ]);

  const handleCopyReport = async () => {
    try {
      await navigator.clipboard.writeText(diagnosticReportText);
      setDiagToast('Diagnostic report copied to clipboard.');
    } catch {
      setDiagToast('Clipboard permission unavailable in this browser.');
    }
    window.setTimeout(() => setDiagToast(null), 3500);
  };

  const handleShareReport = async () => {
    if (typeof navigator.share === 'function') {
      try {
        await navigator.share({
          title: 'GIGAPOWERBMS Remote Diagnostics',
          text: diagnosticReportText,
        });
        return;
      } catch {
        // Fallback to clipboard
      }
    }
    await handleCopyReport();
  };

  const frameClass =
    frameMode === 'phone'
      ? 'max-w-[432px] w-full mx-auto rounded-[28px] border-[3px] shadow-2xl overflow-hidden'
      : frameMode === 'tablet'
      ? 'max-w-[820px] w-full mx-auto rounded-[22px] border-[2px] shadow-2xl overflow-hidden'
      : 'w-full max-w-[1440px] mx-auto rounded-2xl border shadow-xl overflow-hidden';

  const navGroups: Array<'Monitor' | 'Control' | 'System'> = ['Monitor', 'Control', 'System'];
  const drawerActive = drawerOpen;
  const secondaryActive = !PRIMARY_BOTTOM_TABS.includes(activeSection);

  return (
    <div className="min-h-screen gp-canvas flex flex-col">
      {/* Top Preview Controls Toolbar */}
      <div className="border-b gp-surface sticky top-0 z-40">
        <div className="max-w-[1480px] mx-auto px-3 sm:px-5 py-2 flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2.5 min-w-0">
            <Smartphone className="w-4 h-4 gp-accent-text shrink-0" />
            <div className="min-w-0">
              <div className="font-display text-xs sm:text-sm font-bold tracking-tight truncate">
                GIGAPOWERBMS Android Dashboard — Complete Remote Edition
              </div>
              <div className="text-[10px] font-mono gp-muted truncate">
                All 8 sections restored · Firebase Remote Client ({firebaseProjectId})
              </div>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-1.5">
            {/* Responsive Frame Switcher */}
            <div className="inline-flex rounded-lg border gp-inset p-0.5">
              <button
                type="button"
                onClick={() => setFrameMode('phone')}
                className={`inline-flex items-center gap-1 px-2 py-1 rounded-md text-[11px] font-medium whitespace-nowrap cursor-pointer ${
                  frameMode === 'phone' ? 'gp-accent-soft border font-semibold' : 'gp-muted'
                }`}
              >
                <Smartphone className="w-3 h-3" />
                <span>Phone</span>
              </button>
              <button
                type="button"
                onClick={() => setFrameMode('tablet')}
                className={`inline-flex items-center gap-1 px-2 py-1 rounded-md text-[11px] font-medium whitespace-nowrap cursor-pointer ${
                  frameMode === 'tablet' ? 'gp-accent-soft border font-semibold' : 'gp-muted'
                }`}
              >
                <Tablet className="w-3 h-3" />
                <span>Tablet</span>
              </button>
              <button
                type="button"
                onClick={() => setFrameMode('expanded')}
                className={`inline-flex items-center gap-1 px-2 py-1 rounded-md text-[11px] font-medium whitespace-nowrap cursor-pointer ${
                  frameMode === 'expanded' ? 'gp-accent-soft border font-semibold' : 'gp-muted'
                }`}
              >
                <Maximize2 className="w-3 h-3" />
                <span>Expanded</span>
              </button>
            </div>

            <select
              aria-label="Select dashboard theme"
              value={themeId}
              onChange={(e) => onSelectTheme(e.target.value as BmsThemeId)}
              className="px-2 py-1 rounded-lg border gp-inset text-[11px] font-medium cursor-pointer"
            >
              {BMS_THEMES.map((t) => (
                <option key={t.id} value={t.id}>
                  {t.name}
                </option>
              ))}
            </select>

            <a
              href="/api/export-android-zip"
              download="GIGAPOWERBMS-Android-Source.zip"
              className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-lg border gp-inset text-[11px] font-medium hover:opacity-90 whitespace-nowrap"
            >
              <Download className="w-3 h-3 gp-accent-text" />
              <span className="hidden sm:inline">Android ZIP</span>
            </a>

            <button
              type="button"
              onClick={onOpenFullWebDashboard}
              className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-lg gp-accent-soft border text-[11px] font-semibold hover:opacity-90 whitespace-nowrap cursor-pointer"
            >
              <Monitor className="w-3 h-3" />
              <span>Full Web</span>
            </button>
          </div>
        </div>

        {/* Honest Container & Architecture Strip */}
        <div className="border-t gp-inset">
          <div className="max-w-[1480px] mx-auto px-3 sm:px-5 py-1.5 flex items-center gap-2 text-[10px] font-mono gp-muted">
            <Info className="w-3.5 h-3.5 gp-accent-text shrink-0" />
            <span>
              Remote Firebase flow: Existing Gateway → JK BMS → Firebase → Android Dashboard. No direct Bluetooth scanning. Preview renders live Firebase in browser; native ringtone picker &amp; lock-screen alarm service require the installed APK.
            </span>
          </div>
        </div>
      </div>

      {/* Centered Android Shell */}
      <div className="flex-1 px-2 sm:px-4 py-4 flex flex-col">
        <div
          className={`${frameClass} gp-canvas relative flex flex-col flex-1 min-h-[760px]`}
          style={{ borderColor: 'var(--gp-border)' }}
        >
          {/* Android Status Bar (Phone/Tablet frames) */}
          {frameMode !== 'expanded' && (
            <div className="px-4 py-1.5 gp-surface flex items-center justify-between text-[10px] font-mono gp-muted select-none border-b border-[var(--gp-border)]/40">
              <span className="tabular-nums font-semibold">{localClockText}</span>
              <span
                className="w-16 h-2.5 rounded-full bg-black/25 dark:bg-white/10"
                aria-hidden="true"
              />
              <span className="inline-flex items-center gap-1.5">
                {rtdbConnected ? (
                  <Cloud className="w-3 h-3 text-emerald-500" />
                ) : (
                  <CloudOff className="w-3 h-3 gp-muted" />
                )}
                <span>{gatewayOnline ? 'GW' : '--'}</span>
              </span>
            </div>
          )}

          {/* Android App Top Bar */}
          <header className="px-3 sm:px-4 py-2.5 gp-surface border-b flex items-center justify-between gap-2 shrink-0">
            <div className="flex items-center gap-2 min-w-0">
              <button
                type="button"
                aria-label="Open Android Navigation Drawer"
                onClick={() => setDrawerOpen(true)}
                className="p-2 rounded-lg border gp-inset hover:opacity-90 shrink-0 cursor-pointer"
              >
                <Menu className="w-4 h-4" />
              </button>
              <img
                src="/branding/gigapowerbms-logo.jpg"
                alt="GIGAPOWERBMS"
                referrerPolicy="no-referrer"
                onError={(e) => {
                  e.currentTarget.src = '/icon.svg';
                }}
                className="w-8 h-8 rounded-lg object-cover border shrink-0 bg-[#06090F]"
                style={{ borderColor: 'var(--gp-accent)' }}
              />
              <div className="min-w-0">
                <div className="font-display text-xs sm:text-sm font-extrabold tracking-tight truncate">
                  {activeMeta.label}
                </div>
                <div className="text-[10px] font-mono gp-muted truncate">
                  GIGAPOWERBMS · Remote Cloud Dashboard
                </div>
              </div>
            </div>

            <div className="flex items-center gap-1.5 shrink-0">
              <span
                className={`px-2 py-0.5 rounded border text-[9px] font-mono font-bold whitespace-nowrap ${freshnessClass}`}
              >
                {freshnessLabel}
              </span>

              {signedIn ? (
                <button
                  type="button"
                  disabled={authActionBusy}
                  onClick={onSignOut}
                  title="Sign out"
                  className="hidden sm:inline-flex items-center gap-1 px-2 py-1 rounded border gp-inset text-[10px] font-medium cursor-pointer disabled:opacity-50"
                >
                  <LogOut className="w-3 h-3" />
                  <span>Out</span>
                </button>
              ) : (
                <button
                  type="button"
                  disabled={!authReady || authActionBusy}
                  onClick={onSignIn}
                  className="inline-flex items-center gap-1 px-2 py-1 rounded border gp-accent-soft text-[10px] font-semibold cursor-pointer disabled:opacity-50 whitespace-nowrap"
                >
                  <LogIn className="w-3 h-3" />
                  <span>Sign In</span>
                </button>
              )}

              <button
                type="button"
                onClick={onToggleTempUnit}
                className="px-1.5 py-1 rounded border gp-inset text-[10px] font-mono cursor-pointer"
                title="Toggle temperature unit"
              >
                °{preferences.tempUnit}
              </button>
              <button
                type="button"
                onClick={onTogglePowerUnit}
                className="px-1.5 py-1 rounded border gp-inset text-[10px] font-mono cursor-pointer"
                title="Toggle power unit"
              >
                {preferences.powerUnit}
              </button>
              <button
                type="button"
                onClick={handleCycleTheme}
                title={`Theme: ${activeTheme.name}`}
                className="p-1.5 rounded border gp-inset cursor-pointer"
              >
                {activeTheme.isDark ? (
                  <Sun className="w-3.5 h-3.5 text-amber-400" />
                ) : (
                  <Moon className="w-3.5 h-3.5 gp-accent-text" />
                )}
              </button>
            </div>
          </header>

          {/* Compact Persistent Section Chips Strip (tablet & expanded only; mobile uses Drawer + Bottom Nav) */}
          {frameMode !== 'phone' && (
            <div className="px-3 sm:px-4 py-1.5 gp-surface border-b flex items-center gap-1.5 overflow-x-auto shrink-0">
              {SECTION_ITEMS.map((item) => {
                const Icon = item.icon;
                const isActive = activeSection === item.id;
                const showAlertDot =
                  item.id === 'alarms' && alarmConfig.enabled && alarmState.triggered;
                return (
                  <button
                    key={item.id}
                    type="button"
                    onClick={() => navigateTo(item.id)}
                    className={`inline-flex items-center gap-1.5 px-2.5 py-1.5 rounded-lg border text-[11px] font-medium whitespace-nowrap shrink-0 cursor-pointer transition-colors ${
                      isActive
                        ? 'gp-accent-soft font-semibold'
                        : 'gp-inset gp-muted hover:opacity-90 border-transparent'
                    }`}
                  >
                    <Icon className="w-3.5 h-3.5 shrink-0" />
                    <span>{item.label}</span>
                    {showAlertDot && (
                      <span className="w-2 h-2 rounded-full bg-rose-500" aria-hidden="true" />
                    )}
                  </button>
                );
              })}
            </div>
          )}

          {/* Triggered Alarm Alert Banner */}
          {alarmConfig.enabled && alarmState.triggered && (
            <div className="px-3.5 py-2 bg-rose-500/15 border-b border-rose-500/40 flex items-center justify-between gap-2 shrink-0">
              <div className="flex items-center gap-2 text-rose-600 dark:text-rose-300 text-xs font-mono font-semibold min-w-0">
                <BellRing className="w-4 h-4 shrink-0" />
                <span className="truncate">
                  LOW SOC ALARM (≤ {alarmConfig.thresholdSoc}%)
                </span>
              </div>
              <button
                type="button"
                onClick={() => navigateTo('alarms')}
                className="px-2.5 py-1 rounded bg-rose-500 text-white text-[10px] font-semibold whitespace-nowrap cursor-pointer"
              >
                Alarm Settings
              </button>
            </div>
          )}

          {/* Email Verification / Quota / Cloud Error Banners */}
          {signedIn && emailVerified === false && (
            <div className="px-3.5 py-2 bg-amber-500/10 border-b border-amber-500/40 text-[11px] font-mono text-amber-700 dark:text-amber-300 flex flex-wrap items-center justify-between gap-2 shrink-0">
              <span>
                Email verification required for {firebaseUserEmail ?? firebaseUserUid}.
              </span>
              <button
                type="button"
                disabled={authActionBusy}
                onClick={onRefreshVerification}
                className="px-2.5 py-1 rounded border border-amber-500/50 bg-amber-500/15 font-semibold cursor-pointer disabled:opacity-50"
              >
                {authActionBusy ? 'Checking...' : 'Refresh Verification'}
              </button>
            </div>
          )}

          {quotaCooldownActive && (
            <div className="px-3.5 py-2 bg-amber-500/10 border-b border-amber-500/40 text-[11px] font-mono text-amber-800 dark:text-amber-200 flex flex-wrap items-center justify-between gap-2 shrink-0">
              <span>
                Firestore Quota Cooldown ({quotaCooldownRemainingSeconds}s): Live RTDB remains active.
              </span>
              <button
                type="button"
                onClick={onRetryFirestore}
                className="px-2.5 py-1 rounded border border-amber-500/50 bg-amber-500/15 font-semibold cursor-pointer"
              >
                Retry Firestore
              </button>
            </div>
          )}

          {cloudError && (
            <div className="px-3.5 py-2 bg-rose-500/10 border-b border-rose-500/40 text-[11px] font-mono text-rose-600 dark:text-rose-300 flex items-start justify-between gap-2 shrink-0">
              <span>Firebase Sync Notice: {cloudError}</span>
              <button
                type="button"
                onClick={onDismissCloudError}
                className="underline shrink-0 cursor-pointer"
              >
                Dismiss
              </button>
            </div>
          )}

          {/* Main Scrollable Section Body */}
          <div
            ref={contentScrollRef}
            className="flex-1 overflow-y-auto px-3 sm:px-5 py-4 space-y-4"
          >
            {/* 1. OVERVIEW */}
            {activeSection === 'overview' && (
              <DashboardView
                telemetry={visibleTelemetry}
                deviceInfo={activeDeviceInfo}
                lastKnownCycleCount={lastKnownCycleCount}
                communicationFailure={communicationFailure}
                health={telemetryHealth}
                cloudStatus={cloudStatus}
                telemetryTransport={telemetryTransport}
                latency={latency}
                history={history}
                widgets={widgets}
                onUpdateWidgets={onUpdateWidgets}
                preferences={preferences}
                firebaseSyncLabel={firebaseSyncLabel}
                onQuickActionNavigate={(tab) => navigateTo(tab)}
                webRefreshIntervalMs={0}
                authReady={authReady}
                authActionBusy={authActionBusy}
                signedIn={signedIn}
                emailVerified={emailVerified}
                firebaseUserEmail={firebaseUserEmail}
                firebaseUserUid={firebaseUserUid}
                selectedDeviceId={selectedDeviceId}
                ownershipCheck={ownershipCheck}
                ownershipCheckBusy={ownershipCheckBusy}
                pipelineDiagnostics={pipelineDiagnostics}
                lastRemoteTelemetry={enrichedRemoteTelemetry}
                lastTelemetrySource={remoteTelemetrySnapshot?.deliverySource ?? null}
                lastTelemetryIso={remoteTelemetrySnapshot?.updatedAtIso ?? null}
                onSignIn={onSignIn}
                onVerifyOwnership={onVerifyOwnership}
                onOpenConnections={() => navigateTo('connections')}
                probeReport={probeReport}
                probeBusy={probeBusy}
                onRunProbes={onRunProbes}
                batteryAlarmConfig={alarmConfig}
                batteryAlarmState={alarmState}
                onOpenAlarmSettings={() => navigateTo('alarms')}
                clockConfig={clockConfig}
                chargingLedConfig={chargingLedConfig}
                graphPrefs={graphPrefs}
                onUpdateGraphPrefs={onUpdateGraphPrefs}
                onOpenThemeSettings={() => navigateTo('config')}
                hideVerticalBattery
              />
            )}

            {/* 2. CELL MATRIX */}
            {activeSection === 'cells' && (
              <CellMonitorView
                telemetry={isDisplayableTelemetry ? activeTelemetry : null}
                history={history}
                health={telemetryHealth}
                lastRemoteTelemetry={enrichedRemoteTelemetry}
                lastTelemetrySource={remoteTelemetrySnapshot?.deliverySource ?? null}
                lastTelemetryIso={remoteTelemetrySnapshot?.updatedAtIso ?? null}
                pipelineDiagnostics={pipelineDiagnostics}
                selectedDeviceId={selectedDeviceId}
              />
            )}

            {/* 3. HISTORY & EXPORTS */}
            {activeSection === 'history' && (
              <HistoryAndAndroidView
                history={history}
                connectionState={bleState}
                historyLoading={historyLoading}
                historyHasMore={historyHasMore}
                historyNotice={historyNotice}
                onLoadHistory={onLoadHistory}
              />
            )}

            {/* 4. CONTROLS */}
            {activeSection === 'controls' && (
              <ControlsCenterView
                telemetry={isDisplayableTelemetry ? activeTelemetry : null}
                deviceInfo={activeDeviceInfo}
                connectionState="disconnected"
                controlTransport={remoteControlTransport}
                gatewayDeviceId={selectedDeviceId.trim() || null}
                commandHistory={commandHistory}
                auditLogs={auditLogs}
                onExecuteControl={onExecuteControl}
              />
            )}

            {/* 5. CONFIGURATION */}
            {activeSection === 'config' && (
              <ConfigCenterView
                params={params}
                connectionState="disconnected"
                controlTransport={remoteControlTransport}
                gatewayDeviceId={selectedDeviceId.trim() || null}
                deviceInfo={activeDeviceInfo}
                telemetry={isDisplayableTelemetry ? activeTelemetry : null}
                cloudStatus={cloudStatus}
                commandHistory={commandHistory}
                backups={backups}
                pipelineDiagnostics={pipelineDiagnostics}
                health={telemetryHealth}
                onProposeChange={onProposeChange}
                onCommitParameter={onCommitParameter}
                onExecuteControl={onExecuteControl}
                onCreateBackup={onCreateBackup}
                onRestoreBackup={onRestoreBackup}
                onImportBackupJson={onImportBackupJson}
                batteryAlarmSlot={
                  <BatteryAlarmPanel
                    config={alarmConfig}
                    state={alarmState}
                    currentSocPercent={visibleTelemetry?.socPercent ?? null}
                    currentPackVoltageV={visibleTelemetry?.packVoltageV ?? null}
                    isLiveTelemetry={isDisplayableTelemetry}
                    deviceId={alarmDeviceId}
                    ownerVerified={alarmOwnerVerified}
                    pushReadiness={webPushReadiness}
                    syncMessage={alarmSyncMessage}
                    onUpdateConfig={onUpdateAlarmConfig}
                    onEnableNotifications={onEnableAlarmNotifications}
                    onDisablePush={onDisableAlarmPush}
                    onSendTestNotification={onSendTestAlarm}
                  />
                }
                appearanceSlot={
                  <AppearanceSettingsPanel
                    themeId={themeId}
                    clockConfig={clockConfig}
                    chargingLedConfig={chargingLedConfig}
                    onSelectTheme={onSelectTheme}
                    onUpdateClock={onUpdateClock}
                    onUpdateChargingLed={onUpdateChargingLed}
                  />
                }
              />
            )}

            {/* 6. CONNECTION */}
            {activeSection === 'connections' && (
              <ConnectionsView
                signedIn={isVerifiedSignedIn}
                onSignIn={onSignIn}
                gatewayConnection={gatewayConnection}
                cloudStatus={cloudStatus}
                discoveredDevices={discoveredDevices}
                selectedDeviceId={selectedDeviceId}
                onSelectDevice={onSelectDeviceId}
                connectionMode={connectionMode}
                onChangeConnectionMode={onChangeConnectionMode}
                cloudSessionActive={cloudSessionActive}
                onConnectCloudSession={onConnectCloudSession}
                onDisconnectCloudSession={onDisconnectCloudSession}
                ownershipCheck={ownershipCheck}
                ownershipCheckBusy={ownershipCheckBusy}
                onVerifyOwnership={onVerifyOwnership}
                deviceInfo={activeDeviceInfo}
                firebaseProjectId={firebaseProjectId}
                rtdbConfigured={rtdbConfigured}
                rtdbStatusText={rtdbStatusText}
                firebaseSyncLabel={firebaseSyncLabel}
                firebaseUserEmail={firebaseUserEmail}
                firebaseUserUid={firebaseUserUid}
                firebaseEmailVerified={emailVerified}
                remoteGatewayStatus={remoteGatewayStatus}
                telemetryHealth={telemetryHealth}
                telemetryTransport={telemetryTransport}
                latency={latency}
                cloudError={cloudError}
                probeReport={probeReport}
                probeBusy={probeBusy}
                onRunProbes={onRunProbes}
                pipelineDiagnostics={pipelineDiagnostics}
                lastRemoteTelemetry={enrichedRemoteTelemetry}
                lastTelemetrySource={remoteTelemetrySnapshot?.deliverySource ?? null}
                lastTelemetryIso={remoteTelemetrySnapshot?.updatedAtIso ?? null}
                onRefreshVerification={onRefreshVerification}
                onRetryFirestore={onRetryFirestore}
              />
            )}

            {/* 7. GATEWAY & CLOUD (Pure Remote Firebase Client — NO direct Bluetooth scanning controls!) */}
            {activeSection === 'gateway' && (
              <div className="space-y-4">
                <section className="gp-surface rounded-xl border p-4 space-y-3">
                  <div className="flex flex-wrap items-start justify-between gap-2">
                    <div>
                      <h2 className="text-base font-bold flex items-center gap-2">
                        <Router className="w-4 h-4 gp-accent-text" />
                        <span>Gateway &amp; Cloud Synchronization</span>
                      </h2>
                      <p className="text-xs gp-muted mt-0.5">
                        Remote Firebase Client architecture: Existing Gateway Mobile → JK BMS → Firebase → Android Dashboard. No direct Bluetooth scanning required on this phone.
                      </p>
                    </div>
                    <div className="flex items-center gap-1.5">
                      <button
                        type="button"
                        onClick={onVerifyOwnership}
                        disabled={ownershipCheckBusy}
                        className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-lg border gp-inset text-xs font-medium cursor-pointer disabled:opacity-50"
                      >
                        <RefreshCw className={`w-3.5 h-3.5 ${ownershipCheckBusy ? 'animate-spin' : ''}`} />
                        <span>Refresh</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => void handleCopyReport()}
                        className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-lg border gp-inset text-xs font-medium cursor-pointer"
                      >
                        <Copy className="w-3.5 h-3.5" />
                        <span>Copy</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => void handleShareReport()}
                        className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-lg border gp-inset text-xs font-medium cursor-pointer"
                      >
                        <Share2 className="w-3.5 h-3.5" />
                        <span>Share</span>
                      </button>
                    </div>
                  </div>
                  {diagToast && (
                    <div className="text-xs font-mono text-emerald-500">{diagToast}</div>
                  )}

                  <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3 text-xs font-mono">
                    <div className="gp-inset rounded-lg border p-3">
                      <div className="text-[10px] gp-muted uppercase">Gateway Device ID</div>
                      <div className="font-bold mt-1 break-all">{selectedDeviceId || 'None selected'}</div>
                    </div>
                    <div className="gp-inset rounded-lg border p-3">
                      <div className="text-[10px] gp-muted uppercase">Gateway Status</div>
                      <div className={`font-bold mt-1 ${gatewayOnline ? 'text-emerald-500' : 'text-amber-500'}`}>
                        {cloudStatus.gatewayState}
                      </div>
                      <div className="text-[10px] gp-muted mt-0.5">
                        BMS Link: {remoteGatewayStatus?.bleState ?? 'Unknown'}
                      </div>
                    </div>
                    <div className="gp-inset rounded-lg border p-3">
                      <div className="text-[10px] gp-muted uppercase">Last Heartbeat</div>
                      <div className="font-bold mt-1 tabular-nums">
                        {fmtTime(remoteGatewayStatus?.updatedAtIso)}
                      </div>
                      <div className="text-[10px] gp-muted mt-0.5">
                        Offset: {rtdbOffsetMs} ms
                      </div>
                    </div>
                    <div className="gp-inset rounded-lg border p-3">
                      <div className="text-[10px] gp-muted uppercase">Last Cloud Upload</div>
                      <div className="font-bold mt-1 tabular-nums">
                        {fmtTime(remoteTelemetrySnapshot?.updatedAtIso)}
                      </div>
                      <div className="text-[10px] gp-muted mt-0.5">
                        Source: {remoteTelemetrySnapshot?.deliverySource ?? 'waiting'}
                      </div>
                    </div>
                    <div className="gp-inset rounded-lg border p-3">
                      <div className="text-[10px] gp-muted uppercase">RTDB Synchronization</div>
                      <div className={`font-bold mt-1 ${rtdbConnected ? 'text-emerald-500' : 'text-amber-500'}`}>
                        {rtdbConfigured ? (rtdbConnected ? 'CONNECTED' : 'DISCONNECTED') : 'NOT SET'}
                      </div>
                    </div>
                    <div className="gp-inset rounded-lg border p-3">
                      <div className="text-[10px] gp-muted uppercase">Delivery Latency</div>
                      <div className="font-bold mt-1 tabular-nums">
                        {latency.cloudDeliveryMs !== null && latency.cloudDeliveryMs !== undefined
                          ? `${Math.round(latency.cloudDeliveryMs)} ms`
                          : latency.totalPipelineMs !== null
                          ? `${Math.round(latency.totalPipelineMs)} ms`
                          : '--'}
                      </div>
                      <div className="text-[10px] gp-muted mt-0.5">
                        {remoteGatewayStatus?.samplingHz !== null &&
                        remoteGatewayStatus?.samplingHz !== undefined
                          ? `${remoteGatewayStatus.samplingHz.toFixed(2)} Hz`
                          : `${latency.samplingHz.toFixed(2)} Hz`}
                      </div>
                    </div>
                    <div className="gp-inset rounded-lg border p-3">
                      <div className="text-[10px] gp-muted uppercase">Ownership Verification</div>
                      <div className={`font-bold mt-1 ${ownershipCheck?.ok ? 'text-emerald-500' : 'gp-muted'}`}>
                        {ownershipCheck ? (ownershipCheck.ok ? 'VERIFIED' : 'CHECK FAILED') : 'PENDING'}
                      </div>
                    </div>
                    <div className="gp-inset rounded-lg border p-3">
                      <div className="text-[10px] gp-muted uppercase">Synchronization Errors</div>
                      <div className={`font-bold mt-1 truncate ${cloudError ? 'text-rose-500' : 'text-emerald-500'}`}>
                        {cloudError ?? 'None'}
                      </div>
                    </div>
                  </div>

                  <div className="flex flex-wrap items-center gap-2 pt-1">
                    <button
                      type="button"
                      disabled={probeBusy || !isVerifiedSignedIn}
                      onClick={onRunProbes}
                      className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border gp-accent-soft text-xs font-semibold cursor-pointer disabled:opacity-45"
                    >
                      {probeBusy ? <Loader2 className="w-3.5 h-3.5 animate-spin" /> : <Activity className="w-3.5 h-3.5" />}
                      <span>Run Active Path Probes</span>
                    </button>
                    {quotaCooldownActive && (
                      <button
                        type="button"
                        onClick={onRetryFirestore}
                        className="px-3 py-1.5 rounded-lg border border-amber-500/40 bg-amber-500/15 text-amber-700 dark:text-amber-300 text-xs font-semibold cursor-pointer"
                      >
                        Retry Firestore ({quotaCooldownRemainingSeconds}s)
                      </button>
                    )}
                  </div>
                </section>

                <PipelineDiagnosticsPanel
                  deviceId={selectedDeviceId}
                  diagnostics={pipelineDiagnostics}
                  lastRemoteTelemetry={enrichedRemoteTelemetry}
                  lastTelemetrySource={remoteTelemetrySnapshot?.deliverySource ?? null}
                  lastTelemetryIso={remoteTelemetrySnapshot?.updatedAtIso ?? null}
                  health={telemetryHealth}
                  probeReport={probeReport}
                  probeBusy={probeBusy}
                  onRunProbes={onRunProbes}
                />

                <FirestoreReadDiagnosticsPanel
                  onRetryFirestore={onRetryFirestore}
                />

                {probeReport && (
                  <section className="gp-surface rounded-xl border p-4 space-y-2.5">
                    <h3 className="text-sm font-bold">
                      Active Path Probe Report ({fmtTime(probeReport.executedAtIso)})
                    </h3>
                    {probeReport.rtdbDiagnosis && (
                      <div className="gp-inset rounded-lg border p-3 text-xs font-mono space-y-1">
                        <div className="font-bold">{probeReport.rtdbDiagnosis.cause}</div>
                        <div className="gp-muted">{probeReport.rtdbDiagnosis.summary}</div>
                      </div>
                    )}
                    <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                      {probeReport.entries.map((entry, idx) => (
                        <div
                          key={idx}
                          className="gp-inset rounded-lg border px-3 py-2 text-xs font-mono flex items-center justify-between gap-2"
                        >
                          <span className="truncate">{entry.label}</span>
                          <span
                            className={`font-bold shrink-0 ${
                              entry.status === 'ok' ? 'text-emerald-500' : 'text-rose-500'
                            }`}
                          >
                            {entry.status}
                          </span>
                        </div>
                      ))}
                    </div>
                  </section>
                )}
              </div>
            )}

            {/* 8. FIREBASE USAGE */}
            {activeSection === 'usage' && (
              <FirebaseUsageView
                firebaseUserEmail={firebaseUserEmail}
                firebaseProjectId={firebaseProjectId}
                isVerifiedUser={isVerifiedSignedIn}
                localHistoryCount={history.length}
              />
            )}

            {/* 9. ALARM SETTINGS (dedicated full view) */}
            {activeSection === 'alarms' && (
              <div className="space-y-4">
                <BatteryAlarmPanel
                  config={alarmConfig}
                  state={alarmState}
                  currentSocPercent={visibleTelemetry?.socPercent ?? null}
                  currentPackVoltageV={visibleTelemetry?.packVoltageV ?? null}
                  isLiveTelemetry={isDisplayableTelemetry}
                  deviceId={alarmDeviceId}
                  ownerVerified={alarmOwnerVerified}
                  pushReadiness={webPushReadiness}
                  syncMessage={alarmSyncMessage}
                  onUpdateConfig={onUpdateAlarmConfig}
                  onEnableNotifications={onEnableAlarmNotifications}
                  onDisablePush={onDisableAlarmPush}
                  onSendTestNotification={onSendTestAlarm}
                />
                <section className="gp-surface rounded-xl border p-4 space-y-2">
                  <div className="text-sm font-bold flex items-center gap-2">
                    <Volume2 className="w-4 h-4 gp-accent-text" />
                    <span>Native Android Alarm Playback (APK)</span>
                  </div>
                  <p className="text-xs gp-muted leading-relaxed">
                    Low-battery SOC trigger and re-arm hysteresis sync through Firebase RTDB across both this preview and your Android app. On a physical Android device, the Kotlin/Compose app adds native ringtone picking (`RingtoneManager.ACTION_RINGTONE_PICKER`) and foreground `USAGE_ALARM` audio (`SocAlarmAudioService`) for background and lock-screen alerts.
                  </p>
                </section>
              </div>
            )}
          </div>

          {/* Primary Bottom Navigation Bar (5 primary + More -> Drawer) */}
          <nav
            aria-label="Android Primary Navigation"
            className="gp-surface border-t grid grid-cols-6 shrink-0 px-1 py-1"
          >
            {PRIMARY_BOTTOM_TABS.map((id) => {
              const item = SECTION_ITEMS.find((s) => s.id === id)!;
              const Icon = item.icon;
              const isActive = activeSection === id;
              return (
                <button
                  key={id}
                  type="button"
                  onClick={() => navigateTo(id)}
                  className={`flex flex-col items-center justify-center gap-0.5 min-h-[50px] px-0.5 rounded-lg cursor-pointer transition-colors ${
                    isActive ? 'gp-accent-text' : 'gp-muted hover:opacity-85'
                  }`}
                >
                  <span
                    className={`px-2.5 py-0.5 rounded-full flex items-center justify-center ${
                      isActive ? 'gp-accent-soft border' : ''
                    }`}
                  >
                    <Icon className="w-4 h-4" />
                  </span>
                  <span className="text-[10px] font-semibold whitespace-nowrap leading-none">
                    {item.shortLabel}
                  </span>
                </button>
              );
            })}

            <button
              type="button"
              onClick={() => setDrawerOpen(true)}
              className={`relative flex flex-col items-center justify-center gap-0.5 min-h-[50px] px-0.5 rounded-lg cursor-pointer transition-colors ${
                drawerActive || secondaryActive ? 'gp-accent-text' : 'gp-muted hover:opacity-85'
              }`}
            >
              <span
                className={`px-2.5 py-0.5 rounded-full flex items-center justify-center ${
                  secondaryActive ? 'gp-accent-soft border' : ''
                }`}
              >
                <MoreHorizontal className="w-4 h-4" />
              </span>
              <span className="text-[10px] font-semibold whitespace-nowrap leading-none">
                More
              </span>
              {alarmConfig.enabled && alarmState.triggered && (
                <span className="absolute top-1.5 right-3 w-2 h-2 rounded-full bg-rose-500" />
              )}
            </button>
          </nav>

          {/* Slide-Over Android Material Navigation Drawer */}
          {drawerOpen && (
            <div className="fixed inset-0 z-50 flex">
              <div
                className="fixed inset-0 bg-black/60 backdrop-blur-[2px]"
                onClick={() => setDrawerOpen(false)}
              />
              <aside className="relative w-72 max-w-[84vw] h-full gp-sidebar-shell border-r shadow-2xl flex flex-col">
                <div className="p-4 border-b flex items-center justify-between gap-2">
                  <div className="flex items-center gap-2.5 min-w-0">
                    <img
                      src="/branding/gigapowerbms-logo.jpg"
                      alt="GIGAPOWERBMS"
                      referrerPolicy="no-referrer"
                      onError={(e) => {
                        e.currentTarget.src = '/icon.svg';
                      }}
                      className="w-9 h-9 rounded-xl object-cover border shrink-0 bg-[#06090F]"
                      style={{ borderColor: 'var(--gp-accent)' }}
                    />
                    <div className="min-w-0">
                      <div className="font-display text-sm font-extrabold truncate">GIGAPOWERBMS</div>
                      <div className="text-[10px] font-mono gp-accent-text truncate">
                        Remote Android Client
                      </div>
                    </div>
                  </div>
                  <button
                    type="button"
                    aria-label="Close navigation drawer"
                    onClick={() => setDrawerOpen(false)}
                    className="p-1.5 rounded-lg border gp-inset cursor-pointer"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>

                <div className="flex-1 overflow-y-auto px-3 py-4 space-y-5">
                  {navGroups.map((group) => (
                    <div key={group} className="space-y-1">
                      <div className="px-3 pb-1 text-[10px] font-mono font-semibold uppercase tracking-[0.14em] gp-muted">
                        {group}
                      </div>
                      {SECTION_ITEMS.filter((item) => item.group === group).map((item) => {
                        const Icon = item.icon;
                        const isActive = activeSection === item.id;
                        const showAlert =
                          item.id === 'alarms' && alarmConfig.enabled && alarmState.triggered;
                        return (
                          <button
                            key={item.id}
                            type="button"
                            onClick={() => navigateTo(item.id)}
                            className={`w-full flex items-center justify-between gap-2 px-3 py-2.5 rounded-xl text-[13px] font-medium cursor-pointer transition-colors ${
                              isActive
                                ? 'gp-active-nav border font-semibold'
                                : 'gp-muted hover:bg-black/5 dark:hover:bg-white/5 hover:text-[var(--gp-text)] border border-transparent'
                            }`}
                          >
                            <span className="flex items-center gap-3 min-w-0">
                              <Icon className={`w-4 h-4 shrink-0 ${isActive ? 'gp-accent-text' : ''}`} />
                              <span className="truncate">{item.label}</span>
                            </span>
                            {showAlert && (
                              <span className="px-1.5 py-0.5 rounded text-[9px] font-mono font-bold bg-rose-500/20 text-rose-500 border border-rose-500/40">
                                LOW
                              </span>
                            )}
                          </button>
                        );
                      })}
                    </div>
                  ))}
                </div>

                <div className="p-3 border-t space-y-2 text-[11px] font-mono">
                  <div className="gp-inset rounded-lg border p-2.5 space-y-1">
                    <div className="flex justify-between">
                      <span className="gp-muted">Firebase</span>
                      <span className={isVerifiedSignedIn ? 'text-emerald-500 font-semibold' : 'gp-muted'}>
                        {isVerifiedSignedIn ? 'CONNECTED' : signedIn ? 'UNVERIFIED' : 'SIGNED OUT'}
                      </span>
                    </div>
                    <div className="flex justify-between">
                      <span className="gp-muted">Gateway</span>
                      <span className={gatewayOnline ? 'text-emerald-500 font-semibold' : 'text-amber-500 font-semibold'}>
                        {cloudStatus.gatewayState}
                      </span>
                    </div>
                    <div className="flex justify-between">
                      <span className="gp-muted">BMS Link</span>
                      <span>{cloudStatus.bmsBleState}</span>
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={() => {
                      setDrawerOpen(false);
                      onOpenFullWebDashboard();
                    }}
                    className="w-full inline-flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg border gp-accent-soft font-semibold cursor-pointer"
                  >
                    <Monitor className="w-3.5 h-3.5" />
                    <span>Switch to Full Web Dashboard</span>
                  </button>
                </div>
              </aside>
            </div>
          )}
        </div>
      </div>
    </div>
  );
};
