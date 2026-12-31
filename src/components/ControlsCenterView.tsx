import React, { useState } from 'react';
import {
  Activity,
  AlertOctagon,
  AlertTriangle,
  CheckCircle2,
  Cpu,
  Loader2,
  Power,
  RefreshCw,
  Scale,
  ShieldAlert,
  ShieldCheck,
  Zap,
} from 'lucide-react';
import {
  AuditLogEntry,
  BleConnectionState,
  BmsDeviceInfo,
  BmsTelemetry,
  CommandExecutionRecord,
} from '../types/bms';

interface ControlsCenterViewProps {
  telemetry: BmsTelemetry | null;
  deviceInfo: BmsDeviceInfo | null;
  connectionState: BleConnectionState;
  controlTransport?: 'local_ble' | 'firebase_gateway' | 'offline';
  gatewayDeviceId?: string | null;
  commandHistory: CommandExecutionRecord[];
  auditLogs: AuditLogEntry[];
  onExecuteControl: (
    action:
      | 'toggle_charge'
      | 'toggle_discharge'
      | 'toggle_balancer'
      | 'emergency_cutoff'
      | 'restart_bms'
      | 'power_off_bms'
  ) => Promise<{ ok: boolean; verified?: boolean; status?: string; message: string } | void>;
}

