import { CHEMISTRY_PROFILES } from '../data/bmsParameters';
import { BatteryChemistry, BmsConfigParam, SafetyValidationResult } from '../types/bms';

function getNumericParam(params: BmsConfigParam[], id: string, overrideValue?: number): number | null {
  if (overrideValue !== undefined) return overrideValue;
  const found = params.find((p) => p.id === id);
  if (!found) return null;
  return typeof found.currentValue === 'number' ? found.currentValue : null;
}

export function validateParameterWrite(
  param: BmsConfigParam,
  nextValue: number | boolean | string,
  allParams: BmsConfigParam[]
): SafetyValidationResult {
  const messages: string[] = [];
  const conflicts: string[] = [];

  if (param.access === 'read_only') {
    return {
      valid: false,
      severity: 'blocked',
      messages: [`${param.name} is hardware read-only and cannot be written.`],
      conflicts: [],
    };
  }

  if (param.access === 'unsupported') {
    return {
      valid: false,
      severity: 'blocked',
      messages: [`${param.name} is unsupported by the detected BMS firmware.`],
      conflicts: [],
    };
  }

  if (param.dataType === 'number') {
    const num = Number(nextValue);
    if (Number.isNaN(num)) {
      return {
        valid: false,
        severity: 'blocked',
        messages: ['Entered value is not a valid number.'],
        conflicts: [],
      };
    }

    if (num < param.minAllowed || num > param.maxAllowed) {
      return {
        valid: false,
        severity: 'blocked',
        messages: [
          `Value ${num} ${param.unit} is outside engineering limits (${param.minAllowed}–${param.maxAllowed} ${param.unit}).`,
        ],
        conflicts: [],
      };
    }

    const chemParam = allParams.find((p) => p.id === 'battery_chemistry');
    const chemistry = ((chemParam?.currentValue as BatteryChemistry) || 'LFP') as BatteryChemistry;
    const profile = CHEMISTRY_PROFILES[chemistry] ?? CHEMISTRY_PROFILES.LFP;

    if (param.id === 'cell_ovp') {
      if (num > profile.cellOvpMax) {
        conflicts.push(
          `Cell OVP (${num}V) exceeds ${profile.label} safe ceiling (${profile.cellOvpMax}V). Risk of electrolyte decomposition or thermal runaway.`
        );
      }
      const ovpr = getNumericParam(allParams, 'cell_ovpr');
      if (ovpr !== null && num <= ovpr) {
        conflicts.push(`Cell OVP (${num}V) must be strictly greater than Cell OVPR (${ovpr}V).`);
      }
    }

    if (param.id === 'cell_ovpr') {
      const ovp = getNumericParam(allParams, 'cell_ovp');
      if (ovp !== null && num >= ovp) {
        conflicts.push(`Cell OVPR (${num}V) must be strictly below Cell OVP (${ovp}V).`);
      }
    }

    if (param.id === 'cell_uvp') {
      if (num < profile.cellUvpMin) {
        conflicts.push(
          `Cell UVP (${num}V) is below ${profile.label} safe floor (${profile.cellUvpMin}V). Risk of irreversible copper shunt dissolution.`
        );
      }
      const uvpr = getNumericParam(allParams, 'cell_uvpr');
      if (uvpr !== null && num >= uvpr) {
        conflicts.push(`Cell UVP (${num}V) must be strictly below Cell UVPR (${uvpr}V).`);
      }
      const powerOff = getNumericParam(allParams, 'power_off_voltage');
      if (powerOff !== null && num <= powerOff) {
        conflicts.push(`Cell UVP (${num}V) must be greater than Auto Power-Off (${powerOff}V).`);
      }
    }

    if (param.id === 'cell_uvpr') {
      const uvp = getNumericParam(allParams, 'cell_uvp');
      if (uvp !== null && num <= uvp) {
        conflicts.push(`Cell UVPR (${num}V) must be strictly greater than Cell UVP (${uvp}V).`);
      }
    }

    if (param.id === 'power_off_voltage') {
      const uvp = getNumericParam(allParams, 'cell_uvp');
      if (uvp !== null && num >= uvp) {
        conflicts.push(`Auto Power-Off (${num}V) must be strictly below Cell UVP (${uvp}V).`);
      }
    }

    if (param.id === 'charge_utp' && num < 0 && chemistry === 'LFP') {
      messages.push(
        `Warning: Charging ${chemistry} cells below 0°C (${num}°C) causes permanent metallic lithium plating.`
      );
    }

    if (param.id === 'charge_otp') {
      const rec = getNumericParam(allParams, 'charge_otp_recovery');
      if (rec !== null && num <= rec) {
        conflicts.push(`Charge OTP (${num}°C) must exceed Charge OTP Recovery (${rec}°C).`);
      }
    }

    if (param.id === 'cell_count') {
      messages.push(
        `Changing Series Cell Count to ${num}S alters total pack protection scaling. Verify physical balance-lead wiring before committing.`
      );
    }
  }

  if (conflicts.length > 0) {
    return {
      valid: false,
      severity: 'blocked',
      messages,
      conflicts,
    };
  }

  if (messages.length > 0 || param.criticalSafety) {
    return {
      valid: true,
      severity: 'warning',
      messages:
        messages.length > 0
          ? messages
          : [`${param.name} is a critical battery safety parameter. Hardware read-back verification is required.`],
      conflicts: [],
    };
  }

  return {
    valid: true,
    severity: 'safe',
    messages: ['Parameter within chemistry and firmware engineering limits.'],
    conflicts: [],
  };
}
