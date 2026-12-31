import {
  get as rtdbGet,
  ref as rtdbRef,
  remove as rtdbRemove,
  set as rtdbSet,
} from 'firebase/database';
import {
  deleteDoc,
  doc,
  getDocFromServer,
  setDoc,
} from 'firebase/firestore';
import {
  auth,
  db,
  FIREBASE_DATABASE_ID,
  FIREBASE_DATABASE_URL,
  FIREBASE_PROJECT_ID,
  isPermissionDeniedError,
  rtdb,
} from './firebaseClient';
import {
  isFirestoreInQuotaCooldown,
  recordFirestoreError,
  recordFirestoreRead,
  recordFirestoreReadAvoided,
  recordFirestoreSuccess,
} from './firestoreQuotaGuard';

export type FirebaseProbeStatus =
  | 'ok'
  | 'empty'
  | 'permission_denied'
  | 'error'
  | 'unconfigured'
  | 'skipped';

export type FirebaseProbeKind = 'read' | 'write_read_delete';

export interface FirebaseProbeTarget {
  id: string;
  label: string;
  kind: FirebaseProbeKind;
  store: 'RTDB' | 'Firestore';
  path: string;
}

export interface FirebasePathProbeEntry extends FirebaseProbeTarget {
  status: FirebaseProbeStatus;
  authUid: string | null;
  emailVerified: boolean | null;
  timestampIso: string;
  durationMs: number;
  dataPreview: string | null;
  rawData: unknown;
  error: string | null;
  cleanupStatus?: 'deleted' | 'not_written' | 'cleanup_failed';
}

export interface RtdbTokenClaimsSummary {
  aud: string | null;
  iss: string | null;
  signInProvider: string | null;
  emailVerifiedClaim: boolean | null;
}

export type RtdbDenialCause =
  | 'ok'
  | 'owner_node_missing'
  | 'owner_uid_mismatch'
  | 'sdk_token_stale'
  | 'token_claim_unverified'
  | 'token_project_mismatch'
  | 'rest_unauthorized_401'
  | 'deployed_rules_or_protected_owner_403'
  | 'network_error';

export interface RtdbPermissionDiagnosis {
  cause: RtdbDenialCause;
  restHttpStatus: number | null;
  restBodyPreview: string | null;
  summary: string;
  nextAction: string;
}

export interface FirebasePathProbeReport {
  deviceId: string;
  projectId: string;
  databaseUrl: string;
  firestoreDatabaseId: string;
  authUid: string | null;
  authEmail: string | null;
  emailVerified: boolean | null;
  tokenEmailVerified: boolean | null;
  tokenClaims?: RtdbTokenClaimsSummary;
  rtdbDiagnosis?: RtdbPermissionDiagnosis | null;
  executedAtIso: string;
  entries: FirebasePathProbeEntry[];
}

