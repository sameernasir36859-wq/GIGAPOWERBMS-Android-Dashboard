import {
  buildJk02CommandFrame,
  decodeJk02DeviceInfoFrame,
  decodeJk02SettingsFrame,
  decodeJk02TelemetryFrame,
  formatHex,
  inferJk02ProtocolVariant,
  JK02_CMD,
  JK02_FRAME_TYPE,
  JK_BLE_CHAR_ALT_WRITE_UUID,
  JK_BLE_CHAR_NOTIFY_WRITE_UUID,
  JK_BLE_SERVICE_UUID,
  JkFrameAssembler,
  NORDIC_UART_SERVICE_UUID,
} from '../protocols/jkBmsProtocol';
import {
  BleConnectionState,
  BleDiagnosticLog,
  BleGattServiceInfo,
  BmsDeviceInfo,
  BmsTelemetry,
  JkAckResult,
  JkProtocolPreference,
  JkProtocolVariant,
  JkSettingsDecoded,
  LatencyMetrics,
} from '../types/bms';

// Minimal Web Bluetooth API ambient interfaces for strict TypeScript
interface WebBleCharacteristic extends EventTarget {
  uuid: string;
  properties: {
    broadcast: boolean;
    read: boolean;
    writeWithoutResponse: boolean;
    write: boolean;
    notify: boolean;
    indicate: boolean;
  };
  startNotifications(): Promise<WebBleCharacteristic>;
  writeValueWithResponse?(value: BufferSource): Promise<void>;
  writeValueWithoutResponse?(value: BufferSource): Promise<void>;
  writeValue?(value: BufferSource): Promise<void>;
  value?: DataView;
}

interface WebBleService {
  uuid: string;
  getCharacteristics(): Promise<WebBleCharacteristic[]>;
}

interface WebBleServer {
  connected: boolean;
  connect(): Promise<WebBleServer>;
  disconnect(): void;
  getPrimaryServices(): Promise<WebBleService[]>;
}

interface WebBleDevice extends EventTarget {
  id: string;
  name?: string;
  gatt?: WebBleServer;
}

interface WebBluetoothNavigator {
  bluetooth?: {
    getDevices?: () => Promise<WebBleDevice[]>;
    requestDevice(options: {
      filters?: Array<{ services?: string[]; namePrefix?: string }>;
      acceptAllDevices?: boolean;
      optionalServices?: string[];
    }): Promise<WebBleDevice>;
  };
}

export type TelemetryHealthStatus =
  | 'LIVE'
  | 'STALE'
  | 'RECONNECTING'
  | 'DISCONNECTED'
  | 'WAITING';

export const STALE_TELEMETRY_THRESHOLD_MS = 3500;
export const GATEWAY_STALE_TELEMETRY_THRESHOLD_MS = 8000;
export const MAX_BLE_RECONNECT_ATTEMPTS = 5;

export function computeReconnectDelayMs(
  attempt: number,
  baseMs = 500,
  maxMs = 15000
): number {
  const safeAttempt = Math.max(1, Math.floor(attempt));
  return Math.min(maxMs, baseMs * Math.pow(2, safeAttempt - 1));
}

export interface TelemetryHealthEvaluation {
  status: TelemetryHealthStatus;
  ageMs: number | null;
  ageSeconds: number | null;
  isLive: boolean;
}

export function computeEffectiveAgeMs(
  nowClientMs: number,
  packetTimestampMs: number,
  serverTimeOffsetMs = 0
): number {
  return Math.max(0, nowClientMs + serverTimeOffsetMs - packetTimestampMs);
}

export function evaluateTelemetryHealth(params: {
  sourceMode?: 'hardware_ble';
  transport?: 'local_ble' | 'firebase_gateway';
  connectionState: BleConnectionState;
  hasTelemetry: boolean;
  lastPacketWallMs: number | null;
  gatewayOnline?: boolean | null;
  gatewayBleState?: string | null;
  gatewayStatusUpdatedAtMs?: number | null;
  nowMs?: number;
  serverTimeOffsetMs?: number;
  staleThresholdMs?: number;
}): TelemetryHealthEvaluation {
  const now = params.nowMs ?? Date.now();
  const transport = params.transport ?? 'local_ble';
  const threshold =
    params.staleThresholdMs ??
    (transport === 'firebase_gateway'
      ? GATEWAY_STALE_TELEMETRY_THRESHOLD_MS
      : STALE_TELEMETRY_THRESHOLD_MS);
  const ageMs =
    params.lastPacketWallMs !== null
      ? computeEffectiveAgeMs(now, params.lastPacketWallMs, params.serverTimeOffsetMs ?? 0)
      : null;
  const ageSeconds = ageMs !== null ? Math.round((ageMs / 1000) * 10) / 10 : null;

  if (transport === 'firebase_gateway') {
    const normalizedGwBle = (params.gatewayBleState ?? '').trim().toLowerCase();
    const gwReportsDisconnected =
      params.gatewayOnline === false ||
      normalizedGwBle === 'disconnected' ||
      normalizedGwBle === 'error';
    const strictlyNewerFreshHardwareTelemetry =
      params.sourceMode === 'hardware_ble' &&
      params.hasTelemetry &&
      params.lastPacketWallMs !== null &&
      ageMs !== null &&
      ageMs <= threshold &&
      typeof params.gatewayStatusUpdatedAtMs === 'number' &&
      Number.isFinite(params.gatewayStatusUpdatedAtMs) &&
      params.lastPacketWallMs > params.gatewayStatusUpdatedAtMs + 2000;

    if (gwReportsDisconnected && !strictlyNewerFreshHardwareTelemetry) {
      return { status: 'DISCONNECTED', ageMs, ageSeconds, isLive: false };
    }
    if (!params.hasTelemetry || ageMs === null) {
      return { status: 'WAITING', ageMs: null, ageSeconds: null, isLive: false };
    }
    if (ageMs > threshold) {
      return { status: 'STALE', ageMs, ageSeconds, isLive: false };
    }
    return { status: 'LIVE', ageMs, ageSeconds, isLive: true };
  }

  if (params.connectionState === 'reconnecting') {
    return { status: 'RECONNECTING', ageMs, ageSeconds, isLive: false };
  }
  if (params.connectionState !== 'connected_verified') {
    return { status: 'DISCONNECTED', ageMs, ageSeconds, isLive: false };
  }
  if (!params.hasTelemetry || ageMs === null) {
    return { status: 'WAITING', ageMs: null, ageSeconds: null, isLive: false };
  }
  if (ageMs > threshold) {
    return { status: 'STALE', ageMs, ageSeconds, isLive: false };
  }
  return { status: 'LIVE', ageMs, ageSeconds, isLive: true };
}

