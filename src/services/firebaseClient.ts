import { initializeApp } from 'firebase/app';
import { getAuth, GoogleAuthProvider, signInWithPopup, signOut, User } from 'firebase/auth';
import { Database, getDatabase, onValue, ref } from 'firebase/database';
import { doc, getDocFromServer, getFirestore } from 'firebase/firestore';
import firebaseConfig from '../../firebase-applet-config.json';
import {
  isFirestoreInQuotaCooldown,
  isFirestoreQuotaError,
  recordFirestoreError,
  recordFirestoreRead,
  recordFirestoreReadAvoided,
  recordFirestoreSuccess,
} from './firestoreQuotaGuard';

export type RtdbConfigSource =
  | 'firebase-applet-config.json'
  | 'VITE_FIREBASE_DATABASE_URL'
  | 'missing'
  | 'invalid';

export interface RtdbUrlValidation {
  valid: boolean;
  normalizedUrl: string;
  reason: string;
}

export function validateRtdbUrl(raw: string): RtdbUrlValidation {
  const trimmed = raw.trim().replace(/\/+$/, '');
  if (!trimmed) {
    return {
      valid: false,
      normalizedUrl: '',
      reason: 'No Realtime Database URL configured. Set VITE_FIREBASE_DATABASE_URL or add databaseURL after creating the database in Firebase Console.',
    };
  }
  const upper = trimmed.toUpperCase();
  if (
    upper.includes('REPLACE_WITH') ||
    upper.includes('YOUR_') ||
    upper.includes('PLACEHOLDER') ||
    upper.includes('EXAMPLE')
  ) {
    return {
      valid: false,
      normalizedUrl: '',
      reason: 'Realtime Database URL appears to be a placeholder and was rejected.',
    };
  }
  try {
    const parsed = new URL(trimmed);
    const host = parsed.hostname.toLowerCase();
    const isFirebaseRtdbHost =
      host.endsWith('.firebaseio.com') || host.endsWith('.firebasedatabase.app');
    if (parsed.protocol !== 'https:' || !isFirebaseRtdbHost) {
      return {
        valid: false,
        normalizedUrl: '',
        reason: 'Realtime Database URL must use https:// and end with .firebaseio.com or .firebasedatabase.app.',
      };
    }
    return {
      valid: true,
      normalizedUrl: `${parsed.protocol}//${parsed.host}`,
      reason: `Validated RTDB host: ${parsed.host}`,
    };
  } catch {
    return {
      valid: false,
      normalizedUrl: '',
      reason: 'Realtime Database URL is malformed.',
    };
  }
}

const rawConfig = firebaseConfig as Record<string, unknown>;
const configFileUrl = typeof rawConfig.databaseURL === 'string' ? rawConfig.databaseURL.trim() : '';
const envUrl =
  typeof import.meta.env?.VITE_FIREBASE_DATABASE_URL === 'string'
    ? import.meta.env.VITE_FIREBASE_DATABASE_URL.trim()
    : '';

const candidateUrl = configFileUrl || envUrl;
const candidateSource: RtdbConfigSource = configFileUrl
  ? 'firebase-applet-config.json'
  : envUrl
  ? 'VITE_FIREBASE_DATABASE_URL'
  : 'missing';

const rtdbValidation = validateRtdbUrl(candidateUrl);
const resolvedDatabaseUrl = rtdbValidation.valid ? rtdbValidation.normalizedUrl : '';

export const RTDB_CONFIG_SOURCE: RtdbConfigSource = rtdbValidation.valid
  ? candidateSource
  : candidateUrl
  ? 'invalid'
  : 'missing';
export const RTDB_CONFIG_STATUS: string = rtdbValidation.reason;

let rtdbInitError: string | null = rtdbValidation.valid ? null : rtdbValidation.reason;

export const app = initializeApp(
  resolvedDatabaseUrl ? { ...firebaseConfig, databaseURL: resolvedDatabaseUrl } : firebaseConfig
);

export const db = getFirestore(app, firebaseConfig.firestoreDatabaseId);
export const rtdb: Database | null = (() => {
  if (!resolvedDatabaseUrl) {
    console.warn(`[GIGAPOWERBMS Firebase] RTDB disabled: ${rtdbValidation.reason}`);
    return null;
  }
  try {
    return getDatabase(app, resolvedDatabaseUrl);
  } catch (err) {
    rtdbInitError = err instanceof Error ? err.message : String(err);
    console.error(`[GIGAPOWERBMS Firebase] RTDB initialization failed: ${rtdbInitError}`);
    return null;
  }
})();
export const auth = getAuth(app);
export const googleProvider = new GoogleAuthProvider();
googleProvider.setCustomParameters({ prompt: 'select_account' });

