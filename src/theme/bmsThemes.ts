export type BmsThemeId = 'midnight_blue' | 'emerald_pro' | 'cyber_purple' | 'arctic_light';

export interface BmsThemeDefinition {
  id: BmsThemeId;
  name: string;
  shortDesc: string;
  isDark: boolean;
  swatches: {
    canvas: string;
    surface: string;
    inset: string;
    border: string;
    textPrimary: string;
    textMuted: string;
    accent: string;
    accent2: string;
    positive: string;
    warning: string;
    danger: string;
  };
}

export const BMS_THEMES: readonly BmsThemeDefinition[] = [
  {
    id: 'midnight_blue',
    name: 'Midnight Blue',
    shortDesc: 'Obsidian navy, cyan and emerald',
    isDark: true,
    swatches: {
      canvas: '#06090F',
      surface: '#0B111E',
      inset: '#080E1A',
      border: '#1B2945',
      textPrimary: '#F1F5F9',
      textMuted: '#94A3B8',
      accent: '#06B6D4',
      accent2: '#10B981',
      positive: '#10B981',
      warning: '#F59E0B',
      danger: '#EF4444',
    },
  },
  {
    id: 'emerald_pro',
    name: 'Emerald Pro',
    shortDesc: 'Obsidian, emerald and electric cyan',
    isDark: true,
    swatches: {
      canvas: '#050908',
      surface: '#0A1411',
      inset: '#070F0D',
      border: '#173028',
      textPrimary: '#ECFDF5',
      textMuted: '#8BA89F',
      accent: '#10B981',
      accent2: '#06B6D4',
      positive: '#34D399',
      warning: '#F59E0B',
      danger: '#EF4444',
    },
  },
  {
    id: 'cyber_purple',
    name: 'Cyber Purple',
    shortDesc: 'Deep obsidian, violet and neon magenta',
    isDark: true,
    swatches: {
      canvas: '#090614',
      surface: '#120D24',
      inset: '#0D091B',
      border: '#2B1F4D',
      textPrimary: '#F5F3FF',
      textMuted: '#A89CC8',
      accent: '#8B5CF6',
      accent2: '#D946EF',
      positive: '#10B981',
      warning: '#F59E0B',
      danger: '#F43F5E',
    },
  },
  {
    id: 'arctic_light',
    name: 'Arctic Light',
    shortDesc: 'Clean silver, slate and electric cyan',
    isDark: false,
    swatches: {
      canvas: '#F3F6FA',
      surface: '#FFFFFF',
      inset: '#EEF3F9',
      border: '#D5DFEC',
      textPrimary: '#0F172A',
      textMuted: '#475569',
      accent: '#0284C7',
      accent2: '#059669',
      positive: '#059669',
      warning: '#D97706',
      danger: '#DC2626',
    },
  },
] as const;

export const DEFAULT_THEME_ID: BmsThemeId = 'midnight_blue';

export const STORAGE_KEY_UI_THEME = 'gigapowerbms_ui_theme_v1';
export const STORAGE_KEY_CLOCK_PREFS = 'gigapowerbms_clock_prefs_v1';
export const STORAGE_KEY_GRAPH_PREFS = 'gigapowerbms_graph_prefs_v1';
export const STORAGE_KEY_CHARGING_LED_PREFS = 'gigapowerbms_charging_led_prefs_v1';

export function isValidThemeId(raw: unknown): raw is BmsThemeId {
  return (
    raw === 'midnight_blue' ||
    raw === 'emerald_pro' ||
    raw === 'cyber_purple' ||
    raw === 'arctic_light'
  );
}

export function getThemeDefinition(themeId: BmsThemeId): BmsThemeDefinition {
  return BMS_THEMES.find((t) => t.id === themeId) ?? BMS_THEMES[0];
}

export function loadSavedThemeId(): BmsThemeId {
  try {
    const raw = localStorage.getItem(STORAGE_KEY_UI_THEME);
    if (isValidThemeId(raw)) return raw;
  } catch {
    // Non-fatal
  }
  return DEFAULT_THEME_ID;
}

export function saveThemeId(themeId: BmsThemeId): void {
  try {
    localStorage.setItem(STORAGE_KEY_UI_THEME, themeId);
  } catch {
    // Non-fatal
  }
}

