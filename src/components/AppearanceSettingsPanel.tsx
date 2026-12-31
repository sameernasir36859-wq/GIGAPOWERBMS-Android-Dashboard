import React from 'react';
import { Check, Clock, Palette, Sparkles, RotateCcw } from 'lucide-react';
import {
  BMS_THEMES,
  BmsThemeId,
  ChargingLedConfig,
  ClockConfig,
  DEFAULT_CHARGING_LED_CONFIG,
  MAX_CHARGING_LED_INTERVAL_MS,
  MIN_CHARGING_LED_INTERVAL_MS,
  normalizeChargingLedConfig,
} from '../theme/bmsThemes';
import { buildChargingLedStyles } from '../utils/chargingStatus';

interface AppearanceSettingsPanelProps {
  themeId: BmsThemeId;
  clockConfig: ClockConfig;
  chargingLedConfig?: ChargingLedConfig;
  onSelectTheme: (next: BmsThemeId) => void;
  onUpdateClock: (next: ClockConfig) => void;
  onUpdateChargingLed?: (next: ChargingLedConfig) => void;
}

export const AppearanceSettingsPanel: React.FC<AppearanceSettingsPanelProps> = ({
  themeId,
  clockConfig,
  chargingLedConfig = DEFAULT_CHARGING_LED_CONFIG,
  onSelectTheme,
  onUpdateClock,
  onUpdateChargingLed,
}) => {
  const safeLed = normalizeChargingLedConfig(chargingLedConfig);
  const ledPreviewStyles = buildChargingLedStyles(safeLed);
  return (
    <section
      id="theme-display-settings"
      className="gp-surface rounded-xl border p-5 space-y-6"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 className="text-base font-bold flex items-center gap-2">
            <Palette className="w-4 h-4 gp-accent-text" />
            <span>Theme Settings</span>
          </h2>
          <p className="text-xs gp-muted mt-0.5 max-w-2xl">
            Switch the entire GIGAPOWERBMS interface instantly across dark and light palettes. Theme and clock preferences are stored in separate local keys so existing BMS settings and alarm thresholds are never modified.
          </p>
        </div>
        <span className="text-[11px] font-mono gp-muted">
          Saved locally · Zero rule changes
        </span>
      </div>

      {/* 4 Selectable Theme Cards */}
      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3.5">
        {BMS_THEMES.map((theme) => {
          const active = theme.id === themeId;
          return (
            <button
              key={theme.id}
              type="button"
              onClick={() => onSelectTheme(theme.id)}
              aria-pressed={active}
              className="relative overflow-hidden text-left rounded-2xl border p-4 gp-card-interactive cursor-pointer focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-offset-2"
              style={{
                backgroundColor: theme.swatches.surface,
                backgroundImage: `radial-gradient(circle at 88% 12%, ${theme.swatches.accent}2B, transparent 58%), radial-gradient(circle at 12% 92%, ${theme.swatches.accent2}22, transparent 55%)`,
                borderColor: active ? theme.swatches.accent : theme.swatches.border,
                color: theme.swatches.textPrimary,
                boxShadow: active
                  ? `0 0 0 1px ${theme.swatches.accent}, 0 12px 28px -14px ${theme.swatches.accent}88`
                  : undefined,
              }}
            >
              <div className="flex items-center justify-between gap-2">
                <span className="font-display text-sm font-bold whitespace-nowrap">{theme.name}</span>
                {active && (
                  <span
                    className="inline-flex items-center justify-center w-5 h-5 rounded-full text-white shrink-0 shadow-md"
                    style={{ backgroundColor: theme.swatches.accent }}
                  >
                    <Check className="w-3 h-3" />
                  </span>
                )}
              </div>
              <div
                className="text-[11px] mt-0.5"
                style={{ color: theme.swatches.textMuted }}
              >
                {theme.shortDesc}
              </div>

              {/* Miniature Ambient Command-Center Preview Strip */}
              <div className="mt-3 flex items-center gap-1.5">
                {[
                  theme.swatches.canvas,
                  theme.swatches.inset,
                  theme.swatches.border,
                  theme.swatches.accent,
                  theme.swatches.accent2,
                ].map((hex, idx) => (
                  <span
                    key={idx}
                    className="h-4 flex-1 rounded-md border border-black/15"
                    style={{
                      backgroundColor: hex,
                      boxShadow: idx >= 3 ? `0 0 10px -2px ${hex}` : undefined,
                    }}
                  />
                ))}
              </div>
              <div
                className="mt-2.5 text-[10px] font-mono uppercase tracking-wider flex items-center justify-between"
                style={{ color: theme.swatches.textMuted }}
              >
                <span>{theme.isDark ? 'Dark Mode' : 'Light Mode'}</span>
                {active && (
                  <span style={{ color: theme.swatches.accent }} className="font-bold">
                    ACTIVE
                  </span>
                )}
              </div>
            </button>
          );
        })}
      </div>

      {/* Divider */}
      <div className="border-t gp-border pt-5 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h3 className="text-sm font-bold flex items-center gap-2">
              <Clock className="w-4 h-4 gp-accent-text" />
              <span>Digital Clock Widget</span>
            </h3>
            <p className="text-xs gp-muted mt-0.5">
              Optional local device clock displayed cleanly on the main dashboard without affecting battery telemetry.
            </p>
          </div>
          <label className="inline-flex items-center gap-2 text-xs font-semibold cursor-pointer select-none">
            <input
              type="checkbox"
              checked={clockConfig.enabled}
              onChange={(e) => onUpdateClock({ ...clockConfig, enabled: e.target.checked })}
              className="h-4 w-4 accent-[var(--gp-accent)]"
            />
            <span>{clockConfig.enabled ? 'Clock Enabled' : 'Clock Hidden'}</span>
          </label>
        </div>

        <div className="grid grid-cols-1 sm:grid-cols-3 gap-3.5 text-xs">
          <div className="gp-inset rounded-lg border p-3 space-y-2">
            <div className="font-medium gp-muted">Time Format</div>
            <div className="flex items-center gap-1.5">
              {(['12h', '24h'] as const).map((fmt) => (
                <button
                  key={fmt}
                  type="button"
                  onClick={() => onUpdateClock({ ...clockConfig, format: fmt })}
                  className={`flex-1 py-1.5 rounded-md border font-mono font-semibold transition-colors cursor-pointer ${
                    clockConfig.format === fmt ? 'gp-accent-soft' : 'gp-border gp-muted'
                  }`}
                >
                  {fmt.toUpperCase()}
                </button>
              ))}
            </div>
          </div>

          <div className="gp-inset rounded-lg border p-3 space-y-2">
            <div className="font-medium gp-muted">Clock Style</div>
            <div className="flex items-center gap-1.5">
              {(['compact', 'large'] as const).map((style) => (
                <button
                  key={style}
                  type="button"
                  onClick={() => onUpdateClock({ ...clockConfig, style })}
                  className={`flex-1 py-1.5 rounded-md border font-semibold capitalize transition-colors cursor-pointer ${
                    clockConfig.style === style ? 'gp-accent-soft' : 'gp-border gp-muted'
                  }`}
                >
                  {style}
                </button>
              ))}
            </div>
          </div>

          <label className="gp-inset rounded-lg border p-3 flex items-center justify-between cursor-pointer select-none">
            <div>
              <div className="font-medium">Show Date</div>
              <div className="text-[11px] gp-muted">Weekday, month and day</div>
            </div>
            <input
              type="checkbox"
              checked={clockConfig.showDate}
              onChange={(e) => onUpdateClock({ ...clockConfig, showDate: e.target.checked })}
              className="h-4 w-4 accent-[var(--gp-accent)]"
            />
          </label>
        </div>
      </div>

      {/* Charging Indicator LED Settings */}
      <div className="border-t gp-border pt-5 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h3 className="text-sm font-bold flex items-center gap-2">
              <Sparkles className="w-4 h-4 text-emerald-400" />
              <span>Charging Indicator LED</span>
            </h3>
            <p className="text-xs gp-muted mt-0.5">
              Customize the blinking speed and glow intensity of the top-right charging indicator when charging is active.
            </p>
          </div>
          <div className="flex items-center gap-2">
            <div
              className="gp-inset rounded-lg border px-3 py-1.5 inline-flex items-center gap-2 text-[11px] font-mono"
              aria-label="Charging LED live preview"
            >
              <span className="relative flex h-3 w-3 items-center justify-center">
                <span
                  className="gp-charging-led-halo absolute inset-0 rounded-full"
                  style={ledPreviewStyles.haloStyle}
                />
                <span
                  className="gp-charging-led-core relative h-2.5 w-2.5 rounded-full ring-1 ring-emerald-200/80"
                  style={ledPreviewStyles.coreStyle}
                />
              </span>
              <span className="gp-muted font-semibold">CHARGING</span>
            </div>
            <button
              type="button"
              onClick={() => onUpdateChargingLed?.({ ...DEFAULT_CHARGING_LED_CONFIG })}
              className="gp-inset gp-border border rounded-lg px-2.5 py-1.5 text-xs font-medium gp-muted hover:text-[var(--gp-text-primary)] inline-flex items-center gap-1.5 cursor-pointer transition-colors"
              title="Reset LED preferences to defaults"
            >
              <RotateCcw className="w-3.5 h-3.5" />
              <span>Reset</span>
            </button>
          </div>
        </div>

        <div className="grid grid-cols-1 sm:grid-cols-2 gap-3.5 text-xs">
          <div className="gp-inset rounded-lg border p-3 space-y-2.5">
            <div className="flex items-center justify-between">
              <label htmlFor="charging-led-speed-slider" className="font-medium gp-muted">
                Blinking Speed
              </label>
              <span className="font-mono font-semibold">
                {(safeLed.blinkIntervalMs / 1000).toFixed(1)}s cycle
              </span>
            </div>
            <input
              id="charging-led-speed-slider"
              type="range"
              min={MIN_CHARGING_LED_INTERVAL_MS}
              max={MAX_CHARGING_LED_INTERVAL_MS}
              step={100}
              value={safeLed.blinkIntervalMs}
              onChange={(e) =>
                onUpdateChargingLed?.(
                  normalizeChargingLedConfig({
                    ...safeLed,
                    blinkIntervalMs: Number(e.target.value),
                  })
                )
              }
              className="w-full accent-emerald-500 cursor-pointer"
            />
            <div className="flex items-center gap-1.5">
              {[
                { label: 'Fast', value: 800 },
                { label: 'Normal', value: 1600 },
                { label: 'Slow', value: 2600 },
              ].map((preset) => (
                <button
                  key={preset.label}
                  type="button"
                  onClick={() =>
                    onUpdateChargingLed?.(
                      normalizeChargingLedConfig({
                        ...safeLed,
                        blinkIntervalMs: preset.value,
                      })
                    )
                  }
                  className={`flex-1 py-1.5 rounded-md border font-semibold transition-colors cursor-pointer ${
                    safeLed.blinkIntervalMs === preset.value
                      ? 'gp-accent-soft'
                      : 'gp-border gp-muted'
                  }`}
                >
                  {preset.label}
                </button>
              ))}
            </div>
          </div>

          <div className="gp-inset rounded-lg border p-3 space-y-2.5">
            <div className="flex items-center justify-between">
              <label htmlFor="charging-led-glow-slider" className="font-medium gp-muted">
                Glow Intensity
              </label>
              <span className="font-mono font-semibold">{safeLed.glowIntensity}%</span>
            </div>
            <input
              id="charging-led-glow-slider"
              type="range"
              min={0}
              max={100}
              step={5}
              value={safeLed.glowIntensity}
              onChange={(e) =>
                onUpdateChargingLed?.(
                  normalizeChargingLedConfig({
                    ...safeLed,
                    glowIntensity: Number(e.target.value),
                  })
                )
              }
              className="w-full accent-emerald-500 cursor-pointer"
            />
            <div className="flex items-center gap-1.5">
              {[
                { label: 'Subtle', value: 30 },
                { label: 'Balanced', value: 65 },
                { label: 'Vivid', value: 100 },
              ].map((preset) => (
                <button
                  key={preset.label}
                  type="button"
                  onClick={() =>
                    onUpdateChargingLed?.(
                      normalizeChargingLedConfig({
                        ...safeLed,
                        glowIntensity: preset.value,
                      })
                    )
                  }
                  className={`flex-1 py-1.5 rounded-md border font-semibold transition-colors cursor-pointer ${
                    safeLed.glowIntensity === preset.value
                      ? 'gp-accent-soft'
                      : 'gp-border gp-muted'
                  }`}
                >
                  {preset.label}
                </button>
              ))}
            </div>
          </div>
        </div>
      </div>

      <p className="text-[11px] gp-muted">
        Cross-device cloud theme sync between Android and Web is intentionally paused to keep existing Firebase security rules strictly unmodified. Both platforms persist your chosen theme, clock, and charging LED preferences locally.
      </p>
    </section>
  );
};
