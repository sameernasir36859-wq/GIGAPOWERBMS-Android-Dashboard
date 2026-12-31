import React, { useState } from 'react';
import { HistoryPoint } from '../types/bms';

interface WaveformChartProps {
  points: HistoryPoint[];
  height?: number;
  title?: string;
}

type ChartMetric = 'soc' | 'voltage' | 'current' | 'power' | 'delta' | 'temp';

const METRIC_META: Record<
  ChartMetric,
  { label: string; unit: string; color: string; decimals: number; axisDecimals: number }
> = {
  soc: { label: 'SOC (%)', unit: '%', color: '#10B981', decimals: 1, axisDecimals: 0 },
  voltage: { label: 'Voltage (V)', unit: 'V', color: '#06B6D4', decimals: 2, axisDecimals: 1 },
  current: { label: 'Current (A)', unit: 'A', color: '#3B82F6', decimals: 2, axisDecimals: 1 },
  power: { label: 'Power (W)', unit: 'W', color: '#8B5CF6', decimals: 0, axisDecimals: 0 },
  delta: { label: 'Spread (mV)', unit: 'mV', color: '#F59E0B', decimals: 0, axisDecimals: 0 },
  temp: { label: 'Battery Temp (°C)', unit: '°C', color: '#F97316', decimals: 1, axisDecimals: 1 },
};

function readMetric(p: HistoryPoint, metric: ChartMetric): number {
  switch (metric) {
    case 'voltage':
      return p.packVoltageV;
    case 'current':
      return p.packCurrentA;
    case 'soc':
      return p.socPercent;
    case 'power':
      return p.packPowerW;
    case 'delta':
      return p.cellDiffMv;
    case 'temp':
      return p.batteryTempC;
  }
}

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
    const t = 0.22;
    const minY = Math.min(p1.y, p2.y);
    const maxY = Math.max(p1.y, p2.y);
    const cp1x = p1.x + (p2.x - p0.x) * t;
    const cp1y = Math.max(minY, Math.min(maxY, p1.y + (p2.y - p0.y) * t));
    const cp2x = p2.x - (p3.x - p1.x) * t;
    const cp2y = Math.max(minY, Math.min(maxY, p2.y - (p3.y - p1.y) * t));
    d += ` C ${cp1x.toFixed(1)} ${cp1y.toFixed(1)}, ${cp2x.toFixed(1)} ${cp2y.toFixed(1)}, ${p2.x.toFixed(1)} ${p2.y.toFixed(1)}`;
  }
  return d;
}

const MiniTrendCard: React.FC<{
  points: HistoryPoint[];
  metric: 'voltage' | 'current' | 'soc';
  active: boolean;
  onSelect: () => void;
}> = ({ points, metric, active, onSelect }) => {
  const meta = METRIC_META[metric];
  const values = points.map((p) => readMetric(p, metric));
  const rawMin = Math.min(...values);
  const rawMax = Math.max(...values);
  const span = Math.max(metric === 'soc' ? 1 : 0.05, rawMax - rawMin);
  const minVal = rawMin - span * 0.15;
  const maxVal = rawMax + span * 0.15;
  const latest = values[values.length - 1];

  const w = 220;
  const h = 58;
  const coords = values.map((v, i) => ({
    x: (i / Math.max(1, values.length - 1)) * w,
    y: h - 6 - ((v - minVal) / (maxVal - minVal)) * (h - 12),
  }));
  const linePath = buildSmoothPath(coords);
  const areaPath = `${linePath} L ${w} ${h} L 0 ${h} Z`;
  const lastPt = coords[coords.length - 1];

  return (
    <button
      type="button"
      onClick={onSelect}
      className={`text-left rounded-2xl border p-3.5 transition-all cursor-pointer gp-card-interactive ${
        active ? 'gp-surface' : 'gp-inset hover:border-[var(--gp-border-strong)]'
      }`}
      style={
        active
          ? {
              borderColor: meta.color,
              boxShadow: `0 0 24px -10px ${meta.color}`,
            }
          : undefined
      }
    >
      <div className="flex items-center justify-between text-xs">
        <span className="font-medium gp-muted flex items-center gap-1.5">
          <span
            className="w-2 h-2 rounded-full"
            style={{ backgroundColor: meta.color, boxShadow: `0 0 6px ${meta.color}` }}
          />
          {meta.label}
        </span>
        <span className="font-mono font-bold tabular-nums" style={{ color: meta.color }}>
          {latest.toFixed(meta.decimals)} {meta.unit}
        </span>
      </div>
      <svg viewBox={`0 0 ${w} ${h}`} className="w-full h-14 mt-2 overflow-visible">
        <defs>
          <linearGradient id={`mini-grad-${metric}`} x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stopColor={meta.color} stopOpacity="0.34" />
            <stop offset="100%" stopColor={meta.color} stopOpacity="0.01" />
          </linearGradient>
        </defs>
        <path d={areaPath} fill={`url(#mini-grad-${metric})`} />
        <path
          d={linePath}
          fill="none"
          stroke={meta.color}
          strokeWidth="2.1"
          strokeLinecap="round"
          strokeLinejoin="round"
        />
        {lastPt && (
          <circle
            cx={lastPt.x}
            cy={lastPt.y}
            r="3.2"
            fill={meta.color}
            stroke="#FFFFFF"
            strokeWidth="1.2"
          />
        )}
      </svg>
    </button>
  );
};

