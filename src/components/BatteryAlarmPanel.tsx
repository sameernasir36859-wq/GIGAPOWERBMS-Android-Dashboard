import React, { useState } from 'react';
import { Bell, BellOff, BellRing, CheckCircle2, ShieldAlert, Smartphone, Volume2, VolumeX } from 'lucide-react';
import {
  LowBatteryAlarmConfig,
  LowBatteryAlarmState,
  WebPushReadiness,
} from '../services/lowBatteryAlarmService';

interface BatteryAlarmStatusStripProps {
  config: LowBatteryAlarmConfig;
  state: LowBatteryAlarmState;
  currentSocPercent: number | null;
  isLiveTelemetry: boolean;
  onOpenSettings: () => void;
}

export const BatteryAlarmStatusStrip: React.FC<BatteryAlarmStatusStripProps> = ({
  config,
  state,
  currentSocPercent,
  isLiveTelemetry,
  onOpenSettings,
}) => {
  const inHysteresis =
    isLiveTelemetry &&
    currentSocPercent !== null &&
    currentSocPercent > config.thresholdSoc &&
    currentSocPercent <= config.rearmAboveSoc;

  const status = !config.enabled
    ? {
        label: 'DISABLED',
        tone: 'gp-border gp-inset gp-muted',
        Icon: BellOff,
      }
    : state.triggered
    ? {
        label: 'TRIGGERED',
        tone: 'border-rose-500/50 bg-rose-500/10 text-rose-600 dark:text-rose-300',
        Icon: BellRing,
      }
    : inHysteresis
    ? {
        label: 'HYSTERESIS HOLD',
        tone: 'border-amber-500/45 bg-amber-500/10 text-amber-700 dark:text-amber-300',
        Icon: Bell,
      }
    : {
        label: 'ARMED',
        tone: 'border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300',
        Icon: Bell,
      };

  const StatusIcon = status.Icon;

  return (
    <div
      className={`flex flex-wrap items-center justify-between gap-3 px-4 py-3 rounded-2xl border ${status.tone}`}
    >
      <div className="flex items-center gap-3 min-w-0">
        <StatusIcon className="w-4 h-4 shrink-0" />
        <div className="min-w-0">
          <div className="text-xs font-display font-bold tracking-wide">
            Battery Alarm: {status.label}
          </div>
          <div className="text-[11px] font-mono opacity-85 truncate">
            Live SOC: {isLiveTelemetry && currentSocPercent !== null ? `${currentSocPercent.toFixed(1)}%` : '--'} · Alert ≤ {config.thresholdSoc}% · Re-arm &gt; {config.rearmAboveSoc}%
          </div>
        </div>
      </div>
      <button
        type="button"
        onClick={onOpenSettings}
        className="px-3 py-1.5 text-xs font-semibold rounded-xl border border-current/30 gp-surface hover:opacity-90 transition-opacity cursor-pointer whitespace-nowrap"
      >
        Alarm Settings
      </button>
    </div>
  );
};

interface BatteryAlarmPanelProps {
  config: LowBatteryAlarmConfig;
  state: LowBatteryAlarmState;
  currentSocPercent: number | null;
  currentPackVoltageV: number | null;
  isLiveTelemetry: boolean;
  deviceId: string;
  ownerVerified: boolean;
  pushReadiness: WebPushReadiness;
  syncMessage: string;
  onUpdateConfig: (next: LowBatteryAlarmConfig) => void;
  onEnableNotifications: () => Promise<{ ok: boolean; message: string }>;
  onDisablePush: () => Promise<void>;
  onSendTestNotification: () => boolean;
}

