import React, { useMemo, useState } from 'react';
import { Activity, Flame, Gauge, Layers, TrendingUp, Zap } from 'lucide-react';
import { HistoryPoint } from '../types/bms';
import {
  CELL_SERIES_COLORS,
  filterHistoryByRange,
  GRAPH_RANGE_LABELS,
  GraphMetric,
  GraphPreferences,
  GraphRange,
} from '../theme/bmsThemes';

interface InteractiveTelemetryGraphsProps {
  points: HistoryPoint[];
  preferences: GraphPreferences;
  onUpdatePreferences: (next: GraphPreferences) => void;
  height?: number;
  liveCycleCount?: number | null;
  lastKnownCycleCount?: number | null;
}

type ExtendedMetric = GraphMetric | 'temp' | 'cycles';

const METRIC_META: Record<
  Exclude<ExtendedMetric, 'cells' | 'cycles'>,
  {
    label: string;
    shortLabel: string;
    unit: string;
    stroke: string;
    glow: string;
    decimals: number;
    axisDecimals: number;
  }
> = {
  soc: {
    label: 'State of Charge',
    shortLabel: 'SOC',
    unit: '%',
    stroke: '#10B981',
    glow: 'rgba(16, 185, 129, 0.55)',
    decimals: 1,
    axisDecimals: 0,
  },
  voltage: {
    label: 'Battery Voltage',
    shortLabel: 'Voltage',
    unit: 'V',
    stroke: '#06B6D4',
    glow: 'rgba(6, 182, 212, 0.55)',
    decimals: 2,
    axisDecimals: 1,
  },
  current: {
    label: 'Pack Current',
    shortLabel: 'Current',
    unit: 'A',
    stroke: '#3B82F6',
    glow: 'rgba(59, 130, 246, 0.55)',
    decimals: 2,
    axisDecimals: 1,
  },
  power: {
    label: 'Pack Power',
    shortLabel: 'Power',
    unit: 'W',
    stroke: '#8B5CF6',
    glow: 'rgba(139, 92, 246, 0.55)',
    decimals: 0,
    axisDecimals: 0,
  },
  delta: {
    label: 'Cell Imbalance',
    shortLabel: 'Spread',
    unit: 'mV',
    stroke: '#F59E0B',
    glow: 'rgba(245, 158, 11, 0.55)',
    decimals: 0,
    axisDecimals: 0,
  },
  temp: {
    label: 'Battery Temp',
    shortLabel: 'Temp',
    unit: '°C',
    stroke: '#F97316',
    glow: 'rgba(249, 115, 22, 0.55)',
    decimals: 1,
    axisDecimals: 1,
  },
};

function readSingleValue(p: HistoryPoint, metric: Exclude<ExtendedMetric, 'cells' | 'cycles'>): number {
  switch (metric) {
    case 'soc':
      return p.socPercent;
    case 'voltage':
      return p.packVoltageV;
    case 'current':
      return p.packCurrentA;
    case 'power':
      return p.packPowerW;
    case 'delta':
      return p.cellDiffMv;
    case 'temp':
      return p.batteryTempC;
  }
}

function formatAxisTime(tsMs: number, range: GraphRange): string {
  const d = new Date(tsMs);
  if (range === '7d') {
    return d.toLocaleDateString(undefined, { month: 'short', day: 'numeric' });
  }
  if (range === '24h') {
    return d.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' });
  }
  return d.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit', second: '2-digit' });
}

/**
 * Generates a smooth monotone cubic SVG path across real measured points
 * without overshooting actual min/max bounds or inventing data points.
 */