export const TelemetryWaveformChart: React.FC<WaveformChartProps> = ({
  points,
  height = 240,
  title,
}) => {
  const [metric, setMetric] = useState<ChartMetric>('voltage');
  const [hoverIdx, setHoverIdx] = useState<number | null>(null);

  if (points.length < 2) {
    return (
      <div className="w-full py-12 text-center text-sm gp-muted gp-inset gp-telemetry-grid border border-dashed rounded-2xl">
        Waiting for real telemetry history samples...
      </div>
    );
  }

  const meta = METRIC_META[metric];
  const values = points.map((p) => readMetric(p, metric));
  const rawMin = Math.min(...values);
  const rawMax = Math.max(...values);
  const padding = Math.max(metric === 'soc' ? 2 : metric === 'voltage' ? 0.15 : 0.8, (rawMax - rawMin) * 0.16);
  const minVal = metric === 'soc' ? Math.max(0, rawMin - padding) : rawMin - padding;
  const maxVal = metric === 'soc' ? Math.min(100, rawMax + padding) : rawMax + padding;
  const range = Math.max(0.01, maxVal - minVal);

  const width = 760;
  const padLeft = 58;
  const padRight = 22;
  const padTop = 20;
  const padBottom = 32;
  const innerW = width - padLeft - padRight;
  const innerH = height - padTop - padBottom;

  const coords = values.map((v, i) => ({
    x: padLeft + (i / Math.max(1, values.length - 1)) * innerW,
    y: padTop + innerH - ((v - minVal) / range) * innerH,
  }));

  const pathD = buildSmoothPath(coords);
  const areaD = `${pathD} L ${coords[coords.length - 1].x.toFixed(1)} ${(padTop + innerH).toFixed(1)} L ${coords[0].x.toFixed(1)} ${(padTop + innerH).toFixed(1)} Z`;

  const gridLines = [0, 0.25, 0.5, 0.75, 1];
  const activeIdx = hoverIdx !== null ? hoverIdx : values.length - 1;
  const hovered = points[activeIdx];
  const hx = coords[activeIdx].x;
  const hy = coords[activeIdx].y;
  const tooltipAlignRight = hx > width * 0.62;

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="text-sm font-semibold">{title ?? 'Recorded Energy History'}</div>
        <div className="flex flex-wrap items-center gap-1.5 text-xs">
          {(['soc', 'voltage', 'current', 'power', 'delta', 'temp'] as ChartMetric[]).map((m) => (
            <button
              key={m}
              type="button"
              onClick={() => {
                setMetric(m);
                setHoverIdx(null);
              }}
              className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg border font-medium transition-all cursor-pointer ${
                metric === m
                  ? 'gp-accent-soft'
                  : 'gp-inset gp-muted hover:text-[var(--gp-text)]'
              }`}
            >
              <span
                className="w-2 h-2 rounded-full"
                style={{ backgroundColor: METRIC_META[m].color }}
              />
              {METRIC_META[m].label.split(' ')[0]}
            </button>
          ))}
        </div>
      </div>

      {/* Synchronized Mini Trend Sparkline Cards */}
      <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
        <MiniTrendCard
          points={points}
          metric="voltage"
          active={metric === 'voltage'}
          onSelect={() => {
            setMetric('voltage');
            setHoverIdx(null);
          }}
        />
        <MiniTrendCard
          points={points}
          metric="current"
          active={metric === 'current'}
          onSelect={() => {
            setMetric('current');
            setHoverIdx(null);
          }}
        />
        <MiniTrendCard
          points={points}
          metric="soc"
          active={metric === 'soc'}
          onSelect={() => {
            setMetric('soc');
            setHoverIdx(null);
          }}
        />
      </div>

      {/* Smooth Glowing Primary Chart */}
      <div className="relative gp-inset border rounded-2xl p-3 overflow-hidden gp-chart-reveal">
        <svg
          viewBox={`0 0 ${width} ${height}`}
          className="w-full h-auto block cursor-crosshair select-none"
          onMouseMove={(e) => {
            const rect = e.currentTarget.getBoundingClientRect();
            const relX = ((e.clientX - rect.left) / rect.width) * width;
            const ratio = Math.max(0, Math.min(1, (relX - padLeft) / innerW));
            setHoverIdx(Math.round(ratio * (values.length - 1)));
          }}
          onMouseLeave={() => setHoverIdx(null)}
        >
          <defs>
            <linearGradient id={`wave-grad-${metric}`} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor={meta.color} stopOpacity="0.40" />
              <stop offset="60%" stopColor={meta.color} stopOpacity="0.12" />
              <stop offset="100%" stopColor={meta.color} stopOpacity="0.01" />
            </linearGradient>
            <filter id={`wave-glow-${metric}`} x="-15%" y="-35%" width="130%" height="170%">
              <feGaussianBlur stdDeviation="3" result="blur" />
              <feMerge>
                <feMergeNode in="blur" />
                <feMergeNode in="SourceGraphic" />
              </feMerge>
            </filter>
          </defs>

          {gridLines.map((ratio) => {
            const y = padTop + innerH * (1 - ratio);
            const labelVal = minVal + range * ratio;
            return (
              <g key={ratio}>
                <line
                  x1={padLeft}
                  y1={y}
                  x2={width - padRight}
                  y2={y}
                  stroke="var(--gp-grid)"
                  strokeDasharray={ratio === 0 ? '' : '3 5'}
                />
                <text
                  x={padLeft - 9}
                  y={y + 4}
                  textAnchor="end"
                  fill="var(--gp-text-muted)"
                  fontSize="10"
                  fontFamily="var(--font-mono)"
                >
                  {labelVal.toFixed(meta.axisDecimals)}
                </text>
              </g>
            );
          })}

          {[0, 0.25, 0.5, 0.75, 1].map((t) => {
            const idx = Math.round(t * (points.length - 1));
            const x = padLeft + (idx / Math.max(1, points.length - 1)) * innerW;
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
                {new Date(points[idx].timestampMs).toLocaleTimeString([], {
                  hour: '2-digit',
                  minute: '2-digit',
                })}
              </text>
            );
          })}

          <path d={areaD} fill={`url(#wave-grad-${metric})`} />
          <path
            d={pathD}
            fill="none"
            stroke={meta.color}
            strokeWidth="4.2"
            strokeLinecap="round"
            strokeLinejoin="round"
            opacity="0.20"
          />
          <path
            d={pathD}
            fill="none"
            stroke={meta.color}
            strokeWidth="2.4"
            strokeLinecap="round"
            strokeLinejoin="round"
            filter={`url(#wave-glow-${metric})`}
          />

          <line
            x1={hx}
            y1={padTop}
            x2={hx}
            y2={padTop + innerH}
            stroke={meta.color}
            strokeDasharray="3 3"
            opacity={hoverIdx !== null ? 0.85 : 0.3}
          />
          <circle cx={hx} cy={hy} r="9" fill={meta.color} opacity="0.20" />
          <circle
            cx={hx}
            cy={hy}
            r="4.5"
            fill={meta.color}
            stroke="#FFFFFF"
            strokeWidth="1.8"
          />
        </svg>

        {hoverIdx !== null && (
          <div
            className="pointer-events-none absolute top-4 z-10 rounded-xl border gp-glass-panel px-3 py-2 text-[11px] font-mono shadow-xl"
            style={{
              borderColor: meta.color,
              left: tooltipAlignRight ? undefined : `${Math.min(62, (hx / width) * 100 + 2)}%`,
              right: tooltipAlignRight ? `${Math.min(62, ((width - hx) / width) * 100 + 2)}%` : undefined,
            }}
          >
            <div className="text-[10px] gp-muted">
              {new Date(hovered.timestampMs).toLocaleTimeString()}
            </div>
            <div className="text-sm font-extrabold tabular-nums mt-0.5" style={{ color: meta.color }}>
              {values[activeIdx].toFixed(meta.decimals)} {meta.unit}
            </div>
          </div>
        )}
      </div>

      <div className="flex flex-wrap items-center justify-between text-xs font-mono gp-muted px-1">
        <span>
          Min: {rawMin.toFixed(meta.decimals)} {meta.unit} · Max: {rawMax.toFixed(meta.decimals)} {meta.unit}
        </span>
        <span>
          {new Date(hovered.timestampMs).toLocaleTimeString()}:{' '}
          <strong style={{ color: meta.color }}>
            {values[activeIdx].toFixed(meta.decimals)} {meta.unit}
          </strong>
        </span>
      </div>
    </div>
  );
};