export const FIREBASE_PROJECT_ID = firebaseConfig.projectId;
export const FIREBASE_DATABASE_ID = firebaseConfig.firestoreDatabaseId;
export const FIREBASE_DATABASE_URL = resolvedDatabaseUrl;
export const RTDB_CONFIGURED = Boolean(rtdb);
export const RTDB_INIT_ERROR: string | null = rtdbInitError;

let rtdbServerTimeOffsetMs = 0;
const rtdbOffsetListeners = new Set<(offsetMs: number) => void>();

if (rtdb) {
  try {
    onValue(ref(rtdb, '.info/serverTimeOffset'), (snap) => {
      const val = snap.val();
      if (typeof val === 'number' && Number.isFinite(val)) {
        rtdbServerTimeOffsetMs = val;
        for (const cb of rtdbOffsetListeners) {
          cb(val);
        }
      }
    });
  } catch {
    // Non-fatal: fallback to 0ms clock offset if listener fails
  }
}

export function getRtdbServerTimeOffsetMs(): number {
  return rtdbServerTimeOffsetMs;
}

export function subscribeToRtdbServerTimeOffset(
  onChange: (offsetMs: number) => void
): () => void {
  rtdbOffsetListeners.add(onChange);
  onChange(rtdbServerTimeOffsetMs);
  return () => {
    rtdbOffsetListeners.delete(onChange);
  };
}

export async function verifyRtdbConnectivity(): Promise<{ online: boolean; message: string }> {
  if (!resolvedDatabaseUrl || !rtdb) {
    return {
      online: false,
      message: rtdbInitError ?? 'Realtime Database URL is not configured.',
    };
  }
  try {
    const res = await fetch(`${resolvedDatabaseUrl}/.json?shallow=true`, {
      method: 'GET',
      cache: 'no-store',
    });
    if (res.status === 404) {
      return {
        online: false,
        message: `RTDB host returned 404 (database instance does not exist at ${resolvedDatabaseUrl}).`,
      };
    }
    // 401/403 confirms the RTDB instance exists and security rules are active.
    if (res.status === 401 || res.status === 403 || res.ok) {
      return {
        online: true,
        message: `RTDB reachable at ${resolvedDatabaseUrl} (HTTP ${res.status}).`,
      };
    }
    return {
      online: false,
      message: `Unexpected RTDB HTTP ${res.status} response from ${resolvedDatabaseUrl}.`,
    };
  } catch (err) {
    return {
      online: false,
      message: err instanceof Error ? err.message : 'Network error reaching RTDB.',
    };
  }
}

export enum OperationType {
  CREATE = 'create',
  UPDATE = 'update',
  DELETE = 'delete',
  LIST = 'list',
  GET = 'get',
  WRITE = 'write',
}

export interface FirestoreErrorInfo {
  error: string;
  operationType: OperationType;
  path: string | null;
  authInfo: {
    userId?: string | null;
    email?: string | null;
    emailVerified?: boolean | null;
    isAnonymous?: boolean | null;
    tenantId?: string | null;
    providerInfo?: {
      providerId?: string | null;
      email?: string | null;
    }[];
  };
}

export interface RtdbErrorInfo {
  database: 'rtdb';
  databaseURL: string;
  error: string;
  operationType: OperationType;
  path: string | null;
  authInfo: {
    userId?: string | null;
    email?: string | null;
    emailVerified?: boolean | null;
  };
}

export function isPermissionDeniedError(error: unknown): boolean {
  const msg = error instanceof Error ? error.message : String(error);
  const lower = msg.toLowerCase();
  const code =
    typeof error === 'object' && error !== null && 'code' in error
      ? String((error as { code?: unknown }).code ?? '').toLowerCase()
      : '';
  return (
    lower.includes('permission_denied') ||
    lower.includes('permission denied') ||
    lower.includes('missing or insufficient permissions') ||
    code.includes('permission-denied') ||
    code.includes('permission_denied')
  );
}