export interface BleReconnectStatus {
  attempt: number;
  maxAttempts: number;
  nextRetryMs: number | null;
  isRetrying: boolean;
}

export interface BleClientCallbacks {
  onStateChange: (state: BleConnectionState) => void;
  onServicesDiscovered: (services: BleGattServiceInfo[]) => void;
  onTelemetry: (telemetry: BmsTelemetry, latency: LatencyMetrics) => void;
  onDeviceInfo: (info: Partial<BmsDeviceInfo>) => void;
  onSettings: (settings: JkSettingsDecoded) => void;
  onLog: (log: BleDiagnosticLog) => void;
  onReconnectStatus?: (status: BleReconnectStatus) => void;
}

export interface BleWriteResult {
  ok: boolean;
  status: 'verified_readback' | 'acknowledged' | 'sent_to_bms' | 'rejected' | 'failed_offline' | 'expired';
  ack?: JkAckResult;
  settings?: JkSettingsDecoded;
  deviceInfo?: Partial<BmsDeviceInfo>;
  message: string;
}

export interface WebBleChannelPlan {
  serviceUuid: string;
  rxCharUuid: string;
  txCharUuid: string;
  preferWriteWithoutResponse: boolean;
  reason: string;
}

/**
 * Deterministic GATT channel resolver for Web Bluetooth.
 * Uses FFE1 for both RX and TX when FFE1 supports notify/indicate AND write/writeWithoutResponse,
 * preventing blind FFE2 selection from hitting AT-command ports (41 54 0D 0A).
 */
export function resolveWebBleChannels(services: BleGattServiceInfo[]): WebBleChannelPlan | null {
  if (services.length === 0) return null;

  const hasNotify = (props: string[]) => props.includes('notify') || props.includes('indicate');
  const hasWrite = (props: string[]) =>
    props.includes('writeWithoutResponse') || props.includes('write');

  const ffe0 = services.find((s) => s.uuid.toLowerCase() === JK_BLE_SERVICE_UUID);
  if (ffe0) {
    const ffe1 = ffe0.characteristics.find(
      (c) => c.uuid.toLowerCase() === JK_BLE_CHAR_NOTIFY_WRITE_UUID
    );
    const ffe2 = ffe0.characteristics.find(
      (c) => c.uuid.toLowerCase() === JK_BLE_CHAR_ALT_WRITE_UUID
    );
    const rx =
      ffe1 && hasNotify(ffe1.properties)
        ? ffe1
        : ffe0.characteristics.find((c) => hasNotify(c.properties));

    if (rx) {
      let tx = rx;
      let reason = `Selected ${rx.uuid} for both RX and TX (${rx.properties.join('+')}).`;
      if (!hasWrite(rx.properties)) {
        if (ffe2 && hasWrite(ffe2.properties)) {
          tx = ffe2;
          reason = `FFE1 is notify-only; selected FFE2 (${ffe2.properties.join('+')}) for TX.`;
        } else {
          const altTx = ffe0.characteristics.find((c) => hasWrite(c.properties));
          if (altTx) {
            tx = altTx;
            reason = `Selected ${altTx.uuid} in FFE0 for TX.`;
          }
        }
      }
      return {
        serviceUuid: ffe0.uuid,
        rxCharUuid: rx.uuid,
        txCharUuid: tx.uuid,
        preferWriteWithoutResponse: tx.properties.includes('writeWithoutResponse'),
        reason,
      };
    }
  }

  const nus = services.find((s) => s.uuid.toLowerCase() === NORDIC_UART_SERVICE_UUID);
  if (nus) {
    const rx = nus.characteristics.find((c) => hasNotify(c.properties));
    const tx = nus.characteristics.find((c) => hasWrite(c.properties));
    if (rx && tx) {
      return {
        serviceUuid: nus.uuid,
        rxCharUuid: rx.uuid,
        txCharUuid: tx.uuid,
        preferWriteWithoutResponse: tx.properties.includes('writeWithoutResponse'),
        reason: `Resolved Nordic UART Service RX=${rx.uuid}, TX=${tx.uuid}.`,
      };
    }
  }

  for (const svc of services) {
    const rx = svc.characteristics.find((c) => hasNotify(c.properties));
    if (!rx) continue;
    const tx = hasWrite(rx.properties)
      ? rx
      : svc.characteristics.find((c) => hasWrite(c.properties));
    if (tx) {
      return {
        serviceUuid: svc.uuid,
        rxCharUuid: rx.uuid,
        txCharUuid: tx.uuid,
        preferWriteWithoutResponse: tx.properties.includes('writeWithoutResponse'),
        reason: `Fallback GATT match on service ${svc.uuid} (RX=${rx.uuid}, TX=${tx.uuid}).`,
      };
    }
  }

  return null;
}

