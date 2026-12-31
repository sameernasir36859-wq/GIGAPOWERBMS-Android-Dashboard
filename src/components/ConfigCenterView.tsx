import React, { useMemo, useState } from 'react';
import {
  Activity,
  AlertOctagon,
  AlertTriangle,
  Battery,
  CheckCircle2,
  ChevronDown,
  Cpu,
  Download,
  Edit3,
  Gauge,
  History,
  Loader2,
  Lock,
  Minus,
  Plus,
  Power,
  RefreshCw,
  RotateCcw,
  Scale,
  Search,
  Settings2,
  ShieldAlert,
  ShieldCheck,
  Sliders,
  Thermometer,
  Upload,
  Wifi,
  XCircle,
  Zap,
} from 'lucide-react';
import { resolveParamRegister } from '../data/bmsParameters';
import { PipelinePathDiagnostic } from '../services/firebaseSyncService';
import { validateParameterWrite } from '../services/safetyEngine';
import { TelemetryHealthEvaluation } from '../services/webBleService';
import { PipelineDiagnosticsPanel } from './PipelineDiagnosticsPanel';
import {
  BatteryChemistry,
  BleConnectionState,
  BmsConfigParam,
  BmsDeviceInfo,
  BmsTelemetry,
  CommandExecutionRecord,
  ConfigBackup,
  SafetyValidationResult,
} from '../types/bms';

export type ParamExecutionStatus =
  | 'editable'
  | 'pending'
  | 'writing'
  | 'verifying'
  | 'verified'
  | 'failed';

export type ControlActionType =
  | 'toggle_charge'
  | 'toggle_discharge'
  | 'toggle_balancer'
  | 'emergency_cutoff'
  | 'restart_bms'
  | 'power_off_bms';

interface CloudStatusRef {
  firebaseState: 'CONNECTED' | 'UNVERIFIED' | 'DISCONNECTED' | string;
  gatewayState: 'ONLINE' | 'OFFLINE' | string;
  bmsBleState: 'CONNECTED' | 'CONNECTING' | 'DISCONNECTED' | string;
}

interface ParameterStatusBadgeProps {
  status: ParamExecutionStatus;
  access: 'writable' | 'read_only' | 'unsupported' | 'unverified';
}

export const ParameterStatusBadge: React.FC<ParameterStatusBadgeProps> = ({
  status,
  access,
}) => {
  if (access === 'read_only') {
    return (
      <span className="inline-flex items-center gap-1 font-tech text-[10px] uppercase tracking-wider px-2 py-0.5 rounded-md border gp-border gp-inset gp-muted font-semibold">
        <Lock className="w-3 h-3" />
        Read-Only
      </span>
    );
  }

  if (access === 'unsupported') {
    return (
      <span className="inline-flex items-center gap-1 font-tech text-[10px] uppercase tracking-wider px-2 py-0.5 rounded-md border gp-border gp-inset gp-muted opacity-70 font-semibold">
        Unsupported
      </span>
    );
  }

  switch (status) {
    case 'writing':
      return (
        <span className="inline-flex items-center gap-1.5 font-tech text-[10px] uppercase tracking-wider px-2 py-0.5 rounded-md border gp-accent-soft font-bold">
          <Loader2 className="w-3 h-3 animate-spin" />
          Writing
        </span>
      );
    case 'verifying':
      return (
        <span className="inline-flex items-center gap-1.5 font-tech text-[10px] uppercase tracking-wider px-2 py-0.5 rounded-md border border-purple-500/45 bg-purple-500/12 text-purple-600 dark:text-purple-300 font-bold">
          <Loader2 className="w-3 h-3 animate-spin" />
          Verifying
        </span>
      );
    case 'verified':
      return (
        <span className="inline-flex items-center gap-1.5 font-tech text-[10px] uppercase tracking-wider px-2 py-0.5 rounded-md border border-emerald-500/50 bg-emerald-500/12 text-emerald-600 dark:text-emerald-300 font-bold shadow-[0_0_12px_-4px_rgba(16,185,129,0.65)]">
          <CheckCircle2 className="w-3 h-3" />
          Verified
        </span>
      );
    case 'failed':
      return (
        <span className="inline-flex items-center gap-1.5 font-tech text-[10px] uppercase tracking-wider px-2 py-0.5 rounded-md border border-rose-500/50 bg-rose-500/12 text-rose-600 dark:text-rose-300 font-bold">
          <XCircle className="w-3 h-3" />
          Failed
        </span>
      );
    case 'pending':
      return (
        <span className="inline-flex items-center gap-1.5 font-tech text-[10px] uppercase tracking-wider px-2 py-0.5 rounded-md border border-amber-500/55 bg-amber-500/14 text-amber-600 dark:text-amber-300 font-bold shadow-[0_0_12px_-4px_rgba(245,158,11,0.55)]">
          <Edit3 className="w-3 h-3" />
          Modified
        </span>
      );
    case 'editable':
    default:
      return (
        <span className="inline-flex items-center gap-1 font-tech text-[10px] uppercase tracking-wider px-2 py-0.5 rounded-md border gp-border gp-inset text-emerald-600 dark:text-emerald-400 font-semibold">
          Synced
        </span>
      );
  }
};

type SectionId =
  | 'battery_info'
  | 'cell_voltage'
  | 'charging_protection'
  | 'discharging_protection'
  | 'temperature_protection'
  | 'current_limits'
  | 'balancing'
  | 'mosfet_controls'
  | 'advanced'
  | 'readback_verification';

interface SectionDef {
  id: SectionId;
  code: string;
  title: string;
  subtitle: string;
  accent: string;
  icon: React.FC<{ className?: string; style?: React.CSSProperties }>;
  matchParam?: (p: BmsConfigParam) => boolean;
}

const CHARGING_IDS = new Set([
  'cont_charge_current',
  'charge_ocp_delay',
  'charge_ocp_recovery',
  'charge_otp',
  'charge_otp_recovery',
  'charge_utp',
  'charge_utp_recovery',
]);

const DISCHARGING_IDS = new Set([
  'cont_discharge_current',
  'discharge_ocp_delay',
  'discharge_ocp_recovery',
  'scp_delay',
  'scp_recovery_time',
  'discharge_otp',
  'discharge_otp_recovery',
  'discharge_utp',
  'discharge_utp_recovery',
]);

const SECTIONS: SectionDef[] = [
  {
    id: 'battery_info',
    code: '01',
    title: 'Battery & BMS Information',
    subtitle: 'Chemistry preset, series cell count, capacity rating & live hardware identity',
    accent: '#06B6D4',
    icon: Battery,
    matchParam: (p) => p.category === 'battery',
  },
  {
    id: 'cell_voltage',
    code: '02',
    title: 'Cell Voltage Protection',
    subtitle: 'Over-voltage, under-voltage, RCV/RFV, SOC calibration & power-off thresholds',
    accent: '#10B981',
    icon: Zap,
    matchParam: (p) => p.category === 'voltage_protection',
  },
  {
    id: 'charging_protection',
    code: '03',
    title: 'Charging Protection',
    subtitle: 'Charge over-current, delay/recovery timing & thermal charge cutoffs',
    accent: '#34D399',
    icon: ShieldCheck,
    matchParam: (p) => CHARGING_IDS.has(p.id),
  },
  {
    id: 'discharging_protection',
    code: '04',
    title: 'Discharging Protection',
    subtitle: 'Discharge over-current, short-circuit protection (SCP) & thermal load limits',
    accent: '#38BDF8',
    icon: ShieldAlert,
    matchParam: (p) => DISCHARGING_IDS.has(p.id),
  },
  {
    id: 'temperature_protection',
    code: '05',
    title: 'Temperature Protection',
    subtitle: 'Cell charge/discharge OTP/UTP & power MOSFET thermal shutdown thresholds',
    accent: '#F97316',
    icon: Thermometer,
    matchParam: (p) => p.category === 'temperature_protection',
  },
  {
    id: 'current_limits',
    code: '06',
    title: 'Current Limits',
    subtitle: 'Continuous amp caps, OCP trip delays & short-circuit recovery windows',
    accent: '#8B5CF6',
    icon: Gauge,
    matchParam: (p) => p.category === 'current_protection',
  },
  {
    id: 'balancing',
    code: '07',
    title: 'Balancing Configuration',
    subtitle: 'Active supercapacitor balancer switch, trigger delta & start voltage',
    accent: '#F59E0B',
    icon: Scale,
    matchParam: (p) => p.category === 'balancing',
  },
  {
    id: 'mosfet_controls',
    code: '08',
    title: 'MOSFET Controls',
    subtitle: 'Direct Charge/Discharge stage switches, emergency cutoff & BMS power actions',
    accent: '#EF4444',
    icon: Power,
  },
  {
    id: 'advanced',
    code: '09',
    title: 'Advanced JK BMS Settings',
    subtitle: 'Smart sleep, heating, display, UART1/CAN protocols, alarms & calibration',
    accent: '#A855F7',
    icon: Sliders,
    matchParam: (p) =>
      p.category === 'sleep_power' ||
      p.category === 'communication' ||
      p.category === 'alarms' ||
      p.category === 'advanced',
  },
  {
    id: 'readback_verification',
    code: '10',
    title: 'Configuration Readback & Verification',
    subtitle: 'Live pending edits, command ACK/readback log & snapshot backup restore',
    accent: '#14B8A6',
    icon: RefreshCw,
  },
];

