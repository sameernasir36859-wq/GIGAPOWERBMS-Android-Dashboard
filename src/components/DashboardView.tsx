import React, { useEffect, useState } from 'react';
import {
  Activity,
  AlertTriangle,
  ArrowDown,
  ArrowUp,
  Eye,
  EyeOff,
  LogIn,
  Maximize2,
  Minimize2,
  Palette,
  RefreshCw,
  ShieldCheck,
  SlidersHorizontal,
  Thermometer,
  Zap,
} from 'lucide-react';
import {
  CloudDashboardStatusSummary,
  DeviceOwnershipCheckResult,
  PipelinePathDiagnostic,
} from '../services/firebaseSyncService';
import { FirebasePathProbeReport } from '../services/firebasePathProbe';
import { PipelineDiagnosticsPanel } from './PipelineDiagnosticsPanel';
import { BatteryAlarmStatusStrip } from './BatteryAlarmPanel';
import {
  LowBatteryAlarmConfig,
  LowBatteryAlarmState,
} from '../services/lowBatteryAlarmService';
import { TelemetryHealthEvaluation } from '../services/webBleService';
import {
  BmsDeviceInfo,
  BmsTelemetry,
  DashboardWidgetConfig,
  HistoryPoint,
  LatencyMetrics,
  UserPreferences,
  WidgetId,
} from '../types/bms';
import { SocGauge } from './SocGauge';
import { FuturisticVerticalBattery } from './FuturisticVerticalBattery';
import { EnergyFlowPanel } from './EnergyFlowPanel';
import { DigitalClockWidget } from './DigitalClockWidget';
import { InteractiveTelemetryGraphs } from './InteractiveTelemetryGraphs';
import {
  ChargingLedConfig,
  ClockConfig,
  DEFAULT_CHARGING_LED_CONFIG,
  DEFAULT_GRAPH_PREFS,
  GraphPreferences,
} from '../theme/bmsThemes';
import { resolveBatteryCycleDisplay } from '../protocols/jkBmsProtocol';
import { buildChargingLedStyles, isGenuineBmsCharging } from '../utils/chargingStatus';

interface DashboardViewProps {
  telemetry: BmsTelemetry | null;
  deviceInfo: BmsDeviceInfo | null;
  health: TelemetryHealthEvaluation;
  cloudStatus?: CloudDashboardStatusSummary;
  telemetryTransport: 'local_ble' | 'firebase_gateway' | 'none';
  latency: LatencyMetrics;
  history: HistoryPoint[];
  widgets: DashboardWidgetConfig[];
  onUpdateWidgets: (next: DashboardWidgetConfig[]) => void;
  preferences: UserPreferences;
  firebaseSyncLabel: string;
  onQuickActionNavigate: (tab: 'cells' | 'config' | 'controls') => void;
  webRefreshIntervalMs?: number;
  authReady?: boolean;
  authActionBusy?: boolean;
  signedIn?: boolean;
  emailVerified?: boolean | null;
  firebaseUserEmail?: string | null;
  firebaseUserUid?: string | null;
  selectedDeviceId?: string;
  ownershipCheck?: DeviceOwnershipCheckResult | null;
  ownershipCheckBusy?: boolean;
  pipelineDiagnostics?: PipelinePathDiagnostic[];
  lastRemoteTelemetry?: BmsTelemetry | null;
  lastTelemetrySource?: 'rtdb_onValue' | 'firestore_onSnapshot' | null;
  lastTelemetryIso?: string | null;
  onSignIn?: () => void;
  onVerifyOwnership?: () => void;
  onOpenConnections?: () => void;
  probeReport?: FirebasePathProbeReport | null;
  probeBusy?: boolean;
  onRunProbes?: () => void;
  batteryAlarmConfig?: LowBatteryAlarmConfig;
  batteryAlarmState?: LowBatteryAlarmState;
  onOpenAlarmSettings?: () => void;
  clockConfig?: ClockConfig;
  chargingLedConfig?: ChargingLedConfig;
  graphPrefs?: GraphPreferences;
  onUpdateGraphPrefs?: (next: GraphPreferences) => void;
  onOpenThemeSettings?: () => void;
  lastKnownCycleCount?: number | null;
  communicationFailure?: boolean;
  hideVerticalBattery?: boolean;
}