export function isAtAsciiPayload(bytes: Uint8Array): boolean {
  if (bytes.length < 2) return false;
  let ascii = '';
  for (let i = 0; i < bytes.length; i++) {
    ascii += String.fromCharCode(bytes[i]);
  }
  return ascii.includes('AT\r') || ascii.includes('AT\n') || ascii.startsWith('AT+');
}

export class WebBleJkClient {
  private device: WebBleDevice | null = null;
  private notifyChar: WebBleCharacteristic | null = null;
  private writeChar: WebBleCharacteristic | null = null;
  private assembler = new JkFrameAssembler();
  private commandQueue: Promise<void> = Promise.resolve();
  private registerOpQueue: Promise<void> = Promise.resolve();
  private pendingCommands = 0;
  private lastRequestSentAtMs: number | null = null;
  private lastRawChunkAtMs: number | null = null;
  private lastValidAnyFrameAtMs: number | null = null;
  private lastFrameReceivedAtMs: number | null = null;
  private awaitingRequestedTelemetry = false;
  private autoStreamDetected = false;
  private packetSeq = 0;
  private watchdogTimer: number | null = null;
  private reconnectTimer: number | null = null;
  private reconnectAttempt = 0;
  private userRequestedDisconnect = false;
  private callbacks: BleClientCallbacks;
  private lastTelemetry: BmsTelemetry | null = null;
  private lastSettingsBalancerOn: boolean | null = null;

  private protocolPreference: JkProtocolPreference = 'auto';
  private detectedProtocolVariant: JkProtocolVariant = 'JK02_32S';

  private ackWaiters: Array<(ack: JkAckResult) => void> = [];
  private settingsWaiters: Array<(settings: JkSettingsDecoded) => void> = [];
  private deviceInfoWaiters: Array<(info: Partial<BmsDeviceInfo>) => void> = [];

  constructor(callbacks: BleClientCallbacks) {
    this.callbacks = callbacks;
  }

  public static isSupported(): boolean {
    const nav = navigator as unknown as WebBluetoothNavigator;
    return typeof nav !== 'undefined' && typeof nav.bluetooth !== 'undefined';
  }

  public isConnected(): boolean {
    return Boolean(this.device?.gatt?.connected);
  }

  public setProtocolPreference(pref: JkProtocolPreference): void {
    this.protocolPreference = pref;
    this.emitLog(
      'info',
      'decode',
      `JK02 protocol layout set to ${pref === 'auto' ? `Auto (active: ${this.detectedProtocolVariant})` : pref}`
    );
  }

  public getActiveProtocolVariant(): JkProtocolVariant {
    return this.protocolPreference === 'auto' ? this.detectedProtocolVariant : this.protocolPreference;
  }

  private emitLog(
    level: BleDiagnosticLog['level'],
    stage: BleDiagnosticLog['stage'],
    message: string,
    hexPayload?: string
  ): void {
    this.callbacks.onLog({
      id: `${Date.now()}-${Math.random().toString(36).slice(2, 7)}`,
      timestampIso: new Date().toISOString(),
      level,
      stage,
      message,
      hexPayload,
    });
  }

  public async scanAndConnect(): Promise<void> {
    if (!WebBleJkClient.isSupported()) {
      this.callbacks.onStateChange('error');
      this.emitLog(
        'error',
        'discovery',
        'Web Bluetooth API is unavailable in this browser/iframe. Use Android Chrome, Desktop Chrome/Edge, or the native Android APK.'
      );
      return;
    }

    try {
      this.callbacks.onStateChange('scanning');
      this.emitLog('info', 'discovery', 'Opening Bluetooth LE device picker for JK BMS...');

      const nav = navigator as unknown as WebBluetoothNavigator;
      const device = await nav.bluetooth!.requestDevice({
        acceptAllDevices: true,
        optionalServices: [JK_BLE_SERVICE_UUID, NORDIC_UART_SERVICE_UUID],
      });

      this.userRequestedDisconnect = false;
      this.clearReconnectTimer();
      this.reconnectAttempt = 0;
      this.emitReconnectStatus(null, false);
      this.device = device;
      try {
        localStorage.setItem('sw_last_ble_device_id', device.id);
      } catch {
        // Ignore storage quota errors
      }
      device.removeEventListener('gattserverdisconnected', this.handleDisconnect);
      device.addEventListener('gattserverdisconnected', this.handleDisconnect);

      this.emitLog(
        'info',
        'discovery',
        `Selected BLE device: ${device.name || 'Unnamed'} (WebBLE ID: ${device.id})`
      );

      await this.connectGatt(device);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (msg.toLowerCase().includes('cancel')) {
        this.callbacks.onStateChange('disconnected');
        this.emitLog('warn', 'discovery', 'Bluetooth device selection cancelled by user.');
      } else {
        this.callbacks.onStateChange('error');
        this.emitLog('error', 'discovery', `BLE scan/connect error: ${msg}`);
      }
    }
  }

