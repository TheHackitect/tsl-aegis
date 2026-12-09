import crypto from 'crypto';
import fs from 'fs';
import path from 'path';
import { shellSingleQuote } from './executor';
import type {
  DeployOptions,
  DeployReport,
  DomainCheckResult,
  InstallManifest,
  PreflightReport,
  RemoteExecutor,
  UninstallPreview,
} from './types';

export const MANIFEST_PATH = '/etc/tsl-aegis/install-manifest.json';
export const CONFIG_ENV_PATH = '/etc/tsl-aegis/config.env';
export const INSTALL_BIN_DIR = '/opt/tsl-aegis';
export const INSTALL_BIN_PATH = '/opt/tsl-aegis/tsl-aegis-server';
export const DATA_DIR = '/var/lib/tsl-aegis';
export const SYSTEMD_UNIT_PATH = '/etc/systemd/system/tsl-aegis.service';
export const SERVICE_NAME = 'tsl-aegis';
export const APP_VERSION = '1.0.1';

export function sanitizeDomain(domain: string): string {
  const clean = domain.trim().toLowerCase();
  if (!/^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$/.test(clean)) {
    throw new Error(`Invalid domain name: "${domain}"`);
  }
  return clean;
}

export function nginxPathsForDomain(domain: string): { available: string; enabled: string } {
  const clean = sanitizeDomain(domain);
  const filename = `tsl-aegis-${clean}.conf`;
  return {
    available: `/etc/nginx/sites-available/${filename}`,
    enabled: `/etc/nginx/sites-enabled/${filename}`,
  };
}

/**
 * Formats a systemd EnvironmentFile KEY=VALUE line safely (quoting values with spaces or special chars).
 */
