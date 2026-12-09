import { execSync } from 'child_process';
import fs from 'fs';
import os from 'os';
import path from 'path';
import { describe, expect, it } from 'vitest';
import {
  MANIFEST_PATH,
  VPSDeployEngine,
  detectNginxDomainConflicts,
  formatSystemdEnvLine,
  sanitizeDomain,
} from './engine';
import { shellSingleQuote, wrapRemoteBash } from './executor';
import type { ExecResult, RemoteExecutor } from './types';

class MockExecutor implements RemoteExecutor {
  files = new Map<string, string>();
  commands: string[] = [];
  portOccupied = false;
  nginxSites = '';
  dnsResult = '203.0.113.10';
  publicIP = '203.0.113.10';
  hostIPs = '203.0.113.10 172.17.0.1';

  async exec(command: string): Promise<ExecResult> {
    this.commands.push(command);
    if (command.includes('/etc/os-release')) return { code: 0, stdout: 'Ubuntu 24.04.3 LTS\n', stderr: '' };
    if (command === 'uname -m') return { code: 0, stdout: 'x86_64\n', stderr: '' };
    if (command.includes('free -m')) return { code: 0, stdout: '4096\n', stderr: '' };
    if (command.includes('df -BG')) return { code: 0, stdout: '40\n', stderr: '' };
    if (command.includes('command -v systemctl')) return { code: 0, stdout: 'yes\n', stderr: '' };
    if (command.includes('command -v nginx')) return { code: 0, stdout: 'yes\n', stderr: '' };
    if (command.includes('command -v certbot')) return { code: 0, stdout: 'yes\n', stderr: '' };
    if (command.includes('ss -tlnH')) return { code: 0, stdout: this.portOccupied ? '0.0.0.0:8440\n' : '', stderr: '' };
    if (command.includes('api.ipify.org')) return { code: 0, stdout: `${this.publicIP}\n`, stderr: '' };
    if (command.includes('hostname -I')) return { code: 0, stdout: `${this.hostIPs}\n`, stderr: '' };
    if (command.includes(`test -f ${MANIFEST_PATH}`)) return { code: 0, stdout: this.files.has(MANIFEST_PATH) ? 'yes\n' : 'no\n', stderr: '' };
    if (command.includes('test -f /etc/tsl-aegis/config.env')) return { code: 0, stdout: this.files.has('/etc/tsl-aegis/config.env') ? 'yes\n' : 'no\n', stderr: '' };
    if (command.includes('getent ahosts')) return { code: 0, stdout: `${this.dnsResult}\n`, stderr: '' };
    if (command.includes('grep -rn "server_name"')) return { code: 0, stdout: this.nginxSites, stderr: '' };
    if (command.includes('test -f \'/etc/letsencrypt/live/')) return { code: 0, stdout: 'no\n', stderr: '' };
    if (command.includes(`cat ${MANIFEST_PATH}`)) return { code: 0, stdout: this.files.get(MANIFEST_PATH) || '', stderr: '' };
    if (command.startsWith('rm -f ') || command.startsWith('rm -rf ')) {
      const target = command.replace(/^rm -r?f\s+/, '').replace(/^'|'$/g, '').replace(/^"|"$/g, '');
      this.files.delete(target);
      return { code: 0, stdout: '', stderr: '' };
    }
    if (command.includes('curl -fsS')) return { code: 0, stdout: '{"status":"ok"}', stderr: '' };
    return { code: 0, stdout: 'active\n', stderr: '' };
  }

  async uploadFile(_localPath: string, remotePath: string): Promise<void> {
    this.files.set(remotePath, '<binary>');
  }

  async writeText(remotePath: string, content: string): Promise<void> {
    this.files.set(remotePath, content);
  }

  close() {}
}