  /**
   * Attempts non-intrusive reconnection to a previously authorized Web Bluetooth JK BMS device
   * (via navigator.bluetooth.getDevices) without switching to demo mode on failure.
   */
  public async tryAutoReconnect(): Promise<boolean> {
    if (!WebBleJkClient.isSupported() || this.isConnected()) {
      return this.isConnected();
    }
    const nav = navigator as unknown as WebBluetoothNavigator;
    if (!nav.bluetooth?.getDevices) {
      return false;
    }

    try {
      const granted = await nav.bluetooth.getDevices();
      if (!granted || granted.length === 0) return false;

      let preferredId: string | null = null;
      try {
        preferredId = localStorage.getItem('sw_last_ble_device_id');
      } catch {
        preferredId = null;
      }

      const target =
        (preferredId ? granted.find((d) => d.id === preferredId) : undefined) ?? granted[0];
      if (!target) return false;

      this.emitLog(
        'info',
        'reconnect',
        `Restoring authorized BLE device ${target.name || target.id}...`
      );
      this.device = target;
      target.removeEventListener('gattserverdisconnected', this.handleDisconnect);
      target.addEventListener('gattserverdisconnected', this.handleDisconnect);
      await this.connectGatt(target);
      return true;
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      this.emitLog(
        'warn',
        'reconnect',
        `Previously paired BLE device not yet reachable (${msg}). Ready for Scan BLE Device.`
      );
      this.callbacks.onStateChange('disconnected');
      return false;
    }
  }

  private async connectGatt(device: WebBleDevice): Promise<void> {
    if (!device.gatt) {
      throw new Error('Selected BLE device has no GATT server.');
    }

    this.callbacks.onStateChange('connecting');
    const server = await device.gatt.connect();
    this.callbacks.onStateChange('discovering_gatt');
    this.emitLog('info', 'gatt', 'GATT server connected. Discovering primary services...');

    const services = await server.getPrimaryServices();
    const discovered: BleGattServiceInfo[] = [];
    const charByKey = new Map<string, WebBleCharacteristic>();

    for (const svc of services) {
      const chars = await svc.getCharacteristics();
      discovered.push({
        uuid: svc.uuid,
        characteristics: chars.map((c) => {
          charByKey.set(`${svc.uuid.toLowerCase()}::${c.uuid.toLowerCase()}`, c);
          return {
            uuid: c.uuid,
            properties: Object.entries(c.properties)
              .filter(([, enabled]) => enabled)
              .map(([prop]) => prop),
          };
        }),
      });
    }

    this.callbacks.onServicesDiscovered(discovered);

    const plan = resolveWebBleChannels(discovered);
    const foundNotify = plan
      ? charByKey.get(`${plan.serviceUuid.toLowerCase()}::${plan.rxCharUuid.toLowerCase()}`) ?? null
      : null;
    const foundWrite = plan
      ? charByKey.get(`${plan.serviceUuid.toLowerCase()}::${plan.txCharUuid.toLowerCase()}`) ?? null
      : null;

    if (!plan || !foundNotify) {
      this.callbacks.onStateChange('connected_discovery_only');
      this.emitLog(
        'warn',
        'gatt',
        `Discovered ${discovered.length} GATT services, but no notify characteristic matched JK02 (0xFFE1). Protocol Discovery Mode active.`
      );
      return;
    }

    this.notifyChar = foundNotify;
    this.writeChar = foundWrite ?? foundNotify;
    this.assembler.reset();
    this.autoStreamDetected = false;
    this.awaitingRequestedTelemetry = false;
    this.lastRawChunkAtMs = null;
    this.lastValidAnyFrameAtMs = null;
    this.lastFrameReceivedAtMs = null;

    foundNotify.addEventListener('characteristicvaluechanged', this.handleNotification);
    await foundNotify.startNotifications();

    this.emitLog(
      'info',
      'gatt',
      `Subscribed RX=${foundNotify.uuid} · TX=${this.writeChar.uuid} (${plan.preferWriteWithoutResponse ? 'writeWithoutResponse' : 'writeWithResponse'}). ${plan.reason}`
    );

    this.clearReconnectTimer();
    this.reconnectAttempt = 0;
    this.emitReconnectStatus(null, false);
    this.callbacks.onStateChange('connected_verified');

    // Request 0x97 Device Info first so firmware version sets JK02_24S vs JK02_32S before 0x96 Settings/Cells arrive
    await this.enqueueCommand(buildJk02CommandFrame(JK02_CMD.REQUEST_DEVICE_INFO), 'Request Device Info (0x97)');
    await new Promise((r) => window.setTimeout(r, 250));
    this.requestCellTelemetry();

    if (this.watchdogTimer !== null) {
      window.clearInterval(this.watchdogTimer);
    }
    // Non-disruptive stall recovery: never interrupt active 300B packet assembly
    this.watchdogTimer = window.setInterval(() => {
      if (!this.device?.gatt?.connected || this.pendingCommands > 0) return;
      const now = performance.now();
      const sinceRawMs = this.lastRawChunkAtMs === null ? 9999 : now - this.lastRawChunkAtMs;
      if (sinceRawMs < 1200) return;
      const sinceReqMs = this.lastRequestSentAtMs === null ? 9999 : now - this.lastRequestSentAtMs;
      if (sinceReqMs < 2000) return;
      const sinceAnyMs = this.lastValidAnyFrameAtMs === null ? 9999 : now - this.lastValidAnyFrameAtMs;
      const sinceLastMs = this.lastFrameReceivedAtMs === null ? 9999 : now - this.lastFrameReceivedAtMs;
      if (sinceLastMs >= 2400 && sinceAnyMs >= 2400) {
        this.autoStreamDetected = false;
        this.requestCellTelemetry();
      }
    }, 300);
  }

  public async requestSettingsAndDeviceInfo(): Promise<void> {
    if (!this.device?.gatt?.connected) return;
    await this.enqueueCommand(buildJk02CommandFrame(JK02_CMD.REQUEST_DEVICE_INFO), 'Refresh Device Info (0x97)');
    await this.enqueueCommand(buildJk02CommandFrame(JK02_CMD.REQUEST_SETTINGS), 'Retrieve Settings & Stream (0x96)');
  }