export function applyThemeToDocument(themeId: BmsThemeId): void {
  if (typeof document === 'undefined') return;
  const def = getThemeDefinition(themeId);
  const root = document.documentElement;
  root.setAttribute('data-theme', def.id);
  root.classList.toggle('dark', def.isDark);
  root.style.colorScheme = def.isDark ? 'dark' : 'light';
}

// ---------- Digital Clock Preferences (Dedicated Key) ----------

export type ClockFormat = '12h' | '24h';
export type ClockStyle = 'compact' | 'large';

export interface ClockConfig {
  enabled: boolean;
  format: ClockFormat;
  showDate: boolean;
  style: ClockStyle;
}

export const DEFAULT_CLOCK_CONFIG: ClockConfig = {
  enabled: true,
  format: '12h',
  showDate: true,
  style: 'compact',
};

export function normalizeClockConfig(raw?: Partial<ClockConfig> | null): ClockConfig {
  return {
    enabled: typeof raw?.enabled === 'boolean' ? raw.enabled : DEFAULT_CLOCK_CONFIG.enabled,
    format: raw?.format === '24h' ? '24h' : '12h',
    showDate: typeof raw?.showDate === 'boolean' ? raw.showDate : DEFAULT_CLOCK_CONFIG.showDate,
    style: raw?.style === 'large' ? 'large' : 'compact',
  };
}

export function loadClockConfig(): ClockConfig {
  try {
    const raw = localStorage.getItem(STORAGE_KEY_CLOCK_PREFS);
    if (raw) {
      return normalizeClockConfig(JSON.parse(raw) as Partial<ClockConfig>);
    }
  } catch {
    // Non-fatal
  }
  return { ...DEFAULT_CLOCK_CONFIG };
}

export function saveClockConfig(cfg: ClockConfig): ClockConfig {
  const safe = normalizeClockConfig(cfg);
  try {
    localStorage.setItem(STORAGE_KEY_CLOCK_PREFS, JSON.stringify(safe));
  } catch {
    // Non-fatal
  }
  return safe;
}

export function formatClockParts(date: Date, format: ClockFormat): { timeText: string; period: string; dateText: string } {
  const hours24 = date.getHours();
  const minutes = String(date.getMinutes()).padStart(2, '0');
  const seconds = String(date.getSeconds()).padStart(2, '0');
  const period = format === '12h' ? (hours24 >= 12 ? 'PM' : 'AM') : '';
  const displayHour =
    format === '12h'
      ? String(hours24 % 12 === 0 ? 12 : hours24 % 12).padStart(2, '0')
      : String(hours24).padStart(2, '0');
  const timeText = `${displayHour}:${minutes}:${seconds}`;
  const dateText = date.toLocaleDateString(undefined, {
    weekday: 'short',
    month: 'short',
    day: 'numeric',
    year: 'numeric',
  });
  return { timeText, period, dateText };
}

// ---------- Interactive Graph Preferences (Dedicated Key) ----------

export type GraphRange = '1h' | '6h' | '24h' | '7d';
export type GraphMetric = 'soc' | 'voltage' | 'current' | 'power' | 'cells' | 'delta';

export interface GraphPreferences {
  range: GraphRange;
  metric: GraphMetric;
  hiddenCells: number[]; // 1-based cell indices hidden by user
}

export const GRAPH_RANGE_MS: Record<GraphRange, number> = {
  '1h': 60 * 60 * 1000,
  '6h': 6 * 60 * 60 * 1000,
  '24h': 24 * 60 * 60 * 1000,
  '7d': 7 * 24 * 60 * 60 * 1000,
};

export const GRAPH_RANGE_LABELS: Record<GraphRange, string> = {
  '1h': '1 Hour',
  '6h': '6 Hours',
  '24h': '24 Hours',
  '7d': '7 Days',
};

export const CELL_SERIES_COLORS: readonly string[] = [
  '#06B6D4', // C1
  '#3B82F6', // C2
  '#10B981', // C3
  '#22C55E', // C4
  '#8B5CF6', // C5
  '#D946EF', // C6
  '#F59E0B', // C7
  '#F43F5E', // C8
] as const;

export const DEFAULT_GRAPH_PREFS: GraphPreferences = {
  range: '1h',
  metric: 'soc',
  hiddenCells: [],
};

