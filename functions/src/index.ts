import { initializeApp } from 'firebase-admin/app';
import { getDatabase, ServerValue } from 'firebase-admin/database';
import { getMessaging, type MulticastMessage } from 'firebase-admin/messaging';
import { onValueWritten } from 'firebase-functions/v2/database';
import { logger } from 'firebase-functions/v2';

initializeApp();

const RTDB_REGION = 'asia-southeast1';
const RTDB_INSTANCE = 'gen-lang-client-0588372091-default-rtdb';
const TELEMETRY_FRESHNESS_MAX_AGE_MS = 120_000;
const DEFAULT_THRESHOLD_SOC = 60;
const DEFAULT_REARM_ABOVE_SOC = 62;

interface TelemetryLatestPayload {
  deviceId?: unknown;
  ownerUid?: unknown;
  sourceMode?: unknown;
  socPercent?: unknown;
  packVoltageV?: unknown;
  packCurrentA?: unknown;
  updatedAt?: unknown;
}

interface AlarmConfigPayload {
  deviceId?: unknown;
  ownerUid?: unknown;
  enabled?: unknown;
  thresholdSoc?: unknown;
  rearmAboveSoc?: unknown;
  soundEnabled?: unknown;
  vibrationEnabled?: unknown;
}

interface AlarmStatePayload {
  deviceId?: string;
  ownerUid?: string;
  triggered?: boolean;
  lastEventId?: string;
  lastTriggeredSoc?: number;
  lastTriggeredAtMs?: number;
  lastTriggeredSource?: 'android_gateway' | 'cloud_function' | 'web_pwa';
  lastRearmedAtMs?: number;
  updatedAt?: object | number;
}

interface FcmTokenRecord {
  token?: unknown;
  ownerUid?: unknown;
  platform?: unknown;
  deviceLabel?: unknown;
}

function normalizeThreshold(raw: unknown): number {
  if (typeof raw !== 'number' || !Number.isFinite(raw)) {
    return DEFAULT_THRESHOLD_SOC;
  }
  return Math.max(1, Math.min(99, Math.round(raw)));
}

function normalizeRearm(raw: unknown, thresholdSoc: number): number {
  if (typeof raw !== 'number' || !Number.isFinite(raw)) {
    return Math.max(thresholdSoc, DEFAULT_REARM_ABOVE_SOC);
  }
  return Math.max(thresholdSoc, Math.min(100, Math.round(raw)));
}

/**
 * RTDB-only server-side low-battery alarm trigger (ZERO Firestore reads/writes).
 *
 * Fires whenever /devices/{deviceId}/telemetry/latest is updated.
 * - Verifies genuine hardware_ble telemetry, finite SOC in [0, 100], freshness, and matching ownerUid.
 * - Preserves 60%/62% hysteresis defaults (or owner-configured thresholds from alarms/lowBattery/config).
 * - Uses an atomic RTDB transaction on alarms/lowBattery/state so Android, Web/PWA, and this
 *   Cloud Function never dispatch duplicate alerts for the same discharge episode.
 * - Sends FCM push notifications strictly to tokens owned by the verified device ownerUid.
 * - Automatically prunes invalid/unregistered FCM tokens.
 */