export const ControlsCenterView: React.FC<ControlsCenterViewProps> = ({
  telemetry,
  deviceInfo,
  connectionState,
  controlTransport,
  gatewayDeviceId,
  commandHistory,
  auditLogs,
  onExecuteControl,
}) => {
  const [confirmAction, setConfirmAction] = useState<{
    action:
      | 'toggle_charge'
      | 'toggle_discharge'
      | 'toggle_balancer'
      | 'emergency_cutoff'
      | 'restart_bms'
      | 'power_off_bms';
    title: string;
    consequence: string;
    requirePhrase?: string;
  } | null>(null);
  const [typedPhrase, setTypedPhrase] = useState('');
  const [busyAction, setBusyAction] = useState<string | null>(null);
  const [feedbackBanner, setFeedbackBanner] = useState<{
    ok: boolean;
    verified?: boolean;
    message: string;
  } | null>(null);

  const effectiveTransport =
    controlTransport ?? (connectionState === 'connected_verified' ? 'local_ble' : 'offline');
  const isBusy = busyAction !== null;
  const canControl = telemetry !== null && effectiveTransport !== 'offline' && !isBusy;

  const openConfirm = (
    action: NonNullable<typeof confirmAction>['action'],
    title: string,
    consequence: string,
    requirePhrase?: string
  ) => {
    setTypedPhrase('');
    setConfirmAction({ action, title, consequence, requirePhrase });
  };

  const handleConfirm = async () => {
    if (!confirmAction) return;
    if (confirmAction.requirePhrase && typedPhrase !== confirmAction.requirePhrase) return;
    const act = confirmAction.action;
    setConfirmAction(null);
    setBusyAction(act);
    try {
      const res = await onExecuteControl(act);
      if (res) {
        setFeedbackBanner(res);
      }
    } finally {
      setBusyAction(null);
    }
  };

  return (
    <div className="space-y-6">
      {/* Futuristic Command Header */}
      <section className="gp-hero-stage border rounded-2xl p-5 sm:p-6 space-y-4 relative overflow-hidden">
        <div aria-hidden="true" className="pointer-events-none absolute inset-0 gp-telemetry-grid opacity-45" />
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
              <Zap className="w-3.5 h-3.5" />
              <span>Direct Hardware Stage Switching</span>
            </div>
            <h1 className="font-display-tech text-xl sm:text-2xl font-bold tracking-wide">
              MOSFET &amp; Power Control Center
            </h1>
            <p className="text-xs gp-muted max-w-2xl">
              Explicitly separates Charge/Discharge MOSFET stages from BMS power-off commands. Every action dispatches through your authenticated gateway link and logs to the immutable audit trail.
            </p>
          </div>

          <div
            className={`px-3.5 py-2 rounded-xl border font-mono text-xs font-bold shrink-0 ${
              effectiveTransport !== 'offline' && telemetry !== null
                ? 'border-emerald-500/50 bg-emerald-500/12 text-emerald-500 shadow-[0_0_20px_-8px_rgba(16,185,129,0.65)]'
                : 'gp-inset gp-border gp-muted'
            }`}
          >
            {effectiveTransport === 'local_ble' && telemetry !== null
              ? 'DIRECT WEB BLE · ARMED'
              : effectiveTransport === 'firebase_gateway' && telemetry !== null
              ? `GATEWAY (${gatewayDeviceId || 'ONLINE'}) · ARMED`
              : 'HARDWARE OFFLINE'}
          </div>
        </div>
      </section>

      {/* Unavailable Warning */}
      {effectiveTransport === 'offline' || telemetry === null ? (
        <div className="border border-amber-500/45 bg-amber-500/10 rounded-2xl p-4 text-xs font-mono text-amber-800 dark:text-amber-300 flex items-center gap-3">
          <ShieldAlert className="w-4 h-4 shrink-0" />
          <span>
            {effectiveTransport === 'offline'
              ? 'Hardware control unavailable: Android gateway or physical JK BMS BLE link is offline.'
              : 'Waiting for genuine live JK BMS telemetry before enabling MOSFET switch controls.'}
          </span>
        </div>
      ) : null}

      {/* Feedback Banner */}
      {feedbackBanner && (
        <div
          className={`border rounded-2xl p-4 text-xs font-mono flex items-center justify-between gap-3 ${
            feedbackBanner.ok && feedbackBanner.verified
              ? 'border-emerald-500/50 bg-emerald-500/12 text-emerald-700 dark:text-emerald-300'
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
            className="font-tech uppercase tracking-wider text-[11px] underline shrink-0 cursor-pointer"
          >
            Dismiss
          </button>
        </div>
      )}

      {/* Critical Battery Controls */}
      <section className="gp-cfg-panel border rounded-2xl p-5 sm:p-6 space-y-5">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h2 className="font-tech text-base font-bold uppercase tracking-wider flex items-center gap-2">
            <Cpu className="w-4 h-4 gp-accent-text" />
            <span>MOSFET &amp; BMS Power Controls</span>
          </h2>
          <span className="font-mono text-xs gp-muted">
            {deviceInfo?.deviceName ?? '--'} · Protocol: {deviceInfo?.protocolVariant ?? '--'}
          </span>
        </div>

        <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
          {/* Charge MOSFET */}
          <div
            className="gp-cfg-param-card border rounded-2xl p-5 space-y-4"
            style={{
              borderColor: telemetry?.chargeMosfetOn ? 'rgba(16, 185, 129, 0.55)' : undefined,
              boxShadow: telemetry?.chargeMosfetOn ? '0 0 26px -12px rgba(16, 185, 129, 0.6)' : undefined,
            }}
          >
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2.5">
                <span className="inline-flex items-center justify-center w-9 h-9 rounded-xl border border-emerald-500/40 bg-emerald-500/12 text-emerald-500">
                  <Zap className="w-4 h-4" />
                </span>
                <div>
                  <div className="font-tech text-sm font-bold uppercase tracking-wide">
                    Charging MOSFET
                  </div>
                  <div className="font-mono text-[10px] gp-muted">Register 0x1D</div>
                </div>
              </div>
              <span
                className={`font-mono text-xs font-extrabold px-2.5 py-0.5 rounded-md border ${
                  !telemetry
                    ? 'gp-border gp-muted'
                    : telemetry.chargeMosfetOn
                    ? 'border-emerald-500/50 bg-emerald-500/15 text-emerald-500'
                    : 'border-rose-500/50 bg-rose-500/15 text-rose-500'
                }`}
              >
                {telemetry ? (telemetry.chargeMosfetOn ? 'ON' : 'OFF') : '--'}
              </span>
            </div>
            <p className="text-xs gp-muted leading-relaxed">
              Cuts solar/charger current path only; BMS logic and discharge path remain online.
            </p>
            <button
              type="button"
              disabled={!canControl}
              onClick={() =>
                openConfirm(
                  'toggle_charge',
                  `${telemetry?.chargeMosfetOn ? 'Disable' : 'Enable'} Charging MOSFET`,
                  telemetry?.chargeMosfetOn
                    ? 'Solar MPPT / charger current into the battery pack will stop immediately. Discharge path remains unaffected.'
                    : 'Charging MOSFET will close, allowing charge current if no protection faults are active.'
                )
              }
              className={`w-full py-2.5 px-4 rounded-xl font-tech text-xs font-bold uppercase tracking-wider inline-flex items-center justify-center gap-2 cursor-pointer ${
                telemetry?.chargeMosfetOn ? 'gp-cfg-btn' : 'gp-cfg-btn-primary'
              }`}
            >
              {busyAction === 'toggle_charge' && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
              {telemetry
                ? telemetry.chargeMosfetOn
                  ? 'Disable Charge MOSFET'
                  : 'Enable Charge MOSFET'
                : 'Charge MOSFET (--)'}
            </button>
          </div>

          {/* Discharge MOSFET */}
          <div
            className="gp-cfg-param-card border rounded-2xl p-5 space-y-4"
            style={{
              borderColor: telemetry?.dischargeMosfetOn ? 'rgba(6, 182, 212, 0.55)' : undefined,
              boxShadow: telemetry?.dischargeMosfetOn ? '0 0 26px -12px rgba(6, 182, 212, 0.6)' : undefined,
            }}
          >
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2.5">
                <span className="inline-flex items-center justify-center w-9 h-9 rounded-xl border gp-accent-soft">
                  <Power className="w-4 h-4" />
                </span>
                <div>
                  <div className="font-tech text-sm font-bold uppercase tracking-wide">
                    Discharging MOSFET
                  </div>
                  <div className="font-mono text-[10px] gp-muted">Register 0x1E</div>
                </div>
              </div>
              <span
                className={`font-mono text-xs font-extrabold px-2.5 py-0.5 rounded-md border ${
                  !telemetry
                    ? 'gp-border gp-muted'
                    : telemetry.dischargeMosfetOn
                    ? 'border-cyan-500/50 bg-cyan-500/15 gp-accent-text'
                    : 'border-rose-500/50 bg-rose-500/15 text-rose-500'
                }`}
              >
                {telemetry ? (telemetry.dischargeMosfetOn ? 'ON' : 'OFF') : '--'}
              </span>
            </div>
            <p className="text-xs gp-muted leading-relaxed">
              Disconnects inverter and DC loads from pack terminals while BMS telemetry continues.
            </p>
            <button
              type="button"
              disabled={!canControl}
              onClick={() =>
                openConfirm(
                  'toggle_discharge',
                  `${telemetry?.dischargeMosfetOn ? 'Disable' : 'Enable'} Discharging MOSFET`,
                  telemetry?.dischargeMosfetOn
                    ? 'All inverter and DC load power from this battery bank will disconnect immediately.'
                    : 'Discharging MOSFET will close, restoring power to connected loads.'
                )
              }
              className={`w-full py-2.5 px-4 rounded-xl font-tech text-xs font-bold uppercase tracking-wider inline-flex items-center justify-center gap-2 cursor-pointer ${
                telemetry?.dischargeMosfetOn ? 'gp-cfg-btn' : 'gp-cfg-btn-primary'
              }`}
            >
              {busyAction === 'toggle_discharge' && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
              {telemetry
                ? telemetry.dischargeMosfetOn
                  ? 'Disable Discharge MOSFET'
                  : 'Enable Discharge MOSFET'
                : 'Discharge MOSFET (--)'}
            </button>
          </div>

          {/* Active Balancer */}
          <div
            className="gp-cfg-param-card border rounded-2xl p-5 space-y-4"
            style={{
              borderColor: telemetry?.balancerEnabled ? 'rgba(245, 158, 11, 0.55)' : undefined,
              boxShadow: telemetry?.balancerEnabled ? '0 0 26px -12px rgba(245, 158, 11, 0.5)' : undefined,
            }}
          >
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2.5">
                <span className="inline-flex items-center justify-center w-9 h-9 rounded-xl border border-amber-500/40 bg-amber-500/12 text-amber-500">
                  <Scale className="w-4 h-4" />
                </span>
                <div>
                  <div className="font-tech text-sm font-bold uppercase tracking-wide">
                    Active Balancer
                  </div>
                  <div className="font-mono text-[10px] gp-muted">Register 0x1F</div>
                </div>
              </div>
              <span
                className={`font-mono text-xs font-extrabold px-2.5 py-0.5 rounded-md border ${
                  !telemetry
                    ? 'gp-border gp-muted'
                    : telemetry.balancerEnabled
                    ? 'border-amber-500/50 bg-amber-500/15 text-amber-500'
                    : 'gp-border gp-muted'
                }`}
              >
                {telemetry ? (telemetry.balancerEnabled ? 'ON' : 'OFF') : '--'}
              </span>
            </div>
            <p className="text-xs gp-muted leading-relaxed">
              Controls supercapacitor charge redistribution across cells above start threshold.
            </p>
            <button
              type="button"
              disabled={!canControl}
              onClick={() =>
                openConfirm(
                  'toggle_balancer',
                  `${telemetry?.balancerEnabled ? 'Disable' : 'Enable'} Active Balancer`,
                  telemetry?.balancerEnabled
                    ? 'Active cell-to-cell balancing will pause until re-enabled.'
                    : 'Active balancing will run whenever cell voltage exceeds start threshold and delta trigger.'
                )
              }
              className="gp-cfg-btn w-full py-2.5 px-4 rounded-xl font-tech text-xs font-bold uppercase tracking-wider inline-flex items-center justify-center gap-2 cursor-pointer"
            >
              {busyAction === 'toggle_balancer' && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
              {telemetry
                ? telemetry.balancerEnabled
                  ? 'Disable Balancer'
                  : 'Enable Balancer'
                : 'Active Balancer (--)'}
            </button>
          </div>
        </div>

        {/* High-Risk Power Action Strip */}
        <div className="grid grid-cols-1 md:grid-cols-3 gap-4 pt-2 border-t gp-border">
          <button
            type="button"
            disabled={!canControl}
            onClick={() =>
              openConfirm(
                'emergency_cutoff',
                'Emergency MOSFET Cutoff',
                'Immediately disables BOTH Charging and Discharging MOSFETs while keeping BMS telemetry alive.'
              )
            }
            className="gp-cfg-btn-danger inline-flex items-center justify-center gap-2 py-3 px-4 font-tech text-xs font-bold uppercase tracking-wider rounded-xl cursor-pointer"
          >
            {busyAction === 'emergency_cutoff' ? (
              <Loader2 className="w-4 h-4 animate-spin" />
            ) : (
              <AlertOctagon className="w-4 h-4" />
            )}
            <span>Emergency Cutoff (CHG + DSG OFF)</span>
          </button>

          <button
            type="button"
            disabled={!canControl}
            onClick={() =>
              openConfirm(
                'restart_bms',
                'BMS Firmware Warm Restart',
                'Reboots BMS microcontroller. Link will drop briefly and automatically reconnect.'
              )
            }
            className="gp-cfg-btn-warning inline-flex items-center justify-center gap-2 py-3 px-4 font-tech text-xs font-bold uppercase tracking-wider rounded-xl text-amber-700 dark:text-amber-300 cursor-pointer"
          >
            {busyAction === 'restart_bms' ? (
              <Loader2 className="w-4 h-4 animate-spin" />
            ) : (
              <RefreshCw className="w-4 h-4" />
            )}
            <span>Restart BMS Controller</span>
          </button>

          <button
            type="button"
            disabled={!canControl}
            onClick={() =>
              openConfirm(
                'power_off_bms',
                'Complete BMS Power-Off (Deep Shutdown)',
                'Completely powers down the BMS electronics and Bluetooth radio. Physical button press or charger wake pulse will be required to turn the BMS back on.',
                'POWER OFF'
              )
            }
            className="gp-cfg-btn inline-flex items-center justify-center gap-2 py-3 px-4 font-tech text-xs font-bold uppercase tracking-wider rounded-xl border-rose-500/50 text-rose-600 dark:text-rose-300 cursor-pointer"
          >
            {busyAction === 'power_off_bms' ? (
              <Loader2 className="w-4 h-4 animate-spin" />
            ) : (
              <Power className="w-4 h-4" />
            )}
            <span>BMS Deep Power-Off</span>
          </button>
        </div>
      </section>

      {/* Command Queue & Immutable Audit Trail */}
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-5">
        <section className="gp-cfg-panel border rounded-2xl p-5 space-y-3">
          <div className="flex items-center gap-2">
            <Activity className="w-4 h-4 gp-accent-text" />
            <h2 className="font-tech text-sm font-bold uppercase tracking-wider">
              Command Execution Queue
            </h2>
          </div>
          {commandHistory.length === 0 ? (
            <p className="text-xs font-mono gp-muted">
              No configuration or control commands sent in this session.
            </p>
          ) : (
            <div className="divide-y divide-[var(--gp-border)] text-xs font-mono">
              {commandHistory.slice(0, 12).map((cmd) => {
                const statusMeta =
                  cmd.status === 'verified_readback'
                    ? { label: 'GW Verified', cls: 'text-emerald-600 dark:text-emerald-400' }
                    : cmd.status === 'pending_validation'
                    ? { label: 'Queued (Validating)', cls: 'gp-muted' }
                    : cmd.status === 'pending_gateway'
                    ? { label: 'Queued (Gateway)', cls: 'text-amber-600 dark:text-amber-400' }
                    : cmd.status === 'sent_to_bms'
                    ? { label: 'Sent to BMS', cls: 'gp-accent-text' }
                    : cmd.status === 'acknowledged'
                    ? { label: 'ACK Only (Unverified)', cls: 'text-amber-600 dark:text-amber-400' }
                    : cmd.status === 'rejected'
                    ? { label: 'Rejected', cls: 'text-rose-600 dark:text-rose-400' }
                    : cmd.status === 'failed_offline'
                    ? { label: 'Failed / Offline', cls: 'text-rose-600 dark:text-rose-400' }
                    : cmd.status === 'expired'
                    ? { label: 'Timed Out', cls: 'text-rose-600 dark:text-rose-400' }
                    : { label: cmd.status, cls: 'text-amber-600 dark:text-amber-400' };
                return (
                  <div key={cmd.commandId} className="py-2.5 flex items-center justify-between gap-2">
                    <div className="min-w-0">
                      <div className="font-semibold truncate">
                        {cmd.targetName}: {cmd.previousValue} → {cmd.requestedValue}
                      </div>
                      <div className="gp-muted text-[10px]">
                        HW BMS · ID {cmd.commandId} · {new Date(cmd.createdAtIso).toLocaleTimeString()}
                      </div>
                      {cmd.errorMessage && (
                        <div className="text-[11px] text-rose-600 dark:text-rose-400 mt-0.5">
                          {cmd.errorMessage}
                        </div>
                      )}
                    </div>
                    <span className={`shrink-0 font-bold text-[10px] uppercase tracking-wider ${statusMeta.cls}`}>
                      {statusMeta.label}
                    </span>
                  </div>
                );
              })}
            </div>
          )}
        </section>

        <section className="gp-cfg-panel border rounded-2xl p-5 space-y-3">
          <div className="flex items-center gap-2">
            <ShieldCheck className="w-4 h-4 text-emerald-500" />
            <h2 className="font-tech text-sm font-bold uppercase tracking-wider">
              Immutable Audit Log
            </h2>
          </div>
          {auditLogs.length === 0 ? (
            <p className="text-xs font-mono gp-muted">
              Audit records appear automatically after command or MOSFET actions.
            </p>
          ) : (
            <div className="divide-y divide-[var(--gp-border)] text-xs">
              {auditLogs.slice(0, 12).map((entry) => {
                const isTrustedHwVerified = entry.hardwareVerified === true;
                return (
                  <div key={entry.id} className="py-2.5 space-y-0.5">
                    <div className="flex justify-between font-medium gap-2">
                      <span className="truncate">{entry.summary}</span>
                      <span className="font-mono gp-muted shrink-0">
                        {new Date(entry.timestampIso).toLocaleTimeString()}
                      </span>
                    </div>
                    <div className="font-mono text-[10px] gp-muted flex flex-wrap items-center gap-1.5">
                      <span>HW BMS</span>
                      <span>·</span>
                      <span>
                        {entry.beforeValue} → {entry.afterValue}
                      </span>
                      <span>·</span>
                      <span
                        className={
                          isTrustedHwVerified
                            ? 'text-emerald-600 dark:text-emerald-400 font-bold'
                            : 'text-amber-600 dark:text-amber-400'
                        }
                      >
                        {isTrustedHwVerified ? 'GW Verified' : 'Unverified'}
                      </span>
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </section>
      </div>

      {/* Critical Confirmation Modal */}
      {confirmAction && (
        <div className="fixed inset-0 z-50 bg-black/75 backdrop-blur-sm flex items-center justify-center p-4">
          <div className="w-full max-w-md gp-cfg-panel rounded-2xl border border-rose-500/50 p-6 space-y-4">
            <div className="flex items-center gap-2.5">
              <AlertOctagon className="w-5 h-5 text-rose-500 shrink-0" />
              <h3 className="font-display-tech text-base font-bold uppercase tracking-wide">
                {confirmAction.title}
              </h3>
            </div>
            <p className="text-xs gp-muted leading-relaxed">{confirmAction.consequence}</p>

            {confirmAction.requirePhrase && (
              <div className="space-y-1.5">
                <label className="block font-tech text-xs font-bold uppercase tracking-wider text-rose-500">
                  Type <strong>{confirmAction.requirePhrase}</strong> to authorize:
                </label>
                <input
                  type="text"
                  value={typedPhrase}
                  onChange={(e) => setTypedPhrase(e.target.value)}
                  className="gp-cfg-input w-full px-3 py-2 text-xs font-mono rounded-xl"
                  placeholder={confirmAction.requirePhrase}
                />
              </div>
            )}

            <div className="flex justify-end gap-2.5 pt-2">
              <button
                type="button"
                onClick={() => setConfirmAction(null)}
                className="gp-cfg-btn px-4 py-2 font-tech text-xs font-semibold uppercase tracking-wider rounded-xl cursor-pointer"
              >
                Cancel
              </button>
              <button
                type="button"
                disabled={
                  Boolean(confirmAction.requirePhrase) &&
                  typedPhrase !== confirmAction.requirePhrase
                }
                onClick={handleConfirm}
                className="gp-cfg-btn-danger px-4 py-2 font-tech text-xs font-bold uppercase tracking-wider rounded-xl cursor-pointer"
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
