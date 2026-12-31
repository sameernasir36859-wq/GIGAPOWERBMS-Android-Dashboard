import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Activity,
  BarChart3,
  Bell,
  BellRing,
  Bluetooth,
  Grid3X3,
  History,
  LayoutDashboard,
  LogIn,
  LogOut,
  Menu,
  Moon,
  Power,
  Sliders,
  Smartphone,
  Sun,
  Wifi,
  X,
} from 'lucide-react';
import { onAuthStateChanged, onIdTokenChanged, User } from 'firebase/auth';
import { CellMonitorView } from './components/CellMonitorView';
import { ConfigCenterView } from './components/ConfigCenterView';
import { ConnectionsView } from './components/ConnectionsView';
import { ControlsCenterView } from './components/ControlsCenterView';
import { DashboardView } from './components/DashboardView';
import { FirebaseUsageView } from './components/FirebaseUsageView';
import { GatewayDiagnosticsView } from './components/GatewayDiagnosticsView';
import { HistoryAndAndroidView } from './components/HistoryAndAndroidView';
import { OfflineIndicator, PWAInstallButton } from './components/PwaControls';
import { BatteryAlarmPanel } from './components/BatteryAlarmPanel';
import { AppearanceSettingsPanel } from './components/AppearanceSettingsPanel';
import { AndroidDashboardPreview } from './components/AndroidDashboardPreview';
import {
  applyThemeToDocument,
  BMS_THEMES,
  BmsThemeId,
  ChargingLedConfig,
  ClockConfig,
  getThemeDefinition,
  GraphPreferences,
  loadChargingLedConfig,
  loadClockConfig,
  loadGraphPrefs,
  loadSavedThemeId,
  saveChargingLedConfig,
  saveClockConfig,
  saveGraphPrefs,
  saveThemeId,
} from './theme/bmsThemes';
import {
  evaluateLowBatteryAlarmDecision,
  getWebPushReadiness,
  loadLowBatteryConfig,
  loadLowBatteryState,
  LowBatteryAlarmConfig,
  LowBatteryAlarmState,
  rearmLowBatteryAlarmStateRtdb,
  registerWebPushFcmToken,
  removeFcmTokenRtdb,
  saveLowBatteryAlarmConfigRtdb,
  saveLowBatteryConfigLocal,
  saveLowBatteryStateLocal,
  showLowBatteryNotification,
  subscribeForegroundFcmMessages,
  subscribeLowBatteryAlarmConfigRtdb,
  subscribeLowBatteryAlarmStateRtdb,
  tryClaimLowBatteryAlarmTriggerRtdb,
  WebPushReadiness,
} from './services/lowBatteryAlarmService';
import {
  applyDecodedSettingsToParams,
  applyRemoteConfigurationToParams,
  createUnverifiedHardwareParameters,
  resolveParamRegister,
} from './data/bmsParameters';
import { JK02_CMD, parseValidatedCycleCount } from './protocols/jkBmsProtocol';
import {
  auth,
  FIREBASE_PROJECT_ID,
  FirebaseCloudConnectionState,
  formatAuthErrorMessage,
  formatCloudErrorMessage,
  getRtdbServerTimeOffsetMs,
  refreshAuthVerificationState,
  RTDB_CONFIG_STATUS,
  RTDB_CONFIGURED,
  signInWithGoogle,
  signOutUser,
  subscribeToFirebaseConnectionState,
  subscribeToRtdbServerTimeOffset,
} from './services/firebaseClient';
import {
  executeActiveFirebasePathProbes,
  FirebasePathProbeReport,
} from './services/firebasePathProbe';
import {
  checkAndReconcileDeviceOwnership,
  clearSessionFirebaseCaches,
  DEFAULT_PRIMARY_GATEWAY_ID,
  DeviceOwnershipCheckResult,
  DiscoveredGatewayDevice,
  dispatchRemoteBmsCommandAndAwait,
  enrichTelemetryWithMeta,
  ensureDeviceRegistered,
  ensureUserProfile,
  evaluateGatewayConnectionState,
  fetchPaginatedTelemetryHistory,
  isPlaceholderGatewayId,
  isRecoverableCloudError,
  listUserGatewayDevices,
  pickDefaultGatewayDeviceId,
  PipelinePathDiagnostic,
  pushTelemetrySnapshot,
  recordCloudAuditLog,
  recordCloudCommandAndAudit,
  RemoteConfigurationSnapshot,
  RemoteDeviceMeta,
  RemoteGatewayStatusSnapshot,
  RemoteTelemetrySnapshot,
  resolveClientCommandOutcome,
  resolveCloudDeviceId,
  resolveWebGatewaySessionActive,
  sanitizeInitialGatewayDeviceId,
  shouldAttachFirestoreOnlyFallback,
  shouldAttachRemoteDeviceSubscriptions,
  shouldRetryListenerError,
  shouldTriggerOwnershipRecheckOnTokenChange,
  subscribeToRemoteConfiguration,
  subscribeToRemoteLatestTelemetry,
  subscribeToRtdbDeviceCommands,
  summarizeCloudDashboardStatus,
  syncConfigurationToCloud,
  syncGatewayStatus,
  WebGatewayConnectionMode,
} from './services/firebaseSyncService';
import {
  FirestoreEfficiencySnapshot,
  getFirestoreEfficiencySnapshot,
  recordAuthEvent,
  resetFirestoreQuotaCooldown,
  subscribeFirestoreEfficiencySnapshot,
} from './services/firestoreQuotaGuard';
import { getOptimizationConfig, shouldThrottleRtdbPublish } from './services/firebaseOptimization';
import { validateParameterWrite } from './services/safetyEngine';
import {
  BleReconnectStatus,
  evaluateTelemetryHealth,
  MAX_BLE_RECONNECT_ATTEMPTS,
  WebBleJkClient,
} from './services/webBleService';
import {
  AuditLogEntry,
  BleConnectionState,
  BleDiagnosticLog,
  BleGattServiceInfo,
  BmsConfigParam,
  BmsDeviceInfo,
  BmsTelemetry,
  CommandExecutionRecord,
  ConfigBackup,
  DashboardWidgetConfig,
  HistoryPoint,
  JkProtocolPreference,
  JkSettingsDecoded,
  LatencyMetrics,
  UserPreferences,
} from './types/bms';

type ActiveTab = 'dashboard' | 'connections' | 'cells' | 'config' | 'controls' | 'gateway' | 'usage' | 'history';

const DEFAULT_WIDGETS: DashboardWidgetConfig[] = [
  { id: 'soc_gauge', title: 'Pack State of Charge & Power', visible: true, size: 'wide', order: 0 },
  { id: 'pack_electrical', title: 'Cell Spread & Electrical Summary', visible: true, size: 'compact', order: 1 },
  { id: 'thermal_monitor', title: 'Thermal Probes & MOSFET Stage', visible: true, size: 'compact', order: 2 },
  { id: 'mosfet_status', title: 'MOSFET Switches & Sync State', visible: true, size: 'compact', order: 3 },
  { id: 'latency_engine', title: 'Real-Time Telemetry & Latency Pipeline', visible: true, size: 'compact', order: 4 },
  { id: 'live_waveform', title: 'Live Pack Waveform Telemetry', visible: true, size: 'wide', order: 5 },
  { id: 'cell_summary', title: 'Cell Matrix Snapshot', visible: true, size: 'compact', order: 6 },
  { id: 'alarms_health', title: 'Protection Channels & Health', visible: true, size: 'compact', order: 7 },
];

const DEFAULT_PREFS: UserPreferences = {
  theme: 'dark',
  accentColor: 'cyan',
  tempUnit: 'C',
  powerUnit: 'W',
  voltagePrecision: 3,
};

function loadJsonStorage<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key);
    return raw ? (JSON.parse(raw) as T) : fallback;
  } catch {
    return fallback;
  }
}