export function diagnoseRtdbPermissionDenial(params: {
  projectId: string;
  authUid: string | null;
  tokenEmailVerified: boolean | null;
  tokenAud: string | null;
  sdkOwnerStatus: FirebaseProbeStatus;
  restHttpStatus: number | null;
  restBody: unknown;
}): RtdbPermissionDiagnosis {
  if (params.sdkOwnerStatus === 'ok') {
    return {
      cause: 'ok',
      restHttpStatus: params.restHttpStatus,
      restBodyPreview: null,
      summary: 'RTDB SDK read succeeded on ownerUid.',
      nextAction: 'No RTDB rule repair needed.',
    };
  }
  if (params.tokenEmailVerified === false) {
    return {
      cause: 'token_claim_unverified',
      restHttpStatus: params.restHttpStatus,
      restBodyPreview: null,
      summary: 'ID token claim email_verified is false; RTDB rules require auth.token.email_verified == true.',
      nextAction: 'Verify the Google account email and refresh the Firebase ID token.',
    };
  }
  if (params.tokenAud && params.projectId && params.tokenAud !== params.projectId) {
    return {
      cause: 'token_project_mismatch',
      restHttpStatus: params.restHttpStatus,
      restBodyPreview: null,
      summary: `ID token audience (${params.tokenAud}) does not match configured project (${params.projectId}).`,
      nextAction: 'Ensure firebase-applet-config.json matches the Firebase Auth project.',
    };
  }
  if (params.restHttpStatus === 200) {
    if (params.restBody === null || params.restBody === undefined) {
      return {
        cause: 'owner_node_missing',
        restHttpStatus: 200,
        restBodyPreview: 'null',
        summary: 'RTDB rules allow empty ownerUid read, and devices/{deviceId}/ownerUid does not exist yet in RTDB.',
        nextAction: 'Initialize ownerUid once from the verified owner account or Android gateway (never overwrite existing owners).',
      };
    }
    const restUid = typeof params.restBody === 'string' ? params.restBody.trim() : String(params.restBody);
    if (params.authUid && restUid === params.authUid) {
      return {
        cause: 'sdk_token_stale',
        restHttpStatus: 200,
        restBodyPreview: formatPreview(restUid),
        summary: 'REST read returned matching ownerUid while the RTDB WebSocket SDK returned PERMISSION_DENIED (stale/unattached SDK auth token).',
        nextAction: 'Refresh the ID token and reconnect the RTDB SDK socket.',
      };
    }
    return {
      cause: 'owner_uid_mismatch',
      restHttpStatus: 200,
      restBodyPreview: formatPreview(restUid),
      summary: `RTDB ownerUid (${restUid}) belongs to a different account than signed-in UID (${params.authUid ?? '--'}).`,
      nextAction: 'Do NOT overwrite ownerUid. Verify which Google account registered the gateway.',
    };
  }
  if (params.restHttpStatus === 401) {
    return {
      cause: 'rest_unauthorized_401',
      restHttpStatus: 401,
      restBodyPreview: formatPreview(params.restBody),
      summary: 'RTDB REST rejected the ID token with HTTP 401 Unauthorized.',
      nextAction: 'Check project ID, database URL, and sign out/in to mint a fresh ID token.',
    };
  }
  if (params.restHttpStatus === 403) {
    return {
      cause: 'deployed_rules_or_protected_owner_403',
      restHttpStatus: 403,
      restBodyPreview: formatPreview(params.restBody),
      summary:
        'Both RTDB SDK and REST (with verified token) returned 403/PERMISSION_DENIED on ownerUid. Deployed rules are either still locked/outdated (not matching database.rules.json), ownerUid is missing under older data.exists() rules, or ownerUid holds a different UID.',
      nextAction:
        'Deploy database.rules.json via `firebase deploy --only database --project gen-lang-client-0588372091` and re-run probes. If it returns null after deploy, initialize ownerUid; if it stays 403, inspect the live ownerUid value in Firebase Console.',
    };
  }
  return {
    cause: 'network_error',
    restHttpStatus: params.restHttpStatus,
    restBodyPreview: params.restBody ? formatPreview(params.restBody) : null,
    summary: 'RTDB REST cross-check could not complete.',
    nextAction: 'Check browser connectivity and re-run path probes.',
  };
}

function sanitizeProbeDeviceId(raw: string): string {
  const cleaned = raw.trim().replace(/[^a-zA-Z0-9_-]/g, '_').slice(0, 128);
  return cleaned || 'A4_C1_38_06_B8_4A';
}

/**
 * Protected production subpaths that the diagnostic write-read-delete probe
 * is strictly forbidden from touching.
 */
export const FORBIDDEN_WRITE_PROBE_SUBPATHS = [
  'ownerUid',
  'meta',
  'status',
  'telemetry',
  'configuration',
  'commands',
  'commandResults',
  'alarms',
  'auditLogs',
  'connection',
] as const;

