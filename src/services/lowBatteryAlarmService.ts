import {
  onValue,
  ref,
  remove,
  runTransaction,
  serverTimestamp,
  set,
  Unsubscribe,
} from 'firebase/database';
import {
  getMessaging,
  getToken,
  isSupported as isMessagingSupported,
  MessagePayload,
  onMessage,
} from 'firebase/messaging';
import { BmsTelemetry } from '../types/bms';
import { app, rtdb } from './firebaseClient';

export const DEFAULT_LOW_BATTERY_THRESHOLD_SOC = 60;
export const DEFAULT_LOW_BATTERY_REARM_ABOVE_SOC = 62;
export const LOW_BATTERY_MAX_TELEMETRY_AGE_MS = 60_000;
export const LOW_BATTERY_MAX_FUTURE_SKEW_MS = 30_000;

export type AlarmTriggerSource = 'android_gateway' | 'cloud_function' | 'web_pwa';

export interface LowBatteryAlarmConfig {
  enabled: boolean;
  thresholdSoc: number; // default 60
  rearmAboveSoc: number; // default 62 (>= thresholdSoc; re-arms strictly when soc > rearmAboveSoc)
  soundEnabled: boolean;
  vibrationEnabled: boolean;
  updatedAtMs: number;
}

export interface LowBatteryAlarmState {
  triggered: boolean;
  lastEventId: string;
  lastAlarmSoc: number | null;
  lastAlarmTimestampIso: string | null;
  lastTriggeredSource: AlarmTriggerSource | null;
  lastRearmedTimestampIso: string | null;
}

export type LowBatteryDecisionAction = 'none' | 'trigger' | 'rearm';

export interface LowBatteryDecision {
  action: LowBatteryDecisionAction;
  reason: string;
  socPercent: number | null;
  nextState: LowBatteryAlarmState;
}

export interface WebPushReadiness {
  supported: boolean;
  notificationApi: boolean;
  serviceWorkerApi: boolean;
  vapidConfigured: boolean;
  permission: NotificationPermission | 'unsupported';
  fcmToken: string | null;
  statusMessage: string;
}

const STORAGE_KEY_CONFIG_PREFIX = 'gigapowerbms_low_bat_cfg_v2_';
const STORAGE_KEY_DEFAULT_CONFIG = 'gigapowerbms_low_bat_cfg_v2_default';
const STORAGE_KEY_STATE_PREFIX = 'gigapowerbms_low_bat_state_v2_';
const STORAGE_KEY_FCM_TOKEN = 'gigapowerbms_fcm_web_token_v1';

const VIBRATION_PATTERN: number[] = [300, 150, 300, 150, 500];

function sanitizeDeviceKey(deviceId: string | null | undefined): string {
  const cleaned = (deviceId ?? '').trim().replace(/[^a-zA-Z0-9_-]/g, '_').slice(0, 128);
  return cleaned || 'default';
}

export function getWebVapidKey(): string {
  const raw = import.meta.env?.VITE_FIREBASE_VAPID_KEY;
  return typeof raw === 'string' ? raw.trim() : '';
}

export function normalizeLowBatteryConfig(
  raw?: Partial<LowBatteryAlarmConfig> | null
): LowBatteryAlarmConfig {
  const rawThreshold =
    typeof raw?.thresholdSoc === 'number' && Number.isFinite(raw.thresholdSoc)
      ? Math.round(raw.thresholdSoc)
      : DEFAULT_LOW_BATTERY_THRESHOLD_SOC;
  const thresholdSoc = Math.max(1, Math.min(99, rawThreshold));

  const rawRearm =
    typeof raw?.rearmAboveSoc === 'number' && Number.isFinite(raw.rearmAboveSoc)
      ? Math.round(raw.rearmAboveSoc)
      : Math.max(thresholdSoc, DEFAULT_LOW_BATTERY_REARM_ABOVE_SOC);
  const rearmAboveSoc = Math.max(thresholdSoc, Math.min(100, rawRearm));

  return {
    enabled: typeof raw?.enabled === 'boolean' ? raw.enabled : true,
    thresholdSoc,
    rearmAboveSoc,
    soundEnabled: typeof raw?.soundEnabled === 'boolean' ? raw.soundEnabled : true,
    vibrationEnabled: typeof raw?.vibrationEnabled === 'boolean' ? raw.vibrationEnabled : true,
    updatedAtMs:
      typeof raw?.updatedAtMs === 'number' && Number.isFinite(raw.updatedAtMs) && raw.updatedAtMs > 0
        ? raw.updatedAtMs
        : 0,
  };
}

