import assert from 'node:assert/strict';
import {
  getDynamicSocColor,
  parseHexRgb,
  SOC_CRITICAL_RED_HEX,
  SOC_FULL_GREEN_HEX,
} from '../utils/socGaugeColor';

const c100 = getDynamicSocColor(100);
const c95 = getDynamicSocColor(95);
const c75 = getDynamicSocColor(75);
const c60 = getDynamicSocColor(60);
const c50 = getDynamicSocColor(50);
const c25 = getDynamicSocColor(25);
const c10 = getDynamicSocColor(10);
const c0 = getDynamicSocColor(0);

// Exact boundary checks
assert.equal(c100, SOC_FULL_GREEN_HEX, '100% must be #16C653');
assert.equal(c95, SOC_FULL_GREEN_HEX, '95% must be #16C653');
assert.equal(c10, SOC_CRITICAL_RED_HEX, '10% must be #EF3038');
assert.equal(c0, SOC_CRITICAL_RED_HEX, '0% must be #EF3038');

// Clamping & unavailable/stale checks
assert.equal(getDynamicSocColor(120), SOC_FULL_GREEN_HEX, '>100% clamps to #16C653');
assert.equal(getDynamicSocColor(-5), SOC_CRITICAL_RED_HEX, '<0% clamps to #EF3038');
assert.equal(getDynamicSocColor(null), null, 'null SOC must return null');
assert.equal(getDynamicSocColor(undefined), null, 'undefined SOC must return null');
assert.equal(getDynamicSocColor(Number.NaN), null, 'NaN SOC must return null');
assert.equal(getDynamicSocColor(Number.POSITIVE_INFINITY), null, 'Infinity SOC must return null');

// All intermediate values must be distinct, valid hex colours transitioning smoothly green -> yellow -> orange -> red
const intermediates = [c75, c60, c50, c25];
for (const c of intermediates) {
  assert.ok(c !== null && /^#[0-9A-F]{6}$/.test(c), `Expected valid hex colour, got ${c}`);
}
assert.equal(new Set([c95, c75, c60, c50, c25, c10]).size, 6, 'All sampled levels from 95% down to 10% must differ smoothly');

const rgb95 = parseHexRgb(c95!);
const rgb75 = parseHexRgb(c75!);
const rgb60 = parseHexRgb(c60!);
const rgb50 = parseHexRgb(c50!);
const rgb25 = parseHexRgb(c25!);
const rgb10 = parseHexRgb(c10!);

// Continuous progression: red rises from green -> yellow/orange; green drops from yellow -> orange -> red
assert.ok(rgb75.r > rgb95.r && rgb75.g > 150, `75% (${c75}) should be yellow-green`);
assert.ok(rgb60.r > 230 && rgb60.g > 180 && rgb60.b < 60, `60% (${c60}) should be warm yellow`);
assert.ok(rgb50.r > 230 && rgb50.g < rgb60.g && rgb50.g > rgb25.g, `50% (${c50}) should be yellow-orange`);
assert.ok(rgb25.r > 230 && rgb25.g < rgb50.g && rgb25.g > rgb10.g, `25% (${c25}) should be orange-red`);

// Micro-step continuity check (no sudden jump between 60.0% and 59.9%)
const a = parseHexRgb(getDynamicSocColor(60.0)!);
const b = parseHexRgb(getDynamicSocColor(59.9)!);
assert.ok(
  Math.abs(a.r - b.r) <= 2 && Math.abs(a.g - b.g) <= 2 && Math.abs(a.b - b.b) <= 2,
  'Colour must interpolate smoothly across 60% without a band jump'
);

console.log('PASS: Web dynamic SOC gauge colour tests passed');
console.log({
  '100%': c100,
  '95%': c95,
  '75%': c75,
  '60%': c60,
  '50%': c50,
  '25%': c25,
  '10%': c10,
  '0%': c0,
});