  private requestCellTelemetry(): void {
    this.awaitingRequestedTelemetry = true;
    void this.enqueueCommand(
      buildJk02CommandFrame(JK02_CMD.REQUEST_CELL_INFO),
      'Request Settings/Telemetry (0x96)'
    );
  }

  private handleNotification = (event: Event): void => {
    const target = event.target as WebBleCharacteristic;
    const value = target.value;
    if (!value) return;

    const rxMonoMs = performance.now();
    this.lastRawChunkAtMs = rxMonoMs;
    const rxWallIso = new Date().toISOString();
    const bytes = new Uint8Array(value.buffer, value.byteOffset, value.byteLength);
    this.emitLog('rx_hex', 'framing', `RX ${bytes.length}B`, formatHex(bytes));
    if (isAtAsciiPayload(bytes)) {
      this.emitLog(
        'error',
        'framing',
        `Detected ASCII AT payload (${formatHex(bytes)}) instead of JK02 binary frame (55 AA EB 90). Verify TX/RX characteristic selection (${this.writeChar?.uuid ?? 'unknown'}).`,
        formatHex(bytes)
      );
    }

    const packets = this.assembler.pushChunkWithAcks(bytes);
    for (const pkt of packets) {
      if (pkt.kind === 'ack') {
        this.lastValidAnyFrameAtMs = rxMonoMs;
        const ack = pkt.ack;
        this.emitLog(
          ack.accepted ? 'info' : 'warn',
          'write',
          `BMS 0xC8 ACK status=0x${ack.statusByte.toString(16).padStart(2, '0').toUpperCase()} (${
            ack.accepted ? 'ACCEPTED' : 'REJECTED'
          })`
        );
        const waiters = this.ackWaiters.splice(0, this.ackWaiters.length);
        for (const resolve of waiters) resolve(ack);
        continue;
      }

      const frame = pkt.frame;
      const decodeStartMs = performance.now();
      const frameType = frame[4];

      try {
        if (frameType === JK02_FRAME_TYPE.DEVICE_INFO) {
          this.lastValidAnyFrameAtMs = rxMonoMs;
          const info = decodeJk02DeviceInfoFrame(frame);
          if (info.softwareVersion) {
            this.detectedProtocolVariant = inferJk02ProtocolVariant(info.softwareVersion);
          }
          const enriched: Partial<BmsDeviceInfo> = {
            ...info,
            deviceId: this.device?.id || info.serialNumber || 'BLE-JK-BMS',
          };
          this.callbacks.onDeviceInfo(enriched);
          const waiters = this.deviceInfoWaiters.splice(0, this.deviceInfoWaiters.length);
          for (const resolve of waiters) resolve(enriched);

          this.emitLog(
            'info',
            'decode',
            `Verified 0x03 Device Info: ${info.vendorId} HW:${info.hardwareVersion} SW:${info.softwareVersion} (${this.getActiveProtocolVariant()}) UART1:${info.uart1Protocol}`
          );
        } else if (frameType === JK02_FRAME_TYPE.SETTINGS) {
          this.lastValidAnyFrameAtMs = rxMonoMs;
          const variant = this.getActiveProtocolVariant();
          const settings = decodeJk02SettingsFrame(frame, variant);
          this.lastSettingsBalancerOn = settings.balancerSwitchOn;
          this.callbacks.onSettings(settings);
          const waiters = this.settingsWaiters.splice(0, this.settingsWaiters.length);
          for (const resolve of waiters) resolve(settings);

          this.emitLog(
            'info',
            'decode',
            `Verified 0x01 Settings (${variant}): ${settings.cellCount}S · ${settings.nominalCapacityAh}Ah · OVP ${settings.cellOvpV}V · UVP ${settings.cellUvpV}V`
          );
        } else if (frameType === JK02_FRAME_TYPE.CELL_INFO) {
          this.lastValidAnyFrameAtMs = rxMonoMs;
          const variant = this.getActiveProtocolVariant();
          const decoded = decodeJk02TelemetryFrame(
            frame,
            this.device?.id || 'BLE-JK-BMS',
            this.lastTelemetry?.cells,
            variant
          );
          const decodeEndMs = performance.now();
          const acqMs =
            this.lastRequestSentAtMs !== null
              ? Math.max(1, Math.round((rxMonoMs - this.lastRequestSentAtMs) * 10) / 10)
              : null;
          const hz =
            this.lastFrameReceivedAtMs !== null
              ? Math.round((1000 / Math.max(20, rxMonoMs - this.lastFrameReceivedAtMs)) * 10) / 10
              : 0;
          this.lastFrameReceivedAtMs = rxMonoMs;
          this.packetSeq += 1;

          // If an unsolicited 0x02 frame arrives without a preceding 0x96 poll, BMS is auto-streaming
          if (!this.awaitingRequestedTelemetry) {
            this.autoStreamDetected = true;
          }
          this.awaitingRequestedTelemetry = false;

          const telemetry: BmsTelemetry = {
            ...decoded,
            balancerEnabled:
              decoded.balancerEnabled || Boolean(this.lastSettingsBalancerOn),
            sourceMode: 'hardware_ble',
            timestampIso: rxWallIso,
          };
          this.lastTelemetry = telemetry;

          const decodeMs = Math.round((decodeEndMs - decodeStartMs) * 100) / 100;
          this.callbacks.onTelemetry(telemetry, {
            bleAcquisitionMs: acqMs,
            bleDecodingMs: decodeMs,
            cloudUploadMs: null,
            cloudAckMs: null,
            deliveryTransport: 'local_ble',
            bleRxTimestampIso: rxWallIso,
            renderLatencyMs: null,
            totalPipelineMs: acqMs !== null ? Math.round((acqMs + decodeMs) * 10) / 10 : decodeMs,
            samplingHz: hz,
            packetSequence: this.packetSeq,
            lastUpdatedIso: telemetry.timestampIso,
            lastMonotonicMs: rxMonoMs,
          });
        } else {
          this.emitLog(
            'info',
            'decode',
            `Received verified JK02 frame type 0x${frameType.toString(16).padStart(2, '0')}`
          );
        }
      } catch (err) {
        this.emitLog(
          'error',
          'checksum',
          err instanceof Error ? err.message : 'Frame decode failure'
        );
      }
    }
  };

