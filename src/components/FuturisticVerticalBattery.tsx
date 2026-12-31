import React from 'react';
import { ArrowDown, ArrowUp, Battery, Minus, ShieldAlert } from 'lucide-react';

interface FuturisticVerticalBatteryProps {
  socPercent: number | null;
  packVoltageV: number | null;
  packCurrentA: number | null;
  packPowerW: number | null;
  remainingAh: number | null;
  nominalAh: number | null;
  hasProtectionFault?: boolean;
  powerUnit: 'W' | 'kW';
}

/**
 * Futuristic physical battery visualization driven exclusively by genuine
 * JK BMS telemetry. Displayed alongside the preserved circular SOC gauge.
 */
export const FuturisticVerticalBattery: React.FC<FuturisticVerticalBatteryProps> = ({
  socPercent,
  packVoltageV,
  packCurrentA,
  remainingAh,
  nominalAh,
  hasProtectionFault = false,
}) => {
  const hasSoc = socPercent !== null && Number.isFinite(socPercent);
  const clampedSoc = hasSoc ? Math.max(0, Math.min(100, socPercent)) : 0;
  const hasCurrent = packCurrentA !== null && Number.isFinite(packCurrentA);
  const isCharging = hasSoc && hasCurrent && packCurrentA > 0.15;
  const isDischarging = hasSoc && hasCurrent && packCurrentA < -0.15;
  const isCriticalLow = hasSoc && clampedSoc <= 15;
  const isWarningLow = hasSoc && clampedSoc > 15 && clampedSoc <= 30;

  // Emerald energy illumination for healthy SOC, shifting respectfully for fault/critical states
  const energyPalette = !hasSoc
    ? {
        top: '#334155',
        mid: '#1E293B',
        bottom: '#0F172A',
        glow: 'rgba(100, 116, 139, 0.25)',
        edge: 'rgba(148, 163, 184, 0.35)',
        textClass: 'gp-muted',
        particle: '#94A3B8',
      }
    : hasProtectionFault || isCriticalLow
    ? {
        top: '#FB7185',
        mid: '#EF4444',
        bottom: '#991B1B',
        glow: 'rgba(239, 68, 68, 0.55)',
        edge: 'rgba(248, 113, 113, 0.65)',
        textClass: 'text-rose-500 dark:text-rose-400',
        particle: '#FECACA',
      }
    : isWarningLow
    ? {
        top: '#FCD34D',
        mid: '#F59E0B',
        bottom: '#B45309',
        glow: 'rgba(245, 158, 11, 0.45)',
        edge: 'rgba(6, 182, 212, 0.55)',
        textClass: 'text-amber-500 dark:text-amber-400',
        particle: '#FEF3C7',
      }
    : {
        top: '#34D399',
        mid: '#10B981',
        bottom: '#047857',
        glow: 'rgba(16, 185, 129, 0.52)',
        edge: 'rgba(6, 182, 212, 0.72)',
        textClass: 'text-emerald-600 dark:text-emerald-400',
        particle: '#67E8F9',
      };

  const statusLabel = !hasSoc
    ? 'Offline'
    : hasProtectionFault
    ? 'Fault'
    : isCharging
    ? 'Charging'
    : isDischarging
    ? 'Discharging'
    : 'Standby';

  const particles = [
    { left: '16%', size: 4, delay: '0s', duration: '2.6s' },
    { left: '34%', size: 3, delay: '0.7s', duration: '3.0s' },
    { left: '52%', size: 5, delay: '1.3s', duration: '2.5s' },
    { left: '68%', size: 3, delay: '0.4s', duration: '3.2s' },
    { left: '82%', size: 4, delay: '1.8s', duration: '2.8s' },
  ];

  return (
    <div className="relative flex flex-col items-center justify-between gap-3 gp-inset border rounded-2xl px-4 py-4 w-full sm:w-[206px] shrink-0 overflow-hidden">
      {/* Subtle ambient backlight synced to genuine battery state */}
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-x-4 bottom-6 h-32 rounded-full blur-2xl opacity-35 transition-opacity duration-500"
        style={{ backgroundColor: energyPalette.mid }}
      />

      {/* Top micro header */}
      <div className="relative z-10 w-full flex items-center justify-between text-[10px] font-mono uppercase tracking-wider gp-muted">
        <span className="inline-flex items-center gap-1">
          <Battery className="w-3 h-3 text-cyan-500" />
          Pack Cell Core
        </span>
        <span className={energyPalette.textClass}>
          {hasSoc ? (isCharging ? 'IN' : isDischarging ? 'OUT' : 'IDLE') : '--'}
        </span>
      </div>

      {/* Realistic Vertical Battery Capsule */}
      <div className="relative z-10 flex flex-col items-center mt-0.5">
        {/* Top Machined Terminals */}
        <div className="flex items-end justify-center gap-6 mb-[-2px] z-20">
          {/* Negative terminal */}
          <div className="flex flex-col items-center">
            <div
              className="w-5 h-2 rounded-t-[3px] border border-white/20"
              style={{ background: 'var(--gp-metallic-cap)' }}
            />
            <div className="w-6.5 h-1 rounded-t-[2px] bg-cyan-400/40" />
          </div>
          {/* Positive terminal */}
          <div className="flex flex-col items-center">
            <div
              className={`w-5 h-2.5 rounded-t-[3px] border border-white/25 ${
                hasSoc && (isCharging || isDischarging) ? 'gp-terminal-pulse' : ''
              }`}
              style={{
                background: 'linear-gradient(180deg, #94a3b8 0%, #475569 55%, #1e293b 100%)',
                boxShadow: hasSoc ? `0 -2px 10px ${energyPalette.edge}` : undefined,
              }}
            />
            <div
              className="w-6.5 h-1 rounded-t-[2px]"
              style={{
                background: hasSoc
                  ? 'linear-gradient(90deg, rgba(16,185,129,0.5), rgba(6,182,212,0.9), rgba(16,185,129,0.5))'
                  : 'rgba(100,116,139,0.35)',
              }}
            />
          </div>
        </div>

        {/* Outer Brushed Graphite Metallic Enclosure */}
        <div
          className="relative w-[108px] h-[186px] rounded-[18px] p-[6px] shadow-2xl border border-white/15"
          style={{
            background: 'var(--gp-metallic-casing)',
            boxShadow: `0 18px 34px -14px rgba(0, 0, 0, 0.85), inset 0 1px 0 rgba(255,255,255,0.22), 0 0 24px -12px ${energyPalette.edge}`,
          }}
        >
          {/* Side mounting ribs */}
          <div
            aria-hidden="true"
            className="absolute -left-[3px] top-8 bottom-8 w-[3px] rounded-l flex flex-col justify-between py-2"
          >
            <span className="h-6 rounded-l bg-slate-500/50 border-l border-white/20" />
            <span className="h-6 rounded-l bg-slate-500/50 border-l border-white/20" />
          </div>
          <div
            aria-hidden="true"
            className="absolute -right-[3px] top-8 bottom-8 w-[3px] rounded-r flex flex-col justify-between py-2"
          >
            <span className="h-6 rounded-r bg-slate-500/50 border-r border-white/20" />
            <span className="h-6 rounded-r bg-slate-500/50 border-r border-white/20" />
          </div>

          {/* Inner Cyan Edge Illuminated Glass Chamber */}
          <div
            className="gp-energy-chamber relative w-full h-full rounded-[13px] overflow-hidden border"
            style={{ borderColor: energyPalette.edge }}
          >
            {/* Refined vertical cyan edge light rails */}
            <div
              aria-hidden="true"
              className="pointer-events-none absolute inset-y-2 left-[1px] w-[2px] rounded-full opacity-70"
              style={{
                background: hasSoc
                  ? 'linear-gradient(180deg, rgba(6,182,212,0.85), rgba(16,185,129,0.35), rgba(6,182,212,0.85))'
                  : 'rgba(100,116,139,0.2)',
              }}
            />
            <div
              aria-hidden="true"
              className="pointer-events-none absolute inset-y-2 right-[1px] w-[2px] rounded-full opacity-70"
              style={{
                background: hasSoc
                  ? 'linear-gradient(180deg, rgba(6,182,212,0.85), rgba(16,185,129,0.35), rgba(6,182,212,0.85))'
                  : 'rgba(100,116,139,0.2)',
              }}
            />

            {/* Subtle internal segment grid */}
            <div className="pointer-events-none absolute inset-0 z-10 flex flex-col justify-between py-3 px-2">
              {[100, 75, 50, 25, 0].map((mark) => (
                <div key={mark} className="flex items-center justify-between gap-1">
                  <span className="w-2 h-px bg-cyan-200/35" />
                  <span className="flex-1 border-t border-dashed border-cyan-100/12" />
                  <span className="w-2 h-px bg-cyan-200/35" />
                </div>
              ))}
            </div>

            {/* Energy Fill Chamber */}
            {hasSoc && clampedSoc > 0 && (
              <div
                className="absolute inset-x-0 bottom-0 transition-[height] duration-700 ease-out"
                style={{
                  height: `${clampedSoc}%`,
                  background: `linear-gradient(180deg, ${energyPalette.top} 0%, ${energyPalette.mid} 45%, ${energyPalette.bottom} 100%)`,
                  boxShadow: `0 -6px 18px ${energyPalette.glow}`,
                }}
              >
                {/* Animated luminous meniscus wave along top crest */}
                <div className="pointer-events-none absolute -top-[7px] left-0 w-[200%] h-[10px] overflow-hidden opacity-90">
                  <svg
                    viewBox="0 0 200 10"
                    preserveAspectRatio="none"
                    className="w-full h-full gp-liquid-wave"
                  >
                    <path
                      d="M0 5 Q 12.5 0, 25 5 T 50 5 T 75 5 T 100 5 T 125 5 T 150 5 T 175 5 T 200 5 L 200 10 L 0 10 Z"
                      fill={energyPalette.top}
                    />
                  </svg>
                </div>

                {/* Soft glowing cyan/white surface highlight line */}
                <div
                  className="pointer-events-none absolute inset-x-1 top-0 h-[2px] rounded-full opacity-80"
                  style={{
                    background:
                      'linear-gradient(90deg, transparent, rgba(236,254,255,0.95), transparent)',
                  }}
                />

                {/* Subtle internal upward shimmer band during active charging */}
                {isCharging && (
                  <div
                    aria-hidden="true"
                    className="pointer-events-none absolute inset-x-0 bottom-0 h-16 gp-energy-sheen"
                    style={{
                      background:
                        'linear-gradient(180deg, transparent, rgba(236,254,255,0.32), transparent)',
                    }}
                  />
                )}

                {/* Real charging / discharging energy particles */}
                {(isCharging || isDischarging) && (
                  <div className="pointer-events-none absolute inset-0 overflow-hidden">
                    {particles.map((pt, idx) => (
                      <span
                        key={idx}
                        className={isCharging ? 'gp-particle-up' : 'gp-particle-down'}
                        style={{
                          position: 'absolute',
                          left: pt.left,
                          bottom: '8%',
                          width: `${pt.size}px`,
                          height: `${pt.size}px`,
                          borderRadius: '9999px',
                          backgroundColor: energyPalette.particle,
                          boxShadow: `0 0 8px ${energyPalette.particle}`,
                          animationDelay: pt.delay,
                          animationDuration: pt.duration,
                        }}
                      />
                    ))}
                  </div>
                )}
              </div>
            )}

            {/* Glass cylindrical specular streak */}
            <div
              aria-hidden="true"
              className="pointer-events-none absolute inset-y-0 left-2 w-3.5 bg-gradient-to-r from-white/18 via-white/8 to-transparent z-20"
            />
            <div
              aria-hidden="true"
              className="pointer-events-none absolute inset-y-0 right-2 w-1.5 bg-gradient-to-l from-cyan-300/18 to-transparent z-20"
            />

            {/* Crisp central live SOC readout */}
            <div className="relative z-30 w-full h-full flex flex-col items-center justify-center">
              <div className="px-2 py-1 rounded-lg bg-slate-950/65 backdrop-blur-[3px] border border-white/15 shadow-lg text-center">
                <div className="font-mono text-2xl font-extrabold leading-none text-white tabular-nums tracking-tight">
                  {hasSoc ? `${Math.round(clampedSoc)}%` : '--%'}
                </div>
                <div className="mt-1 text-[9px] font-mono uppercase tracking-[0.14em] text-cyan-200/90">
                  {hasSoc ? 'LIVE SOC' : 'NO DATA'}
                </div>
              </div>
            </div>
          </div>
        </div>

        {/* Lower base chassis plate */}
        <div
          className="w-[92px] h-[5px] mt-[2px] rounded-b-md border-x border-b border-white/15"
          style={{ background: 'var(--gp-metallic-cap)' }}
        />
      </div>

      {/* Real-time status & measured pack reserve footer */}
      <div className="relative z-10 w-full space-y-1.5 text-center">
        <div
          className={`inline-flex items-center justify-center gap-1 font-mono text-[11px] font-semibold ${energyPalette.textClass}`}
        >
          {hasProtectionFault ? (
            <ShieldAlert className="w-3.5 h-3.5" />
          ) : isCharging ? (
            <ArrowUp className="w-3.5 h-3.5" />
          ) : isDischarging ? (
            <ArrowDown className="w-3.5 h-3.5" />
          ) : (
            <Minus className="w-3.5 h-3.5" />
          )}
          <span>{statusLabel}</span>
        </div>
        <div className="grid grid-cols-2 gap-1.5 text-[10px] font-mono pt-1 border-t gp-border">
          <div>
            <div className="gp-muted">Pack</div>
            <div className="font-semibold tabular-nums">
              {packVoltageV !== null && Number.isFinite(packVoltageV)
                ? `${packVoltageV.toFixed(1)} V`
                : '-- V'}
            </div>
          </div>
          <div>
            <div className="gp-muted">Reserve</div>
            <div className="font-semibold tabular-nums">
              {remainingAh !== null && Number.isFinite(remainingAh)
                ? nominalAh !== null && Number.isFinite(nominalAh) && nominalAh > 0
                  ? `${remainingAh.toFixed(0)}/${nominalAh.toFixed(0)}Ah`
                  : `${remainingAh.toFixed(0)} Ah`
                : '-- Ah'}
            </div>
          </div>
        </div>
      </div>
    </div>
  );
};