export function formatSystemdEnvLine(key: string, value: string): string {
  const escaped = value.replace(/\\/g, '\\\\').replace(/"/g, '\\"').replace(/\n/g, '');
  return `${key}="${escaped}"`;
}

export function buildSystemdUnit(): string {
  return `[Unit]
Description=TSL Aegis Device Security & Management Server (Thehackitect Solutions Limited)
Documentation=https://tslweb.site
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
EnvironmentFile=${CONFIG_ENV_PATH}
ExecStart=${INSTALL_BIN_PATH}
WorkingDirectory=${DATA_DIR}
Restart=on-failure
RestartSec=5
LimitNOFILE=65536
NoNewPrivileges=true
ProtectSystem=strict
ReadWritePaths=${DATA_DIR}

[Install]
WantedBy=multi-user.target
`;
}

export function buildNginxBlock(domain: string, appPort: number, hasSSL: boolean): string {
  const clean = sanitizeDomain(domain);
  if (!hasSSL) {
    return `# Managed exclusively by TSL Aegis (Thehackitect Solutions Limited — https://tslweb.site)
# Do not merge unrelated domains into this file.
server {
    listen 80;
    listen [::]:80;
    server_name ${clean};

    location /.well-known/acme-challenge/ {
        root /var/www/html;
    }

    location / {
        proxy_pass http://127.0.0.1:${appPort};
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_read_timeout 300s;
    }
}
`;
  }
  return `# Managed exclusively by TSL Aegis (Thehackitect Solutions Limited — https://tslweb.site)
# Do not merge unrelated domains into this file.
server {
    listen 80;
    listen [::]:80;
    server_name ${clean};
    return 301 https://$host$request_uri;
}

server {
    listen 443 ssl http2;
    listen [::]:443 ssl http2;
    server_name ${clean};

    ssl_certificate /etc/letsencrypt/live/${clean}/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/${clean}/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;
    ssl_prefer_server_ciphers on;

    client_max_body_size 64M;

    location / {
        proxy_pass http://127.0.0.1:${appPort};
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto https;
        proxy_read_timeout 300s;
    }
}
`;
}

/**
 * Inspects existing Nginx files to detect if another unrelated site already claims the requested domain.
 */
export function detectNginxDomainConflicts(grepOutput: string, domain: string): string[] {
  const clean = domain.trim().toLowerCase();
  const expectedOwnFile = `tsl-aegis-${clean}.conf`;
  const conflicts: string[] = [];
  for (const rawLine of grepOutput.split('\n')) {
    const line = rawLine.trim();
    if (!line) continue;
    const idx = line.indexOf(':');
    if (idx === -1) continue;
    const filePath = line.slice(0, idx);
    const content = line.slice(idx + 1).trim();
    if (content.startsWith('#')) continue;
    if (filePath.endsWith(expectedOwnFile)) continue;
    const tokens = content.replace(/;/g, ' ').split(/\s+/).map((t) => t.toLowerCase());
    if (tokens.includes('server_name') && tokens.includes(clean)) {
      conflicts.push(`${filePath}: ${content}`);
    }
  }
  return conflicts;
}

export class VPSDeployEngine {
  constructor(
    private executor: RemoteExecutor,
    private serverBinDir: string,
    private onLog: (line: string) => void = () => {}
  ) {}

  private log(line: string) {
    this.onLog(`[${new Date().toISOString().slice(11, 19)}] ${line}`);
  }

  async runPreflight(port: number, domain?: string): Promise<PreflightReport> {
    const warnings: string[] = [];
    const errors: string[] = [];

    if (!Number.isInteger(port) || port < 1024 || port > 65535) {
      errors.push(`Port ${port} must be an integer between 1024 and 65535.`);
    }

    const osRes = await this.executor.exec(`cat /etc/os-release 2>/dev/null | grep -E '^PRETTY_NAME=' | cut -d= -f2- | tr -d '"' || uname -s`);
    const archRes = await this.executor.exec(`uname -m`);
    const ramRes = await this.executor.exec(`free -m | awk '/^Mem:/{print $2}'`);
    const diskRes = await this.executor.exec(`df -BG / | awk 'NR==2{gsub(/G/,"",$4); print $4}'`);
    const sysdRes = await this.executor.exec(`command -v systemctl >/dev/null 2>&1 && echo yes || echo no`);
    const nginxRes = await this.executor.exec(`command -v nginx >/dev/null 2>&1 && echo yes || echo no`);
    const certRes = await this.executor.exec(`command -v certbot >/dev/null 2>&1 && echo yes || echo no`);
    const portRes = await this.executor.exec(`ss -tlnH 2>/dev/null | awk '{print $4}' | grep -E ':${port}$' || true`);
    const allIpsRes = await this.executor.exec(`hostname -I 2>/dev/null || true`);
    const pubIpRes = await this.executor.exec(`curl -fsS -4 --max-time 4 https://api.ipify.org 2>/dev/null || hostname -I 2>/dev/null | awk '{print $1}'`);
    const existRes = await this.executor.exec(`test -f ${MANIFEST_PATH} && echo yes || echo no`);

    const osName = osRes.stdout.trim() || 'Linux';
    const archRaw = archRes.stdout.trim();
    const arch = archRaw === 'aarch64' || archRaw === 'arm64' ? 'arm64' : archRaw === 'x86_64' || archRaw === 'amd64' ? 'amd64' : archRaw;
    const ramTotalMB = parseInt(ramRes.stdout.trim(), 10) || 0;
    const diskAvailGB = parseInt(diskRes.stdout.trim(), 10) || 0;
    const hasSystemd = sysdRes.stdout.trim() === 'yes';
    const hasNginx = nginxRes.stdout.trim() === 'yes';
    const hasCertbot = certRes.stdout.trim() === 'yes';
    const existingInstall = existRes.stdout.trim() === 'yes';
    const portInUse = portRes.stdout.trim().length > 0 && !existingInstall;

    const hostIPs = allIpsRes.stdout.trim().split(/\s+/).filter(Boolean);
    const publicIP = pubIpRes.stdout.trim().split(/\s+/)[0] || hostIPs[0] || '';
    const candidateIPs = new Set<string>([...hostIPs, ...(publicIP ? [publicIP] : [])]);

    if (arch !== 'amd64' && arch !== 'arm64') {
      errors.push(`Unsupported CPU architecture "${archRaw}". Supported: x86_64 (amd64) and aarch64 (arm64).`);
    }
    if (!hasSystemd) {
      errors.push('systemd is required on the target VPS for service lifecycle management.');
    }
    if (ramTotalMB > 0 && ramTotalMB < 256) {
      errors.push(`Insufficient RAM (${ramTotalMB} MB). Minimum 256 MB required.`);
    }
    if (diskAvailGB > 0 && diskAvailGB < 1) {
      errors.push(`Insufficient free disk space (${diskAvailGB} GB). Minimum 1 GB required.`);
    }
    if (portInUse) {
      errors.push(`Target port ${port} is already occupied by another service.`);
    }
    if (existingInstall) {
      warnings.push('Existing TSL Aegis installation detected; deploying will cleanly upgrade the binary and preserve data.');
    }

    let domainCheck: DomainCheckResult | undefined;
    if (domain && domain.trim()) {
      try {
        const clean = sanitizeDomain(domain);
        const dnsRes = await this.executor.exec(`getent ahosts ${shellSingleQuote(clean)} 2>/dev/null | awk '{print $1}' | sort -u || true`);
        const resolvedIPs = dnsRes.stdout
          .trim()
          .split('\n')
          .map((line) => line.trim().split(/\s+/)[0])
          .filter(Boolean);
        const uniqueResolved = Array.from(new Set(resolvedIPs));
        const dnsMatchesIP = uniqueResolved.some((ip) => candidateIPs.has(ip));

        const grepRes = await this.executor.exec(`grep -rn "server_name" /etc/nginx/sites-enabled/ /etc/nginx/conf.d/ 2>/dev/null || true`);
        const conflicts = detectNginxDomainConflicts(grepRes.stdout, clean);

        const certExistsRes = await this.executor.exec(`test -f ${shellSingleQuote(`/etc/letsencrypt/live/${clean}/fullchain.pem`)} && echo yes || echo no`);
        const existingCert = certExistsRes.stdout.trim() === 'yes';

        domainCheck = {
          domain: clean,
          dnsMatchesIP,
          resolvedIPs: uniqueResolved,
          nginxConflict: conflicts.length > 0,
          conflictDetails: conflicts,
          existingCert,
        };

        if (!hasNginx) {
          errors.push('Nginx is required on the VPS when deploying with a custom domain (or leave domain blank to use IP:Port).');
        }
        if (conflicts.length > 0) {
          errors.push(`Domain "${clean}" is already claimed by another Nginx server block: ${conflicts[0]}. Refusing to overwrite unrelated site.`);
        }
        if (!dnsMatchesIP) {
          warnings.push(`DNS for ${clean} resolved to [${uniqueResolved.join(', ') || 'none'}] which may not match VPS IP (${publicIP}). Certbot HTTPS issuance requires DNS to point to this VPS.`);
        }
        if (!hasCertbot && !existingCert) {
          warnings.push('Certbot not installed on VPS; Nginx will be configured for HTTP until Certbot is installed.');
        }
      } catch (e: any) {
        errors.push(e.message);
      }
    }

    return {
      ok: errors.length === 0,
      os: osName,
      arch,
      ramTotalMB,
      diskAvailGB,
      hasSystemd,
      hasNginx,
      hasCertbot,
      portAvailable: !portInUse,
      publicIP,
      domainCheck,
      existingInstall,
      warnings,
      errors,
    };
  }

  async deploy(opts: DeployOptions): Promise<DeployReport> {
    const logs: string[] = [];
    const emit = (m: string) => {
      logs.push(m);
      this.log(m);
    };

    const pre = await this.runPreflight(opts.port, opts.domain);
    if (!pre.ok) {
      return {
        success: false,
        serverUrl: '',
        resourcesCreated: [],
        logs,
        error: `Preflight checks failed: ${pre.errors.join(' | ')}`,
      };
    }

    const binName = `tsl-aegis-server-linux-${pre.arch}`;
    const localBin = path.join(this.serverBinDir, binName);
    if (!fs.existsSync(localBin)) {
      return {
        success: false,
        serverUrl: '',
        resourcesCreated: [],
        logs,
        error: `Bundled server binary not found at ${localBin}. Build server binaries first.`,
      };
    }

    const resourcesCreated: string[] = [];
    const bindAddr = opts.domain ? `127.0.0.1:${opts.port}` : `0.0.0.0:${opts.port}`;
    const publicURL = opts.domain
      ? `https://${sanitizeDomain(opts.domain)}`
      : `http://${opts.ssh.host}:${opts.port}`;

    try {
      emit(`Creating isolated directories (${INSTALL_BIN_DIR}, /etc/tsl-aegis, ${DATA_DIR})...`);
      const mk = await this.executor.exec(`mkdir -p ${INSTALL_BIN_DIR} /etc/tsl-aegis ${DATA_DIR}/backups && chmod 700 /etc/tsl-aegis ${DATA_DIR}`);
      if (mk.code !== 0) throw new Error(mk.stderr || 'Failed to create directories');

      // Stop service unconditionally if running so binary replacement never hits ETXTBSY
      await this.executor.exec(`systemctl stop ${SERVICE_NAME} 2>/dev/null || true`);

      emit(`Uploading ${binName} to ${INSTALL_BIN_PATH}...`);
      await this.executor.uploadFile(localBin, INSTALL_BIN_PATH, 0o755);
      resourcesCreated.push(INSTALL_BIN_PATH);

      const jwtSecret = crypto.randomBytes(32).toString('hex');
      const encKey = crypto.randomBytes(32).toString('hex');
      const configBody = [
        formatSystemdEnvLine('AEGIS_BIND_ADDR', bindAddr),
        formatSystemdEnvLine('AEGIS_DATA_DIR', DATA_DIR),
        formatSystemdEnvLine('AEGIS_PUBLIC_URL', publicURL),
        formatSystemdEnvLine('AEGIS_JWT_SECRET', jwtSecret),
        formatSystemdEnvLine('AEGIS_ENC_KEY', encKey),
        formatSystemdEnvLine('AEGIS_BOOTSTRAP_ADMIN_EMAIL', opts.adminEmail),
        formatSystemdEnvLine('AEGIS_BOOTSTRAP_ADMIN_PASSWORD', opts.adminPassword),
        formatSystemdEnvLine('AEGIS_BOOTSTRAP_ADMIN_NAME', opts.adminName),
      ].join('\n') + '\n';

      const hasConfig = await this.executor.exec(`test -f ${CONFIG_ENV_PATH} && echo yes || echo no`);
      if (hasConfig.stdout.trim() !== 'yes') {
        emit(`Writing isolated configuration to ${CONFIG_ENV_PATH} (chmod 0600)...`);
        await this.executor.writeText(CONFIG_ENV_PATH, configBody, 0o600);
        resourcesCreated.push(CONFIG_ENV_PATH);
      } else {
        emit(`Preserving existing ${CONFIG_ENV_PATH} secrets.`);
      }

      emit(`Installing systemd unit ${SYSTEMD_UNIT_PATH}...`);
      await this.executor.writeText(SYSTEMD_UNIT_PATH, buildSystemdUnit(), 0o644);
      resourcesCreated.push(SYSTEMD_UNIT_PATH);

      const startRes = await this.executor.exec(`systemctl daemon-reload && systemctl enable --now ${SERVICE_NAME}`);
      if (startRes.code !== 0) throw new Error(startRes.stderr || 'Failed to start tsl-aegis systemd service');
      emit('tsl-aegis.service enabled and started.');

      let nginxAvailable: string | undefined;
      let nginxEnabled: string | undefined;
      let finalUrl = opts.domain ? `http://${sanitizeDomain(opts.domain)}` : `http://${opts.ssh.host}:${opts.port}`;

      if (opts.domain && opts.domain.trim()) {
        const res = await this.configureIsolatedDomain(sanitizeDomain(opts.domain), opts.certEmail || opts.adminEmail, opts.port, pre.hasCertbot, emit);
        nginxAvailable = res.available;
        nginxEnabled = res.enabled;
        finalUrl = res.url;
        resourcesCreated.push(res.available, res.enabled);
      }

      const manifest: InstallManifest = {
        product: 'tsl-aegis',
        vendor: 'Thehackitect Solutions Limited',
        version: APP_VERSION,
        installedAt: new Date().toISOString(),
        port: opts.port,
        domain: opts.domain ? sanitizeDomain(opts.domain) : undefined,
        files: [INSTALL_BIN_PATH, CONFIG_ENV_PATH, MANIFEST_PATH],
        directories: [INSTALL_BIN_DIR, '/etc/tsl-aegis'],
        systemdUnit: SYSTEMD_UNIT_PATH,
        nginxAvailable,
        nginxEnabled,
        dataDir: DATA_DIR,
      };
      await this.executor.writeText(MANIFEST_PATH, JSON.stringify(manifest, null, 2) + '\n', 0o600);
      resourcesCreated.push(MANIFEST_PATH);

      const health = await this.executor.exec(
        `for i in 1 2 3 4 5; do out=$(curl -fsS http://127.0.0.1:${opts.port}/api/v1/health 2>/dev/null) && echo "$out" && break; sleep 1; done`
      );
      emit(`Health check: ${health.stdout.trim() || 'service starting'}`);

      return {
        success: true,
        serverUrl: finalUrl,
        resourcesCreated,
        logs,
      };
    } catch (err: any) {
      emit(`Deployment error: ${err.message}`);
      return {
        success: false,
        serverUrl: '',
        resourcesCreated,
        logs,
        error: err.message,
      };
    }
  }

  async configureIsolatedDomain(
    cleanDomain: string,
    certEmail: string,
    appPort: number,
    hasCertbot: boolean,
    emit: (m: string) => void
  ): Promise<{ available: string; enabled: string; url: string }> {
    const { available, enabled } = nginxPathsForDomain(cleanDomain);
    emit(`Writing isolated Nginx site ${available}...`);
    await this.executor.writeText(available, buildNginxBlock(cleanDomain, appPort, false), 0o644);
    await this.executor.exec(`ln -sfn ${shellSingleQuote(available)} ${shellSingleQuote(enabled)}`);

    // Validate Nginx BEFORE reload; rollback ONLY our files on failure
    const test1 = await this.executor.exec(`nginx -t`);
    if (test1.code !== 0) {
      await this.executor.exec(`rm -f ${shellSingleQuote(enabled)} ${shellSingleQuote(available)}`);
      throw new Error(`Nginx config validation failed (rolled back cleanly): ${test1.stderr}`);
    }
    await this.executor.exec(`systemctl reload nginx`);
    emit('Nginx validated (nginx -t) and reloaded for HTTP.');

    let sslReady = false;
    const certCheck = await this.executor.exec(`test -f ${shellSingleQuote(`/etc/letsencrypt/live/${cleanDomain}/fullchain.pem`)} && echo yes || echo no`);
    if (certCheck.stdout.trim() === 'yes') {
      sslReady = true;
    } else if (hasCertbot) {
      emit(`Requesting isolated Let's Encrypt TLS certificate for ${cleanDomain}...`);
      const cb = await this.executor.exec(
        `mkdir -p /var/www/html && certbot certonly --webroot -w /var/www/html -d ${shellSingleQuote(cleanDomain)} --non-interactive --agree-tos -m ${shellSingleQuote(certEmail)}`
      );
      if (cb.code === 0) {
        sslReady = true;
      } else {
        emit(`Certbot note (HTTP remains active): ${cb.stderr || cb.stdout}`);
      }
    }

    if (sslReady) {
      await this.executor.writeText(available, buildNginxBlock(cleanDomain, appPort, true), 0o644);
      const test2 = await this.executor.exec(`nginx -t`);
      if (test2.code === 0) {
        await this.executor.exec(`systemctl reload nginx`);
        emit(`HTTPS enabled and validated for https://${cleanDomain}.`);
        return { available, enabled, url: `https://${cleanDomain}` };
      }
      await this.executor.writeText(available, buildNginxBlock(cleanDomain, appPort, false), 0o644);
      await this.executor.exec(`systemctl reload nginx`);
    }
    return { available, enabled, url: `http://${cleanDomain}` };
  }

  async updateManifestDomain(domain: string, available: string, enabled: string): Promise<void> {
    const res = await this.executor.exec(`cat ${MANIFEST_PATH} 2>/dev/null || true`);
    if (!res.stdout.trim()) return;
    try {
      const m = JSON.parse(res.stdout) as InstallManifest;
      m.domain = domain;
      m.nginxAvailable = available;
      m.nginxEnabled = enabled;
      await this.executor.writeText(MANIFEST_PATH, JSON.stringify(m, null, 2) + '\n', 0o600);
    } catch {
      // ignore malformed manifest
    }
  }

  async serverAction(action: 'status' | 'start' | 'stop' | 'restart' | 'logs' | 'diagnose' | 'backup'): Promise<{ ok: boolean; output: string; active?: boolean }> {
    let cmd = '';
    switch (action) {
      case 'status':
        cmd = `systemctl is-active ${SERVICE_NAME}; echo "---"; systemctl status ${SERVICE_NAME} --no-pager -l | head -n 25`;
        break;
      case 'start':
        cmd = `systemctl start ${SERVICE_NAME} && systemctl is-active ${SERVICE_NAME}`;
        break;
      case 'stop':
        cmd = `systemctl stop ${SERVICE_NAME} && echo stopped`;
        break;
      case 'restart':
        cmd = `systemctl restart ${SERVICE_NAME} && systemctl is-active ${SERVICE_NAME}`;
        break;
      case 'logs':
        cmd = `journalctl -u ${SERVICE_NAME} -n 100 --no-pager`;
        break;
      case 'backup':
        cmd = `cp ${DATA_DIR}/aegis.db ${DATA_DIR}/backups/manual-$(date -u +%Y%m%d-%H%M%S).db && ls -lh ${DATA_DIR}/backups`;
        break;
      case 'diagnose':
        cmd = `echo "=== Service ==="; systemctl status ${SERVICE_NAME} --no-pager | head -n 15; echo "=== Manifest ==="; cat ${MANIFEST_PATH} 2>/dev/null || echo missing; echo "=== Nginx Test ==="; nginx -t 2>&1 || true`;
        break;
    }
    const res = await this.executor.exec(cmd);
    return {
      ok: res.code === 0,
      output: (res.stdout + '\n' + res.stderr).trim(),
      active: res.stdout.trim().startsWith('active'),
    };
  }

  async previewUninstall(): Promise<UninstallPreview> {
    const res = await this.executor.exec(`cat ${MANIFEST_PATH} 2>/dev/null || true`);
    if (!res.stdout.trim()) {
      return {
        installed: false,
        manifestPath: MANIFEST_PATH,
        resourcesToRemove: [],
        unrelatedPreservedNote: 'No TSL Aegis install manifest found on this VPS.',
      };
    }
    const m = JSON.parse(res.stdout) as InstallManifest;
    const list: string[] = [
      `systemd service: ${m.systemdUnit}`,
      ...m.files,
      ...m.directories,
      ...(m.nginxEnabled ? [m.nginxEnabled] : []),
      ...(m.nginxAvailable ? [m.nginxAvailable] : []),
    ];
    return {
      installed: true,
      manifestPath: MANIFEST_PATH,
      resourcesToRemove: list,
      unrelatedPreservedNote: 'Guaranteed Safe: Only resources listed in /etc/tsl-aegis/install-manifest.json will be removed. Unrelated Nginx sites, SSL certificates, databases, and services are never modified.',
    };
  }

  async uninstall(deleteData: boolean): Promise<{ ok: boolean; removed: string[]; logs: string[]; error?: string }> {
    const logs: string[] = [];
    const removed: string[] = [];
    const res = await this.executor.exec(`cat ${MANIFEST_PATH} 2>/dev/null || true`);
    if (!res.stdout.trim()) {
      return { ok: false, removed, logs, error: `Manifest ${MANIFEST_PATH} not found — refusing blind deletion.` };
    }
    const m = JSON.parse(res.stdout) as InstallManifest;

    const isSafePath = (p: string) =>
      p.startsWith('/opt/tsl-aegis') ||
      p.startsWith('/etc/tsl-aegis') ||
      p.startsWith('/var/lib/tsl-aegis') ||
      p === '/etc/systemd/system/tsl-aegis.service' ||
      p.startsWith('/etc/nginx/sites-available/tsl-aegis-') ||
      p.startsWith('/etc/nginx/sites-enabled/tsl-aegis-');

    logs.push('Stopping and disabling tsl-aegis.service...');
    await this.executor.exec(`systemctl disable --now ${SERVICE_NAME} || true`);

    const targets = [
      m.nginxEnabled,
      m.nginxAvailable,
      m.systemdUnit,
      ...m.files,
    ].filter((x): x is string => Boolean(x));

    for (const t of targets) {
      if (!isSafePath(t)) {
        logs.push(`SKIPPED unsafe path outside TSL Aegis namespace: ${t}`);
        continue;
      }
      await this.executor.exec(`rm -f ${shellSingleQuote(t)}`);
      removed.push(t);
      logs.push(`Removed ${t}`);
    }

    for (const d of m.directories) {
      if (!isSafePath(d)) continue;
      await this.executor.exec(`rm -rf ${shellSingleQuote(d)}`);
      removed.push(d);
      logs.push(`Removed directory ${d}`);
    }

    if (deleteData && isSafePath(m.dataDir)) {
      await this.executor.exec(`rm -rf ${shellSingleQuote(m.dataDir)}`);
      removed.push(m.dataDir);
      logs.push(`Removed data directory ${m.dataDir}`);
    } else {
      logs.push(`Preserved data directory ${m.dataDir}`);
    }

    await this.executor.exec(`systemctl daemon-reload`);
    if (m.nginxEnabled || m.nginxAvailable) {
      const nt = await this.executor.exec(`nginx -t && systemctl reload nginx`);
      logs.push(nt.code === 0 ? 'Reloaded Nginx cleanly (all other sites untouched).' : `Nginx reload note: ${nt.stderr}`);
    }

    return { ok: true, removed, logs };
  }
}
