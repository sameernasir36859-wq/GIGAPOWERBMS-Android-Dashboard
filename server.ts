import express from 'express';
import fs from 'fs';
import path from 'path';
import { fileURLToPath } from 'url';
import zlib from 'zlib';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const ROOT_DIR = path.resolve(__dirname);

// Precompute CRC32 table for valid ZIP archive export
const CRC_TABLE = new Uint32Array(256);
for (let n = 0; n < 256; n++) {
  let c = n;
  for (let k = 0; k < 8; k++) {
    c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
  }
  CRC_TABLE[n] = c >>> 0;
}

function crc32(buf: Buffer): number {
  let crc = 0xffffffff;
  for (let i = 0; i < buf.length; i++) {
    crc = CRC_TABLE[(crc ^ buf[i]) & 0xff] ^ (crc >>> 8);
  }
  return (crc ^ 0xffffffff) >>> 0;
}

function buildZipArchive(
  entries: Array<{ name: string; data: Buffer; executable?: boolean }>
): Buffer {
  const localParts: Buffer[] = [];
  const centralParts: Buffer[] = [];
  let offset = 0;

  for (const entry of entries) {
    const nameBuf = Buffer.from(entry.name, 'utf8');
    const crc = crc32(entry.data);
    const compressed = zlib.deflateRawSync(entry.data);

    const localHeader = Buffer.alloc(30 + nameBuf.length);
    localHeader.writeUInt32LE(0x04034b50, 0); // local file header sig
    localHeader.writeUInt16LE(20, 4); // version needed
    localHeader.writeUInt16LE(0x0800, 6); // UTF-8 flag
    localHeader.writeUInt16LE(8, 8); // deflate
    localHeader.writeUInt16LE(0, 10); // mod time
    localHeader.writeUInt16LE(0x5421, 12); // mod date
    localHeader.writeUInt32LE(crc, 14);
    localHeader.writeUInt32LE(compressed.length, 18);
    localHeader.writeUInt32LE(entry.data.length, 22);
    localHeader.writeUInt16LE(nameBuf.length, 26);
    localHeader.writeUInt16LE(0, 28);
    nameBuf.copy(localHeader, 30);

    localParts.push(localHeader, compressed);

    const centralHeader = Buffer.alloc(46 + nameBuf.length);
    centralHeader.writeUInt32LE(0x02014b50, 0); // central dir sig
    centralHeader.writeUInt16LE((3 << 8) | 20, 4); // Unix + PKZIP 2.0
    centralHeader.writeUInt16LE(20, 6);
    centralHeader.writeUInt16LE(0x0800, 8);
    centralHeader.writeUInt16LE(8, 10);
    centralHeader.writeUInt16LE(0, 12);
    centralHeader.writeUInt16LE(0x5421, 14);
    centralHeader.writeUInt32LE(crc, 16);
    centralHeader.writeUInt32LE(compressed.length, 20);
    centralHeader.writeUInt32LE(entry.data.length, 24);
    centralHeader.writeUInt16LE(nameBuf.length, 28);
    centralHeader.writeUInt16LE(0, 30);
    centralHeader.writeUInt16LE(0, 32);
    centralHeader.writeUInt16LE(0, 34);
    centralHeader.writeUInt16LE(0, 36);
    const mode = entry.executable ? 0o100755 : 0o100644;
    centralHeader.writeUInt32LE((mode << 16) >>> 0, 38);
    centralHeader.writeUInt32LE(offset, 42);
    nameBuf.copy(centralHeader, 46);

    centralParts.push(centralHeader);
    offset += localHeader.length + compressed.length;
  }

  const centralDir = Buffer.concat(centralParts);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(0, 4);
  eocd.writeUInt16LE(0, 6);
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(centralDir.length, 12);
  eocd.writeUInt32LE(offset, 16);
  eocd.writeUInt16LE(0, 20);

  return Buffer.concat([...localParts, centralDir, eocd]);
}

