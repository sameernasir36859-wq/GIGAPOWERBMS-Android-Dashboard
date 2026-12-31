import React from 'react';
import {
  Activity,
  ArrowDownLeft,
  ArrowUpRight,
  BatteryCharging,
  Gauge,
  HeartPulse,
  ShieldAlert,
  ShieldCheck,
  Thermometer,
  Zap,
} from 'lucide-react';
import { BmsDeviceInfo, BmsTelemetry } from '../types/bms';
import { resolveBatteryCycleDisplay } from '../protocols/jkBmsProtocol';
import solarTowerInputImg from '../assets/images/solar_tower_input_1798388679761.jpg';
import homeLoadImg from '../assets/images/home_load_node_1798388810904.jpg';

interface EnergyFlowPanelProps {
  telemetry: BmsTelemetry | null;
  deviceInfo: BmsDeviceInfo | null;
  isLiveTelemetry: boolean;
  powerUnit: 'W' | 'kW';
  tempUnit: 'C' | 'F';
  lastKnownCycleCount?: number | null;
  communicationFailure?: boolean;
}

function formatPower(powerW: number | null | undefined, unit: 'W' | 'kW'): string {
  if (powerW === null || powerW === undefined || !Number.isFinite(powerW)) {
    return unit === 'kW' ? '-- kW' : '-- W';
  }
  const abs = Math.abs(powerW);
  if (unit === 'kW') return `${(abs / 1000).toFixed(2)} kW`;
  return `${Math.round(abs).toLocaleString()} W`;
}

function formatTemp(tempC: number | null | undefined, unit: 'C' | 'F'): string {
  if (tempC === null || tempC === undefined || !Number.isFinite(tempC)) {
    return unit === 'F' ? '-- °F' : '-- °C';
  }
  if (unit === 'F') return `${((tempC * 9) / 5 + 32).toFixed(1)} °F`;
  return `${tempC.toFixed(1)} °C`;
}

const MiniRing: React.FC<{ percent: number | null; color: string; size?: number }> = ({
  percent,
  color,
  size = 38,
}) => {
  const stroke = 3.5;
  const r = (size - stroke) / 2;
  const c = 2 * Math.PI * r;
  const valid = percent !== null && Number.isFinite(percent);
  const clamped = valid ? Math.max(0, Math.min(100, percent)) : 0;
  const offset = valid ? c - (clamped / 100) * c : c;

  return (
    <svg width={size} height={size} viewBox={`0 0 ${size} ${size}`} className="shrink-0 -rotate-90">
      <circle
        cx={size / 2}
        cy={size / 2}
        r={r}
        fill="none"
        stroke="var(--gp-grid)"
        strokeWidth={stroke}
      />
      {valid && (
        <circle
          cx={size / 2}
          cy={size / 2}
          r={r}
          fill="none"
          stroke={color}
          strokeWidth={stroke}
          strokeLinecap="round"
          strokeDasharray={c}
          strokeDashoffset={offset}
          style={{
            transition: 'stroke-dashoffset 600ms cubic-bezier(0.22, 1, 0.36, 1)',
            filter: `drop-shadow(0 0 4px ${color})`,
          }}
        />
      )}
    </svg>
  );
};

