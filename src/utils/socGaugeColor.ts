/**
 * Shared dynamic colour interpolation for the GIGAPOWERBMS SOC circular gauge.
 *
 * Strictly presentation-layer math (zero Firebase/BLE/polling side effects):
 * - Unavailable / non-finite SOC -> returns null so the UI shows its unavailable/stale state.
 * - SOC >= 95% (95%..100%) -> #16C653 (full bright green)
 * - SOC <= 10% (0%..10%)   -> #EF3038 (full bright red)
 * - 10% < SOC < 95%        -> smooth continuous RGB interpolation through orange and yellow.
 *
 * Matches Android `SocGaugeColor.kt` stop-for-stop.
 */

export const SOC_FULL_GREEN_HEX = '#16C653';
export const SOC_CRITICAL_RED_HEX = '#EF3038';

interface ColorStop {
  soc: number;
  r: number;
  g: number;
  b: number;
}

const SOC_COLOR_STOPS: readonly ColorStop[] = [
  { soc: 10.0, r: 0xef, g: 0x30, b: 0x38 }, // #EF3038 bright red
  { soc: 35.0, r: 0xff, g: 0x7a, b: 0x18 }, // #FF7A18 bright orange
  { soc: 62.5, r: 0xfa, g: 0xcc, b: 0x15 }, // #FACC15 vivid yellow
  { soc: 95.0, r: 0x16, g: 0xc6, b: 0x53 }, // #16C653 bright green
];

function toHexByte(channel: number): string {
  return Math.max(0, Math.min(255, Math.round(channel)))
    .toString(16)
    .padStart(2, '0')
    .toUpperCase();
}

export function getDynamicSocColor(socPercent: number | null | undefined): string | null {
  if (socPercent === null || socPercent === undefined || !Number.isFinite(socPercent)) {
    return null;
  }

  const clamped = Math.max(0, Math.min(100, socPercent));

  if (clamped >= 95) {
    return SOC_FULL_GREEN_HEX;
  }
  if (clamped <= 10) {
    return SOC_CRITICAL_RED_HEX;
  }

  for (let i = 0; i < SOC_COLOR_STOPS.length - 1; i += 1) {
    const low = SOC_COLOR_STOPS[i];
    const high = SOC_COLOR_STOPS[i + 1];
    if (clamped >= low.soc && clamped <= high.soc) {
      const t = (clamped - low.soc) / (high.soc - low.soc);
      const r = low.r + (high.r - low.r) * t;
      const g = low.g + (high.g - low.g) * t;
      const b = low.b + (high.b - low.b) * t;
      return `#${toHexByte(r)}${toHexByte(g)}${toHexByte(b)}`;
    }
  }

  return SOC_FULL_GREEN_HEX;
}

export function parseHexRgb(hex: string): { r: number; g: number; b: number } {
  const clean = hex.replace('#', '');
  return {
    r: parseInt(clean.slice(0, 2), 16),
    g: parseInt(clean.slice(2, 4), 16),
    b: parseInt(clean.slice(4, 6), 16),
  };
}