export function createEmptyAlarmState(): LowBatteryAlarmState {
  return {
    triggered: false,
    lastEventId: '',
    lastAlarmSoc: null,
    lastAlarmTimestampIso: null,
    lastTriggeredSource: null,
    lastRearmedTimestampIso: null,
  };
}

export function loadLowBatteryConfig(deviceId?: string | null): LowBatteryAlarmConfig {
  try {
    const key = deviceId
      ? `${STORAGE_KEY_CONFIG_PREFIX}${sanitizeDeviceKey(deviceId)}`
      : STORAGE_KEY_DEFAULT_CONFIG;
    const raw = localStorage.getItem(key) ?? localStorage.getItem(STORAGE_KEY_DEFAULT_CONFIG);
    if (raw) {
      return normalizeLowBatteryConfig(JSON.parse(raw) as Partial<LowBatteryAlarmConfig>);
    }
  } catch {
    // Fallback to defaults
  }
  return normalizeLowBatteryConfig();
}

export function saveLowBatteryConfigLocal(
  deviceId: string | null | undefined,
  cfg: LowBatteryAlarmConfig
): LowBatteryAlarmConfig {
  const normalized = normalizeLowBatteryConfig({
    ...cfg,
    updatedAtMs: cfg.updatedAtMs > 0 ? cfg.updatedAtMs : Date.now(),
  });
  try {
    const serialized = JSON.stringify(normalized);
    localStorage.setItem(STORAGE_KEY_DEFAULT_CONFIG, serialized);
    if (deviceId) {
      localStorage.setItem(`${STORAGE_KEY_CONFIG_PREFIX}${sanitizeDeviceKey(deviceId)}`, serialized);
    }
  } catch {
    // Non-fatal
  }
  return normalized;
}

export function loadLowBatteryState(deviceId?: string | null): LowBatteryAlarmState {
  try {
    const raw = localStorage.getItem(`${STORAGE_KEY_STATE_PREFIX}${sanitizeDeviceKey(deviceId)}`);
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<LowBatteryAlarmState>;
      return {
        triggered: Boolean(parsed.triggered),
        lastEventId: typeof parsed.lastEventId === 'string' ? parsed.lastEventId : '',
        lastAlarmSoc:
          typeof parsed.lastAlarmSoc === 'number' && Number.isFinite(parsed.lastAlarmSoc)
            ? parsed.lastAlarmSoc
            : null,
        lastAlarmTimestampIso:
          typeof parsed.lastAlarmTimestampIso === 'string' ? parsed.lastAlarmTimestampIso : null,
        lastTriggeredSource:
          parsed.lastTriggeredSource === 'android_gateway' ||
          parsed.lastTriggeredSource === 'cloud_function' ||
          parsed.lastTriggeredSource === 'web_pwa'
            ? parsed.lastTriggeredSource
            : null,
        lastRearmedTimestampIso:
          typeof parsed.lastRearmedTimestampIso === 'string'
            ? parsed.lastRearmedTimestampIso
            : null,
      };
    }
  } catch {
    // Fallback to empty state
  }
  return createEmptyAlarmState();
}

export function saveLowBatteryStateLocal(
  deviceId: string | null | undefined,
  state: LowBatteryAlarmState
): void {
  try {
    localStorage.setItem(
      `${STORAGE_KEY_STATE_PREFIX}${sanitizeDeviceKey(deviceId)}`,
      JSON.stringify(state)
    );
  } catch {
    // Non-fatal
  }
}

export function loadStoredFcmToken(): string | null {
  try {
    const val = localStorage.getItem(STORAGE_KEY_FCM_TOKEN);
    return val && val.length >= 16 ? val : null;
  } catch {
    return null;
  }
}

