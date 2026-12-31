import {
  BmsAlarms,
  BmsDeviceInfo,
  BmsTelemetry,
  CellReading,
  JkAckResult,
  JkProtocolVariant,
  JkSettingsDecoded,
} from '../types/bms';

/**
 * Standard JK BMS BLE GATT UUIDs.
 * Never invent proprietary UUIDs; when a device uses non-standard UUIDs,
 * Protocol Discovery Mode surfaces the actual discovered services/characteristics.
 */
export const JK_BLE_SERVICE_UUID = '0000ffe0-0000-1000-8000-00805f9b34fb';
export const JK_BLE_CHAR_NOTIFY_WRITE_UUID = '0000ffe1-0000-1000-8000-00805f9b34fb';
export const JK_BLE_CHAR_ALT_WRITE_UUID = '0000ffe2-0000-1000-8000-00805f9b34fb';
export const NORDIC_UART_SERVICE_UUID = '6e400001-b5a3-f393-e0a9-e50e24dcca9e';

export const JK02_REQ_HEADER = [0xaa, 0x55, 0x90, 0xeb] as const;
export const JK02_RESP_HEADER = [0x55, 0xaa, 0xeb, 0x90] as const;
export const JK02_FRAME_LENGTH = 300;
export const JK02_ACK_FRAME_LENGTH = 20;
export const MAX_VALID_CYCLE_COUNT = 1_000_000;
export const INVALID_CYCLE_COUNT_SENTINEL = 0xffffffff;

export function parseValidatedCycleCount(raw: unknown): number | null {
  if (typeof raw !== 'number' || !Number.isFinite(raw)) return null;
  if (!Number.isInteger(raw)) return null;
  if (raw < 0 || raw > MAX_VALID_CYCLE_COUNT) return null;
  return raw;
}

export type BatteryCycleStatusKind =
  | 'actual_live'
  | 'last_known'
  | 'unavailable'
  | 'communication_failure';

export interface BatteryCycleDisplayState {
  value: number | null;
  valueText: string;
  statusKind: BatteryCycleStatusKind;
  statusLabel: string;
  sourceCaption: string;
}

export function resolveBatteryCycleDisplay(params: {
  isLiveTelemetry: boolean;
  liveCycleCount: number | null | undefined;
  lastKnownCycleCount: number | null | undefined;
  communicationFailure: boolean;
}): BatteryCycleDisplayState {
  const validLive = params.isLiveTelemetry
    ? parseValidatedCycleCount(params.liveCycleCount)
    : null;
  const validLastKnown = parseValidatedCycleCount(params.lastKnownCycleCount);

  if (validLive !== null) {
    return {
      value: validLive,
      valueText: String(validLive),
      statusKind: 'actual_live',
      statusLabel: 'Actual physical BMS reading',
      sourceCaption: 'Source: JK BMS',
    };
  }

  if (params.communicationFailure) {
    if (validLastKnown !== null) {
      return {
        value: validLastKnown,
        valueText: String(validLastKnown),
        statusKind: 'communication_failure',
        statusLabel: 'Communication failure · Last known reading',
        sourceCaption: 'Source: JK BMS',
      };
    }
    return {
      value: null,
      valueText: 'Unavailable',
      statusKind: 'communication_failure',
      statusLabel: 'Communication failure',
      sourceCaption: 'Source: JK BMS',
    };
  }

  if (validLastKnown !== null) {
    return {
      value: validLastKnown,
      valueText: String(validLastKnown),
      statusKind: 'last_known',
      statusLabel: 'Last known reading',
      sourceCaption: 'Source: JK BMS',
    };
  }

  return {
    value: null,
    valueText: 'Unavailable',
    statusKind: 'unavailable',
    statusLabel: 'Unavailable reading',
    sourceCaption: 'Source: JK BMS',
  };
}

/**
 * Real JK02 BLE Request Commands verified against syssi/esphome-jk-bms:
 * - 0x96: Retrieve Settings (0x01) AND start/poll Cell Info stream (0x02)
 * - 0x97: Retrieve Device Info (0x03)
 * - 0xC8: Register in 20-byte ACK responses (AA 55 90 EB C8 01 <status> ... CRC)
 * Note: 0x95 is NOT a standard JK02 BLE command; 0x96 triggers settings + cell stream.
 */
export const JK02_CMD = {
  REQUEST_SETTINGS: 0x96,
  REQUEST_CELL_INFO: 0x96,
  REQUEST_DEVICE_INFO: 0x97,
  ACK_REGISTER: 0xc8,
  SHUTDOWN: 0x65,
  RESTART: 0x66,
  LOAD_PRESET_LIION: 0x68,
  LOAD_PRESET_LFP: 0x69,
  LOAD_PRESET_LTO: 0x6a,
  EMERGENCY_MODE: 0x6b,
  TIME_SYNC: 0x6c,
  SOC_CALIBRATION: 0x6e,
  SOH_CALIBRATION: 0x6f,
  FACTORY_RESET: 0x9d,
} as const;

export const JK02_FRAME_TYPE = {
  SETTINGS: 0x01,
  CELL_INFO: 0x02,
  DEVICE_INFO: 0x03,
} as const;

export const JK02_ACK_STATUS = {
  OK: 0x01,
  REJECTED: 0x00,
} as const;

