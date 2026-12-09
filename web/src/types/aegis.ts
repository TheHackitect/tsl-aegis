export interface User {
  id: string;
  email: string;
  name: string;
  role: 'super_admin' | 'admin' | 'operator' | 'viewer';
  mfa_enabled: boolean;
  active: boolean;
  created_at: string;
  last_login_at?: string;
}

export interface DeviceGroup {
  id: string;
  name: string;
  description: string;
  color: string;
  policy_json: string;
  device_count: number;
  created_at: string;
}

export interface EnrollmentToken {
  token: string;
  label: string;
  group_id: string;
  max_uses: number;
  uses: number;
  created_by: string;
  expires_at: string;
  revoked: boolean;
  created_at: string;
}

export interface TelemetrySample {
  id: number;
  device_id: string;
  battery_pct: number;
  charging: boolean;
  battery_temp: number;
  battery_health: string;
  ram_used_mb: number;
  ram_total_mb: number;
  storage_used_mb: number;
  storage_total_mb: number;
  cpu_pct: number;
  wifi_ssid: string;
  network_type: string;
  signal_dbm: number;
  running_apps: string[];
  extra_json: string;
  recorded_at: string;
}

export interface LocationPoint {
  id: number;
  device_id: string;
  lat: number;
  lng: number;
  accuracy_m: number;
  speed_mps: number;
  bearing: number;
  provider: string;
  recorded_at: string;
}

export interface Device {
  id: string;
  name: string;
  platform: 'android' | 'linux' | 'windows' | 'macos';
  group_id: string;
  labels: string[];
  manufacturer: string;
  model: string;
  os_version: string;
  security_patch: string;
  arch: string;
  root_status: string;
  device_owner: boolean;
  app_version: string;
  identity_hash: string;
  status: string;
  online: boolean;
  lost_mode: boolean;
  lost_message: string;
  policy_json: string;
  last_ip: string;
  last_seen_at?: string;
  enrolled_at: string;
  revoked: boolean;
  latest_telemetry?: TelemetrySample;
  latest_location?: LocationPoint;
}

export interface Geofence {
  id: string;
  name: string;
  device_id: string;
  group_id: string;
  lat: number;
  lng: number;
  radius_m: number;
  notify_enter: boolean;
  notify_exit: boolean;
  active: boolean;
  created_at: string;
}

export interface DeviceCommand {
  id: string;
  device_id: string;
  issued_by: string;
  actor_email: string;
  type: string;
  payload_json: string;
  requires_root: boolean;
  status: string;
  stdout: string;
  stderr: string;
  exit_code: number;
  created_at: string;
  updated_at: string;
}

export interface RemoteSession {
  id: string;
  device_id: string;
  session_type: 'screen' | 'camera' | 'audio' | 'pc' | 'shell';
  initiated_by: string;
  status: 'pending_consent' | 'active' | 'denied' | 'ended';
  consent_required: boolean;
  config_json: string;
  created_at: string;
  ended_at?: string;
}

export interface SecurityEvent {
  id: number;
  device_id: string;
  device_name?: string;
  severity: 'info' | 'warning' | 'critical';
  event_type: string;
  title: string;
  details_json: string;
  acknowledged: boolean;
  created_at: string;
}

export interface AuditLog {
  id: number;
  prev_hash: string;
  entry_hash: string;
  actor_id: string;
  actor_email: string;
  actor_role: string;
  action: string;
  target_type: string;
  target_id: string;
  ip: string;
  metadata_json: string;
  created_at: string;
}

export interface FleetSummary {
  total_devices: number;
  online_devices: number;
  offline_devices: number;
  rooted_devices: number;
  device_owners: number;
  lost_mode_count: number;
  low_battery: number;
  unacked_alerts: number;
  groups_count: number;
  geofences_count: number;
  platforms: Record<string, number>;
  recent_events: SecurityEvent[];
}

export interface BackupInfo {
  filename: string;
  size_bytes: number;
  created_at: string;
}

export interface SMTPConfig {
  host: string;
  port: number;
  username: string;
  password?: string;
  from: string;
  use_tls: boolean;
}

// Desktop Electron SSH Deployment IPC Bridge
export interface SSHConnectionConfig {
  host: string;
  port: number;
  username: string;
  password?: string;
  privateKey?: string;
  passphrase?: string;
}

export interface PreflightReport {
  ok: boolean;
  os: string;
  arch: string;
  ramTotalMB: number;
  diskAvailGB: number;
  hasSystemd: boolean;
  hasNginx: boolean;
  hasCertbot: boolean;
  portAvailable: boolean;
  publicIP: string;
  domainCheck?: {
    domain: string;
    dnsMatchesIP: boolean;
    resolvedIPs: string[];
    nginxConflict: boolean;
    conflictDetails: string[];
    existingCert: boolean;
  };
  existingInstall: boolean;
  warnings: string[];
  errors: string[];
}

export interface DeployOptions {
  ssh: SSHConnectionConfig;
  port: number;
  domain?: string;
  certEmail?: string;
  adminEmail: string;
  adminPassword: string;
  adminName: string;
}

export interface DeployReport {
  success: boolean;
  serverUrl: string;
  resourcesCreated: string[];
  logs: string[];
  error?: string;
}

export interface UninstallPreview {
  installed: boolean;
  manifestPath: string;
  resourcesToRemove: string[];
  unrelatedPreservedNote: string;
}

export interface AegisDesktopBridge {
  isDesktop: true;
  platform: string;
  appVersion: string;
  preflightCheck: (ssh: SSHConnectionConfig, port: number, domain?: string) => Promise<PreflightReport>;
  deployServer: (opts: DeployOptions) => Promise<DeployReport>;
  serverAction: (ssh: SSHConnectionConfig, action: 'status' | 'start' | 'stop' | 'restart' | 'logs' | 'diagnose' | 'backup') => Promise<{ ok: boolean; output: string; active?: boolean }>;
  updateDomain: (ssh: SSHConnectionConfig, domain: string, certEmail: string, port: number) => Promise<DeployReport>;
  previewUninstall: (ssh: SSHConnectionConfig) => Promise<UninstallPreview>;
  uninstallServer: (ssh: SSHConnectionConfig, confirmDeleteData: boolean) => Promise<{ ok: boolean; removed: string[]; logs: string[]; error?: string }>;
  onDeployLog: (cb: (line: string) => void) => () => void;
}

declare global {
  interface Window {
    aegisDesktop?: AegisDesktopBridge;
  }
}