export function buildActiveProbePlan(rawDeviceId: string): FirebaseProbeTarget[] {
  const deviceId = sanitizeProbeDeviceId(rawDeviceId);
  return [
    {
      id: 'rtdb_device_root',
      label: 'RTDB Device Root',
      kind: 'read',
      store: 'RTDB',
      path: `devices/${deviceId}`,
    },
    {
      id: 'rtdb_owner_uid',
      label: 'RTDB ownerUid',
      kind: 'read',
      store: 'RTDB',
      path: `devices/${deviceId}/ownerUid`,
    },
    {
      id: 'rtdb_status_root',
      label: 'RTDB Status Node',
      kind: 'read',
      store: 'RTDB',
      path: `devices/${deviceId}/status`,
    },
    {
      id: 'rtdb_status_gateway',
      label: 'RTDB Gateway Heartbeat',
      kind: 'read',
      store: 'RTDB',
      path: `devices/${deviceId}/status/gateway`,
    },
    {
      id: 'rtdb_telemetry_root',
      label: 'RTDB Telemetry Node',
      kind: 'read',
      store: 'RTDB',
      path: `devices/${deviceId}/telemetry`,
    },
    {
      id: 'rtdb_telemetry_latest',
      label: 'RTDB Telemetry Latest',
      kind: 'read',
      store: 'RTDB',
      path: `devices/${deviceId}/telemetry/latest`,
    },
    {
      id: 'rtdb_config_root',
      label: 'RTDB Configuration Node',
      kind: 'read',
      store: 'RTDB',
      path: `devices/${deviceId}/configuration`,
    },
    {
      id: 'rtdb_config_active',
      label: 'RTDB Configuration Active',
      kind: 'read',
      store: 'RTDB',
      path: `devices/${deviceId}/configuration/active`,
    },
    {
      id: 'rtdb_commands_root',
      label: 'RTDB Commands Node',
      kind: 'read',
      store: 'RTDB',
      path: `devices/${deviceId}/commands`,
    },
    {
      id: 'fs_device_doc',
      label: 'Firestore Device Doc',
      kind: 'read',
      store: 'Firestore',
      path: `devices/${deviceId}`,
    },
    {
      id: 'rtdb_diag_write_probe',
      label: 'RTDB Diagnostic Write/Read/Delete',
      kind: 'write_read_delete',
      store: 'RTDB',
      path: `devices/${deviceId}/diagnostics/webProbe`,
    },
    {
      id: 'fs_diag_write_probe',
      label: 'Firestore Diagnostic Write/Read/Delete',
      kind: 'write_read_delete',
      store: 'Firestore',
      path: `devices/${deviceId}/diagnostics/webProbe`,
    },
  ];
}

function serializeValue(val: unknown, depth = 0): unknown {
  if (depth > 6) return '[depth_limit]';
  if (val === null || val === undefined) return val ?? null;
  if (typeof val === 'string' || typeof val === 'number' || typeof val === 'boolean') return val;
  if (Array.isArray(val)) {
    return val.slice(0, 64).map((item) => serializeValue(item, depth + 1));
  }
  if (typeof val === 'object') {
    const maybeTs = val as { toDate?: () => Date };
    if (typeof maybeTs.toDate === 'function') {
      try {
        return maybeTs.toDate().toISOString();
      } catch {
        return String(val);
      }
    }
    const out: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(val as Record<string, unknown>).slice(0, 64)) {
      out[k] = serializeValue(v, depth + 1);
    }
    return out;
  }
  return String(val);
}

function formatPreview(val: unknown): string {
  try {
    const json = JSON.stringify(val);
    if (!json) return String(val);
    return json.length > 260 ? `${json.slice(0, 260)}…` : json;
  } catch {
    return String(val);
  }
}

function formatFirebaseErr(err: unknown): string {
  if (!err) return 'Unknown error';
  const code =
    typeof err === 'object' && 'code' in err ? String((err as { code?: unknown }).code ?? '') : '';
  const msg = err instanceof Error ? err.message : String(err);
  if (code && !msg.includes(code)) {
    return `${code}: ${msg}`;
  }
  return msg;
}

function isProtectedWritePath(path: string, deviceId: string): boolean {
  const prefix = `devices/${deviceId}/`;
  if (!path.startsWith(prefix)) return true;
  const rest = path.slice(prefix.length);
  const firstSegment = rest.split('/')[0] ?? '';
  if (!rest.startsWith('diagnostics/')) return true;
  return (FORBIDDEN_WRITE_PROBE_SUBPATHS as readonly string[]).includes(firstSegment);
}