function stepNumericValue(current: number, delta: number, min: number, max: number, step: number): number {
  const stepStr = step.toString();
  const decimals = stepStr.includes('.') ? stepStr.split('.')[1].length : 0;
  const raw = current + delta;
  const clamped = Math.max(min, Math.min(max, raw));
  return Number(clamped.toFixed(decimals));
}

interface ConfigCenterViewProps {
  params: BmsConfigParam[];
  connectionState: BleConnectionState;
  controlTransport?: 'local_ble' | 'firebase_gateway' | 'offline';
  gatewayDeviceId?: string | null;
  deviceInfo: BmsDeviceInfo | null;
  telemetry?: BmsTelemetry | null;
  cloudStatus?: CloudStatusRef;
  commandHistory?: CommandExecutionRecord[];
  backups: ConfigBackup[];
  pipelineDiagnostics?: PipelinePathDiagnostic[];
  health?: TelemetryHealthEvaluation;
  onProposeChange: (paramId: string, value: number | boolean | string) => void;
  onCommitParameter: (
    param: BmsConfigParam,
    nextValue: number | boolean | string,
    onProgress?: (status: any, note?: string) => void
  ) => Promise<{ ok: boolean; verified?: boolean; status?: string; message: string }>;
  onExecuteControl?: (
    action: ControlActionType
  ) => Promise<{ ok: boolean; verified?: boolean; status?: string; message: string } | void>;
  onCreateBackup: () => void;
  onRestoreBackup: (backup: ConfigBackup) => Promise<{ ok: boolean; message: string }>;
  onImportBackupJson: (rawJson: string) => Promise<{ ok: boolean; message: string }>;
  batteryAlarmSlot?: React.ReactNode;
  appearanceSlot?: React.ReactNode;
}