function saveStoredFcmToken(token: string | null): void {
  try {
    if (token) {
      localStorage.setItem(STORAGE_KEY_FCM_TOKEN, token);
    } else {
      localStorage.removeItem(STORAGE_KEY_FCM_TOKEN);
    }
  } catch {
    // Non-fatal
  }
}

/**
 * Pure unit-testable low-battery alarm decision evaluator.
 * Rejects demo/simulated telemetry, stale frames, out-of-range SOC, and unverified ownership.
 * Uses hysteresis: triggers once at soc <= thresholdSoc, re-arms strictly at soc > rearmAboveSoc.
 */
export function evaluateLowBatteryAlarmDecision(params: {
  config: LowBatteryAlarmConfig;
  currentState: LowBatteryAlarmState;
  telemetry: { socPercent: number; sourceMode: string; timestampIso: string } | null;
  nowMs: number;
  ownerVerified: boolean;
  source?: AlarmTriggerSource;
  eventId?: string;
}): LowBatteryDecision {
  const safeConfig = normalizeLowBatteryConfig(params.config);
  const { currentState, telemetry, nowMs, ownerVerified } = params;
  const source: AlarmTriggerSource = params.source ?? 'web_pwa';

  if (!ownerVerified) {
    return { action: 'none', reason: 'owner_not_verified', socPercent: null, nextState: currentState };
  }
  if (!telemetry) {
    return { action: 'none', reason: 'no_telemetry', socPercent: null, nextState: currentState };
  }
  if (telemetry.sourceMode !== 'hardware_ble') {
    return { action: 'none', reason: 'non_hardware_source', socPercent: null, nextState: currentState };
  }

  const soc = telemetry.socPercent;
  if (typeof soc !== 'number' || !Number.isFinite(soc) || soc < 0 || soc > 100) {
    return { action: 'none', reason: 'invalid_soc', socPercent: null, nextState: currentState };
  }

  const tsMs = Date.parse(telemetry.timestampIso);
  if (!Number.isFinite(tsMs) || tsMs <= 0) {
    return { action: 'none', reason: 'missing_timestamp', socPercent: soc, nextState: currentState };
  }
  const ageMs = nowMs - tsMs;
  if (ageMs > LOW_BATTERY_MAX_TELEMETRY_AGE_MS || ageMs < -LOW_BATTERY_MAX_FUTURE_SKEW_MS) {
    return { action: 'none', reason: 'stale_telemetry', socPercent: soc, nextState: currentState };
  }

  if (soc > safeConfig.rearmAboveSoc) {
    if (currentState.triggered) {
      return {
        action: 'rearm',
        reason: 'soc_above_rearm_threshold',
        socPercent: soc,
        nextState: {
          ...currentState,
          triggered: false,
          lastRearmedTimestampIso: new Date(nowMs).toISOString(),
        },
      };
    }
    return { action: 'none', reason: 'armed_normal', socPercent: soc, nextState: currentState };
  }

  if (!safeConfig.enabled) {
    return { action: 'none', reason: 'alarm_disabled', socPercent: soc, nextState: currentState };
  }

  if (soc <= safeConfig.thresholdSoc) {
    if (!currentState.triggered) {
      return {
        action: 'trigger',
        reason: 'soc_at_or_below_threshold',
        socPercent: soc,
        nextState: {
          ...currentState,
          triggered: true,
          lastEventId: params.eventId ?? `low_${source}_${nowMs}_${Math.round(soc)}`,
          lastAlarmSoc: soc,
          lastAlarmTimestampIso: new Date(nowMs).toISOString(),
          lastTriggeredSource: source,
        },
      };
    }
    return { action: 'none', reason: 'already_triggered', socPercent: soc, nextState: currentState };
  }

  return { action: 'none', reason: 'hysteresis_hold', socPercent: soc, nextState: currentState };
}

