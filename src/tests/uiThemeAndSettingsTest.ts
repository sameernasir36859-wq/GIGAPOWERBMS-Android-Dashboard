import assert from 'node:assert/strict';
import {
  BMS_THEMES,
  DEFAULT_THEME_ID,
  filterHistoryByRange,
  formatClockParts,
  getThemeDefinition,
  isValidThemeId,
  normalizeClockConfig,
  normalizeGraphPrefs,
  STORAGE_KEY_CLOCK_PREFS,
  STORAGE_KEY_GRAPH_PREFS,
  STORAGE_KEY_UI_THEME,
} from '../theme/bmsThemes';

let passed = 0;

function test(name: string, fn: () => void) {
  fn();
  passed += 1;
  console.log(`PASS: ${name}`);
}

test('Exactly 4 themes exist with expected names and dark/light polarity', () => {
  assert.equal(BMS_THEMES.length, 4);
  assert.deepEqual(
    BMS_THEMES.map((t) => ({ id: t.id, name: t.name, isDark: t.isDark })),
    [
      { id: 'midnight_blue', name: 'Midnight Blue', isDark: true },
      { id: 'emerald_pro', name: 'Emerald Pro', isDark: true },
      { id: 'cyber_purple', name: 'Cyber Purple', isDark: true },
      { id: 'arctic_light', name: 'Arctic Light', isDark: false },
    ]
  );
  assert.equal(DEFAULT_THEME_ID, 'midnight_blue');
});

test('Dedicated storage keys are isolated from legacy sw_bms_prefs', () => {
  const keys = [STORAGE_KEY_UI_THEME, STORAGE_KEY_CLOCK_PREFS, STORAGE_KEY_GRAPH_PREFS];
  assert.equal(new Set(keys).size, 3);
  for (const key of keys) {
    assert.notEqual(key, 'sw_bms_prefs');
    assert.notEqual(key, 'sw_bms_widgets');
    assert.ok(!key.includes('alarm'), `UI key ${key} must not collide with alarm storage`);
  }
});

test('Theme ID validation and fallback work safely', () => {
  assert.equal(isValidThemeId('midnight_blue'), true);
  assert.equal(isValidThemeId('emerald_pro'), true);
  assert.equal(isValidThemeId('cyber_purple'), true);
  assert.equal(isValidThemeId('arctic_light'), true);
  assert.equal(isValidThemeId('neon_pink'), false);
  assert.equal(isValidThemeId(null), false);
  assert.equal(getThemeDefinition('arctic_light').swatches.surface, '#FFFFFF');
});

test('Clock config normalization and 12h/24h formatting', () => {
  const def = normalizeClockConfig(undefined);
  assert.deepEqual(def, {
    enabled: true,
    format: '12h',
    showDate: true,
    style: 'compact',
  });

  const safe = normalizeClockConfig({
    enabled: false,
    format: '24h',
    showDate: false,
    style: 'large',
  });
  assert.equal(safe.enabled, false);
  assert.equal(safe.format, '24h');
  assert.equal(safe.showDate, false);
  assert.equal(safe.style, 'large');

  const morning = new Date(2026, 5, 15, 0, 5, 9);
  const p12 = formatClockParts(morning, '12h');
  assert.equal(p12.timeText, '12:05:09');
  assert.equal(p12.period, 'AM');

  const p24 = formatClockParts(morning, '24h');
  assert.equal(p24.timeText, '00:05:09');
  assert.equal(p24.period, '');

  const afternoon = new Date(2026, 5, 15, 15, 42, 7);
  const p12Pm = formatClockParts(afternoon, '12h');
  assert.equal(p12Pm.timeText, '03:42:07');
  assert.equal(p12Pm.period, 'PM');
});

test('Graph preference normalization deduplicates and clamps hidden cell indices', () => {
  const norm = normalizeGraphPrefs({
    range: '6h',
    metric: 'cells',
    hiddenCells: [3, 1, 3, -2, 0, 99, 8, 2.5],
  });
  assert.equal(norm.range, '6h');
  assert.equal(norm.metric, 'cells');
  assert.deepEqual(norm.hiddenCells, [1, 3, 8]);

  const fallback = normalizeGraphPrefs({
    range: '99d' as never,
    metric: 'invalid' as never,
    hiddenCells: 'oops' as never,
  });
  assert.deepEqual(fallback, { range: '1h', metric: 'soc', hiddenCells: [] });
});

test('Genuine-only graph range filter never invents data and excludes out-of-window timestamps', () => {
  const now = 1_760_000_000_000;
  assert.deepEqual(filterHistoryByRange([], '1h', now), []);

  const samples = [
    { timestampMs: now - 8 * 24 * 3600_000, soc: 50 }, // older than 7d
    { timestampMs: now - 3 * 24 * 3600_000, soc: 65 }, // within 7d only
    { timestampMs: now - 12 * 3600_000, soc: 70 },     // within 24h & 7d
    { timestampMs: now - 2 * 3600_000, soc: 75 },      // within 6h, 24h, 7d
    { timestampMs: now - 15 * 60_000, soc: 80 },       // within all ranges
    { timestampMs: now + 5 * 60_000, soc: 99 },        // future invalid (> +30s skew)
    { timestampMs: Number.NaN, soc: 10 },              // invalid NaN
  ];

  assert.equal(filterHistoryByRange(samples, '1h', now).length, 1);
  assert.equal(filterHistoryByRange(samples, '6h', now).length, 2);
  assert.equal(filterHistoryByRange(samples, '24h', now).length, 3);
  assert.equal(filterHistoryByRange(samples, '7d', now).length, 4);
});

console.log(`\nALL ${passed} UI THEME / CLOCK / GRAPH TESTS PASSED`);