export const onBatteryTelemetryLowAlarm = onValueWritten(
  {
    region: RTDB_REGION,
    instance: RTDB_INSTANCE,
    ref: '/devices/{deviceId}/telemetry/latest',
  },
  async (event) => {
    const deviceId = event.params.deviceId;
    if (!event.data.after.exists()) {
      return;
    }

    const telemetry = event.data.after.val() as TelemetryLatestPayload | null;
    if (!telemetry) {
      return;
    }

    // Strict hardware-only guard: never alert on demo/simulated/malformed payloads.
    if (telemetry.sourceMode !== 'hardware_ble') {
      logger.debug('Skipping alarm check: non-hardware sourceMode', {
        deviceId,
        sourceMode: telemetry.sourceMode,
      });
      return;
    }

    if (telemetry.deviceId !== deviceId) {
      logger.warn('Skipping alarm check: deviceId mismatch', { deviceId, payloadDeviceId: telemetry.deviceId });
      return;
    }

    const soc = telemetry.socPercent;
    if (typeof soc !== 'number' || !Number.isFinite(soc) || soc < 0 || soc > 100) {
      logger.warn('Skipping alarm check: invalid SOC', { deviceId, soc });
      return;
    }

    const updatedAtMs = telemetry.updatedAt;
    const nowMs = Date.now();
    if (typeof updatedAtMs !== 'number' || !Number.isFinite(updatedAtMs)) {
      logger.warn('Skipping alarm check: missing numeric updatedAt', { deviceId });
      return;
    }

    const ageMs = nowMs - updatedAtMs;
    if (ageMs > TELEMETRY_FRESHNESS_MAX_AGE_MS || ageMs < -30_000) {
      logger.debug('Skipping alarm check: stale or skewed telemetry', { deviceId, ageMs });
      return;
    }

    const db = getDatabase();
    const deviceOwnerSnap = await db.ref(`devices/${deviceId}/ownerUid`).get();
    const authoritativeOwnerUid = deviceOwnerSnap.val();
    if (
      typeof authoritativeOwnerUid !== 'string' ||
      authoritativeOwnerUid.length === 0 ||
      telemetry.ownerUid !== authoritativeOwnerUid
    ) {
      logger.warn('Skipping alarm check: ownerUid verification failed', { deviceId });
      return;
    }

    // Load optional owner alarm configuration from RTDB (defaults to enabled 60% / re-arm > 62%).
    const configSnap = await db.ref(`devices/${deviceId}/alarms/lowBattery/config`).get();
    const config = (configSnap.val() ?? null) as AlarmConfigPayload | null;
    if (config && config.ownerUid && config.ownerUid !== authoritativeOwnerUid) {
      logger.warn('Skipping alarm check: config ownerUid mismatch', { deviceId });
      return;
    }

    const enabled = typeof config?.enabled === 'boolean' ? config.enabled : true;
    const thresholdSoc = normalizeThreshold(config?.thresholdSoc);
    const rearmAboveSoc = normalizeRearm(config?.rearmAboveSoc, thresholdSoc);
    const soundEnabled = typeof config?.soundEnabled === 'boolean' ? config.soundEnabled : true;
    const vibrationEnabled = typeof config?.vibrationEnabled === 'boolean' ? config.vibrationEnabled : true;

    const stateRef = db.ref(`devices/${deviceId}/alarms/lowBattery/state`);

    // Case 1: SOC strictly above re-arm threshold -> re-arm alarm state for next discharge cycle.
    if (soc > rearmAboveSoc) {
      const rearmTx = await stateRef.transaction((current: AlarmStatePayload | null) => {
        if (!current || current.triggered !== true) {
          return undefined; // Abort: already armed or unset.
        }
        return {
          deviceId,
          ownerUid: authoritativeOwnerUid,
          triggered: false,
          lastEventId: current.lastEventId ?? '',
          lastTriggeredSoc: typeof current.lastTriggeredSoc === 'number' ? current.lastTriggeredSoc : 0,
          lastTriggeredAtMs: typeof current.lastTriggeredAtMs === 'number' ? current.lastTriggeredAtMs : 0,
          lastTriggeredSource: current.lastTriggeredSource ?? 'cloud_function',
          lastRearmedAtMs: nowMs,
          updatedAt: ServerValue.TIMESTAMP,
        } satisfies AlarmStatePayload;
      });
      if (rearmTx.committed) {
        logger.info('Low-battery alarm re-armed', { deviceId, soc, rearmAboveSoc });
      }
      return;
    }

    // Case 2: Alarm disabled or inside hysteresis band (threshold < soc <= rearmAboveSoc).
    if (!enabled || soc > thresholdSoc) {
      return;
    }

    // Case 3: SOC <= thresholdSoc -> atomically claim trigger episode to guarantee no duplicates.
    const eventId = `low_${deviceId}_${nowMs}_${Math.round(soc)}`;
    let claimedTrigger = false;

    const triggerTx = await stateRef.transaction((current: AlarmStatePayload | null) => {
      if (current && current.triggered === true) {
        return undefined; // Abort: already triggered by Android, Web, or an earlier frame.
      }
      claimedTrigger = true;
      return {
        deviceId,
        ownerUid: authoritativeOwnerUid,
        triggered: true,
        lastEventId: eventId,
        lastTriggeredSoc: soc,
        lastTriggeredAtMs: nowMs,
        lastTriggeredSource: 'cloud_function',
        lastRearmedAtMs: typeof current?.lastRearmedAtMs === 'number' ? current.lastRearmedAtMs : 0,
        updatedAt: ServerValue.TIMESTAMP,
      } satisfies AlarmStatePayload;
    });

    if (!triggerTx.committed || !claimedTrigger) {
      logger.debug('Low-battery alarm already claimed; skipping duplicate FCM dispatch', {
        deviceId,
        soc,
      });
      return;
    }

    // Load registered FCM tokens strictly matching the authoritative ownerUid.
    const tokensSnap = await db.ref(`devices/${deviceId}/alarms/lowBattery/fcmTokens`).get();
    if (!tokensSnap.exists()) {
      logger.info('Low-battery alarm triggered; no FCM tokens registered yet', { deviceId, soc });
      return;
    }

    const androidTokens: Array<{ tokenId: string; token: string }> = [];
    const webTokens: Array<{ tokenId: string; token: string }> = [];
    tokensSnap.forEach((child) => {
      const record = child.val() as FcmTokenRecord | null;
      if (
        child.key &&
        record &&
        record.ownerUid === authoritativeOwnerUid &&
        typeof record.token === 'string' &&
        record.token.length >= 16 &&
        record.token.length <= 512
      ) {
        const entry = { tokenId: child.key, token: record.token };
        if (record.platform === 'android') {
          androidTokens.push(entry);
        } else {
          webTokens.push(entry);
        }
      }
    });

    if (androidTokens.length === 0 && webTokens.length === 0) {
      logger.info('Low-battery alarm triggered; no authorized FCM tokens found', { deviceId, soc });
      return;
    }

    const roundedSoc = Number.isInteger(soc) ? `${soc}` : soc.toFixed(1);
    const voltageText =
      typeof telemetry.packVoltageV === 'number' && Number.isFinite(telemetry.packVoltageV)
        ? ` • ${telemetry.packVoltageV.toFixed(2)} V`
        : '';
    const title = 'GIGAPOWERBMS — Low Battery Alert';
    const body = `Battery SOC dropped to ${roundedSoc}% (threshold ${thresholdSoc}%)${voltageText}. Device: ${deviceId}.`;

    const baseData: Record<string, string> = {
      type: 'low_battery_alarm',
      eventId,
      deviceId,
      ownerUid: authoritativeOwnerUid,
      socPercent: String(soc),
      ...(typeof telemetry.packVoltageV === 'number' && Number.isFinite(telemetry.packVoltageV)
        ? { packVoltageV: telemetry.packVoltageV.toFixed(2) }
        : {}),
      thresholdSoc: String(thresholdSoc),
      rearmAboveSoc: String(rearmAboveSoc),
      soundEnabled: soundEnabled ? 'true' : 'false',
      vibrationEnabled: vibrationEnabled ? 'true' : 'false',
      title,
      body,
      timestampMs: String(nowMs),
    };

    const messaging = getMessaging();
    const staleDeletes: Promise<void>[] = [];
    let totalSuccess = 0;
    let totalFailure = 0;

    // 1. Android devices: high-priority DATA-ONLY message (NO top-level or android.notification block)
    // so Android invokes GigaPowerFcmService.onMessageReceived even when backgrounded or killed.
    if (androidTokens.length > 0) {
      const androidMessage: MulticastMessage = {
        tokens: androidTokens.map((entry) => entry.token),
        data: baseData,
        android: {
          priority: 'high',
          ttl: 3_600_000,
        },
      };
      const androidRes = await messaging.sendEachForMulticast(androidMessage);
      totalSuccess += androidRes.successCount;
      totalFailure += androidRes.failureCount;
      androidRes.responses.forEach((res, index) => {
        if (!res.success) {
          const code = res.error?.code;
          if (
            code === 'messaging/registration-token-not-registered' ||
            code === 'messaging/invalid-registration-token'
          ) {
            const entry = androidTokens[index];
            staleDeletes.push(
              db.ref(`devices/${deviceId}/alarms/lowBattery/fcmTokens/${entry.tokenId}`).remove()
            );
          }
        }
      });
    }

    // 2. Web/PWA devices: notification + webpush payload for Service Worker / browser push display.
    if (webTokens.length > 0) {
      const webMessage: MulticastMessage = {
        tokens: webTokens.map((entry) => entry.token),
        notification: {
          title,
          body,
        },
        data: baseData,
        webpush: {
          headers: {
            Urgency: 'high',
            TTL: '3600',
          },
          notification: {
            title,
            body,
            icon: '/pwa-192x192.png',
            badge: '/pwa-192x192.png',
            tag: `gigapowerbms-low-battery-${deviceId}`,
            renotify: true,
            requireInteraction: true,
            silent: !soundEnabled,
            ...(vibrationEnabled ? { vibrate: [300, 150, 300, 150, 500] } : {}),
          },
          fcmOptions: {
            link: '/',
          },
        },
      };
      const webRes = await messaging.sendEachForMulticast(webMessage);
      totalSuccess += webRes.successCount;
      totalFailure += webRes.failureCount;
      webRes.responses.forEach((res, index) => {
        if (!res.success) {
          const code = res.error?.code;
          if (
            code === 'messaging/registration-token-not-registered' ||
            code === 'messaging/invalid-registration-token'
          ) {
            const entry = webTokens[index];
            staleDeletes.push(
              db.ref(`devices/${deviceId}/alarms/lowBattery/fcmTokens/${entry.tokenId}`).remove()
            );
          }
        }
      });
    }

    logger.info('Low-battery FCM dispatch complete', {
      deviceId,
      soc,
      eventId,
      androidCount: androidTokens.length,
      webCount: webTokens.length,
      successCount: totalSuccess,
      failureCount: totalFailure,
    });

    if (staleDeletes.length > 0) {
      await Promise.all(staleDeletes);
      logger.info('Pruned stale FCM tokens', { deviceId, removed: staleDeletes.length });
    }
  }
);
