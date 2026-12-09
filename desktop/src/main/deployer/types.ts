export interface SSHConnectionConfig {
  host: string;
  port: number;
  username: string;
  password?: string;
  privateKey?: string;
  passphrase?: string;
}

export interface ExecResult {
  code: number;
  stdout: string;
  stderr: string;
}

export interface RemoteExecutor {
  exec(command: string): Promise<ExecResult>;
  uploadFile(localPath: string, remotePath: string, mode?: number): Promise<void>;
  writeText(remotePath: string, content: string, mode?: number): Promise<void>;
  close(): void;
}

export interface DomainCheckResult {
  domain: string;
  dnsMatchesIP: boolean;
  resolvedIPs: string[];
  nginxConflict: boolean;
  conflictDetails: string[];
  existingCert: boolean;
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
  domainCheck?: DomainCheckResult;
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

export interface InstallManifest {
  product: 'tsl-aegis';
  vendor: 'Thehackitect Solutions Limited';
  version: string;
  installedAt: string;
  port: number;
  domain?: string;
  files: string[];
  directories: string[];
  systemdUnit: string;
  nginxAvailable?: string;
  nginxEnabled?: string;
  dataDir: string;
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
