export type DataSourceMode = 'hardware_ble';

export type BatteryChemistry = 'LFP' | 'NCM' | 'LTO';

export type BleConnectionState =
  | 'disconnected'
  | 'scanning'
  | 'connecting'
  | 'discovering_gatt'
  | 'connected_verified'
  | 'connected_discovery_only'
  | 'reconnecting'
  | 'error';

export type ParameterAccess = 'writable' | 'read_only' | 'unsupported' | 'unverified';

export type ConfigCategoryId =
  | 'battery'
  | 'balancing'
  | 'voltage_protection'
  | 'current_protection'
  | 'temperature_protection'
  | 'sleep_power'
  | 'communication'
  | 'alarms'
  | 'advanced';

export interface CellReading {
  cellNumber: number;
  voltageV: number;
  deltaFromAvgMv: number;
  wireResistanceMOhm: number | null;
  isHighest: boolean;
  isLowest: boolean;
  isBalancing: boolean;
  balanceDirection: 'idle' | 'charging' | 'discharging';
  status: 'nominal' | 'warning' | 'critical';
  minRecordedV: number;
  maxRecordedV: number;
}

export interface LatencyMetrics {
  bleAcquisitionMs: number | null;
  bleDecodingMs: number | null;
  cloudUploadMs: number | null;
  cloudAckMs: number | null;
  rtdbUploadMs?: number | null;
  firestoreUploadMs?: number | null;
  cloudDeliveryMs?: number | null;
  deliveryTransport?: 'local_ble' | 'rtdb_onValue' | 'firestore_onSnapshot' | 'none';
  bleRxTimestampIso?: string | null;
  renderLatencyMs: number | null;
  totalPipelineMs: number | null;
  samplingHz: number;
  packetSequence: number;
  lastUpdatedIso: string | null;
  lastMonotonicMs: number | null;
}

export type JkProtocolVariant = 'JK02_32S' | 'JK02_24S';
export type JkProtocolPreference = 'auto' | JkProtocolVariant;

export interface JkAckResult {
  statusByte: number;
  accepted: boolean;
  rejected: boolean;
  rawFrame: Uint8Array;
}

export interface BmsAlarms {
  cellOverVoltage: boolean;
  cellUnderVoltage: boolean;
  packOverVoltage?: boolean;
  packUnderVoltage?: boolean;
  chargeOverCurrent: boolean;
  dischargeOverCurrent: boolean;
  shortCircuit: boolean;
  chargeOverTemp: boolean;
  chargeUnderTemp: boolean;
  dischargeOverTemp: boolean;
  dischargeUnderTemp?: boolean;
  mosfetOverTemp: boolean;
  cellImbalanceWarning: boolean;
  wireResistanceWarning: boolean;
  cellCountMismatch?: boolean;
  bitmaskHex?: string;
  activeMessages?: string[];
}

export interface BmsDeviceInfo {
  deviceId: string;
  deviceName: string;
  macAddress: string | null;
  rssiDbm: number | null;
  vendorId: string;
  hardwareVersion: string;
  softwareVersion: string;
  uptimeFormatted: string;
  uptimeSeconds: number;
  uart1Protocol: string;
  uart1ProtocolIndex?: number;
  canProtocol?: string;
  manufacturingDate?: string;
  powerOnCount?: number;
  supportedCommandsMaskHex?: string;
  protocolVariant: 'JK02_32S' | 'JK02_24S' | 'JK_INVERTER_V14' | 'UNKNOWN_DISCOVERY';
  serialNumber: string;
}

export interface BmsTelemetry {
  sourceMode: DataSourceMode;
  deviceId: string;
  socPercent: number;
  sohPercent: number | null;
  packVoltageV: number;
  packCurrentA: number;
  packPowerW: number;
  remainingCapacityAh: number;
  nominalCapacityAh: number;
  cycleCount: number | null;
  cycleCapacityAh: number;
  mosfetTempC: number;
  batteryTemp1C: number;
  batteryTemp2C: number | null;
  batteryTemp3C?: number | null;
  batteryTemp4C?: number | null;
  batteryTemp5C?: number | null;
  cellCount: number;
  cells: CellReading[];
  cellAvgV: number;
  cellMaxV: number;
  cellMinV: number;
  cellDiffMv: number;
  balancingCurrentA: number;
  balanceActionCode?: number;
  chargeMosfetOn: boolean;
  dischargeMosfetOn: boolean;
  balancerEnabled: boolean;
  isBalancingActive: boolean;
  runtimeSeconds?: number;
  batteryTypeCode?: number | null;
  chargerPlugged?: boolean | null;
  heatingActive?: boolean | null;
  protocolDetected?: JkProtocolVariant;
  alarms: BmsAlarms;
  timestampIso: string;
}