  private waitForAck(timeoutMs = 1200): Promise<JkAckResult | null> {
    return new Promise((resolve) => {
      let settled = false;
      const timer = window.setTimeout(() => {
        if (settled) return;
        settled = true;
        const idx = this.ackWaiters.indexOf(handler);
        if (idx >= 0) this.ackWaiters.splice(idx, 1);
        resolve(null);
      }, timeoutMs);

      const handler = (ack: JkAckResult) => {
        if (settled) return;
        settled = true;
        window.clearTimeout(timer);
        resolve(ack);
      };
      this.ackWaiters.push(handler);
    });
  }

  private waitForSettingsFrame(timeoutMs = 1800): Promise<JkSettingsDecoded | null> {
    return new Promise((resolve) => {
      let settled = false;
      const timer = window.setTimeout(() => {
        if (settled) return;
        settled = true;
        const idx = this.settingsWaiters.indexOf(handler);
        if (idx >= 0) this.settingsWaiters.splice(idx, 1);
        resolve(null);
      }, timeoutMs);

      const handler = (settings: JkSettingsDecoded) => {
        if (settled) return;
        settled = true;
        window.clearTimeout(timer);
        resolve(settings);
      };
      this.settingsWaiters.push(handler);
    });
  }

  private waitForDeviceInfoFrame(timeoutMs = 1800): Promise<Partial<BmsDeviceInfo> | null> {
    return new Promise((resolve) => {
      let settled = false;
      const timer = window.setTimeout(() => {
        if (settled) return;
        settled = true;
        const idx = this.deviceInfoWaiters.indexOf(handler);
        if (idx >= 0) this.deviceInfoWaiters.splice(idx, 1);
        resolve(null);
      }, timeoutMs);

      const handler = (info: Partial<BmsDeviceInfo>) => {
        if (settled) return;
        settled = true;
        window.clearTimeout(timer);
        resolve(info);
      };
      this.deviceInfoWaiters.push(handler);
    });
  }

  public enqueueCommand(frame: Uint8Array, label: string): Promise<boolean> {
    this.pendingCommands += 1;
    let succeeded = false;
    const job = this.commandQueue
      .then(async () => {
        if (!this.writeChar || !this.device?.gatt?.connected) {
          throw new Error('Cannot send BLE command: GATT server not connected.');
        }
        this.lastRequestSentAtMs = performance.now();
        this.emitLog('tx_hex', 'write', `TX ${label}`, formatHex(frame));
        const buffer = new Uint8Array(frame).buffer;
        if (this.writeChar.properties.writeWithoutResponse && this.writeChar.writeValueWithoutResponse) {
          await this.writeChar.writeValueWithoutResponse(buffer);
        } else if (this.writeChar.properties.write && this.writeChar.writeValueWithResponse) {
          await this.writeChar.writeValueWithResponse(buffer);
        } else if (this.writeChar.writeValueWithoutResponse) {
          await this.writeChar.writeValueWithoutResponse(buffer);
        } else if (this.writeChar.writeValueWithResponse) {
          await this.writeChar.writeValueWithResponse(buffer);
        } else if (this.writeChar.writeValue) {
          await this.writeChar.writeValue(buffer);
        } else {
          throw new Error('Write characteristic supports neither writeWithResponse nor writeWithoutResponse.');
        }
        succeeded = true;
      })
      .catch((err) => {
        this.emitLog(
          'error',
          'write',
          err instanceof Error ? err.message : 'BLE write error'
        );
      })
      .finally(() => {
        this.pendingCommands = Math.max(0, this.pendingCommands - 1);
      });

    this.commandQueue = job.then(() => undefined);
    return job.then(() => succeeded);
  }

  /**
   * Executes a register write with proper payload length, awaits 20B 0xC8 ACK,
   * waits for JK BMS EEPROM commit settle, and triggers real 0x96 (Settings)
   * or 0x97 (Device Info) readback verification.
   */
  public writeAndVerifyRegister(options: {
    registerHex: string;
    dataLength?: number;
    scaledValue?: number;
    label: string;
    verifySource?: 'settings' | 'device_info' | 'telemetry' | 'ack_only';
    verifyMatcher?: (data: {
      settings?: JkSettingsDecoded;
      deviceInfo?: Partial<BmsDeviceInfo>;
      telemetry?: BmsTelemetry | null;
    }) => boolean;
  }): Promise<BleWriteResult> {
    const run = this.registerOpQueue.then(() => this.executeWriteAndVerifyRegister(options));
    this.registerOpQueue = run.then(
      () => undefined,
      () => undefined
    );
    return run;
  }

