import React, { useEffect, useState } from 'react';
import { Clock } from 'lucide-react';
import { ClockConfig, formatClockParts } from '../theme/bmsThemes';

interface DigitalClockWidgetProps {
  config: ClockConfig;
}

export const DigitalClockWidget: React.FC<DigitalClockWidgetProps> = ({ config }) => {
  const [now, setNow] = useState<Date>(() => new Date());

  useEffect(() => {
    if (!config.enabled) return;
    const id = window.setInterval(() => {
      setNow(new Date());
    }, 1000);
    return () => window.clearInterval(id);
  }, [config.enabled]);

  if (!config.enabled) {
    return null;
  }

  const { timeText, period, dateText } = formatClockParts(now, config.format);

  if (config.style === 'compact') {
    return (
      <div
        aria-label="Local device clock"
        className="gp-inset inline-flex items-center gap-2 rounded-lg border px-3 py-1.5 text-xs font-mono tabular-nums"
      >
        <Clock className="w-3.5 h-3.5 gp-accent-text shrink-0" />
        <span className="font-semibold tracking-tight whitespace-nowrap">
          {timeText}
          {period ? ` ${period}` : ''}
        </span>
        {config.showDate && (
          <>
            <span aria-hidden="true" className="gp-muted">
              ·
            </span>
            <span className="gp-muted whitespace-nowrap hidden sm:inline">{dateText}</span>
          </>
        )}
      </div>
    );
  }

  return (
    <div
      aria-label="Local device digital clock"
      className="gp-surface rounded-xl border px-5 py-4 flex flex-wrap items-baseline justify-between gap-3"
    >
      <div className="flex items-baseline gap-2 font-mono tabular-nums">
        <span className="text-3xl sm:text-4xl font-bold tracking-tight">{timeText}</span>
        {period && <span className="text-sm font-semibold gp-accent-text">{period}</span>}
      </div>
      <div className="flex items-center gap-2 text-xs gp-muted font-mono">
        <span>Local Time ({config.format.toUpperCase()})</span>
        {config.showDate && (
          <>
            <span aria-hidden="true">·</span>
            <span>{dateText}</span>
          </>
        )}
      </div>
    </div>
  );
};