export interface JkSettingsDecoded {
  protocolVariant: JkProtocolVariant;
  smartSleepVoltageV: number;
  cellUvpV: number;
  cellUvprV: number;
  cellOvpV: number;
  cellOvprV: number;
  balanceTriggerVoltageV: number;
  soc100VoltageV: number;
  soc0VoltageV: number;
  cellRequestChargeVoltageV: number;
  cellRequestFloatVoltageV: number;
  powerOffVoltageV: number;
  maxChargeCurrentA: number;
  chargeOcpDelayS: number;
  chargeOcpRecoveryTimeS: number;
  maxDischargeCurrentA: number;
  dischargeOcpDelayS: number;
  dischargeOcpRecoveryTimeS: number;
  scpRecoveryTimeS: number;
  maxBalanceCurrentA: number;
  chargeOtpC: number;
  chargeOtpRecoveryC: number;
  dischargeOtpC: number;
  dischargeOtpRecoveryC: number;
  chargeUtpC: number;
  chargeUtpRecoveryC: number;
  mosfetOtpC: number;
  mosfetOtpRecoveryC: number;
  cellCount: number;
  chargeSwitchOn: boolean;
  dischargeSwitchOn: boolean;
  balancerSwitchOn: boolean;
  nominalCapacityAh: number;
  scpDelayUs: number;
  balanceStartVoltageV: number;
  wireResistancesMOhm: number[];
  // JK02_32S extended fields (bytes 270..297)
  deviceAddress?: number;
  dischargePrechargeTimeS?: number;
  heatingEnabled?: boolean;
  disableTempSensors?: boolean;
  multiplexedPortMode?: 'CAN' | 'RS485';
  displayAlwaysOn?: boolean;
  smartSleepEnabled?: boolean;
  disablePclModule?: boolean;
  timedStoredData?: boolean;
  chargingFloatMode?: boolean;
  emergencyButtonTrigger?: boolean;
  dryAlarmIntermittent?: boolean;
  heatingStartTempC?: number;
  heatingStopTempC?: number;
  smartSleepDelayH?: number;
  dischargeUtpC?: number;
  dischargeUtpRecoveryC?: number;
}

export interface BmsConfigParam {
  id: string;
  category: ConfigCategoryId;
  name: string;
  description: string;
  unit: string;
  dataType: 'number' | 'boolean' | 'enum' | 'string';
  enumOptions?: string[];
  access: ParameterAccess;
  registerIdHex: string | null;
  registerId24sHex?: string | null;
  dataLength?: 0 | 1 | 2 | 4;
  verifySource?: 'settings' | 'device_info' | 'telemetry' | 'ack_only';
  scaleFactor: number;
  minAllowed: number;
  maxAllowed: number;
  step: number;
  currentValue: number | boolean | string | null;
  proposedValue: number | boolean | string | null;
  lastVerifiedIso: string | null;
  criticalSafety?: boolean;
}

export interface SafetyValidationResult {
  valid: boolean;
  severity: 'safe' | 'warning' | 'blocked';
  messages: string[];
  conflicts: string[];
}

export interface BleGattCharacteristicInfo {
  uuid: string;
  properties: string[];
}

export interface BleGattServiceInfo {
  uuid: string;
  characteristics: BleGattCharacteristicInfo[];
}

export interface BleDiagnosticLog {
  id: string;
  timestampIso: string;
  level: 'info' | 'warn' | 'error' | 'rx_hex' | 'tx_hex';
  stage:
    | 'discovery'
    | 'gatt'
    | 'auth'
    | 'framing'
    | 'checksum'
    | 'decode'
    | 'write'
    | 'reconnect';
  message: string;
  hexPayload?: string;
}

export interface CommandExecutionRecord {
  commandId: string;
  deviceId: string;
  sourceMode: DataSourceMode;
  targetName: string;
  paramId: string;
  previousValue: string;
  requestedValue: string;
  verifiedValue: string | null;
  status:
    | 'pending_validation'
    | 'pending_gateway'
    | 'sent_to_bms'
    | 'acknowledged'
    | 'verified_readback'
    | 'rejected'
    | 'failed_offline'
    | 'expired';
  createdAtIso: string;
  completedAtIso: string | null;
  latencyMs: number | null;
  errorMessage?: string;
}

export interface AuditLogEntry {
  id: string;
  timestampIso: string;
  actor: string;
  deviceId: string;
  actionType: 'config_write' | 'mosfet_control' | 'emergency_command' | 'backup_restore' | 'safety_override';
  summary: string;
  beforeValue: string;
  afterValue: string;
  hardwareVerified: boolean;
  sourceMode: DataSourceMode;
}

export interface HistoryPoint {
  timestampMs: number;
  timestampIso: string;
  packVoltageV: number;
  packCurrentA: number;
  packPowerW: number;
  socPercent: number;
  remainingCapacityAh: number;
  cellMinV: number;
  cellMaxV: number;
  cellDiffMv: number;
  batteryTempC: number;
  mosfetTempC: number;
  balancingActive: boolean;
  alarmCount: number;
  cellVoltagesV: number[];
}

export interface ConfigBackup {
  backupId: string;
  version: string;
  createdAtIso: string;
  deviceId: string;
  deviceModel: string;
  firmwareVersion: string;
  chemistry: BatteryChemistry;
  cellCount: number;
  parameters: Record<string, number | boolean | string>;
}

export type WidgetId =
  | 'soc_gauge'
  | 'pack_electrical'
  | 'thermal_monitor'
  | 'cell_summary'
  | 'mosfet_status'
  | 'latency_engine'
  | 'alarms_health'
  | 'live_waveform';

export interface DashboardWidgetConfig {
  id: WidgetId;
  title: string;
  visible: boolean;
  size: 'compact' | 'wide';
  order: number;
}

export interface UserPreferences {
  theme: 'dark' | 'light';
  accentColor: 'cyan' | 'emerald' | 'amber';
  tempUnit: 'C' | 'F';
  powerUnit: 'W' | 'kW';
  voltagePrecision: 2 | 3;
}