export function handleFirestoreError(
  error: unknown,
  operationType: OperationType,
  path: string | null
): never {
  const errInfo: FirestoreErrorInfo = {
    error: error instanceof Error ? error.message : String(error),
    authInfo: {
      userId: auth.currentUser?.uid,
      email: auth.currentUser?.email,
      emailVerified: auth.currentUser?.emailVerified,
      isAnonymous: auth.currentUser?.isAnonymous,
      tenantId: auth.currentUser?.tenantId,
      providerInfo:
        auth.currentUser?.providerData?.map((provider) => ({
          providerId: provider.providerId,
          email: provider.email,
        })) || [],
    },
    operationType,
    path,
  };
  console.error('Firestore Error: ', JSON.stringify(errInfo));
  throw new Error(JSON.stringify(errInfo));
}

export function handleRtdbError(
  error: unknown,
  operationType: OperationType,
  path: string | null,
  customMessage?: string
): never {
  const baseMessage = customMessage ?? (error instanceof Error ? error.message : String(error));
  const errInfo: RtdbErrorInfo = {
    database: 'rtdb',
    databaseURL: resolvedDatabaseUrl,
    error: baseMessage,
    authInfo: {
      userId: auth.currentUser?.uid,
      email: auth.currentUser?.email,
      emailVerified: auth.currentUser?.emailVerified,
    },
    operationType,
    path,
  };
  console.error('RTDB Error: ', JSON.stringify(errInfo));
  throw new Error(JSON.stringify(errInfo));
}

export function formatCloudErrorMessage(error: unknown): string {
  const raw = error instanceof Error ? error.message : String(error);
  try {
    const parsed = JSON.parse(raw) as Partial<FirestoreErrorInfo & RtdbErrorInfo>;
    if (parsed && typeof parsed.error === 'string') {
      const dbLabel = parsed.database === 'rtdb' ? 'RTDB' : 'Firestore';
      const target = parsed.path ? ` [${parsed.path}]` : '';
      return `${dbLabel} ${parsed.operationType ?? 'operation'}${target}: ${parsed.error}`;
    }
  } catch {
    // Not a structured JSON error string; fall through to raw message
  }
  return raw;
}

export function formatAuthErrorMessage(error: unknown): string {
  const code =
    typeof error === 'object' && error !== null && 'code' in error
      ? String((error as { code?: unknown }).code ?? '').toLowerCase()
      : '';
  const raw = error instanceof Error ? error.message : String(error);
  const lower = raw.toLowerCase();

  if (code === 'auth/popup-blocked' || lower.includes('auth/popup-blocked')) {
    return 'Google Sign-In popup was blocked by your browser. Allow popups for this site and try again.';
  }
  if (code === 'auth/popup-closed-by-user' || lower.includes('auth/popup-closed-by-user')) {
    return 'Google Sign-In was cancelled before completing authentication.';
  }
  if (code === 'auth/cancelled-popup-request' || lower.includes('auth/cancelled-popup-request')) {
    return 'Previous Google Sign-In popup was cancelled by a newer sign-in attempt.';
  }
  if (code === 'auth/unauthorized-domain' || lower.includes('auth/unauthorized-domain')) {
    const host = typeof window !== 'undefined' ? window.location.hostname : 'this domain';
    return `Authentication error: '${host}' is not an authorized OAuth domain in Firebase Authentication settings.`;
  }
  if (code === 'auth/network-request-failed' || lower.includes('auth/network-request-failed')) {
    return 'Authentication network error: check your internet connection and retry Google Sign-In.';
  }
  if (code === 'auth/user-disabled' || lower.includes('auth/user-disabled')) {
    return 'Authentication error: this Google account has been disabled in Firebase Auth.';
  }
  if (
    code === 'auth/account-exists-with-different-credential' ||
    lower.includes('auth/account-exists-with-different-credential')
  ) {
    return 'Authentication error: an account already exists with the same email under a different sign-in provider.';
  }
  if (isPermissionDeniedError(error)) {
    return formatCloudErrorMessage(error);
  }
  if (raw.startsWith('Authentication ') || raw.startsWith('Google Sign-')) {
    return raw;
  }
  return `Authentication error: ${formatCloudErrorMessage(error)}`;
}

export async function testFirestoreConnection(): Promise<{ online: boolean; message: string }> {
  const cd = isFirestoreInQuotaCooldown();
  if (cd.inCooldown) {
    recordFirestoreReadAvoided('connectivity', 'quota_cooldown');
    return {
      online: true,
      message: `Firestore in quota cooldown (${cd.remainingSeconds}s remaining); RTDB primary stream unaffected`,
    };
  }
  try {
    recordFirestoreRead('connectivity', 'test/connection');
    await getDocFromServer(doc(db, 'test', 'connection'));
    recordFirestoreSuccess();
    return { online: true, message: 'Firestore reachable' };
  } catch (error) {
    if (isFirestoreQuotaError(error)) {
      recordFirestoreError(error, 'testFirestoreConnection');
      return {
        online: true,
        message: 'Firestore reachable (RESOURCE_EXHAUSTED daily quota)',
      };
    }
    if (error instanceof Error && error.message.includes('the client is offline')) {
      console.error('Please check your Firebase configuration.');
      return { online: false, message: 'Firestore client is offline' };
    }
    // Permission denied on /test/connection confirms network connectivity to Firestore rules engine
    return { online: true, message: 'Firestore connected' };
  }
}