export const JK_UART_PROTOCOL_OPTIONS = [
  '000 - 4G-GPS Remote Module V4.2',
  '001 - JK BMS RS485 Modbus V1.0',
  '002 - NIU U SERIES',
  '003 - China Tower Shared Cabinet V1.1',
  '004 - PACE RS485 Modbus V1.3',
  '005 - PYLON Low Voltage RS485 V3.5',
  '006 - Growatt BMS RS485 Rev2.01',
  '007 - Voltronic Inverter RS485 20200325',
  '008 - China Tower Shared Cabinet V2.0',
  '009 - WOW RS485 Modbus V1.3',
  '010 - JK BMS LCD Protocol V2.0',
  '011 - UART1 User Customization',
  '012 - UART2 User Customization',
  '013 - (9600) JK BMS RS485 Modbus V1.0',
  '014 - (9600) PYLON RS485 V3.5',
  '015 - JK BMS PBxx LCD Protocol V1.0',
  '016 - JK BMS LIN BUS V1.0',
  '017 - JK Active Balancer LCD V1.0',
  '018 - RS485 Protocol 18',
  '019 - RS485 Protocol 19',
  '020 - RS485 Protocol 20',
] as const;

export const JK_CAN_PROTOCOL_OPTIONS = [
  '000 - JK BMS CAN Protocol (250K) V2.0',
  '001 - Deye LV Hybrid Inverter CAN V1.0',
  '002 - PYLON Low-Voltage CAN V1.2',
  '003 - Growatt BMS CAN Rev 05',
  '004 - Victron CANbus BMS 20170717',
  '005 - MEGAREVO Hybrid BMS CAN V1.0',
  '006 - JK BMS CAN Protocol (500K) V2.0',
  '007 - INVT BMS CAN Bus V1.02',
  '008 - GoodWe LV BMS Protocol',
  '009 - FSS-ConnectingBat-TI V1.0',
  '010 - MUST PV1800F CAN V1.04.04',
  '011 - LuxpowerTek Battery CAN V01',
  '012 - CAN BUS User Customization 1',
  '013 - CAN BUS User Customization 2',
  '014 - JINLONG LV Inverter CAN V1.0',
  '015 - NMEA 2000 V1.300',
] as const;

export const JK02_ERROR_BITS: readonly string[] = [
  'Wire resistance', // bit 0
  'MOSFET overtemperature', // bit 1
  'Cell count mismatch', // bit 2
  '', // bit 3 (suppressed by BMS firmware)
  'Battery fully charged', // bit 4
  'Battery pack overvoltage', // bit 5
  'Charge overcurrent', // bit 6
  'Charge short circuit', // bit 7
  'Charge overtemperature', // bit 8
  'Charge undertemperature', // bit 9
  'Coprocessor communication error', // bit 10
  'Cell undervoltage', // bit 11
  'Battery pack undervoltage', // bit 12
  'Discharge overcurrent', // bit 13
  'Discharge short circuit', // bit 14
  'Discharge overtemperature', // bit 15
  'Charging MOSFET abnormal', // bit 16
  'Discharging MOSFET abnormal', // bit 17
  'GPS disconnected', // bit 18
  'Modify password in time', // bit 19
  'Discharge on failed', // bit 20
  'Battery overtemperature', // bit 21
  'Temperature sensor anomaly', // bit 22
  'PL module anomaly', // bit 23
  'SCP release failed', // bit 24
  'Discharge OCP II', // bit 25
  'Discharge OCP III', // bit 26
  'Discharge undertemperature alarm', // bit 27
  'GPS remote lock', // bit 28
];

export type JkParsedBlePacket =
  | { kind: 'frame'; frame: Uint8Array }
  | { kind: 'ack'; ack: JkAckResult };

export function formatHex(bytes: Uint8Array): string {
  return Array.from(bytes)
    .map((b) => b.toString(16).padStart(2, '0').toUpperCase())
    .join(' ');
}

export function computeJk02Checksum(data: Uint8Array, lengthWithoutChecksum: number): number {
  let sum = 0;
  for (let i = 0; i < lengthWithoutChecksum; i++) {
    sum = (sum + data[i]) & 0xff;
  }
  return sum;
}

export function verifyJk02Checksum(frame: Uint8Array): boolean {
  if (frame.length < JK02_FRAME_LENGTH) return false;
  for (let i = 0; i < 4; i++) {
    if (frame[i] !== JK02_RESP_HEADER[i]) return false;
  }
  const expected = computeJk02Checksum(frame, JK02_FRAME_LENGTH - 1);
  return frame[JK02_FRAME_LENGTH - 1] === expected;
}

export function verifyJk02AckFrame(frame: Uint8Array): boolean {
  if (frame.length < JK02_ACK_FRAME_LENGTH) return false;
  for (let i = 0; i < 4; i++) {
    if (frame[i] !== JK02_REQ_HEADER[i]) return false;
  }
  if (frame[4] !== JK02_CMD.ACK_REGISTER || frame[5] !== 0x01) return false;
  return frame[19] === computeJk02Checksum(frame, 19);
}

export function decodeJk02AckFrame(frame: Uint8Array): JkAckResult {
  if (!verifyJk02AckFrame(frame)) {
    throw new Error('Invalid JK02 0xC8 acknowledgement frame or checksum mismatch.');
  }
  const statusByte = frame[6];
  return {
    statusByte,
    accepted: statusByte === JK02_ACK_STATUS.OK,
    rejected: statusByte === JK02_ACK_STATUS.REJECTED,
    rawFrame: frame.slice(0, JK02_ACK_FRAME_LENGTH),
  };
}

/**
 * Infers JK02_24S vs JK02_32S from BMS firmware software version (matches syssi/esphome-jk-bms).
 * Software >= 11.x uses JK02_32S layout (offset=16 / offset2=32).
 * Software < 11.x (e.g. 10.07) uses JK02_24S layout (offset=0 / offset2=0).
 */
export function inferJk02ProtocolVariant(softwareVersion: string): JkProtocolVariant {
  const cleaned = softwareVersion.trim().replace(/^[vV]/, '');
  const major = parseInt(cleaned, 10);
  if (!Number.isNaN(major) && major > 0 && major < 11) {
    return 'JK02_24S';
  }
  return 'JK02_32S';
}

/**
 * Builds a standard 20-byte JK02 BLE request/write frame.
 * Supports 0-byte queries, 1-byte unsigned/signed values (uint8/int8),
 * 2-byte values (uint16/int16), and 4-byte little-endian values (int32/uint32).
 */