export const BatteryAlarmPanel: React.FC<BatteryAlarmPanelProps> = ({
  config,
  state,
  currentSocPercent,
  currentPackVoltageV,
  isLiveTelemetry,
  deviceId,
  ownerVerified,
  pushReadiness,
  syncMessage,
  onUpdateConfig,
  onEnableNotifications,
  onDisablePush,
  onSendTestNotification,
}) => {
  const [busy, setBusy] = useState(false);
  const [feedback, setFeedback] = useState<{ ok: boolean; message: string } | null>(null);

  const inHysteresis =
    isLiveTelemetry &&
    currentSocPercent !== null &&
    currentSocPercent > config.thresholdSoc &&
    currentSocPercent <= config.rearmAboveSoc;

  const alarmStatusText = !config.enabled
    ? 'DISABLED'
    : state.triggered
    ? `TRIGGERED (awaiting live SOC > ${config.rearmAboveSoc}%)`
    : inHysteresis
    ? `HYSTERESIS HOLD (${config.thresholdSoc}% < SOC ≤ ${config.rearmAboveSoc}%)`
    : isLiveTelemetry
    ? 'ARMED (monitoring live JK BMS SOC)'
    : 'ARMED (waiting for fresh live hardware SOC)';

  const handleEnablePush = async () => {
    setBusy(true);
    setFeedback(null);
    try {
      const res = await onEnableNotifications();
      setFeedback({ ok: res.ok, message: res.message });
    } finally {
      setBusy(false);
    }
  };

  const handleDisablePush = async () => {
    setBusy(true);
    setFeedback(null);
    try {
      await onDisablePush();
      setFeedback({ ok: true, message: 'Removed this browser push token from RTDB.' });
    } finally {
      setBusy(false);
    }
  };

  const handleTest = () => {
    const ok = onSendTestNotification();
    setFeedback(
      ok
        ? { ok: true, message: 'Test notification triggered using your sound & vibration settings.' }
        : {
            ok: false,
            message: 'Browser notification permission is not granted yet. Click Enable Notifications first.',
          }
    );
  };

  const lastTriggerText = state.lastAlarmTimestampIso
    ? `${state.lastAlarmSoc !== null ? `${state.lastAlarmSoc.toFixed(1)}%` : '--'} at ${new Date(
        state.lastAlarmTimestampIso
      ).toLocaleString()}${state.lastTriggeredSource ? ` (${state.lastTriggeredSource})` : ''}`
    : 'None recorded';

  return (
    <section
      id="battery-alarm-settings"
      className="gp-surface rounded-2xl border gp-border p-5 sm:p-6 space-y-5"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 className="font-display text-base font-bold flex items-center gap-2">
            <BellRing className="w-4 h-4 gp-accent-text" />
            <span>Battery Alarm</span>
          </h2>
          <p className="text-xs gp-muted mt-0.5 max-w-2xl">
            Monitors genuine live JK BMS SOC via Firebase RTDB (zero extra Firestore reads). Alerts once when SOC reaches or drops below the threshold and re-arms strictly above the recovery level.
          </p>
        </div>

        <label className="inline-flex items-center gap-2 text-xs font-semibold gp-inset border gp-border px-3 py-1.5 rounded-xl cursor-pointer select-none">
          <input
            type="checkbox"
            checked={config.enabled}
            onChange={(e) => onUpdateConfig({ ...config, enabled: e.target.checked, updatedAtMs: Date.now() })}
            className="h-4 w-4 accent-[var(--gp-accent)]"
          />
          <span>{config.enabled ? 'Alarm Enabled' : 'Alarm Disabled'}</span>
        </label>
      </div>

      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3 text-xs">
        <div className="gp-inset rounded-xl border gp-border p-3.5">
          <div className="text-[11px] gp-muted">Live Battery SOC</div>
          <div className="mt-1 font-mono text-lg font-bold tabular-nums">
            {isLiveTelemetry && currentSocPercent !== null ? `${currentSocPercent.toFixed(1)}%` : '--'}
          </div>
          <div className="text-[11px] font-mono gp-muted">
            {isLiveTelemetry && currentPackVoltageV !== null ? `${currentPackVoltageV.toFixed(2)} V · LIVE` : 'No fresh live frame'}
          </div>
        </div>

        <div className="gp-inset rounded-xl border gp-border p-3.5">
          <div className="text-[11px] gp-muted">Alarm Status</div>
          <div
            className={`mt-1 font-mono text-xs font-bold leading-snug ${
              !config.enabled
                ? 'gp-muted'
                : state.triggered
                ? 'text-rose-600 dark:text-rose-400'
                : inHysteresis
                ? 'text-amber-600 dark:text-amber-300'
                : 'text-emerald-600 dark:text-emerald-400'
            }`}
          >
            {alarmStatusText}
          </div>
          <div className="mt-1 text-[10px] font-mono gp-muted">
            Last: {lastTriggerText}
          </div>
        </div>

        <div className="gp-inset rounded-xl border gp-border p-3.5">
          <div className="text-[11px] gp-muted">Notification Permission</div>
          <div className="mt-1 flex items-center gap-1.5 font-mono text-xs font-bold">
            {pushReadiness.permission === 'granted' ? (
              <CheckCircle2 className="w-3.5 h-3.5 text-emerald-500" />
            ) : (
              <ShieldAlert className="w-3.5 h-3.5 text-amber-500" />
            )}
            <span className="uppercase">{pushReadiness.permission}</span>
          </div>
          <div className="mt-1 text-[10px] gp-muted leading-snug">
            {pushReadiness.statusMessage}
          </div>
        </div>

        <div className="gp-inset rounded-xl border gp-border p-3.5">
          <div className="text-[11px] gp-muted">Owner Config Sync</div>
          <div className="mt-1 font-mono text-xs font-bold">
            {ownerVerified ? 'VERIFIED OWNER' : 'LOCAL ONLY'}
          </div>
          <div className="mt-1 text-[10px] gp-muted leading-snug">
            {syncMessage} {deviceId ? `(${deviceId})` : ''}
          </div>
        </div>
      </div>

      <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-4 gap-4 pt-1">
        <label className="space-y-1.5 text-xs">
          <span className="font-medium gp-muted">
            Alert Threshold SOC (default 60%)
          </span>
          <div className="flex items-center gap-2">
            <input
              type="number"
              min={1}
              max={99}
              value={config.thresholdSoc}
              onChange={(e) => {
                const nextT = Math.max(1, Math.min(99, Number(e.target.value) || 60));
                onUpdateConfig({
                  ...config,
                  thresholdSoc: nextT,
                  rearmAboveSoc: Math.max(nextT, config.rearmAboveSoc),
                  updatedAtMs: Date.now(),
                });
              }}
              className="w-24 px-2.5 py-1.5 rounded-xl border gp-border gp-inset font-mono text-sm focus:outline-none focus:ring-2 focus:ring-[var(--gp-accent)]/40"
            />
            <span className="font-mono gp-muted">%</span>
          </div>
        </label>

        <label className="space-y-1.5 text-xs">
          <span className="font-medium gp-muted">
            Re-arm Strictly Above (default 62%)
          </span>
          <div className="flex items-center gap-2">
            <input
              type="number"
              min={config.thresholdSoc}
              max={100}
              value={config.rearmAboveSoc}
              onChange={(e) => {
                const nextR = Math.max(
                  config.thresholdSoc,
                  Math.min(100, Number(e.target.value) || 62)
                );
                onUpdateConfig({
                  ...config,
                  rearmAboveSoc: nextR,
                  updatedAtMs: Date.now(),
                });
              }}
              className="w-24 px-2.5 py-1.5 rounded-xl border gp-border gp-inset font-mono text-sm focus:outline-none focus:ring-2 focus:ring-[var(--gp-accent)]/40"
            />
            <span className="font-mono gp-muted">%</span>
          </div>
        </label>

        <div className="gp-inset flex items-center justify-between rounded-xl border gp-border px-3.5 py-2.5">
          <span className="text-xs font-medium flex items-center gap-1.5">
            {config.soundEnabled ? <Volume2 className="w-3.5 h-3.5 gp-accent-text" /> : <VolumeX className="w-3.5 h-3.5 gp-muted" />}
            Sound
          </span>
          <input
            type="checkbox"
            checked={config.soundEnabled}
            onChange={(e) =>
              onUpdateConfig({ ...config, soundEnabled: e.target.checked, updatedAtMs: Date.now() })
            }
            className="h-4 w-4 accent-[var(--gp-accent)] cursor-pointer"
          />
        </div>

        <div className="gp-inset flex items-center justify-between rounded-xl border gp-border px-3.5 py-2.5">
          <span className="text-xs font-medium flex items-center gap-1.5">
            <Smartphone className="w-3.5 h-3.5 gp-accent-text" />
            Vibration
          </span>
          <input
            type="checkbox"
            checked={config.vibrationEnabled}
            onChange={(e) =>
              onUpdateConfig({
                ...config,
                vibrationEnabled: e.target.checked,
                updatedAtMs: Date.now(),
              })
            }
            className="h-4 w-4 accent-[var(--gp-accent)] cursor-pointer"
          />
        </div>
      </div>

      <div className="flex flex-wrap items-center gap-2.5 pt-1">
        <button
          type="button"
          disabled={busy}
          onClick={() => void handleEnablePush()}
          className="px-4 py-2 text-xs font-semibold rounded-xl gp-accent-btn disabled:opacity-50 cursor-pointer"
        >
          {busy
            ? 'Working...'
            : pushReadiness.fcmToken
            ? 'Refresh Push Token'
            : pushReadiness.permission === 'granted'
            ? 'Register Background Push'
            : 'Enable Notifications'}
        </button>

        {pushReadiness.fcmToken && (
          <button
            type="button"
            disabled={busy}
            onClick={() => void handleDisablePush()}
            className="px-3.5 py-2 text-xs font-medium rounded-xl border gp-border gp-inset hover:opacity-90 disabled:opacity-50 cursor-pointer"
          >
            Unregister Device Push
          </button>
        )}

        <button
          type="button"
          onClick={handleTest}
          className="px-3.5 py-2 text-xs font-medium rounded-xl border gp-border gp-inset hover:opacity-90 cursor-pointer"
        >
          Test Alarm Notification
        </button>
      </div>

      {!pushReadiness.vapidConfigured && (
        <div className="rounded-xl border border-amber-500/40 bg-amber-500/10 px-3.5 py-2.5 text-[11px] text-amber-800 dark:text-amber-200">
          Closed-app / locked-screen Web Push requires setting <code className="font-mono">VITE_FIREBASE_VAPID_KEY</code> in your build environment, upgrading Firebase to the Blaze plan, and deploying <code className="font-mono">database.rules.json</code> + <code className="font-mono">functions/</code>. Open-tab Web alerts and native Android BLE alerts work immediately without Blaze billing.
        </div>
      )}

      {feedback && (
        <div
          className={`rounded-xl border px-3.5 py-2.5 text-xs ${
            feedback.ok
              ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
              : 'border-amber-500/40 bg-amber-500/10 text-amber-700 dark:text-amber-300'
          }`}
        >
          {feedback.message}
        </div>
      )}
    </section>
  );
};