export default function App() {
  const [viewMode, setViewMode] = useState<'android' | 'web'>('android');
  const [activeTab, setActiveTab] = useState<ActiveTab>('dashboard');
  const [preferences, setPreferences] = useState<UserPreferences>(() =>
    loadJsonStorage('sw_bms_prefs', DEFAULT_PREFS)
  );
  const [widgets, setWidgets] = useState<DashboardWidgetConfig[]>(() =>
    loadJsonStorage('sw_bms_widgets', DEFAULT_WIDGETS)
  );
  const [themeId, setThemeId] = useState<BmsThemeId>(() => loadSavedThemeId());
  const [clockConfig, setClockConfig] = useState<ClockConfig>(() => loadClockConfig());
  const [chargingLedConfig, setChargingLedConfig] = useState<ChargingLedConfig>(() =>
    loadChargingLedConfig()
  );
  const [graphPrefs, setGraphPrefs] = useState<GraphPreferences>(() => loadGraphPrefs());

  // Physical JK BMS hardware telemetry state (Web BLE)
  const [bleState, setBleState] = useState<BleConnectionState>('disconnected');
  const [reconnectStatus, setReconnectStatus] = useState<BleReconnectStatus>({
    attempt: 0,
    maxAttempts: MAX_BLE_RECONNECT_ATTEMPTS,
    nextRetryMs: null,
    isRetrying: false,
  });
  const [bleServices, setBleServices] = useState<BleGattServiceInfo[]>([]);
  const [bleLogs, setBleLogs] = useState<BleDiagnosticLog[]>([]);
  const [hwTelemetry, setHwTelemetry] = useState<BmsTelemetry | null>(null);
  const [hwLastPacketWallMs, setHwLastPacketWallMs] = useState<number | null>(null);
  const [hwDeviceInfo, setHwDeviceInfo] = useState<BmsDeviceInfo | null>(null);
  const [bleCommsFailure, setBleCommsFailure] = useState<boolean>(false);
  const [lastKnownCycleMap, setLastKnownCycleMap] = useState<Record<string, number>>(() =>
    loadJsonStorage<Record<string, number>>('gp_bms_last_cycle_count_v1', {})
  );
  const hwDeviceInfoRef = useRef<BmsDeviceInfo | null>(null);
  const [protocolPreference, setProtocolPreference] = useState<JkProtocolPreference>('auto');
  const [hwLatency, setHwLatency] = useState<LatencyMetrics>({
    bleAcquisitionMs: null,
    bleDecodingMs: null,
    cloudUploadMs: null,
    cloudAckMs: null,
    renderLatencyMs: null,
    totalPipelineMs: null,
    samplingHz: 0,
    packetSequence: 0,
    lastUpdatedIso: null,
    lastMonotonicMs: null,
  });

  // Firebase Auth & Real-Time Cloud Sync state
  const [authReady, setAuthReady] = useState(false);
  const [firebaseUser, setFirebaseUser] = useState<User | null>(null);
  const [authRevision, setAuthRevision] = useState(0);
  const [authActionBusy, setAuthActionBusy] = useState(false);
  const prevAuthUidRef = useRef<string | null>(null);
  const isVerifiedUser = useMemo(
    () => Boolean(firebaseUser && firebaseUser.emailVerified),
    [firebaseUser, authRevision]
  );
  const [cloudSyncEnabled, setCloudSyncEnabled] = useState(true);
  const [cloudLatency, setCloudLatency] = useState<{
    uploadMs: number | null;
    ackMs: number | null;
    rtdbUploadMs: number | null;
    firestoreUploadMs: number | null;
  }>({
    uploadMs: null,
    ackMs: null,
    rtdbUploadMs: null,
    firestoreUploadMs: null,
  });
  const [cloudError, setCloudError] = useState<string | null>(null);
  const cloudPushInFlightRef = useRef<boolean>(false);
  const pendingCloudSyncRef = useRef<{
    uid: string;
    deviceInfo: BmsDeviceInfo;
    telemetry: BmsTelemetry;
    samplingHz: number;
    paramsSnapshot: BmsConfigParam[];
    chemistry: 'LFP' | 'NCM' | 'LTO';
  } | null>(null);
  const lastRtdbDispatchWallMsRef = useRef<number>(0);
  const rtdbThrottleTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const registeredDeviceKeyRef = useRef<string | null>(null);
  const lastGatewayStatusKeyRef = useRef<string | null>(null);
  const [clockTickMs, setClockTickMs] = useState<number>(() => Date.now());

  // Low-Battery Alarm (RTDB-synced config/state + FCM Web Push; zero Firestore impact)
  const [batteryAlarmConfig, setBatteryAlarmConfig] = useState<LowBatteryAlarmConfig>(() =>
    loadLowBatteryConfig()
  );
  const [batteryAlarmState, setBatteryAlarmState] = useState<LowBatteryAlarmState>(() =>
    loadLowBatteryState()
  );
  const [batteryAlarmSyncMessage, setBatteryAlarmSyncMessage] = useState<string>('Local storage ready');
  const [webPushReadiness, setWebPushReadiness] = useState<WebPushReadiness>({
    supported: false,
    notificationApi: typeof window !== 'undefined' && 'Notification' in window,
    serviceWorkerApi: typeof navigator !== 'undefined' && 'serviceWorker' in navigator,
    vapidConfigured: false,
    permission: typeof window !== 'undefined' && 'Notification' in window ? Notification.permission : 'unsupported',
    fcmToken: null,
    statusMessage: 'Checking Web Push support...',
  });
  const alarmTxInFlightRef = useRef<boolean>(false);

  // Remote Android Kotlin Firebase Gateway state
  const [remoteDeviceIdInput, setRemoteDeviceIdInput] = useState<string>(() => {
    try {
      return sanitizeInitialGatewayDeviceId(localStorage.getItem('sw_remote_device_id'));
    } catch {
      return DEFAULT_PRIMARY_GATEWAY_ID;
    }
  });
  const [gatewayConnectionMode, setGatewayConnectionMode] = useState<WebGatewayConnectionMode>(() => {
    try {
      return localStorage.getItem('sw_gateway_connection_mode') === 'manual'
        ? 'manual'
        : 'automatic';
    } catch {
      return 'automatic';
    }
  });
  const [manualCloudConnected, setManualCloudConnected] = useState<boolean>(false);
  const [ownershipCheck, setOwnershipCheck] = useState<DeviceOwnershipCheckResult | null>(null);
  const [ownershipCheckBusy, setOwnershipCheckBusy] = useState<boolean>(false);
  const [ownershipRevision, setOwnershipRevision] = useState<number>(0);
  const [listenerRetryNeeded, setListenerRetryNeeded] = useState<boolean>(false);
  const [rtdbServerOffsetMs, setRtdbServerOffsetMs] = useState<number>(() =>
    getRtdbServerTimeOffsetMs()
  );
  const [remoteTelemetrySnapshot, setRemoteTelemetrySnapshot] =
    useState<RemoteTelemetrySnapshot | null>(null);
  const [remoteLastPacketWallMs, setRemoteLastPacketWallMs] = useState<number | null>(null);
  const [remoteLatency, setRemoteLatency] = useState<{
    packetSeq: number;
    samplingHz: number;
    renderMs: number | null;
    lastMonoMs: number | null;
  }>({ packetSeq: 0, samplingHz: 0, renderMs: null, lastMonoMs: null });
  const remoteLastMonoRef = useRef<number | null>(null);
  const [remoteDeviceMeta, setRemoteDeviceMeta] = useState<RemoteDeviceMeta | null>(null);
  const [remoteGatewayStatus, setRemoteGatewayStatus] =
    useState<RemoteGatewayStatusSnapshot | null>(null);
  const [remoteConfigSnapshot, setRemoteConfigSnapshot] =
    useState<RemoteConfigurationSnapshot | null>(null);
  const [pipelineDiagnostics, setPipelineDiagnostics] = useState<
    Record<string, PipelinePathDiagnostic>
  >({});
  const updatePipelineDiagnostic = useCallback((diag: PipelinePathDiagnostic) => {
    setPipelineDiagnostics((prev) => ({ ...prev, [diag.key]: diag }));
  }, []);
  const [probeReport, setProbeReport] = useState<FirebasePathProbeReport | null>(null);
  const [probeBusy, setProbeBusy] = useState<boolean>(false);
  const runActivePathProbes = useCallback(async (targetId?: string) => {
    const devId = (targetId ?? remoteDeviceIdInput).trim() || DEFAULT_PRIMARY_GATEWAY_ID;
    setProbeBusy(true);
    try {
      const report = await executeActiveFirebasePathProbes(devId, {
        runWriteProbe: true,
        includeFirestore: true,
      });
      setProbeReport(report);
    } finally {
      setProbeBusy(false);
    }
  }, [remoteDeviceIdInput]);
  const [efficiencySnapshot, setEfficiencySnapshot] = useState<FirestoreEfficiencySnapshot>(() =>
    getFirestoreEfficiencySnapshot()
  );
  const [historyLoading, setHistoryLoading] = useState<boolean>(false);
  const [historyHasMore, setHistoryHasMore] = useState<boolean>(false);
  const [historyNotice, setHistoryNotice] = useState<string | null>(null);
  const historyLoadedKeysRef = useRef<Set<string>>(new Set());
  const [discoveredGatewayDevices, setDiscoveredGatewayDevices] = useState<
    DiscoveredGatewayDevice[]
  >([]);
  const [firebaseCloudState, setFirebaseCloudState] = useState<FirebaseCloudConnectionState>(() => ({
    connected: typeof navigator !== 'undefined' ? navigator.onLine : true,
    rtdbConnected: false,
    firestoreReachable: typeof navigator !== 'undefined' ? navigator.onLine : true,
    browserOnline: typeof navigator !== 'undefined' ? navigator.onLine : true,
    label: typeof navigator === 'undefined' || navigator.onLine ? 'CONNECTED' : 'DISCONNECTED',
    lastCheckedIso: null,
  }));
  const prevCloudConnectedRef = useRef<boolean>(firebaseCloudState.connected);
  const lastRemoteHistoryIsoRef = useRef<string | null>(null);

  // Real hardware history, config parameters, commands, backups, audit
  const [hwHistory, setHwHistory] = useState<HistoryPoint[]>([]);
  const [hwParams, setHwParams] = useState<BmsConfigParam[]>(() =>
    createUnverifiedHardwareParameters()
  );
  const [backups, setBackups] = useState<ConfigBackup[]>(() =>
    loadJsonStorage('sw_bms_backups', [])
  );
  const [commandHistory, setCommandHistory] = useState<CommandExecutionRecord[]>(() =>
    loadJsonStorage('sw_bms_commands', [])
  );
  const [auditLogs, setAuditLogs] = useState<AuditLogEntry[]>(() =>
    loadJsonStorage('sw_bms_audits', [])
  );

  // Live Firebase connectivity, server clock-offset & Firestore efficiency monitors
  useEffect(() => {
    const unsubConn = subscribeToFirebaseConnectionState((state) => {
      setFirebaseCloudState(state);
    });
    const unsubOffset = subscribeToRtdbServerTimeOffset((offset) => {
      setRtdbServerOffsetMs(offset);
    });
    const unsubEff = subscribeFirestoreEfficiencySnapshot(setEfficiencySnapshot);
    return () => {
      unsubConn();
      unsubOffset();
      unsubEff();
    };
  }, []);

  const ownershipRecoveryStateRef = useRef<{
    retryNeeded: boolean;
    checkOk: boolean;
    checkInFlight: boolean;
    status: DeviceOwnershipCheckResult['status'] | null;
    lastAuthKey: string | null;
  }>({
    retryNeeded: false,
    checkOk: false,
    checkInFlight: false,
    status: null,
    lastAuthKey: null,
  });

  // Firebase Auth & ID Token Gate
  useEffect(() => {
    const unsubscribeAuth = onAuthStateChanged(auth, (user) => {
      const prevUid = prevAuthUidRef.current;
      const nextUid = user?.uid ?? null;
      if (prevUid !== nextUid) {
        clearSessionFirebaseCaches(prevUid ?? undefined);
        prevAuthUidRef.current = nextUid;
        registeredDeviceKeyRef.current = null;
        lastGatewayStatusKeyRef.current = null;
        lastRemoteHistoryIsoRef.current = null;
        pendingCloudSyncRef.current = null;
        if (rtdbThrottleTimerRef.current !== null) {
          clearTimeout(rtdbThrottleTimerRef.current);
          rtdbThrottleTimerRef.current = null;
        }
        lastRtdbDispatchWallMsRef.current = 0;
        historyLoadedKeysRef.current.clear();
        setHistoryHasMore(false);
        setHistoryNotice(null);
        setCloudError(null);
        setOwnershipCheck(null);
        setManualCloudConnected(false);
        setRemoteTelemetrySnapshot(null);
        setRemoteLastPacketWallMs(null);
        setRemoteDeviceMeta(null);
        setRemoteGatewayStatus(null);
        setRemoteConfigSnapshot(null);
        setPipelineDiagnostics({});
        setProbeReport(null);
        setDiscoveredGatewayDevices([]);
      }

      setFirebaseUser(user);
      setAuthRevision((prev) => prev + 1);
      setAuthReady(true);
      recordAuthEvent(false);

      if (user) {
        if (user.emailVerified) {
          void ensureUserProfile(user).catch((err) => {
            recordAuthEvent(true);
            setCloudError(formatCloudErrorMessage(err));
          });
        } else {
          setCloudError(
            'Google account email is not verified. Verify your email address and click Refresh Verification to enable Firebase sync.'
          );
        }
      }
    });

    const unsubscribeToken = onIdTokenChanged(auth, (user) => {
      if (!user) {
        ownershipRecoveryStateRef.current.lastAuthKey = null;
        return;
      }
      const nextAuthKey = `${user.uid}:${user.emailVerified}`;
      const prevAuthKey = ownershipRecoveryStateRef.current.lastAuthKey;
      const shouldRecheck = shouldTriggerOwnershipRecheckOnTokenChange({
        uid: user.uid,
        emailVerified: user.emailVerified,
        previousAuthKey: prevAuthKey,
        checkInFlight: ownershipRecoveryStateRef.current.checkInFlight,
        checkOk: ownershipRecoveryStateRef.current.checkOk,
        retryNeeded: ownershipRecoveryStateRef.current.retryNeeded,
        status: ownershipRecoveryStateRef.current.status,
      });
      ownershipRecoveryStateRef.current.lastAuthKey = nextAuthKey;
      setFirebaseUser(user);
      setAuthRevision((prev) => prev + 1);
      if (shouldRecheck) {
        setOwnershipRevision((r) => r + 1);
      }
    });

    return () => {
      unsubscribeAuth();
      unsubscribeToken();
    };
  }, []);

  const handleGoogleSignIn = useCallback(async () => {
    setAuthActionBusy(true);
    setCloudError(null);
    try {
      await signInWithGoogle();
    } catch (err) {
      setCloudError(formatAuthErrorMessage(err));
    } finally {
      setAuthActionBusy(false);
    }
  }, []);

  const handleSignOut = useCallback(async () => {
    setAuthActionBusy(true);
    try {
      await signOutUser();
      setCloudError(null);
    } catch (err) {
      setCloudError(formatAuthErrorMessage(err));
    } finally {
      setAuthActionBusy(false);
    }
  }, []);

  const handleRefreshEmailVerification = useCallback(async () => {
    if (!firebaseUser) return;
    setAuthActionBusy(true);
    try {
      const refreshed = await refreshAuthVerificationState(firebaseUser);
      setFirebaseUser(refreshed);
      setAuthRevision((prev) => prev + 1);
      if (refreshed?.emailVerified) {
        setCloudError(null);
        await ensureUserProfile(refreshed);
      } else {
        setCloudError(
          'Google account email is still unverified. Complete email verification, then click Refresh Verification.'
        );
      }
    } catch (err) {
      setCloudError(formatAuthErrorMessage(err));
    } finally {
      setAuthActionBusy(false);
    }
  }, [firebaseUser]);

  // Clean up any legacy demo storage key on mount
  useEffect(() => {
    try {
      localStorage.removeItem('sw_bms_source_mode');
    } catch {
      // Ignore storage access errors
    }
  }, []);

  // Persist user preferences, widgets, backups, commands, audit logs
  useEffect(() => {
    localStorage.setItem('sw_bms_prefs', JSON.stringify(preferences));
  }, [preferences]);

  // Persist UI theme, clock, and graph settings in separate dedicated keys
  useEffect(() => {
    applyThemeToDocument(themeId);
    saveThemeId(themeId);
  }, [themeId]);

  useEffect(() => {
    saveClockConfig(clockConfig);
  }, [clockConfig]);

  useEffect(() => {
    saveChargingLedConfig(chargingLedConfig);
  }, [chargingLedConfig]);

  useEffect(() => {
    saveGraphPrefs(graphPrefs);
  }, [graphPrefs]);

  useEffect(() => {
    localStorage.setItem('sw_bms_widgets', JSON.stringify(widgets));
  }, [widgets]);

  useEffect(() => {
    localStorage.setItem('sw_bms_backups', JSON.stringify(backups));
  }, [backups]);

  useEffect(() => {
    localStorage.setItem('sw_bms_commands', JSON.stringify(commandHistory.slice(0, 50)));
  }, [commandHistory]);

  useEffect(() => {
    localStorage.setItem('sw_bms_audits', JSON.stringify(auditLogs.slice(0, 100)));
  }, [auditLogs]);

  // Real Web Bluetooth client instance (used in Gateway & Diagnostics)
  const bleClientRef = useRef<WebBleJkClient | null>(null);
  if (!bleClientRef.current) {
    bleClientRef.current = new WebBleJkClient({
      onStateChange: (s) => {
        setBleState(s);
        if (s === 'error') {
          setBleCommsFailure(true);
        } else if (s === 'connecting' || s === 'disconnected') {
          setBleCommsFailure(false);
        }
        if (s === 'disconnected' || s === 'error') {
          setHwTelemetry(null);
          setHwLastPacketWallMs(null);
        }
      },
      onReconnectStatus: (status) => setReconnectStatus(status),
      onServicesDiscovered: (svcs) => setBleServices(svcs),
      onDeviceInfo: (info) => {
        setHwDeviceInfo((prev) => {
          const merged: BmsDeviceInfo = {
            deviceId: info.deviceId || prev?.deviceId || 'JK-BLE',
            deviceName: info.deviceName || prev?.deviceName || 'JK-BMS',
            macAddress: prev?.macAddress ?? null,
            rssiDbm: prev?.rssiDbm ?? null,
            vendorId: info.vendorId || prev?.vendorId || 'JIKONG',
            hardwareVersion: info.hardwareVersion || prev?.hardwareVersion || 'Unknown',
            softwareVersion: info.softwareVersion || prev?.softwareVersion || 'Unknown',
            uptimeFormatted: info.uptimeFormatted || prev?.uptimeFormatted || '--',
            uptimeSeconds: info.uptimeSeconds ?? prev?.uptimeSeconds ?? 0,
            uart1Protocol: info.uart1Protocol || prev?.uart1Protocol || 'Unverified until 0x03 Info Read',
            uart1ProtocolIndex: info.uart1ProtocolIndex ?? prev?.uart1ProtocolIndex,
            canProtocol: info.canProtocol ?? prev?.canProtocol,
            manufacturingDate: info.manufacturingDate ?? prev?.manufacturingDate,
            powerOnCount: info.powerOnCount ?? prev?.powerOnCount,
            supportedCommandsMaskHex: info.supportedCommandsMaskHex ?? prev?.supportedCommandsMaskHex,
            protocolVariant: info.protocolVariant || prev?.protocolVariant || 'JK02_32S',
            serialNumber: info.serialNumber || prev?.serialNumber || '--',
          };
          hwDeviceInfoRef.current = merged;
          if (info.uart1Protocol || info.serialNumber || info.canProtocol) {
            setHwParams((cur) =>
              cur.map((p) => {
                if (p.id === 'uart1_protocol' && info.uart1Protocol) {
                  return {
                    ...p,
                    currentValue: info.uart1Protocol,
                    proposedValue: info.uart1Protocol,
                    access: 'writable',
                  };
                }
                if (p.id === 'can_bus_protocol' && info.canProtocol) {
                  return {
                    ...p,
                    currentValue: info.canProtocol,
                    proposedValue: info.canProtocol,
                    access: 'writable',
                  };
                }
                if (p.id === 'battery_id' && info.serialNumber) {
                  return {
                    ...p,
                    currentValue: info.serialNumber,
                    proposedValue: info.serialNumber,
                    access: 'read_only',
                  };
                }
                return p;
              })
            );
          }
          return merged;
        });
      },
      onSettings: (settings: JkSettingsDecoded) => {
        setHwParams((prev) => applyDecodedSettingsToParams(prev, settings, hwDeviceInfoRef.current));
      },
      onTelemetry: (t, lat) => {
        const renderStart = performance.now();
        setBleCommsFailure(false);
        setHwTelemetry(t);
        setHwLastPacketWallMs(Date.now());
        const validCycle = parseValidatedCycleCount(t.cycleCount);
        if (validCycle !== null) {
          const cycleKey = (t.deviceId || hwDeviceInfoRef.current?.deviceId || 'JK-BLE').trim();
          if (cycleKey) {
            setLastKnownCycleMap((prev) => {
              if (prev[cycleKey] === validCycle) return prev;
              const next = { ...prev, [cycleKey]: validCycle };
              try {
                localStorage.setItem('gp_bms_last_cycle_count_v1', JSON.stringify(next));
              } catch {
                // Ignore storage errors
              }
              return next;
            });
          }
        }
        if (t.batteryTypeCode !== null && t.batteryTypeCode !== undefined) {
          const chem = t.batteryTypeCode === 1 ? 'NCM' : t.batteryTypeCode === 2 ? 'LTO' : 'LFP';
          setHwParams((prev) =>
            prev.map((p) =>
              p.id === 'battery_chemistry' && p.currentValue !== chem
                ? { ...p, currentValue: chem, proposedValue: chem, lastVerifiedIso: t.timestampIso }
                : p
            )
          );
        }
        requestAnimationFrame(() => {
          const renderMs = Math.round((performance.now() - renderStart) * 100) / 100;
          setHwLatency({
            ...lat,
            renderLatencyMs: renderMs,
            totalPipelineMs:
              lat.bleAcquisitionMs !== null
                ? Math.round((lat.bleAcquisitionMs + (lat.bleDecodingMs ?? 0) + renderMs) * 10) / 10
                : renderMs,
          });
        });

        setHwHistory((prev) => {
          const nextPt: HistoryPoint = {
            timestampMs: Date.now(),
            timestampIso: t.timestampIso,
            packVoltageV: t.packVoltageV,
            packCurrentA: t.packCurrentA,
            packPowerW: t.packPowerW,
            socPercent: t.socPercent,
            remainingCapacityAh: t.remainingCapacityAh,
            cellMinV: t.cellMinV,
            cellMaxV: t.cellMaxV,
            cellDiffMv: t.cellDiffMv,
            batteryTempC: t.batteryTemp1C,
            mosfetTempC: t.mosfetTempC,
            balancingActive: t.isBalancingActive,
            alarmCount: Object.values(t.alarms).filter((v) => v === true).length,
            cellVoltagesV: t.cells.map((c) => c.voltageV),
          };
          return [...prev.slice(-1999), nextPt];
        });
      },
      onLog: (log) => {
        if (
          log.level === 'error' &&
          (log.stage === 'checksum' || log.stage === 'decode' || log.stage === 'gatt' || log.stage === 'framing')
        ) {
          setBleCommsFailure(true);
        }
        setBleLogs((prev) => [log, ...prev.slice(0, 199)]);
      },
    });
  }

  // Non-intrusive auto-reconnect on mount for previously permitted WebBLE device
  useEffect(() => {
    if (WebBleJkClient.isSupported()) {
      void bleClientRef.current?.tryAutoReconnect();
    }
  }, []);

  useEffect(() => {
    try {
      localStorage.setItem('sw_remote_device_id', remoteDeviceIdInput);
    } catch {
      // Ignore storage errors
    }
  }, [remoteDeviceIdInput]);

  useEffect(() => {
    try {
      localStorage.setItem('sw_gateway_connection_mode', gatewayConnectionMode);
    } catch {
      // Ignore storage errors
    }
  }, [gatewayConnectionMode]);

  const webSessionActive = useMemo(
    () =>
      resolveWebGatewaySessionActive({
        mode: gatewayConnectionMode,
        authReady,
        verifiedSignedIn: isVerifiedUser,
        deviceId: remoteDeviceIdInput,
        manualConnected: manualCloudConnected,
      }),
    [gatewayConnectionMode, authReady, isVerifiedUser, remoteDeviceIdInput, manualCloudConnected]
  );

  // Verify Firestore & RTDB ownership (and safely initialize missing RTDB ownerUid when Firestore confirms owner)
  // BEFORE attaching telemetry/gateway listeners, then start real-time listeners when verified.
  useEffect(() => {
    const trimmed = remoteDeviceIdInput.trim();
    const uid = firebaseUser?.uid;
    if (!webSessionActive || !uid || !trimmed) {
      setRemoteTelemetrySnapshot(null);
      setRemoteLastPacketWallMs(null);
      setRemoteLatency({ packetSeq: 0, samplingHz: 0, renderMs: null, lastMonoMs: null });
      remoteLastMonoRef.current = null;
      setRemoteDeviceMeta(null);
      setRemoteGatewayStatus(null);
      setRemoteConfigSnapshot(null);
      setPipelineDiagnostics({});
      setListenerRetryNeeded(false);
      if (!trimmed || !uid || !isVerifiedUser) {
        setOwnershipCheck(null);
      }
      return;
    }

    let cancelled = false;
    let unsubTelemetry: (() => void) | null = null;
    setRemoteTelemetrySnapshot(null);
    setRemoteLastPacketWallMs(null);
    setRemoteDeviceMeta(null);
    setRemoteGatewayStatus(null);
    setRemoteConfigSnapshot(null);
    setPipelineDiagnostics({});
    ownershipRecoveryStateRef.current.checkInFlight = true;
    setOwnershipCheckBusy(true);

    void checkAndReconcileDeviceOwnership(uid, trimmed, { allowMissingRtdbBackfill: false })
      .then((res) => {
        if (cancelled) return;
        ownershipRecoveryStateRef.current.checkInFlight = false;
        ownershipRecoveryStateRef.current.checkOk = res.ok;
        ownershipRecoveryStateRef.current.status = res.status;
        setOwnershipCheck(res);
        setOwnershipCheckBusy(false);

        const allowFsFallback = !res.ok && shouldAttachFirestoreOnlyFallback(res, trimmed);
        if (!res.ok && !allowFsFallback) {
          setCloudError(res.message);
          setListenerRetryNeeded(res.status === 'not_registered_firestore');
          return;
        }
        setListenerRetryNeeded(false);
        if (res.ok) {
          setCloudError((prev) => (isRecoverableCloudError(prev) ? null : prev));
        } else {
          setCloudError(res.message);
        }

        unsubTelemetry = subscribeToRemoteLatestTelemetry(
          res.deviceId,
          (snap) => {
            const renderStart = performance.now();
            const prevMono = remoteLastMonoRef.current;
            const measuredHz =
              prevMono !== null
                ? Math.round((1000 / Math.max(50, renderStart - prevMono)) * 10) / 10
                : 0;
            remoteLastMonoRef.current = renderStart;

            setCloudError((prev) => {
              if (!isRecoverableCloudError(prev)) return prev;
              const isRtdbPermMsg =
                prev !== null &&
                prev.toLowerCase().includes('rtdb') &&
                prev.toLowerCase().includes('permission_denied');
              if (isRtdbPermMsg && snap.deliverySource !== 'rtdb_onValue') {
                return prev;
              }
              return null;
            });
            setListenerRetryNeeded(false);
            setRemoteTelemetrySnapshot(snap);
            // Store server-epoch ms directly and compensate live via rtdbServerOffsetMs
            setRemoteLastPacketWallMs(snap.updatedAtMs);
            const validRemoteCycle = parseValidatedCycleCount(snap.telemetry.cycleCount);
            if (validRemoteCycle !== null) {
              const cycleKey = (snap.telemetry.deviceId || res.deviceId || '').trim();
              if (cycleKey) {
                setLastKnownCycleMap((prev) => {
                  if (prev[cycleKey] === validRemoteCycle) return prev;
                  const next = { ...prev, [cycleKey]: validRemoteCycle };
                  try {
                    localStorage.setItem('gp_bms_last_cycle_count_v1', JSON.stringify(next));
                  } catch {
                    // Ignore storage errors
                  }
                  return next;
                });
              }
            }

            requestAnimationFrame(() => {
              const renderMs = Math.round((performance.now() - renderStart) * 100) / 100;
              setRemoteLatency((prev) => ({
                packetSeq: prev.packetSeq + 1,
                samplingHz: measuredHz,
                renderMs,
                lastMonoMs: renderStart,
              }));
            });

            if (lastRemoteHistoryIsoRef.current !== snap.updatedAtIso) {
              lastRemoteHistoryIsoRef.current = snap.updatedAtIso;
              const t = snap.telemetry;
              const clientEquivWallMs = snap.updatedAtMs - getRtdbServerTimeOffsetMs();
              setHwHistory((prev) => [
                ...prev.slice(-1999),
                {
                  timestampMs: clientEquivWallMs,
                  timestampIso: snap.updatedAtIso,
                  packVoltageV: t.packVoltageV,
                  packCurrentA: t.packCurrentA,
                  packPowerW: t.packPowerW,
                  socPercent: t.socPercent,
                  remainingCapacityAh: t.remainingCapacityAh,
                  cellMinV: t.cellMinV,
                  cellMaxV: t.cellMaxV,
                  cellDiffMv: t.cellDiffMv,
                  batteryTempC: t.batteryTemp1C,
                  mosfetTempC: t.mosfetTempC,
                  balancingActive: t.isBalancingActive,
                  alarmCount: Object.values(t.alarms).filter((v) => v === true).length,
                  cellVoltagesV: t.cells.map((c) => c.voltageV),
                },
              ]);
            }
          },
          (meta) => setRemoteDeviceMeta(meta),
          (status) => {
            if (!allowFsFallback) {
              setCloudError((prev) => (isRecoverableCloudError(prev) ? null : prev));
            }
            setRemoteGatewayStatus(status);
          },
          (err) => {
            setCloudError(formatCloudErrorMessage(err));
            if (shouldRetryListenerError(err)) {
              setListenerRetryNeeded(true);
            }
          },
          updatePipelineDiagnostic,
          { disableRtdb: allowFsFallback }
        );
      })
      .catch((err) => {
        if (cancelled) return;
        ownershipRecoveryStateRef.current.checkInFlight = false;
        setOwnershipCheckBusy(false);
        if (shouldRetryListenerError(err)) {
          setListenerRetryNeeded(true);
        }
        setCloudError(formatCloudErrorMessage(err));
      });

    return () => {
      cancelled = true;
      ownershipRecoveryStateRef.current.checkInFlight = false;
      unsubTelemetry?.();
    };
  }, [webSessionActive, firebaseUser?.uid, isVerifiedUser, remoteDeviceIdInput, ownershipRevision]);

  // Path probes run manually on user click in Dashboard/Connections to keep startup Firestore reads near zero.

  useEffect(() => {
    ownershipRecoveryStateRef.current = {
      ...ownershipRecoveryStateRef.current,
      retryNeeded: listenerRetryNeeded,
      checkOk: Boolean(ownershipCheck?.ok),
      status: ownershipCheck?.status ?? null,
    };
  }, [listenerRetryNeeded, ownershipCheck?.ok, ownershipCheck?.status]);

  // Automatically restore Firebase listeners & ownership checks after temporary Internet interruptions
  useEffect(() => {
    const wasConnected = prevCloudConnectedRef.current;
    prevCloudConnectedRef.current = firebaseCloudState.connected;

    if (!webSessionActive || !firebaseCloudState.connected) {
      return;
    }

    if (!wasConnected && (listenerRetryNeeded || (ownershipCheck && !ownershipCheck.ok))) {
      setOwnershipRevision((r) => r + 1);
      return;
    }

    if (listenerRetryNeeded && !ownershipCheckBusy) {
      const retryTimer = window.setTimeout(() => {
        setOwnershipRevision((r) => r + 1);
      }, 6000);
      return () => window.clearTimeout(retryTimer);
    }
  }, [
    firebaseCloudState.connected,
    webSessionActive,
    listenerRetryNeeded,
    ownershipCheck,
    ownershipCheckBusy,
  ]);

  const subscriptionsReadyForTarget = useMemo(
    () => shouldAttachRemoteDeviceSubscriptions(ownershipCheck, remoteDeviceIdInput),
    [ownershipCheck, remoteDeviceIdInput]
  );

  const firestoreFallbackActive = useMemo(
    () => shouldAttachFirestoreOnlyFallback(ownershipCheck, remoteDeviceIdInput),
    [ownershipCheck, remoteDeviceIdInput]
  );

  const readSubscriptionsReadyForTarget = subscriptionsReadyForTarget || firestoreFallbackActive;

  // Subscribe to remote Android Gateway configuration snapshot (devices/{deviceId}/configuration/active)
  useEffect(() => {
    const trimmed = remoteDeviceIdInput.trim();
    if (!webSessionActive || !trimmed || !readSubscriptionsReadyForTarget) {
      setRemoteConfigSnapshot(null);
      if (bleState !== 'connected_verified') {
        setHwParams(createUnverifiedHardwareParameters());
      }
      return;
    }
    const unsub = subscribeToRemoteConfiguration(
      trimmed,
      (cfg) => {
        setRemoteConfigSnapshot(cfg);
      },
      (err) => setCloudError(formatCloudErrorMessage(err)),
      updatePipelineDiagnostic,
      { disableRtdb: firestoreFallbackActive }
    );
    return unsub;
  }, [
    webSessionActive,
    remoteDeviceIdInput,
    bleState,
    readSubscriptionsReadyForTarget,
    firestoreFallbackActive,
    updatePipelineDiagnostic,
  ]);

  useEffect(() => {
    if (bleState === 'connected_verified' || !remoteConfigSnapshot) return;
    const variant =
      remoteDeviceMeta?.protocolVariant ??
      (hwDeviceInfo?.protocolVariant === 'JK02_24S' ? 'JK02_24S' : 'JK02_32S');
    setHwParams((prev) => applyRemoteConfigurationToParams(prev, remoteConfigSnapshot, variant));
  }, [bleState, remoteConfigSnapshot, remoteDeviceMeta?.protocolVariant, hwDeviceInfo?.protocolVariant]);

  // Seed core parameters from verified Firestore device metadata if full configuration/active doc has not arrived yet
  useEffect(() => {
    if (!remoteDeviceMeta || remoteConfigSnapshot || bleState === 'connected_verified') return;
    setHwParams((prev) =>
      prev.map((p) => {
        if (p.id === 'battery_chemistry' && p.currentValue === null && remoteDeviceMeta.chemistry) {
          return { ...p, currentValue: remoteDeviceMeta.chemistry, proposedValue: remoteDeviceMeta.chemistry };
        }
        if (p.id === 'cell_count' && p.currentValue === null && remoteDeviceMeta.cellCount) {
          return { ...p, currentValue: remoteDeviceMeta.cellCount, proposedValue: remoteDeviceMeta.cellCount };
        }
        if (p.id === 'battery_capacity' && p.currentValue === null && remoteDeviceMeta.nominalCapacityAh) {
          return { ...p, currentValue: remoteDeviceMeta.nominalCapacityAh, proposedValue: remoteDeviceMeta.nominalCapacityAh };
        }
        return p;
      })
    );
  }, [remoteDeviceMeta, remoteConfigSnapshot, bleState]);

  // One-shot cached gateway discovery on verified sign-in (avoids continuous collection onSnapshot reads)
  useEffect(() => {
    if (!authReady || !isVerifiedUser || !firebaseUser?.uid) {
      setDiscoveredGatewayDevices([]);
      return;
    }
    let cancelled = false;
    void listUserGatewayDevices(firebaseUser.uid)
      .then((devices) => {
        if (cancelled) return;
        setDiscoveredGatewayDevices(devices);
        setRemoteDeviceIdInput((prev) => pickDefaultGatewayDeviceId(prev, devices));
      })
      .catch((err) => {
        if (cancelled) return;
        setCloudError(formatCloudErrorMessage(err));
      });
    return () => {
      cancelled = true;
    };
  }, [authReady, firebaseUser?.uid, isVerifiedUser]);

  // Lazy, paginated historical telemetry loader (only queries Firestore when History tab is opened or user clicks Refresh/Load Older)
  const loadHistoryForDevice = useCallback(
    async (options: { forceRefresh?: boolean; loadOlder?: boolean } = {}) => {
      const trimmed = remoteDeviceIdInput.trim();
      const uid = firebaseUser?.uid;
      if (!webSessionActive || !uid || !trimmed) return;
      const normalizedId = resolveCloudDeviceId(uid, trimmed);
      const histPath = `devices/${normalizedId}/telemetry`;
      setHistoryLoading(true);
      setHistoryNotice(null);
      const pageLimit = getOptimizationConfig().historyLoadLimit || 40;
      updatePipelineDiagnostic({
        key: 'fs_telemetry_history',
        label: 'Firestore Telemetry History',
        store: 'Firestore',
        path: histPath,
        state: 'listening',
        updatedAtIso: null,
        detail: options.loadOlder
          ? `Loading older historical telemetry events (limit ${pageLimit})...`
          : `Loading recent historical telemetry events (limit ${pageLimit})...`,
      });
      try {
        const res = await fetchPaginatedTelemetryHistory(uid, trimmed, {
          pageSize: pageLimit,
          forceRefresh: options.forceRefresh,
          loadOlder: options.loadOlder,
        });
        historyLoadedKeysRef.current.add(`${uid}:${normalizedId}`);
        setHistoryHasMore(res.hasMore);
        setHistoryNotice(res.errorMessage);
        updatePipelineDiagnostic({
          key: 'fs_telemetry_history',
          label: 'Firestore Telemetry History',
          store: 'Firestore',
          path: histPath,
          state: res.quotaLimited ? 'error' : res.points.length > 0 ? 'received' : 'empty',
          updatedAtIso:
            res.points.length > 0 ? res.points[res.points.length - 1].timestampIso : null,
          detail: res.quotaLimited
            ? res.errorMessage ?? 'Firestore quota limited'
            : res.points.length > 0
            ? `Loaded ${res.points.length} historical event(s)${res.fromCache ? ' (cached)' : ''}`
            : 'No historical telemetry documents uploaded yet',
        });
        if (res.points.length > 0) {
          setHwHistory((prev) => {
            const merged = new Map<string, HistoryPoint>();
            for (const pt of res.points) merged.set(pt.timestampIso, pt);
            for (const pt of prev) merged.set(pt.timestampIso, pt);
            return Array.from(merged.values())
              .sort((a, b) => a.timestampMs - b.timestampMs)
              .slice(-2000);
          });
        }
      } catch (err) {
        const msg = formatCloudErrorMessage(err);
        setHistoryNotice(msg);
        updatePipelineDiagnostic({
          key: 'fs_telemetry_history',
          label: 'Firestore Telemetry History',
          store: 'Firestore',
          path: histPath,
          state: 'error',
          updatedAtIso: null,
          detail: msg,
        });
      } finally {
        setHistoryLoading(false);
      }
    },
    [firebaseUser?.uid, remoteDeviceIdInput, updatePipelineDiagnostic, webSessionActive]
  );

  useEffect(() => {
    if (activeTab !== 'history') return;
    const trimmed = remoteDeviceIdInput.trim();
    const uid = firebaseUser?.uid;
    if (!webSessionActive || !uid || !trimmed) return;
    const normalizedId = resolveCloudDeviceId(uid, trimmed);
    const cacheKey = `${uid}:${normalizedId}`;
    if (historyLoadedKeysRef.current.has(cacheKey)) return;
    void loadHistoryForDevice();
  }, [activeTab, firebaseUser?.uid, loadHistoryForDevice, remoteDeviceIdInput, webSessionActive]);

  const usingLocalBle = bleState === 'connected_verified' && hwTelemetry !== null;
  const selectedDiscoveredMeta = useMemo(() => {
    const trimmed = remoteDeviceIdInput.trim();
    if (!trimmed) return null;
    const targetId = resolveCloudDeviceId('', trimmed);
    return discoveredGatewayDevices.find((d) => d.deviceId === targetId) ?? null;
  }, [discoveredGatewayDevices, remoteDeviceIdInput]);

  const enrichedRemoteTelemetry = useMemo(() => {
    if (!remoteTelemetrySnapshot) return null;
    return enrichTelemetryWithMeta(remoteTelemetrySnapshot.telemetry, {
      nominalCapacityAh:
        remoteDeviceMeta?.nominalCapacityAh ??
        remoteConfigSnapshot?.nominalCapacityAh ??
        selectedDiscoveredMeta?.nominalCapacityAh,
      cellCount:
        remoteDeviceMeta?.cellCount ??
        remoteConfigSnapshot?.cellCount ??
        selectedDiscoveredMeta?.cellCount,
    });
  }, [
    remoteTelemetrySnapshot,
    remoteDeviceMeta?.nominalCapacityAh,
    remoteDeviceMeta?.cellCount,
    remoteConfigSnapshot?.nominalCapacityAh,
    remoteConfigSnapshot?.cellCount,
    selectedDiscoveredMeta?.nominalCapacityAh,
    selectedDiscoveredMeta?.cellCount,
  ]);

  const activeTelemetry = usingLocalBle ? hwTelemetry : enrichedRemoteTelemetry;

  // Periodic 1s health clock while a real feed, gateway status, or active remote subscription exists
  useEffect(() => {
    if (!activeTelemetry && !remoteGatewayStatus && !(isVerifiedUser && remoteDeviceIdInput.trim())) {
      return;
    }
    setClockTickMs(Date.now());
    const timer = window.setInterval(() => {
      setClockTickMs(Date.now());
    }, 1000);
    return () => window.clearInterval(timer);
  }, [Boolean(activeTelemetry), Boolean(remoteGatewayStatus), isVerifiedUser, remoteDeviceIdInput]);

  const telemetryTransport: 'local_ble' | 'firebase_gateway' | 'none' = usingLocalBle
    ? 'local_ble'
    : remoteTelemetrySnapshot
    ? 'firebase_gateway'
    : 'none';

  const remoteGatewayUpdatedAtMs = useMemo(() => {
    if (!remoteGatewayStatus) return null;
    if (typeof remoteGatewayStatus.updatedAtMs === 'number' && Number.isFinite(remoteGatewayStatus.updatedAtMs)) {
      return remoteGatewayStatus.updatedAtMs;
    }
    const parsed = Date.parse(remoteGatewayStatus.updatedAtIso);
    return Number.isFinite(parsed) && parsed > 0 ? parsed : null;
  }, [remoteGatewayStatus]);

  const telemetryHealth = useMemo(
    () =>
      evaluateTelemetryHealth({
        sourceMode: usingLocalBle
          ? 'hardware_ble'
          : remoteTelemetrySnapshot?.telemetry.sourceMode,
        transport: usingLocalBle ? 'local_ble' : 'firebase_gateway',
        connectionState: bleState,
        hasTelemetry: activeTelemetry !== null,
        lastPacketWallMs: usingLocalBle ? hwLastPacketWallMs : remoteLastPacketWallMs,
        nowMs: clockTickMs,
        serverTimeOffsetMs: usingLocalBle ? 0 : rtdbServerOffsetMs,
        gatewayOnline: remoteGatewayStatus?.gatewayOnline ?? null,
        gatewayBleState: remoteGatewayStatus?.bleState ?? null,
        gatewayStatusUpdatedAtMs: remoteGatewayUpdatedAtMs,
      }),
    [
      usingLocalBle,
      remoteTelemetrySnapshot?.telemetry.sourceMode,
      bleState,
      activeTelemetry,
      hwLastPacketWallMs,
      remoteLastPacketWallMs,
      clockTickMs,
      rtdbServerOffsetMs,
      remoteGatewayStatus?.gatewayOnline,
      remoteGatewayStatus?.bleState,
      remoteGatewayUpdatedAtMs,
    ]
  );

  const rtdbOffsetMs = rtdbServerOffsetMs;

  const gatewayConnection = useMemo(
    () =>
      evaluateGatewayConnectionState({
        signedIn: isVerifiedUser,
        selectedDeviceId: remoteDeviceIdInput,
        gatewayStatus: remoteGatewayStatus,
        pendingConnect: false,
        nowMs: clockTickMs,
        serverTimeOffsetMs: rtdbOffsetMs,
        lastTelemetryIso: usingLocalBle ? null : remoteTelemetrySnapshot?.updatedAtIso ?? null,
        lastTelemetryUpdatedAtMs: usingLocalBle ? null : remoteTelemetrySnapshot?.updatedAtMs ?? null,
        lastTelemetrySourceMode: usingLocalBle ? null : remoteTelemetrySnapshot?.telemetry.sourceMode ?? null,
        telemetryHealthStatus: usingLocalBle ? null : telemetryHealth.status,
      }),
    [
      isVerifiedUser,
      remoteDeviceIdInput,
      remoteGatewayStatus,
      clockTickMs,
      rtdbOffsetMs,
      usingLocalBle,
      remoteTelemetrySnapshot?.updatedAtIso,
      remoteTelemetrySnapshot?.updatedAtMs,
      remoteTelemetrySnapshot?.telemetry.sourceMode,
      telemetryHealth.status,
    ]
  );

  const cloudStatusSummary = useMemo(
    () =>
      summarizeCloudDashboardStatus({
        signedIn: Boolean(firebaseUser),
        emailVerified: isVerifiedUser,
        firebaseConnected: firebaseCloudState.connected,
        selectedDeviceId: remoteDeviceIdInput,
        gatewayStatus: remoteGatewayStatus,
        telemetryHealth,
        lastTelemetryIso: usingLocalBle
          ? hwTelemetry?.timestampIso ?? null
          : remoteTelemetrySnapshot?.updatedAtIso ?? null,
        lastTelemetryUpdatedAtMs: usingLocalBle ? null : remoteTelemetrySnapshot?.updatedAtMs ?? null,
        lastTelemetrySourceMode: usingLocalBle ? null : remoteTelemetrySnapshot?.telemetry.sourceMode ?? null,
        nowMs: clockTickMs,
        serverTimeOffsetMs: rtdbOffsetMs,
      }),
    [
      firebaseUser,
      isVerifiedUser,
      firebaseCloudState.connected,
      remoteDeviceIdInput,
      remoteGatewayStatus,
      telemetryHealth,
      usingLocalBle,
      hwTelemetry?.timestampIso,
      remoteTelemetrySnapshot?.updatedAtIso,
      remoteTelemetrySnapshot?.updatedAtMs,
      remoteTelemetrySnapshot?.telemetry.sourceMode,
      clockTickMs,
      rtdbOffsetMs,
    ]
  );

  const isGatewayLive =
    gatewayConnection.badge === 'CONNECTED' ||
    (remoteGatewayStatus?.gatewayOnline === true &&
      ((remoteGatewayStatus.bleState || '').trim().toLowerCase() === 'connected' ||
        (remoteGatewayStatus.bleState || '').trim().toLowerCase() === 'connected_verified')) ||
    (telemetryHealth.isLive && Boolean(remoteTelemetrySnapshot));

  const controlTransport: 'local_ble' | 'firebase_gateway' | 'offline' =
    bleState === 'connected_verified'
      ? 'local_ble'
      : webSessionActive && isGatewayLive && Boolean(remoteDeviceIdInput.trim())
      ? 'firebase_gateway'
      : 'offline';

  const activeDeviceInfo: BmsDeviceInfo | null = useMemo(() => {
    if (usingLocalBle && hwDeviceInfo) return hwDeviceInfo;
    if (remoteDeviceMeta) {
      return {
        deviceId: remoteDeviceMeta.deviceId,
        deviceName: remoteDeviceMeta.deviceName || remoteDeviceMeta.deviceId,
        macAddress: null,
        rssiDbm: null,
        vendorId: 'JIKONG',
        hardwareVersion: remoteDeviceMeta.hardwareVersion || '--',
        softwareVersion: remoteDeviceMeta.softwareVersion || '--',
        uptimeFormatted: remoteDeviceMeta.uptimeFormatted || '--',
        uptimeSeconds: 0,
        uart1Protocol: remoteDeviceMeta.uart1Protocol || '--',
        protocolVariant: remoteDeviceMeta.protocolVariant || 'JK02_32S',
        serialNumber: '--',
      };
    }
    return hwDeviceInfo;
  }, [usingLocalBle, hwDeviceInfo, remoteDeviceMeta]);

  const activeLatency: LatencyMetrics = useMemo(() => {
    if (usingLocalBle) {
      return {
        ...hwLatency,
        cloudUploadMs: cloudSyncEnabled && firebaseUser ? cloudLatency.uploadMs : null,
        cloudAckMs: cloudSyncEnabled && firebaseUser ? cloudLatency.ackMs : null,
        rtdbUploadMs: cloudSyncEnabled && firebaseUser ? cloudLatency.rtdbUploadMs : null,
        firestoreUploadMs: cloudSyncEnabled && firebaseUser ? cloudLatency.firestoreUploadMs : null,
        cloudDeliveryMs: null,
        deliveryTransport: 'local_ble',
        bleRxTimestampIso: hwLatency.bleRxTimestampIso ?? hwTelemetry?.timestampIso ?? null,
        lastUpdatedIso: hwTelemetry?.timestampIso ?? hwLatency.lastUpdatedIso,
      };
    }
    if (remoteTelemetrySnapshot) {
      const deliveryMs = remoteTelemetrySnapshot.cloudDeliveryMs;
      const renderMs = remoteLatency.renderMs;
      const totalMs =
        deliveryMs !== null && renderMs !== null
          ? Math.round((deliveryMs + renderMs) * 10) / 10
          : deliveryMs ?? renderMs;
      const hz =
        remoteLatency.samplingHz > 0
          ? remoteLatency.samplingHz
          : remoteGatewayStatus?.samplingHz ?? 0;
      return {
        bleAcquisitionMs: null,
        bleDecodingMs: null,
        cloudUploadMs: null,
        cloudAckMs: null,
        rtdbUploadMs: null,
        firestoreUploadMs: null,
        cloudDeliveryMs: deliveryMs,
        deliveryTransport: remoteTelemetrySnapshot.deliverySource,
        bleRxTimestampIso: remoteTelemetrySnapshot.updatedAtIso,
        renderLatencyMs: renderMs,
        totalPipelineMs: totalMs,
        samplingHz: hz,
        packetSequence: remoteLatency.packetSeq,
        lastUpdatedIso: remoteTelemetrySnapshot.updatedAtIso,
        lastMonotonicMs: remoteLatency.lastMonoMs,
      };
    }
    return {
      bleAcquisitionMs: null,
      bleDecodingMs: null,
      cloudUploadMs: null,
      cloudAckMs: null,
      rtdbUploadMs: null,
      firestoreUploadMs: null,
      cloudDeliveryMs: null,
      deliveryTransport: 'none',
      bleRxTimestampIso: null,
      renderLatencyMs: null,
      totalPipelineMs: null,
      samplingHz: 0,
      packetSequence: 0,
      lastUpdatedIso: null,
      lastMonotonicMs: null,
    };
  }, [
    usingLocalBle,
    hwLatency,
    hwTelemetry?.timestampIso,
    cloudSyncEnabled,
    firebaseUser,
    cloudLatency,
    remoteTelemetrySnapshot,
    remoteLatency,
    remoteGatewayStatus?.samplingHz,
  ]);

  const activeDeviceIdForCloud =
    activeDeviceInfo?.deviceId &&
    isVerifiedUser &&
    firebaseUser &&
    !isPlaceholderGatewayId(activeDeviceInfo.deviceId) &&
    (usingLocalBle || subscriptionsReadyForTarget)
      ? resolveCloudDeviceId(firebaseUser.uid, activeDeviceInfo.deviceId)
      : null;

  // Subscribe to RTDB commands in real-time (0 Firestore reads) when authenticated and email-verified
  useEffect(() => {
    if (!authReady || !isVerifiedUser || !firebaseUser || !cloudSyncEnabled || !activeDeviceIdForCloud) {
      return;
    }
    const unsubscribe = subscribeToRtdbDeviceCommands(
      firebaseUser.uid,
      activeDeviceIdForCloud,
      (cloudCmds) => {
        if (cloudCmds.length > 0) {
          setCommandHistory((prev) => {
            const merged = new Map<string, CommandExecutionRecord>();
            for (const c of cloudCmds) merged.set(c.commandId, c);
            for (const c of prev) if (!merged.has(c.commandId)) merged.set(c.commandId, c);
            return Array.from(merged.values())
              .sort((a, b) => b.createdAtIso.localeCompare(a.createdAtIso))
              .slice(0, 50);
          });
        }
      },
      (err) => setCloudError(formatCloudErrorMessage(err))
    );
    return unsubscribe;
  }, [authReady, firebaseUser?.uid, isVerifiedUser, cloudSyncEnabled, activeDeviceIdForCloud]);

  // Immediate event-driven Firestore + RTDB telemetry sync for locally connected WebBLE BMS
  useEffect(() => {
    if (
      !authReady ||
      !isVerifiedUser ||
      !firebaseUser ||
      !cloudSyncEnabled ||
      !usingLocalBle ||
      !hwTelemetry ||
      !hwDeviceInfo
    ) {
      return;
    }

    const uid = firebaseUser.uid;
    const chemFromTelemetry =
      hwTelemetry.batteryTypeCode === 1
        ? 'NCM'
        : hwTelemetry.batteryTypeCode === 2
        ? 'LTO'
        : hwTelemetry.batteryTypeCode === 0
        ? 'LFP'
        : null;
    const chem =
      (chemFromTelemetry ??
        (hwParams.find((p) => p.id === 'battery_chemistry')?.currentValue as
          | 'LFP'
          | 'NCM'
          | 'LTO') ??
        'LFP');

    const dispatchSync = async (payload: {
      uid: string;
      deviceInfo: BmsDeviceInfo;
      telemetry: BmsTelemetry;
      samplingHz: number;
      paramsSnapshot: BmsConfigParam[];
      chemistry: 'LFP' | 'NCM' | 'LTO';
    }) => {
      if (rtdbThrottleTimerRef.current !== null) {
        clearTimeout(rtdbThrottleTimerRef.current);
        rtdbThrottleTimerRef.current = null;
      }
      cloudPushInFlightRef.current = true;
      lastRtdbDispatchWallMsRef.current = Date.now();
      try {
        const cloudId = resolveCloudDeviceId(payload.uid, payload.deviceInfo.deviceId);
        const regKey = `${payload.uid}:${cloudId}:${payload.telemetry.cellCount}`;
        if (registeredDeviceKeyRef.current !== regKey) {
          await ensureDeviceRegistered(
            payload.uid,
            payload.deviceInfo,
            payload.telemetry,
            payload.chemistry,
            cloudId
          );
          await syncConfigurationToCloud(
            payload.uid,
            cloudId,
            payload.chemistry,
            Math.round(payload.telemetry.cellCount),
            payload.telemetry.nominalCapacityAh,
            payload.paramsSnapshot
          );
          registeredDeviceKeyRef.current = regKey;
        }
        const statusKey = `${regKey}:${payload.deviceInfo.protocolVariant}`;
        if (lastGatewayStatusKeyRef.current !== statusKey) {
          await syncGatewayStatus(
            payload.uid,
            cloudId,
            payload.telemetry,
            payload.samplingHz,
            payload.deviceInfo
          );
          lastGatewayStatusKeyRef.current = statusKey;
        }
        const timing = await pushTelemetrySnapshot(payload.uid, cloudId, payload.telemetry);
        setCloudLatency((prev) => ({
          uploadMs: timing.uploadMs,
          ackMs: timing.ackMs,
          rtdbUploadMs: timing.rtdbUploadMs ?? prev.rtdbUploadMs,
          firestoreUploadMs: timing.firestoreUploadMs ?? prev.firestoreUploadMs,
        }));
        setCloudError(null);
      } catch (err) {
        setCloudError(formatCloudErrorMessage(err));
      } finally {
        cloudPushInFlightRef.current = false;
        const queued = pendingCloudSyncRef.current;
        if (queued) {
          const intervalMs = getOptimizationConfig().rtdbPublishIntervalMs;
          const nowMs = Date.now();
          if (shouldThrottleRtdbPublish(lastRtdbDispatchWallMsRef.current, nowMs, intervalMs)) {
            const waitMs = Math.max(50, intervalMs - (nowMs - lastRtdbDispatchWallMsRef.current));
            if (rtdbThrottleTimerRef.current === null) {
              rtdbThrottleTimerRef.current = setTimeout(() => {
                rtdbThrottleTimerRef.current = null;
                const latest = pendingCloudSyncRef.current;
                if (latest && !cloudPushInFlightRef.current) {
                  pendingCloudSyncRef.current = null;
                  void dispatchSync(latest);
                }
              }, waitMs);
            }
          } else {
            pendingCloudSyncRef.current = null;
            void dispatchSync(queued);
          }
        }
      }
    };

    const nextPayload = {
      uid,
      deviceInfo: hwDeviceInfo,
      telemetry: hwTelemetry,
      samplingHz: hwLatency.samplingHz,
      paramsSnapshot: hwParams,
      chemistry: chem,
    };

    if (cloudPushInFlightRef.current) {
      pendingCloudSyncRef.current = nextPayload;
    } else {
      const intervalMs = getOptimizationConfig().rtdbPublishIntervalMs;
      const nowMs = Date.now();
      if (shouldThrottleRtdbPublish(lastRtdbDispatchWallMsRef.current, nowMs, intervalMs)) {
        pendingCloudSyncRef.current = nextPayload;
        if (rtdbThrottleTimerRef.current === null) {
          const waitMs = Math.max(50, intervalMs - (nowMs - lastRtdbDispatchWallMsRef.current));
          rtdbThrottleTimerRef.current = setTimeout(() => {
            rtdbThrottleTimerRef.current = null;
            const latest = pendingCloudSyncRef.current;
            if (latest && !cloudPushInFlightRef.current) {
              pendingCloudSyncRef.current = null;
              void dispatchSync(latest);
            }
          }, waitMs);
        }
      } else {
        void dispatchSync(nextPayload);
      }
    }
  }, [
    authReady,
    firebaseUser,
    isVerifiedUser,
    cloudSyncEnabled,
    usingLocalBle,
    hwTelemetry,
    hwDeviceInfo,
    hwLatency.samplingHz,
    hwParams,
  ]);

  useEffect(() => {
    return () => {
      if (rtdbThrottleTimerRef.current !== null) {
        clearTimeout(rtdbThrottleTimerRef.current);
        rtdbThrottleTimerRef.current = null;
      }
    };
  }, []);

  const handleScanBle = useCallback(() => {
    void bleClientRef.current?.scanAndConnect();
  }, []);

  const handleManualReconnect = useCallback(() => {
    void bleClientRef.current?.manualReconnect();
  }, []);

  const handleProposeChange = (paramId: string, value: number | boolean | string) => {
    setHwParams((prev) =>
      prev.map((p) => (p.id === paramId ? { ...p, proposedValue: value } : p))
    );
  };

  const handleCommitParameter = async (
    param: BmsConfigParam,
    nextValue: number | boolean | string,
    onProgress?: (status: CommandExecutionRecord['status'], note?: string) => void
  ): Promise<{ ok: boolean; verified?: boolean; status?: string; message: string }> => {
    const validation = validateParameterWrite(param, nextValue, hwParams);
    if (!validation.valid) {
      return {
        ok: false,
        verified: false,
        status: 'rejected',
        message: [...validation.conflicts, ...validation.messages].join(' '),
      };
    }

    const commandId = `CMD-${Date.now().toString(36).toUpperCase()}-${Math.random().toString(36).slice(2, 6).toUpperCase()}`;
    const startMono = performance.now();
    const prevStr = param.currentValue === null ? 'unverified' : String(param.currentValue);
    const nextStr = String(nextValue);

    // Path 1: Remote bidirectional control through Android BLE Gateway via Firebase
    if (controlTransport === 'firebase_gateway' && firebaseUser && remoteDeviceIdInput.trim()) {
      const targetGatewayId = resolveCloudDeviceId(firebaseUser.uid, remoteDeviceIdInput.trim());
      try {
        const res = await dispatchRemoteBmsCommandAndAwait({
          uid: firebaseUser.uid,
          rawDeviceId: targetGatewayId,
          paramId: param.id,
          targetName: param.name,
          previousValue: prevStr,
          requestedValue: nextStr,
          onProgress,
        });

        const completedIso = new Date().toISOString();
        const elapsedMs = Math.round((performance.now() - startMono) * 10) / 10;
        const remoteCmdRecord: CommandExecutionRecord = {
          commandId: res.commandId,
          deviceId: targetGatewayId,
          sourceMode: 'hardware_ble',
          targetName: param.name,
          paramId: param.id,
          previousValue: prevStr,
          requestedValue: nextStr,
          verifiedValue: res.verifiedValue,
          status: res.status,
          createdAtIso: completedIso,
          completedAtIso: completedIso,
          latencyMs: elapsedMs,
          errorMessage: res.message,
        };
        setCommandHistory((prev) => [remoteCmdRecord, ...prev]);

        if (res.ok && res.verified) {
          setHwParams((prev) =>
            prev.map((p) =>
              p.id === param.id
                ? {
                    ...p,
                    currentValue: nextValue,
                    proposedValue: nextValue,
                    lastVerifiedIso: completedIso,
                  }
                : p
            )
          );
        } else if (!res.ok) {
          setCloudError(res.message);
        }

        return {
          ok: res.ok,
          verified: res.verified,
          status: res.status,
          message: res.message,
        };
      } catch (err) {
        const msg = formatCloudErrorMessage(err);
        setCloudError(msg);
        const failedIso = new Date().toISOString();
        setCommandHistory((prev) => [
          {
            commandId,
            deviceId: targetGatewayId,
            sourceMode: 'hardware_ble',
            targetName: param.name,
            paramId: param.id,
            previousValue: prevStr,
            requestedValue: nextStr,
            verifiedValue: null,
            status: 'rejected',
            createdAtIso: failedIso,
            completedAtIso: failedIso,
            latencyMs: Math.round((performance.now() - startMono) * 10) / 10,
            errorMessage: msg,
          },
          ...prev,
        ]);
        return {
          ok: false,
          verified: false,
          status: 'rejected',
          message: msg,
        };
      }
    }

    const activeVariant = bleClientRef.current!.getActiveProtocolVariant();
    let registerHex = resolveParamRegister(param, activeVariant);
    let dataLength: number = param.dataLength ?? 4;
    let numericVal =
      typeof nextValue === 'boolean'
        ? nextValue
          ? 1
          : 0
        : typeof nextValue === 'number'
        ? nextValue * param.scaleFactor
        : param.enumOptions?.indexOf(String(nextValue)) ?? 0;

    if (param.id === 'battery_chemistry') {
      if (activeVariant === 'JK02_24S') {
        registerHex = null;
      } else {
        registerHex =
          nextValue === 'NCM' ? '0x68' : nextValue === 'LTO' ? '0x6A' : '0x69';
        dataLength = 0;
        numericVal = 0;
      }
    }

    if (bleState !== 'connected_verified' || !registerHex) {
      setCommandHistory((prev) => [
        {
          commandId,
          deviceId: activeDeviceInfo?.deviceId ?? 'unknown',
          sourceMode: 'hardware_ble',
          targetName: param.name,
          paramId: param.id,
          previousValue: prevStr,
          requestedValue: nextStr,
          verifiedValue: null,
          status: 'failed_offline',
          createdAtIso: new Date().toISOString(),
          completedAtIso: new Date().toISOString(),
          latencyMs: null,
          errorMessage: `Hardware BLE link not verified or register unsupported on ${activeVariant}.`,
        },
        ...prev,
      ]);
      return {
        ok: false,
        verified: false,
        status: 'failed_offline',
        message: `Write aborted: BMS link offline or ${param.name} unsupported on ${activeVariant}.`,
      };
    }

    const writeRes = await bleClientRef.current!.writeAndVerifyRegister({
      registerHex,
      dataLength,
      scaledValue: numericVal,
      label: param.name,
      verifySource: param.verifySource ?? 'settings',
      verifyMatcher: ({ settings, deviceInfo, telemetry }) => {
        if (param.id === 'battery_chemistry') {
          if (telemetry?.batteryTypeCode !== null && telemetry?.batteryTypeCode !== undefined) {
            const actualChem =
              telemetry.batteryTypeCode === 1
                ? 'NCM'
                : telemetry.batteryTypeCode === 2
                ? 'LTO'
                : 'LFP';
            return actualChem === String(nextValue).toUpperCase();
          }
          if (settings) {
            if (nextValue === 'LTO') return settings.cellOvpV <= 2.95;
            if (nextValue === 'NCM') return settings.cellOvpV >= 4.0;
            return settings.cellOvpV >= 3.3 && settings.cellOvpV <= 3.85;
          }
          return false;
        }
        if (settings) {
          const synced = applyDecodedSettingsToParams(
            hwParams,
            settings,
            deviceInfo ?? hwDeviceInfoRef.current
          );
          const matched = synced.find((p) => p.id === param.id);
          if (!matched || matched.currentValue === null) return false;
          if (typeof nextValue === 'number' && typeof matched.currentValue === 'number') {
            return Math.abs(matched.currentValue - nextValue) <= 0.05;
          }
          return String(matched.currentValue).toLowerCase() === String(nextValue).toLowerCase();
        }
        if (deviceInfo) {
          if (param.id === 'uart1_protocol') return deviceInfo.uart1Protocol === String(nextValue);
          if (param.id === 'can_bus_protocol') return deviceInfo.canProtocol === String(nextValue);
        }
        return false;
      },
    });

    if (!writeRes.ok) {
      const failIso = new Date().toISOString();
      const failRecord: CommandExecutionRecord = {
        commandId,
        deviceId: activeDeviceInfo?.deviceId ?? 'unknown',
        sourceMode: 'hardware_ble',
        targetName: param.name,
        paramId: param.id,
        previousValue: prevStr,
        requestedValue: nextStr,
        verifiedValue: null,
        status: writeRes.status,
        createdAtIso: failIso,
        completedAtIso: failIso,
        latencyMs: Math.round((performance.now() - startMono) * 10) / 10,
        errorMessage: writeRes.message,
      };
      setCommandHistory((prev) => [failRecord, ...prev]);
      return {
        ok: false,
        verified: false,
        status: writeRes.status,
        message: writeRes.message,
      };
    }

    const clientOutcome = resolveClientCommandOutcome({
      sourceMode: 'hardware_ble',
      localBleStatus: writeRes.status,
      hasTrustedGatewayClaim: false,
      readbackMatched: writeRes.status === 'verified_readback',
    });

    let appliedValue: number | boolean | string = nextValue;
    let decodedReadbackSettings: JkSettingsDecoded | null = null;
    let decodedReadbackDeviceInfo: Partial<BmsDeviceInfo> | null = null;

    if (writeRes.settings) {
      decodedReadbackSettings = writeRes.settings;
      decodedReadbackDeviceInfo = writeRes.deviceInfo ?? hwDeviceInfoRef.current;
      const syncedList = applyDecodedSettingsToParams(
        hwParams,
        writeRes.settings,
        decodedReadbackDeviceInfo
      );
      const updatedParam = syncedList.find((p) => p.id === param.id);
      if (updatedParam && updatedParam.currentValue !== null) {
        appliedValue = updatedParam.currentValue;
      }
    } else if (writeRes.deviceInfo) {
      decodedReadbackDeviceInfo = writeRes.deviceInfo;
      if (param.id === 'uart1_protocol' && writeRes.deviceInfo.uart1Protocol) {
        appliedValue = writeRes.deviceInfo.uart1Protocol;
      } else if (param.id === 'can_bus_protocol' && writeRes.deviceInfo.canProtocol) {
        appliedValue = writeRes.deviceInfo.canProtocol;
      }
    }

    const nowIso = new Date().toISOString();
    const elapsedMs = Math.round((performance.now() - startMono) * 10) / 10;

    const updatedParams = (
      decodedReadbackSettings
        ? applyDecodedSettingsToParams(hwParams, decodedReadbackSettings, decodedReadbackDeviceInfo)
        : hwParams
    ).map((p) =>
      p.id === param.id
        ? {
            ...p,
            currentValue: appliedValue,
            proposedValue: appliedValue,
            lastVerifiedIso: clientOutcome.hardwareVerified ? nowIso : p.lastVerifiedIso,
          }
        : p
    );

    setHwParams(updatedParams);

    const cmdRecord: CommandExecutionRecord = {
      commandId,
      deviceId: activeDeviceInfo?.deviceId ?? 'unknown',
      sourceMode: 'hardware_ble',
      targetName: param.name,
      paramId: param.id,
      previousValue: prevStr,
      requestedValue: nextStr,
      verifiedValue: null,
      status: clientOutcome.status,
      createdAtIso: nowIso,
      completedAtIso: nowIso,
      latencyMs: elapsedMs,
      errorMessage: clientOutcome.note ?? writeRes.message,
    };

    const auditRecord: AuditLogEntry = {
      id: `AUD-${Date.now().toString(36).toUpperCase()}-${Math.random().toString(36).slice(2, 6).toUpperCase()}`,
      timestampIso: nowIso,
      actor: firebaseUser?.email || 'Local Operator',
      deviceId: activeDeviceInfo?.deviceId ?? 'unknown',
      actionType: 'config_write',
      summary: `Updated ${param.name}`,
      beforeValue: prevStr,
      afterValue: String(appliedValue),
      hardwareVerified: clientOutcome.hardwareVerified,
      sourceMode: 'hardware_ble',
    };

    setCommandHistory((prev) => [cmdRecord, ...prev]);
    setAuditLogs((prev) => [auditRecord, ...prev]);

    if (isVerifiedUser && firebaseUser && cloudSyncEnabled && activeDeviceInfo && activeTelemetry) {
      const chem =
        (updatedParams.find((p) => p.id === 'battery_chemistry')?.currentValue as
          | 'LFP'
          | 'NCM'
          | 'LTO') || 'LFP';
      const resolvedCount = Math.round(
        Number(
          updatedParams.find((p) => p.id === 'cell_count')?.currentValue ??
            activeTelemetry.cellCount ??
            8
        )
      );
      const resolvedCap = Number(
        updatedParams.find((p) => p.id === 'battery_capacity')?.currentValue ??
          activeTelemetry.nominalCapacityAh ??
          100
      );
      void (async () => {
        try {
          const cloudId = await ensureDeviceRegistered(
            firebaseUser.uid,
            activeDeviceInfo,
            activeTelemetry,
            chem
          );
          await recordCloudCommandAndAudit(firebaseUser.uid, cloudId, cmdRecord, auditRecord);
          await syncConfigurationToCloud(
            firebaseUser.uid,
            cloudId,
            chem,
            resolvedCount,
            resolvedCap,
            updatedParams
          );
        } catch (err) {
          setCloudError(formatCloudErrorMessage(err));
        }
      })();
    }

    return {
      ok: true,
      verified: clientOutcome.hardwareVerified,
      status: clientOutcome.status,
      message: `${param.name} -> ${String(appliedValue)} ${param.unit} (${clientOutcome.status.replaceAll('_', ' ')}, ${commandId}). ${clientOutcome.note ?? ''}`.trim(),
    };
  };

  const handleCreateBackup = () => {
    const chem =
      (hwParams.find((p) => p.id === 'battery_chemistry')?.currentValue as
        | 'LFP'
        | 'NCM'
        | 'LTO') || 'LFP';
    const count = Number(
      hwParams.find((p) => p.id === 'cell_count')?.currentValue ??
        activeTelemetry?.cellCount ??
        8
    );
    const bkp: ConfigBackup = {
      backupId: `bkp-${Date.now()}`,
      version: '1.0.0',
      createdAtIso: new Date().toISOString(),
      deviceId: activeDeviceInfo?.deviceId ?? 'unknown',
      deviceModel: activeDeviceInfo?.deviceName ?? 'JK-BMS',
      firmwareVersion: activeDeviceInfo?.softwareVersion ?? 'unknown',
      chemistry: chem,
      cellCount: count,
      parameters: Object.fromEntries(
        hwParams
          .filter((p) => p.currentValue !== null)
          .map((p) => [p.id, p.currentValue as number | boolean | string])
      ),
    };
    setBackups((prev) => [bkp, ...prev]);
  };

  const handleRestoreBackup = async (
    backup: ConfigBackup
  ): Promise<{ ok: boolean; message: string }> => {
    const currentCellCount = Number(
      hwParams.find((p) => p.id === 'cell_count')?.currentValue ??
        activeTelemetry?.cellCount ??
        8
    );
    if (backup.cellCount !== currentCellCount) {
      return {
        ok: false,
        message: `Restore blocked: backup cell count (${backup.cellCount}S) does not match connected BMS (${currentCellCount}S).`,
      };
    }
    let applied = 0;
    for (const p of hwParams) {
      if (
        p.access === 'writable' &&
        backup.parameters[p.id] !== undefined &&
        String(backup.parameters[p.id]) !== String(p.currentValue)
      ) {
        const res = await handleCommitParameter(p, backup.parameters[p.id]);
        if (res.ok) applied += 1;
      }
    }
    return {
      ok: true,
      message: `Restored ${applied} verified parameters from snapshot ${backup.backupId}.`,
    };
  };

  const handleImportBackupJson = async (
    rawJson: string
  ): Promise<{ ok: boolean; message: string }> => {
    try {
      const parsed = JSON.parse(rawJson) as ConfigBackup;
      if (!parsed.parameters || !parsed.cellCount || !parsed.chemistry) {
        return { ok: false, message: 'Invalid GIGAPOWERBMS configuration JSON format.' };
      }
      setBackups((prev) => [parsed, ...prev]);
      return await handleRestoreBackup(parsed);
    } catch {
      return { ok: false, message: 'Could not parse JSON configuration file.' };
    }
  };

  const handleExecuteControl = async (
    action:
      | 'toggle_charge'
      | 'toggle_discharge'
      | 'toggle_balancer'
      | 'emergency_cutoff'
      | 'restart_bms'
      | 'power_off_bms'
  ): Promise<{ ok: boolean; verified: boolean; status: string; message: string }> => {
    const t = activeTelemetry;
    if (!t) {
      return {
        ok: false,
        verified: false,
        status: 'failed_offline',
        message: 'No live BMS telemetry available; command aborted.',
      };
    }

    const controlCmdId = `CMD-${Date.now().toString(36).toUpperCase()}-${Math.random().toString(36).slice(2, 6).toUpperCase()}`;
    const controlStartMono = performance.now();
    const controlVerified = false;
    let controlStatus: CommandExecutionRecord['status'] = 'failed_offline';
    let controlMessage: string | undefined;

    if (controlTransport === 'firebase_gateway' && firebaseUser && remoteDeviceIdInput.trim()) {
      const targetGatewayId = resolveCloudDeviceId(firebaseUser.uid, remoteDeviceIdInput.trim());
      const mappedAction =
        action === 'toggle_charge'
          ? { paramId: 'charge_mosfet', requested: String(!t.chargeMosfetOn), prev: String(t.chargeMosfetOn), label: 'Charge MOSFET' }
          : action === 'toggle_discharge'
          ? { paramId: 'discharge_mosfet', requested: String(!t.dischargeMosfetOn), prev: String(t.dischargeMosfetOn), label: 'Discharge MOSFET' }
          : action === 'toggle_balancer'
          ? { paramId: 'balancer_enabled', requested: String(!t.balancerEnabled), prev: String(t.balancerEnabled), label: 'Active Balancer' }
          : action === 'emergency_cutoff'
          ? { paramId: 'emergency_cutoff', requested: 'false', prev: `CHG:${t.chargeMosfetOn} DSG:${t.dischargeMosfetOn}`, label: 'Emergency Cutoff' }
          : action === 'restart_bms'
          ? { paramId: 'restart_bms', requested: 'restart', prev: 'online', label: 'BMS Warm Restart (0x66)' }
          : { paramId: 'power_off_bms', requested: 'power_off', prev: 'online', label: 'BMS Deep Power-Off (0x65)' };

      try {
        const res = await dispatchRemoteBmsCommandAndAwait({
          uid: firebaseUser.uid,
          rawDeviceId: targetGatewayId,
          paramId: mappedAction.paramId,
          targetName: mappedAction.label,
          previousValue: mappedAction.prev,
          requestedValue: mappedAction.requested,
        });

        const ctrlIso = new Date().toISOString();
        setCommandHistory((prev) => [
          {
            commandId: res.commandId,
            deviceId: targetGatewayId,
            sourceMode: 'hardware_ble',
            targetName: mappedAction.label,
            paramId: mappedAction.paramId,
            previousValue: mappedAction.prev,
            requestedValue: mappedAction.requested,
            verifiedValue: res.verifiedValue,
            status: res.status,
            createdAtIso: ctrlIso,
            completedAtIso: ctrlIso,
            latencyMs: Math.round((performance.now() - controlStartMono) * 10) / 10,
            errorMessage: res.message,
          },
          ...prev,
        ]);

        if (!res.ok) {
          setCloudError(res.message);
        }

        return {
          ok: res.ok,
          verified: res.verified,
          status: res.status,
          message: res.message,
        };
      } catch (err) {
        const msg = formatCloudErrorMessage(err);
        setCloudError(msg);
        const ctrlIso = new Date().toISOString();
        setCommandHistory((prev) => [
          {
            commandId: controlCmdId,
            deviceId: targetGatewayId,
            sourceMode: 'hardware_ble',
            targetName: mappedAction.label,
            paramId: mappedAction.paramId,
            previousValue: mappedAction.prev,
            requestedValue: mappedAction.requested,
            verifiedValue: null,
            status: 'rejected',
            createdAtIso: ctrlIso,
            completedAtIso: ctrlIso,
            latencyMs: Math.round((performance.now() - controlStartMono) * 10) / 10,
            errorMessage: msg,
          },
          ...prev,
        ]);
        return {
          ok: false,
          verified: false,
          status: 'rejected',
          message: msg,
        };
      }
    }

    const client = bleClientRef.current;
    if (!client || bleState !== 'connected_verified') {
      controlStatus = 'failed_offline';
      controlMessage = 'BLE link is disconnected or unverified; command aborted.';
    } else if (action === 'toggle_charge') {
      const expectedOn = !t.chargeMosfetOn;
      const res = await client.writeAndVerifyRegister({
        registerHex: '0x1D',
        dataLength: 4,
        scaledValue: expectedOn ? 1 : 0,
        label: 'Charge MOSFET',
        verifySource: 'settings',
        verifyMatcher: ({ settings }) => Boolean(settings) && settings?.chargeSwitchOn === expectedOn,
      });
      const outcome = resolveClientCommandOutcome({
        sourceMode: 'hardware_ble',
        localBleStatus: res.status,
        hasTrustedGatewayClaim: false,
        readbackMatched: res.ok && res.status === 'verified_readback',
      });
      controlStatus = outcome.status;
      controlMessage = outcome.note ?? res.message;
    } else if (action === 'toggle_discharge') {
      const expectedOn = !t.dischargeMosfetOn;
      const res = await client.writeAndVerifyRegister({
        registerHex: '0x1E',
        dataLength: 4,
        scaledValue: expectedOn ? 1 : 0,
        label: 'Discharge MOSFET',
        verifySource: 'settings',
        verifyMatcher: ({ settings }) => Boolean(settings) && settings?.dischargeSwitchOn === expectedOn,
      });
      const outcome = resolveClientCommandOutcome({
        sourceMode: 'hardware_ble',
        localBleStatus: res.status,
        hasTrustedGatewayClaim: false,
        readbackMatched: res.ok && res.status === 'verified_readback',
      });
      controlStatus = outcome.status;
      controlMessage = outcome.note ?? res.message;
    } else if (action === 'toggle_balancer') {
      const expectedOn = !t.balancerEnabled;
      const res = await client.writeAndVerifyRegister({
        registerHex: '0x1F',
        dataLength: 4,
        scaledValue: expectedOn ? 1 : 0,
        label: 'Active Balancer',
        verifySource: 'settings',
        verifyMatcher: ({ settings }) => Boolean(settings) && settings?.balancerSwitchOn === expectedOn,
      });
      const outcome = resolveClientCommandOutcome({
        sourceMode: 'hardware_ble',
        localBleStatus: res.status,
        hasTrustedGatewayClaim: false,
        readbackMatched: res.ok && res.status === 'verified_readback',
      });
      controlStatus = outcome.status;
      controlMessage = outcome.note ?? res.message;
    } else if (action === 'emergency_cutoff') {
      const r1 = await client.writeAndVerifyRegister({
        registerHex: '0x1D',
        dataLength: 4,
        scaledValue: 0,
        label: 'Emergency Charge Cutoff',
        verifySource: 'settings',
        verifyMatcher: ({ settings }) => Boolean(settings) && settings?.chargeSwitchOn === false,
      });
      const r2 = await client.writeAndVerifyRegister({
        registerHex: '0x1E',
        dataLength: 4,
        scaledValue: 0,
        label: 'Emergency Discharge Cutoff',
        verifySource: 'settings',
        verifyMatcher: ({ settings }) => Boolean(settings) && settings?.dischargeSwitchOn === false,
      });
      if (!r1.ok || !r2.ok) {
        controlStatus = r1.ok ? r2.status : r1.status;
        controlMessage = `Emergency cutoff incomplete: CHG=${r1.status}, DSG=${r2.status}.`;
      } else {
        controlStatus = 'acknowledged';
        controlMessage =
          'Both MOSFET read-backs matched OFF locally; awaiting trusted gateway attestation.';
      }
    } else if (action === 'power_off_bms') {
      const res = await client.writeAndVerifyRegister({
        registerHex: `0x${JK02_CMD.SHUTDOWN.toString(16).padStart(2, '0')}`,
        dataLength: 0,
        scaledValue: 0,
        label: 'BMS Deep Power-Off (0x65)',
        verifySource: 'ack_only',
      });
      controlStatus = res.status === 'verified_readback' ? 'acknowledged' : res.status;
      controlMessage = res.ok
        ? 'Power-off command ACK received (0xC8 OK). Physical shutdown is NOT confirmed until BMS drops offline and fails to respond.'
        : `${res.message} Do not assume physical shutdown solely from BLE disconnect.`;
    } else if (action === 'restart_bms') {
      const res = await client.writeAndVerifyRegister({
        registerHex: `0x${JK02_CMD.RESTART.toString(16).padStart(2, '0')}`,
        dataLength: 0,
        scaledValue: 0,
        label: 'BMS Firmware Restart (0x66)',
        verifySource: 'ack_only',
      });
      controlStatus = res.status === 'verified_readback' ? 'acknowledged' : res.status;
      controlMessage = res.ok
        ? 'Restart command ACK received (0xC8 OK). Wait for BMS to drop and reconnect with fresh 0x97/0x96 telemetry.'
        : `${res.message} Do not assume reboot succeeded solely from BLE disconnect.`;
    }

    const ctrlIso = new Date().toISOString();
    setCommandHistory((prev) => [
      {
        commandId: controlCmdId,
        deviceId: t.deviceId,
        sourceMode: 'hardware_ble',
        targetName: action.replaceAll('_', ' '),
        paramId: action,
        previousValue: `CHG:${t.chargeMosfetOn} DSG:${t.dischargeMosfetOn} BAL:${t.balancerEnabled}`,
        requestedValue: action,
        verifiedValue: null,
        status: controlStatus,
        createdAtIso: ctrlIso,
        completedAtIso: ctrlIso,
        latencyMs: Math.round((performance.now() - controlStartMono) * 10) / 10,
        errorMessage: controlMessage,
      },
      ...prev,
    ]);

    const auditEntry: AuditLogEntry = {
      id: `AUD-${Date.now().toString(36).toUpperCase()}-${Math.random().toString(36).slice(2, 6).toUpperCase()}`,
      timestampIso: ctrlIso,
      actor: firebaseUser?.email || 'Local Operator',
      deviceId: t.deviceId,
      actionType:
        action === 'emergency_cutoff' || action === 'power_off_bms'
          ? 'emergency_command'
          : 'mosfet_control',
      summary: `Executed ${action.replaceAll('_', ' ')} (${controlStatus})`,
      beforeValue: `CHG:${t.chargeMosfetOn} DSG:${t.dischargeMosfetOn} BAL:${t.balancerEnabled}`,
      afterValue: action,
      hardwareVerified: controlVerified,
      sourceMode: 'hardware_ble',
    };

    setAuditLogs((prev) => [auditEntry, ...prev]);

    if (isVerifiedUser && firebaseUser && cloudSyncEnabled && activeDeviceInfo) {
      const chem =
        (hwParams.find((p) => p.id === 'battery_chemistry')?.currentValue as
          | 'LFP'
          | 'NCM'
          | 'LTO') || 'LFP';
      void (async () => {
        try {
          const cloudId = await ensureDeviceRegistered(
            firebaseUser.uid,
            activeDeviceInfo,
            t,
            chem
          );
          await recordCloudAuditLog(firebaseUser.uid, cloudId, auditEntry);
        } catch (err) {
          setCloudError(formatCloudErrorMessage(err));
        }
      })();
    }

    const ok = controlStatus === 'verified_readback' || controlStatus === 'acknowledged';
    return {
      ok,
      verified: controlVerified,
      status: controlStatus,
      message: controlMessage ?? `${action.replaceAll('_', ' ')} (${controlStatus}).`,
    };
  };

  const [mobileMenuOpen, setMobileMenuOpen] = useState(false);

  const navItems: Array<{
    id: ActiveTab;
    label: string;
    group: 'Operations' | 'Control & Config' | 'Infrastructure';
    icon: React.ComponentType<{ className?: string }>;
  }> = [
    { id: 'dashboard', label: 'Overview', group: 'Operations', icon: LayoutDashboard },
    { id: 'cells', label: 'Cell Matrix', group: 'Operations', icon: Grid3X3 },
    { id: 'history', label: 'History & Export', group: 'Operations', icon: History },
    { id: 'controls', label: 'Controls', group: 'Control & Config', icon: Power },
    { id: 'config', label: 'Configuration', group: 'Control & Config', icon: Sliders },
    { id: 'connections', label: 'Connections', group: 'Control & Config', icon: Wifi },
    { id: 'gateway', label: 'Gateway & Cloud', group: 'Infrastructure', icon: Bluetooth },
    { id: 'usage', label: 'Firebase Usage', group: 'Infrastructure', icon: BarChart3 },
  ];

  const activeNavMeta = navItems.find((n) => n.id === activeTab) ?? navItems[0];
  const isDisplayableTelemetry = telemetryHealth.status === 'LIVE';
  const visibleTelemetry = isDisplayableTelemetry ? activeTelemetry : null;
  const activeAlarmDeviceId = (remoteDeviceIdInput.trim() || DEFAULT_PRIMARY_GATEWAY_ID);
  const alarmOwnerVerified = Boolean(isVerifiedUser && firebaseUser?.uid && ownershipCheck?.ok);

  // Refresh Web Push / FCM readiness once on mount and whenever device/auth changes.
  useEffect(() => {
    let active = true;
    void getWebPushReadiness().then((readiness) => {
      if (active) setWebPushReadiness(readiness);
    });
    return () => {
      active = false;
    };
  }, [activeAlarmDeviceId, alarmOwnerVerified]);

  // Subscribe to owner-authorized RTDB low-battery alarm config & state (ZERO Firestore reads).
  useEffect(() => {
    setBatteryAlarmConfig(loadLowBatteryConfig(activeAlarmDeviceId));
    setBatteryAlarmState(loadLowBatteryState(activeAlarmDeviceId));
    if (!alarmOwnerVerified || !firebaseUser?.uid || !RTDB_CONFIGURED) {
      setBatteryAlarmSyncMessage('Local only (sign in as verified owner to sync)');
      return;
    }
    setBatteryAlarmSyncMessage('Synced via Firebase RTDB');
    const unsubCfg = subscribeLowBatteryAlarmConfigRtdb(
      activeAlarmDeviceId,
      firebaseUser.uid,
      (remoteCfg) => setBatteryAlarmConfig(remoteCfg)
    );
    const unsubState = subscribeLowBatteryAlarmStateRtdb(
      activeAlarmDeviceId,
      firebaseUser.uid,
      (remoteState) => setBatteryAlarmState(remoteState)
    );
    return () => {
      unsubCfg?.();
      unsubState?.();
    };
  }, [activeAlarmDeviceId, alarmOwnerVerified, firebaseUser?.uid]);

  // Handle foreground FCM messages without double-notifying if already displayed via RTDB evaluation.
  useEffect(() => {
    let unsub: (() => void) | null = null;
    let cancelled = false;
    void subscribeForegroundFcmMessages((payload) => {
      const data = payload.data ?? {};
      const incomingEventId = typeof data.eventId === 'string' ? data.eventId : '';
      if (incomingEventId && batteryAlarmState.lastEventId === incomingEventId) {
        return;
      }
      const soc = Number(data.socPercent);
      const threshold = Number(data.thresholdSoc);
      if (Number.isFinite(soc)) {
        const nextState: LowBatteryAlarmState = {
          ...batteryAlarmState,
          triggered: true,
          lastEventId: incomingEventId || `low_fcm_${Date.now()}_${Math.round(soc)}`,
          lastAlarmSoc: soc,
          lastAlarmTimestampIso: new Date().toISOString(),
          lastTriggeredSource: 'cloud_function',
        };
        saveLowBatteryStateLocal(activeAlarmDeviceId, nextState);
        setBatteryAlarmState(nextState);
        showLowBatteryNotification({
          deviceId: typeof data.deviceId === 'string' ? data.deviceId : activeAlarmDeviceId,
          socPercent: soc,
          thresholdSoc: Number.isFinite(threshold) ? threshold : batteryAlarmConfig.thresholdSoc,
          rearmAboveSoc: batteryAlarmConfig.rearmAboveSoc,
          soundEnabled: data.soundEnabled !== 'false',
          vibrationEnabled: data.vibrationEnabled !== 'false',
        });
      }
    }).then((fn) => {
      if (cancelled) {
        fn?.();
      } else {
        unsub = fn;
      }
    });
    return () => {
      cancelled = true;
      unsub?.();
    };
  }, [
    activeAlarmDeviceId,
    batteryAlarmConfig.thresholdSoc,
    batteryAlarmConfig.rearmAboveSoc,
    batteryAlarmState,
  ]);

  // Evaluate live genuine hardware telemetry and atomically claim trigger episode in RTDB.
  useEffect(() => {
    if (!isDisplayableTelemetry || !activeTelemetry || alarmTxInFlightRef.current) return;
    const decision = evaluateLowBatteryAlarmDecision({
      config: batteryAlarmConfig,
      currentState: batteryAlarmState,
      telemetry: activeTelemetry,
      nowMs: Date.now(),
      ownerVerified: alarmOwnerVerified,
      source: 'web_pwa',
    });
    if (decision.action === 'none') return;

    alarmTxInFlightRef.current = true;
    const run = async () => {
      try {
        if (decision.action === 'trigger') {
          if (RTDB_CONFIGURED && firebaseUser?.uid) {
            const claimed = await tryClaimLowBatteryAlarmTriggerRtdb(
              activeAlarmDeviceId,
              firebaseUser.uid,
              activeTelemetry.socPercent,
              decision.nextState.lastEventId
            );
            if (!claimed) {
              // Already claimed by Cloud Function or another tab/device -> suppress duplicate alert.
              return;
            }
          }
          saveLowBatteryStateLocal(activeAlarmDeviceId, decision.nextState);
          setBatteryAlarmState(decision.nextState);
          showLowBatteryNotification({
            deviceId: activeAlarmDeviceId,
            socPercent: activeTelemetry.socPercent,
            thresholdSoc: batteryAlarmConfig.thresholdSoc,
            rearmAboveSoc: batteryAlarmConfig.rearmAboveSoc,
            packVoltageV: activeTelemetry.packVoltageV,
            soundEnabled: batteryAlarmConfig.soundEnabled,
            vibrationEnabled: batteryAlarmConfig.vibrationEnabled,
          });
        } else if (decision.action === 'rearm') {
          if (RTDB_CONFIGURED && firebaseUser?.uid) {
            await rearmLowBatteryAlarmStateRtdb(activeAlarmDeviceId, firebaseUser.uid);
          }
          saveLowBatteryStateLocal(activeAlarmDeviceId, decision.nextState);
          setBatteryAlarmState(decision.nextState);
        }
      } finally {
        alarmTxInFlightRef.current = false;
      }
    };
    void run();
  }, [
    activeAlarmDeviceId,
    activeTelemetry,
    alarmOwnerVerified,
    batteryAlarmConfig,
    batteryAlarmState,
    firebaseUser?.uid,
    isDisplayableTelemetry,
  ]);

  const handleUpdateBatteryAlarmConfig = useCallback(
    (next: LowBatteryAlarmConfig) => {
      const saved = saveLowBatteryConfigLocal(activeAlarmDeviceId, next);
      setBatteryAlarmConfig(saved);
      if (alarmOwnerVerified && firebaseUser?.uid && RTDB_CONFIGURED) {
        setBatteryAlarmSyncMessage('Syncing settings to RTDB...');
        void saveLowBatteryAlarmConfigRtdb(activeAlarmDeviceId, firebaseUser.uid, saved).then((ok) => {
          setBatteryAlarmSyncMessage(
            ok ? 'Synced via Firebase RTDB' : 'Saved locally (RTDB sync failed)'
          );
        });
      } else {
        setBatteryAlarmSyncMessage('Saved locally (cloud sync waits for verified owner)');
      }
    },
    [activeAlarmDeviceId, alarmOwnerVerified, firebaseUser?.uid]
  );

  const handleEnableBatteryAlarmNotifications = useCallback(async () => {
    if (!alarmOwnerVerified || !firebaseUser?.uid) {
      const localPerm =
        typeof window !== 'undefined' && 'Notification' in window
          ? await Notification.requestPermission()
          : 'denied';
      const updated = await getWebPushReadiness();
      setWebPushReadiness(updated);
      return {
        ok: localPerm === 'granted',
        message:
          localPerm === 'granted'
            ? 'Notification permission granted for open-tab alerts. Sign in as verified owner to register background FCM push.'
            : 'Notification permission was denied.',
      };
    }
    const result = await registerWebPushFcmToken(activeAlarmDeviceId, firebaseUser.uid);
    const updated = await getWebPushReadiness();
    setWebPushReadiness(updated);
    return { ok: result.ok, message: result.message };
  }, [activeAlarmDeviceId, alarmOwnerVerified, firebaseUser?.uid]);

  const handleDisableBatteryAlarmPush = useCallback(async () => {
    await removeFcmTokenRtdb(activeAlarmDeviceId, webPushReadiness.fcmToken);
    const updated = await getWebPushReadiness();
    setWebPushReadiness(updated);
  }, [activeAlarmDeviceId, webPushReadiness.fcmToken]);

  const handleTestBatteryAlarmNotification = useCallback(() => {
    return showLowBatteryNotification({
      deviceId: activeAlarmDeviceId,
      socPercent: visibleTelemetry?.socPercent ?? batteryAlarmConfig.thresholdSoc,
      thresholdSoc: batteryAlarmConfig.thresholdSoc,
      rearmAboveSoc: batteryAlarmConfig.rearmAboveSoc,
      packVoltageV: visibleTelemetry?.packVoltageV ?? null,
      soundEnabled: batteryAlarmConfig.soundEnabled,
      vibrationEnabled: batteryAlarmConfig.vibrationEnabled,
      isTest: true,
    });
  }, [activeAlarmDeviceId, batteryAlarmConfig, visibleTelemetry]);

  const freshnessLabel =
    telemetryHealth.status === 'LIVE'
      ? 'LIVE DATA'
      : telemetryHealth.status === 'STALE'
      ? `STALE (${telemetryHealth.ageSeconds ?? '--'}s)`
      : telemetryHealth.status === 'WAITING'
      ? 'WAITING'
      : 'OFFLINE';

  const freshnessTone =
    telemetryHealth.status === 'LIVE'
      ? 'text-emerald-600 dark:text-emerald-400 border-emerald-500/35 bg-emerald-500/10'
      : telemetryHealth.status === 'STALE'
      ? 'text-amber-600 dark:text-amber-300 border-amber-500/40 bg-amber-500/10'
      : 'text-slate-600 dark:text-slate-400 border-slate-300 dark:border-slate-700 bg-slate-100/70 dark:bg-slate-900/60';

  const navGroups: Array<'Operations' | 'Control & Config' | 'Infrastructure'> = [
    'Operations',
    'Control & Config',
    'Infrastructure',
  ];

  const sidebarContent = (
    <div className="flex flex-col h-full">
      {/* Brand */}
      <div className="h-16 px-4 flex items-center justify-between border-b gp-border shrink-0">
        <button
          type="button"
          onClick={() => {
            setActiveTab('dashboard');
            setMobileMenuOpen(false);
          }}
          className="flex items-center gap-3 min-w-0 text-left cursor-pointer"
        >
          <img
            src="/src/assets/images/solarwatchpro_icon_1797952071634.jpg"
            alt="GIGAPOWERBMS"
            referrerPolicy="no-referrer"
            onError={(e) => {
              e.currentTarget.src = '/icon.svg';
            }}
            className="w-9 h-9 rounded-xl object-cover border shrink-0 bg-[#06090F]"
            style={{ borderColor: 'var(--gp-accent)' }}
          />
          <div className="min-w-0">
            <div className="font-display text-sm font-extrabold tracking-tight truncate">
              GIGAPOWERBMS
            </div>
            <div className="text-[11px] font-mono gp-accent-text truncate">
              {activeDeviceInfo?.deviceName ?? '8S LiFePO4 Console'}
            </div>
          </div>
        </button>

        <button
          type="button"
          aria-label="Close navigation menu"
          onClick={() => setMobileMenuOpen(false)}
          className="lg:hidden p-1.5 rounded-lg gp-inset border hover:opacity-90"
        >
          <X className="w-4 h-4" />
        </button>
      </div>

      {/* Grouped Navigation Links */}
      <nav className="flex-1 overflow-y-auto px-3 py-4 space-y-5">
        {navGroups.map((group) => {
          const groupItems = navItems.filter((item) => item.group === group);
          return (
            <div key={group} className="space-y-1">
              <div className="px-3 pb-1 text-[10px] font-mono font-semibold uppercase tracking-[0.14em] gp-muted opacity-80">
                {group}
              </div>
              {groupItems.map((item) => {
                const Icon = item.icon;
                const isActive = activeTab === item.id;
                const showAlarmDot =
                  item.id === 'config' && batteryAlarmConfig.enabled && batteryAlarmState.triggered;
                return (
                  <button
                    key={item.id}
                    type="button"
                    onClick={() => {
                      setActiveTab(item.id);
                      setMobileMenuOpen(false);
                    }}
                    className={`w-full flex items-center justify-between gap-2 px-3 py-2.5 rounded-xl text-[13px] font-medium transition-all whitespace-nowrap cursor-pointer ${
                      isActive
                        ? 'gp-active-nav border font-semibold'
                        : 'gp-muted hover:bg-black/5 dark:hover:bg-white/5 hover:text-[var(--gp-text)] border border-transparent'
                    }`}
                  >
                    <span className="flex items-center gap-3 min-w-0">
                      <Icon
                        className={`w-4 h-4 shrink-0 ${
                          isActive ? 'gp-accent-text' : 'gp-muted'
                        }`}
                      />
                      <span className="truncate">{item.label}</span>
                    </span>
                    {showAlarmDot && (
                      <span className="px-1.5 py-0.5 rounded text-[9px] font-mono font-bold bg-rose-500/20 text-rose-500 border border-rose-500/40">
                        LOW
                      </span>
                    )}
                  </button>
                );
              })}
            </div>
          );
        })}
      </nav>

      {/* Bottom Infrastructure Status & Install Panel */}
      <div className="p-3.5 border-t gp-border space-y-3 shrink-0">
        <div className="gp-inset rounded-xl border p-3 space-y-2 text-[11px] font-mono">
          <div className="flex items-center justify-between gap-2">
            <span className="gp-muted">Firebase</span>
            <span
              className={
                cloudStatusSummary.firebaseState === 'CONNECTED'
                  ? 'text-emerald-600 dark:text-emerald-400 font-semibold'
                  : cloudStatusSummary.firebaseState === 'UNVERIFIED'
                  ? 'text-amber-600 dark:text-amber-400 font-semibold'
                  : cloudStatusSummary.firebaseState === 'DISCONNECTED'
                  ? 'text-rose-600 dark:text-rose-400 font-semibold'
                  : 'gp-muted'
              }
            >
              {cloudStatusSummary.firebaseState}
            </span>
          </div>
          <div className="flex items-center justify-between gap-2">
            <span className="gp-muted">Gateway</span>
            <span
              className={
                cloudStatusSummary.gatewayState === 'ONLINE'
                  ? 'text-emerald-600 dark:text-emerald-400 font-semibold'
                  : cloudStatusSummary.gatewayState === 'OFFLINE'
                  ? 'text-rose-600 dark:text-rose-400 font-semibold'
                  : 'gp-muted font-semibold'
              }
            >
              {cloudStatusSummary.gatewayState}
            </span>
          </div>
          <div className="flex items-center justify-between gap-2">
            <span className="gp-muted">BMS BLE</span>
            <span
              className={
                cloudStatusSummary.bmsBleState === 'CONNECTED'
                  ? 'text-emerald-600 dark:text-emerald-400 font-semibold'
                  : cloudStatusSummary.bmsBleState === 'CONNECTING'
                  ? 'text-amber-600 dark:text-amber-400 font-semibold'
                  : 'text-rose-600 dark:text-rose-400 font-semibold'
              }
            >
              {cloudStatusSummary.bmsBleState}
            </span>
          </div>
          <div className="pt-1.5 border-t gp-border text-[10px] gp-muted truncate">
            {FIREBASE_PROJECT_ID}
          </div>
        </div>

        <PWAInstallButton />
      </div>
    </div>
  );

  const activeTheme = getThemeDefinition(themeId);
  const handleCycleTheme = () => {
    const idx = BMS_THEMES.findIndex((t) => t.id === themeId);
    const next = BMS_THEMES[(idx + 1) % BMS_THEMES.length];
    setThemeId(next.id);
  };

  const resolvedLastKnownCycleCount = (() => {
    const candidates = [
      activeDeviceInfo?.deviceId,
      activeTelemetry?.deviceId,
      remoteDeviceIdInput.trim(),
      DEFAULT_PRIMARY_GATEWAY_ID,
    ].filter((v): v is string => Boolean(v && v.trim()));
    for (const key of candidates) {
      const normalizedKey = resolveCloudDeviceId('', key);
      const direct = lastKnownCycleMap[key.trim()];
      if (typeof direct === 'number') return direct;
      const normalizedVal = lastKnownCycleMap[normalizedKey];
      if (typeof normalizedVal === 'number') return normalizedVal;
    }
    return null;
  })();

  const resolvedCommFailure =
    bleCommsFailure ||
    (!usingLocalBle &&
      (Boolean(cloudError) ||
        (remoteGatewayStatus?.bleState ?? '').trim().toLowerCase() === 'error'));

  const resolvedFirebaseSyncLabel = isVerifiedUser
    ? cloudSyncEnabled
      ? firebaseCloudState.connected
        ? RTDB_CONFIGURED
          ? `Firestore + RTDB (${FIREBASE_PROJECT_ID})`
          : `Firestore (${FIREBASE_PROJECT_ID}) · RTDB not set`
        : `Firebase Disconnected (${FIREBASE_PROJECT_ID})`
      : `Signed in (${FIREBASE_PROJECT_ID}) · Sync Paused`
    : firebaseUser
    ? `Email Unverified (${FIREBASE_PROJECT_ID})`
    : `Sign in to sync (${FIREBASE_PROJECT_ID})`;

  if (viewMode === 'android') {
    return (
      <AndroidDashboardPreview
        onOpenFullWebDashboard={() => setViewMode('web')}
        themeId={themeId}
        onSelectTheme={setThemeId}
        clockConfig={clockConfig}
        onUpdateClock={setClockConfig}
        chargingLedConfig={chargingLedConfig}
        onUpdateChargingLed={setChargingLedConfig}
        graphPrefs={graphPrefs}
        onUpdateGraphPrefs={setGraphPrefs}
        widgets={widgets}
        onUpdateWidgets={setWidgets}
        preferences={preferences}
        onTogglePowerUnit={() =>
          setPreferences((p) => ({ ...p, powerUnit: p.powerUnit === 'W' ? 'kW' : 'W' }))
        }
        onToggleTempUnit={() =>
          setPreferences((p) => ({ ...p, tempUnit: p.tempUnit === 'C' ? 'F' : 'C' }))
        }
        authReady={authReady}
        authActionBusy={authActionBusy}
        signedIn={Boolean(firebaseUser)}
        emailVerified={firebaseUser ? firebaseUser.emailVerified : null}
        firebaseUserEmail={firebaseUser?.email ?? null}
        firebaseUserUid={firebaseUser?.uid ?? null}
        firebaseProjectId={FIREBASE_PROJECT_ID}
        rtdbConfigured={RTDB_CONFIGURED}
        rtdbStatusText={RTDB_CONFIG_STATUS}
        rtdbConnected={firebaseCloudState.connected}
        rtdbOffsetMs={rtdbOffsetMs}
        firebaseSyncLabel={resolvedFirebaseSyncLabel}
        cloudError={cloudError}
        quotaCooldownActive={efficiencySnapshot.cooldownActive}
        quotaCooldownRemainingSeconds={efficiencySnapshot.cooldownRemainingSeconds}
        onDismissCloudError={() => setCloudError(null)}
        onSignIn={() =>
          void (firebaseUser && !firebaseUser.emailVerified
            ? handleRefreshEmailVerification()
            : handleGoogleSignIn())
        }
        onSignOut={() => void handleSignOut()}
        onRefreshVerification={() => void handleRefreshEmailVerification()}
        onRetryFirestore={() => {
          resetFirestoreQuotaCooldown();
          setHistoryNotice(null);
          if (firebaseUser?.uid && firebaseUser.emailVerified) {
            void listUserGatewayDevices(firebaseUser.uid, { forceRefresh: true }).then((devices) => {
              setDiscoveredGatewayDevices(devices);
            });
          }
        }}
        gatewayConnection={gatewayConnection}
        discoveredDevices={discoveredGatewayDevices}
        selectedDeviceId={remoteDeviceIdInput}
        onSelectDeviceId={(id) => setRemoteDeviceIdInput(id)}
        connectionMode={gatewayConnectionMode}
        onChangeConnectionMode={(nextMode) => {
          setGatewayConnectionMode(nextMode);
          if (nextMode === 'automatic') {
            setOwnershipRevision((r) => r + 1);
          }
        }}
        cloudSessionActive={webSessionActive}
        onConnectCloudSession={() => {
          setManualCloudConnected(true);
          setOwnershipRevision((r) => r + 1);
        }}
        onDisconnectCloudSession={() => setManualCloudConnected(false)}
        ownershipCheck={ownershipCheck}
        ownershipCheckBusy={ownershipCheckBusy}
        onVerifyOwnership={() => {
          if (!firebaseUser?.uid || !remoteDeviceIdInput.trim()) return;
          setOwnershipCheckBusy(true);
          void checkAndReconcileDeviceOwnership(firebaseUser.uid, remoteDeviceIdInput.trim(), {
            allowMissingRtdbBackfill: true,
          })
            .then((res) => {
              setOwnershipCheck(res);
              if (res.ok) {
                setCloudError(null);
                setOwnershipRevision((r) => r + 1);
              } else {
                setCloudError(res.message);
              }
            })
            .catch((err) => setCloudError(formatCloudErrorMessage(err)))
            .finally(() => setOwnershipCheckBusy(false));
        }}
        bleState={bleState}
        visibleTelemetry={visibleTelemetry}
        activeTelemetry={activeTelemetry}
        enrichedRemoteTelemetry={enrichedRemoteTelemetry}
        activeDeviceInfo={activeDeviceInfo}
        isDisplayableTelemetry={isDisplayableTelemetry}
        telemetryHealth={telemetryHealth}
        cloudStatus={cloudStatusSummary}
        remoteGatewayStatus={remoteGatewayStatus}
        remoteTelemetrySnapshot={remoteTelemetrySnapshot}
        lastKnownCycleCount={resolvedLastKnownCycleCount}
        communicationFailure={resolvedCommFailure}
        latency={activeLatency}
        controlTransport={controlTransport}
        telemetryTransport={telemetryTransport}
        history={hwHistory}
        historyLoading={historyLoading}
        historyHasMore={historyHasMore}
        historyNotice={historyNotice}
        onLoadHistory={(opts) => void loadHistoryForDevice(opts)}
        params={hwParams}
        commandHistory={commandHistory}
        auditLogs={auditLogs}
        backups={backups}
        onProposeChange={handleProposeChange}
        onCommitParameter={handleCommitParameter}
        onExecuteControl={handleExecuteControl}
        onCreateBackup={handleCreateBackup}
        onRestoreBackup={handleRestoreBackup}
        onImportBackupJson={handleImportBackupJson}
        alarmConfig={batteryAlarmConfig}
        alarmState={batteryAlarmState}
        alarmDeviceId={activeAlarmDeviceId}
        alarmOwnerVerified={alarmOwnerVerified}
        webPushReadiness={webPushReadiness}
        alarmSyncMessage={batteryAlarmSyncMessage}
        onUpdateAlarmConfig={handleUpdateBatteryAlarmConfig}
        onEnableAlarmNotifications={handleEnableBatteryAlarmNotifications}
        onDisableAlarmPush={handleDisableBatteryAlarmPush}
        onSendTestAlarm={handleTestBatteryAlarmNotification}
        pipelineDiagnostics={Object.values(pipelineDiagnostics)}
        probeReport={probeReport}
        probeBusy={probeBusy}
        onRunProbes={() => void runActivePathProbes(remoteDeviceIdInput)}
      />
    );
  }

  return (
    <div className="gp-canvas min-h-screen flex transition-colors duration-200">
      {/* Desktop Left Sidebar */}
      <aside className="hidden lg:flex lg:flex-col lg:w-64 lg:fixed lg:inset-y-0 border-r gp-sidebar-shell z-30 transition-colors duration-200">
        {sidebarContent}
      </aside>

      {/* Mobile Drawer Overlay */}
      {mobileMenuOpen && (
        <div className="fixed inset-0 z-50 lg:hidden flex">
          <div
            className="fixed inset-0 bg-black/65 backdrop-blur-[2px]"
            onClick={() => setMobileMenuOpen(false)}
          />
          <aside className="relative w-72 max-w-[82vw] h-full gp-sidebar-shell border-r shadow-2xl">
            {sidebarContent}
          </aside>
        </div>
      )}

      {/* Main Content Shell */}
      <div className="flex-1 flex flex-col min-w-0 lg:pl-64">
        <OfflineIndicator />

        {/* Executive Top Header */}
        <header className="h-15 border-b gp-header-shell sticky top-0 z-20 transition-colors duration-200">
          <div className="h-full max-w-[1480px] mx-auto px-4 sm:px-6 flex items-center justify-between gap-3">
            <div className="flex items-center gap-3 min-w-0">
              <button
                type="button"
                aria-label="Open navigation menu"
                onClick={() => setMobileMenuOpen(true)}
                className="lg:hidden p-1.5 rounded-lg border gp-inset hover:opacity-90 shrink-0 cursor-pointer"
              >
                <Menu className="w-4 h-4" />
              </button>
              <div className="flex items-center gap-2.5 min-w-0">
                <span className="font-display text-sm sm:text-base font-bold truncate">
                  {activeNavMeta.label}
                </span>
                <span
                  className={`hidden sm:inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-md border font-mono text-[10px] font-semibold whitespace-nowrap ${freshnessTone}`}
                >
                  <Activity className="w-3 h-3" />
                  {freshnessLabel}
                </span>
                {remoteDeviceIdInput.trim() && (
                  <span className="hidden md:inline-flex items-center px-2 py-0.5 rounded-md border gp-inset font-mono text-[10px] gp-muted whitespace-nowrap">
                    {activeDeviceInfo?.deviceName ?? remoteDeviceIdInput.trim()}
                  </span>
                )}
              </div>
            </div>

            <div className="flex items-center gap-2 shrink-0 text-xs">
              <button
                type="button"
                onClick={() => setActiveTab('config')}
                title={`Battery Alarm (${batteryAlarmConfig.enabled ? `≤ ${batteryAlarmConfig.thresholdSoc}%` : 'Disabled'})`}
                className={`hidden sm:inline-flex items-center gap-1.5 px-2.5 py-1.5 rounded-lg border font-mono text-[11px] font-semibold whitespace-nowrap cursor-pointer transition-opacity hover:opacity-90 ${
                  batteryAlarmConfig.enabled && batteryAlarmState.triggered
                    ? 'border-rose-500/50 bg-rose-500/15 text-rose-600 dark:text-rose-300'
                    : batteryAlarmConfig.enabled
                    ? 'border-emerald-500/35 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                    : 'gp-inset gp-muted'
                }`}
              >
                {batteryAlarmConfig.enabled && batteryAlarmState.triggered ? (
                  <BellRing className="w-3.5 h-3.5" />
                ) : (
                  <Bell className="w-3.5 h-3.5" />
                )}
                <span className="hidden xl:inline">
                  {batteryAlarmConfig.enabled
                    ? batteryAlarmState.triggered
                      ? 'Low SOC Alert'
                      : `Alarm ≤${batteryAlarmConfig.thresholdSoc}%`
                    : 'Alarm Off'}
                </span>
              </button>

              {firebaseUser ? (
                <div className="flex items-center gap-1.5">
                  <span className="hidden xl:inline font-mono text-[11px] gp-muted truncate max-w-[160px] gp-inset border rounded-lg px-2.5 py-1.5">
                    {firebaseUser.email}
                  </span>
                  <button
                    type="button"
                    disabled={authActionBusy}
                    onClick={() => void handleSignOut()}
                    title="Sign out"
                    className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-lg border gp-inset hover:opacity-90 disabled:opacity-50 whitespace-nowrap cursor-pointer"
                  >
                    <LogOut className="w-3.5 h-3.5" />
                    <span className="hidden sm:inline">Sign Out</span>
                  </button>
                </div>
              ) : (
                <button
                  type="button"
                  disabled={!authReady || authActionBusy}
                  onClick={() => void handleGoogleSignIn()}
                  className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg gp-accent-soft border font-semibold hover:opacity-90 disabled:opacity-50 whitespace-nowrap cursor-pointer"
                >
                  <LogIn className="w-3.5 h-3.5" />
                  <span>Sign In</span>
                </button>
              )}

              <button
                type="button"
                onClick={() =>
                  setPreferences((p) => ({ ...p, tempUnit: p.tempUnit === 'C' ? 'F' : 'C' }))
                }
                className="px-2.5 py-1.5 rounded-lg border gp-inset font-mono hover:opacity-90 cursor-pointer"
              >
                °{preferences.tempUnit}
              </button>

              <button
                type="button"
                onClick={() =>
                  setPreferences((p) => ({ ...p, powerUnit: p.powerUnit === 'W' ? 'kW' : 'W' }))
                }
                className="px-2.5 py-1.5 rounded-lg border gp-inset font-mono hover:opacity-90 cursor-pointer"
              >
                {preferences.powerUnit}
              </button>

              <button
                type="button"
                aria-label={`Switch theme (current: ${activeTheme.name})`}
                title={`Theme: ${activeTheme.name} — click to cycle`}
                onClick={handleCycleTheme}
                className="inline-flex items-center gap-1.5 px-2.5 py-1.5 rounded-lg border gp-inset hover:opacity-90 cursor-pointer transition-opacity whitespace-nowrap"
              >
                {activeTheme.isDark ? (
                  <Sun className="w-3.5 h-3.5 text-amber-400" />
                ) : (
                  <Moon className="w-3.5 h-3.5 gp-accent-text" />
                )}
                <span className="hidden md:inline font-medium text-[11px]">{activeTheme.name}</span>
              </button>
              <button
                type="button"
                aria-label="Open Android Dashboard Preview"
                title="Switch to 6-tab Android Dashboard Preview"
                onClick={() => setViewMode('android')}
                className="inline-flex items-center gap-1.5 px-2.5 py-1.5 rounded-lg border gp-accent-soft hover:opacity-90 cursor-pointer whitespace-nowrap font-semibold"
              >
                <Smartphone className="w-3.5 h-3.5" />
                <span className="hidden sm:inline text-[11px]">Android View</span>
              </button>
            </div>
          </div>
        </header>

        {firebaseUser && !firebaseUser.emailVerified && (
          <div className="max-w-[1440px] w-full mx-auto px-4 sm:px-6 pt-4">
            <div className="border border-amber-500/40 bg-amber-500/10 rounded-lg px-4 py-2.5 text-xs font-mono text-amber-700 dark:text-amber-300 flex flex-wrap items-center justify-between gap-2">
              <span>
                Email Verification Required: Signed in as {firebaseUser.email ?? firebaseUser.uid},
                but cloud telemetry &amp; commands stay blocked until email verification is confirmed.
              </span>
              <button
                type="button"
                disabled={authActionBusy}
                onClick={() => void handleRefreshEmailVerification()}
                className="px-3 py-1 rounded border border-amber-500/50 bg-amber-500/15 hover:bg-amber-500/25 font-semibold disabled:opacity-50 shrink-0"
              >
                {authActionBusy ? 'Checking...' : 'Refresh Verification'}
              </button>
            </div>
          </div>
        )}

        {efficiencySnapshot.cooldownActive && (
          <div className="max-w-[1440px] w-full mx-auto px-4 sm:px-6 pt-4">
            <div className="border border-amber-500/40 bg-amber-500/10 rounded-lg px-4 py-2.5 text-xs font-mono text-amber-800 dark:text-amber-200 flex flex-wrap items-center justify-between gap-2">
              <span>
                Firestore Quota Cooldown ({efficiencySnapshot.cooldownRemainingSeconds}s remaining): Daily Firestore quota was reached. Live RTDB telemetry, gateway status, configuration &amp; commands remain fully operational.
              </span>
              <button
                type="button"
                onClick={() => {
                  resetFirestoreQuotaCooldown();
                  if (activeTab === 'history') {
                    void loadHistoryForDevice({ forceRefresh: true });
                  }
                }}
                className="px-3 py-1 rounded border border-amber-500/50 bg-amber-500/15 hover:bg-amber-500/25 font-semibold shrink-0"
              >
                Retry Firestore
              </button>
            </div>
          </div>
        )}

        {cloudError && (
          <div className="max-w-[1440px] w-full mx-auto px-4 sm:px-6 pt-4">
            <div className="border border-rose-500/40 bg-rose-500/10 rounded-lg px-4 py-2 text-xs font-mono text-rose-600 dark:text-rose-300 flex justify-between gap-2">
              <span>Firebase Sync Notice: {cloudError}</span>
              <button type="button" onClick={() => setCloudError(null)} className="underline shrink-0">
                Dismiss
              </button>
            </div>
          </div>
        )}

        {/* Main Viewport */}
        <main className="max-w-[1440px] w-full mx-auto px-4 sm:px-6 py-6 flex-1">
        {activeTab === 'dashboard' && (
          <DashboardView
            telemetry={visibleTelemetry}
            deviceInfo={activeDeviceInfo}
            lastKnownCycleCount={(() => {
              const candidates = [
                activeDeviceInfo?.deviceId,
                activeTelemetry?.deviceId,
                remoteDeviceIdInput.trim(),
                DEFAULT_PRIMARY_GATEWAY_ID,
              ].filter((v): v is string => Boolean(v && v.trim()));
              for (const key of candidates) {
                const normalizedKey = resolveCloudDeviceId('', key);
                const direct = lastKnownCycleMap[key.trim()];
                if (typeof direct === 'number') return direct;
                const normalizedVal = lastKnownCycleMap[normalizedKey];
                if (typeof normalizedVal === 'number') return normalizedVal;
              }
              return null;
            })()}
            communicationFailure={
              bleCommsFailure ||
              (!usingLocalBle &&
                (Boolean(cloudError) ||
                  (remoteGatewayStatus?.bleState ?? '').trim().toLowerCase() === 'error'))
            }
            health={telemetryHealth}
            cloudStatus={cloudStatusSummary}
            telemetryTransport={telemetryTransport}
            latency={activeLatency}
            history={hwHistory}
            widgets={widgets}
            onUpdateWidgets={setWidgets}
            preferences={preferences}
            firebaseSyncLabel={
              isVerifiedUser
                ? cloudSyncEnabled
                  ? firebaseCloudState.connected
                    ? RTDB_CONFIGURED
                      ? `Firestore + RTDB (${FIREBASE_PROJECT_ID})`
                      : `Firestore (${FIREBASE_PROJECT_ID}) · RTDB not set`
                    : `Firebase Disconnected (${FIREBASE_PROJECT_ID})`
                  : `Signed in (${FIREBASE_PROJECT_ID}) · Sync Paused`
                : firebaseUser
                ? `Email Unverified (${FIREBASE_PROJECT_ID})`
                : `Sign in to sync (${FIREBASE_PROJECT_ID})`
            }
            onQuickActionNavigate={(tab) => setActiveTab(tab)}
            webRefreshIntervalMs={0}
            authReady={authReady}
            authActionBusy={authActionBusy}
            signedIn={Boolean(firebaseUser)}
            emailVerified={firebaseUser ? firebaseUser.emailVerified : null}
            firebaseUserEmail={firebaseUser?.email ?? null}
            firebaseUserUid={firebaseUser?.uid ?? null}
            selectedDeviceId={remoteDeviceIdInput}
            ownershipCheck={ownershipCheck}
            ownershipCheckBusy={ownershipCheckBusy}
            pipelineDiagnostics={Object.values(pipelineDiagnostics)}
            lastRemoteTelemetry={enrichedRemoteTelemetry}
            lastTelemetrySource={remoteTelemetrySnapshot?.deliverySource ?? null}
            lastTelemetryIso={remoteTelemetrySnapshot?.updatedAtIso ?? null}
            onSignIn={() =>
              void (firebaseUser && !firebaseUser.emailVerified
                ? handleRefreshEmailVerification()
                : handleGoogleSignIn())
            }
            onVerifyOwnership={() => {
              if (!firebaseUser?.uid || !remoteDeviceIdInput.trim()) return;
              setOwnershipRevision((r) => r + 1);
            }}
            onOpenConnections={() => setActiveTab('connections')}
            probeReport={probeReport}
            probeBusy={probeBusy}
            onRunProbes={() => void runActivePathProbes(remoteDeviceIdInput)}
            batteryAlarmConfig={batteryAlarmConfig}
            batteryAlarmState={batteryAlarmState}
            onOpenAlarmSettings={() => setActiveTab('config')}
            clockConfig={clockConfig}
            chargingLedConfig={chargingLedConfig}
            graphPrefs={graphPrefs}
            onUpdateGraphPrefs={setGraphPrefs}
            onOpenThemeSettings={() => setActiveTab('config')}
          />
        )}

        {activeTab === 'connections' && (
          <ConnectionsView
            signedIn={isVerifiedUser}
            onSignIn={() =>
              void (firebaseUser && !firebaseUser.emailVerified
                ? handleRefreshEmailVerification()
                : handleGoogleSignIn())
            }
            gatewayConnection={gatewayConnection}
            cloudStatus={cloudStatusSummary}
            discoveredDevices={discoveredGatewayDevices}
            selectedDeviceId={remoteDeviceIdInput}
            onSelectDevice={(id) => {
              setRemoteDeviceIdInput(id);
            }}
            connectionMode={gatewayConnectionMode}
            onChangeConnectionMode={(nextMode) => {
              setGatewayConnectionMode(nextMode);
              if (nextMode === 'automatic') {
                setOwnershipRevision((r) => r + 1);
              }
            }}
            cloudSessionActive={webSessionActive}
            onConnectCloudSession={() => {
              setManualCloudConnected(true);
              setOwnershipRevision((r) => r + 1);
            }}
            onDisconnectCloudSession={() => {
              setManualCloudConnected(false);
            }}
            ownershipCheck={ownershipCheck}
            ownershipCheckBusy={ownershipCheckBusy}
            onVerifyOwnership={() => {
              if (!firebaseUser?.uid || !remoteDeviceIdInput.trim()) return;
              setOwnershipCheckBusy(true);
              void checkAndReconcileDeviceOwnership(firebaseUser.uid, remoteDeviceIdInput.trim(), {
                allowMissingRtdbBackfill: true,
              })
                .then((res) => {
                  setOwnershipCheck(res);
                  if (res.ok) {
                    setCloudError(null);
                    setOwnershipRevision((r) => r + 1);
                  } else {
                    setCloudError(res.message);
                  }
                })
                .catch((err) => setCloudError(formatCloudErrorMessage(err)))
                .finally(() => setOwnershipCheckBusy(false));
            }}
            deviceInfo={activeDeviceInfo}
            firebaseProjectId={FIREBASE_PROJECT_ID}
            rtdbConfigured={RTDB_CONFIGURED}
            rtdbStatusText={RTDB_CONFIG_STATUS}
            firebaseSyncLabel={
              isVerifiedUser
                ? cloudSyncEnabled
                  ? firebaseCloudState.connected
                    ? RTDB_CONFIGURED
                      ? `Firestore + RTDB (${FIREBASE_PROJECT_ID})`
                      : `Firestore (${FIREBASE_PROJECT_ID}) · RTDB not set`
                    : `Firebase Disconnected (${FIREBASE_PROJECT_ID})`
                  : `Signed in (${FIREBASE_PROJECT_ID}) · Sync Paused`
                : firebaseUser
                ? `Email Unverified (${FIREBASE_PROJECT_ID})`
                : `Sign in to sync (${FIREBASE_PROJECT_ID})`
            }
            firebaseUserEmail={firebaseUser?.email ?? null}
            firebaseUserUid={firebaseUser?.uid ?? null}
            firebaseEmailVerified={firebaseUser ? firebaseUser.emailVerified : null}
            remoteGatewayStatus={remoteGatewayStatus}
            telemetryHealth={telemetryHealth}
            telemetryTransport={telemetryTransport}
            latency={activeLatency}
            cloudError={cloudError}
            probeReport={probeReport}
            probeBusy={probeBusy}
            onRunProbes={() => void runActivePathProbes(remoteDeviceIdInput)}
            pipelineDiagnostics={Object.values(pipelineDiagnostics)}
            lastRemoteTelemetry={enrichedRemoteTelemetry}
            lastTelemetrySource={remoteTelemetrySnapshot?.deliverySource ?? null}
            lastTelemetryIso={remoteTelemetrySnapshot?.updatedAtIso ?? null}
            onRefreshVerification={() => void handleRefreshEmailVerification()}
            onRetryFirestore={() => {
              resetFirestoreQuotaCooldown();
              setHistoryNotice(null);
              if (firebaseUser?.uid && firebaseUser.emailVerified) {
                void listUserGatewayDevices(firebaseUser.uid, { forceRefresh: true }).then((devices) => {
                  setDiscoveredGatewayDevices(devices);
                });
              }
            }}
          />
        )}

        {activeTab === 'cells' && (
          <CellMonitorView
            telemetry={isDisplayableTelemetry ? activeTelemetry : null}
            history={hwHistory}
            health={telemetryHealth}
            lastRemoteTelemetry={enrichedRemoteTelemetry}
            lastTelemetrySource={remoteTelemetrySnapshot?.deliverySource ?? null}
            lastTelemetryIso={remoteTelemetrySnapshot?.updatedAtIso ?? null}
            pipelineDiagnostics={Object.values(pipelineDiagnostics)}
            selectedDeviceId={remoteDeviceIdInput}
          />
        )}

        {activeTab === 'config' && (
          <ConfigCenterView
            params={hwParams}
            connectionState={bleState}
            controlTransport={controlTransport}
            gatewayDeviceId={remoteDeviceIdInput.trim() || null}
            deviceInfo={activeDeviceInfo}
            telemetry={isDisplayableTelemetry ? activeTelemetry : null}
            cloudStatus={cloudStatusSummary}
            commandHistory={commandHistory}
            backups={backups}
            pipelineDiagnostics={Object.values(pipelineDiagnostics)}
            health={telemetryHealth}
            onProposeChange={handleProposeChange}
            onCommitParameter={handleCommitParameter}
            onExecuteControl={handleExecuteControl}
            onCreateBackup={handleCreateBackup}
            onRestoreBackup={handleRestoreBackup}
            onImportBackupJson={handleImportBackupJson}
            batteryAlarmSlot={
              <BatteryAlarmPanel
                config={batteryAlarmConfig}
                state={batteryAlarmState}
                currentSocPercent={visibleTelemetry?.socPercent ?? null}
                currentPackVoltageV={visibleTelemetry?.packVoltageV ?? null}
                isLiveTelemetry={isDisplayableTelemetry}
                deviceId={activeAlarmDeviceId}
                ownerVerified={alarmOwnerVerified}
                pushReadiness={webPushReadiness}
                syncMessage={batteryAlarmSyncMessage}
                onUpdateConfig={handleUpdateBatteryAlarmConfig}
                onEnableNotifications={handleEnableBatteryAlarmNotifications}
                onDisablePush={handleDisableBatteryAlarmPush}
                onSendTestNotification={handleTestBatteryAlarmNotification}
              />
            }
            appearanceSlot={
              <AppearanceSettingsPanel
                themeId={themeId}
                clockConfig={clockConfig}
                chargingLedConfig={chargingLedConfig}
                onSelectTheme={setThemeId}
                onUpdateClock={setClockConfig}
                onUpdateChargingLed={setChargingLedConfig}
              />
            }
          />
        )}

        {activeTab === 'controls' && (
          <ControlsCenterView
            telemetry={isDisplayableTelemetry ? activeTelemetry : null}
            deviceInfo={activeDeviceInfo}
            connectionState={bleState}
            controlTransport={controlTransport}
            gatewayDeviceId={remoteDeviceIdInput.trim() || null}
            commandHistory={commandHistory}
            auditLogs={auditLogs}
            onExecuteControl={handleExecuteControl}
          />
        )}

        {activeTab === 'gateway' && (
          <GatewayDiagnosticsView
            connectionState={bleState}
            reconnectStatus={reconnectStatus}
            deviceInfo={activeDeviceInfo}
            protocolPreference={protocolPreference}
            discoveredServices={bleServices}
            diagnosticLogs={bleLogs}
            latency={activeLatency}
            cloudSyncEnabled={cloudSyncEnabled}
            firebaseUserEmail={firebaseUser?.email ?? null}
            firebaseUserUid={firebaseUser?.uid ?? null}
            firebaseEmailVerified={firebaseUser ? firebaseUser.emailVerified : null}
            firebaseProjectId={FIREBASE_PROJECT_ID}
            rtdbConfigured={RTDB_CONFIGURED}
            remoteDeviceIdInput={remoteDeviceIdInput}
            remoteGatewayStatus={remoteGatewayStatus}
            telemetryHealth={telemetryHealth}
            pipelineDiagnostics={Object.values(pipelineDiagnostics)}
            lastRemoteTelemetry={enrichedRemoteTelemetry}
            lastTelemetrySource={remoteTelemetrySnapshot?.deliverySource ?? null}
            lastTelemetryIso={remoteTelemetrySnapshot?.updatedAtIso ?? null}
            onChangeRemoteDeviceId={setRemoteDeviceIdInput}
            onToggleCloudSync={() => setCloudSyncEnabled((prev) => !prev)}
            onRefreshVerification={() => void handleRefreshEmailVerification()}
            onScanBle={handleScanBle}
            onManualReconnect={handleManualReconnect}
            onDisconnectBle={() => bleClientRef.current?.disconnect()}
            onChangeProtocolPreference={(pref) => {
              setProtocolPreference(pref);
              bleClientRef.current?.setProtocolPreference(pref);
            }}
            onRefreshSettings={() => void bleClientRef.current?.requestSettingsAndDeviceInfo()}
            onClearLogs={() => setBleLogs([])}
            onRetryFirestore={() => {
              resetFirestoreQuotaCooldown();
              setHistoryNotice(null);
              if (firebaseUser?.uid && firebaseUser.emailVerified) {
                void listUserGatewayDevices(firebaseUser.uid, { forceRefresh: true }).then((devices) => {
                  setDiscoveredGatewayDevices(devices);
                });
              }
            }}
          />
        )}

        {activeTab === 'usage' && (
          <FirebaseUsageView
            firebaseUserEmail={firebaseUser?.email ?? null}
            firebaseProjectId={FIREBASE_PROJECT_ID}
            isVerifiedUser={Boolean(isVerifiedUser)}
            localHistoryCount={hwHistory.length}
          />
        )}

        {activeTab === 'history' && (
          <HistoryAndAndroidView
            history={hwHistory}
            connectionState={bleState}
            historyLoading={historyLoading}
            historyHasMore={historyHasMore}
            historyNotice={historyNotice}
            onLoadHistory={(opts) => void loadHistoryForDevice(opts)}
          />
        )}
        </main>
      </div>
    </div>
  );
}
