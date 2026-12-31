import React from 'react';
import { ArrowDownRight, ArrowUpRight, BatteryCharging, Minus, Zap } from 'lucide-react';
import { getDynamicSocColor } from '../utils/socGaugeColor';

interface SocGaugeProps {
  socPercent: number | null;
  packVoltageV: number | null;
  packCurrentA: number | null;
  packPowerW: number | null;
  remainingAh: number | null;
  nominalAh: number | null;
  accentColor: 'cyan' | 'emerald' | 'amber';
  powerUnit: 'W' | 'kW';
  hasProtectionFault?: boolean;
  leftVisual?: React.ReactNode;
}

export const SocGauge: React.FC<SocGaugeProps> = ({
  socPercent,
  packVoltageV,
  packCurrentA,
  packPowerW,
  remainingAh,
  nominalAh,
  powerUnit,
  hasProtectionFault = false,
  leftVisual,
}) => {
  const hasSoc = socPercent !== null && Number.isFinite(socPercent);
  const clampedSoc = hasSoc ? Math.max(0, Math.min(100, socPercent)) : 0;
  const litTenPercentSteps = hasSoc ? Math.round(clampedSoc / 10) : 0;

  const radius = 94;
  const strokeWidth = 15;
  const circumference = 2 * Math.PI * radius;
  const arcFraction = 0.75; // 270 degree gauge
  const arcLength = circumference * arcFraction;
  const filledLength = hasSoc ? (clampedSoc / 100) * arcLength : 0;

  const hasVoltage = packVoltageV !== null && Number.isFinite(packVoltageV);
  const hasCurrent = packCurrentA !== null && Number.isFinite(packCurrentA);
  const isCharging = hasCurrent && packCurrentA > 0.15;
  const isDischarging = hasCurrent && packCurrentA < -0.15;
  const isCriticalLow = hasSoc && clampedSoc <= 15;
  const dynamicSocColor = hasSoc ? getDynamicSocColor(clampedSoc) : null;

  const solidAccent = !hasSoc
    ? 'var(--gp-text-muted)'
    : dynamicSocColor ?? 'var(--gp-text-muted)';

  const formattedPower =
    packPowerW === null || !Number.isFinite(packPowerW)
      ? '--'
      : powerUnit === 'kW'
      ? `${(Math.abs(packPowerW) / 1000).toFixed(2)}`
      : `${Math.abs(packPowerW).toFixed(0)}`;

  const powerSign =
    packPowerW === null || !Number.isFinite(packPowerW) || Math.abs(packPowerW) < 1
      ? ''
      : packPowerW > 0
      ? '+'
      : '−';

  const remainingWh =
    hasVoltage && remainingAh !== null && Number.isFinite(remainingAh)
      ? remainingAh * packVoltageV
      : null;

  const nominalWh =
    hasVoltage && nominalAh !== null && Number.isFinite(nominalAh) && nominalAh > 0
      ? nominalAh * packVoltageV
      : null;

  // 21 radial ticks along 270° sweep (135° to 405°), major every 10%
  const ticks = Array.from({ length: 21 }, (_, idx) => {
    const pct = idx * 5;
    const isMajor = idx % 2 === 0;
    const deg = 135 + (pct / 100) * 270;
    const rad = (deg * Math.PI) / 180;
    const rOuter = 112;
    const rInner = isMajor ? 104 : 108;
    return {
      pct,
      isMajor,
      x1: 120 + Math.cos(rad) * rInner,
      y1: 120 + Math.sin(rad) * rInner,
      x2: 120 + Math.cos(rad) * rOuter,
      y2: 120 + Math.sin(rad) * rOuter,
      active: hasSoc && clampedSoc >= pct && pct > 0,
    };
  });

  const flowLabel = !hasSoc
    ? 'BMS Offline'
    : hasProtectionFault
    ? 'Protection Alert'
    : isCharging
    ? 'Charging'
    : isDischarging
    ? 'Discharging'
    : 'Idle / Standby';

  const flowClass = !hasSoc
    ? 'gp-muted'
    : hasProtectionFault
    ? 'text-rose-500 dark:text-rose-400'
    : isCharging
    ? 'text-emerald-600 dark:text-emerald-400'
    : isDischarging
    ? 'gp-accent-text'
    : 'gp-muted';

  return (
    <div className="flex flex-col xl:flex-row items-center gap-6">
      {/* Side-by-Side Instrument Pair: [ VERTICAL BATTERY ] [ CIRCULAR SOC GAUGE ] */}
      <div className="flex flex-col sm:flex-row items-center sm:items-stretch justify-center gap-4 shrink-0 w-full sm:w-auto">
        {leftVisual}
        {/* Large Circular 270° SOC Instrument */}
        <div className="flex flex-col items-center justify-center gap-3 shrink-0 gp-inset border rounded-2xl px-6 py-5">
        <div className="relative w-60 h-60 flex items-center justify-center">
          <svg viewBox="0 0 240 240" className="w-full h-full">
            <defs>
              <filter id="gp-arc-glow" x="-20%" y="-20%" width="140%" height="140%">
                <feGaussianBlur stdDeviation="3.4" result="blur" />
                <feMerge>
                  <feMergeNode in="blur" />
                  <feMergeNode in="SourceGraphic" />
                </feMerge>
              </filter>
            </defs>

            {/* Outer precision bezel hairlines */}
            <circle
              cx="120"
              cy="120"
              r="116"
              fill="none"
              stroke="var(--gp-border)"
              strokeWidth="1"
              opacity="0.55"
            />

            {/* Subtle inner dial ring */}
            <circle
              cx="120"
              cy="120"
              r="72"
              fill="none"
              stroke="var(--gp-border)"
              strokeWidth="1"
              strokeDasharray="3 4"
            />

            <g className="-rotate-[225deg] origin-center">
              <circle
                cx="120"
                cy="120"
                r={radius}
                fill="none"
                stroke="var(--gp-grid)"
                strokeWidth={strokeWidth}
                strokeDasharray={`${arcLength} ${circumference}`}
                strokeLinecap="round"
              />
              {hasSoc && dynamicSocColor && (
                <circle
                  cx="120"
                  cy="120"
                  r={radius}
                  fill="none"
                  stroke={dynamicSocColor}
                  strokeWidth={strokeWidth}
                  strokeDasharray={`${filledLength} ${circumference}`}
                  strokeLinecap="round"
                  filter="url(#gp-arc-glow)"
                  style={{ transition: 'stroke-dasharray 380ms cubic-bezier(0.16, 1, 0.3, 1), stroke 220ms ease' }}
                />
              )}
            </g>

            {ticks.map((t) => (
              <line
                key={t.pct}
                x1={t.x1}
                y1={t.y1}
                x2={t.x2}
                y2={t.y2}
                stroke={t.active ? solidAccent : 'var(--gp-text-muted)'}
                strokeWidth={t.pct % 50 === 0 ? 2.4 : t.isMajor ? 1.5 : 1}
                strokeLinecap="round"
                opacity={t.active ? 0.92 : t.isMajor ? 0.42 : 0.22}
              />
            ))}
          </svg>

          <div className="absolute inset-0 flex flex-col items-center justify-center text-center pt-2">
            <span className="text-[10px] font-mono font-semibold tracking-[0.18em] uppercase gp-muted">
              State of Charge
            </span>
            <div className="mt-1 flex items-baseline">
              <span className="font-mono text-5xl font-bold tracking-tight tabular-nums">
                {hasSoc ? clampedSoc.toFixed(1) : '--'}
              </span>
              <span className="ml-1 font-mono text-base font-medium gp-muted">
                %
              </span>
            </div>

            <div className={`mt-2.5 inline-flex items-center gap-1.5 text-xs font-semibold ${flowClass}`}>
              {!hasSoc ? (
                <Minus className="w-3.5 h-3.5" />
              ) : isCharging ? (
                <ArrowUpRight className="w-3.5 h-3.5" />
              ) : isDischarging ? (
                <ArrowDownRight className="w-3.5 h-3.5" />
              ) : (
                <BatteryCharging className="w-3.5 h-3.5" />
              )}
              <span>{flowLabel}</span>
            </div>
          </div>
        </div>

        {/* 10% discrete segment bar */}
        <div className="w-56 space-y-1.5">
          <div className="grid grid-cols-10 gap-1">
            {Array.from({ length: 10 }, (_, idx) => {
              const lit = idx < litTenPercentSteps;
              const stepColor =
                isCriticalLow || hasProtectionFault
                  ? 'var(--gp-danger)'
                  : idx < 3
                  ? 'var(--gp-positive)'
                  : idx < 7
                  ? 'var(--gp-accent)'
                  : 'var(--gp-accent-2)';
              return (
                <div
                  key={idx}
                  title={`${(idx + 1) * 10}%`}
                  className="h-1.5 rounded-xs transition-colors duration-300"
                  style={{ backgroundColor: lit ? stepColor : 'var(--gp-grid)' }}
                />
              );
            })}
          </div>
          <div className="flex justify-between font-mono text-[10px] gp-muted">
            <span>0%</span>
            <span>50%</span>
            <span>100%</span>
          </div>
        </div>
      </div>
      </div>

      {/* Primary Energy KPI Cards */}
      <div className="flex-1 w-full grid grid-cols-1 sm:grid-cols-2 gap-4">
        <div className="gp-inset border rounded-xl p-4 flex flex-col justify-between">
          <div className="flex items-center justify-between text-xs gp-muted">
            <span className="font-medium">Pack Terminal Voltage</span>
            <span className="font-mono text-[10px] gp-accent-text font-semibold">DC BUS</span>
          </div>
          <div className="mt-2 font-mono text-3xl font-bold tracking-tight tabular-nums">
            {hasVoltage ? packVoltageV.toFixed(2) : '--'}
            <span className="ml-1.5 text-sm font-normal gp-muted">V</span>
          </div>
          <div className="mt-2 pt-2 border-t gp-border text-[11px] font-mono gp-muted flex items-center justify-between">
            <span>8S LiFePO4 nominal</span>
            <span>25.6 V</span>
          </div>
        </div>

        <div className="gp-inset border rounded-xl p-4 flex flex-col justify-between">
          <div className="flex items-center justify-between text-xs gp-muted">
            <span className="font-medium">Pack Current</span>
            <span className={`font-mono text-[10px] font-semibold ${flowClass}`}>
              {!hasCurrent ? 'IDLE' : isCharging ? 'INFLOW' : isDischarging ? 'LOAD' : 'ZERO'}
            </span>
          </div>
          <div
            className={`mt-2 font-mono text-3xl font-bold tracking-tight tabular-nums ${
              isCharging
                ? 'text-emerald-600 dark:text-emerald-400'
                : isDischarging
                ? 'gp-accent-text'
                : ''
            }`}
          >
            {hasCurrent
              ? packCurrentA > 0
                ? `+${packCurrentA.toFixed(2)}`
                : packCurrentA.toFixed(2)
              : '--'}
            <span className="ml-1.5 text-sm font-normal gp-muted">A</span>
          </div>
          <div className="mt-2 pt-2 border-t gp-border text-[11px] font-mono gp-muted">
            {!hasCurrent
              ? 'Waiting for live sample'
              : isCharging
              ? 'Charging energy into battery'
              : isDischarging
              ? 'Supplying connected load'
              : 'Balanced float / idle'}
          </div>
        </div>

        <div className="gp-inset border rounded-xl p-4 flex flex-col justify-between">
          <div className="flex items-center justify-between text-xs gp-muted">
            <span className="font-medium">Instantaneous Power</span>
            <Zap className="w-3.5 h-3.5 gp-accent-text" />
          </div>
          <div className="mt-2 font-mono text-3xl font-bold tracking-tight tabular-nums">
            {powerSign}
            {formattedPower}
            <span className="ml-1.5 text-sm font-normal gp-muted">
              {powerUnit}
            </span>
          </div>
          <div className="mt-2 pt-2 border-t gp-border text-[11px] font-mono gp-muted">
            {packPowerW !== null && Number.isFinite(packPowerW)
              ? isCharging
                ? 'Net charge power'
                : isDischarging
                ? 'Net discharge power'
                : 'Zero net draw'
              : 'Derived from real V × I'}
          </div>
        </div>

        <div className="gp-inset border rounded-xl p-4 flex flex-col justify-between">
          <div className="flex items-center justify-between text-xs gp-muted">
            <span className="font-medium">Stored Energy Reserve</span>
            <span className="font-mono text-[10px] gp-accent-text font-semibold">
              {remainingWh !== null ? `${(remainingWh / 1000).toFixed(2)} kWh` : '-- kWh'}
            </span>
          </div>
          <div className="mt-2 font-mono text-2xl sm:text-3xl font-bold tracking-tight tabular-nums">
            {remainingAh !== null && Number.isFinite(remainingAh) ? remainingAh.toFixed(1) : '--'}
            <span className="mx-1 text-sm font-normal gp-muted">/</span>
            <span className="text-lg font-medium gp-muted">
              {nominalAh !== null && Number.isFinite(nominalAh) && nominalAh > 0
                ? nominalAh.toFixed(0)
                : '--'}{' '}
              Ah
            </span>
          </div>
          <div className="mt-2 pt-2 border-t gp-border text-[11px] font-mono gp-muted flex items-center justify-between">
            <span>Rated capacity</span>
            <span>{nominalWh !== null ? `${Math.round(nominalWh).toLocaleString()} Wh` : '-- Wh'}</span>
          </div>
        </div>
      </div>
    </div>
  );
};