export function buildJk02CommandFrame(
  commandOrRegister: number,
  dataLength = 0,
  valueInt32 = 0
): Uint8Array {
  const frame = new Uint8Array(20);
  frame[0] = JK02_REQ_HEADER[0];
  frame[1] = JK02_REQ_HEADER[1];
  frame[2] = JK02_REQ_HEADER[2];
  frame[3] = JK02_REQ_HEADER[3];
  frame[4] = commandOrRegister & 0xff;
  frame[5] = dataLength & 0xff;

  const view = new DataView(frame.buffer);
  const rounded = Math.round(valueInt32);
  if (dataLength === 1) {
    view.setUint8(6, rounded & 0xff);
  } else if (dataLength === 2) {
    view.setInt16(6, rounded, true);
  } else if (dataLength >= 4) {
    view.setInt32(6, rounded, true);
  }

  frame[19] = computeJk02Checksum(frame, 19);
  return frame;
}

/**
 * Reassembles fragmented BLE notifications into both:
 * - Complete 300-byte JK02 frames (header 0x55 0xAA 0xEB 0x90)
 * - Complete 20-byte JK02 command ACK frames (header 0xAA 0x55 0x90 0xEB, reg 0xC8)
 */
export class JkFrameAssembler {
  private buffer: number[] = [];

  public reset(): void {
    this.buffer = [];
  }

  /**
   * Backward-compatible helper returning only 300-byte response frames.
   */
  public pushChunk(chunk: Uint8Array): Uint8Array[] {
    return this.pushChunkWithAcks(chunk)
      .filter((p): p is { kind: 'frame'; frame: Uint8Array } => p.kind === 'frame')
      .map((p) => p.frame);
  }

  /**
   * Full stream parser returning 300-byte response frames AND 20-byte 0xC8 ACK packets.
   */
  public pushChunkWithAcks(chunk: Uint8Array): JkParsedBlePacket[] {
    const outputs: JkParsedBlePacket[] = [];

    for (let i = 0; i < chunk.length; i++) {
      this.buffer.push(chunk[i]);
    }

    while (this.buffer.length >= 4) {
      const next = this.findNextSyncHeader();
      if (!next) {
        if (this.buffer.length > 3) {
          this.buffer = this.buffer.slice(this.buffer.length - 3);
        }
        break;
      }

      if (next.index > 0) {
        this.buffer = this.buffer.slice(next.index);
      }

      if (next.type === 'ack') {
        if (this.buffer.length < JK02_ACK_FRAME_LENGTH) {
          break;
        }
        const ackCandidate = new Uint8Array(this.buffer.slice(0, JK02_ACK_FRAME_LENGTH));
        if (verifyJk02AckFrame(ackCandidate)) {
          outputs.push({ kind: 'ack', ack: decodeJk02AckFrame(ackCandidate) });
          this.buffer = this.buffer.slice(JK02_ACK_FRAME_LENGTH);
        } else {
          // Could be an echoed command frame (not 0xC8) or false sync — skip preamble
          this.buffer.shift();
        }
        continue;
      }

      if (this.buffer.length < JK02_FRAME_LENGTH) {
        break;
      }

      const candidate = new Uint8Array(this.buffer.slice(0, JK02_FRAME_LENGTH));
      if (verifyJk02Checksum(candidate)) {
        outputs.push({ kind: 'frame', frame: candidate });
        this.buffer = this.buffer.slice(JK02_FRAME_LENGTH);
      } else {
        this.buffer.shift();
      }
    }

    if (this.buffer.length > 2048) {
      this.buffer = this.buffer.slice(-512);
    }

    return outputs;
  }

  private findNextSyncHeader(): { type: 'resp' | 'ack'; index: number } | null {
    for (let i = 0; i <= this.buffer.length - 4; i++) {
      if (
        this.buffer[i] === JK02_RESP_HEADER[0] &&
        this.buffer[i + 1] === JK02_RESP_HEADER[1] &&
        this.buffer[i + 2] === JK02_RESP_HEADER[2] &&
        this.buffer[i + 3] === JK02_RESP_HEADER[3]
      ) {
        return { type: 'resp', index: i };
      }
      if (
        this.buffer[i] === JK02_REQ_HEADER[0] &&
        this.buffer[i + 1] === JK02_REQ_HEADER[1] &&
        this.buffer[i + 2] === JK02_REQ_HEADER[2] &&
        this.buffer[i + 3] === JK02_REQ_HEADER[3]
      ) {
        return { type: 'ack', index: i };
      }
    }
    return null;
  }
}

function readAsciiString(view: DataView, offset: number, maxLen: number): string {
  const bytes: number[] = [];
  for (let i = 0; i < maxLen; i++) {
    const b = view.getUint8(offset + i);
    if (b === 0x00) break;
    if (b >= 32 && b <= 126) {
      bytes.push(b);
    }
  }
  return String.fromCharCode(...bytes).trim();
}