function isExcludedFile(name: string): boolean {
  const lower = name.toLowerCase();
  if (
    lower === 'node_modules' ||
    lower === 'dist' ||
    lower === '.git' ||
    lower === 'build' ||
    lower === '.gradle' ||
    lower === '.idea' ||
    lower === '.kotlin' ||
    lower === '.cxx' ||
    lower === 'captures' ||
    lower === 'backups' ||
    lower === '__pycache__' ||
    lower === 'local.properties' ||
    lower === '.ds_store' ||
    lower === 'thumbs.db'
  ) {
    return true;
  }
  if (lower.endsWith('.zip') || lower.endsWith('.apk') || lower.endsWith('.aab') || lower.endsWith('.iml') || lower.endsWith('.hprof')) {
    return true;
  }
  if (lower === '.env' || (lower.startsWith('.env.') && lower !== '.env.example')) return true;
  if (lower.includes('service-account') || lower.includes('adminsdk') || lower === 'google-services.json') {
    return true;
  }
  return false;
}

function collectFiles(dirRel: string, results: string[]): void {
  const resolved = path.resolve(ROOT_DIR, dirRel);
  if (resolved !== ROOT_DIR && !resolved.startsWith(ROOT_DIR + path.sep)) return;
  if (!fs.existsSync(resolved)) return;

  const stat = fs.statSync(resolved);
  if (stat.isFile()) {
    if (!isExcludedFile(path.basename(resolved))) {
      results.push(dirRel.replace(/\\/g, '/'));
    }
    return;
  }

  for (const entry of fs.readdirSync(resolved)) {
    if (isExcludedFile(entry)) continue;
    collectFiles(path.join(dirRel, entry), results);
  }
}