export interface FirebaseCloudConnectionState {
  connected: boolean;
  rtdbConnected: boolean;
  firestoreReachable: boolean;
  browserOnline: boolean;
  label: 'CONNECTED' | 'DISCONNECTED';
  lastCheckedIso: string | null;
}

export function subscribeToFirebaseConnectionState(
  onChange: (state: FirebaseCloudConnectionState) => void
): () => void {
  let browserOnline = typeof navigator !== 'undefined' ? navigator.onLine : true;
  let rtdbConnected = false;
  let firestoreReachable = browserOnline;
  let lastCheckedIso: string | null = null;
  let disposed = false;

  const emit = () => {
    if (disposed) return;
    const connected =
      browserOnline && (rtdb ? rtdbConnected || firestoreReachable : firestoreReachable);
    onChange({
      connected,
      rtdbConnected,
      firestoreReachable,
      browserOnline,
      label: connected ? 'CONNECTED' : 'DISCONNECTED',
      lastCheckedIso,
    });
  };

  const probeFirestore = async () => {
    if (disposed) return;
    if (!browserOnline) {
      firestoreReachable = false;
      lastCheckedIso = new Date().toISOString();
      emit();
      return;
    }
    // When RTDB is configured, .info/connected + navigator.onLine already track live Firebase connectivity
    // with zero Firestore reads. Avoid burning Firestore quota on redundant connection probes.
    if (rtdb) {
      recordFirestoreReadAvoided('connectivity', 'rtdb_info_connected');
      firestoreReachable = true;
      lastCheckedIso = new Date().toISOString();
      emit();
      return;
    }
    const res = await testFirestoreConnection();
    if (disposed) return;
    firestoreReachable = res.online;
    lastCheckedIso = new Date().toISOString();
    emit();
  };

  emit();
  if (!rtdb) {
    void probeFirestore();
  }

  let unsubRtdbConnected: (() => void) | null = null;
  if (rtdb) {
    try {
      unsubRtdbConnected = onValue(
        ref(rtdb, '.info/connected'),
        (snap) => {
          rtdbConnected = snap.val() === true;
          lastCheckedIso = new Date().toISOString();
          if (rtdbConnected) {
            browserOnline = typeof navigator !== 'undefined' ? navigator.onLine : true;
            firestoreReachable = true;
          }
          emit();
        },
        () => {
          rtdbConnected = false;
          emit();
        }
      );
    } catch {
      rtdbConnected = false;
    }
  }

  const handleOnline = () => {
    browserOnline = true;
    emit();
    if (!rtdb) {
      void probeFirestore();
    }
  };

  const handleOffline = () => {
    browserOnline = false;
    rtdbConnected = false;
    firestoreReachable = false;
    lastCheckedIso = new Date().toISOString();
    emit();
  };

  if (typeof window !== 'undefined') {
    window.addEventListener('online', handleOnline);
    window.addEventListener('offline', handleOffline);
  }

  return () => {
    disposed = true;
    unsubRtdbConnected?.();
    if (typeof window !== 'undefined') {
      window.removeEventListener('online', handleOnline);
      window.removeEventListener('offline', handleOffline);
    }
  };
}

export async function signInWithGoogle(): Promise<User> {
  try {
    const cred = await signInWithPopup(auth, googleProvider);
    return cred.user;
  } catch (error) {
    throw new Error(formatAuthErrorMessage(error));
  }
}

export async function signOutUser(): Promise<void> {
  try {
    await signOut(auth);
  } catch (error) {
    throw new Error(formatAuthErrorMessage(error));
  }
}

export async function refreshAuthVerificationState(targetUser?: User | null): Promise<User | null> {
  const user = targetUser ?? auth.currentUser;
  if (!user) return null;
  try {
    await user.reload();
    await user.getIdToken(true);
    return auth.currentUser ?? user;
  } catch (error) {
    throw new Error(formatAuthErrorMessage(error));
  }
}