export function formatUptime(seconds: number): string {
  const d = Math.floor(seconds / 86400);
  const h = Math.floor((seconds % 86400) / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  const s = seconds % 60;
  return `${d}D${h}H${m}M${s}S`;
}

export function decodeJk02DeviceInfoFrame(frame: Uint8Array): Partial<BmsDeviceInfo> {
  if (!verifyJk02Checksum(frame) || frame[4] !== JK02_FRAME_TYPE.DEVICE_INFO) {
    throw new Error('Invalid JK02 Device Info frame or checksum mismatch.');
  }
  const view = new DataView(frame.buffer, frame.byteOffset, frame.byteLength);

  const vendorId = readAsciiString(view, 6, 16);
  const hardwareVersion = readAsciiString(view, 22, 8);
  const softwareVersion = readAsciiString(view, 30, 8);
  const uptimeSeconds = view.getUint32(38, true);
  const powerOnCount = view.getUint32(42, true);
  const deviceName = readAsciiString(view, 46, 16);
  const rawMfgDate = readAsciiString(view, 78, 6);
  const manufacturingDate = rawMfgDate.length === 6 ? `20${rawMfgDate}` : rawMfgDate;
  const serialNumber = readAsciiString(view, 86, 11);

  const inferredVariant = inferJk02ProtocolVariant(softwareVersion);
  const swMajor = parseInt(softwareVersion.trim().replace(/^[vV]/, ''), 10);
  let protocolVariant: BmsDeviceInfo['protocolVariant'] = inferredVariant;
  if (swMajor >= 14) {
    protocolVariant = 'JK_INVERTER_V14';
  }

  let uart1Protocol = '001 - JK BMS RS485 Modbus V1.0';
  let uart1ProtocolIndex: number | undefined;
  let canProtocol: string | undefined;
  let supportedCommandsMaskHex: string | undefined;

  if (inferredVariant === 'JK02_32S') {
    const cmdMaskBytes = frame.slice(150, 182);
    supportedCommandsMaskHex = Array.from(cmdMaskBytes)
      .reverse()
      .map((b) => b.toString(16).padStart(2, '0').toUpperCase())
      .join('');

    const uart1Idx = frame[184];
    uart1ProtocolIndex = uart1Idx;
    uart1Protocol = JK_UART_PROTOCOL_OPTIONS[uart1Idx] ?? `Protocol #${uart1Idx}`;

    const canIdx = frame[185];
    canProtocol = JK_CAN_PROTOCOL_OPTIONS[canIdx] ?? `CAN Protocol #${canIdx}`;
  }

  return {
    vendorId: vendorId || 'JK-BMS',
    hardwareVersion: hardwareVersion || 'Unknown HW',
    softwareVersion: softwareVersion || 'Unknown SW',
    uptimeSeconds,
    uptimeFormatted: formatUptime(uptimeSeconds),
    powerOnCount,
    deviceName: deviceName || 'JK-BMS',
    manufacturingDate: manufacturingDate || undefined,
    serialNumber: serialNumber || 'Unreported',
    uart1Protocol,
    uart1ProtocolIndex,
    canProtocol,
    supportedCommandsMaskHex,
    protocolVariant,
  };
}

/**
 * Decodes a 300-byte JK02 Settings frame (record type 0x01).
 * Matches `decode_jk02_settings_` from syssi/esphome-jk-bms byte-for-byte.
 */
export function decodeJk02SettingsFrame(
  frame: Uint8Array,
  protocolVariant: JkProtocolVariant = 'JK02_32S'
): JkSettingsDecoded {
  if (!verifyJk02Checksum(frame) || frame[4] !== JK02_FRAME_TYPE.SETTINGS) {
    throw new Error('Invalid JK02 Settings frame (0x01) or checksum mismatch.');
  }
  const view = new DataView(frame.buffer, frame.byteOffset, frame.byteLength);

  const wireBase = protocolVariant === 'JK02_24S' ? 158 : 142;
  const maxWireCells = protocolVariant === 'JK02_24S' ? 24 : 32;
  const wireResistancesMOhm: number[] = [];
  for (let i = 0; i < maxWireCells; i++) {
    wireResistancesMOhm.push(view.getUint32(wireBase + i * 4, true) / 1000);
  }

  const base: JkSettingsDecoded = {
    protocolVariant,
    smartSleepVoltageV: view.getUint32(6, true) / 1000,
    cellUvpV: view.getUint32(10, true) / 1000,
    cellUvprV: view.getUint32(14, true) / 1000,
    cellOvpV: view.getUint32(18, true) / 1000,
    cellOvprV: view.getUint32(22, true) / 1000,
    balanceTriggerVoltageV: view.getUint32(26, true) / 1000,
    soc100VoltageV: view.getUint32(30, true) / 1000,
    soc0VoltageV: view.getUint32(34, true) / 1000,
    cellRequestChargeVoltageV: view.getUint32(38, true) / 1000,
    cellRequestFloatVoltageV: view.getUint32(42, true) / 1000,
    powerOffVoltageV: view.getUint32(46, true) / 1000,
    maxChargeCurrentA: view.getUint32(50, true) / 1000,
    chargeOcpDelayS: view.getUint32(54, true),
    chargeOcpRecoveryTimeS: view.getUint32(58, true),
    maxDischargeCurrentA: view.getUint32(62, true) / 1000,
    dischargeOcpDelayS: view.getUint32(66, true),
    dischargeOcpRecoveryTimeS: view.getUint32(70, true),
    scpRecoveryTimeS: view.getUint32(74, true),
    maxBalanceCurrentA: view.getUint32(78, true) / 1000,
    chargeOtpC: view.getInt32(82, true) / 10,
    chargeOtpRecoveryC: view.getInt32(86, true) / 10,
    dischargeOtpC: view.getInt32(90, true) / 10,
    dischargeOtpRecoveryC: view.getInt32(94, true) / 10,
    chargeUtpC: view.getInt32(98, true) / 10,
    chargeUtpRecoveryC: view.getInt32(102, true) / 10,
    mosfetOtpC: view.getInt32(106, true) / 10,
    mosfetOtpRecoveryC: view.getInt32(110, true) / 10,
    cellCount: Math.max(1, Math.min(32, view.getUint32(114, true) || frame[114])),
    chargeSwitchOn: frame[118] !== 0,
    dischargeSwitchOn: frame[122] !== 0,
    balancerSwitchOn: frame[126] !== 0,
    nominalCapacityAh: view.getUint32(130, true) / 1000,
    scpDelayUs: view.getUint32(134, true),
    balanceStartVoltageV: view.getUint32(138, true) / 1000,
    wireResistancesMOhm,
  };

  if (protocolVariant === 'JK02_32S') {
    const ctrlLow = frame[282];
    const ctrlHigh = frame[283];
    base.deviceAddress = view.getUint32(270, true);
    base.dischargePrechargeTimeS = view.getUint32(274, true);
    base.heatingEnabled = (ctrlLow & 0x01) !== 0;
    base.disableTempSensors = (ctrlLow & 0x02) !== 0;
    base.multiplexedPortMode = (ctrlLow & 0x08) !== 0 ? 'RS485' : 'CAN';
    base.displayAlwaysOn = (ctrlLow & 0x10) !== 0;
    base.smartSleepEnabled = (ctrlLow & 0x40) !== 0;
    base.disablePclModule = (ctrlLow & 0x80) !== 0;
    base.timedStoredData = (ctrlHigh & 0x01) !== 0;
    base.chargingFloatMode = (ctrlHigh & 0x02) !== 0;
    base.emergencyButtonTrigger = (ctrlHigh & 0x04) !== 0;
    base.dryAlarmIntermittent = (ctrlHigh & 0x08) !== 0;
    base.heatingStartTempC = view.getInt8(284);
    base.heatingStopTempC = view.getInt8(285);
    base.smartSleepDelayH = view.getUint8(286);
    base.dischargeUtpC = view.getInt8(296);
    base.dischargeUtpRecoveryC = view.getInt8(297);
  }

  return base;
}

/**
 * Decodes a 300-byte JK02 Cell Info frame (record type 0x02).
 * Properly applies protocol offsets for both JK02_24S (offset=0) and JK02_32S (offset=16, offset2=32).
 */
export function decodeJk02TelemetryFrame(
  frame: Uint8Array,
  deviceId: string,
  previousCells?: CellReading[],
  protocolVariant: JkProtocolVariant = 'JK02_32S'
): Omit<BmsTelemetry, 'sourceMode'> {
  if (!verifyJk02Checksum(frame) || frame[4] !== JK02_FRAME_TYPE.CELL_INFO) {
    throw new Error('Invalid JK02 Telemetry frame or checksum mismatch.');
  }
  const view = new DataView(frame.buffer, frame.byteOffset, frame.byteLength);

  const offset = protocolVariant === 'JK02_32S' ? 16 : 0;
  const offset2 = offset * 2; // 32 for JK02_32S, 0 for JK02_24S
  const maxSlots = protocolVariant === 'JK02_32S' ? 32 : 24;

  const enabledCellsMask = view.getUint32(54 + offset, true);
  const rawVoltagesV: number[] = [];
  const wireResistances: number[] = [];

  for (let i = 0; i < maxSlots; i++) {
    const isBitEnabled = enabledCellsMask !== 0 ? (enabledCellsMask & (1 << i)) !== 0 : true;
    const mv = view.getUint16(6 + i * 2, true);
    const resMOhm = view.getUint16(64 + offset + i * 2, true) / 1000;

    if (enabledCellsMask !== 0) {
      if (isBitEnabled && mv > 0 && mv < 6500) {
        rawVoltagesV.push(mv / 1000);
        wireResistances.push(resMOhm);
      } else if (!isBitEnabled && rawVoltagesV.length > 0 && i >= 4) {
        break;
      }
    } else {
      if (mv > 0 && mv < 6500) {
        rawVoltagesV.push(mv / 1000);
        wireResistances.push(resMOhm);
      } else if (rawVoltagesV.length > 0 && mv === 0) {
        break;
      }
    }
  }

  const cellCount = Math.max(1, rawVoltagesV.length);
  const cellAvgV = view.getUint16(58 + offset, true) / 1000;
  const cellDiffMv = view.getUint16(60 + offset, true);
  const maxCellIdx = view.getUint8(62 + offset);
  const minCellIdx = view.getUint8(63 + offset);

  const packVoltageV = view.getUint32(118 + offset2, true) / 1000;
  const packCurrentA = view.getInt32(126 + offset2, true) / 1000;
  const packPowerW = packVoltageV * packCurrentA;

  const batteryTemp1C = view.getInt16(130 + offset2, true) / 10;
  const rawTemp2 = view.getInt16(132 + offset2, true);
  const batteryTemp2C = rawTemp2 === -2000 || rawTemp2 === 0x7fff ? null : rawTemp2 / 10;

  let mosfetTempC: number;
  let alarmMask: number;
  if (protocolVariant === 'JK02_32S') {
    mosfetTempC = view.getInt16(112 + offset2, true) / 10; // byte 144
    alarmMask = view.getUint32(134 + offset2, true); // bytes 166..169
  } else {
    mosfetTempC = view.getInt16(134, true) / 10; // byte 134
    alarmMask = view.getUint16(136, true); // bytes 136..137
  }

  const balancingCurrentA = view.getInt16(138 + offset2, true) / 1000;
  const balanceActionCode = view.getUint8(140 + offset2); // 0=off, 1=charging balancer, 2=discharging balancer
  const socPercent = Math.min(100, Math.max(0, view.getUint8(141 + offset2)));
  const remainingCapacityAh = view.getUint32(142 + offset2, true) / 1000;
  const nominalCapacityAh = view.getUint32(146 + offset2, true) / 1000;
  const rawCycleCount = view.getUint32(150 + offset2, true);
  const cycleCount = parseValidatedCycleCount(rawCycleCount);
  const cycleCapacityAh = view.getUint32(154 + offset2, true) / 1000;
  const rawSoh = view.getUint8(158 + offset2);
  const sohPercent = rawSoh > 0 ? Math.min(100, rawSoh) : null;
  const runtimeSeconds = view.getUint32(162 + offset2, true);

  const chargeMosfetOn = view.getUint8(166 + offset2) === 1;
  const dischargeMosfetOn = view.getUint8(167 + offset2) === 1;
  const heatingActive = view.getUint8(183 + offset2) === 1;
  const chargerPlugged = protocolVariant === 'JK02_32S' ? view.getUint8(213 + offset2) === 1 : null;
  const batteryTypeCode = protocolVariant === 'JK02_32S' ? view.getUint8(243 + offset2) : null;

  let batteryTemp3C: number | null = null;
  let batteryTemp4C: number | null = null;
  let batteryTemp5C: number | null = null;
  if (protocolVariant === 'JK02_32S') {
    const t5 = view.getInt16(222 + offset2, true);
    const t4 = view.getInt16(224 + offset2, true);
    const t3 = view.getInt16(226 + offset2, true);
    batteryTemp3C = t3 === -2000 || t3 === 0x7fff ? null : t3 / 10;
    batteryTemp4C = t4 === -2000 || t4 === 0x7fff ? null : t4 / 10;
    batteryTemp5C = t5 === -2000 || t5 === 0x7fff ? null : t5 / 10;
  }

  const prevBalancerSwitch = previousCells && previousCells.length > 0;
  const balancerEnabled = balanceActionCode !== 0 || (prevBalancerSwitch ? Math.abs(balancingCurrentA) > 0 : false);

  let computedMaxV = rawVoltagesV[0] ?? 0;
  let computedMinV = rawVoltagesV[0] ?? 0;
  let computedMaxNum = 1;
  let computedMinNum = 1;
  rawVoltagesV.forEach((v, idx) => {
    if (v > computedMaxV) {
      computedMaxV = v;
      computedMaxNum = idx + 1;
    }
    if (v < computedMinV) {
      computedMinV = v;
      computedMinNum = idx + 1;
    }
  });

  const computedAvgV =
    rawVoltagesV.length > 0
      ? rawVoltagesV.reduce((acc, v) => acc + v, 0) / rawVoltagesV.length
      : cellAvgV;

  const cells: CellReading[] = rawVoltagesV.map((v, idx) => {
    const cellNumber = idx + 1;
    const prev = previousCells?.[idx];
    const isHighest = cellNumber === computedMaxNum || idx === maxCellIdx;
    const isLowest = cellNumber === computedMinNum || idx === minCellIdx;
    const isBalCell =
      balanceActionCode !== 0 &&
      ((balanceActionCode === 2 && isHighest) || (balanceActionCode === 1 && isLowest));
    const deltaMv = Math.round((v - computedAvgV) * 1000);
    const status: CellReading['status'] =
      v >= 3.65 || v <= 2.55
        ? 'critical'
        : Math.abs(deltaMv) > 45
        ? 'warning'
        : 'nominal';

    return {
      cellNumber,
      voltageV: v,
      deltaFromAvgMv: deltaMv,
      wireResistanceMOhm: wireResistances[idx] ?? null,
      isHighest: cellNumber === computedMaxNum,
      isLowest: cellNumber === computedMinNum,
      isBalancing: isBalCell,
      balanceDirection: isBalCell
        ? balanceActionCode === 2
          ? 'discharging'
          : 'charging'
        : 'idle',
      status,
      minRecordedV: prev ? Math.min(prev.minRecordedV, v) : v,
      maxRecordedV: prev ? Math.max(prev.maxRecordedV, v) : v,
    };
  });

  // Ignore bit 3 (firmware "Current sensor anomaly" false-positive suppressed by JK spec)
  const sanitizedMask = (alarmMask & ~(1 << 3)) >>> 0;
  const activeMessages: string[] = [];
  const totalBits = protocolVariant === 'JK02_32S' ? 29 : 16;
  for (let bit = 0; bit < totalBits; bit++) {
    if ((sanitizedMask & (1 << bit)) !== 0 && JK02_ERROR_BITS[bit]) {
      activeMessages.push(JK02_ERROR_BITS[bit]);
    }
  }

  const alarms: BmsAlarms = {
    wireResistanceWarning: (sanitizedMask & (1 << 0)) !== 0,
    mosfetOverTemp: (sanitizedMask & (1 << 1)) !== 0,
    cellCountMismatch: (sanitizedMask & (1 << 2)) !== 0,
    packOverVoltage: (sanitizedMask & (1 << 5)) !== 0,
    cellOverVoltage: (sanitizedMask & (1 << 5)) !== 0, // pack/cell OV alarm mapping
    chargeOverCurrent: (sanitizedMask & (1 << 6)) !== 0,
    shortCircuit: (sanitizedMask & ((1 << 7) | (1 << 14))) !== 0,
    chargeOverTemp: (sanitizedMask & (1 << 8)) !== 0,
    chargeUnderTemp: (sanitizedMask & (1 << 9)) !== 0,
    cellUnderVoltage: (sanitizedMask & (1 << 11)) !== 0,
    packUnderVoltage: (sanitizedMask & (1 << 12)) !== 0,
    dischargeOverCurrent: (sanitizedMask & (1 << 13)) !== 0,
    dischargeOverTemp: (sanitizedMask & (1 << 15)) !== 0,
    dischargeUnderTemp: (sanitizedMask & (1 << 27)) !== 0,
    cellImbalanceWarning: (computedMaxV - computedMinV) * 1000 > 50,
    bitmaskHex: `0x${sanitizedMask.toString(16).padStart(8, '0').toUpperCase()}`,
    activeMessages,
  };

  return {
    deviceId,
    socPercent,
    sohPercent,
    packVoltageV,
    packCurrentA,
    packPowerW,
    remainingCapacityAh,
    nominalCapacityAh,
    cycleCount,
    cycleCapacityAh,
    mosfetTempC,
    batteryTemp1C,
    batteryTemp2C,
    batteryTemp3C,
    batteryTemp4C,
    batteryTemp5C,
    cellCount,
    cells,
    cellAvgV: computedAvgV,
    cellMaxV: computedMaxV,
    cellMinV: computedMinV,
    cellDiffMv: cellDiffMv > 0 ? cellDiffMv : Math.round((computedMaxV - computedMinV) * 1000),
    balancingCurrentA,
    balanceActionCode,
    chargeMosfetOn,
    dischargeMosfetOn,
    balancerEnabled,
    isBalancingActive: balanceActionCode !== 0 && Math.abs(balancingCurrentA) > 0.01,
    runtimeSeconds,
    batteryTypeCode,
    chargerPlugged,
    heatingActive,
    protocolDetected: protocolVariant,
    alarms,
    timestampIso: new Date().toISOString(),
  };
}

/**
 * Encodes a BmsTelemetry snapshot back into a checksum-valid 300-byte JK02 frame
 * for either JK02_32S or JK02_24S layout.
 */
export function encodeJk02TelemetryFrame(
  telemetry: Omit<BmsTelemetry, 'sourceMode'>,
  protocolVariant: JkProtocolVariant = 'JK02_32S'
): Uint8Array {
  const frame = new Uint8Array(JK02_FRAME_LENGTH);
  frame[0] = JK02_RESP_HEADER[0];
  frame[1] = JK02_RESP_HEADER[1];
  frame[2] = JK02_RESP_HEADER[2];
  frame[3] = JK02_RESP_HEADER[3];
  frame[4] = JK02_FRAME_TYPE.CELL_INFO;
  frame[5] = 0x01;

  const offset = protocolVariant === 'JK02_32S' ? 16 : 0;
  const offset2 = offset * 2;
  const maxSlots = protocolVariant === 'JK02_32S' ? 32 : 24;

  const view = new DataView(frame.buffer);
  let enabledMask = 0;
  telemetry.cells.slice(0, maxSlots).forEach((c, idx) => {
    enabledMask |= 1 << idx;
    view.setUint16(6 + idx * 2, Math.round(c.voltageV * 1000), true);
    if (c.wireResistanceMOhm !== null) {
      view.setUint16(64 + offset + idx * 2, Math.round(c.wireResistanceMOhm * 1000), true);
    }
  });

  view.setUint32(54 + offset, enabledMask >>> 0, true);
  view.setUint16(58 + offset, Math.round(telemetry.cellAvgV * 1000), true);
  view.setUint16(60 + offset, Math.round(telemetry.cellDiffMv), true);

  const maxIdx = telemetry.cells.findIndex((c) => c.isHighest);
  const minIdx = telemetry.cells.findIndex((c) => c.isLowest);
  view.setUint8(62 + offset, Math.max(0, maxIdx));
  view.setUint8(63 + offset, Math.max(0, minIdx));

  view.setUint32(118 + offset2, Math.round(telemetry.packVoltageV * 1000), true);
  view.setUint32(122 + offset2, Math.round(Math.abs(telemetry.packPowerW) * 1000), true);
  view.setInt32(126 + offset2, Math.round(telemetry.packCurrentA * 1000), true);
  view.setInt16(130 + offset2, Math.round(telemetry.batteryTemp1C * 10), true);
  view.setInt16(
    132 + offset2,
    telemetry.batteryTemp2C !== null ? Math.round(telemetry.batteryTemp2C * 10) : 0x7fff,
    true
  );

  let alarmMask = 0;
  if (telemetry.alarms.wireResistanceWarning) alarmMask |= 1 << 0;
  if (telemetry.alarms.mosfetOverTemp) alarmMask |= 1 << 1;
  if (telemetry.alarms.cellCountMismatch) alarmMask |= 1 << 2;
  if (telemetry.alarms.cellOverVoltage || telemetry.alarms.packOverVoltage) alarmMask |= 1 << 5;
  if (telemetry.alarms.chargeOverCurrent) alarmMask |= 1 << 6;
  if (telemetry.alarms.shortCircuit) alarmMask |= 1 << 7;
  if (telemetry.alarms.chargeOverTemp) alarmMask |= 1 << 8;
  if (telemetry.alarms.chargeUnderTemp) alarmMask |= 1 << 9;
  if (telemetry.alarms.cellUnderVoltage) alarmMask |= 1 << 11;
  if (telemetry.alarms.packUnderVoltage) alarmMask |= 1 << 12;
  if (telemetry.alarms.dischargeOverCurrent) alarmMask |= 1 << 13;
  if (telemetry.alarms.dischargeOverTemp) alarmMask |= 1 << 15;

  if (protocolVariant === 'JK02_32S') {
    view.setInt16(112 + offset2, Math.round(telemetry.mosfetTempC * 10), true);
    view.setUint32(134 + offset2, alarmMask >>> 0, true);
  } else {
    view.setInt16(134, Math.round(telemetry.mosfetTempC * 10), true);
    view.setUint16(136, alarmMask & 0xffff, true);
  }

  view.setInt16(138 + offset2, Math.round(telemetry.balancingCurrentA * 1000), true);
  view.setUint8(
    140 + offset2,
    telemetry.isBalancingActive ? (telemetry.balancingCurrentA >= 0 ? 2 : 1) : 0
  );
  view.setUint8(141 + offset2, Math.round(telemetry.socPercent));
  view.setUint32(142 + offset2, Math.round(telemetry.remainingCapacityAh * 1000), true);
  view.setUint32(146 + offset2, Math.round(telemetry.nominalCapacityAh * 1000), true);
  view.setUint32(
    150 + offset2,
    parseValidatedCycleCount(telemetry.cycleCount) ?? INVALID_CYCLE_COUNT_SENTINEL,
    true
  );
  view.setUint32(154 + offset2, Math.round(telemetry.cycleCapacityAh * 1000), true);
  view.setUint8(158 + offset2, telemetry.sohPercent !== null ? Math.round(telemetry.sohPercent) : 0);
  view.setUint32(162 + offset2, telemetry.runtimeSeconds ?? 0, true);
  view.setUint8(166 + offset2, telemetry.chargeMosfetOn ? 1 : 0);
  view.setUint8(167 + offset2, telemetry.dischargeMosfetOn ? 1 : 0);

  frame[JK02_FRAME_LENGTH - 1] = computeJk02Checksum(frame, JK02_FRAME_LENGTH - 1);
  return frame;
}

/**
 * Encodes a 300-byte JK02 Settings frame (0x01) for unit tests and simulation verification.
 */
export function encodeJk02SettingsFrame(settings: Partial<JkSettingsDecoded>): Uint8Array {
  const frame = new Uint8Array(JK02_FRAME_LENGTH);
  frame[0] = JK02_RESP_HEADER[0];
  frame[1] = JK02_RESP_HEADER[1];
  frame[2] = JK02_RESP_HEADER[2];
  frame[3] = JK02_RESP_HEADER[3];
  frame[4] = JK02_FRAME_TYPE.SETTINGS;
  frame[5] = 0x01;

  const view = new DataView(frame.buffer);
  view.setUint32(6, Math.round((settings.smartSleepVoltageV ?? 3.15) * 1000), true);
  view.setUint32(10, Math.round((settings.cellUvpV ?? 2.6) * 1000), true);
  view.setUint32(14, Math.round((settings.cellUvprV ?? 2.8) * 1000), true);
  view.setUint32(18, Math.round((settings.cellOvpV ?? 3.65) * 1000), true);
  view.setUint32(22, Math.round((settings.cellOvprV ?? 3.55) * 1000), true);
  view.setUint32(26, Math.round((settings.balanceTriggerVoltageV ?? 0.01) * 1000), true);
  view.setUint32(30, Math.round((settings.soc100VoltageV ?? 3.5) * 1000), true);
  view.setUint32(34, Math.round((settings.soc0VoltageV ?? 2.65) * 1000), true);
  view.setUint32(38, Math.round((settings.cellRequestChargeVoltageV ?? 3.52) * 1000), true);
  view.setUint32(42, Math.round((settings.cellRequestFloatVoltageV ?? 3.45) * 1000), true);
  view.setUint32(46, Math.round((settings.powerOffVoltageV ?? 2.45) * 1000), true);
  view.setUint32(50, Math.round((settings.maxChargeCurrentA ?? 60) * 1000), true);
  view.setUint32(54, settings.chargeOcpDelayS ?? 15, true);
  view.setUint32(58, settings.chargeOcpRecoveryTimeS ?? 60, true);
  view.setUint32(62, Math.round((settings.maxDischargeCurrentA ?? 100) * 1000), true);
  view.setUint32(66, settings.dischargeOcpDelayS ?? 30, true);
  view.setUint32(70, settings.dischargeOcpRecoveryTimeS ?? 60, true);
  view.setUint32(74, settings.scpRecoveryTimeS ?? 60, true);
  view.setUint32(78, Math.round((settings.maxBalanceCurrentA ?? 2.0) * 1000), true);
  view.setInt32(82, Math.round((settings.chargeOtpC ?? 55) * 10), true);
  view.setInt32(86, Math.round((settings.chargeOtpRecoveryC ?? 45) * 10), true);
  view.setInt32(90, Math.round((settings.dischargeOtpC ?? 65) * 10), true);
  view.setInt32(94, Math.round((settings.dischargeOtpRecoveryC ?? 55) * 10), true);
  view.setInt32(98, Math.round((settings.chargeUtpC ?? 2) * 10), true);
  view.setInt32(102, Math.round((settings.chargeUtpRecoveryC ?? 5) * 10), true);
  view.setInt32(106, Math.round((settings.mosfetOtpC ?? 90) * 10), true);
  view.setInt32(110, Math.round((settings.mosfetOtpRecoveryC ?? 75) * 10), true);
  view.setUint32(114, settings.cellCount ?? 8, true);
  view.setUint32(118, settings.chargeSwitchOn ?? true ? 1 : 0, true);
  view.setUint32(122, settings.dischargeSwitchOn ?? true ? 1 : 0, true);
  view.setUint32(126, settings.balancerSwitchOn ?? true ? 1 : 0, true);
  view.setUint32(130, Math.round((settings.nominalCapacityAh ?? 100) * 1000), true);
  view.setUint32(134, settings.scpDelayUs ?? 400, true);
  view.setUint32(138, Math.round((settings.balanceStartVoltageV ?? 3.4) * 1000), true);

  if ((settings.protocolVariant ?? 'JK02_32S') === 'JK02_32S') {
    view.setUint32(270, settings.deviceAddress ?? 1, true);
    let low = 0;
    if (settings.heatingEnabled) low |= 1 << 0;
    if (settings.disableTempSensors) low |= 1 << 1;
    if (settings.multiplexedPortMode === 'RS485') low |= 1 << 3;
    if (settings.displayAlwaysOn ?? true) low |= 1 << 4;
    if (settings.smartSleepEnabled) low |= 1 << 6;
    if (settings.disablePclModule) low |= 1 << 7;
    frame[282] = low;
    let high = 0;
    if (settings.timedStoredData) high |= 1 << 0;
    if (settings.chargingFloatMode) high |= 1 << 1;
    if (settings.emergencyButtonTrigger) high |= 1 << 2;
    if (settings.dryAlarmIntermittent) high |= 1 << 3;
    frame[283] = high;
    view.setInt8(284, settings.heatingStartTempC ?? 0);
    view.setInt8(285, settings.heatingStopTempC ?? 5);
    view.setUint8(286, settings.smartSleepDelayH ?? 24);
    view.setInt8(296, settings.dischargeUtpC ?? -10);
    view.setInt8(297, settings.dischargeUtpRecoveryC ?? -5);
  }

  frame[JK02_FRAME_LENGTH - 1] = computeJk02Checksum(frame, JK02_FRAME_LENGTH - 1);
  return frame;
}