describe('VPSDeployEngine isolation, quoting & safety', () => {
  it('validates domains strictly and rejects shell injection', () => {
    expect(sanitizeDomain('Aegis.TSLWeb.Site')).toBe('aegis.tslweb.site');
    expect(() => sanitizeDomain('bad; rm -rf /')).toThrow();
    expect(() => sanitizeDomain('../etc/passwd')).toThrow();
  });

  it('executes wrapped bash commands with $1/$2/$4, quotes, and base64 writeText cleanly on real bash', () => {
    const runReal = (cmd: string) =>
      execSync(wrapRemoteBash(cmd, 'root'), { encoding: 'utf8', shell: '/bin/sh' }).trim();

    // Exact preflight RAM & Disk & IP awk expressions must NOT lose $1/$2/$4!
    const ramOut = runReal(`free -m | awk '/^Mem:/{print $2}'`);
    expect(parseInt(ramOut, 10)).toBeGreaterThan(256);

    const diskOut = runReal(`df -BG / | awk 'NR==2{gsub(/G/,"",$4); print $4}'`);
    expect(parseInt(diskOut, 10)).toBeGreaterThan(0);

    const awkFirst = runReal(`printf '203.161.41.206 172.17.0.1\\n' | awk '{print $1}'`);
    expect(awkFirst).toBe('203.161.41.206');

    // Exact writeText command with special chars (quotes, $, backticks, single quotes)
    const tmpFile = path.join(os.tmpdir(), `aegis-quote-test-${Date.now()}`, 'config.env');
    const sampleContent = [
      formatSystemdEnvLine('AEGIS_BOOTSTRAP_ADMIN_NAME', 'TSL "Admin" $1 `test`'),
      formatSystemdEnvLine('AEGIS_BOOTSTRAP_ADMIN_PASSWORD', "P@ss'w0rd$#!"),
    ].join('\n') + '\n';
    const b64 = Buffer.from(sampleContent, 'utf8').toString('base64');
    const dir = path.posix.dirname(tmpFile);
    runReal(`mkdir -p ${shellSingleQuote(dir)} && printf '%s' ${shellSingleQuote(b64)} | base64 -d > ${shellSingleQuote(tmpFile)} && chmod 600 ${shellSingleQuote(tmpFile)}`);

    expect(fs.readFileSync(tmpFile, 'utf8')).toBe(sampleContent);
    fs.rmSync(dir, { recursive: true, force: true });
  });

  it('matches DNS IP cleanly even when VPS has multiple interface IPs (Docker + Public IP)', async () => {
    const exec = new MockExecutor();
    exec.hostIPs = '203.161.41.206 172.17.0.1';
    exec.publicIP = '203.161.41.206';
    exec.dnsResult = '203.161.41.206';
    const engine = new VPSDeployEngine(exec, os.tmpdir());

    const rep = await engine.runPreflight(8440, 'aegis.tslweb.site');
    expect(rep.ok).toBe(true);
    expect(rep.ramTotalMB).toBe(4096);
    expect(rep.diskAvailGB).toBe(40);
    expect(rep.publicIP).toBe('203.161.41.206');
    expect(rep.domainCheck?.dnsMatchesIP).toBe(true);
    expect(rep.warnings).toHaveLength(0);
  });

  it('detects conflicts with unrelated Nginx sites while ignoring own config', () => {
    const grepOut = [
      '/etc/nginx/sites-enabled/other-app.conf:    server_name aegis.tslweb.site www.other.com;',
      '/etc/nginx/sites-enabled/tsl-aegis-aegis.tslweb.site.conf:    server_name aegis.tslweb.site;',
      '/etc/nginx/sites-enabled/commented.conf:# server_name aegis.tslweb.site;',
    ].join('\n');
    const conflicts = detectNginxDomainConflicts(grepOut, 'aegis.tslweb.site');
    expect(conflicts).toHaveLength(1);
    expect(conflicts[0]).toContain('other-app.conf');
  });

  it('blocks preflight when port is occupied or domain conflicts with another project', async () => {
    const exec = new MockExecutor();
    exec.portOccupied = true;
    exec.nginxSites = '/etc/nginx/sites-enabled/client-site.conf: server_name aegis.example.com;';
    const engine = new VPSDeployEngine(exec, os.tmpdir());

    const rep = await engine.runPreflight(8440, 'aegis.example.com');
    expect(rep.ok).toBe(false);
    expect(rep.errors.some((e) => e.includes('already occupied'))).toBe(true);
    expect(rep.errors.some((e) => e.includes('already claimed by another Nginx'))).toBe(true);
  });

  it('deploys with manifest tracking and safely uninstalls without touching unrelated sites', async () => {
    const tmpBinDir = fs.mkdtempSync(path.join(os.tmpdir(), 'aegis-bin-'));
    fs.writeFileSync(path.join(tmpBinDir, 'tsl-aegis-server-linux-amd64'), 'fake-elf');

    const exec = new MockExecutor();
    exec.files.set('/etc/nginx/sites-enabled/unrelated-business.conf', 'server { server_name other.example.com; }');
    const engine = new VPSDeployEngine(exec, tmpBinDir);

    const deployRes = await engine.deploy({
      ssh: { host: '203.0.113.10', port: 22, username: 'root' },
      port: 8440,
      domain: 'aegis.tslweb.site',
      adminEmail: 'admin@tslweb.site',
      adminPassword: 'SuperPassword!26',
      adminName: 'TSL Admin',
    });

    expect(deployRes.success).toBe(true);
    expect(deployRes.serverUrl).toBe('https://aegis.tslweb.site');
    expect(exec.files.has(MANIFEST_PATH)).toBe(true);
    expect(exec.files.has('/etc/nginx/sites-available/tsl-aegis-aegis.tslweb.site.conf')).toBe(true);

    const preview = await engine.previewUninstall();
    expect(preview.installed).toBe(true);
    expect(preview.resourcesToRemove.some((r) => r.includes('tsl-aegis-aegis.tslweb.site.conf'))).toBe(true);

    const unRes = await engine.uninstall(false);
    expect(unRes.ok).toBe(true);
    expect(exec.files.has(MANIFEST_PATH)).toBe(false);
    expect(exec.files.has('/etc/nginx/sites-available/tsl-aegis-aegis.tslweb.site.conf')).toBe(false);
    expect(exec.files.has('/etc/nginx/sites-enabled/unrelated-business.conf')).toBe(true);
  });
});