async function startServer() {
  const app = express();
  app.use(express.json({ limit: '1mb' }));

  app.get('/api/health', (_req, res) => {
    res.json({ status: 'ok', app: 'GIGAPOWERBMS' });
  });

  // Read public web project identifiers from firebase-applet-config.json once
  let firebaseProjectId = 'gen-lang-client-0588372091';
  let firebaseWebApiKey = '';
  try {
    const cfgPath = path.resolve(ROOT_DIR, 'firebase-applet-config.json');
    if (fs.existsSync(cfgPath)) {
      const cfg = JSON.parse(fs.readFileSync(cfgPath, 'utf8')) as {
        projectId?: string;
        apiKey?: string;
      };
      if (typeof cfg.projectId === 'string' && cfg.projectId.trim()) {
        firebaseProjectId = cfg.projectId.trim();
      }
      if (typeof cfg.apiKey === 'string' && cfg.apiKey.trim()) {
        firebaseWebApiKey = cfg.apiKey.trim();
      }
    }
  } catch {
    // Keep defaults safely without crashing server startup
  }

  async function verifyFirebaseBearerToken(authHeader: string | undefined): Promise<{
    ok: boolean;
    email?: string;
    emailVerified?: boolean;
    localId?: string;
    error?: string;
  }> {
    if (!authHeader || !authHeader.startsWith('Bearer ')) {
      return { ok: false, error: 'Missing Authorization Bearer token.' };
    }
    const idToken = authHeader.slice('Bearer '.length).trim();
    if (!idToken || idToken.length < 20 || idToken.length > 4096) {
      return { ok: false, error: 'Malformed Bearer token.' };
    }
    if (!firebaseWebApiKey) {
      return { ok: false, error: 'Firebase project configuration unavailable on server.' };
    }
    try {
      const verifyUrl = `https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=${encodeURIComponent(firebaseWebApiKey)}`;
      const response = await fetch(verifyUrl, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ idToken }),
      });
      if (!response.ok) {
        return { ok: false, error: 'Invalid or expired Firebase ID token.' };
      }
      const data = (await response.json()) as {
        users?: Array<{ localId?: string; email?: string; emailVerified?: boolean }>;
      };
      const user = data.users?.[0];
      if (!user || !user.localId) {
        return { ok: false, error: 'Token did not resolve to a Firebase user.' };
      }
      if (!user.emailVerified) {
        return { ok: false, error: 'Verified email required to query monitoring status.' };
      }
      return {
        ok: true,
        localId: user.localId,
        email: user.email,
        emailVerified: user.emailVerified,
      };
    } catch {
      return { ok: false, error: 'Token verification service temporarily unreachable.' };
    }
  }

  const ALLOWLISTED_MONITORING_METRICS = {
    firestoreReads: 'firestore.googleapis.com/document/read_count',
    firestoreWrites: 'firestore.googleapis.com/document/write_count',
    firestoreDeletes: 'firestore.googleapis.com/document/delete_count',
    rtdbDownloadsBytes: 'firebasedatabase.googleapis.com/network/sent_bytes_count',
    rtdbStorageBytes: 'firebasedatabase.googleapis.com/storage/total_bytes',
    rtdbConnections: 'firebasedatabase.googleapis.com/network/active_connections',
    rtdbLoadPercent: 'firebasedatabase.googleapis.com/io/utilization',
  } as const;

  async function fetchCloudMonitoringSum(
    accessToken: string,
    metricType: string,
    startIso: string,
    endIso: string,
    mode: 'sum' | 'latest'
  ): Promise<number | null> {
    try {
      const url = new URL(
        `https://monitoring.googleapis.com/v3/projects/${encodeURIComponent(firebaseProjectId)}/timeSeries`
      );
      url.searchParams.set('filter', `metric.type = "${metricType}"`);
      url.searchParams.set('interval.startTime', startIso);
      url.searchParams.set('interval.endTime', endIso);
      url.searchParams.set('view', 'FULL');

      const resp = await fetch(url.toString(), {
        headers: { Authorization: `Bearer ${accessToken}` },
      });
      if (!resp.ok) return null;

      const body = (await resp.json()) as {
        timeSeries?: Array<{
          points?: Array<{
            value?: { int64Value?: string; doubleValue?: number };
          }>;
        }>;
      };
      const series = body.timeSeries ?? [];
      if (series.length === 0) return null;

      let total = 0;
      let sawValue = false;
      for (const s of series) {
        const pts = s.points ?? [];
        if (pts.length === 0) continue;
        if (mode === 'latest') {
          const val = pts[0].value;
          const num =
            val?.doubleValue !== undefined
              ? val.doubleValue
              : val?.int64Value !== undefined
              ? Number(val.int64Value)
              : NaN;
          if (Number.isFinite(num)) {
            total += num;
            sawValue = true;
          }
        } else {
          for (const pt of pts) {
            const val = pt.value;
            const num =
              val?.doubleValue !== undefined
                ? val.doubleValue
                : val?.int64Value !== undefined
                ? Number(val.int64Value)
                : NaN;
            if (Number.isFinite(num)) {
              total += num;
              sawValue = true;
            }
          }
        }
      }
      return sawValue ? total : null;
    } catch {
      return null;
    }
  }

  // Authenticated backend proxy for official Google Cloud Monitoring metrics.
  // Never leaks server credentials or service-account tokens to browser/APK clients.
  app.get('/api/firebase-usage/official', async (req, res) => {
    res.setHeader('Cache-Control', 'no-store');
    const authResult = await verifyFirebaseBearerToken(req.headers.authorization);
    if (!authResult.ok) {
      res.status(401).json({
        officialStatus: 'unauthorized',
        reason: authResult.error ?? 'Authentication required.',
      });
      return;
    }

    const monitoringToken = (process.env.GCP_MONITORING_ACCESS_TOKEN || '').trim();
    const checkedAtIso = new Date().toISOString();
    const emptyMetrics = {
      firestoreReads: null,
      firestoreWrites: null,
      firestoreDeletes: null,
      rtdbDownloadsBytes: null,
      rtdbStorageBytes: null,
      rtdbConnections: null,
      rtdbLoadPercent: null,
      hostingBandwidthBytes: null,
      hostingStorageBytes: null,
    };

    if (!monitoringToken) {
      res.json({
        officialStatus: 'unavailable',
        projectId: firebaseProjectId,
        checkedAtIso,
        windowHours: 24,
        reason:
          'Cloud Monitoring API token (GCP_MONITORING_ACCESS_TOKEN) is not configured on the server. Enable Cloud Monitoring API, grant roles/monitoring.viewer on a dedicated backend identity, and supply the token server-side to view official Google Cloud metrics.',
        metrics: emptyMetrics,
        prerequisites: [
          'Enable Google Cloud Monitoring API (monitoring.googleapis.com) on the project',
          'Grant roles/monitoring.viewer to a server-only identity (never in APK or browser bundle)',
          'Configure GCP_MONITORING_ACCESS_TOKEN in server environment variables',
          'Firebase Hosting bandwidth requires Cloud Logging / Hosting usage API access',
        ],
      });
      return;
    }

    const endMs = Date.now();
    const startMs = endMs - 24 * 60 * 60 * 1000;
    const startIso = new Date(startMs).toISOString();
    const endIso = new Date(endMs).toISOString();

    const [
      firestoreReads,
      firestoreWrites,
      firestoreDeletes,
      rtdbDownloadsBytes,
      rtdbStorageBytes,
      rtdbConnections,
      rtdbLoadPercent,
    ] = await Promise.all([
      fetchCloudMonitoringSum(monitoringToken, ALLOWLISTED_MONITORING_METRICS.firestoreReads, startIso, endIso, 'sum'),
      fetchCloudMonitoringSum(monitoringToken, ALLOWLISTED_MONITORING_METRICS.firestoreWrites, startIso, endIso, 'sum'),
      fetchCloudMonitoringSum(monitoringToken, ALLOWLISTED_MONITORING_METRICS.firestoreDeletes, startIso, endIso, 'sum'),
      fetchCloudMonitoringSum(monitoringToken, ALLOWLISTED_MONITORING_METRICS.rtdbDownloadsBytes, startIso, endIso, 'sum'),
      fetchCloudMonitoringSum(monitoringToken, ALLOWLISTED_MONITORING_METRICS.rtdbStorageBytes, startIso, endIso, 'latest'),
      fetchCloudMonitoringSum(monitoringToken, ALLOWLISTED_MONITORING_METRICS.rtdbConnections, startIso, endIso, 'latest'),
      fetchCloudMonitoringSum(monitoringToken, ALLOWLISTED_MONITORING_METRICS.rtdbLoadPercent, startIso, endIso, 'latest'),
    ]);

    const anyAvailable = [
      firestoreReads,
      firestoreWrites,
      firestoreDeletes,
      rtdbDownloadsBytes,
      rtdbStorageBytes,
      rtdbConnections,
      rtdbLoadPercent,
    ].some((v) => v !== null);

    res.json({
      officialStatus: anyAvailable ? 'available' : 'unavailable',
      projectId: firebaseProjectId,
      checkedAtIso,
      windowHours: 24,
      reason: anyAvailable
        ? 'Official 24-hour metrics retrieved via Google Cloud Monitoring API.'
        : 'Cloud Monitoring returned no time-series points or rejected the server token. Verify IAM permissions (roles/monitoring.viewer) and that billing/APIs are enabled.',
      metrics: {
        firestoreReads,
        firestoreWrites,
        firestoreDeletes,
        rtdbDownloadsBytes,
        rtdbStorageBytes,
        rtdbConnections,
        rtdbLoadPercent,
        hostingBandwidthBytes: null,
        hostingStorageBytes: null,
      },
    });
  });

  app.get('/api/source-files', (_req, res) => {
    const paths: string[] = [];
    collectFiles('android-app', paths);
    collectFiles('firebase-templates', paths);
    collectFiles('docs', paths);
    collectFiles('firestore.rules', paths);
    collectFiles('database.rules.json', paths);
    collectFiles('firebase.json', paths);
    collectFiles('firebase-blueprint.json', paths);
    collectFiles('firebase-applet-config.json', paths);
    collectFiles('security_spec.md', paths);

    const files = paths
      .filter((relPath) => !relPath.endsWith('.jar'))
      .map((relPath) => {
        const abs = path.resolve(ROOT_DIR, relPath);
        return {
          path: relPath,
          content: fs.readFileSync(abs, 'utf8'),
        };
      });
    res.json({ files });
  });

  app.get('/api/export-zip', (_req, res) => {
    const targets = [
      'android-app',
      'firebase-templates',
      'docs',
      'public',
      'src',
      'firestore.rules',
      'database.rules.json',
      'firebase.json',
      '.firebaserc',
      'firebase-blueprint.json',
      'firebase-applet-config.json',
      'security_spec.md',
      'WINDOWS_SETUP.md',
      'launch-solarwatchpro.bat',
      'create-windows-shortcut.ps1',
      'eslint.config.mjs',
      'metadata.json',
      'index.html',
      'package.json',
      'tsconfig.json',
      'vite.config.ts',
      'server.ts',
      '.gitignore',
      '.env.example',
    ];
    const relFiles: string[] = [];
    for (const t of targets) {
      collectFiles(t, relFiles);
    }

    const entries = relFiles.map((rel) => ({
      name: `GIGAPOWERBMS/${rel}`,
      data: fs.readFileSync(path.resolve(ROOT_DIR, rel)),
      executable: rel.endsWith('/gradlew') || rel === 'gradlew',
    }));

    const zipBuffer = buildZipArchive(entries);
    res.setHeader('Content-Type', 'application/zip');
    res.setHeader('Content-Disposition', 'attachment; filename="GIGAPOWERBMS-Source.zip"');
    res.send(zipBuffer);
  });

  app.get('/api/export-web-zip', (_req, res) => {
    const webTargets = [
      'src',
      'public',
      'firebase-templates',
      'docs',
      'firestore.rules',
      'database.rules.json',
      'firebase.json',
      'firebase-blueprint.json',
      'firebase-applet-config.json',
      'security_spec.md',
      'eslint.config.mjs',
      'metadata.json',
      'index.html',
      'package.json',
      'tsconfig.json',
      'vite.config.ts',
      'server.ts',
      'launch-solarwatchpro.bat',
      'create-windows-shortcut.ps1',
      'WINDOWS_SETUP.md',
      '.env.example',
    ];
    const relFiles: string[] = [];
    for (const t of webTargets) {
      collectFiles(t, relFiles);
    }

    const entries = relFiles.map((rel) => ({
      name: `GIGAPOWERBMS-Web/${rel}`,
      data: fs.readFileSync(path.resolve(ROOT_DIR, rel)),
    }));

    const zipBuffer = buildZipArchive(entries);
    res.setHeader('Content-Type', 'application/zip');
    res.setHeader(
      'Content-Disposition',
      'attachment; filename="GIGAPOWERBMS-Web-Source.zip"'
    );
    res.send(zipBuffer);
  });

  app.get('/api/export-android-zip', (_req, res) => {
    const prebuiltPath = path.resolve(ROOT_DIR, 'GIGAPOWERBMS-Android-Source.zip');
    if (fs.existsSync(prebuiltPath)) {
      res.setHeader('Content-Type', 'application/zip');
      res.setHeader(
        'Content-Disposition',
        'attachment; filename="GIGAPOWERBMS-Android-Source.zip"'
      );
      res.sendFile(prebuiltPath);
      return;
    }

    const relFiles: string[] = [];
    collectFiles('android-app', relFiles);
    const entries = relFiles.map((rel) => {
      const inner = rel.replace(/^android-app\//, '');
      return {
        name: `GIGAPOWERBMS-Android/${inner}`,
        data: fs.readFileSync(path.resolve(ROOT_DIR, rel)),
        executable: inner === 'gradlew' || inner.endsWith('/gradlew'),
      };
    });

    const zipBuffer = buildZipArchive(entries);
    res.setHeader('Content-Type', 'application/zip');
    res.setHeader(
      'Content-Disposition',
      'attachment; filename="GIGAPOWERBMS-Android-Source.zip"'
    );
    res.send(zipBuffer);
  });

  const distDir = path.resolve(ROOT_DIR, 'dist');
  const isProd = process.env.NODE_ENV === 'production' && fs.existsSync(distDir);

  if (isProd) {
    app.use(express.static(distDir));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distDir, 'index.html'));
    });
  } else {
    const { createServer: createViteServer } = await import('vite');
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  }

  const port = Number(process.env.PORT || 3000);
  app.listen(port, '0.0.0.0', () => {
    console.log(`GIGAPOWERBMS server running on http://0.0.0.0:${port}`);
  });
}

startServer().catch((err) => {
  console.error('Failed to start GIGAPOWERBMS server:', err);
  process.exit(1);
});