function buildSmoothPath(coords: Array<{ x: number; y: number }>): string {
  if (coords.length === 0) return '';
  if (coords.length === 1) return `M ${coords[0].x.toFixed(1)} ${coords[0].y.toFixed(1)}`;
  if (coords.length === 2) {
    return `M ${coords[0].x.toFixed(1)} ${coords[0].y.toFixed(1)} L ${coords[1].x.toFixed(1)} ${coords[1].y.toFixed(1)}`;
  }

  let d = `M ${coords[0].x.toFixed(1)} ${coords[0].y.toFixed(1)}`;
  for (let i = 0; i < coords.length - 1; i++) {
    const p0 = coords[Math.max(0, i - 1)];
    const p1 = coords[i];
    const p2 = coords[i + 1];
    const p3 = coords[Math.min(coords.length - 1, i + 2)];

    const tension = 0.22;
    let cp1x = p1.x + (p2.x - p0.x) * tension;
    let cp1y = p1.y + (p2.y - p0.y) * tension;
    let cp2x = p2.x - (p3.x - p1.x) * tension;
    let cp2y = p2.y - (p3.y - p1.y) * tension;

    // Clamp control point Y inside segment vertical span so curve never overshoots data
    const minY = Math.min(p1.y, p2.y);
    const maxY = Math.max(p1.y, p2.y);
    cp1y = Math.max(minY, Math.min(maxY, cp1y));
    cp2y = Math.max(minY, Math.min(maxY, cp2y));

    d += ` C ${cp1x.toFixed(1)} ${cp1y.toFixed(1)}, ${cp2x.toFixed(1)} ${cp2y.toFixed(1)}, ${p2.x.toFixed(1)} ${p2.y.toFixed(1)}`;
  }
  return d;
}