export function normalizeGraphPrefs(raw?: Partial<GraphPreferences> | null): GraphPreferences {
  const range: GraphRange =
    raw?.range === '1h' || raw?.range === '6h' || raw?.range === '24h' || raw?.range === '7d'
      ? raw.range
      : '1h';
  const metric: GraphMetric =
    raw?.metric === 'soc' ||
    raw?.metric === 'voltage' ||
    raw?.metric === 'current' ||
    raw?.metric === 'power' ||
    raw?.metric === 'cells' ||
    raw?.metric === 'delta'
      ? raw.metric
      : 'soc';
  const hiddenCells = Array.isArray(raw?.hiddenCells)
    ? Array.from(
        new Set(
          raw.hiddenCells.filter(
            (n): n is number => typeof n === 'number' && Number.isInteger(n) && n >= 1 && n <= 32
          )
        )
      ).sort((a, b) => a - b)
    : [];
  return { range, metric, hiddenCells };
}

export function loadGraphPrefs(): GraphPreferences {
  try {
    const raw = localStorage.getItem(STORAGE_KEY_GRAPH_PREFS);
    if (raw) {
      return normalizeGraphPrefs(JSON.parse(raw) as Partial<GraphPreferences>);
    }
  } catch {
    // Non-fatal
  }
  return { ...DEFAULT_GRAPH_PREFS };
}

export function saveGraphPrefs(prefs: GraphPreferences): GraphPreferences {
  const safe = normalizeGraphPrefs(prefs);
  try {
    localStorage.setItem(STORAGE_KEY_GRAPH_PREFS, JSON.stringify(safe));
  } catch {
    // Non-fatal
  }
  return safe;
}

export function filterHistoryByRange<T extends { timestampMs: number }>(
  points: readonly T[],
  range: GraphRange,
  nowMs: number
): T[] {
  const cutoff = nowMs - GRAPH_RANGE_MS[range];
  return points.filter(
    (p) => typeof p.timestampMs === 'number' && Number.isFinite(p.timestampMs) && p.timestampMs >= cutoff && p.timestampMs <= nowMs + 30_000
  );
}

// ---------- Charging Indicator LED Preferences (Dedicated Key) ----------

export interface ChargingLedConfig {
  blinkIntervalMs: number; // 600ms (Fast) .. 3000ms (Slow)
  glowIntensity: number; // 0 .. 100
}

export const MIN_CHARGING_LED_INTERVAL_MS = 600;
export const MAX_CHARGING_LED_INTERVAL_MS = 3000;

export const DEFAULT_CHARGING_LED_CONFIG: ChargingLedConfig = {
  blinkIntervalMs: 1600,
  glowIntensity: 65,
};

export function normalizeChargingLedConfig(
  raw?: Partial<ChargingLedConfig> | null
): ChargingLedConfig {
  const rawInterval = Number(raw?.blinkIntervalMs);
  const blinkIntervalMs = Number.isFinite(rawInterval)
    ? Math.max(
        MIN_CHARGING_LED_INTERVAL_MS,
        Math.min(MAX_CHARGING_LED_INTERVAL_MS, Math.round(rawInterval / 100) * 100)
      )
    : DEFAULT_CHARGING_LED_CONFIG.blinkIntervalMs;

  const rawGlow = Number(raw?.glowIntensity);
  const glowIntensity = Number.isFinite(rawGlow)
    ? Math.max(0, Math.min(100, Math.round(rawGlow)))
    : DEFAULT_CHARGING_LED_CONFIG.glowIntensity;

  return { blinkIntervalMs, glowIntensity };
}

export function loadChargingLedConfig(): ChargingLedConfig {
  try {
    const raw = localStorage.getItem(STORAGE_KEY_CHARGING_LED_PREFS);
    if (raw) {
      return normalizeChargingLedConfig(JSON.parse(raw) as Partial<ChargingLedConfig>);
    }
  } catch {
    // Non-fatal
  }
  return { ...DEFAULT_CHARGING_LED_CONFIG };
}

export function saveChargingLedConfig(cfg: ChargingLedConfig): ChargingLedConfig {
  const safe = normalizeChargingLedConfig(cfg);
  try {
    localStorage.setItem(STORAGE_KEY_CHARGING_LED_PREFS, JSON.stringify(safe));
  } catch {
    // Non-fatal
  }
  return safe;
}
