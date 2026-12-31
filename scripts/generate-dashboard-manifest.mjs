import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

/**
 * Emits dist/dashboard-manifest.json during Web Dashboard CI builds so the native
 * Android dashboard client can check compatibility safely before adopting any
 * remote layout/theme metadata while keeping BLE, Firebase Auth, gateway service,
 * physical BMS commands, and critical alarms strictly native.
 */
const rootDir = process.cwd();
const distDir = path.resolve(rootDir, 'dist');
const indexHtmlPath = path.join(distDir, 'index.html');
const pkgPath = path.join(rootDir, 'package.json');
const versionPropsPath = path.join(rootDir, 'android-app', 'version.properties');

if (!fs.existsSync(indexHtmlPath)) {
  console.error('ERROR: dist/index.html missing. Run the web build first.');
  process.exit(1);
}

const indexHash = crypto
  .createHash('sha256')
  .update(fs.readFileSync(indexHtmlPath))
  .digest('hex');

const pkg = JSON.parse(fs.readFileSync(pkgPath, 'utf8'));

let minAndroidVersionCode = 1;
let androidVersionName = '1.0.0';
if (fs.existsSync(versionPropsPath)) {
  const propsText = fs.readFileSync(versionPropsPath, 'utf8');
  const codeMatch = propsText.match(/^VERSION_CODE=(\d+)/m);
  const nameMatch = propsText.match(/^VERSION_NAME=([^\s]+)/m);
  if (codeMatch) minAndroidVersionCode = Number(codeMatch[1]);
  if (nameMatch) androidVersionName = nameMatch[1];
}

const manifest = {
  schemaVersion: 1,
  appName: 'GIGAPOWERBMS',
  webVersion: pkg.version || '1.0.0',
  minAndroidVersionCode: 1,
  latestKnownAndroidVersionCode: minAndroidVersionCode,
  latestKnownAndroidVersionName: androidVersionName,
  commitSha: process.env.GITHUB_SHA || 'local',
  builtAtIso: new Date().toISOString(),
  indexHtmlSha256: indexHash,
  nativeRequiredCapabilities: [
    'ble_jk02',
    'firebase_auth',
    'foreground_monitor',
    'audible_soc_alarm',
    'verified_readback_commands',
  ],
  supportedRemoteConfigKeys: ['themePresets', 'dashboardCardOrder', 'releaseNotice'],
};

const outPath = path.join(distDir, 'dashboard-manifest.json');
fs.writeFileSync(outPath, `${JSON.stringify(manifest, null, 2)}\n`, 'utf8');
console.log(`Generated ${path.relative(rootDir, outPath)} (sha256=${indexHash.slice(0, 12)}...)`);