export const InteractiveTelemetryGraphs: React.FC<InteractiveTelemetryGraphsProps> = ({
  points,
  preferences,
  onUpdatePreferences,
  height = 264,
  liveCycleCount = null,
  lastKnownCycleCount = null,
}) => {
  const [hoverIdx, setHoverIdx] = useState<number | null>(null);
  const [localExtendedMetric, setLocalExtendedMetric] = useState<'temp' | 'cycles' | null>(null);
  const { range, metric: persistedMetric, hiddenCells } = preferences;
  const activeMetric: ExtendedMetric = localExtendedMetric ?? persistedMetric;

  const filtered = useMemo(() => {
    const nowMs = Date.now();
    return filterHistoryByRange(points, range, nowMs).sort((a, b) => a.timestampMs - b.timestampMs);
  }, [points, range]);

  const cellCount = useMemo(() => {
    const sample = filtered.find((p) => Array.isArray(p.cellVoltagesV) && p.cellVoltagesV.length > 0);
    return sample ? Math.min(8, sample.cellVoltagesV.length) : 8;
  }, [filtered]);

  const selectMetric = (next: ExtendedMetric) => {
    setHoverIdx(null);
    if (next === 'temp' || next === 'cycles') {
      setLocalExtendedMetric(next);
    } else {
      setLocalExtendedMetric(null);
      onUpdatePreferences({ ...preferences, metric: next });
    }
  };

  const toggleCell = (cellNumber: number) => {
    const exists = hiddenCells.includes(cellNumber);
    const nextHidden = exists
      ? hiddenCells.filter((n) => n !== cellNumber)
      : [...hiddenCells, cellNumber].sort((a, b) => a - b);
    onUpdatePreferences({ ...preferences, hiddenCells: nextHidden });
  };

  const width = 760;
  const padLeft = 58;
  const padRight = 22;
  const padTop = 22;
  const padBottom = 34;
  const innerW = width - padLeft - padRight;
  const innerH = height - padTop - padBottom;

  const xOf = (idx: number, total: number) =>
    padLeft + (idx / Math.max(1, total - 1)) * innerW;

  const handleMouseMove = (e: React.MouseEvent<SVGSVGElement>) => {
    if (filtered.length < 2) return;
    const rect = e.currentTarget.getBoundingClientRect();
    const relX = ((e.clientX - rect.left) / rect.width) * width;
    const clamped = Math.max(padLeft, Math.min(width - padRight, relX));
    const idx = Math.round(((clamped - padLeft) / innerW) * (filtered.length - 1));
    setHoverIdx(Math.max(0, Math.min(filtered.length - 1, idx)));
  };

  const metricButtons: Array<{ id: ExtendedMetric; label: string; dotColor?: string }> = [
    { id: 'soc', label: 'SOC', dotColor: '#10B981' },
    { id: 'voltage', label: 'Voltage', dotColor: '#06B6D4' },
    { id: 'current', label: 'Current', dotColor: '#3B82F6' },
    { id: 'power', label: 'Power', dotColor: '#8B5CF6' },
    { id: 'cells', label: '8 Cells', dotColor: '#D946EF' },
    { id: 'delta', label: 'Spread', dotColor: '#F59E0B' },
    { id: 'temp', label: 'Temp', dotColor: '#F97316' },
    { id: 'cycles', label: 'Cycles', dotColor: '#14B8A6' },
  ];

  const rangeButtons: GraphRange[] = ['1h', '6h', '24h', '7d'];

  const renderCycleHistoryView = () => {
    const hasLive = liveCycleCount !== null && Number.isFinite(liveCycleCount);
    const hasLast = lastKnownCycleCount !== null && Number.isFinite(lastKnownCycleCount);
    const cycleVal = hasLive ? liveCycleCount : hasLast ? lastKnownCycleCount : null;
    const statusText = hasLive
      ? 'Actual Live JK BMS Lifetime Counter'
      : hasLast
      ? 'Last Known Real BMS Reading (Offline / Stale)'
      : 'Waiting for Physical JK BMS Cycle Frame';
    const progressPct = cycleVal !== null ? Math.min(100, (cycleVal / 4000) * 100) : 0;

    return (
      <div className="gp-inset gp-chart-reveal border rounded-2xl p-6 flex flex-col md:flex-row items-center justify-between gap-6 min-h-[210px]">
        <div className="space-y-2 max-w-md">
          <div className="inline-flex items-center gap-2 text-xs font-mono uppercase tracking-wider text-teal-500">
            <Gauge className="w-4 h-4" />
            <span>Physical Life Cycle Counter</span>
          </div>
          <div className="flex items-baseline gap-2.5">
            <span className="font-mono text-4xl font-extrabold tabular-nums">
              {cycleVal !== null ? cycleVal.toLocaleString() : '--'}
            </span>
            <span className="font-mono text-sm gp-muted">cycles</span>
          </div>
          <p className="text-xs gp-muted leading-relaxed">
            {statusText}. Historical per-interval cycle trend arrays are not stored in the existing Firebase history schema, so no synthetic cycle history curve is drawn.
          </p>
        </div>

        <div className="w-full md:w-72 space-y-2.5">
          <div className="flex items-center justify-between text-[11px] font-mono gp-muted">
            <span>LiFePO4 4,000-cycle ref</span>
            <span className="text-teal-500 font-semibold">
              {cycleVal !== null ? `${progressPct.toFixed(1)}%` : '--%'}
            </span>
          </div>
          <div className="h-3.5 rounded-full gp-energy-chamber overflow-hidden border border-white/10">
            <div
              className="h-full rounded-full transition-[width] duration-700 ease-out"
              style={{
                width: `${progressPct}%`,
                background: 'linear-gradient(90deg, #0D9488 0%, #14B8A6 60%, #2DD4BF 100%)',
                boxShadow: '0 0 12px rgba(20, 184, 166, 0.55)',
              }}
            />
          </div>
          <div className="flex justify-between text-[10px] font-mono gp-muted">
            <span>0</span>
            <span>2,000</span>
            <span>4,000+</span>
          </div>
        </div>
      </div>
    );
  };

  const renderChartBody = () => {
    if (activeMetric === 'cycles') {
      return renderCycleHistoryView();
    }

    if (filtered.length < 2) {
      return (
        <div className="gp-inset gp-telemetry-grid rounded-2xl border border-dashed py-12 px-4 text-center space-y-2">
          <Activity className="w-5 h-5 mx-auto gp-accent-text opacity-75" />
          <div className="text-sm font-semibold">
            {filtered.length === 0
              ? `No genuine telemetry recorded in the last ${GRAPH_RANGE_LABELS[range]}`
              : 'Collecting one more genuine BMS sample to draw waveform'}
          </div>
          <p className="text-xs gp-muted max-w-md mx-auto">
            Graphs strictly plot real timestamped JK BMS samples received via BLE or Firebase. No placeholder curves or synthetic points are rendered.
          </p>
        </div>
      );
    }

    if (activeMetric === 'cells') {
      const visibleCells = Array.from({ length: cellCount }, (_, i) => i + 1).filter(
        (n) => !hiddenCells.includes(n)
      );
      const allVals: number[] = [];
      for (const pt of filtered) {
        if (!Array.isArray(pt.cellVoltagesV)) continue;
        for (const cNum of visibleCells) {
          const v = pt.cellVoltagesV[cNum - 1];
          if (typeof v === 'number' && Number.isFinite(v) && v > 0.5) {
            allVals.push(v);
          }
        }
      }

      if (allVals.length === 0) {
        return (
          <div className="gp-inset rounded-2xl border border-dashed py-10 text-center text-xs gp-muted">
            Per-cell voltage samples unavailable in the selected {GRAPH_RANGE_LABELS[range]} window.
          </div>
        );
      }

      const rawMin = Math.min(...allVals);
      const rawMax = Math.max(...allVals);
      const span = Math.max(0.02, rawMax - rawMin);
      const minVal = rawMin - span * 0.16;
      const maxVal = rawMax + span * 0.16;
      const yOf = (v: number) => padTop + innerH - ((v - minVal) / (maxVal - minVal)) * innerH;
      const hoveredPoint = hoverIdx !== null ? filtered[hoverIdx] : null;
      const hx = hoverIdx !== null ? xOf(hoverIdx, filtered.length) : 0;

      return (
        <div className="space-y-3 gp-chart-reveal">
          {/* Interactive Cell Series Legend */}
          <div className="flex flex-wrap items-center gap-1.5">
            {Array.from({ length: cellCount }, (_, i) => i + 1).map((cNum) => {
              const hidden = hiddenCells.includes(cNum);
              const color = CELL_SERIES_COLORS[(cNum - 1) % CELL_SERIES_COLORS.length];
              const latestV = filtered[filtered.length - 1]?.cellVoltagesV?.[cNum - 1];
              return (
                <button
                  key={cNum}
                  type="button"
                  onClick={() => toggleCell(cNum)}
                  className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg border text-[11px] font-mono transition-all cursor-pointer ${
                    hidden ? 'opacity-40 gp-inset line-through' : 'gp-surface hover:border-[var(--gp-border-strong)]'
                  }`}
                >
                  <span
                    className="w-2.5 h-2.5 rounded-full shrink-0"
                    style={{
                      backgroundColor: color,
                      boxShadow: hidden ? undefined : `0 0 8px ${color}`,
                    }}
                  />
                  <span className="font-semibold">C{cNum}</span>
                  {typeof latestV === 'number' && Number.isFinite(latestV) && latestV > 0.5 && (
                    <span className="gp-muted tabular-nums">{latestV.toFixed(3)}V</span>
                  )}
                </button>
              );
            })}
          </div>

          {/* Multi-Line Smooth Cell SVG */}
          <div className="relative gp-inset border rounded-2xl p-2.5 overflow-hidden">
            <svg
              viewBox={`0 0 ${width} ${height}`}
              className="w-full h-auto block cursor-crosshair select-none"
              onMouseMove={handleMouseMove}
              onMouseLeave={() => setHoverIdx(null)}
            >
              <defs>
                <filter id="gp-multi-glow" x="-10%" y="-20%" width="120%" height="140%">
                  <feGaussianBlur stdDeviation="1.8" result="blur" />
                  <feMerge>
                    <feMergeNode in="blur" />
                    <feMergeNode in="SourceGraphic" />
                  </feMerge>
                </filter>
              </defs>

              {[0, 0.25, 0.5, 0.75, 1].map((t) => {
                const y = padTop + innerH * (1 - t);
                const val = minVal + (maxVal - minVal) * t;
                return (
                  <g key={t}>
                    <line
                      x1={padLeft}
                      y1={y}
                      x2={width - padRight}
                      y2={y}
                      stroke="var(--gp-grid)"
                      strokeDasharray={t === 0 ? '' : '3 4'}
                    />
                    <text
                      x={padLeft - 8}
                      y={y + 3.5}
                      textAnchor="end"
                      fill="var(--gp-text-muted)"
                      fontSize="10"
                      fontFamily="var(--font-mono)"
                    >
                      {val.toFixed(3)}
                    </text>
                  </g>
                );
              })}

              {[0, 0.5, 1].map((t) => {
                const idx = Math.round(t * (filtered.length - 1));
                const x = xOf(idx, filtered.length);
                return (
                  <text
                    key={t}
                    x={x}
                    y={height - 10}
                    textAnchor={t === 0 ? 'start' : t === 1 ? 'end' : 'middle'}
                    fill="var(--gp-text-muted)"
                    fontSize="10"
                    fontFamily="var(--font-mono)"
                  >
                    {formatAxisTime(filtered[idx].timestampMs, range)}
                  </text>
                );
              })}

              {visibleCells.map((cNum) => {
                const color = CELL_SERIES_COLORS[(cNum - 1) % CELL_SERIES_COLORS.length];
                const coords: Array<{ x: number; y: number }> = [];
                filtered.forEach((pt, idx) => {
                  const v = pt.cellVoltagesV?.[cNum - 1];
                  if (typeof v !== 'number' || !Number.isFinite(v) || v <= 0.5) return;
                  coords.push({ x: xOf(idx, filtered.length), y: yOf(v) });
                });
                if (coords.length < 2) return null;
                const d = buildSmoothPath(coords);
                const last = coords[coords.length - 1];
                return (
                  <g key={cNum}>
                    <path
                      d={d}
                      fill="none"
                      stroke={color}
                      strokeWidth="2"
                      strokeLinejoin="round"
                      strokeLinecap="round"
                      filter="url(#gp-multi-glow)"
                      opacity="0.92"
                    />
                    <circle cx={last.x} cy={last.y} r="3" fill={color} />
                  </g>
                );
              })}

              {hoveredPoint && (
                <g>
                  <line
                    x1={hx}
                    y1={padTop}
                    x2={hx}
                    y2={padTop + innerH}
                    stroke="var(--gp-accent)"
                    strokeWidth="1.2"
                    strokeDasharray="3 3"
                    opacity="0.8"
                  />
                  {visibleCells.map((cNum) => {
                    const v = hoveredPoint.cellVoltagesV?.[cNum - 1];
                    if (typeof v !== 'number' || !Number.isFinite(v) || v <= 0.5) return null;
                    const color = CELL_SERIES_COLORS[(cNum - 1) % CELL_SERIES_COLORS.length];
                    return (
                      <circle
                        key={cNum}
                        cx={hx}
                        cy={yOf(v)}
                        r="4"
                        fill={color}
                        stroke="#05080F"
                        strokeWidth="1.5"
                      />
                    );
                  })}
                </g>
              )}
            </svg>

            {hoveredPoint && (
              <div className="mt-2 px-3 py-2 rounded-xl gp-surface border flex flex-wrap items-center gap-x-3 gap-y-1 text-[11px] font-mono">
                <span className="gp-accent-text font-semibold">
                  {new Date(hoveredPoint.timestampMs).toLocaleTimeString()}
                </span>
                {visibleCells.map((cNum) => {
                  const v = hoveredPoint.cellVoltagesV?.[cNum - 1];
                  if (typeof v !== 'number' || !Number.isFinite(v) || v <= 0.5) return null;
                  const color = CELL_SERIES_COLORS[(cNum - 1) % CELL_SERIES_COLORS.length];
                  return (
                    <span key={cNum} className="inline-flex items-center gap-1 tabular-nums">
                      <span className="w-2 h-2 rounded-full" style={{ backgroundColor: color }} />
                      C{cNum}: <strong>{v.toFixed(3)}V</strong>
                    </span>
                  );
                })}
              </div>
            )}
          </div>
        </div>
      );
    }

    // Single-metric smooth glowing area chart
    const meta = METRIC_META[activeMetric];
    const values = filtered.map((p) => readSingleValue(p, activeMetric));
    const rawMin = Math.min(...values);
    const rawMax = Math.max(...values);
    const minSpan = activeMetric === 'soc' ? 2 : activeMetric === 'voltage' ? 0.2 : activeMetric === 'temp' ? 1 : 1;
    const span = Math.max(minSpan, rawMax - rawMin);
    const minVal = activeMetric === 'soc' ? Math.max(0, rawMin - span * 0.14) : rawMin - span * 0.16;
    const maxVal = activeMetric === 'soc' ? Math.min(100, rawMax + span * 0.14) : rawMax + span * 0.16;
    const yOf = (v: number) => padTop + innerH - ((v - minVal) / (maxVal - minVal)) * innerH;

    const coords = values.map((v, idx) => ({
      x: xOf(idx, values.length),
      y: yOf(v),
    }));
    const smoothLine = buildSmoothPath(coords);
    const areaPath = `${smoothLine} L ${coords[coords.length - 1].x.toFixed(1)} ${(padTop + innerH).toFixed(1)} L ${coords[0].x.toFixed(1)} ${(padTop + innerH).toFixed(1)} Z`;

    const latest = values[values.length - 1];
    const avg = values.reduce((a, b) => a + b, 0) / values.length;
    const firstVal = values[0];
    const netDelta = latest - firstVal;
    const activeIdx = hoverIdx !== null ? hoverIdx : values.length - 1;
    const hx = coords[activeIdx].x;
    const hy = coords[activeIdx].y;
    const hoverVal = values[activeIdx];
    const prevHoverVal = activeIdx > 0 ? values[activeIdx - 1] : hoverVal;
    const stepDelta = hoverVal - prevHoverVal;
    const gradId = `gp-area-grad-${activeMetric}`;
    const glowId = `gp-line-glow-${activeMetric}`;

    // Position floating tooltip safely left/right of cursor
    const tooltipAlignRight = hx > width * 0.62;

    return (
      <div className="space-y-3 gp-chart-reveal">
        {/* Metric Summary Header Pills */}
        <div className="grid grid-cols-2 sm:grid-cols-4 gap-2.5 text-xs font-mono">
          <div className="gp-inset border rounded-xl px-3 py-2 flex flex-col justify-between">
            <span className="text-[10px] uppercase tracking-wider gp-muted">Latest {meta.shortLabel}</span>
            <span className="text-base font-extrabold tabular-nums mt-0.5" style={{ color: meta.stroke }}>
              {latest.toFixed(meta.decimals)} {meta.unit}
            </span>
          </div>
          <div className="gp-inset border rounded-xl px-3 py-2 flex flex-col justify-between">
            <span className="text-[10px] uppercase tracking-wider gp-muted">Window Avg</span>
            <span className="text-sm font-bold tabular-nums mt-0.5">
              {avg.toFixed(meta.decimals)} {meta.unit}
            </span>
          </div>
          <div className="gp-inset border rounded-xl px-3 py-2 flex flex-col justify-between">
            <span className="text-[10px] uppercase tracking-wider gp-muted">Min / Max</span>
            <span className="text-sm font-bold tabular-nums mt-0.5">
              {rawMin.toFixed(meta.decimals)} / {rawMax.toFixed(meta.decimals)}
            </span>
          </div>
          <div className="gp-inset border rounded-xl px-3 py-2 flex flex-col justify-between">
            <span className="text-[10px] uppercase tracking-wider gp-muted">Range Delta</span>
            <span
              className={`text-sm font-bold tabular-nums mt-0.5 inline-flex items-center gap-1 ${
                netDelta > 0 ? 'text-emerald-500' : netDelta < 0 ? 'text-cyan-500' : 'gp-muted'
              }`}
            >
              <TrendingUp className="w-3 h-3" />
              {netDelta >= 0 ? `+${netDelta.toFixed(meta.decimals)}` : netDelta.toFixed(meta.decimals)} {meta.unit}
            </span>
          </div>
        </div>

        {/* Main Glowing Smooth Area SVG */}
        <div className="relative gp-inset border rounded-2xl p-2.5 overflow-hidden">
          <svg
            viewBox={`0 0 ${width} ${height}`}
            className="w-full h-auto block cursor-crosshair select-none"
            onMouseMove={handleMouseMove}
            onMouseLeave={() => setHoverIdx(null)}
          >
            <defs>
              <linearGradient id={gradId} x1="0" y1="0" x2="0" y2="1">
                <stop offset="0%" stopColor={meta.stroke} stopOpacity="0.42" />
                <stop offset="55%" stopColor={meta.stroke} stopOpacity="0.14" />
                <stop offset="100%" stopColor={meta.stroke} stopOpacity="0.01" />
              </linearGradient>
              <filter id={glowId} x="-15%" y="-35%" width="130%" height="170%">
                <feGaussianBlur stdDeviation="3.2" result="blur" />
                <feMerge>
                  <feMergeNode in="blur" />
                  <feMergeNode in="SourceGraphic" />
                </feMerge>
              </filter>
            </defs>

            {/* Horizontal grid lines */}
            {[0, 0.25, 0.5, 0.75, 1].map((t) => {
              const y = padTop + innerH * (1 - t);
              const val = minVal + (maxVal - minVal) * t;
              return (
                <g key={t}>
                  <line
                    x1={padLeft}
                    y1={y}
                    x2={width - padRight}
                    y2={y}
                    stroke="var(--gp-grid)"
                    strokeDasharray={t === 0 ? '' : '3 5'}
                  />
                  <text
                    x={padLeft - 9}
                    y={y + 3.5}
                    textAnchor="end"
                    fill="var(--gp-text-muted)"
                    fontSize="10"
                    fontFamily="var(--font-mono)"
                  >
                    {val.toFixed(meta.axisDecimals)}
                  </text>
                </g>
              );
            })}

            {/* Time ticks */}
            {[0, 0.25, 0.5, 0.75, 1].map((t) => {
              const idx = Math.round(t * (filtered.length - 1));
              const x = xOf(idx, filtered.length);
              return (
                <text
                  key={t}
                  x={x}
                  y={height - 10}
                  textAnchor={t === 0 ? 'start' : t === 1 ? 'end' : 'middle'}
                  fill="var(--gp-text-muted)"
                  fontSize="10"
                  fontFamily="var(--font-mono)"
                >
                  {formatAxisTime(filtered[idx].timestampMs, range)}
                </text>
              );
            })}

            {/* Gradient Area Fill */}
            <path d={areaPath} fill={`url(#${gradId})`} />

            {/* Soft Under-Glow Stroke */}
            <path
              d={smoothLine}
              fill="none"
              stroke={meta.stroke}
              strokeWidth="4.5"
              strokeLinecap="round"
              strokeLinejoin="round"
              opacity="0.22"
            />

            {/* Crisp Luminous Curve */}
            <path
              d={smoothLine}
              fill="none"
              stroke={meta.stroke}
              strokeWidth="2.4"
              strokeLinecap="round"
              strokeLinejoin="round"
              filter={`url(#${glowId})`}
            />

            {/* Subtle sparse data point dots (when dataset <= 28 samples) */}
            {coords.length <= 28 &&
              coords.map((pt, idx) => (
                <circle
                  key={idx}
                  cx={pt.x}
                  cy={pt.y}
                  r={idx === activeIdx ? 4.5 : 2.2}
                  fill={meta.stroke}
                  opacity={idx === activeIdx ? 1 : 0.6}
                />
              ))}

            {/* Vertical glowing cursor line & highlighted node */}
            <line
              x1={hx}
              y1={padTop}
              x2={hx}
              y2={padTop + innerH}
              stroke={meta.stroke}
              strokeWidth="1.2"
              strokeDasharray="3 3"
              opacity={hoverIdx !== null ? 0.85 : 0.35}
            />
            <circle cx={hx} cy={hy} r="10" fill={meta.stroke} opacity="0.20" />
            <circle
              cx={hx}
              cy={hy}
              r="5"
              fill={meta.stroke}
              stroke="#FFFFFF"
              strokeWidth="2"
              filter={`url(#${glowId})`}
            />
          </svg>

          {/* Floating Interactive Tooltip Card */}
          {hoverIdx !== null && (
            <div
              className="pointer-events-none absolute top-4 z-10 rounded-xl border gp-glass-panel px-3 py-2 text-[11px] font-mono shadow-xl transition-all duration-100"
              style={{
                borderColor: meta.stroke,
                left: tooltipAlignRight ? undefined : `${Math.min(62, (hx / width) * 100 + 2)}%`,
                right: tooltipAlignRight ? `${Math.min(62, ((width - hx) / width) * 100 + 2)}%` : undefined,
              }}
            >
              <div className="text-[10px] gp-muted">
                {new Date(filtered[activeIdx].timestampMs).toLocaleTimeString()}
              </div>
              <div className="text-sm font-extrabold tabular-nums mt-0.5" style={{ color: meta.stroke }}>
                {hoverVal.toFixed(meta.decimals)} {meta.unit}
              </div>
              {activeIdx > 0 && (
                <div className="text-[10px] gp-muted tabular-nums">
                  Δ {stepDelta >= 0 ? '+' : ''}
                  {stepDelta.toFixed(meta.decimals)} {meta.unit}
                </div>
              )}
            </div>
          )}
        </div>
      </div>
    );
  };

  return (
    <div className="space-y-4">
      {/* Control Strip: Metric Tabs + Range Selector */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-1.5">
          {metricButtons.map((btn) => {
            const active = activeMetric === btn.id;
            return (
              <button
                key={btn.id}
                type="button"
                onClick={() => selectMetric(btn.id)}
                className={`inline-flex items-center gap-1.5 px-2.5 py-1.5 rounded-lg border text-[11px] font-semibold transition-all whitespace-nowrap cursor-pointer ${
                  active
                    ? 'gp-accent-soft'
                    : 'gp-inset gp-muted hover:text-[var(--gp-text)] hover:border-[var(--gp-border-strong)]'
                }`}
              >
                {btn.id === 'temp' ? (
                  <Flame className="w-3 h-3" style={{ color: btn.dotColor }} />
                ) : btn.id === 'cells' ? (
                  <Layers className="w-3 h-3" style={{ color: btn.dotColor }} />
                ) : btn.id === 'power' ? (
                  <Zap className="w-3 h-3" style={{ color: btn.dotColor }} />
                ) : (
                  <span
                    className="w-2 h-2 rounded-full shrink-0"
                    style={{
                      backgroundColor: btn.dotColor,
                      boxShadow: active ? `0 0 8px ${btn.dotColor}` : undefined,
                    }}
                  />
                )}
                <span>{btn.label}</span>
              </button>
            );
          })}
        </div>

        <div className="inline-flex items-center rounded-xl border gp-inset p-0.5 text-[11px] font-mono">
          {rangeButtons.map((r) => (
            <button
              key={r}
              type="button"
              onClick={() => {
                setHoverIdx(null);
                onUpdatePreferences({ ...preferences, range: r });
              }}
              className={`px-2.5 py-1 rounded-lg font-semibold transition-all cursor-pointer ${
                range === r
                  ? 'gp-accent-btn shadow-sm'
                  : 'gp-muted hover:text-[var(--gp-text)]'
              }`}
            >
              {r.toUpperCase()}
            </button>
          ))}
        </div>
      </div>

      {renderChartBody()}

      <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] font-mono gp-muted">
        <span>
          Window: {GRAPH_RANGE_LABELS[range]} · {filtered.length} real sample{filtered.length === 1 ? '' : 's'}
        </span>
        <span>Hover chart for crosshair &amp; live delta</span>
      </div>
    </div>
  );
};