/**
 * Executes real authenticated read probes (and a strictly isolated diagnostic
 * write → read-back → delete probe) using the currently active Firebase Auth session.
 * Never prompts sign-in, never modifies ownerUid/telemetry/configuration/commands,
 * and never weakens security rules.
 */
export async function executeActiveFirebasePathProbes(
  rawDeviceId: string,
  options: { runWriteProbe?: boolean; includeFirestore?: boolean } = {}
): Promise<FirebasePathProbeReport> {
  const deviceId = sanitizeProbeDeviceId(rawDeviceId);
  const executedAtIso = new Date().toISOString();
  const user = auth.currentUser;
  const authUid = user?.uid ?? null;
  const authEmail = user?.email ?? null;
  const emailVerified = user ? user.emailVerified : null;

  let tokenEmailVerified: boolean | null = null;
  let tokenClaims: RtdbTokenClaimsSummary = {
    aud: null,
    iss: null,
    signInProvider: null,
    emailVerifiedClaim: null,
  };
  let freshIdToken: string | null = null;
  if (user) {
    try {
      const tokenRes = await user.getIdTokenResult(false);
      tokenEmailVerified = tokenRes.claims?.email_verified === true;
      const firebaseClaim =
        tokenRes.claims?.firebase && typeof tokenRes.claims.firebase === 'object'
          ? (tokenRes.claims.firebase as { sign_in_provider?: unknown })
          : null;
      tokenClaims = {
        aud: typeof tokenRes.claims?.aud === 'string' ? tokenRes.claims.aud : null,
        iss: typeof tokenRes.claims?.iss === 'string' ? tokenRes.claims.iss : null,
        signInProvider:
          typeof firebaseClaim?.sign_in_provider === 'string'
            ? firebaseClaim.sign_in_provider
            : null,
        emailVerifiedClaim: tokenEmailVerified,
      };
      freshIdToken = tokenRes.token || null;
    } catch {
      tokenEmailVerified = null;
    }
  }

  const plan = buildActiveProbePlan(deviceId);
  const runWrite = options.runWriteProbe !== false;
  const includeFirestore = options.includeFirestore !== false;
  const entries: FirebasePathProbeEntry[] = [];

  for (const target of plan) {
    const startMs = performance.now();
    const timestampIso = new Date().toISOString();

    if (!user) {
      entries.push({
        ...target,
        status: 'skipped',
        authUid: null,
        emailVerified: null,
        timestampIso,
        durationMs: 0,
        dataPreview: null,
        rawData: null,
        error: 'No active Firebase Auth session in browser.',
        cleanupStatus: target.kind === 'write_read_delete' ? 'not_written' : undefined,
      });
      continue;
    }

    if (target.store === 'RTDB' && !rtdb) {
      entries.push({
        ...target,
        status: 'unconfigured',
        authUid,
        emailVerified,
        timestampIso,
        durationMs: 0,
        dataPreview: null,
        rawData: null,
        error: 'Realtime Database URL is not configured.',
        cleanupStatus: target.kind === 'write_read_delete' ? 'not_written' : undefined,
      });
      continue;
    }

    if (target.kind === 'read' && target.store === 'RTDB' && rtdb) {
      try {
        const snap = await rtdbGet(rtdbRef(rtdb, target.path));
        const durationMs = Math.round((performance.now() - startMs) * 10) / 10;
        if (!snap.exists()) {
          entries.push({
            ...target,
            status: 'empty',
            authUid,
            emailVerified,
            timestampIso,
            durationMs,
            dataPreview: 'null (node does not exist)',
            rawData: null,
            error: null,
          });
        } else {
          const clean = serializeValue(snap.val());
          entries.push({
            ...target,
            status: 'ok',
            authUid,
            emailVerified,
            timestampIso,
            durationMs,
            dataPreview: formatPreview(clean),
            rawData: clean,
            error: null,
          });
        }
      } catch (err) {
        const durationMs = Math.round((performance.now() - startMs) * 10) / 10;
        entries.push({
          ...target,
          status: isPermissionDeniedError(err) ? 'permission_denied' : 'error',
          authUid,
          emailVerified,
          timestampIso,
          durationMs,
          dataPreview: null,
          rawData: null,
          error: formatFirebaseErr(err),
        });
      }
      continue;
    }

    if (target.kind === 'read' && target.store === 'Firestore') {
      const cd = isFirestoreInQuotaCooldown();
      if (!includeFirestore || cd.inCooldown) {
        recordFirestoreReadAvoided('probes', !includeFirestore ? 'disabled' : 'quota_cooldown');
        entries.push({
          ...target,
          status: 'skipped',
          authUid,
          emailVerified,
          timestampIso,
          durationMs: 0,
          dataPreview: null,
          rawData: null,
          error: !includeFirestore
            ? 'Firestore probe disabled (RTDB-only probe).'
            : `Skipped during Firestore quota cooldown (${cd.remainingSeconds}s remaining).`,
        });
        continue;
      }
      try {
        recordFirestoreRead('probes', `probe:${target.path}`);
        const snap = await getDocFromServer(doc(db, 'devices', deviceId));
        recordFirestoreSuccess();
        const durationMs = Math.round((performance.now() - startMs) * 10) / 10;
        if (!snap.exists()) {
          entries.push({
            ...target,
            status: 'empty',
            authUid,
            emailVerified,
            timestampIso,
            durationMs,
            dataPreview: 'null (document does not exist)',
            rawData: null,
            error: null,
          });
        } else {
          const clean = serializeValue(snap.data());
          entries.push({
            ...target,
            status: 'ok',
            authUid,
            emailVerified,
            timestampIso,
            durationMs,
            dataPreview: formatPreview(clean),
            rawData: clean,
            error: null,
          });
        }
      } catch (err) {
        recordFirestoreError(err, `probe:${target.path}`);
        const durationMs = Math.round((performance.now() - startMs) * 10) / 10;
        entries.push({
          ...target,
          status: isPermissionDeniedError(err) ? 'permission_denied' : 'error',
          authUid,
          emailVerified,
          timestampIso,
          durationMs,
          dataPreview: null,
          rawData: null,
          error: formatFirebaseErr(err),
        });
      }
      continue;
    }

    // Isolated diagnostic write → read-back → delete probe (never touches production fields)
    if (target.kind === 'write_read_delete') {
      const cd = target.store === 'Firestore' ? isFirestoreInQuotaCooldown() : { inCooldown: false, remainingSeconds: 0 };
      const fsSkipped = target.store === 'Firestore' && (!includeFirestore || cd.inCooldown);
      if (!runWrite || fsSkipped || isProtectedWritePath(target.path, deviceId)) {
        if (fsSkipped) {
          recordFirestoreReadAvoided('probes', !includeFirestore ? 'disabled' : 'quota_cooldown');
        }
        entries.push({
          ...target,
          status: 'skipped',
          authUid,
          emailVerified,
          timestampIso,
          durationMs: 0,
          dataPreview: null,
          rawData: null,
          error: !runWrite
            ? 'Write probe disabled.'
            : fsSkipped
            ? !includeFirestore
              ? 'Firestore write probe disabled (RTDB-only probe).'
              : `Skipped during Firestore quota cooldown (${cd.remainingSeconds}s remaining).`
            : 'Blocked protected path safety guard.',
          cleanupStatus: 'not_written',
        });
        continue;
      }

      const probePayload = {
        probeId: `probe-${Date.now().toString(36)}`,
        probedByUid: user.uid,
        timestampIso,
      };
      let wrote = false;
      let readBack: unknown = null;
      let cleanupStatus: 'deleted' | 'not_written' | 'cleanup_failed' = 'not_written';
      let probeErr: unknown = null;

      try {
        if (target.store === 'RTDB' && rtdb) {
          const refObj = rtdbRef(rtdb, target.path);
          await rtdbSet(refObj, probePayload);
          wrote = true;
          const snap = await rtdbGet(refObj);
          readBack = snap.exists() ? serializeValue(snap.val()) : null;
        } else {
          const docRef = doc(db, 'devices', deviceId, 'diagnostics', 'webProbe');
          await setDoc(docRef, probePayload);
          wrote = true;
          recordFirestoreRead('probes', `probe_readback:${target.path}`);
          const snap = await getDocFromServer(docRef);
          recordFirestoreSuccess();
          readBack = snap.exists() ? serializeValue(snap.data()) : null;
        }
      } catch (err) {
        if (target.store === 'Firestore') {
          recordFirestoreError(err, `probe:${target.path}`);
        }
        probeErr = err;
      } finally {
        if (wrote) {
          try {
            if (target.store === 'RTDB' && rtdb) {
              await rtdbRemove(rtdbRef(rtdb, target.path));
            } else {
              await deleteDoc(doc(db, 'devices', deviceId, 'diagnostics', 'webProbe'));
            }
            cleanupStatus = 'deleted';
          } catch {
            cleanupStatus = 'cleanup_failed';
          }
        }
      }

      const durationMs = Math.round((performance.now() - startMs) * 10) / 10;
      if (probeErr) {
        entries.push({
          ...target,
          status: isPermissionDeniedError(probeErr) ? 'permission_denied' : 'error',
          authUid,
          emailVerified,
          timestampIso,
          durationMs,
          dataPreview: null,
          rawData: null,
          error: formatFirebaseErr(probeErr),
          cleanupStatus,
        });
      } else {
        entries.push({
          ...target,
          status: 'ok',
          authUid,
          emailVerified,
          timestampIso,
          durationMs,
          dataPreview: `Verified write/read-back/delete (${cleanupStatus}): ${formatPreview(readBack)}`,
          rawData: readBack,
          error: null,
          cleanupStatus,
        });
      }
    }
  }

  const ownerEntry = entries.find((e) => e.id === 'rtdb_owner_uid');
  let rtdbDiagnosis: RtdbPermissionDiagnosis | null = null;
  if (user && ownerEntry && ownerEntry.status === 'permission_denied' && FIREBASE_DATABASE_URL) {
    let restHttpStatus: number | null = null;
    let restBody: unknown = null;
    try {
      const tokenForRest = freshIdToken ?? (await user.getIdToken(false));
      const res = await fetch(
        `${FIREBASE_DATABASE_URL}/devices/${encodeURIComponent(deviceId)}/ownerUid.json?auth=${encodeURIComponent(tokenForRest)}`,
        { method: 'GET', cache: 'no-store' }
      );
      restHttpStatus = res.status;
      try {
        restBody = await res.json();
      } catch {
        restBody = await res.text().catch(() => null);
      }
    } catch (err) {
      restBody = err instanceof Error ? err.message : String(err);
    }
    rtdbDiagnosis = diagnoseRtdbPermissionDenial({
      projectId: FIREBASE_PROJECT_ID,
      authUid,
      tokenEmailVerified,
      tokenAud: tokenClaims.aud,
      sdkOwnerStatus: ownerEntry.status,
      restHttpStatus,
      restBody,
    });
  } else if (user && ownerEntry && ownerEntry.status === 'ok') {
    rtdbDiagnosis = diagnoseRtdbPermissionDenial({
      projectId: FIREBASE_PROJECT_ID,
      authUid,
      tokenEmailVerified,
      tokenAud: tokenClaims.aud,
      sdkOwnerStatus: ownerEntry.status,
      restHttpStatus: null,
      restBody: ownerEntry.rawData,
    });
  }

  return {
    deviceId,
    projectId: FIREBASE_PROJECT_ID,
    databaseUrl: FIREBASE_DATABASE_URL,
    firestoreDatabaseId: FIREBASE_DATABASE_ID,
    authUid,
    authEmail,
    emailVerified,
    tokenEmailVerified,
    tokenClaims,
    rtdbDiagnosis,
    executedAtIso,
    entries,
  };
}