  private async executeWriteAndVerifyRegister(options: {
    registerHex: string;
    dataLength?: number;
    scaledValue?: number;
    label: string;
    verifySource?: 'settings' | 'device_info' | 'telemetry' | 'ack_only';
    verifyMatcher?: (data: {
      settings?: JkSettingsDecoded;
      deviceInfo?: Partial<BmsDeviceInfo>;
      telemetry?: BmsTelemetry | null;
    }) => boolean;
  }): Promise<BleWriteResult> {
    if (!this.device?.gatt?.connected) {
      return {
        ok: false,
        status: 'failed_offline',
        message: 'BLE GATT server is not connected.',
      };
    }

    const reg = parseInt(options.registerHex, 16);
    if (Number.isNaN(reg) || reg === 0) {
      return {
        ok: false,
        status: 'rejected',
        message: `Invalid or unsupported register ${options.registerHex}.`,
      };
    }

    const ackPromise = this.waitForAck(1200);
    const frame = buildJk02CommandFrame(
      reg,
      options.dataLength ?? 4,
      Math.round(options.scaledValue ?? 0)
    );
    const sent = await this.enqueueCommand(
      frame,
      `Write ${options.label} (${options.registerHex}, len=${options.dataLength ?? 4}, val=${Math.round(options.scaledValue ?? 0)})`
    );

    if (!sent) {
      return {
        ok: false,
        status: 'failed_offline',
        message: `Failed to write ${options.label} over BLE GATT.`,
      };
    }

    const ack = await ackPromise;
    if (ack && ack.rejected) {
      return {
        ok: false,
        status: 'rejected',
        ack,
        message: `BMS firmware explicitly rejected ${options.label} (0xC8 status 0x00).`,
      };
    }

    const verifyMode = options.verifySource ?? 'settings';
    if (verifyMode === 'ack_only') {
      if (!this.device?.gatt?.connected) {
        return {
          ok: false,
          status: 'sent_to_bms',
          ack: ack ?? undefined,
          message: `BLE connection dropped after sending ${options.label}. Physical execution is NOT confirmed until BMS responds or reconnects.`,
        };
      }
      return {
        ok: Boolean(ack?.accepted),
        status: ack?.accepted ? 'acknowledged' : 'expired',
        ack: ack ?? undefined,
        message: ack?.accepted
          ? `${options.label} acknowledged by BMS (0xC8 OK); no read-back register exists for this command.`
          : `${options.label} transmitted, but no 0xC8 ACK received within 1200ms (timed out).`,
      };
    }

    // Wait for JK BMS internal flash/EEPROM commit to settle before requesting read-back
    await new Promise((r) => window.setTimeout(r, 220));
    if (!this.device?.gatt?.connected) {
      return {
        ok: false,
        status: 'failed_offline',
        ack: ack ?? undefined,
        message: `BLE disconnected before read-back verification for ${options.label}.`,
      };
    }

    if (verifyMode === 'device_info') {
      let info: Partial<BmsDeviceInfo> | null = null;
      for (let attempt = 1; attempt <= 2; attempt += 1) {
        const infoPromise = this.waitForDeviceInfoFrame(1300);
        await this.enqueueCommand(
          buildJk02CommandFrame(JK02_CMD.REQUEST_DEVICE_INFO),
          'Verify Device Info Readback (0x97)'
        );
        info = await infoPromise;
        if (info || !this.device?.gatt?.connected) break;
      }
      if (!info) {
        return {
          ok: false,
          status: this.device?.gatt?.connected ? 'expired' : 'failed_offline',
          ack: ack ?? undefined,
          message: this.device?.gatt?.connected
            ? `${options.label} sent, but 0x03 read-back verification timed out (2600ms).`
            : `BLE disconnected before 0x03 read-back completed for ${options.label}.`,
        };
      }
      if (options.verifyMatcher && !options.verifyMatcher({ deviceInfo: info, telemetry: this.lastTelemetry })) {
        return {
          ok: false,
          status: 'rejected',
          ack: ack ?? undefined,
          deviceInfo: info,
          message: `Read-back mismatch: 0x03 device info did not match requested ${options.label}.`,
        };
      }
      return {
        ok: true,
        status: 'verified_readback',
        ack: ack ?? undefined,
        deviceInfo: info,
        message: `${options.label} read-back matched locally from 0x03 device info (awaiting trusted gateway attestation for cloud verification).`,
      };
    }

    let settings: JkSettingsDecoded | null = null;
    for (let attempt = 1; attempt <= 2; attempt += 1) {
      const settingsPromise = this.waitForSettingsFrame(1300);
      await this.enqueueCommand(
        buildJk02CommandFrame(JK02_CMD.REQUEST_SETTINGS),
        'Verify Settings Readback (0x96 -> 0x01)'
      );
      settings = await settingsPromise;
      if (settings || !this.device?.gatt?.connected) break;
    }

    if (!settings) {
      return {
        ok: false,
        status: this.device?.gatt?.connected ? 'expired' : 'failed_offline',
        ack: ack ?? undefined,
        message: this.device?.gatt?.connected
          ? ack?.accepted
            ? `${options.label} acknowledged (0xC8 OK), but 0x01 settings read-back timed out (2600ms).`
            : `${options.label} sent, but neither 0xC8 ACK nor 0x01 read-back frame arrived (timed out).`
          : `BLE disconnected before 0x01 settings read-back arrived for ${options.label}.`,
      };
    }

    if (
      options.verifyMatcher &&
      !options.verifyMatcher({ settings, telemetry: this.lastTelemetry })
    ) {
      return {
        ok: false,
        status: 'rejected',
        ack: ack ?? undefined,
        settings,
        message: `Read-back mismatch: BMS reported a different value than requested for ${options.label}.`,
      };
    }

    return {
      ok: true,
      status: 'verified_readback',
      ack: ack ?? undefined,
      settings,
      message: `${options.label} read-back matched locally from 0x01 settings (awaiting trusted gateway attestation for cloud verification).`,
    };
  }