export const DashboardView: React.FC<DashboardViewProps> = ({
  telemetry,
  deviceInfo,
  health,
  cloudStatus,
  telemetryTransport,
  latency,
  history,
  widgets,
  onUpdateWidgets,
  preferences,
  firebaseSyncLabel,
  onQuickActionNavigate,
  webRefreshIntervalMs = 5000,
  authReady = true,
  authActionBusy = false,
  signedIn = false,
  emailVerified = null,
  firebaseUserEmail = null,
  firebaseUserUid = null,
  selectedDeviceId = '',
  ownershipCheck = null,
  ownershipCheckBusy = false,
  pipelineDiagnostics = [],
  lastRemoteTelemetry = null,
  lastTelemetrySource = null,
  lastTelemetryIso = null,
  onSignIn,
  onVerifyOwnership,
  onOpenConnections,
  probeReport = null,
  probeBusy = false,
  onRunProbes,
  batteryAlarmConfig,
  batteryAlarmState,
  onOpenAlarmSettings,
  clockConfig,
  chargingLedConfig = DEFAULT_CHARGING_LED_CONFIG,
  graphPrefs = DEFAULT_GRAPH_PREFS,
  onUpdateGraphPrefs,
  onOpenThemeSettings,
  lastKnownCycleCount = null,
  communicationFailure = false,
  hideVerticalBattery = false,
}) => {
  const [customizeOpen, setCustomizeOpen] = useState(false);
  const chargingLedStyles = buildChargingLedStyles(chargingLedConfig);

  const isLiveTelemetry = telemetry !== null && health.status === 'LIVE';
  const activeTelemetry = isLiveTelemetry ? telemetry : null;
  const [isChargingActive, setIsChargingActive] = useState<boolean>(() =>
    isGenuineBmsCharging({ telemetry: activeTelemetry, isLiveTelemetry, wasCharging: false })
  );

  useEffect(() => {
    setIsChargingActive((prev) =>
      isGenuineBmsCharging({
        telemetry: activeTelemetry,
        isLiveTelemetry,
        wasCharging: prev,
      })
    );
  }, [activeTelemetry, isLiveTelemetry]);

  const formatTemp = (c: number | null | undefined) => {
    if (c === null || c === undefined || !Number.isFinite(c)) return '-- °C';
    if (preferences.tempUnit === 'F') {
      return `${((c * 9) / 5 + 32).toFixed(1)} °F`;
    }
    return `${c.toFixed(1)} °C`;
  };

  const moveWidget = (id: WidgetId, dir: -1 | 1) => {
    const sorted = [...widgets].sort((a, b) => a.order - b.order);
    const idx = sorted.findIndex((w) => w.id === id);
    const swapIdx = idx + dir;
    if (idx < 0 || swapIdx < 0 || swapIdx >= sorted.length) return;
    const temp = sorted[idx].order;
    sorted[idx] = { ...sorted[idx], order: sorted[swapIdx].order };
    sorted[swapIdx] = { ...sorted[swapIdx], order: temp };
    onUpdateWidgets(sorted);
  };

  const toggleWidgetVisible = (id: WidgetId) => {
    onUpdateWidgets(
      widgets.map((w) => (w.id === id ? { ...w, visible: !w.visible } : w))
    );
  };

  const toggleWidgetSize = (id: WidgetId) => {
    onUpdateWidgets(
      widgets.map((w) =>
        w.id === id ? { ...w, size: w.size === 'wide' ? 'compact' : 'wide' } : w
      )
    );
  };

  const activeAlarms = activeTelemetry
    ? Object.entries(activeTelemetry.alarms)
        .filter(([key, triggered]) => key !== 'activeMessages' && key !== 'bitmaskHex' && triggered === true)
        .map(([key]) => key)
    : [];

  const sortedWidgets = [...widgets].sort((a, b) => a.order - b.order);

  const renderWidgetContent = (id: WidgetId) => {
    switch (id) {
      case 'soc_gauge':
        return (
          <SocGauge
            socPercent={activeTelemetry ? activeTelemetry.socPercent : null}
            packVoltageV={activeTelemetry ? activeTelemetry.packVoltageV : null}
            packCurrentA={activeTelemetry ? activeTelemetry.packCurrentA : null}
            packPowerW={activeTelemetry ? activeTelemetry.packPowerW : null}
            remainingAh={activeTelemetry ? activeTelemetry.remainingCapacityAh : null}
            nominalAh={
              activeTelemetry && activeTelemetry.nominalCapacityAh > 0
                ? activeTelemetry.nominalCapacityAh
                : null
            }
            accentColor={preferences.accentColor}
            powerUnit={preferences.powerUnit}
            hasProtectionFault={activeAlarms.length > 0}
            leftVisual={
              hideVerticalBattery ? undefined : (
                <FuturisticVerticalBattery
                  socPercent={activeTelemetry ? activeTelemetry.socPercent : null}
                  packVoltageV={activeTelemetry ? activeTelemetry.packVoltageV : null}
                  packCurrentA={activeTelemetry ? activeTelemetry.packCurrentA : null}
                  packPowerW={activeTelemetry ? activeTelemetry.packPowerW : null}
                  remainingAh={activeTelemetry ? activeTelemetry.remainingCapacityAh : null}
                  nominalAh={
                    activeTelemetry && activeTelemetry.nominalCapacityAh > 0
                      ? activeTelemetry.nominalCapacityAh
                      : null
                  }
                  powerUnit={preferences.powerUnit}
                  hasProtectionFault={activeAlarms.length > 0}
                />
              )
            }
          />
        );

      case 'pack_electrical': {
        const remainingWh =
          activeTelemetry &&
          Number.isFinite(activeTelemetry.remainingCapacityAh) &&
          Number.isFinite(activeTelemetry.packVoltageV)
            ? activeTelemetry.remainingCapacityAh * activeTelemetry.packVoltageV
            : null;
        const nominalWh =
          activeTelemetry &&
          activeTelemetry.nominalCapacityAh > 0 &&
          Number.isFinite(activeTelemetry.packVoltageV)
            ? activeTelemetry.nominalCapacityAh * activeTelemetry.packVoltageV
            : null;
        return (
          <div className="grid grid-cols-2 sm:grid-cols-4 gap-3.5">
            <div className="gp-inset border rounded-xl p-3.5">
              <div className="text-[11px] gp-muted">Cell Average</div>
              <div className="mt-1 font-mono text-lg font-bold tabular-nums">
                {activeTelemetry
                  ? `${activeTelemetry.cellAvgV.toFixed(preferences.voltagePrecision)} V`
                  : '-- V'}
              </div>
            </div>
            <div className="gp-inset border rounded-xl p-3.5">
              <div className="text-[11px] gp-muted">Highest Cell</div>
              <div className="mt-1 font-mono text-lg font-bold text-emerald-600 dark:text-emerald-400 tabular-nums">
                {activeTelemetry
                  ? `${activeTelemetry.cellMaxV.toFixed(preferences.voltagePrecision)} V`
                  : '-- V'}
              </div>
            </div>
            <div className="gp-inset border rounded-xl p-3.5">
              <div className="text-[11px] gp-muted">Lowest Cell</div>
              <div className="mt-1 font-mono text-lg font-bold gp-accent-text tabular-nums">
                {activeTelemetry
                  ? `${activeTelemetry.cellMinV.toFixed(preferences.voltagePrecision)} V`
                  : '-- V'}
              </div>
            </div>
            <div
              className={`border rounded-xl p-3.5 ${
                activeTelemetry && activeTelemetry.cellDiffMv > 45
                  ? 'border-amber-500/50 bg-amber-500/10'
                  : 'gp-inset'
              }`}
            >
              <div className="text-[11px] gp-muted">Voltage Spread</div>
              <div
                className={`mt-1 font-mono text-lg font-bold tabular-nums ${
                  activeTelemetry && activeTelemetry.cellDiffMv > 45
                    ? 'text-amber-600 dark:text-amber-300'
                    : ''
                }`}
              >
                {activeTelemetry ? `${activeTelemetry.cellDiffMv} mV` : '-- mV'}
              </div>
            </div>
            <div className="gp-inset border rounded-xl p-3.5">
              {(() => {
                const cycleDisplay = resolveBatteryCycleDisplay({
                  isLiveTelemetry,
                  liveCycleCount: activeTelemetry?.cycleCount ?? null,
                  lastKnownCycleCount,
                  communicationFailure,
                });
                const statusToneClass =
                  cycleDisplay.statusKind === 'actual_live'
                    ? 'text-emerald-600 dark:text-emerald-400'
                    : cycleDisplay.statusKind === 'last_known'
                    ? 'text-amber-600 dark:text-amber-400'
                    : cycleDisplay.statusKind === 'communication_failure'
                    ? 'text-rose-600 dark:text-rose-400'
                    : 'gp-muted';
                return (
                  <>
                    <div className="flex items-center justify-between gap-1 text-[11px] gp-muted">
                      <span>Battery Life Cycles</span>
                      <span className="font-mono tabular-nums">
                        SOH {activeTelemetry?.sohPercent !== null && activeTelemetry?.sohPercent !== undefined ? `${activeTelemetry.sohPercent}%` : '--%'}
                      </span>
                    </div>
                    <div
                      className={`mt-1 font-mono text-lg font-bold tabular-nums ${
                        cycleDisplay.statusKind === 'unavailable' ? 'gp-muted' : ''
                      }`}
                    >
                      {cycleDisplay.valueText}
                    </div>
                    <div className={`mt-0.5 font-mono text-[10px] leading-tight ${statusToneClass}`}>
                      {cycleDisplay.sourceCaption} · {cycleDisplay.statusLabel}
                    </div>
                  </>
                );
              })()}
            </div>
            <div className="gp-inset border rounded-xl p-3.5">
              <div className="text-[11px] gp-muted">Energy Remaining</div>
              <div className="mt-1 font-mono text-lg font-bold text-emerald-600 dark:text-emerald-400 tabular-nums">
                {remainingWh !== null ? `${Math.round(remainingWh).toLocaleString()} Wh` : '-- Wh'}
              </div>
            </div>
            <div className="gp-inset border rounded-xl p-3.5">
              <div className="text-[11px] gp-muted">Nominal Pack Energy</div>
              <div className="mt-1 font-mono text-lg font-bold gp-accent-text tabular-nums">
                {nominalWh !== null ? `${Math.round(nominalWh).toLocaleString()} Wh` : '-- Wh'}
              </div>
            </div>
            <div className="gp-inset border rounded-xl p-3.5 flex flex-col justify-between">
              <div className="text-[11px] gp-muted">Balancer / Cells</div>
              <div className="flex items-center justify-between gap-2 mt-1">
                <span className="font-mono text-sm font-semibold tabular-nums">
                  {activeTelemetry ? `${activeTelemetry.balancingCurrentA.toFixed(2)}A · ${activeTelemetry.cellCount}S` : '--'}
                </span>
                <button
                  type="button"
                  onClick={() => onQuickActionNavigate('cells')}
                  className="text-xs font-semibold gp-accent-text hover:underline whitespace-nowrap cursor-pointer"
                >
                  Matrix →
                </button>
              </div>
            </div>
          </div>
        );
      }

      case 'thermal_monitor': {
        const extraProbes = activeTelemetry
          ? [
              { label: 'Battery Probe 3', val: activeTelemetry.batteryTemp3C ?? null },
              { label: 'Battery Probe 4', val: activeTelemetry.batteryTemp4C ?? null },
              { label: 'Battery Probe 5', val: activeTelemetry.batteryTemp5C ?? null },
            ].filter((p) => p.val !== null)
          : [];
        return (
          <div className="space-y-3">
            <div className="grid grid-cols-2 sm:grid-cols-3 gap-3.5">
              <div className="gp-inset border rounded-xl p-3.5">
                <div className="flex items-center justify-between text-xs gp-muted">
                  <span>Battery Probe 1</span>
                  <Thermometer className="w-3.5 h-3.5" />
                </div>
                <div className="mt-1.5 font-mono text-xl font-bold tabular-nums">
                  {activeTelemetry ? formatTemp(activeTelemetry.batteryTemp1C) : '-- °C'}
                </div>
              </div>
              <div className="gp-inset border rounded-xl p-3.5">
                <div className="flex items-center justify-between text-xs gp-muted">
                  <span>Battery Probe 2</span>
                  <Thermometer className="w-3.5 h-3.5" />
                </div>
                <div className="mt-1.5 font-mono text-xl font-bold tabular-nums">
                  {activeTelemetry ? formatTemp(activeTelemetry.batteryTemp2C) : '-- °C'}
                </div>
              </div>
              <div className="gp-inset border rounded-xl p-3.5">
                <div className="flex items-center justify-between text-xs gp-muted">
                  <span>MOSFET Stage</span>
                  <Zap className="w-3.5 h-3.5 gp-accent-text" />
                </div>
                <div
                  className={`mt-1.5 font-mono text-xl font-bold tabular-nums ${
                    activeTelemetry && activeTelemetry.mosfetTempC > 75
                      ? 'text-rose-600 dark:text-rose-400'
                      : ''
                  }`}
                >
                  {activeTelemetry ? formatTemp(activeTelemetry.mosfetTempC) : '-- °C'}
                </div>
              </div>
              {extraProbes.map((probe) => (
                <div
                  key={probe.label}
                  className="gp-inset border rounded-xl p-3.5"
                >
                  <div className="flex items-center justify-between text-xs gp-muted">
                    <span>{probe.label}</span>
                    <Thermometer className="w-3.5 h-3.5" />
                  </div>
                  <div className="mt-1.5 font-mono text-xl font-bold tabular-nums">
                    {formatTemp(probe.val)}
                  </div>
                </div>
              ))}
            </div>
            {activeTelemetry &&
              (activeTelemetry.heatingActive || activeTelemetry.chargerPlugged !== null) && (
                <div className="flex flex-wrap items-center gap-4 text-xs font-mono gp-muted">
                  <span>
                    Heater Pad:{' '}
                    <strong
                      className={
                        activeTelemetry.heatingActive
                          ? 'text-amber-600 dark:text-amber-400'
                          : ''
                      }
                    >
                      {activeTelemetry.heatingActive ? 'ACTIVE' : 'OFF'}
                    </strong>
                  </span>
                  {activeTelemetry.chargerPlugged !== null &&
                    activeTelemetry.chargerPlugged !== undefined && (
                      <span>
                        Charger Detect:{' '}
                        <strong>
                          {activeTelemetry.chargerPlugged ? 'PLUGGED' : 'NOT DETECTED'}
                        </strong>
                      </span>
                    )}
                </div>
              )}
          </div>
        );
      }

      case 'mosfet_status':
        return (
          <div className="space-y-4">
            <div className="grid grid-cols-3 gap-3">
              {[
                {
                  label: 'Charge MOSFET',
                  on: activeTelemetry ? activeTelemetry.chargeMosfetOn : null,
                },
                {
                  label: 'Discharge MOSFET',
                  on: activeTelemetry ? activeTelemetry.dischargeMosfetOn : null,
                },
                {
                  label: 'Active Balancer',
                  on: activeTelemetry ? activeTelemetry.balancerEnabled : null,
                },
              ].map((item) => (
                <div
                  key={item.label}
                  className="gp-inset border rounded-xl p-3.5"
                >
                  <div className="text-[11px] gp-muted">{item.label}</div>
                  <div
                    className={`mt-1.5 font-mono text-sm font-bold ${
                      item.on === null
                        ? 'gp-muted'
                        : item.on
                        ? 'text-emerald-600 dark:text-emerald-400'
                        : 'text-rose-600 dark:text-rose-400'
                    }`}
                  >
                    {item.on === null
                      ? '--'
                      : item.on
                      ? 'ON (Enabled)'
                      : 'OFF (Cutoff)'}
                  </div>
                </div>
              ))}
            </div>
            <div className="flex items-center justify-between text-xs gp-muted pt-1">
              <span className="truncate">Cloud Sync: {firebaseSyncLabel}</span>
              <button
                type="button"
                onClick={() => onQuickActionNavigate('controls')}
                className="font-semibold gp-accent-text hover:underline whitespace-nowrap shrink-0 ml-2 cursor-pointer"
              >
                Open Battery Controls →
              </button>
            </div>
          </div>
        );

      case 'cell_summary': {
        const waitingSlots = Array.from({ length: 8 }, (_, idx) => idx + 1);
        const minV = activeTelemetry
          ? Math.max(1.8, Math.floor((activeTelemetry.cellMinV - 0.1) * 10) / 10)
          : 2.5;
        const maxV = activeTelemetry
          ? Math.min(4.4, Math.ceil((activeTelemetry.cellMaxV + 0.1) * 10) / 10)
          : 3.65;
        const spanV = Math.max(0.15, maxV - minV);
        const hasImbalance =
          activeTelemetry !== null &&
          (activeTelemetry.cellDiffMv > 45 || activeTelemetry.alarms.cellImbalanceWarning);

        return (
          <div className="space-y-3">
            {hasImbalance && activeTelemetry && (
              <div className="rounded-xl border border-amber-500/45 bg-amber-500/10 px-3 py-2 text-xs font-mono text-amber-800 dark:text-amber-200 flex items-center justify-between gap-2">
                <span>Cell imbalance warning · Spread {activeTelemetry.cellDiffMv} mV (&gt; 45 mV)</span>
                <button
                  type="button"
                  onClick={() => onQuickActionNavigate('cells')}
                  className="underline whitespace-nowrap shrink-0 cursor-pointer"
                >
                  Inspect
                </button>
              </div>
            )}

            <div className="grid grid-cols-2 sm:grid-cols-4 gap-2.5">
              {activeTelemetry
                ? activeTelemetry.cells.slice(0, 16).map((c) => {
                    const pct = Math.max(8, Math.min(100, ((c.voltageV - minV) / spanV) * 100));
                    const barColor = c.isBalancing
                      ? 'bg-amber-500'
                      : c.isHighest
                      ? 'bg-emerald-500'
                      : c.isLowest
                      ? 'bg-cyan-500'
                      : '';
                    return (
                      <div
                        key={c.cellNumber}
                        className="gp-inset border rounded-xl p-2.5 space-y-1.5"
                      >
                        <div className="flex items-center justify-between gap-1">
                          <span className="font-mono text-[11px] font-semibold gp-muted">
                            C{String(c.cellNumber).padStart(2, '0')}
                            {c.isHighest ? ' MAX' : c.isLowest ? ' MIN' : ''}
                          </span>
                          <span
                            className={`font-mono text-sm font-bold tabular-nums ${
                              c.isBalancing
                                ? 'text-amber-600 dark:text-amber-400'
                                : c.isHighest
                                ? 'text-emerald-600 dark:text-emerald-400'
                                : c.isLowest
                                ? 'gp-accent-text'
                                : ''
                            }`}
                          >
                            {c.voltageV.toFixed(3)} V
                          </span>
                        </div>
                        <div className="h-1.5 w-full rounded-full overflow-hidden" style={{ backgroundColor: 'var(--gp-grid)' }}>
                          <div
                            className={`h-full rounded-full transition-all duration-300 ${barColor}`}
                            style={{
                              width: `${pct}%`,
                              ...(barColor ? {} : { backgroundColor: 'var(--gp-accent)' }),
                            }}
                          />
                        </div>
                        <div className="flex items-center justify-between font-mono text-[10px] gp-muted tabular-nums">
                          <span>Δ {c.deltaFromAvgMv > 0 ? `+${c.deltaFromAvgMv}` : c.deltaFromAvgMv} mV</span>
                          <span>{c.isBalancing ? 'BAL' : 'OK'}</span>
                        </div>
                      </div>
                    );
                  })
                : waitingSlots.map((num) => (
                    <div
                      key={num}
                      className="gp-inset border rounded-xl p-2.5 space-y-1.5"
                    >
                      <div className="flex items-center justify-between">
                        <span className="font-mono text-[11px] font-semibold gp-muted">
                          C{String(num).padStart(2, '0')}
                        </span>
                        <span className="font-mono text-sm font-semibold gp-muted">
                          -- V
                        </span>
                      </div>
                      <div className="h-1.5 w-full rounded-full" style={{ backgroundColor: 'var(--gp-grid)' }} />
                      <div className="font-mono text-[10px] gp-muted">Waiting</div>
                    </div>
                  ))}
            </div>

            <div className="flex items-center justify-between text-xs gp-muted">
              <span>
                {activeTelemetry && activeTelemetry.cellCount > 16
                  ? `Showing 1–16 of ${activeTelemetry.cellCount} cells`
                  : activeTelemetry
                  ? `${activeTelemetry.cellCount}-cell live profile · Δ ${activeTelemetry.cellDiffMv} mV`
                  : 'Waiting for real 8-cell telemetry packet'}
              </span>
              <button
                type="button"
                onClick={() => onQuickActionNavigate('cells')}
                className="font-semibold gp-accent-text hover:underline whitespace-nowrap cursor-pointer"
              >
                Open Full Cell Matrix →
              </button>
            </div>
          </div>
        );
      }

      case 'latency_engine': {
        const formatPreciseTime = (iso: string | null | undefined) => {
          if (!iso) return '--';
          const d = new Date(iso);
          if (Number.isNaN(d.getTime())) return '--';
          return d.toLocaleTimeString([], {
            hour12: false,
            hour: '2-digit',
            minute: '2-digit',
            second: '2-digit',
            fractionalSecondDigits: 3,
          });
        };
        const transportLabel =
          telemetryTransport === 'local_ble'
            ? 'Direct BLE GATT'
            : latency.deliveryTransport === 'rtdb_onValue'
            ? 'Firebase RTDB onValue'
            : latency.deliveryTransport === 'firestore_onSnapshot'
            ? 'Firestore onSnapshot'
            : telemetryTransport === 'firebase_gateway'
            ? 'Firebase Listener'
            : '--';
        return (
          <div className="grid grid-cols-1 sm:grid-cols-3 gap-3 text-xs">
            <div className="gp-inset border rounded-xl p-3.5">
              <div className="gp-muted">Real-Time Transport</div>
              <div className="mt-1 font-mono text-sm font-bold truncate">
                {activeTelemetry ? transportLabel : '--'}
              </div>
              <div className="mt-0.5 font-mono text-[11px] gp-muted">
                {activeTelemetry && latency.samplingHz > 0
                  ? `${latency.samplingHz} Hz · #${latency.packetSequence}`
                  : webRefreshIntervalMs > 0
                  ? `${webRefreshIntervalMs / 1000}s poll`
                  : 'Unthrottled stream'}
              </div>
            </div>
            <div className="gp-inset border rounded-xl p-3.5">
              <div className="gp-muted">
                {telemetryTransport === 'local_ble' ? 'BLE RX / Decode' : 'Cloud Delivery (onValue)'}
              </div>
              <div className="mt-1 font-mono text-sm font-bold tabular-nums">
                {!activeTelemetry
                  ? '--'
                  : telemetryTransport === 'local_ble'
                  ? `${latency.bleAcquisitionMs ?? '--'} / ${latency.bleDecodingMs ?? '--'} ms`
                  : latency.cloudDeliveryMs !== null && latency.cloudDeliveryMs !== undefined
                  ? `${latency.cloudDeliveryMs} ms`
                  : '--'}
              </div>
              <div className="mt-0.5 font-mono text-[11px] gp-muted">
                {telemetryTransport === 'local_ble'
                  ? latency.rtdbUploadMs !== null && latency.rtdbUploadMs !== undefined
                    ? `Publish: RTDB ${latency.rtdbUploadMs} / FS ${latency.firestoreUploadMs ?? '--'} ms`
                    : latency.cloudUploadMs !== null
                    ? `Publish: ${latency.cloudUploadMs} ms`
                    : 'Publish: --'
                  : `Pipeline: ${
                      activeTelemetry && latency.totalPipelineMs !== null
                        ? `${latency.totalPipelineMs} ms`
                        : '--'
                    }`}
              </div>
            </div>
            <div className="gp-inset border rounded-xl p-3.5">
              <div className="gp-muted">Packet Timestamp / Render</div>
              <div className="mt-1 font-mono text-sm font-bold tabular-nums">
                {latency.lastUpdatedIso ? formatPreciseTime(latency.lastUpdatedIso) : '--'}
              </div>
              <div className="mt-0.5 font-mono text-[11px] text-emerald-600 dark:text-emerald-400">
                UI Render:{' '}
                {activeTelemetry && latency.renderLatencyMs !== null
                  ? `${latency.renderLatencyMs} ms`
                  : '--'}
              </div>
            </div>
          </div>
        );
      }

      case 'alarms_health':
        return (
          <div className="space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                {!activeTelemetry ? (
                  <AlertTriangle className="w-4 h-4 gp-muted" />
                ) : activeAlarms.length === 0 ? (
                  <Activity className="w-4 h-4 text-emerald-500" />
                ) : (
                  <AlertTriangle className="w-4 h-4 text-rose-500" />
                )}
                <span className="text-sm font-semibold">
                  {!activeTelemetry
                    ? 'Waiting for real BMS data'
                    : activeAlarms.length === 0
                    ? 'All Protection Channels Nominal'
                    : `${activeAlarms.length} Active Protection Warning(s)`}
                </span>
              </div>
              <span className="font-mono text-xs gp-muted">
                HW: {activeTelemetry ? deviceInfo?.hardwareVersion ?? '--' : '--'} · SW:{' '}
                {activeTelemetry ? deviceInfo?.softwareVersion ?? '--' : '--'}
              </span>
            </div>
            {activeTelemetry?.alarms.activeMessages &&
              activeTelemetry.alarms.activeMessages.length > 0 && (
                <div className="px-3 py-2 rounded-xl border border-rose-500/40 bg-rose-500/10 text-xs font-mono text-rose-700 dark:text-rose-300">
                  BMS Fault Flags: {activeTelemetry.alarms.activeMessages.join(' · ')}
                </div>
              )}
            <div className="grid grid-cols-2 sm:grid-cols-3 gap-2 text-xs">
              {[
                { label: 'Cell Over-Voltage', active: activeTelemetry?.alarms.cellOverVoltage ?? null },
                { label: 'Cell Under-Voltage', active: activeTelemetry?.alarms.cellUnderVoltage ?? null },
                { label: 'Charge Over-Current', active: activeTelemetry?.alarms.chargeOverCurrent ?? null },
                {
                  label: 'Discharge Over-Current',
                  active: activeTelemetry?.alarms.dischargeOverCurrent ?? null,
                },
                { label: 'Charge Over-Temp', active: activeTelemetry?.alarms.chargeOverTemp ?? null },
                {
                  label: 'Charge Under-Temp',
                  active: activeTelemetry ? Boolean(activeTelemetry.alarms.chargeUnderTemp) : null,
                },
                { label: 'MOSFET Over-Temp', active: activeTelemetry?.alarms.mosfetOverTemp ?? null },
                {
                  label: 'Cell Imbalance (>50mV)',
                  active: activeTelemetry?.alarms.cellImbalanceWarning ?? null,
                },
                { label: 'Short-Circuit Latch', active: activeTelemetry?.alarms.shortCircuit ?? null },
              ].map((alarm) => (
                <div
                  key={alarm.label}
                  className={`px-2.5 py-2 rounded-lg border font-mono flex items-center justify-between ${
                    alarm.active === true
                      ? 'border-rose-500/40 bg-rose-500/10 text-rose-600 dark:text-rose-400'
                      : 'gp-inset gp-muted'
                  }`}
                >
                  <span className="truncate">{alarm.label}</span>
                  <span className="ml-2 shrink-0 font-semibold">
                    {alarm.active === null ? '--' : alarm.active ? 'ALERT' : 'OK'}
                  </span>
                </div>
              ))}
            </div>
          </div>
        );

      case 'live_waveform':
        return (
          <InteractiveTelemetryGraphs
            points={history}
            preferences={graphPrefs}
            onUpdatePreferences={(next) => {
              onUpdateGraphPrefs?.(next);
            }}
            liveCycleCount={activeTelemetry?.cycleCount ?? null}
            lastKnownCycleCount={lastKnownCycleCount}
          />
        );
    }
  };

  const statusBannerText =
    health.status === 'LIVE' && activeTelemetry
      ? `LIVE BMS DATA · ${deviceInfo?.deviceName ?? activeTelemetry.deviceId}`
      : health.status === 'STALE'
      ? `STALE TELEMETRY — Last valid BMS update ${health.ageSeconds ?? '--'}s ago`
      : health.status === 'WAITING'
      ? 'Waiting for real BMS data — No valid telemetry frames received yet'
      : 'BMS offline — Waiting for real BMS data';

  const statusBadgeText =
    health.status === 'LIVE' && activeTelemetry
      ? 'LIVE BMS'
      : health.status === 'STALE'
      ? `STALE (${health.ageSeconds ?? '--'}s)`
      : health.status === 'WAITING'
      ? 'WAITING'
      : 'OFFLINE';

  const formatOverviewTime = (iso: string | null | undefined) => {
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

  return (
    <div className="space-y-6">
      {batteryAlarmConfig && batteryAlarmState && onOpenAlarmSettings && (
        <BatteryAlarmStatusStrip
          config={batteryAlarmConfig}
          state={batteryAlarmState}
          currentSocPercent={activeTelemetry?.socPercent ?? null}
          isLiveTelemetry={isLiveTelemetry}
          onOpenSettings={onOpenAlarmSettings}
        />
      )}

      {/* Executive Overview Header Card */}
      <div className="gp-hero-stage border rounded-2xl p-5 flex flex-wrap items-center justify-between gap-4 relative overflow-hidden">
        {isChargingActive && (
          <div
            role="status"
            aria-label="CHARGING"
            title="CHARGING"
            className="absolute top-3 right-3 z-20 inline-flex items-center justify-center pointer-events-auto"
          >
            <span className="sr-only">CHARGING</span>
            <span
              aria-hidden="true"
              className="relative flex h-3 w-3 items-center justify-center"
            >
              <span
                className="gp-charging-led-halo absolute inset-0 rounded-full"
                style={chargingLedStyles.haloStyle}
              />
              <span
                className="gp-charging-led-core relative h-2.5 w-2.5 rounded-full ring-1 ring-emerald-200/80"
                style={chargingLedStyles.coreStyle}
              />
            </span>
          </div>
        )}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0 gp-telemetry-grid opacity-40"
        />
        <div className="relative z-10 space-y-2 min-w-0">
          <div className="flex flex-wrap items-center gap-2.5">
            <h1 className="font-display text-2xl font-extrabold tracking-tight">
              Battery Overview
            </h1>
            <span
              className={`inline-flex items-center px-2.5 py-0.5 rounded-md border font-mono text-[11px] font-semibold ${
                health.status === 'LIVE' && activeTelemetry
                  ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                  : health.status === 'STALE'
                  ? 'border-amber-500/50 bg-amber-500/15 text-amber-700 dark:text-amber-300'
                  : 'gp-inset gp-muted'
              }`}
            >
              {statusBannerText}
            </span>
          </div>

          {cloudStatus && (
            <div className="flex flex-wrap items-center gap-2 font-mono text-[11px]">
              <span
                className={`px-2.5 py-0.5 rounded-md border ${
                  cloudStatus.firebaseState === 'CONNECTED'
                    ? 'border-emerald-500/35 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                    : 'border-rose-500/35 bg-rose-500/10 text-rose-700 dark:text-rose-300'
                }`}
              >
                Firebase: {cloudStatus.firebaseState}
              </span>
              <span
                className={`px-2.5 py-0.5 rounded-md border ${
                  cloudStatus.gatewayState === 'ONLINE'
                    ? 'border-emerald-500/35 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                    : cloudStatus.gatewayState === 'OFFLINE'
                    ? 'border-rose-500/35 bg-rose-500/10 text-rose-700 dark:text-rose-300'
                    : 'gp-inset gp-muted'
                }`}
              >
                Gateway: {cloudStatus.gatewayState}
              </span>
              <span
                className={`px-2.5 py-0.5 rounded-md border ${
                  cloudStatus.bmsBleState === 'CONNECTED'
                    ? 'border-emerald-500/35 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                    : cloudStatus.bmsBleState === 'CONNECTING'
                    ? 'border-amber-500/40 bg-amber-500/10 text-amber-700 dark:text-amber-300'
                    : 'border-rose-500/35 bg-rose-500/10 text-rose-700 dark:text-rose-300'
                }`}
              >
                BMS BLE: {cloudStatus.bmsBleState}
              </span>
              <span className="gp-inset px-2.5 py-0.5 rounded-md border gp-muted">
                Last Update: {formatOverviewTime(cloudStatus.lastTelemetryIso)}
                {health.status === 'STALE' && cloudStatus.lastTelemetryAgeSeconds !== null
                  ? ` (${cloudStatus.lastTelemetryAgeSeconds}s ago)`
                  : ''}
              </span>
            </div>
          )}

          <p className="text-xs font-mono gp-muted">
            Device: {activeTelemetry ? deviceInfo?.deviceName ?? activeTelemetry.deviceId : deviceInfo?.deviceName ?? '--'} ·{' '}
            Nominal Capacity:{' '}
            {activeTelemetry && activeTelemetry.nominalCapacityAh > 0
              ? `${activeTelemetry.nominalCapacityAh} Ah`
              : '--'}{' '}
            · Uptime: {deviceInfo?.uptimeFormatted ?? '--'}
            {activeTelemetry
              ? ` · Unit: ${activeTelemetry.deviceId}`
              : deviceInfo?.deviceId
              ? ` · Unit: ${deviceInfo.deviceId}`
              : ''}
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2 shrink-0">
          {clockConfig && clockConfig.enabled && clockConfig.style === 'compact' && (
            <DigitalClockWidget config={clockConfig} />
          )}
          {onOpenThemeSettings && (
            <button
              type="button"
              onClick={onOpenThemeSettings}
              className="gp-inset inline-flex items-center gap-1.5 px-3 py-2 text-xs font-medium rounded-xl border hover:opacity-90 transition-opacity whitespace-nowrap cursor-pointer"
            >
              <Palette className="w-3.5 h-3.5 gp-accent-text" />
              <span>Theme</span>
            </button>
          )}
          <button
            type="button"
            onClick={() => setCustomizeOpen((prev) => !prev)}
            className="gp-inset inline-flex items-center gap-2 px-3.5 py-2 text-xs font-medium rounded-xl border hover:opacity-90 transition-opacity whitespace-nowrap shrink-0 cursor-pointer"
          >
            <SlidersHorizontal className="w-3.5 h-3.5 gp-accent-text" />
            <span>{customizeOpen ? 'Done Customizing' : 'Customize Widgets'}</span>
          </button>
        </div>
      </div>

      {clockConfig && clockConfig.enabled && clockConfig.style === 'large' && (
        <DigitalClockWidget config={clockConfig} />
      )}

      {/* Inline Operator Sign-In / Dynamic UID & Ownership Status Strip */}
      {(!signedIn || emailVerified === false || (ownershipCheck && !ownershipCheck.ok)) ? (
        <div
          className={`rounded-2xl border p-4 flex flex-wrap items-center justify-between gap-3 ${
            ownershipCheck && !ownershipCheck.ok
              ? 'border-rose-500/40 bg-rose-500/10'
              : 'gp-accent-soft'
          }`}
        >
          <div className="space-y-1 min-w-0">
            <div className="text-xs font-bold">
              {!signedIn
                ? 'Connect Web Console to Your Live Android Gateway'
                : emailVerified === false
                ? 'Email Verification Required for Firebase Sync'
                : 'Gateway Ownership Verification Notice'}
            </div>
            <p className="text-xs font-mono gp-muted break-words">
              {!signedIn
                ? `Sign in with Google (sameernasir36859@gmail.com) to read live Firebase telemetry for gateway ${selectedDeviceId || 'A4_C1_38_06_B8_4A'}.`
                : emailVerified === false
                ? `Signed in as ${firebaseUserEmail ?? firebaseUserUid}, but email is unverified.`
                : ownershipCheck?.message}
            </p>
            {signedIn && (
              <div className="text-[11px] font-mono gp-muted">
                UID: {firebaseUserUid ?? '--'} · Target: {selectedDeviceId || '--'} · FS Owner:{' '}
                {ownershipCheck?.firestoreOwnerUid ?? '--'} · RTDB Owner:{' '}
                {ownershipCheck?.status === 'rtdb_permission_denied'
                  ? 'Unreadable (PERMISSION_DENIED)'
                  : ownershipCheck?.status === 'rtdb_owner_missing'
                  ? 'Not initialized (null)'
                  : (ownershipCheck?.rtdbOwnerUid ?? '--')}
              </div>
            )}
          </div>
          <div className="flex flex-wrap items-center gap-2 shrink-0">
            {!signedIn && onSignIn && (
              <button
                type="button"
                disabled={!authReady || authActionBusy}
                onClick={onSignIn}
                className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl gp-accent-btn text-xs font-semibold disabled:opacity-50 whitespace-nowrap cursor-pointer"
              >
                <LogIn className="w-3.5 h-3.5" />
                <span>{authActionBusy ? 'Signing In...' : 'Sign In with Google'}</span>
              </button>
            )}
            {signedIn && emailVerified === false && onSignIn && (
              <button
                type="button"
                disabled={authActionBusy}
                onClick={onSignIn}
                className="inline-flex items-center gap-1.5 px-3 py-2 rounded-xl bg-amber-600 hover:bg-amber-500 text-white text-xs font-semibold disabled:opacity-50 whitespace-nowrap cursor-pointer"
              >
                <RefreshCw className="w-3.5 h-3.5" />
                <span>Refresh Verification</span>
              </button>
            )}
            {signedIn && emailVerified !== false && onVerifyOwnership && (
              <button
                type="button"
                disabled={ownershipCheckBusy}
                onClick={onVerifyOwnership}
                className="inline-flex items-center gap-1.5 px-3 py-2 rounded-xl border gp-surface text-xs font-semibold disabled:opacity-50 whitespace-nowrap cursor-pointer"
              >
                <RefreshCw className={`w-3.5 h-3.5 ${ownershipCheckBusy ? 'animate-spin' : ''}`} />
                <span>{ownershipCheckBusy ? 'Verifying...' : 'Retry Ownership Check'}</span>
              </button>
            )}
            {onOpenConnections && (
              <button
                type="button"
                onClick={onOpenConnections}
                className="px-3 py-2 rounded-xl border gp-surface text-xs font-medium hover:opacity-90 whitespace-nowrap cursor-pointer"
              >
                Connections
              </button>
            )}
          </div>
        </div>
      ) : (
        <div className="rounded-xl border border-emerald-500/25 bg-emerald-500/5 px-4 py-2.5 flex flex-wrap items-center justify-between gap-2 text-[11px] font-mono">
          <div className="flex items-center gap-2 min-w-0 gp-muted">
            <ShieldCheck className="w-3.5 h-3.5 text-emerald-500 shrink-0" />
            <span className="truncate">
              Operator: {firebaseUserEmail ?? '--'} · UID: {firebaseUserUid ?? '--'} · Gateway:{' '}
              {selectedDeviceId || '--'}
            </span>
          </div>
          <span className="text-emerald-600 dark:text-emerald-400 shrink-0 font-semibold">
            {ownershipCheck?.ok ? 'Ownership Verified (FS + RTDB)' : 'Cloud Session Active'}
          </span>
        </div>
      )}

      {/* Real-Time Energy Flow & Health Architecture */}
      <EnergyFlowPanel
        telemetry={activeTelemetry}
        deviceInfo={deviceInfo}
        isLiveTelemetry={isLiveTelemetry}
        powerUnit={preferences.powerUnit}
        tempUnit={preferences.tempUnit}
        lastKnownCycleCount={lastKnownCycleCount}
        communicationFailure={communicationFailure}
      />

      {!isLiveTelemetry &&
        (signedIn || telemetryTransport === 'firebase_gateway' || pipelineDiagnostics.length > 0) && (
          <PipelineDiagnosticsPanel
            compact
            deviceId={selectedDeviceId}
            diagnostics={pipelineDiagnostics}
            health={health}
            lastRemoteTelemetry={lastRemoteTelemetry}
            lastTelemetrySource={lastTelemetrySource}
            lastTelemetryIso={lastTelemetryIso}
            onOpenConnections={onOpenConnections}
            probeReport={probeReport}
            probeBusy={probeBusy}
            onRunProbes={onRunProbes}
          />
        )}

      {customizeOpen && (
        <div className="gp-surface border rounded-2xl p-4 space-y-3" style={{ borderColor: 'var(--gp-accent)' }}>
          <div className="flex items-center justify-between">
            <h3 className="text-sm font-bold">
              Widget Layout Manager
            </h3>
            <span className="text-xs gp-muted">
              Reorder, show/hide, or resize dashboard panels
            </span>
          </div>
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-2.5">
            {sortedWidgets.map((w, idx) => (
              <div
                key={w.id}
                className="gp-inset border rounded-xl p-2.5 flex items-center justify-between gap-2"
              >
                <span className="text-xs font-medium truncate">
                  {w.id === 'latency_engine' ? 'Real-Time Telemetry & Latency Pipeline' : w.title}
                </span>
                <div className="flex items-center gap-1 shrink-0">
                  <button
                    type="button"
                    aria-label={`Move ${w.title} up`}
                    disabled={idx === 0}
                    onClick={() => moveWidget(w.id, -1)}
                    className="p-1 rounded hover:opacity-80 disabled:opacity-30 cursor-pointer"
                  >
                    <ArrowUp className="w-3.5 h-3.5" />
                  </button>
                  <button
                    type="button"
                    aria-label={`Move ${w.title} down`}
                    disabled={idx === sortedWidgets.length - 1}
                    onClick={() => moveWidget(w.id, 1)}
                    className="p-1 rounded hover:opacity-80 disabled:opacity-30 cursor-pointer"
                  >
                    <ArrowDown className="w-3.5 h-3.5" />
                  </button>
                  <button
                    type="button"
                    aria-label={`Resize ${w.title}`}
                    onClick={() => toggleWidgetSize(w.id)}
                    className="p-1 rounded hover:opacity-80 cursor-pointer"
                  >
                    {w.size === 'wide' ? (
                      <Minimize2 className="w-3.5 h-3.5 gp-accent-text" />
                    ) : (
                      <Maximize2 className="w-3.5 h-3.5" />
                    )}
                  </button>
                  <button
                    type="button"
                    aria-label={`Toggle ${w.title} visibility`}
                    onClick={() => toggleWidgetVisible(w.id)}
                    className="p-1 rounded hover:opacity-80 cursor-pointer"
                  >
                    {w.visible ? (
                      <Eye className="w-3.5 h-3.5 text-emerald-500" />
                    ) : (
                      <EyeOff className="w-3.5 h-3.5 gp-muted" />
                    )}
                  </button>
                </div>
              </div>
            ))}
          </div>
        </div>
      )}

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-5">
        {sortedWidgets
          .filter((w) => w.visible)
          .map((widget) => (
            <section
              key={widget.id}
              className={`gp-surface gp-card-interactive border rounded-2xl p-5 ${
                widget.size === 'wide' ? 'lg:col-span-2' : 'lg:col-span-1'
              }`}
            >
              <div className="flex items-center justify-between mb-4">
                <h2 className="font-display text-sm font-bold tracking-tight">
                  {widget.id === 'latency_engine' ? 'Real-Time Telemetry & Latency Pipeline' : widget.title}
                </h2>
                <span
                  className={`font-mono text-xs font-semibold ${
                    health.status === 'LIVE' && activeTelemetry
                      ? 'text-emerald-600 dark:text-emerald-400'
                      : health.status === 'STALE'
                      ? 'text-amber-600 dark:text-amber-400'
                      : 'gp-muted'
                  }`}
                >
                  {statusBadgeText}
                </span>
              </div>
              {renderWidgetContent(widget.id)}
            </section>
          ))}
      </div>
    </div>
  );
};