export const EnergyFlowPanel: React.FC<EnergyFlowPanelProps> = ({
  telemetry,
  deviceInfo,
  isLiveTelemetry,
  powerUnit,
  tempUnit,
  lastKnownCycleCount = null,
  communicationFailure = false,
}) => {
  const active = isLiveTelemetry && telemetry !== null ? telemetry : null;

  const isCharging = active !== null && active.packCurrentA > 0.15;
  const isDischarging = active !== null && active.packCurrentA < -0.15;
  const livePowerW =
    active !== null
      ? Number.isFinite(active.packPowerW) && Math.abs(active.packPowerW) > 0.5
        ? active.packPowerW
        : Number.isFinite(active.packVoltageV) && Number.isFinite(active.packCurrentA)
        ? active.packVoltageV * active.packCurrentA
        : 0
      : null;

  const flowDurationSec =
    livePowerW !== null && (isCharging || isDischarging)
      ? `${Math.max(0.65, Math.min(1.65, 1.5 - Math.min(Math.abs(livePowerW), 3000) / 3800)).toFixed(2)}s`
      : '1.35s';

  const formatHoursEta = (hours: number): string => {
    if (!Number.isFinite(hours) || hours <= 0 || hours > 240) return '--';
    const totalMins = Math.round(hours * 60);
    const h = Math.floor(totalMins / 60);
    const m = totalMins % 60;
    return h > 0 ? `${h}h ${String(m).padStart(2, '0')}m` : `${m}m`;
  };

  const etaLabel =
    active !== null && isCharging && active.nominalCapacityAh > active.remainingCapacityAh
      ? `Est. Full: ${formatHoursEta((active.nominalCapacityAh - active.remainingCapacityAh) / active.packCurrentA)}`
      : active !== null && isDischarging && active.remainingCapacityAh > 0
      ? `Runtime: ${formatHoursEta(active.remainingCapacityAh / Math.abs(active.packCurrentA))}`
      : null;

  const activeAlarmCount = active
    ? Object.entries(active.alarms).filter(
        ([k, v]) => k !== 'activeMessages' && k !== 'bitmaskHex' && v === true
      ).length
    : 0;

  const cycleDisplay = resolveBatteryCycleDisplay({
    isLiveTelemetry,
    liveCycleCount: active?.cycleCount ?? null,
    lastKnownCycleCount,
    communicationFailure,
  });

  const cycleValueTone =
    cycleDisplay.statusKind === 'actual_live'
      ? 'text-emerald-600 dark:text-emerald-400'
      : cycleDisplay.statusKind === 'last_known'
      ? 'text-amber-600 dark:text-amber-400'
      : cycleDisplay.statusKind === 'communication_failure'
      ? 'text-rose-600 dark:text-rose-400'
      : 'gp-muted';

  const balancePercent =
    active !== null
      ? Math.max(0, Math.min(100, 100 - (Math.max(0, active.cellDiffMv) / 100) * 100))
      : null;

  const balanceStatus = !active
    ? 'Awaiting Data'
    : active.cellDiffMv <= 15
    ? 'Optimal Balance'
    : active.cellDiffMv <= 40
    ? 'Normal Spread'
    : 'Attention Needed';

  const balanceTone = !active
    ? 'gp-muted'
    : active.cellDiffMv <= 15
    ? 'text-emerald-600 dark:text-emerald-400'
    : active.cellDiffMv <= 40
    ? 'gp-accent-text'
    : 'text-amber-600 dark:text-amber-400';

  const balanceColor = !active
    ? '#64748B'
    : active.cellDiffMv <= 15
    ? '#10B981'
    : active.cellDiffMv <= 40
    ? '#06B6D4'
    : '#F59E0B';

  const storedKwh =
    active !== null && Number.isFinite(active.remainingCapacityAh) && Number.isFinite(active.packVoltageV)
      ? (active.remainingCapacityAh * active.packVoltageV) / 1000
      : null;

  const nominalKwh =
    active !== null && active.nominalCapacityAh > 0 && Number.isFinite(active.packVoltageV)
      ? (active.nominalCapacityAh * active.packVoltageV) / 1000
      : null;

  const socPct = active ? Math.max(0, Math.min(100, active.socPercent)) : null;

  return (
    <div className="space-y-4">
      {/* Futuristic Real-Time Energy Flow Schematic */}
      <section className="gp-hero-stage border rounded-2xl p-5 overflow-hidden relative">
        {/* Subtle blueprint grid overlay inside energy flow stage */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0 gp-telemetry-grid opacity-55"
        />

        <div className="relative z-10 flex flex-wrap items-center justify-between gap-2 mb-4">
          <div>
            <h2 className="font-display text-sm font-bold tracking-tight flex items-center gap-2">
              <Zap className="w-4 h-4 text-emerald-500" />
              <span>Live Energy Flow</span>
              {active && (
                <span className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[10px] font-mono font-bold bg-emerald-500/15 text-emerald-600 dark:text-emerald-400 border border-emerald-500/35">
                  <span className="h-1.5 w-1.5 rounded-full bg-emerald-400 animate-pulse" />
                  LIVE
                </span>
              )}
            </h2>
            <p className="text-xs gp-muted mt-0.5">
              Real-time directional power bus measured exclusively at the JK BMS shunt
            </p>
          </div>
          <div className="inline-flex items-center gap-2 px-3 py-1.5 rounded-lg gp-inset border font-mono text-[11px] font-semibold">
            {isCharging ? (
              <>
                <ArrowDownLeft className="w-3.5 h-3.5 text-emerald-500" />
                <span className="text-emerald-600 dark:text-emerald-400">
                  Charging Inflow · +{formatPower(livePowerW, powerUnit)}
                </span>
              </>
            ) : isDischarging ? (
              <>
                <ArrowUpRight className="w-3.5 h-3.5 gp-accent-text" />
                <span className="gp-accent-text">
                  Discharging Load · {formatPower(livePowerW, powerUnit)}
                </span>
              </>
            ) : active ? (
              <>
                <Activity className="w-3.5 h-3.5 gp-muted" />
                <span className="gp-muted">Pack Standby · Zero Net Flow</span>
              </>
            ) : (
              <span className="gp-muted">Awaiting Live BMS Telemetry</span>
            )}
          </div>
        </div>

        {/* Compact Live Bus Telemetry Ribbon */}
        <div className="relative z-10 mb-4 grid grid-cols-2 sm:grid-cols-4 gap-2 text-[11px] font-mono">
          <div className="gp-inset border rounded-xl px-3 py-2 flex items-center justify-between gap-2">
            <span className="gp-muted">BUS VOLTAGE</span>
            <span className="font-bold tabular-nums">
              {active ? `${active.packVoltageV.toFixed(2)} V` : '-- V'}
            </span>
          </div>
          <div className="gp-inset border rounded-xl px-3 py-2 flex items-center justify-between gap-2">
            <span className="gp-muted">NET CURRENT</span>
            <span
              className={`font-bold tabular-nums ${
                isCharging
                  ? 'text-emerald-600 dark:text-emerald-400'
                  : isDischarging
                  ? 'gp-accent-text'
                  : 'gp-muted'
              }`}
            >
              {active
                ? `${active.packCurrentA > 0 ? '+' : ''}${active.packCurrentA.toFixed(2)} A`
                : '-- A'}
            </span>
          </div>
          <div className="gp-inset border rounded-xl px-3 py-2 flex items-center justify-between gap-2">
            <span className="gp-muted">NET POWER</span>
            <span
              className={`font-bold tabular-nums ${
                isCharging
                  ? 'text-emerald-600 dark:text-emerald-400'
                  : isDischarging
                  ? 'gp-accent-text'
                  : 'gp-muted'
              }`}
            >
              {livePowerW !== null
                ? `${isCharging ? '+' : isDischarging ? '-' : ''}${formatPower(livePowerW, powerUnit)}`
                : '--'}
            </span>
          </div>
          <div className="gp-inset border rounded-xl px-3 py-2 flex items-center justify-between gap-2">
            <span className="gp-muted">{isCharging ? 'CHARGE ETA' : isDischarging ? 'EST. RUNTIME' : 'FLOW STATE'}</span>
            <span className="font-bold tabular-nums truncate">
              {etaLabel
                ? etaLabel.replace(/^(Est\. Full|Runtime):\s*/, '')
                : active
                ? 'Standby'
                : '--'}
            </span>
          </div>
        </div>

        {/* 3-Node Industrial Power Bus Schematic */}
        <div className="relative z-10 grid grid-cols-1 lg:grid-cols-[1fr_112px_1.22fr_112px_1fr] items-center gap-3.5 lg:gap-0">
          {/* LEFT NODE: Charge Input Bus */}
          <div
            className={`relative gp-inset gp-card-interactive border rounded-2xl p-4 flex flex-col justify-between min-h-[126px] transition-all overflow-hidden ${
              isCharging ? 'border-emerald-500/60' : ''
            }`}
            style={{
              boxShadow: isCharging
                ? '0 0 28px -10px rgba(16, 185, 129, 0.55), inset 0 1px 0 rgba(52, 211, 153, 0.25)'
                : undefined,
            }}
          >
            {isCharging && (
              <div
                aria-hidden="true"
                className="pointer-events-none absolute -top-8 -right-8 w-28 h-28 rounded-full bg-emerald-500/20 blur-2xl gp-node-halo"
              />
            )}
            <div className="relative flex items-center justify-between gap-2">
              <div className="flex items-center gap-2.5 min-w-0">
                <span
                  className={`inline-flex items-center justify-center w-12 h-12 rounded-xl border shrink-0 overflow-hidden transition-colors ${
                    isCharging
                      ? 'bg-emerald-500/18 border-emerald-400/60 shadow-[0_0_14px_-4px_rgba(16,185,129,0.75)]'
                      : 'gp-surface'
                  }`}
                >
                  <img
                    src={solarTowerInputImg}
                    alt="Electric transmission tower and solar panels"
                    referrerPolicy="no-referrer"
                    className="w-full h-full object-cover"
                  />
                </span>
                <div className="min-w-0">
                  <div className="text-xs font-bold truncate">Charge Input Bus</div>
                  <div className="text-[10px] font-mono gp-muted">CHG MOSFET</div>
                </div>
              </div>
              <span
                className={`text-[10px] font-mono font-bold px-2 py-0.5 rounded-md border ${
                  !active
                    ? 'gp-border gp-muted'
                    : active.chargeMosfetOn
                    ? 'border-emerald-500/45 bg-emerald-500/12 text-emerald-600 dark:text-emerald-400'
                    : 'border-rose-500/45 bg-rose-500/12 text-rose-500'
                }`}
              >
                {!active ? '--' : active.chargeMosfetOn ? 'ON' : 'OFF'}
              </span>
            </div>

            <div className="relative mt-3.5 pt-2.5 border-t gp-border flex items-end justify-between gap-2">
              <div>
                <div className="text-[10px] font-mono gp-muted uppercase tracking-wider">Inflow Power</div>
                <div
                  className={`font-mono text-xl font-bold tabular-nums leading-tight ${
                    isCharging ? 'text-emerald-600 dark:text-emerald-400' : 'gp-muted'
                  }`}
                >
                  {isCharging ? `+${formatPower(livePowerW, powerUnit)}` : active ? '0 W' : '--'}
                </div>
              </div>
              <div className="text-right font-mono text-[11px] gp-muted tabular-nums">
                {isCharging ? `+${active?.packCurrentA.toFixed(2)} A` : active ? '0.00 A' : '-- A'}
              </div>
            </div>
          </div>

          {/* LEFT CONDUIT (Desktop Horizontal): Animated Glowing Energy Path (Charge -> Battery) */}
          <div className="hidden lg:flex flex-col items-center justify-center px-0.5">
            <svg viewBox="0 0 112 40" className="w-full h-10 overflow-visible">
              <defs>
                <filter id="gp-beam-emerald-h" x="-20%" y="-60%" width="140%" height="220%">
                  <feGaussianBlur stdDeviation="2.6" result="blur" />
                  <feMerge>
                    <feMergeNode in="blur" />
                    <feMergeNode in="SourceGraphic" />
                  </feMerge>
                </filter>
                <linearGradient id="gp-conduit-in-h" x1="0%" y1="0%" x2="100%" y2="0%">
                  <stop offset="0%" stopColor="#10B981" stopOpacity="0.35" />
                  <stop offset="50%" stopColor="#34D399" stopOpacity="0.95" />
                  <stop offset="100%" stopColor="#06B6D4" stopOpacity="0.7" />
                </linearGradient>
              </defs>
              {/* Outer metallic rail */}
              <line x1="0" y1="20" x2="102" y2="20" stroke="var(--gp-border-strong)" strokeWidth="6" strokeLinecap="round" opacity="0.5" />
              <line x1="0" y1="20" x2="102" y2="20" stroke="var(--gp-inset)" strokeWidth="3" strokeLinecap="round" />
              {/* Glowing active energy beam */}
              <line
                x1="2"
                y1="20"
                x2="100"
                y2="20"
                stroke={isCharging ? 'url(#gp-conduit-in-h)' : 'var(--gp-border)'}
                strokeWidth={isCharging ? '3' : '1.5'}
                strokeLinecap="round"
                className={isCharging ? 'gp-flow-line' : ''}
                filter={isCharging ? 'url(#gp-beam-emerald-h)' : undefined}
              />
              {/* Animated energy packet dot */}
              {isCharging && (
                <circle r="4" cy="20" fill="#6EE7B7" filter="url(#gp-beam-emerald-h)">
                  <animate attributeName="cx" values="6;98" dur={flowDurationSec} repeatCount="indefinite" />
                  <animate attributeName="opacity" values="0.3;1;0.3" dur={flowDurationSec} repeatCount="indefinite" />
                </circle>
              )}
              {/* Terminal arrow head */}
              <polygon
                points="97,13 111,20 97,27"
                fill={isCharging ? '#10B981' : 'var(--gp-border-strong)'}
                filter={isCharging ? 'url(#gp-beam-emerald-h)' : undefined}
              />
              {/* Connector anchor rings */}
              <circle cx="2" cy="20" r="3" fill={isCharging ? '#34D399' : 'var(--gp-border-strong)'} />
            </svg>
            <span className="font-mono text-[9px] uppercase tracking-[0.14em] gp-muted mt-0.5">
              {isCharging ? 'ACTIVE IN' : 'BUS IN'}
            </span>
          </div>

          {/* LEFT CONDUIT (Mobile/Tablet Vertical): Animated Glowing Energy Path (Charge -> Battery) */}
          <div className="flex lg:hidden items-center justify-center gap-2 py-0.5">
            <svg viewBox="0 0 40 48" className="w-8 h-10 overflow-visible">
              <defs>
                <filter id="gp-beam-emerald-v" x="-60%" y="-20%" width="220%" height="140%">
                  <feGaussianBlur stdDeviation="2.2" result="blur" />
                  <feMerge>
                    <feMergeNode in="blur" />
                    <feMergeNode in="SourceGraphic" />
                  </feMerge>
                </filter>
                <linearGradient id="gp-conduit-in-v" x1="0%" y1="0%" x2="0%" y2="100%">
                  <stop offset="0%" stopColor="#10B981" stopOpacity="0.4" />
                  <stop offset="55%" stopColor="#34D399" stopOpacity="0.95" />
                  <stop offset="100%" stopColor="#06B6D4" stopOpacity="0.75" />
                </linearGradient>
              </defs>
              <line x1="20" y1="2" x2="20" y2="39" stroke="var(--gp-border-strong)" strokeWidth="5" strokeLinecap="round" opacity="0.5" />
              <line
                x1="20"
                y1="2"
                x2="20"
                y2="38"
                stroke={isCharging ? 'url(#gp-conduit-in-v)' : 'var(--gp-border)'}
                strokeWidth={isCharging ? '3' : '1.5'}
                strokeLinecap="round"
                className={isCharging ? 'gp-flow-line' : ''}
                filter={isCharging ? 'url(#gp-beam-emerald-v)' : undefined}
              />
              {isCharging && (
                <circle r="3.8" cx="20" fill="#6EE7B7" filter="url(#gp-beam-emerald-v)">
                  <animate attributeName="cy" values="4;36" dur={flowDurationSec} repeatCount="indefinite" />
                  <animate attributeName="opacity" values="0.3;1;0.3" dur={flowDurationSec} repeatCount="indefinite" />
                </circle>
              )}
              <polygon
                points="14,35 20,46 26,35"
                fill={isCharging ? '#10B981' : 'var(--gp-border-strong)'}
                filter={isCharging ? 'url(#gp-beam-emerald-v)' : undefined}
              />
            </svg>
            <span
              className={`font-mono text-[10px] uppercase tracking-[0.12em] font-semibold ${
                isCharging ? 'text-emerald-500' : 'gp-muted'
              }`}
            >
              {isCharging ? `CHARGING IN (+${formatPower(livePowerW, powerUnit)})` : 'CHARGE BUS IN'}
            </span>
          </div>

          {/* CENTER NODE: Battery Pack Core */}
          <div
            className="relative gp-surface gp-card-interactive border-2 rounded-2xl p-4.5 flex flex-col justify-between min-h-[144px] overflow-hidden"
            style={{
              borderColor:
                activeAlarmCount > 0
                  ? 'var(--gp-danger)'
                  : isCharging
                  ? 'rgba(16, 185, 129, 0.72)'
                  : 'rgba(var(--gp-accent-rgb), 0.65)',
              boxShadow:
                activeAlarmCount > 0
                  ? '0 0 32px -10px rgba(239, 68, 68, 0.5)'
                  : isCharging
                  ? '0 0 32px -10px rgba(16, 185, 129, 0.5)'
                  : '0 0 28px -12px rgba(var(--gp-accent-rgb), 0.45)',
            }}
          >
            {/* Subtle corner glow inside core node */}
            <div
              aria-hidden="true"
              className="pointer-events-none absolute -bottom-10 left-1/2 -translate-x-1/2 w-44 h-24 rounded-full blur-2xl opacity-30"
              style={{
                background: isCharging ? '#10B981' : 'var(--gp-accent)',
              }}
            />

            <div className="relative flex items-center justify-between gap-2">
              <div className="flex items-center gap-2.5 min-w-0">
                <span className="inline-flex items-center justify-center w-10 h-10 rounded-xl border gp-accent-soft shrink-0">
                  <BatteryCharging className="w-5 h-5" />
                </span>
                <div className="min-w-0">
                  <div className="font-display text-sm font-bold truncate">
                    {deviceInfo?.deviceName ?? 'Battery Pack Core'}
                  </div>
                  <div className="text-[10px] font-mono gp-muted truncate">
                    {active ? `${active.cellCount}S LiFePO4 · ${active.protocolDetected ?? 'JK02'}` : 'JK BMS Shunt Node'}
                  </div>
                </div>
              </div>
              <span className="font-mono text-2xl font-extrabold tabular-nums tracking-tight">
                {socPct !== null ? `${Math.round(socPct)}%` : '--%'}
              </span>
            </div>

            {/* Integrated horizontal live pack energy rail */}
            <div className="relative my-3 h-2.5 rounded-full overflow-hidden gp-energy-chamber border border-white/10">
              {socPct !== null && socPct > 0 && (
                <div
                  className="h-full rounded-full transition-[width] duration-700 ease-out"
                  style={{
                    width: `${socPct}%`,
                    background:
                      activeAlarmCount > 0 || socPct <= 15
                        ? 'linear-gradient(90deg, #DC2626, #FB7185)'
                        : 'linear-gradient(90deg, #059669 0%, #10B981 55%, #06B6D4 100%)',
                    boxShadow: '0 0 12px rgba(16, 185, 129, 0.7)',
                  }}
                />
              )}
            </div>

            <div className="relative grid grid-cols-3 gap-2 pt-2 border-t gp-border font-mono text-[11px]">
              <div>
                <div className="text-[9px] gp-muted uppercase">Voltage</div>
                <div className="font-bold tabular-nums">
                  {active ? `${active.packVoltageV.toFixed(2)} V` : '-- V'}
                </div>
              </div>
              <div className="text-center">
                <div className="text-[9px] gp-muted uppercase">Reserve</div>
                <div className="font-bold tabular-nums">
                  {storedKwh !== null ? `${storedKwh.toFixed(2)} kWh` : '--'}
                </div>
              </div>
              <div className="text-right">
                <div className="text-[9px] gp-muted uppercase">Balance</div>
                <div className={`font-bold tabular-nums ${balanceTone}`}>
                  {active ? `${active.cellDiffMv} mV` : '-- mV'}
                </div>
              </div>
            </div>
          </div>

          {/* RIGHT CONDUIT (Desktop Horizontal): Animated Glowing Energy Path (Battery -> Load) */}
          <div className="hidden lg:flex flex-col items-center justify-center px-0.5">
            <svg viewBox="0 0 112 40" className="w-full h-10 overflow-visible">
              <defs>
                <filter id="gp-beam-cyan-h" x="-20%" y="-60%" width="140%" height="220%">
                  <feGaussianBlur stdDeviation="2.6" result="blur" />
                  <feMerge>
                    <feMergeNode in="blur" />
                    <feMergeNode in="SourceGraphic" />
                  </feMerge>
                </filter>
                <linearGradient id="gp-conduit-out-h" x1="0%" y1="0%" x2="100%" y2="0%">
                  <stop offset="0%" stopColor="#06B6D4" stopOpacity="0.9" />
                  <stop offset="60%" stopColor="#22D3EE" stopOpacity="0.95" />
                  <stop offset="100%" stopColor="#3B82F6" stopOpacity="0.7" />
                </linearGradient>
              </defs>
              <line x1="0" y1="20" x2="102" y2="20" stroke="var(--gp-border-strong)" strokeWidth="6" strokeLinecap="round" opacity="0.5" />
              <line x1="0" y1="20" x2="102" y2="20" stroke="var(--gp-inset)" strokeWidth="3" strokeLinecap="round" />
              <line
                x1="2"
                y1="20"
                x2="100"
                y2="20"
                stroke={isDischarging ? 'url(#gp-conduit-out-h)' : 'var(--gp-border)'}
                strokeWidth={isDischarging ? '3' : '1.5'}
                strokeLinecap="round"
                className={isDischarging ? 'gp-flow-line' : ''}
                filter={isDischarging ? 'url(#gp-beam-cyan-h)' : undefined}
              />
              {isDischarging && (
                <circle r="4" cy="20" fill="#67E8F9" filter="url(#gp-beam-cyan-h)">
                  <animate attributeName="cx" values="6;98" dur={flowDurationSec} repeatCount="indefinite" />
                  <animate attributeName="opacity" values="0.3;1;0.3" dur={flowDurationSec} repeatCount="indefinite" />
                </circle>
              )}
              <polygon
                points="97,13 111,20 97,27"
                fill={isDischarging ? '#06B6D4' : 'var(--gp-border-strong)'}
                filter={isDischarging ? 'url(#gp-beam-cyan-h)' : undefined}
              />
              <circle cx="2" cy="20" r="3" fill={isDischarging ? '#22D3EE' : 'var(--gp-border-strong)'} />
            </svg>
            <span className="font-mono text-[9px] uppercase tracking-[0.14em] gp-muted mt-0.5">
              {isDischarging ? 'ACTIVE OUT' : 'BUS OUT'}
            </span>
          </div>

          {/* RIGHT CONDUIT (Mobile/Tablet Vertical): Animated Glowing Energy Path (Battery -> Load) */}
          <div className="flex lg:hidden items-center justify-center gap-2 py-0.5">
            <svg viewBox="0 0 40 48" className="w-8 h-10 overflow-visible">
              <defs>
                <filter id="gp-beam-cyan-v" x="-60%" y="-20%" width="220%" height="140%">
                  <feGaussianBlur stdDeviation="2.2" result="blur" />
                  <feMerge>
                    <feMergeNode in="blur" />
                    <feMergeNode in="SourceGraphic" />
                  </feMerge>
                </filter>
                <linearGradient id="gp-conduit-out-v" x1="0%" y1="0%" x2="0%" y2="100%">
                  <stop offset="0%" stopColor="#06B6D4" stopOpacity="0.9" />
                  <stop offset="60%" stopColor="#22D3EE" stopOpacity="0.95" />
                  <stop offset="100%" stopColor="#3B82F6" stopOpacity="0.7" />
                </linearGradient>
              </defs>
              <line x1="20" y1="2" x2="20" y2="39" stroke="var(--gp-border-strong)" strokeWidth="5" strokeLinecap="round" opacity="0.5" />
              <line
                x1="20"
                y1="2"
                x2="20"
                y2="38"
                stroke={isDischarging ? 'url(#gp-conduit-out-v)' : 'var(--gp-border)'}
                strokeWidth={isDischarging ? '3' : '1.5'}
                strokeLinecap="round"
                className={isDischarging ? 'gp-flow-line' : ''}
                filter={isDischarging ? 'url(#gp-beam-cyan-v)' : undefined}
              />
              {isDischarging && (
                <circle r="3.8" cx="20" fill="#67E8F9" filter="url(#gp-beam-cyan-v)">
                  <animate attributeName="cy" values="4;36" dur={flowDurationSec} repeatCount="indefinite" />
                  <animate attributeName="opacity" values="0.3;1;0.3" dur={flowDurationSec} repeatCount="indefinite" />
                </circle>
              )}
              <polygon
                points="14,35 20,46 26,35"
                fill={isDischarging ? '#06B6D4' : 'var(--gp-border-strong)'}
                filter={isDischarging ? 'url(#gp-beam-cyan-v)' : undefined}
              />
            </svg>
            <span
              className={`font-mono text-[10px] uppercase tracking-[0.12em] font-semibold ${
                isDischarging ? 'gp-accent-text' : 'gp-muted'
              }`}
            >
              {isDischarging ? `LOAD OUT (${formatPower(livePowerW, powerUnit)})` : 'LOAD BUS OUT'}
            </span>
          </div>

          {/* RIGHT NODE: DC Load / Inverter Bus */}
          <div
            className={`relative gp-inset gp-card-interactive border rounded-2xl p-4 flex flex-col justify-between min-h-[126px] transition-all overflow-hidden ${
              isDischarging ? 'border-cyan-500/60' : ''
            }`}
            style={{
              boxShadow: isDischarging
                ? '0 0 28px -10px rgba(6, 182, 212, 0.55), inset 0 1px 0 rgba(103, 232, 249, 0.25)'
                : undefined,
            }}
          >
            {isDischarging && (
              <div
                aria-hidden="true"
                className="pointer-events-none absolute -top-8 -left-8 w-28 h-28 rounded-full bg-cyan-500/20 blur-2xl gp-node-halo"
              />
            )}
            <div className="relative flex items-center justify-between gap-2">
              <div className="flex items-center gap-2.5 min-w-0">
                <span
                  className={`inline-flex items-center justify-center w-12 h-12 rounded-xl border shrink-0 overflow-hidden transition-colors ${
                    isDischarging
                      ? 'border-cyan-400/60 shadow-[0_0_14px_-4px_rgba(6,182,212,0.75)]'
                      : 'gp-surface'
                  }`}
                >
                  <img
                    src={homeLoadImg}
                    alt="Home power load"
                    referrerPolicy="no-referrer"
                    className="w-full h-full object-cover"
                  />
                </span>
                <div className="min-w-0">
                  <div className="text-xs font-bold truncate">DC Load / Inverter</div>
                  <div className="text-[10px] font-mono gp-muted">DSG MOSFET</div>
                </div>
              </div>
              <span
                className={`text-[10px] font-mono font-bold px-2 py-0.5 rounded-md border ${
                  !active
                    ? 'gp-border gp-muted'
                    : active.dischargeMosfetOn
                    ? 'border-cyan-500/45 bg-cyan-500/12 gp-accent-text'
                    : 'border-rose-500/45 bg-rose-500/12 text-rose-500'
                }`}
              >
                {!active ? '--' : active.dischargeMosfetOn ? 'ON' : 'OFF'}
              </span>
            </div>

            <div className="relative mt-3.5 pt-2.5 border-t gp-border flex items-end justify-between gap-2">
              <div>
                <div className="text-[10px] font-mono gp-muted uppercase tracking-wider">Load Output</div>
                <div
                  className={`font-mono text-xl font-bold tabular-nums leading-tight ${
                    isDischarging ? 'gp-accent-text' : 'gp-muted'
                  }`}
                >
                  {isDischarging ? formatPower(livePowerW, powerUnit) : active ? '0 W' : '--'}
                </div>
              </div>
              <div className="text-right font-mono text-[11px] gp-muted tabular-nums">
                {isDischarging ? `${active?.packCurrentA.toFixed(2)} A` : active ? '0.00 A' : '-- A'}
              </div>
            </div>
          </div>
        </div>
      </section>

      {/* Battery Health & Engineering Summary Strip */}
      <section className="grid grid-cols-2 lg:grid-cols-4 gap-3.5">
        {/* Card 1: State of Health */}
        <div className="gp-surface gp-card-interactive border rounded-2xl p-4 flex items-center justify-between gap-3">
          <div className="min-w-0">
            <div className="flex items-center gap-1.5 text-[11px] font-medium gp-muted">
              <HeartPulse className="w-3.5 h-3.5 text-emerald-500 shrink-0" />
              <span className="truncate">State of Health</span>
            </div>
            <div className="mt-1.5 font-mono text-xl font-extrabold tabular-nums">
              {active && active.sohPercent !== null && Number.isFinite(active.sohPercent)
                ? `${Math.round(active.sohPercent)}%`
                : '-- %'}
            </div>
            <div className="mt-0.5 text-[10px] font-mono gp-muted truncate">
              {nominalKwh !== null ? `${nominalKwh.toFixed(2)} kWh rated` : 'Physical BMS SOH'}
            </div>
          </div>
          <MiniRing
            percent={active && active.sohPercent !== null ? active.sohPercent : null}
            color="#10B981"
          />
        </div>

        {/* Card 2: Physical Cycle Count */}
        <div className="gp-surface gp-card-interactive border rounded-2xl p-4 flex flex-col justify-between">
          <div className="flex items-center justify-between gap-2 text-[11px] font-medium gp-muted">
            <span className="inline-flex items-center gap-1.5 truncate">
              <Gauge className="w-3.5 h-3.5 gp-accent-text shrink-0" />
              <span>Life Cycle Count</span>
            </span>
            <span className="font-mono text-[9px] uppercase tracking-wider opacity-75">JK BMS</span>
          </div>
          <div className={`mt-1.5 font-mono text-xl font-extrabold tabular-nums ${cycleValueTone}`}>
            {cycleDisplay.valueText}
          </div>
          <div className={`mt-0.5 text-[10px] font-mono truncate ${cycleValueTone}`}>
            {cycleDisplay.statusLabel}
          </div>
        </div>

        {/* Card 3: Cell Balance Status */}
        <div className="gp-surface gp-card-interactive border rounded-2xl p-4 flex items-center justify-between gap-3">
          <div className="min-w-0">
            <div className="flex items-center gap-1.5 text-[11px] font-medium gp-muted">
              <Thermometer className="w-3.5 h-3.5 gp-accent-text shrink-0" />
              <span className="truncate">Cell Balance</span>
            </div>
            <div className={`mt-1.5 font-mono text-base font-extrabold leading-tight ${balanceTone}`}>
              {balanceStatus}
            </div>
            <div className="mt-0.5 text-[10px] font-mono gp-muted truncate">
              {active
                ? `${active.cellDiffMv} mV · ${formatTemp(active.batteryTemp1C, tempUnit)}`
                : 'Spread & core temp'}
            </div>
          </div>
          <MiniRing percent={balancePercent} color={balanceColor} />
        </div>

        {/* Card 4: Protection & Safety State */}
        <div className="gp-surface gp-card-interactive border rounded-2xl p-4 flex flex-col justify-between">
          <div className="flex items-center justify-between gap-2 text-[11px] font-medium gp-muted">
            <span className="inline-flex items-center gap-1.5 truncate">
              {activeAlarmCount > 0 ? (
                <ShieldAlert className="w-3.5 h-3.5 text-rose-500 shrink-0" />
              ) : (
                <ShieldCheck className="w-3.5 h-3.5 text-emerald-500 shrink-0" />
              )}
              <span>Protection</span>
            </span>
          </div>
          <div
            className={`mt-1.5 font-mono text-base font-extrabold leading-tight ${
              !active
                ? 'gp-muted'
                : activeAlarmCount > 0
                ? 'text-rose-600 dark:text-rose-400'
                : 'text-emerald-600 dark:text-emerald-400'
            }`}
          >
            {!active ? 'Standby' : activeAlarmCount > 0 ? `${activeAlarmCount} Alert${activeAlarmCount > 1 ? 's' : ''}` : 'All Normal'}
          </div>
          <div className="mt-0.5 text-[10px] font-mono gp-muted truncate">
            {active ? `MOS ${formatTemp(active.mosfetTempC, tempUnit)}` : 'Waiting for telemetry'}
          </div>
        </div>
      </section>
    </div>
  );
};