  public async writeRegister(registerHex: string, scaledValue: number, label: string): Promise<boolean> {
    const res = await this.writeAndVerifyRegister({
      registerHex,
      dataLength: 4,
      scaledValue,
      label,
      verifySource: 'settings',
    });
    return res.ok;
  }

  private clearReconnectTimer(): void {
    if (this.reconnectTimer !== null) {
      window.clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }

  private emitReconnectStatus(nextRetryMs: number | null, isRetrying: boolean): void {
    this.callbacks.onReconnectStatus?.({
      attempt: this.reconnectAttempt,
      maxAttempts: MAX_BLE_RECONNECT_ATTEMPTS,
      nextRetryMs,
      isRetrying,
    });
  }

  public getReconnectStatus(): BleReconnectStatus {
    return {
      attempt: this.reconnectAttempt,
      maxAttempts: MAX_BLE_RECONNECT_ATTEMPTS,
      nextRetryMs:
        this.reconnectTimer !== null ? computeReconnectDelayMs(this.reconnectAttempt) : null,
      isRetrying: this.reconnectTimer !== null,
    };
  }

  private scheduleReconnect(): void {
    if (this.userRequestedDisconnect || !this.device) {
      this.emitReconnectStatus(null, false);
      this.callbacks.onStateChange('disconnected');
      return;
    }

    if (this.reconnectAttempt >= MAX_BLE_RECONNECT_ATTEMPTS) {
      this.clearReconnectTimer();
      this.emitReconnectStatus(null, false);
      this.emitLog(
        'error',
        'reconnect',
        `Stopped auto-reconnect after ${MAX_BLE_RECONNECT_ATTEMPTS} failed attempts. Use Reconnect BLE or Scan BLE Device to retry.`
      );
      this.callbacks.onStateChange('disconnected');
      return;
    }

    this.reconnectAttempt += 1;
    const delayMs = computeReconnectDelayMs(this.reconnectAttempt);
    this.callbacks.onStateChange('reconnecting');
    this.emitReconnectStatus(delayMs, true);
    this.emitLog(
      'warn',
      'reconnect',
      `Unexpected BLE disconnect. Retry ${this.reconnectAttempt}/${MAX_BLE_RECONNECT_ATTEMPTS} in ${delayMs}ms...`
    );

    this.clearReconnectTimer();
    this.reconnectTimer = window.setTimeout(() => {
      this.reconnectTimer = null;
      void this.attemptReconnectNow();
    }, delayMs);
  }

  private async attemptReconnectNow(): Promise<boolean> {
    if (this.userRequestedDisconnect) {
      this.emitReconnectStatus(null, false);
      this.callbacks.onStateChange('disconnected');
      return false;
    }

    const target = this.device;
    if (!target) {
      return this.tryAutoReconnect();
    }

    if (this.isConnected()) {
      this.reconnectAttempt = 0;
      this.emitReconnectStatus(null, false);
      return true;
    }

    try {
      await this.connectGatt(target);
      return this.isConnected();
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      const lower = msg.toLowerCase();
      if (lower.includes('permission') || lower.includes('notallowederror') || lower.includes('security')) {
        this.clearReconnectTimer();
        this.emitReconnectStatus(null, false);
        this.emitLog(
          'error',
          'reconnect',
          `Browser Bluetooth permission blocked automatic reconnect (${msg}). Click Scan BLE Device to re-authorize.`
        );
        this.callbacks.onStateChange('error');
        return false;
      }
      this.emitLog('warn', 'reconnect', `Reconnect attempt ${this.reconnectAttempt} failed: ${msg}`);
      this.scheduleReconnect();
      return false;
    }
  }

  public async manualReconnect(): Promise<boolean> {
    if (!WebBleJkClient.isSupported()) {
      this.callbacks.onStateChange('error');
      this.emitLog(
        'error',
        'reconnect',
        'Web Bluetooth API is unavailable in this browser. Open in Chrome/Edge or use the Android APK.'
      );
      return false;
    }
    this.userRequestedDisconnect = false;
    this.clearReconnectTimer();
    this.reconnectAttempt = 0;
    this.emitReconnectStatus(null, true);

    if (this.device) {
      this.callbacks.onStateChange('reconnecting');
      const ok = await this.attemptReconnectNow();
      return ok;
    }
    const restored = await this.tryAutoReconnect();
    if (!restored) {
      this.emitReconnectStatus(null, false);
      this.callbacks.onStateChange('disconnected');
    }
    return restored;
  }

  private handleDisconnect = (): void => {
    if (this.watchdogTimer !== null) {
      window.clearInterval(this.watchdogTimer);
      this.watchdogTimer = null;
    }
    if (this.userRequestedDisconnect) {
      this.emitLog('info', 'reconnect', 'BLE disconnected by user.');
      this.emitReconnectStatus(null, false);
      this.callbacks.onStateChange('disconnected');
      return;
    }
    this.emitLog('warn', 'reconnect', 'Physical BLE GATT link dropped unexpectedly.');
    this.scheduleReconnect();
  };

  public disconnect(): void {
    this.userRequestedDisconnect = true;
    this.clearReconnectTimer();
    this.reconnectAttempt = 0;
    this.emitReconnectStatus(null, false);
    if (this.watchdogTimer !== null) {
      window.clearInterval(this.watchdogTimer);
      this.watchdogTimer = null;
    }
    if (this.device) {
      this.device.removeEventListener('gattserverdisconnected', this.handleDisconnect);
      if (this.device.gatt?.connected) {
        this.device.gatt.disconnect();
      }
    }
    this.device = null;
    this.notifyChar = null;
    this.writeChar = null;
    this.callbacks.onStateChange('disconnected');
    this.emitLog('info', 'gatt', 'Disconnected from BLE device cleanly.');
  }
}
