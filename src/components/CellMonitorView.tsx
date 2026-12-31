import React from 'react';
import { ArrowDown, ArrowUp, Battery, Scale, ShieldAlert, Zap } from 'lucide-react';
import { PipelinePathDiagnostic } from '../services/firebaseSyncService';
import { TelemetryHealthEvaluation } from '../services/webBleService';
import { BmsTelemetry, HistoryPoint } from '../types/bms';
import { PipelineDiagnosticsPanel } from './PipelineDiagnosticsPanel';

interface CellMonitorViewProps {
  telemetry: BmsTelemetry | null;
  history: HistoryPoint[];
  health?: TelemetryHealthEvaluation;
  lastRemoteTelemetry?: BmsTelemetry | null;
  lastTelemetrySource?: 'rtdb_onValue' | 'firestore_onSnapshot' | null;
  lastTelemetryIso?: string | null;
  pipelineDiagnostics?: PipelinePathDiagnostic[];
  selectedDeviceId?: string;
}

export const CellMonitorView: React.FC<CellMonitorViewProps> = ({
  telemetry,
  history,
  health,
  lastRemoteTelemetry = null,
  lastTelemetrySource = null,
  lastTelemetryIso = null,
  pipelineDiagnostics = [],
  selectedDeviceId = '',
}) => {
  const cells = telemetry?.cells ?? null;
  const cellCount = telemetry?.cellCount ?? 8;
  const minDomain = telemetry
    ? Math.max(1.8, Math.floor((telemetry.cellMinV - 0.15) * 10) / 10)
    : 2.5;
  const maxDomain = telemetry
    ? Math.min(4.4, Math.ceil((telemetry.cellMaxV + 0.15) * 10) / 10)
    : 3.65;
  const domainSpan = Math.max(0.2, maxDomain - minDomain);

  const avgLinePercent = telemetry
    ? Math.max(8, Math.min(94, ((telemetry.cellAvgV - minDomain) / domainSpan) * 100))
    : null;

  const stdDevMv =
    telemetry && cells && cells.length > 0
      ? Math.round(
          Math.sqrt(
            cells.reduce((acc, c) => acc + Math.pow(c.voltageV - telemetry.cellAvgV, 2), 0) /
              cells.length
          ) * 1000
        )
      : null;

  const waitingSlots = Array.from({ length: cellCount }, (_, idx) => idx + 1);
  const spreadTone = !telemetry
    ? 'gp-muted'
    : telemetry.cellDiffMv <= 15
    ? 'text-emerald-600 dark:text-emerald-400'
    : telemetry.cellDiffMv <= 40
    ? 'gp-accent-text'
    : 'text-amber-600 dark:text-amber-400';

  const maxAbsDeviation =
    cells && cells.length > 0
      ? Math.max(10, ...cells.map((c) => Math.abs(c.deltaFromAvgMv)))
      : 20;

  return (
    <div className="space-y-6">
      {/* Live Status Strip */}
      <div
        className={`rounded-2xl border px-4 py-3 text-xs font-mono flex flex-wrap items-center justify-between gap-2 ${
          telemetry
            ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
            : 'gp-inset gp-muted'
        }`}
      >
        <span className="inline-flex items-center gap-2">
          <Battery className="w-4 h-4 shrink-0" />
          <span>
            {telemetry
              ? `Live ${cellCount}S Cell Bank Telemetry · ${telemetry.protocolDetected ?? 'JK02'} · ${telemetry.timestampIso.replace('T', ' ').slice(0, 19)}`
              : 'Waiting for genuine JK BMS per-cell telemetry — zero simulated values displayed'}
          </span>
        </span>
        {telemetry && (
          <span className="font-semibold">
            {telemetry.isBalancingActive
              ? `Active Balance: ${telemetry.balancingCurrentA.toFixed(2)} A`
              : 'Balancer Standby'}
          </span>
        )}
      </div>

      {/* Pack Cell Summary KPIs */}
      <div className="grid grid-cols-2 lg:grid-cols-5 gap-3.5">
        <div className="gp-surface gp-card-interactive border rounded-2xl p-4">
          <div className="text-[11px] font-medium gp-muted flex items-center gap-1.5">
            <ArrowUp className="w-3.5 h-3.5 text-emerald-500" />
            Highest Cell
          </div>
          <div className="mt-1.5 font-mono text-2xl font-extrabold text-emerald-600 dark:text-emerald-400 tabular-nums">
            {telemetry ? `${telemetry.cellMaxV.toFixed(3)} V` : '-- V'}
          </div>
          <div className="mt-0.5 text-[10px] font-mono gp-muted">
            {cells ? `Cell ${cells.find((c) => c.isHighest)?.cellNumber ?? '--'}` : 'Awaiting'}
          </div>
        </div>

        <div className="gp-surface gp-card-interactive border rounded-2xl p-4">
          <div className="text-[11px] font-medium gp-muted flex items-center gap-1.5">
            <ArrowDown className="w-3.5 h-3.5 gp-accent-text" />
            Lowest Cell
          </div>
          <div className="mt-1.5 font-mono text-2xl font-extrabold gp-accent-text tabular-nums">
            {telemetry ? `${telemetry.cellMinV.toFixed(3)} V` : '-- V'}
          </div>
          <div className="mt-0.5 text-[10px] font-mono gp-muted">
            {cells ? `Cell ${cells.find((c) => c.isLowest)?.cellNumber ?? '--'}` : 'Awaiting'}
          </div>
        </div>

        <div className="gp-surface gp-card-interactive border rounded-2xl p-4">
          <div className="text-[11px] font-medium gp-muted flex items-center gap-1.5">
            <Scale className="w-3.5 h-3.5 gp-accent-text" />
            Average Cell
          </div>
          <div className="mt-1.5 font-mono text-2xl font-extrabold tabular-nums">
            {telemetry ? `${telemetry.cellAvgV.toFixed(3)} V` : '-- V'}
          </div>
          <div className="mt-0.5 text-[10px] font-mono gp-muted">
            Std dev: {stdDevMv !== null ? `${stdDevMv} mV` : '-- mV'}
          </div>
        </div>

        <div className="gp-surface gp-card-interactive border rounded-2xl p-4">
          <div className="text-[11px] font-medium gp-muted flex items-center gap-1.5">
            <ShieldAlert className="w-3.5 h-3.5 text-amber-500" />
            Cell Imbalance
          </div>
          <div className={`mt-1.5 font-mono text-2xl font-extrabold tabular-nums ${spreadTone}`}>
            {telemetry ? `${telemetry.cellDiffMv} mV` : '-- mV'}
          </div>
          <div className="mt-0.5 text-[10px] font-mono gp-muted">
            {!telemetry
              ? 'Max − Min delta'
              : telemetry.cellDiffMv <= 15
              ? 'Optimal balance'
              : telemetry.cellDiffMv <= 40
              ? 'Nominal spread'
              : 'Monitor spread'}
          </div>
        </div>

        <div className="gp-surface gp-card-interactive border rounded-2xl p-4 col-span-2 lg:col-span-1">
          <div className="text-[11px] font-medium gp-muted flex items-center gap-1.5">
            <Zap className="w-3.5 h-3.5 text-amber-500" />
            Active Balancing
          </div>
          <div className="mt-1.5 font-mono text-2xl font-extrabold tabular-nums">
            {telemetry
              ? telemetry.isBalancingActive
                ? `${telemetry.balancingCurrentA.toFixed(2)} A`
                : '0.00 A'
              : '-- A'}
          </div>
          <div className="mt-0.5 text-[10px] font-mono gp-muted">
            {telemetry ? (telemetry.balancerEnabled ? 'Balancer Armed' : 'Balancer Off') : 'Awaiting'}
          </div>
        </div>
      </div>

      {/* Futuristic Horizontal Battery-Cell Rack Visualization */}
      <section className="gp-hero-stage border rounded-2xl p-5 space-y-4 overflow-hidden relative">
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0 gp-telemetry-grid opacity-45"
        />

        <div className="relative z-10 flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="font-display text-sm font-bold tracking-tight">
              {cellCount}-Cell Prismatic Bank Visualizer
            </h2>
            <p className="text-xs gp-muted mt-0.5">
              Live chamber height reflects cell voltage relative to pack scale ({minDomain.toFixed(2)} V – {maxDomain.toFixed(2)} V)
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-3 text-[11px] font-mono">
            <span className="inline-flex items-center gap-1.5">
              <span className="w-2.5 h-2.5 rounded-sm bg-emerald-500 shadow-[0_0_8px_#10B981]" />
              Highest
            </span>
            <span className="inline-flex items-center gap-1.5">
              <span className="w-2.5 h-2.5 rounded-sm bg-cyan-500 shadow-[0_0_8px_#06B6D4]" />
              Lowest
            </span>
            <span className="inline-flex items-center gap-1.5">
              <span className="w-2.5 h-2.5 rounded-sm bg-amber-500 shadow-[0_0_8px_#F59E0B]" />
              Balancing
            </span>
            {telemetry && (
              <span className="inline-flex items-center gap-1.5 gp-muted">
                <span className="w-3 border-t-2 border-dashed border-cyan-400" />
                Avg {telemetry.cellAvgV.toFixed(3)}V
              </span>
            )}
          </div>
        </div>

        <div className="relative z-10 pt-3">
          {/* Reference Average Line across full rack */}
          {avgLinePercent !== null && (
            <div
              aria-hidden="true"
              className="pointer-events-none hidden sm:block absolute left-0 right-0 z-20 border-t border-dashed border-cyan-400/75"
              style={{
                bottom: `calc(54px + ${(avgLinePercent / 100) * 168}px)`,
              }}
            >
              <span className="absolute right-0 -top-4 px-1.5 py-0.5 rounded text-[9px] font-mono font-bold bg-cyan-500/20 text-cyan-400 border border-cyan-500/40">
                AVG {telemetry?.cellAvgV.toFixed(3)}V
              </span>
            </div>
          )}

          {/* Horizontal Rack of Sculpted Metallic Battery Cells */}
          <div
            className="grid gap-3 items-end"
            style={{
              gridTemplateColumns: `repeat(${Math.min(8, Math.max(4, cellCount))}, minmax(0, 1fr))`,
            }}
          >
            {cells
              ? cells.map((cell) => {
                  const pct = Math.max(
                    8,
                    Math.min(100, ((cell.voltageV - minDomain) / domainSpan) * 100)
                  );
                  const palette = cell.isBalancing
                    ? {
                        top: '#FCD34D',
                        mid: '#F59E0B',
                        bot: '#B45309',
                        edge: 'rgba(245, 158, 11, 0.72)',
                        label: 'text-amber-500 dark:text-amber-400',
                        tag: 'BAL',
                      }
                    : cell.isHighest
                    ? {
                        top: '#34D399',
                        mid: '#10B981',
                        bot: '#047857',
                        edge: 'rgba(16, 185, 129, 0.75)',
                        label: 'text-emerald-600 dark:text-emerald-400',
                        tag: 'MAX',
                      }
                    : cell.isLowest
                    ? {
                        top: '#67E8F9',
                        mid: '#06B6D4',
                        bot: '#0E7490',
                        edge: 'rgba(6, 182, 212, 0.75)',
                        label: 'text-cyan-600 dark:text-cyan-400',
                        tag: 'MIN',
                      }
                    : {
                        top: '#34D399',
                        mid: '#0D9488',
                        bot: '#0F766E',
                        edge: 'rgba(6, 182, 212, 0.35)',
                        label: 'gp-muted',
                        tag: '',
                      };

                  return (
                    <div key={cell.cellNumber} className="flex flex-col items-center gap-1.5 group">
                      {/* Voltage readout above cell */}
                      <div className="font-mono text-[11px] font-bold tabular-nums">
                        {cell.voltageV.toFixed(3)}
                        <span className="text-[9px] font-normal gp-muted">V</span>
                      </div>

                      {/* Machined top terminal */}
                      <div
                        className="w-6 h-2 rounded-t-[3px] border border-white/25"
                        style={{ background: 'var(--gp-metallic-cap)' }}
                      />

                      {/* Brushed Metallic Cell Chamber */}
                      <div
                        className="relative w-full max-w-[74px] h-[168px] -mt-1.5 rounded-xl p-[4px] border transition-transform duration-200 group-hover:-translate-y-1"
                        style={{
                          background: 'var(--gp-metallic-casing)',
                          borderColor: palette.edge,
                          boxShadow:
                            cell.isHighest || cell.isLowest || cell.isBalancing
                              ? `0 0 22px -8px ${palette.edge}, 0 12px 24px -14px rgba(0,0,0,0.85)`
                              : '0 10px 22px -14px rgba(0,0,0,0.75)',
                        }}
                      >
                        <div className="gp-energy-chamber relative w-full h-full rounded-[8px] overflow-hidden">
                          {/* Live Energy Fill */}
                          <div
                            className="absolute inset-x-0 bottom-0 transition-[height] duration-700 ease-out"
                            style={{
                              height: `${pct}%`,
                              background: `linear-gradient(180deg, ${palette.top} 0%, ${palette.mid} 45%, ${palette.bot} 100%)`,
                              boxShadow: `0 -4px 14px ${palette.edge}`,
                            }}
                          >
                            <div
                              className="absolute inset-x-0 top-0 h-[2px] opacity-85"
                              style={{
                                background:
                                  'linear-gradient(90deg, transparent, rgba(255,255,255,0.9), transparent)',
                              }}
                            />
                          </div>

                          {/* Specular glass reflection */}
                          <div className="pointer-events-none absolute inset-y-0 left-1 w-2 bg-gradient-to-r from-white/18 to-transparent" />

                          {/* Subtle delta overlay */}
                          <div className="relative z-10 w-full h-full flex items-end justify-center pb-1.5">
                            <span className="px-1 py-0.5 rounded bg-slate-950/60 font-mono text-[9px] font-bold text-white tabular-nums">
                              {cell.deltaFromAvgMv > 0 ? `+${cell.deltaFromAvgMv}` : cell.deltaFromAvgMv}
                            </span>
                          </div>
                        </div>
                      </div>

                      {/* Cell index & role tag */}
                      <div className="text-center leading-tight">
                        <div className="font-mono text-xs font-extrabold">C{cell.cellNumber}</div>
                        <div className={`font-mono text-[9px] font-bold tracking-wider min-h-[12px] ${palette.label}`}>
                          {palette.tag || `${cell.deltaFromAvgMv > 0 ? '+' : ''}${cell.deltaFromAvgMv}mV`}
                        </div>
                      </div>
                    </div>
                  );
                })
              : waitingSlots.map((slot) => (
                  <div key={slot} className="flex flex-col items-center gap-1.5 opacity-60">
                    <div className="font-mono text-[11px] gp-muted">-- V</div>
                    <div
                      className="w-6 h-2 rounded-t-[3px] border border-white/10"
                      style={{ background: 'var(--gp-metallic-cap)' }}
                    />
                    <div
                      className="relative w-full max-w-[74px] h-[168px] -mt-1.5 rounded-xl p-[4px] border border-dashed gp-border"
                      style={{ background: 'var(--gp-inset)' }}
                    >
                      <div className="w-full h-full rounded-[8px] gp-energy-chamber flex items-center justify-center">
                        <span className="font-mono text-[10px] gp-muted">--</span>
                      </div>
                    </div>
                    <div className="font-mono text-xs font-bold gp-muted">C{slot}</div>
                  </div>
                ))}
          </div>
        </div>
      </section>

      {/* Individual Technical Cell Diagnostic Panels */}
      {cells && cells.length > 0 && (
        <section className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3.5">
          {cells.map((cell) => {
            const devRatio = Math.min(100, (Math.abs(cell.deltaFromAvgMv) / maxAbsDeviation) * 100);
            const accentColor = cell.isBalancing
              ? '#F59E0B'
              : cell.isHighest
              ? '#10B981'
              : cell.isLowest
              ? '#06B6D4'
              : '#14B8A6';
            return (
              <div
                key={cell.cellNumber}
                className="gp-surface gp-card-interactive border rounded-2xl p-4 space-y-3"
                style={{
                  borderColor:
                    cell.isHighest || cell.isLowest || cell.isBalancing ? accentColor : undefined,
                }}
              >
                <div className="flex items-center justify-between gap-2">
                  <span className="font-display text-sm font-bold flex items-center gap-2">
                    <span
                      className="w-2.5 h-2.5 rounded-full"
                      style={{ backgroundColor: accentColor, boxShadow: `0 0 8px ${accentColor}` }}
                    />
                    Cell {cell.cellNumber}
                  </span>
                  <span
                    className="font-mono text-[10px] font-bold uppercase tracking-wider px-1.5 py-0.5 rounded border"
                    style={{
                      color: accentColor,
                      borderColor: `${accentColor}66`,
                      backgroundColor: `${accentColor}1A`,
                    }}
                  >
                    {cell.isBalancing
                      ? 'BALANCING'
                      : cell.isHighest
                      ? 'HIGHEST'
                      : cell.isLowest
                      ? 'LOWEST'
                      : 'NOMINAL'}
                  </span>
                </div>

                <div className="flex items-baseline justify-between gap-2">
                  <span className="font-mono text-2xl font-extrabold tabular-nums">
                    {cell.voltageV.toFixed(3)}
                    <span className="ml-1 text-xs font-normal gp-muted">V</span>
                  </span>
                  <span
                    className={`font-mono text-xs font-bold tabular-nums ${
                      cell.deltaFromAvgMv > 0
                        ? 'text-emerald-600 dark:text-emerald-400'
                        : cell.deltaFromAvgMv < 0
                        ? 'gp-accent-text'
                        : 'gp-muted'
                    }`}
                  >
                    {cell.deltaFromAvgMv > 0 ? `+${cell.deltaFromAvgMv}` : cell.deltaFromAvgMv} mV
                  </span>
                </div>

                {/* Centered Deviation Bar vs Pack Average */}
                <div className="space-y-1">
                  <div className="relative h-2 rounded-full gp-inset border overflow-hidden">
                    <div className="absolute inset-y-0 left-1/2 w-px bg-slate-500/50 z-10" />
                    <div
                      className="absolute inset-y-0 transition-all duration-500"
                      style={{
                        backgroundColor: accentColor,
                        boxShadow: `0 0 8px ${accentColor}`,
                        width: `${devRatio / 2}%`,
                        left: cell.deltaFromAvgMv >= 0 ? '50%' : `${50 - devRatio / 2}%`,
                      }}
                    />
                  </div>
                  <div className="flex justify-between text-[10px] font-mono gp-muted">
                    <span>Min {cell.minRecordedV.toFixed(3)}V</span>
                    <span>Max {cell.maxRecordedV.toFixed(3)}V</span>
                  </div>
                </div>

                <div className="pt-2 border-t gp-border flex items-center justify-between text-[11px] font-mono">
                  <span className="gp-muted">Wire Res.</span>
                  <span className="font-semibold tabular-nums">
                    {cell.wireResistanceMOhm !== null ? `${cell.wireResistanceMOhm} mΩ` : '-- mΩ'}
                  </span>
                </div>
              </div>
            );
          })}
        </section>
      )}

      {/* Detailed Cell Telemetry Table */}
      <section className="gp-surface border rounded-2xl p-5 overflow-x-auto">
        <div className="flex flex-wrap items-center justify-between gap-2 mb-4">
          <h3 className="font-display text-sm font-bold tracking-tight">
            Detailed Cell Diagnostic Matrix
          </h3>
          <span className="text-[11px] font-mono gp-muted">
            {history.length} session sample{history.length === 1 ? '' : 's'}
          </span>
        </div>
        <table className="w-full text-xs font-mono border-collapse min-w-[620px]">
          <thead>
            <tr className="border-b gp-border text-left gp-muted uppercase text-[10px] tracking-wider">
              <th className="py-2.5 px-3">Cell</th>
              <th className="py-2.5 px-3">Voltage</th>
              <th className="py-2.5 px-3">Delta vs Avg</th>
              <th className="py-2.5 px-3">Wire Res.</th>
              <th className="py-2.5 px-3">Session Min</th>
              <th className="py-2.5 px-3">Session Max</th>
              <th className="py-2.5 px-3">Status</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-[var(--gp-border)]">
            {cells
              ? cells.map((c) => (
                  <tr
                    key={c.cellNumber}
                    className={`transition-colors ${
                      c.isBalancing
                        ? 'bg-amber-500/8'
                        : c.isHighest
                        ? 'bg-emerald-500/8'
                        : c.isLowest
                        ? 'bg-cyan-500/8'
                        : 'hover:bg-black/5 dark:hover:bg-white/5'
                    }`}
                  >
                    <td className="py-2.5 px-3 font-bold">Cell {c.cellNumber}</td>
                    <td className="py-2.5 px-3 font-semibold tabular-nums">{c.voltageV.toFixed(3)} V</td>
                    <td
                      className={`py-2.5 px-3 font-semibold tabular-nums ${
                        c.deltaFromAvgMv > 0
                          ? 'text-emerald-600 dark:text-emerald-400'
                          : c.deltaFromAvgMv < 0
                          ? 'gp-accent-text'
                          : 'gp-muted'
                      }`}
                    >
                      {c.deltaFromAvgMv > 0 ? `+${c.deltaFromAvgMv}` : c.deltaFromAvgMv} mV
                    </td>
                    <td className="py-2.5 px-3 tabular-nums">
                      {c.wireResistanceMOhm !== null ? `${c.wireResistanceMOhm} mΩ` : '--'}
                    </td>
                    <td className="py-2.5 px-3 gp-muted tabular-nums">{c.minRecordedV.toFixed(3)} V</td>
                    <td className="py-2.5 px-3 gp-muted tabular-nums">{c.maxRecordedV.toFixed(3)} V</td>
                    <td className="py-2.5 px-3 font-semibold">
                      {c.isBalancing ? (
                        <span className="text-amber-500 dark:text-amber-400">Balancing</span>
                      ) : c.isHighest ? (
                        <span className="text-emerald-600 dark:text-emerald-400">Highest</span>
                      ) : c.isLowest ? (
                        <span className="gp-accent-text">Lowest</span>
                      ) : (
                        <span className="gp-muted">Nominal</span>
                      )}
                    </td>
                  </tr>
                ))
              : waitingSlots.map((slot) => (
                  <tr key={slot}>
                    <td className="py-2 px-3 gp-muted">Cell {slot}</td>
                    <td className="py-2 px-3 gp-muted">--</td>
                    <td className="py-2 px-3 gp-muted">--</td>
                    <td className="py-2 px-3 gp-muted">--</td>
                    <td className="py-2 px-3 gp-muted">--</td>
                    <td className="py-2 px-3 gp-muted">--</td>
                    <td className="py-2 px-3 gp-muted">Waiting</td>
                  </tr>
                ))}
          </tbody>
        </table>
      </section>

      {health && (pipelineDiagnostics.length > 0 || !telemetry) && (
        <PipelineDiagnosticsPanel
          compact
          deviceId={selectedDeviceId}
          diagnostics={pipelineDiagnostics}
          health={health}
          lastRemoteTelemetry={lastRemoteTelemetry}
          lastTelemetrySource={lastTelemetrySource}
          lastTelemetryIso={lastTelemetryIso}
        />
      )}
    </div>
  );
};