export async function requestNotificationPermission(): Promise<NotificationPermission> {
  if (typeof window === 'undefined' || !('Notification' in window)) {
    return 'denied';
  }
  if (Notification.permission === 'granted') {
    return 'granted';
  }
  try {
    return await Notification.requestPermission();
  } catch {
    return 'denied';
  }
}

export function playAlarmSoundAndVibration(options?: {
  soundEnabled?: boolean;
  vibrationEnabled?: boolean;
}): void {
  const soundEnabled = options?.soundEnabled !== false;
  const vibrationEnabled = options?.vibrationEnabled !== false;

  try {
    if (vibrationEnabled && typeof navigator !== 'undefined' && 'vibrate' in navigator) {
      navigator.vibrate(VIBRATION_PATTERN);
    }
  } catch {
    // Non-fatal
  }

  if (!soundEnabled || typeof window === 'undefined') {
    return;
  }

  try {
    const AudioCtor =
      window.AudioContext ||
      (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (!AudioCtor) return;
    const audioCtx = new AudioCtor();
    const osc = audioCtx.createOscillator();
    const gain = audioCtx.createGain();
    osc.type = 'square';
    osc.frequency.setValueAtTime(880, audioCtx.currentTime);
    osc.frequency.setValueAtTime(659.25, audioCtx.currentTime + 0.16);
    gain.gain.setValueAtTime(0.18, audioCtx.currentTime);
    gain.gain.exponentialRampToValueAtTime(0.001, audioCtx.currentTime + 0.45);
    osc.connect(gain);
    gain.connect(audioCtx.destination);
    osc.start();
    osc.stop(audioCtx.currentTime + 0.45);
  } catch {
    // AudioContext may be blocked prior to user gesture
  }
}

export function showLowBatteryNotification(params: {
  deviceId: string;
  socPercent: number;
  thresholdSoc: number;
  rearmAboveSoc: number;
  packVoltageV?: number | null;
  soundEnabled?: boolean;
  vibrationEnabled?: boolean;
  isTest?: boolean;
}): boolean {
  const soundEnabled = params.soundEnabled !== false;
  const vibrationEnabled = params.vibrationEnabled !== false;

  playAlarmSoundAndVibration({ soundEnabled, vibrationEnabled });

  if (typeof window === 'undefined' || !('Notification' in window) || Notification.permission !== 'granted') {
    return false;
  }

  const roundedSoc = Number.isInteger(params.socPercent)
    ? `${params.socPercent}`
    : params.socPercent.toFixed(1);
  const voltageSuffix =
    typeof params.packVoltageV === 'number' && Number.isFinite(params.packVoltageV)
      ? ` • ${params.packVoltageV.toFixed(2)} V`
      : '';

  const title = params.isTest
    ? 'GIGAPOWERBMS — Test Battery Alarm'
    : 'GIGAPOWERBMS — Low Battery Alert';
  const body = params.isTest
    ? `Alarm test successful. Threshold is ${params.thresholdSoc}% (re-arm > ${params.rearmAboveSoc}%). Live SOC: ${roundedSoc}%${voltageSuffix}.`
    : `Battery SOC dropped to ${roundedSoc}% (threshold ${params.thresholdSoc}%)${voltageSuffix}. Device: ${params.deviceId}.`;

  try {
    const notifOptions: NotificationOptions & { vibrate?: number[]; renotify?: boolean } = {
      body,
      icon: '/pwa-192x192.png',
      badge: '/pwa-192x192.png',
      tag: params.isTest
        ? `gigapowerbms-low-battery-test-${params.deviceId}`
        : `gigapowerbms-low-battery-${params.deviceId}`,
      renotify: true,
      requireInteraction: !params.isTest,
      silent: !soundEnabled,
      data: { url: window.location.origin, deviceId: params.deviceId },
    };
    if (vibrationEnabled) {
      notifOptions.vibrate = VIBRATION_PATTERN;
    }

    if ('serviceWorker' in navigator) {
      void navigator.serviceWorker.ready
        .then((reg) => reg.showNotification(title, notifOptions))
        .catch(() => undefined);
    } else {
      new Notification(title, notifOptions);
    }
    return true;
  } catch {
    return false;
  }
}

export function subscribeLowBatteryAlarmConfigRtdb(
  deviceId: string,
  expectedOwnerUid: string,
  onConfig: (config: LowBatteryAlarmConfig) => void
): Unsubscribe | null {
  if (!rtdb || !deviceId || !expectedOwnerUid) return null;
  const configRef = ref(rtdb, `devices/${deviceId}/alarms/lowBattery/config`);
  return onValue(configRef, (snap) => {
    if (!snap.exists()) return;
    const val = snap.val() as Record<string, unknown> | null;
    if (!val || val.ownerUid !== expectedOwnerUid) return;
    const normalized = normalizeLowBatteryConfig({
      enabled: typeof val.enabled === 'boolean' ? val.enabled : true,
      thresholdSoc: typeof val.thresholdSoc === 'number' ? val.thresholdSoc : DEFAULT_LOW_BATTERY_THRESHOLD_SOC,
      rearmAboveSoc: typeof val.rearmAboveSoc === 'number' ? val.rearmAboveSoc : DEFAULT_LOW_BATTERY_REARM_ABOVE_SOC,
      soundEnabled: typeof val.soundEnabled === 'boolean' ? val.soundEnabled : true,
      vibrationEnabled: typeof val.vibrationEnabled === 'boolean' ? val.vibrationEnabled : true,
      updatedAtMs: typeof val.updatedAt === 'number' ? val.updatedAt : 0,
    });
    saveLowBatteryConfigLocal(deviceId, normalized);
    onConfig(normalized);
  });
}

export async function saveLowBatteryAlarmConfigRtdb(
  deviceId: string,
  ownerUid: string,
  config: LowBatteryAlarmConfig
): Promise<boolean> {
  const safeConfig = saveLowBatteryConfigLocal(deviceId, config);
  if (!rtdb || !deviceId || !ownerUid) return false;
  try {
    await set(ref(rtdb, `devices/${deviceId}/alarms/lowBattery/config`), {
      deviceId,
      ownerUid,
      enabled: safeConfig.enabled,
      thresholdSoc: safeConfig.thresholdSoc,
      rearmAboveSoc: safeConfig.rearmAboveSoc,
      soundEnabled: safeConfig.soundEnabled,
      vibrationEnabled: safeConfig.vibrationEnabled,
      updatedAt: serverTimestamp(),
    });
    return true;
  } catch {
    return false;
  }
}

export function subscribeLowBatteryAlarmStateRtdb(
  deviceId: string,
  expectedOwnerUid: string,
  onState: (state: LowBatteryAlarmState) => void
): Unsubscribe | null {
  if (!rtdb || !deviceId || !expectedOwnerUid) return null;
  const stateRef = ref(rtdb, `devices/${deviceId}/alarms/lowBattery/state`);
  return onValue(stateRef, (snap) => {
    if (!snap.exists()) return;
    const val = snap.val() as Record<string, unknown> | null;
    if (!val || val.ownerUid !== expectedOwnerUid) return;
    const next: LowBatteryAlarmState = {
      triggered: val.triggered === true,
      lastEventId: typeof val.lastEventId === 'string' ? val.lastEventId : '',
      lastAlarmSoc: typeof val.lastTriggeredSoc === 'number' ? val.lastTriggeredSoc : null,
      lastAlarmTimestampIso:
        typeof val.lastTriggeredAtMs === 'number' && val.lastTriggeredAtMs > 0
          ? new Date(val.lastTriggeredAtMs).toISOString()
          : null,
      lastTriggeredSource:
        val.lastTriggeredSource === 'android_gateway' ||
        val.lastTriggeredSource === 'cloud_function' ||
        val.lastTriggeredSource === 'web_pwa'
          ? val.lastTriggeredSource
          : null,
      lastRearmedTimestampIso:
        typeof val.lastRearmedAtMs === 'number' && val.lastRearmedAtMs > 0
          ? new Date(val.lastRearmedAtMs).toISOString()
          : null,
    };
    saveLowBatteryStateLocal(deviceId, next);
    onState(next);
  });
}

/**
 * Atomic RTDB claim for the low-battery alarm episode so multiple browser tabs, Web/PWA devices,
 * and the server-side Cloud Function never dispatch duplicate alerts for the same discharge cycle.
 */
export async function tryClaimLowBatteryAlarmTriggerRtdb(
  deviceId: string,
  ownerUid: string,
  socPercent: number,
  eventId: string,
  nowMs: number = Date.now()
): Promise<boolean> {
  if (!rtdb || !deviceId || !ownerUid) return false;
  const stateRef = ref(rtdb, `devices/${deviceId}/alarms/lowBattery/state`);
  let claimed = false;
  try {
    const result = await runTransaction(stateRef, (current) => {
      if (current && current.triggered === true) {
        return undefined; // Abort: already triggered by Cloud Function or another device
      }
      claimed = true;
      return {
        deviceId,
        ownerUid,
        triggered: true,
        lastEventId: eventId,
        lastTriggeredSoc: socPercent,
        lastTriggeredAtMs: nowMs,
        lastTriggeredSource: 'web_pwa',
        lastRearmedAtMs: typeof current?.lastRearmedAtMs === 'number' ? current.lastRearmedAtMs : 0,
        updatedAt: serverTimestamp(),
      };
    });
    return result.committed && claimed;
  } catch {
    return false;
  }
}

export async function rearmLowBatteryAlarmStateRtdb(
  deviceId: string,
  ownerUid: string,
  nowMs: number = Date.now()
): Promise<boolean> {
  if (!rtdb || !deviceId || !ownerUid) return false;
  const stateRef = ref(rtdb, `devices/${deviceId}/alarms/lowBattery/state`);
  try {
    const result = await runTransaction(stateRef, (current) => {
      if (!current || current.triggered !== true) {
        return undefined;
      }
      return {
        deviceId,
        ownerUid,
        triggered: false,
        lastEventId: typeof current.lastEventId === 'string' ? current.lastEventId : '',
        lastTriggeredSoc: typeof current.lastTriggeredSoc === 'number' ? current.lastTriggeredSoc : 0,
        lastTriggeredAtMs: typeof current.lastTriggeredAtMs === 'number' ? current.lastTriggeredAtMs : 0,
        lastTriggeredSource: current.lastTriggeredSource ?? 'web_pwa',
        lastRearmedAtMs: nowMs,
        updatedAt: serverTimestamp(),
      };
    });
    return result.committed;
  } catch {
    return false;
  }
}

function stableTokenId(token: string): string {
  // Deterministic safe RTDB key without pulling in Node crypto.
  let h1 = 0x811c9dc5;
  let h2 = 0x01000193;
  for (let i = 0; i < token.length; i += 1) {
    const ch = token.charCodeAt(i);
    h1 = Math.imul(h1 ^ ch, 0x01000193);
    h2 = Math.imul(h2 ^ (ch + i), 0x85ebca6b);
  }
  return `web_${(h1 >>> 0).toString(16).padStart(8, '0')}${(h2 >>> 0).toString(16).padStart(8, '0')}`;
}

export async function saveFcmTokenRtdb(
  deviceId: string,
  ownerUid: string,
  token: string
): Promise<boolean> {
  if (!rtdb || !deviceId || !ownerUid || token.length < 16 || token.length > 512) return false;
  const tokenId = stableTokenId(token);
  const label =
    typeof navigator !== 'undefined'
      ? (navigator.userAgent.includes('Android')
          ? 'Android Web/PWA'
          : navigator.userAgent.includes('iPhone') || navigator.userAgent.includes('iPad')
          ? 'iOS Web/PWA'
          : 'Desktop Browser')
      : 'Web/PWA';
  try {
    await set(ref(rtdb, `devices/${deviceId}/alarms/lowBattery/fcmTokens/${tokenId}`), {
      token,
      ownerUid,
      platform: 'web_pwa',
      deviceLabel: label.slice(0, 80),
      updatedAt: serverTimestamp(),
    });
    saveStoredFcmToken(token);
    return true;
  } catch {
    return false;
  }
}

export async function removeFcmTokenRtdb(
  deviceId: string,
  token?: string | null
): Promise<boolean> {
  const activeToken = token ?? loadStoredFcmToken();
  if (!rtdb || !deviceId || !activeToken) return false;
  try {
    await remove(ref(rtdb, `devices/${deviceId}/alarms/lowBattery/fcmTokens/${stableTokenId(activeToken)}`));
    saveStoredFcmToken(null);
    return true;
  } catch {
    return false;
  }
}

export async function getWebPushReadiness(): Promise<WebPushReadiness> {
  const notificationApi = typeof window !== 'undefined' && 'Notification' in window;
  const serviceWorkerApi = typeof navigator !== 'undefined' && 'serviceWorker' in navigator;
  const permission: NotificationPermission | 'unsupported' = notificationApi
    ? Notification.permission
    : 'unsupported';
  const vapidConfigured = getWebVapidKey().length > 0;
  const fcmToken = loadStoredFcmToken();
  let supported = false;
  try {
    supported = await isMessagingSupported();
  } catch {
    supported = false;
  }

  let statusMessage = 'Ready for Web Push alerts.';
  if (!supported || !serviceWorkerApi || !notificationApi) {
    statusMessage = 'Browser does not support background Web Push notifications.';
  } else if (permission === 'denied') {
    statusMessage = 'Notification permission blocked in browser settings.';
  } else if (permission !== 'granted') {
    statusMessage = 'Grant notification permission to enable alerts.';
  } else if (!vapidConfigured) {
    statusMessage =
      'Local open-tab alerts active. Set VITE_FIREBASE_VAPID_KEY and deploy Cloud Function for closed-app FCM push.';
  } else if (fcmToken) {
    statusMessage = 'Background FCM push token registered for this device.';
  } else {
    statusMessage = 'Permission granted — register device token for background push.';
  }

  return {
    supported,
    notificationApi,
    serviceWorkerApi,
    vapidConfigured,
    permission,
    fcmToken,
    statusMessage,
  };
}

export async function registerWebPushFcmToken(
  deviceId: string,
  ownerUid: string
): Promise<{ ok: boolean; token: string | null; message: string }> {
  const perm = await requestNotificationPermission();
  if (perm !== 'granted') {
    return {
      ok: false,
      token: null,
      message: 'Notification permission was not granted. Enable it in browser site settings.',
    };
  }

  const supported = await isMessagingSupported().catch(() => false);
  if (!supported || !('serviceWorker' in navigator)) {
    return {
      ok: false,
      token: null,
      message: 'This browser does not support Firebase Cloud Messaging Web Push.',
    };
  }

  const vapidKey = getWebVapidKey();
  if (!vapidKey) {
    return {
      ok: false,
      token: null,
      message:
        'Notification permission granted for open-tab alerts. Background closed-app push requires VITE_FIREBASE_VAPID_KEY from Firebase Console -> Cloud Messaging -> Web Push certificates.',
    };
  }

  try {
    const registration = await navigator.serviceWorker.register('/sw.js', { scope: '/' });
    const messaging = getMessaging(app);
    const token = await getToken(messaging, {
      vapidKey,
      serviceWorkerRegistration: registration,
    });
    if (!token) {
      return {
        ok: false,
        token: null,
        message: 'Could not obtain an FCM push token for this browser.',
      };
    }
    const saved = await saveFcmTokenRtdb(deviceId, ownerUid, token);
    if (!saved) {
      return {
        ok: false,
        token,
        message: 'FCM token created, but saving to RTDB failed (verify signed-in owner and RTDB rules).',
      };
    }
    return {
      ok: true,
      token,
      message: 'Background FCM push registered securely for your verified owner account.',
    };
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err);
    return {
      ok: false,
      token: null,
      message: `FCM registration failed: ${detail}`,
    };
  }
}

export async function subscribeForegroundFcmMessages(
  onPayload: (payload: MessagePayload) => void
): Promise<(() => void) | null> {
  const supported = await isMessagingSupported().catch(() => false);
  if (!supported) return null;
  try {
    const messaging = getMessaging(app);
    return onMessage(messaging, onPayload);
  } catch {
    return null;
  }
}