export const ConfigCenterView: React.FC<ConfigCenterViewProps> = ({
  params,
  connectionState,
  controlTransport,
  gatewayDeviceId,
  deviceInfo,
  telemetry = null,
  cloudStatus,
  commandHistory = [],
  backups,
  pipelineDiagnostics = [],
  health,
  onProposeChange,
  onCommitParameter,
  onExecuteControl,
  onCreateBackup,
  onRestoreBackup,
  onImportBackupJson,
  batteryAlarmSlot,
  appearanceSlot,
}) => {
  const [searchQuery, setSearchQuery] = useState('');
  const [openSections, setOpenSections] = useState<Record<SectionId, boolean>>({
    battery_info: true,
    cell_voltage: true,
    charging_protection: false,
    discharging_protection: false,
    temperature_protection: false,
    current_limits: false,
    balancing: true,
    mosfet_controls: true,
    advanced: false,
    readback_verification: true,
  });
  const [pendingConfirm, setPendingConfirm] = useState<{
    param: BmsConfigParam;
    validation: SafetyValidationResult;
  } | null>(null);
  const [controlConfirm, setControlConfirm] = useState<{
    action: ControlActionType;
    title: string;
    consequence: string;
    requirePhrase?: string;
  } | null>(null);
  const [typedPhrase, setTypedPhrase] = useState('');
  const [controlBusy, setControlBusy] = useState(false);
  const [savingId, setSavingId] = useState<string | null>(null);
  const [paramExecutionStates, setParamExecutionStates] = useState<
    Record<string, { state: ParamExecutionStatus; note?: string; verifiedAtIso?: string }>
  >({});
  const [feedbackBanner, setFeedbackBanner] = useState<{
    ok: boolean;
    verified?: boolean;
    message: string;
  } | null>(null);
  const [compareBackupId, setCompareBackupId] = useState<string | null>(null);

  const effectiveTransport =
    controlTransport ?? (connectionState === 'connected_verified' ? 'local_ble' : 'offline');
  const canWriteHardware = effectiveTransport !== 'offline';
  const canExecuteMosfet = Boolean(onExecuteControl) && telemetry !== null && canWriteHardware && !controlBusy;

  const dirtyParams = useMemo(
    () =>
      params.filter(
        (p) =>
          p.access !== 'read_only' &&
          p.access !== 'unsupported' &&
          p.proposedValue !== null &&
          p.proposedValue !== '' &&
          String(p.proposedValue) !== String(p.currentValue)
      ),
    [params]
  );

  const loadedCount = useMemo(
    () => params.filter((p) => p.currentValue !== null).length,
    [params]
  );

  const lastSuccessfulReadbackIso = useMemo(() => {
    const candidates: number[] = [];
    for (const p of params) {
      if (p.lastVerifiedIso) {
        const ms = Date.parse(p.lastVerifiedIso);
        if (!Number.isNaN(ms)) candidates.push(ms);
      }
    }
    for (const rec of Object.values(paramExecutionStates)) {
      if (rec.verifiedAtIso) {
        const ms = Date.parse(rec.verifiedAtIso);
        if (!Number.isNaN(ms)) candidates.push(ms);
      }
    }
    for (const cmd of commandHistory) {
      if (cmd.status === 'verified_readback' && cmd.completedAtIso) {
        const ms = Date.parse(cmd.completedAtIso);
        if (!Number.isNaN(ms)) candidates.push(ms);
      }
    }
    if (candidates.length === 0) return null;
    return new Date(Math.max(...candidates)).toISOString();
  }, [params, paramExecutionStates, commandHistory]);

  const queryLower = searchQuery.trim().toLowerCase();
  const isSearching = queryLower.length > 0;

  const toggleSection = (id: SectionId) => {
    setOpenSections((prev) => ({ ...prev, [id]: !prev[id] }));
  };

  const setAllSections = (open: boolean) => {
    const next = {} as Record<SectionId, boolean>;
    for (const s of SECTIONS) next[s.id] = open;
    setOpenSections(next);
  };

  const handleProposeWithStateReset = (paramId: string, value: number | boolean | string) => {
    setParamExecutionStates((prev) => {
      if (prev[paramId]) {
        const next = { ...prev };
        delete next[paramId];
        return next;
      }
      return prev;
    });
    onProposeChange(paramId, value);
  };

  const handleRevertParam = (param: BmsConfigParam) => {
    if (param.currentValue === null) return;
    handleProposeWithStateReset(param.id, param.currentValue);
  };

  const handleRequestSave = (param: BmsConfigParam) => {
    const proposed = param.proposedValue;
    if (proposed === null || proposed === '') return;

    if (!canWriteHardware) {
      setFeedbackBanner({
        ok: false,
        verified: false,
        message:
          'Hardware write unavailable: Android gateway or physical JK BMS Bluetooth link is offline. Connect in Gateway & Diagnostics before dispatching register commands.',
      });
      return;
    }

    const validation = validateParameterWrite(param, proposed, params);
    setPendingConfirm({ param, validation });
  };

  const handleConfirmSave = async () => {
    if (!pendingConfirm) return;
    const { param, validation } = pendingConfirm;
    if (!validation.valid || param.proposedValue === null) return;

    if (!canWriteHardware) {
      setFeedbackBanner({
        ok: false,
        verified: false,
        message: 'Cannot write to BMS: Gateway is offline or physical BLE link is not connected.',
      });
      setPendingConfirm(null);
      return;
    }

    setSavingId(param.id);
    setPendingConfirm(null);
    setParamExecutionStates((prev) => ({
      ...prev,
      [param.id]: { state: 'writing', note: 'Dispatching authenticated register write to gateway...' },
    }));

    try {
      const res = await onCommitParameter(
        param,
        param.proposedValue,
        (progressStatus: string, note?: string) => {
          if (progressStatus === 'acknowledged' || progressStatus === 'verifying') {
            setParamExecutionStates((prev) => ({
              ...prev,
              [param.id]: {
                state: 'verifying',
                note: note ?? 'Awaiting fresh physical read-back frame from JK BMS...',
              },
            }));
          } else if (progressStatus === 'failed' || progressStatus === 'rejected') {
            setParamExecutionStates((prev) => ({
              ...prev,
              [param.id]: {
                state: 'failed',
                note: note ?? 'Command execution failed on gateway or BMS.',
              },
            }));
          } else {
            setParamExecutionStates((prev) => ({
              ...prev,
              [param.id]: {
                state: 'writing',
                note: note ?? 'Writing register to physical BMS...',
              },
            }));
          }
        }
      );

      setSavingId(null);
      setFeedbackBanner(res);

      if (res.ok && res.verified) {
        setParamExecutionStates((prev) => ({
          ...prev,
          [param.id]: {
            state: 'verified',
            verifiedAtIso: new Date().toISOString(),
            note: res.message || 'Physical JK BMS read-back confirmed requested value.',
          },
        }));
      } else {
        setParamExecutionStates((prev) => ({
          ...prev,
          [param.id]: {
            state: 'failed',
            note: res.message || 'Verification failed: Fresh physical read-back was not confirmed.',
          },
        }));
      }
    } catch (err: unknown) {
      setSavingId(null);
      const errMsg = err instanceof Error ? err.message : String(err);
      setFeedbackBanner({
        ok: false,
        verified: false,
        message: `Command failed: ${errMsg}`,
      });
      setParamExecutionStates((prev) => ({
        ...prev,
        [param.id]: { state: 'failed', note: errMsg },
      }));
    }
  };

  const openControlConfirm = (
    action: ControlActionType,
    title: string,
    consequence: string,
    requirePhrase?: string
  ) => {
    setTypedPhrase('');
    setControlConfirm({ action, title, consequence, requirePhrase });
  };

  const handleConfirmControl = async () => {
    if (!controlConfirm || !onExecuteControl) return;
    if (controlConfirm.requirePhrase && typedPhrase !== controlConfirm.requirePhrase) return;
    const act = controlConfirm.action;
    setControlConfirm(null);
    setControlBusy(true);
    try {
      const res = await onExecuteControl(act);
      if (res) setFeedbackBanner(res);
    } finally {
      setControlBusy(false);
    }
  };

  const handleExportJson = () => {
    const chemistryParam = params.find((p) => p.id === 'battery_chemistry');
    const cellCountParam = params.find((p) => p.id === 'cell_count');
    const payload: ConfigBackup = {
      backupId: `bkp-${Date.now()}`,
      version: '1.0.0',
      createdAtIso: new Date().toISOString(),
      deviceId: deviceInfo?.deviceId ?? 'unknown',
      deviceModel: deviceInfo?.deviceName ?? 'JK-BMS',
      firmwareVersion: deviceInfo?.softwareVersion ?? 'unknown',
      chemistry: (chemistryParam?.currentValue as BatteryChemistry) || 'LFP',
      cellCount: Number(cellCountParam?.currentValue || 8),
      parameters: Object.fromEntries(
        params
          .filter((p) => p.currentValue !== null)
          .map((p) => [p.id, p.currentValue as number | boolean | string])
      ),
    };
    const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `gigapowerbms-config-${payload.deviceId}-${Date.now()}.json`;
    a.click();
    URL.revokeObjectURL(url);
  };

  const handleFileUpload = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const text = await file.text();
    const res = await onImportBackupJson(text);
    setFeedbackBanner(res);
    e.target.value = '';
  };

  const bmsBleState =
    effectiveTransport === 'local_ble'
      ? 'CONNECTED'
      : cloudStatus?.bmsBleState ?? (canWriteHardware ? 'CONNECTED' : 'DISCONNECTED');
  const gatewayState =
    effectiveTransport === 'local_ble'
      ? 'DIRECT BLE'
      : cloudStatus?.gatewayState ?? (canWriteHardware ? 'ONLINE' : 'OFFLINE');
  const firebaseState = cloudStatus?.firebaseState ?? '--';

  const comparedBackup = backups.find((b) => b.backupId === compareBackupId) ?? null;

  const renderParamCard = (param: BmsConfigParam) => {
    const isDirty =
      param.proposedValue !== null &&
      param.proposedValue !== '' &&
      String(param.proposedValue) !== String(param.currentValue);

    const override = paramExecutionStates[param.id];
    const paramState: ParamExecutionStatus = override
      ? override.state
      : isDirty
      ? 'pending'
      : 'editable';

    const isWritingOrVerifying =
      paramState === 'writing' || paramState === 'verifying' || savingId === param.id;
    const isReadOnlyOrUnsupported =
      param.access === 'read_only' || param.access === 'unsupported';

    const effectiveProposed =
      param.proposedValue !== null && param.proposedValue !== ''
        ? param.proposedValue
        : param.currentValue;

    const validation =
      isDirty && effectiveProposed !== null
        ? validateParameterWrite(param, effectiveProposed, params)
        : null;

    const activeVariant = deviceInfo?.protocolVariant === 'JK02_24S' ? 'JK02_24S' : 'JK02_32S';
    const regHex = resolveParamRegister(param, activeVariant);

    const cardStateClass =
      paramState === 'verified'
        ? 'gp-cfg-param-verified'
        : paramState === 'failed'
        ? 'gp-cfg-param-failed'
        : isDirty
        ? 'gp-cfg-param-dirty'
        : '';

    const numericVal =
      param.proposedValue !== null && param.proposedValue !== ''
        ? Number(param.proposedValue)
        : param.currentValue !== null
        ? Number(param.currentValue)
        : NaN;

    const hasNumeric = Number.isFinite(numericVal);
    const stepSize = param.step > 0 ? param.step : 1;

    return (
      <div
        key={param.id}
        className={`gp-cfg-param-card border rounded-xl p-4 flex flex-col justify-between gap-3.5 ${cardStateClass}`}
      >
        {/* Header Row */}
        <div className="space-y-1.5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h4 className="font-tech text-[14px] font-bold tracking-wide leading-tight">
              {param.name}
            </h4>
            <div className="flex items-center gap-1.5 shrink-0">
              {regHex && (
                <span className="font-mono text-[10px] px-1.5 py-0.5 rounded border gp-border gp-surface gp-muted">
                  {regHex}·{param.dataLength ?? 4}B
                </span>
              )}
              <ParameterStatusBadge status={paramState} access={param.access} />
            </div>
          </div>
          <p className="text-[11px] gp-muted leading-snug">{param.description}</p>
        </div>

        {/* Original BMS vs Proposed Digital Display */}
        <div className="grid grid-cols-1 sm:grid-cols-[120px_1fr] gap-2.5 items-stretch">
          <div className="rounded-lg border gp-border gp-surface px-3 py-2 flex flex-col justify-center">
            <span className="font-tech text-[9px] uppercase tracking-[0.12em] gp-muted">
              Original BMS
            </span>
            <div className="font-mono text-base font-extrabold tabular-nums mt-0.5 truncate">
              {param.currentValue === null ? '--' : String(param.currentValue)}
              {param.currentValue !== null && param.unit !== 'State' && param.unit !== 'Preset' && (
                <span className="ml-1 text-[10px] font-medium gp-muted">{param.unit}</span>
              )}
            </div>
          </div>

          {/* Interactive Control Slot */}
          <div className="rounded-lg border gp-border gp-surface px-3 py-2 flex flex-col justify-center gap-1">
            <span className="font-tech text-[9px] uppercase tracking-[0.12em] flex items-center justify-between">
              <span className={isDirty ? 'text-amber-500 font-bold' : 'gp-muted'}>
                {isReadOnlyOrUnsupported ? 'Locked Value' : isDirty ? 'Proposed Change' : 'Set Value'}
              </span>
              {param.dataType === 'number' && !isReadOnlyOrUnsupported && (
                <span className="font-mono text-[9px] gp-muted">
                  {param.minAllowed}–{param.maxAllowed} {param.unit}
                </span>
              )}
            </span>

            {isReadOnlyOrUnsupported ? (
              <div className="font-mono text-base font-bold gp-muted flex items-center gap-1.5">
                <Lock className="w-3.5 h-3.5 shrink-0" />
                <span className="truncate">
                  {param.currentValue === null ? '--' : String(param.currentValue)}
                </span>
              </div>
            ) : param.dataType === 'boolean' ? (
              <button
                type="button"
                disabled={isWritingOrVerifying}
                onClick={() => {
                  const cur =
                    param.proposedValue !== null
                      ? Boolean(param.proposedValue)
                      : param.currentValue !== null
                      ? Boolean(param.currentValue)
                      : false;
                  handleProposeWithStateReset(param.id, !cur);
                }}
                className={`gp-cfg-btn rounded-lg px-3 py-1.5 font-tech text-xs font-bold uppercase tracking-wider cursor-pointer flex items-center justify-between ${
                  Boolean(param.proposedValue ?? param.currentValue)
                    ? '!border-emerald-500/60 text-emerald-600 dark:text-emerald-300'
                    : 'gp-muted'
                }`}
              >
                <span>
                  {param.proposedValue === null && param.currentValue === null
                    ? 'Toggle'
                    : Boolean(param.proposedValue ?? param.currentValue)
                    ? 'ON · ENABLED'
                    : 'OFF · DISABLED'}
                </span>
                <span
                  className={`w-2.5 h-2.5 rounded-full ${
                    Boolean(param.proposedValue ?? param.currentValue)
                      ? 'bg-emerald-400 shadow-[0_0_8px_#34D399]'
                      : 'bg-slate-500/60'
                  }`}
                />
              </button>
            ) : param.dataType === 'enum' && param.enumOptions ? (
              <select
                disabled={isWritingOrVerifying}
                value={
                  param.proposedValue !== null
                    ? String(param.proposedValue)
                    : param.currentValue !== null
                    ? String(param.currentValue)
                    : ''
                }
                onChange={(e) => handleProposeWithStateReset(param.id, e.target.value)}
                className="gp-cfg-input w-full rounded-lg px-2.5 py-1.5 font-mono text-xs font-semibold cursor-pointer disabled:opacity-50"
              >
                {param.proposedValue === null && param.currentValue === null && (
                  <option value="">Select option...</option>
                )}
                {param.enumOptions.map((opt) => (
                  <option key={opt} value={opt}>
                    {opt}
                  </option>
                ))}
              </select>
            ) : (
              <div className="flex items-center gap-1.5">
                <button
                  type="button"
                  aria-label={`Decrease ${param.name}`}
                  disabled={isWritingOrVerifying || (hasNumeric && numericVal <= param.minAllowed)}
                  onClick={() => {
                    const base = hasNumeric ? numericVal : param.minAllowed;
                    handleProposeWithStateReset(
                      param.id,
                      stepNumericValue(base, -stepSize, param.minAllowed, param.maxAllowed, stepSize)
                    );
                  }}
                  className="gp-cfg-stepper w-8 h-8 rounded-lg inline-flex items-center justify-center shrink-0 cursor-pointer"
                >
                  <Minus className="w-3.5 h-3.5" />
                </button>
                <div className="relative flex-1 min-w-0">
                  <input
                    type="number"
                    disabled={isWritingOrVerifying}
                    min={param.minAllowed}
                    max={param.maxAllowed}
                    step={param.step}
                    placeholder={param.currentValue !== null ? String(param.currentValue) : '--'}
                    value={
                      param.proposedValue !== null && param.proposedValue !== ''
                        ? Number(param.proposedValue)
                        : param.currentValue !== null
                        ? Number(param.currentValue)
                        : ''
                    }
                    onChange={(e) =>
                      handleProposeWithStateReset(
                        param.id,
                        e.target.value === '' ? '' : Number(e.target.value)
                      )
                    }
                    className={`gp-cfg-input w-full h-8 px-2.5 pr-9 rounded-lg font-mono text-base font-extrabold text-right tabular-nums disabled:opacity-50 ${
                      isDirty ? 'text-amber-500 dark:text-amber-300' : ''
                    }`}
                  />
                  <span className="pointer-events-none absolute right-2.5 top-1/2 -translate-y-1/2 font-mono text-[10px] font-bold gp-muted">
                    {param.unit}
                  </span>
                </div>
                <button
                  type="button"
                  aria-label={`Increase ${param.name}`}
                  disabled={isWritingOrVerifying || (hasNumeric && numericVal >= param.maxAllowed)}
                  onClick={() => {
                    const base = hasNumeric ? numericVal : param.minAllowed;
                    handleProposeWithStateReset(
                      param.id,
                      stepNumericValue(base, stepSize, param.minAllowed, param.maxAllowed, stepSize)
                    );
                  }}
                  className="gp-cfg-stepper w-8 h-8 rounded-lg inline-flex items-center justify-center shrink-0 cursor-pointer"
                >
                  <Plus className="w-3.5 h-3.5" />
                </button>
              </div>
            )}
          </div>
        </div>

        {/* Inline Validation / Verification Note */}
        {validation && (validation.conflicts.length > 0 || validation.severity === 'warning') && (
          <div
            className={`rounded-lg border px-2.5 py-1.5 text-[11px] font-mono ${
              validation.valid
                ? 'border-amber-500/40 bg-amber-500/10 text-amber-600 dark:text-amber-300'
                : 'border-rose-500/45 bg-rose-500/10 text-rose-600 dark:text-rose-300'
            }`}
          >
            {[...validation.conflicts, ...validation.messages].join(' ')}
          </div>
        )}

        {override?.note && (
          <div
            className={`text-[11px] font-mono flex items-center gap-1.5 ${
              paramState === 'verified'
                ? 'text-emerald-600 dark:text-emerald-300'
                : paramState === 'failed'
                ? 'text-rose-600 dark:text-rose-300'
                : 'gp-accent-text'
            }`}
          >
            {paramState === 'writing' || paramState === 'verifying' ? (
              <Loader2 className="w-3.5 h-3.5 animate-spin shrink-0" />
            ) : paramState === 'verified' ? (
              <CheckCircle2 className="w-3.5 h-3.5 shrink-0" />
            ) : (
              <AlertTriangle className="w-3.5 h-3.5 shrink-0" />
            )}
            <span className="truncate" title={override.note}>
              {override.note}
            </span>
          </div>
        )}

        {/* Footer Action Bar */}
        {!isReadOnlyOrUnsupported && (
          <div className="flex items-center justify-between gap-2 pt-1.5 border-t gp-border">
            <span className="text-[10px] font-mono gp-muted truncate">
              {param.lastVerifiedIso
                ? `Readback ${new Date(param.lastVerifiedIso).toLocaleTimeString()}`
                : 'Awaiting readback'}
            </span>
            <div className="flex items-center gap-1.5 shrink-0">
              {isDirty && !isWritingOrVerifying && (
                <button
                  type="button"
                  onClick={() => handleRevertParam(param)}
                  className="gp-cfg-btn rounded-lg px-2.5 py-1.5 font-tech text-[11px] font-semibold inline-flex items-center gap-1 cursor-pointer"
                >
                  <RotateCcw className="w-3 h-3" />
                  Revert
                </button>
              )}
              <button
                type="button"
                disabled={
                  isWritingOrVerifying ||
                  !isDirty ||
                  (validation !== null && !validation.valid)
                }
                onClick={() => handleRequestSave(param)}
                className={`rounded-lg px-3.5 py-1.5 font-tech text-[11px] font-bold uppercase tracking-wider inline-flex items-center gap-1.5 whitespace-nowrap ${
                  isDirty && (validation === null || validation.valid)
                    ? 'gp-cfg-btn-primary cursor-pointer'
                    : 'gp-cfg-btn'
                }`}
              >
                {isWritingOrVerifying ? (
                  <>
                    <Loader2 className="w-3 h-3 animate-spin" />
                    {paramState === 'verifying' ? 'Verifying...' : 'Writing...'}
                  </>
                ) : (
                  <>
                    <ShieldCheck className="w-3 h-3" />
                    Save &amp; Verify
                  </>
                )}
              </button>
            </div>
          </div>
        )}
      </div>
    );
  };

  const renderMosfetControlsPanel = () => {
    const controlsAvailable = Boolean(onExecuteControl) && canWriteHardware && telemetry !== null;
    return (
      <div className="space-y-4">
        {!controlsAvailable && (
          <div className="rounded-xl border border-amber-500/40 bg-amber-500/10 p-3.5 text-xs font-mono text-amber-700 dark:text-amber-300 flex items-center gap-2.5">
            <ShieldAlert className="w-4 h-4 shrink-0" />
            <span>
              {!onExecuteControl
                ? 'Use the Controls tab to switch hardware MOSFET stages.'
                : !canWriteHardware
                ? 'Gateway / BLE offline — Physical MOSFET switching disabled until live link is restored.'
                : 'Waiting for live JK BMS telemetry frame before arming MOSFET switches.'}
            </span>
          </div>
        )}

        <div className="grid grid-cols-1 md:grid-cols-3 gap-3.5">
          {/* Charging MOSFET */}
          <div className="gp-cfg-param-card border rounded-xl p-4 space-y-3">
            <div className="flex items-center justify-between">
              <div>
                <div className="font-tech text-sm font-bold uppercase tracking-wide">
                  Charging MOSFET
                </div>
                <div className="font-mono text-[10px] gp-muted">REG 0x1D</div>
              </div>
              <span
                className={`font-mono text-xs font-extrabold px-2 py-0.5 rounded-md border ${
                  !telemetry
                    ? 'gp-border gp-muted'
                    : telemetry.chargeMosfetOn
                    ? 'border-emerald-500/50 bg-emerald-500/15 text-emerald-500 shadow-[0_0_12px_-4px_rgba(16,185,129,0.7)]'
                    : 'border-rose-500/50 bg-rose-500/15 text-rose-500'
                }`}
              >
                {telemetry ? (telemetry.chargeMosfetOn ? 'ON' : 'OFF') : '--'}
              </span>
            </div>
            <p className="text-[11px] gp-muted">
              Isolates charge input path only; discharge bus and BMS stay online.
            </p>
            <button
              type="button"
              disabled={!canExecuteMosfet}
              onClick={() =>
                openControlConfirm(
                  'toggle_charge',
                  `${telemetry?.chargeMosfetOn ? 'Disable' : 'Enable'} Charging MOSFET`,
                  telemetry?.chargeMosfetOn
                    ? 'Charger / solar current into the battery pack will stop immediately.'
                    : 'Charging MOSFET will close, permitting charge current when no faults are active.'
                )
              }
              className="gp-cfg-btn w-full py-2 rounded-xl font-tech text-xs font-bold uppercase tracking-wider cursor-pointer"
            >
              {telemetry
                ? telemetry.chargeMosfetOn
                  ? 'Disable Charge Stage'
                  : 'Enable Charge Stage'
                : 'Charge Unavailable'}
            </button>
          </div>

          {/* Discharging MOSFET */}
          <div className="gp-cfg-param-card border rounded-xl p-4 space-y-3">
            <div className="flex items-center justify-between">
              <div>
                <div className="font-tech text-sm font-bold uppercase tracking-wide">
                  Discharging MOSFET
                </div>
                <div className="font-mono text-[10px] gp-muted">REG 0x1E</div>
              </div>
              <span
                className={`font-mono text-xs font-extrabold px-2 py-0.5 rounded-md border ${
                  !telemetry
                    ? 'gp-border gp-muted'
                    : telemetry.dischargeMosfetOn
                    ? 'border-cyan-500/50 bg-cyan-500/15 gp-accent-text shadow-[0_0_12px_-4px_rgba(6,182,212,0.7)]'
                    : 'border-rose-500/50 bg-rose-500/15 text-rose-500'
                }`}
              >
                {telemetry ? (telemetry.dischargeMosfetOn ? 'ON' : 'OFF') : '--'}
              </span>
            </div>
            <p className="text-[11px] gp-muted">
              Disconnects inverter and DC loads from pack terminals immediately.
            </p>
            <button
              type="button"
              disabled={!canExecuteMosfet}
              onClick={() =>
                openControlConfirm(
                  'toggle_discharge',
                  `${telemetry?.dischargeMosfetOn ? 'Disable' : 'Enable'} Discharging MOSFET`,
                  telemetry?.dischargeMosfetOn
                    ? 'All inverter and DC load power from this battery bank will disconnect immediately.'
                    : 'Discharging MOSFET will close, restoring power to connected loads.'
                )
              }
              className="gp-cfg-btn w-full py-2 rounded-xl font-tech text-xs font-bold uppercase tracking-wider cursor-pointer"
            >
              {telemetry
                ? telemetry.dischargeMosfetOn
                  ? 'Disable Discharge Stage'
                  : 'Enable Discharge Stage'
                : 'Discharge Unavailable'}
            </button>
          </div>

          {/* Active Balancer */}
          <div className="gp-cfg-param-card border rounded-xl p-4 space-y-3">
            <div className="flex items-center justify-between">
              <div>
                <div className="font-tech text-sm font-bold uppercase tracking-wide">
                  Active Balancer
                </div>
                <div className="font-mono text-[10px] gp-muted">REG 0x1F</div>
              </div>
              <span
                className={`font-mono text-xs font-extrabold px-2 py-0.5 rounded-md border ${
                  !telemetry
                    ? 'gp-border gp-muted'
                    : telemetry.balancerEnabled
                    ? 'border-amber-500/50 bg-amber-500/15 text-amber-500 shadow-[0_0_12px_-4px_rgba(245,158,11,0.7)]'
                    : 'gp-border gp-muted'
                }`}
              >
                {telemetry ? (telemetry.balancerEnabled ? 'ON' : 'OFF') : '--'}
              </span>
            </div>
            <p className="text-[11px] gp-muted">
              Enables or pauses active supercapacitor charge equalization across cells.
            </p>
            <button
              type="button"
              disabled={!canExecuteMosfet}
              onClick={() =>
                openControlConfirm(
                  'toggle_balancer',
                  `${telemetry?.balancerEnabled ? 'Disable' : 'Enable'} Active Balancer`,
                  telemetry?.balancerEnabled
                    ? 'Active cell-to-cell balancing will pause until re-enabled.'
                    : 'Active balancing will run whenever cell voltage exceeds start threshold and delta trigger.'
                )
              }
              className="gp-cfg-btn w-full py-2 rounded-xl font-tech text-xs font-bold uppercase tracking-wider cursor-pointer"
            >
              {telemetry
                ? telemetry.balancerEnabled
                  ? 'Pause Balancer'
                  : 'Arm Balancer'
                : 'Balancer Unavailable'}
            </button>
          </div>
        </div>

        {/* High-Risk Hardware Actions */}
        <div className="grid grid-cols-1 md:grid-cols-3 gap-3">
          <button
            type="button"
            disabled={!canExecuteMosfet}
            onClick={() =>
              openControlConfirm(
                'emergency_cutoff',
                'Emergency MOSFET Cutoff',
                'Immediately disables BOTH Charging and Discharging MOSFETs while keeping BMS telemetry alive.'
              )
            }
            className="gp-cfg-btn-danger rounded-xl py-2.5 px-4 font-tech text-xs font-bold uppercase tracking-wider inline-flex items-center justify-center gap-2 cursor-pointer"
          >
            <AlertOctagon className="w-4 h-4 shrink-0" />
            Emergency Cutoff
          </button>

          <button
            type="button"
            disabled={!canExecuteMosfet}
            onClick={() =>
              openControlConfirm(
                'restart_bms',
                'BMS Firmware Warm Restart',
                'Reboots the JK BMS microcontroller. BLE telemetry will drop briefly and reconnect.'
              )
            }
            className="gp-cfg-btn-warning rounded-xl py-2.5 px-4 font-tech text-xs font-bold uppercase tracking-wider inline-flex items-center justify-center gap-2 text-amber-700 dark:text-amber-300 cursor-pointer"
          >
            <RefreshCw className={`w-4 h-4 shrink-0 ${controlBusy ? 'animate-spin' : ''}`} />
            Restart BMS MCU
          </button>

          <button
            type="button"
            disabled={!canExecuteMosfet}
            onClick={() =>
              openControlConfirm(
                'power_off_bms',
                'Complete BMS Power-Off (Deep Shutdown)',
                'Powers down the BMS electronics and Bluetooth radio completely. Physical button press or charger wake pulse is required to power back on.',
                'POWER OFF'
              )
            }
            className="gp-cfg-btn rounded-xl py-2.5 px-4 font-tech text-xs font-bold uppercase tracking-wider inline-flex items-center justify-center gap-2 border-rose-500/50 text-rose-600 dark:text-rose-300 cursor-pointer"
          >
            <Power className="w-4 h-4 shrink-0" />
            Deep Power-Off
          </button>
        </div>
      </div>
    );
  };

  const renderReadbackPanel = () => (
    <div className="space-y-4">
      {/* Unsaved Changes Review */}
      <div className="gp-cfg-param-card border rounded-xl p-4 space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="font-tech text-sm font-bold uppercase tracking-wide flex items-center gap-2">
            <Edit3 className="w-4 h-4 text-amber-500" />
            Pending Unsaved Modifications ({dirtyParams.length})
          </div>
          {dirtyParams.length > 0 && (
            <button
              type="button"
              onClick={() => dirtyParams.forEach((p) => handleRevertParam(p))}
              className="gp-cfg-btn rounded-lg px-2.5 py-1 font-tech text-[11px] font-semibold inline-flex items-center gap-1 cursor-pointer"
            >
              <RotateCcw className="w-3 h-3" />
              Revert All
            </button>
          )}
        </div>
        {dirtyParams.length === 0 ? (
          <p className="text-xs font-mono gp-muted">
            All parameters currently match their synced hardware values.
          </p>
        ) : (
          <div className="divide-y divide-[var(--gp-border)] text-xs font-mono">
            {dirtyParams.map((p) => (
              <div key={p.id} className="py-2 flex flex-wrap items-center justify-between gap-2">
                <span className="font-semibold">{p.name}</span>
                <div className="flex items-center gap-3">
                  <span className="gp-muted">
                    {p.currentValue === null ? '--' : String(p.currentValue)} →{' '}
                    <strong className="text-amber-500">{String(p.proposedValue)}</strong> {p.unit}
                  </span>
                  <button
                    type="button"
                    onClick={() => handleRequestSave(p)}
                    className="gp-cfg-btn-primary rounded-lg px-2.5 py-1 font-tech text-[10px] font-bold uppercase tracking-wider cursor-pointer"
                  >
                    Write
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* Recent Command Readback Log */}
      <div className="gp-cfg-param-card border rounded-xl p-4 space-y-3">
        <div className="font-tech text-sm font-bold uppercase tracking-wide flex items-center gap-2">
          <Activity className="w-4 h-4 text-emerald-500" />
          Recent Readback Verification Log
        </div>
        {commandHistory.length === 0 ? (
          <p className="text-xs font-mono gp-muted">
            No register write or readback commands recorded yet in this session.
          </p>
        ) : (
          <div className="divide-y divide-[var(--gp-border)] text-xs font-mono max-h-60 overflow-y-auto">
            {commandHistory.slice(0, 10).map((cmd) => (
              <div key={cmd.commandId} className="py-2 flex items-center justify-between gap-3">
                <div className="min-w-0">
                  <div className="font-semibold truncate">
                    {cmd.targetName}: {cmd.previousValue} → {cmd.requestedValue}
                  </div>
                  <div className="text-[10px] gp-muted">
                    ID {cmd.commandId} · {new Date(cmd.createdAtIso).toLocaleTimeString()}
                  </div>
                </div>
                <span
                  className={`shrink-0 font-bold text-[10px] uppercase tracking-wider px-2 py-0.5 rounded border ${
                    cmd.status === 'verified_readback'
                      ? 'border-emerald-500/45 bg-emerald-500/12 text-emerald-500'
                      : cmd.status === 'failed_offline' || cmd.status === 'rejected' || cmd.status === 'expired'
                      ? 'border-rose-500/45 bg-rose-500/12 text-rose-500'
                      : 'border-amber-500/45 bg-amber-500/12 text-amber-500'
                  }`}
                >
                  {cmd.status === 'verified_readback' ? 'Verified' : cmd.status.replace('_', ' ')}
                </span>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* Snapshot Backups & JSON Import/Export */}
      <div className="gp-cfg-param-card border rounded-xl p-4 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-2.5">
          <div>
            <div className="font-tech text-sm font-bold uppercase tracking-wide flex items-center gap-2">
              <History className="w-4 h-4 gp-accent-text" />
              Configuration Snapshots ({backups.length})
            </div>
            <p className="text-[11px] gp-muted mt-0.5">
              Save, compare, export or model-validate restore snapshots of genuine BMS values.
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={onCreateBackup}
              className="gp-cfg-btn rounded-xl px-3 py-1.5 font-tech text-xs font-semibold inline-flex items-center gap-1.5 cursor-pointer"
            >
              <History className="w-3.5 h-3.5" />
              Snapshot
            </button>
            <button
              type="button"
              onClick={handleExportJson}
              className="gp-cfg-btn rounded-xl px-3 py-1.5 font-tech text-xs font-semibold inline-flex items-center gap-1.5 cursor-pointer"
            >
              <Download className="w-3.5 h-3.5" />
              Export JSON
            </button>
            <label className="gp-cfg-btn rounded-xl px-3 py-1.5 font-tech text-xs font-semibold inline-flex items-center gap-1.5 cursor-pointer">
              <Upload className="w-3.5 h-3.5" />
              Import JSON
              <input type="file" accept="application/json" className="hidden" onChange={handleFileUpload} />
            </label>
          </div>
        </div>

        {backups.length > 0 && (
          <div className="divide-y divide-[var(--gp-border)]">
            {backups.map((b) => (
              <div key={b.backupId} className="py-2.5 flex flex-wrap items-center justify-between gap-2 text-xs">
                <div>
                  <div className="font-mono font-semibold">
                    {b.deviceModel} · {b.chemistry} · {b.cellCount}S
                  </div>
                  <div className="text-[11px] gp-muted">
                    Saved {new Date(b.createdAtIso).toLocaleString()} · FW {b.firmwareVersion}
                  </div>
                </div>
                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    onClick={() =>
                      setCompareBackupId((cur) => (cur === b.backupId ? null : b.backupId))
                    }
                    className="gp-cfg-btn rounded-lg px-2.5 py-1 font-tech text-[11px] font-semibold cursor-pointer"
                  >
                    {compareBackupId === b.backupId ? 'Hide Diff' : 'Compare'}
                  </button>
                  <button
                    type="button"
                    onClick={async () => {
                      const res = await onRestoreBackup(b);
                      setFeedbackBanner(res);
                    }}
                    className="gp-cfg-btn-primary rounded-lg px-3 py-1 font-tech text-[11px] font-bold uppercase tracking-wider cursor-pointer"
                  >
                    Restore
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}

        {comparedBackup && (
          <div className="gp-inset border gp-border rounded-xl p-3 text-xs font-mono space-y-1">
            <div className="font-bold mb-1.5">Diff vs Current Hardware Values:</div>
            {params
              .filter(
                (p) =>
                  comparedBackup.parameters[p.id] !== undefined &&
                  String(comparedBackup.parameters[p.id]) !== String(p.currentValue)
              )
              .map((p) => (
                <div key={p.id} className="flex justify-between gap-4">
                  <span className="gp-muted">{p.name}</span>
                  <span>
                    {p.currentValue === null ? '--' : String(p.currentValue)} →{' '}
                    <strong className="gp-accent-text">{String(comparedBackup.parameters[p.id])}</strong>
                  </span>
                </div>
              ))}
          </div>
        )}
      </div>
    </div>
  );

  return (
    <div className="space-y-5">
      {/* Futuristic Command Center Header & 6-Tile Live Status Deck */}
      <section className="gp-hero-stage border rounded-2xl p-5 sm:p-6 space-y-5 relative overflow-hidden">
        <div aria-hidden="true" className="pointer-events-none absolute inset-0 gp-telemetry-grid opacity-45" />
        {/* Subtle controlled laser scan beam along top edge */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute top-0 inset-x-0 h-[2px] overflow-hidden"
        >
          <div
            className="w-1/2 h-full gp-cfg-scanline"
            style={{
              background: 'linear-gradient(90deg, transparent, var(--gp-accent), var(--gp-accent-2), transparent)',
            }}
          />
        </div>

        <div className="relative z-10 flex flex-wrap items-start justify-between gap-4">
          <div className="space-y-1">
            <div className="inline-flex items-center gap-2 font-tech text-[11px] font-bold uppercase tracking-[0.18em] gp-accent-text">
              <Settings2 className="w-3.5 h-3.5" />
              <span>JK BMS Register &amp; Hardware Control Deck</span>
            </div>
            <h1 className="font-display-tech text-xl sm:text-2xl font-bold tracking-wide">
              Configuration Command Center
            </h1>
            <p className="text-xs gp-muted max-w-2xl">
              Every setting validates safety limits, dispatches an authenticated JK BMS register write, and reports verified success strictly after physical readback confirmation.
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={() => setAllSections(true)}
              className="gp-cfg-btn rounded-xl px-3 py-1.5 font-tech text-xs font-semibold uppercase tracking-wider cursor-pointer"
            >
              Expand All
            </button>
            <button
              type="button"
              onClick={() => setAllSections(false)}
              className="gp-cfg-btn rounded-xl px-3 py-1.5 font-tech text-xs font-semibold uppercase tracking-wider cursor-pointer"
            >
              Collapse All
            </button>
          </div>
        </div>

        {/* 6 Live Configuration Status Tiles */}
        <div className="relative z-10 grid grid-cols-2 md:grid-cols-3 xl:grid-cols-6 gap-2.5">
          <div className="gp-cfg-param-card border rounded-xl px-3 py-2.5">
            <div className="font-tech text-[10px] uppercase tracking-wider gp-muted flex items-center gap-1">
              <Battery className="w-3 h-3 text-cyan-500" />
              Physical BMS
            </div>
            <div
              className={`mt-1 font-mono text-xs font-extrabold ${
                bmsBleState === 'CONNECTED'
                  ? 'text-emerald-500'
                  : bmsBleState === 'CONNECTING'
                  ? 'text-amber-500'
                  : 'text-rose-500'
              }`}
            >
              {bmsBleState}
            </div>
          </div>

          <div className="gp-cfg-param-card border rounded-xl px-3 py-2.5">
            <div className="font-tech text-[10px] uppercase tracking-wider gp-muted flex items-center gap-1">
              <Cpu className="w-3 h-3 text-emerald-500" />
              Gateway Link
            </div>
            <div
              className={`mt-1 font-mono text-xs font-extrabold ${
                gatewayState === 'ONLINE' || gatewayState === 'DIRECT BLE'
                  ? 'text-emerald-500'
                  : 'text-rose-500'
              }`}
            >
              {gatewayState}
            </div>
          </div>

          <div className="gp-cfg-param-card border rounded-xl px-3 py-2.5">
            <div className="font-tech text-[10px] uppercase tracking-wider gp-muted flex items-center gap-1">
              <Wifi className="w-3 h-3 gp-accent-text" />
              Firebase Sync
            </div>
            <div
              className={`mt-1 font-mono text-xs font-extrabold ${
                firebaseState === 'CONNECTED'
                  ? 'text-emerald-500'
                  : firebaseState === 'UNVERIFIED'
                  ? 'text-amber-500'
                  : firebaseState === 'DISCONNECTED'
                  ? 'text-rose-500'
                  : 'gp-muted'
              }`}
            >
              {firebaseState}
            </div>
          </div>

          <div className="gp-cfg-param-card border rounded-xl px-3 py-2.5">
            <div className="font-tech text-[10px] uppercase tracking-wider gp-muted flex items-center gap-1">
              <ShieldCheck className="w-3 h-3 gp-accent-text" />
              Read / Write
            </div>
            <div
              className={`mt-1 font-mono text-xs font-extrabold ${
                canWriteHardware ? 'text-emerald-500' : 'text-amber-500'
              }`}
            >
              {canWriteHardware ? 'ARMED (R/W)' : 'READ-ONLY'}
            </div>
          </div>

          <div className="gp-cfg-param-card border rounded-xl px-3 py-2.5">
            <div className="font-tech text-[10px] uppercase tracking-wider gp-muted flex items-center gap-1">
              <RefreshCw className="w-3 h-3 text-teal-500" />
              Last Readback
            </div>
            <div className="mt-1 font-mono text-xs font-extrabold tabular-nums truncate">
              {lastSuccessfulReadbackIso
                ? new Date(lastSuccessfulReadbackIso).toLocaleTimeString()
                : `${loadedCount}/${params.length} synced`}
            </div>
          </div>

          <div
            className={`gp-cfg-param-card border rounded-xl px-3 py-2.5 ${
              dirtyParams.length > 0 ? 'gp-cfg-param-dirty' : ''
            }`}
          >
            <div className="font-tech text-[10px] uppercase tracking-wider gp-muted flex items-center gap-1">
              <Edit3 className="w-3 h-3 text-amber-500" />
              Pending Changes
            </div>
            <div
              className={`mt-1 font-mono text-xs font-extrabold tabular-nums ${
                dirtyParams.length > 0 ? 'text-amber-500' : 'gp-muted'
              }`}
            >
              {dirtyParams.length} {dirtyParams.length === 1 ? 'modified' : 'unsaved'}
            </div>
          </div>
        </div>
      </section>

      {/* Hardware Offline Warning Banner */}
      {!canWriteHardware && (
        <div className="border border-amber-500/45 bg-amber-500/10 rounded-2xl p-4 text-xs text-amber-800 dark:text-amber-300 flex items-center gap-3">
          <ShieldAlert className="w-4 h-4 shrink-0" />
          <span className="font-mono">
            Hardware control unavailable: Android gateway or physical JK BMS BLE link is offline. You may inspect values and stage changes, but physical writes require an active authenticated gateway connection.
          </span>
        </div>
      )}

      {/* Command Execution Feedback Banner */}
      {feedbackBanner && (
        <div
          className={`border rounded-2xl p-4 text-xs font-mono flex items-center justify-between gap-3 ${
            feedbackBanner.ok && feedbackBanner.verified
              ? 'border-emerald-500/50 bg-emerald-500/12 text-emerald-700 dark:text-emerald-300 shadow-[0_0_24px_-12px_rgba(16,185,129,0.7)]'
              : feedbackBanner.ok
              ? 'border-amber-500/45 bg-amber-500/10 text-amber-700 dark:text-amber-300'
              : 'border-rose-500/50 bg-rose-500/12 text-rose-700 dark:text-rose-300'
          }`}
        >
          <div className="flex items-center gap-2">
            {feedbackBanner.ok && feedbackBanner.verified ? (
              <CheckCircle2 className="w-4 h-4 shrink-0" />
            ) : (
              <AlertTriangle className="w-4 h-4 shrink-0" />
            )}
            <span>{feedbackBanner.message}</span>
          </div>
          <button
            type="button"
            onClick={() => setFeedbackBanner(null)}
            className="underline shrink-0 cursor-pointer font-tech uppercase tracking-wider text-[11px]"
          >
            Dismiss
          </button>
        </div>
      )}

      {params.filter((p) => p.currentValue !== null).length === 0 &&
        (() => {
          const configDiagnostics = pipelineDiagnostics.filter(
            (d) =>
              d.key.includes('configuration_active') ||
              d.key.includes('device_doc') ||
              d.key.includes('device_meta')
          );
          if (configDiagnostics.length === 0) return null;
          return (
            <PipelineDiagnosticsPanel
              compact
              title="BMS Configuration Sync Diagnostics (configuration/active)"
              deviceId={gatewayDeviceId || deviceInfo?.deviceId || ''}
              diagnostics={configDiagnostics}
              health={
                health ?? {
                  status: 'WAITING',
                  ageMs: null,
                  ageSeconds: null,
                  isLive: false,
                }
              }
            />
          );
        })()}

      {/* Search Filter Bar */}
      <div className="gp-cfg-panel border rounded-2xl p-3.5 flex flex-wrap items-center justify-between gap-3">
        <div className="relative flex-1 min-w-[220px] max-w-md">
          <Search className="w-4 h-4 absolute left-3 top-1/2 -translate-y-1/2 gp-accent-text" />
          <input
            type="text"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder="Filter parameter, protection limit, or hex register (e.g. 0x05, OVP)..."
            className="gp-cfg-input w-full pl-9 pr-3 py-2 text-xs font-mono rounded-xl"
          />
        </div>
        <div className="flex items-center gap-3 text-[11px] font-mono gp-muted">
          <span>
            {loadedCount}/{params.length} parameters loaded
          </span>
          <span>·</span>
          <span className="gp-accent-text">{deviceInfo?.protocolVariant ?? 'Protocol --'}</span>
        </div>
      </div>

      {/* 10 Expandable Industrial Configuration Command Sections */}
      <div className="space-y-3.5">
        {SECTIONS.map((section) => {
          const Icon = section.icon;
          const allSectionParams = section.matchParam ? params.filter(section.matchParam) : [];
          const matchingParams = isSearching
            ? allSectionParams.filter(
                (p) =>
                  p.name.toLowerCase().includes(queryLower) ||
                  p.description.toLowerCase().includes(queryLower) ||
                  (p.registerIdHex ?? '').toLowerCase().includes(queryLower)
              )
            : allSectionParams;

          // Hide empty parameter panels while searching
          if (isSearching && section.matchParam && matchingParams.length === 0) {
            return null;
          }

          const dirtyInSection = allSectionParams.filter(
            (p) =>
              p.proposedValue !== null &&
              p.proposedValue !== '' &&
              String(p.proposedValue) !== String(p.currentValue)
          ).length;

          const verifiedInSection = allSectionParams.filter(
            (p) => paramExecutionStates[p.id]?.state === 'verified'
          ).length;

          const isOpen = isSearching ? true : openSections[section.id];

          return (
            <section
              key={section.id}
              className={`gp-cfg-panel border rounded-2xl overflow-hidden ${
                isOpen ? 'gp-cfg-panel-open' : ''
              }`}
            >
              <button
                type="button"
                aria-expanded={isOpen}
                onClick={() => toggleSection(section.id)}
                className="w-full px-5 py-4 flex items-center justify-between gap-4 text-left cursor-pointer hover:bg-white/[0.025] transition-colors"
              >
                <div className="flex items-center gap-3.5 min-w-0">
                  <span
                    className="inline-flex items-center justify-center w-10 h-10 rounded-xl border shrink-0"
                    style={{
                      borderColor: `${section.accent}66`,
                      backgroundColor: `${section.accent}1A`,
                      boxShadow: isOpen ? `0 0 18px -6px ${section.accent}` : undefined,
                    }}
                  >
                    <Icon className="w-5 h-5" style={{ color: section.accent }} />
                  </span>
                  <div className="min-w-0">
                    <div className="flex flex-wrap items-center gap-2">
                      <span
                        className="font-mono text-[10px] font-extrabold px-1.5 py-0.5 rounded border"
                        style={{
                          color: section.accent,
                          borderColor: `${section.accent}55`,
                          backgroundColor: `${section.accent}14`,
                        }}
                      >
                        {section.code}
                      </span>
                      <h2 className="font-tech text-base font-bold uppercase tracking-wider truncate">
                        {section.title}
                      </h2>
                    </div>
                    <p className="text-[11px] gp-muted truncate mt-0.5">{section.subtitle}</p>
                  </div>
                </div>

                <div className="flex items-center gap-2.5 shrink-0">
                  {dirtyInSection > 0 && (
                    <span className="font-tech text-[10px] font-bold uppercase px-2 py-0.5 rounded-md border border-amber-500/50 bg-amber-500/15 text-amber-500">
                      {dirtyInSection} Modified
                    </span>
                  )}
                  {verifiedInSection > 0 && (
                    <span className="hidden sm:inline-flex font-tech text-[10px] font-bold uppercase px-2 py-0.5 rounded-md border border-emerald-500/50 bg-emerald-500/12 text-emerald-500">
                      {verifiedInSection} Verified
                    </span>
                  )}
                  {section.matchParam && (
                    <span className="hidden sm:inline-flex font-mono text-[11px] gp-muted">
                      {matchingParams.length} reg
                    </span>
                  )}
                  <ChevronDown
                    className={`w-4 h-4 gp-muted transition-transform duration-300 ${
                      isOpen ? 'rotate-180' : ''
                    }`}
                  />
                </div>
              </button>

              <div className="gp-cfg-accordion" data-open={isOpen ? 'true' : 'false'}>
                <div>
                  <div className="px-5 pb-5 pt-2 border-t gp-border space-y-4">
                    {section.id === 'battery_info' && deviceInfo && (
                      <div className="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-6 gap-2.5 text-[11px] font-mono">
                        <div className="gp-inset border gp-border rounded-xl px-3 py-2">
                          <div className="text-[9px] uppercase gp-muted">Model</div>
                          <div className="font-bold truncate mt-0.5">{deviceInfo.deviceName}</div>
                        </div>
                        <div className="gp-inset border gp-border rounded-xl px-3 py-2">
                          <div className="text-[9px] uppercase gp-muted">Protocol</div>
                          <div className="font-bold truncate mt-0.5 gp-accent-text">
                            {deviceInfo.protocolVariant}
                          </div>
                        </div>
                        <div className="gp-inset border gp-border rounded-xl px-3 py-2">
                          <div className="text-[9px] uppercase gp-muted">Firmware</div>
                          <div className="font-bold truncate mt-0.5">{deviceInfo.softwareVersion}</div>
                        </div>
                        <div className="gp-inset border gp-border rounded-xl px-3 py-2">
                          <div className="text-[9px] uppercase gp-muted">Hardware</div>
                          <div className="font-bold truncate mt-0.5">{deviceInfo.hardwareVersion}</div>
                        </div>
                        <div className="gp-inset border gp-border rounded-xl px-3 py-2">
                          <div className="text-[9px] uppercase gp-muted">Serial</div>
                          <div className="font-bold truncate mt-0.5">{deviceInfo.serialNumber}</div>
                        </div>
                        <div className="gp-inset border gp-border rounded-xl px-3 py-2">
                          <div className="text-[9px] uppercase gp-muted">Uptime</div>
                          <div className="font-bold truncate mt-0.5">{deviceInfo.uptimeFormatted}</div>
                        </div>
                      </div>
                    )}

                    {section.matchParam && (
                      <div className="grid grid-cols-1 xl:grid-cols-2 gap-3.5">
                        {matchingParams.map(renderParamCard)}
                      </div>
                    )}

                    {section.id === 'mosfet_controls' && renderMosfetControlsPanel()}
                    {section.id === 'readback_verification' && renderReadbackPanel()}
                  </div>
                </div>
              </div>
            </section>
          );
        })}
      </div>

      {/* Preserved Battery Alarm & Theme/Display Settings Slots */}
      {batteryAlarmSlot}
      {appearanceSlot}

      {/* Parameter Write Confirmation Modal */}
      {pendingConfirm && (
        <div className="fixed inset-0 z-50 bg-black/75 backdrop-blur-sm flex items-center justify-center p-4">
          <div className="w-full max-w-md gp-cfg-panel gp-cfg-panel-open border rounded-2xl p-6 space-y-4">
            <div className="flex items-center gap-2.5">
              <ShieldCheck className="w-5 h-5 gp-accent-text shrink-0" />
              <h3 className="font-display-tech text-base font-bold uppercase tracking-wide">
                Confirm BMS Write
              </h3>
            </div>
            <p className="text-xs gp-muted leading-relaxed">
              This dispatches an authenticated register write through your active JK BMS link. Status turns <strong className="text-emerald-500">VERIFIED</strong> strictly after fresh physical readback confirms the new value.
            </p>

            <div className="gp-inset border gp-border rounded-xl p-3.5 space-y-2 text-xs font-mono">
              <div className="flex justify-between gap-2">
                <span className="gp-muted">Parameter</span>
                <span className="font-bold text-right">{pendingConfirm.param.name}</span>
              </div>
              <div className="flex justify-between gap-2">
                <span className="gp-muted">Register</span>
                <span className="gp-accent-text font-bold">
                  {pendingConfirm.param.registerIdHex ?? '--'}
                </span>
              </div>
              <div className="flex justify-between gap-2 pt-1 border-t gp-border">
                <span className="gp-muted">Original BMS</span>
                <span>
                  {pendingConfirm.param.currentValue === null
                    ? '--'
                    : `${String(pendingConfirm.param.currentValue)} ${pendingConfirm.param.unit}`}
                </span>
              </div>
              <div className="flex justify-between gap-2">
                <span className="gp-muted">New Proposed</span>
                <span className="text-amber-500 font-extrabold text-sm">
                  {String(pendingConfirm.param.proposedValue)} {pendingConfirm.param.unit}
                </span>
              </div>
            </div>

            {pendingConfirm.validation.severity !== 'safe' && (
              <div className="text-xs text-amber-600 dark:text-amber-300 border border-amber-500/40 bg-amber-500/12 rounded-xl p-3 font-mono">
                {pendingConfirm.validation.messages.join(' ')}
              </div>
            )}

            <div className="flex justify-end gap-2.5 pt-2">
              <button
                type="button"
                onClick={() => setPendingConfirm(null)}
                className="gp-cfg-btn rounded-xl px-4 py-2 font-tech text-xs font-semibold uppercase tracking-wider cursor-pointer"
              >
                Cancel
              </button>
              <button
                type="button"
                onClick={handleConfirmSave}
                className="gp-cfg-btn-primary rounded-xl px-4 py-2 font-tech text-xs font-bold uppercase tracking-wider cursor-pointer"
              >
                Confirm &amp; Write
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Critical MOSFET / Power Confirmation Modal */}
      {controlConfirm && (
        <div className="fixed inset-0 z-50 bg-black/75 backdrop-blur-sm flex items-center justify-center p-4">
          <div className="w-full max-w-md gp-cfg-panel border border-rose-500/50 rounded-2xl p-6 space-y-4">
            <div className="flex items-center gap-2.5">
              <AlertOctagon className="w-5 h-5 text-rose-500 shrink-0" />
              <h3 className="font-display-tech text-base font-bold uppercase tracking-wide">
                {controlConfirm.title}
              </h3>
            </div>
            <p className="text-xs gp-muted leading-relaxed">{controlConfirm.consequence}</p>

            {controlConfirm.requirePhrase && (
              <div className="space-y-1.5">
                <label className="block font-tech text-xs font-bold uppercase tracking-wider text-rose-500">
                  Type <strong>{controlConfirm.requirePhrase}</strong> to authorize:
                </label>
                <input
                  type="text"
                  value={typedPhrase}
                  onChange={(e) => setTypedPhrase(e.target.value)}
                  className="gp-cfg-input w-full px-3 py-2 text-xs font-mono rounded-xl"
                  placeholder={controlConfirm.requirePhrase}
                />
              </div>
            )}

            <div className="flex justify-end gap-2.5 pt-2">
              <button
                type="button"
                onClick={() => setControlConfirm(null)}
                className="gp-cfg-btn rounded-xl px-4 py-2 font-tech text-xs font-semibold uppercase tracking-wider cursor-pointer"
              >
                Cancel
              </button>
              <button
                type="button"
                disabled={
                  Boolean(controlConfirm.requirePhrase) &&
                  typedPhrase !== controlConfirm.requirePhrase
                }
                onClick={handleConfirmControl}
                className="gp-cfg-btn-danger rounded-xl px-4 py-2 font-tech text-xs font-bold uppercase tracking-wider cursor-pointer"
              >
                Execute Command
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
