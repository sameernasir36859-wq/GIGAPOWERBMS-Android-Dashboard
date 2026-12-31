import type { CSSProperties } from 'react';
import type { ChargingLedConfig } from '../theme/bmsThemes';
import {
  DEFAULT_CHARGING_LED_CONFIG,
  normalizeChargingLedConfig,
} from '../theme/bmsThemes';
import { BmsTelemetry } from '../types/bms';

export const CHARGING_START_CURRENT_A = 0.25;
export const CHARGING_HOLD_CURRENT_A = 0.12;
export const DISCHARGING_THRESHOLD_A = -0.15;

export interface ChargingStatusInput {
  telemetry: BmsTelemetry | null;
  isLiveTelemetry: boolean;
  wasCharging?: boolean;
}

function isPlaceholderOrDemoDevice(deviceId: string | null | undefined): boolean {
  const id = (deviceId ?? '').trim().toLowerCase();
  return (
    id.startsWith('demo') ||
    id.includes('mock') ||
    id.includes('placeholder') ||
    id.includes('sim-')
  );
}

/**
 * Evaluates whether the battery is genuinely charging based strictly on live, validated
 * JK BMS hardware telemetry (`hardware_ble`).
 *
 * - Returns `false` when telemetry is null, stale, waiting, disconnected, or simulated.
 * - Requires `chargeMosfetOn === true` so a disabled charge path cannot trigger a false positive.
 * - Uses hysteresis around zero current (`>= 0.25 A` to start, `>= 0.12 A` to remain active)
 *   to prevent LED flickering from minor sensor fluctuations near 0 A.
 * - Immediately returns `false` during discharge (`packCurrentA < 0`) or idle/standby.
 */
export function isGenuineBmsCharging({
  telemetry,
  isLiveTelemetry,
  wasCharging = false,
}: ChargingStatusInput): boolean {
  if (!isLiveTelemetry || telemetry === null) {
    return false;
  }

  if (
    telemetry.sourceMode !== 'hardware_ble' ||
    isPlaceholderOrDemoDevice(telemetry.deviceId)
  ) {
    return false;
  }

  if (
    !Number.isFinite(telemetry.packCurrentA) ||
    !Number.isFinite(telemetry.packVoltageV)
  ) {
    return false;
  }

  if (telemetry.chargeMosfetOn !== true) {
    return false;
  }

  if (
    telemetry.packCurrentA <= DISCHARGING_THRESHOLD_A ||
    telemetry.packCurrentA <= 0
  ) {
    return false;
  }

  if (Number.isFinite(telemetry.packPowerW) && telemetry.packPowerW < 0) {
    return false;
  }

  const thresholdA = wasCharging
    ? CHARGING_HOLD_CURRENT_A
    : CHARGING_START_CURRENT_A;
  return telemetry.packCurrentA >= thresholdA;
}

export function buildChargingLedStyles(
  config: ChargingLedConfig = DEFAULT_CHARGING_LED_CONFIG
): { coreStyle: CSSProperties; haloStyle: CSSProperties } {
  const safe = normalizeChargingLedConfig(config);
  const ratio = safe.glowIntensity / 100;
  const duration = `${safe.blinkIntervalMs}ms`;

  const coreStyle = {
    '--gp-led-duration': duration,
    animationDuration: duration,
    boxShadow:
      ratio <= 0
        ? 'none'
        : `0 0 ${Math.round(3 + 10 * ratio)}px ${Math.round(0.5 + 2 * ratio)}px rgba(16, 185, 129, ${(0.24 + 0.68 * ratio).toFixed(2)}), 0 0 ${Math.round(6 + 18 * ratio)}px ${Math.round(1 + 3.5 * ratio)}px rgba(52, 211, 153, ${(0.1 + 0.42 * ratio).toFixed(2)})`,
  } as CSSProperties & Record<string, string | number | undefined>;

  const haloStyle = {
    '--gp-led-duration': duration,
    '--gp-led-halo-max-opacity': ratio <= 0 ? 0 : Number((0.18 + 0.72 * ratio).toFixed(2)),
    animationDuration: duration,
    ...(ratio <= 0 ? { display: 'none' as const } : {}),
  } as CSSProperties & Record<string, string | number | undefined>;

  return { coreStyle, haloStyle };
}
