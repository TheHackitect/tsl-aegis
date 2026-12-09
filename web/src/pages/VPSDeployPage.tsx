import React, { useEffect, useState } from 'react';
import {
  Rocket, Server, ShieldCheck, CheckCircle2, AlertTriangle, Terminal,
  Play, Square, RotateCw, Trash2, Globe, Database, Stethoscope, ArrowRight,
} from 'lucide-react';
import type { DeployReport, PreflightReport, SSHConnectionConfig, UninstallPreview } from '../types/aegis';
import { setServerBaseUrl } from '../api/client';

interface VPSDeployPageProps {
  onServerReady?: (url: string) => void;
}

export const VPSDeployPage: React.FC<VPSDeployPageProps> = ({ onServerReady }) => {
  const bridge = window.aegisDesktop;

  const [host, setHost] = useState('');
  const [port, setPort] = useState(22);
  const [username, setUsername] = useState('root');
  const [authType, setAuthType] = useState<'password' | 'key'>('password');
  const [password, setPassword] = useState('');
  const [privateKey, setPrivateKey] = useState('');
  const [passphrase, setPassphrase] = useState('');

  const [appPort, setAppPort] = useState(8440);
  const [domain, setDomain] = useState('');
  const [certEmail, setCertEmail] = useState('');
  const [adminEmail, setAdminEmail] = useState('admin@tslweb.site');
  const [adminName, setAdminName] = useState('TSL Administrator');
  const [adminPassword, setAdminPassword] = useState('');

  const [preflight, setPreflight] = useState<PreflightReport | null>(null);
  const [deployReport, setDeployReport] = useState<DeployReport | null>(null);
  const [uninstallPreview, setUninstallPreview] = useState<UninstallPreview | null>(null);
  const [confirmDeleteData, setConfirmDeleteData] = useState(false);
  const [logs, setLogs] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [actionOutput, setActionOutput] = useState('');
  const [subTab, setSubTab] = useState<'deploy' | 'lifecycle'>('deploy');

  useEffect(() => {
    if (!bridge) return;
    return bridge.onDeployLog((line) => setLogs((prev) => [...prev, line]));
  }, [bridge]);

  if (!bridge) {
    return (
      <div className="p-6 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-3">
        <h2 className="text-lg font-bold flex items-center gap-2"><Rocket className="w-5 h-5 text-sky-400" /> Desktop VPS Deployer</h2>
        <p className="text-sm text-slate-400">
          The automated SSH VPS Deployment Wizard and Server Lifecycle Manager run natively inside the **TSL Aegis Desktop Controller** (Electron) so SSH credentials remain strictly in local memory and are never sent to a browser server.
        </p>
      </div>
    );
  }

  const sshConfig = (): SSHConnectionConfig => ({
    host: host.trim(),
    port,
    username: username.trim(),
    ...(authType === 'password' ? { password } : { privateKey, passphrase: passphrase || undefined }),
  });

  const runPreflight = async () => {
    setBusy(true);
    setLogs(['Running remote VPS preflight compatibility & isolation checks...']);
    setPreflight(null);
    setDeployReport(null);
    try {
      const rep = await bridge.preflightCheck(sshConfig(), appPort, domain.trim() || undefined);
      setPreflight(rep);
    } catch (e: any) {
      setLogs((l) => [...l, `ERROR: ${e.message}`]);
    } finally {
      setBusy(false);
    }
  };

  const runDeploy = async () => {
    if (adminPassword.length < 8) {
      setLogs((l) => [...l, 'ERROR: Initial administrator password must be at least 8 characters.']);
      return;
    }
    setBusy(true);
    setLogs(['Starting isolated TSL Aegis Server deployment...']);
    try {
      const rep = await bridge.deployServer({
        ssh: sshConfig(),
        port: appPort,
        domain: domain.trim() || undefined,
        certEmail: certEmail.trim() || adminEmail.trim(),
        adminEmail: adminEmail.trim(),
        adminPassword,
        adminName: adminName.trim() || 'TSL Administrator',
      });
      setDeployReport(rep);
    } catch (e: any) {
      setLogs((l) => [...l, `ERROR: ${e.message}`]);
    } finally {
      setBusy(false);
    }
  };

  const runLifecycle = async (action: 'status' | 'start' | 'stop' | 'restart' | 'logs' | 'diagnose' | 'backup') => {
    setBusy(true);
    setActionOutput(`Running ${action}...`);
    try {
      const res = await bridge.serverAction(sshConfig(), action);
      setActionOutput(res.output || (res.ok ? 'Completed.' : 'Failed.'));
    } catch (e: any) {
      setActionOutput(`Error: ${e.message}`);
    } finally {
      setBusy(false);
    }
  };

  const handleUpdateDomain = async () => {
    if (!domain.trim()) return;
    setBusy(true);
    setLogs([`Updating Nginx & TLS domain configuration for ${domain.trim()}...`]);
    try {
      const rep = await bridge.updateDomain(sshConfig(), domain.trim(), certEmail.trim() || adminEmail.trim(), appPort);
      setDeployReport(rep);
    } catch (e: any) {
      setLogs((l) => [...l, `ERROR: ${e.message}`]);
    } finally {
      setBusy(false);
    }
  };

  const handlePreviewUninstall = async () => {
    setBusy(true);
    try {
      const prev = await bridge.previewUninstall(sshConfig());
      setUninstallPreview(prev);
    } catch (e: any) {
      setActionOutput(`Uninstall preview error: ${e.message}`);
    } finally {
      setBusy(false);
    }
  };

  const handleConfirmUninstall = async () => {
    setBusy(true);
    try {
      const res = await bridge.uninstallServer(sshConfig(), confirmDeleteData);
      setActionOutput((res.logs || []).join('\n') + (res.error ? `\nERROR: ${res.error}` : '\nUninstall complete.'));
      setUninstallPreview(null);
    } catch (e: any) {
      setActionOutput(`Uninstall error: ${e.message}`);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-xl font-bold flex items-center gap-2">
            <Server className="w-5 h-5 text-sky-400" /> Self-Hosted VPS Deployment & Lifecycle Manager
          </h2>
          <p className="text-xs text-slate-400">
            SSH credentials stay strictly in memory (never saved to disk). All server files are strictly isolated under <code>/opt/tsl-aegis</code>, <code>/etc/tsl-aegis</code>, and <code>/var/lib/tsl-aegis</code>.
          </p>
        </div>
        <div className="flex gap-2">
          <button onClick={() => setSubTab('deploy')} className={`px-3 py-1.5 rounded-lg text-xs font-medium ${subTab === 'deploy' ? 'bg-sky-600 text-white' : 'bg-slate-800 text-slate-300'}`}>
            Deployment Wizard
          </button>
          <button onClick={() => setSubTab('lifecycle')} className={`px-3 py-1.5 rounded-lg text-xs font-medium ${subTab === 'lifecycle' ? 'bg-sky-600 text-white' : 'bg-slate-800 text-slate-300'}`}>
            Server Lifecycle & Safe Uninstall
          </button>
        </div>
      </div>

      {/* SSH Credentials Card */}
      <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
        <div className="text-sm font-semibold flex items-center gap-2">
          <ShieldCheck className="w-4 h-4 text-emerald-400" /> 1. Target Linux VPS SSH Connection (In-Memory Only)
        </div>
        <div className="grid grid-cols-1 md:grid-cols-4 gap-3">
          <input value={host} onChange={(e) => setHost(e.target.value)} placeholder="VPS IP or Hostname" className="md:col-span-2 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
          <input type="number" value={port} onChange={(e) => setPort(Number(e.target.value))} placeholder="SSH Port (22)" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
          <input value={username} onChange={(e) => setUsername(e.target.value)} placeholder="Username (root / sudo user)" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
        </div>
        <div className="flex items-center gap-4 text-xs">
          <label className="flex items-center gap-1.5"><input type="radio" checked={authType === 'password'} onChange={() => setAuthType('password')} /> Password</label>
          <label className="flex items-center gap-1.5"><input type="radio" checked={authType === 'key'} onChange={() => setAuthType('key')} /> SSH Private Key</label>
        </div>
        {authType === 'password' ? (
          <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} placeholder="SSH Password" className="w-full md:w-1/2 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
        ) : (
          <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
            <textarea rows={3} value={privateKey} onChange={(e) => setPrivateKey(e.target.value)} placeholder="-----BEGIN OPENSSH PRIVATE KEY-----" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg p-2.5 text-xs font-mono" />
            <input type="password" value={passphrase} onChange={(e) => setPassphrase(e.target.value)} placeholder="Key Passphrase (optional)" className="h-10 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
          </div>
        )}
      </div>

      {subTab === 'deploy' && (
        <div className="grid grid-cols-1 lg:grid-cols-2 gap-5">
          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
            <div className="text-sm font-semibold">2. Server Configuration & Optional Isolated Domain</div>
            <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
              <div>
                <label className="text-xs text-slate-400">Bind Port (Default 8440)</label>
                <input type="number" value={appPort} onChange={(e) => setAppPort(Number(e.target.value))} className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
              </div>
              <div>
                <label className="text-xs text-slate-400">Domain / Subdomain (Optional)</label>
                <input value={domain} onChange={(e) => setDomain(e.target.value)} placeholder="aegis.yourdomain.com (blank = IP:Port)" className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
              </div>
              <div>
                <label className="text-xs text-slate-400">Initial Super Admin Email</label>
                <input value={adminEmail} onChange={(e) => setAdminEmail(e.target.value)} className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
              </div>
              <div>
                <label className="text-xs text-slate-400">Initial Super Admin Password</label>
                <input type="password" value={adminPassword} onChange={(e) => setAdminPassword(e.target.value)} placeholder="8+ characters" className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
              </div>
              <div>
                <label className="text-xs text-slate-400">Administrator Name</label>
                <input value={adminName} onChange={(e) => setAdminName(e.target.value)} className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
              </div>
              <div>
                <label className="text-xs text-slate-400">Let's Encrypt Email (if domain set)</label>
                <input value={certEmail} onChange={(e) => setCertEmail(e.target.value)} placeholder="Defaults to Admin Email" className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
              </div>
            </div>

            <div className="flex flex-wrap gap-2 pt-2">
              <button disabled={busy || !host} onClick={runPreflight} className="px-4 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 text-white text-xs font-medium disabled:opacity-40">
                Step A: Run Preflight & Conflict Check
              </button>
              <button disabled={busy || !preflight?.ok} onClick={runDeploy} className="flex items-center gap-1.5 px-4 py-2 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white text-xs font-medium disabled:opacity-40">
                <Rocket className="w-3.5 h-3.5" /> Step B: Deploy Server
              </button>
            </div>

            {preflight && (
              <div className={`p-3.5 rounded-xl border text-xs space-y-1.5 ${preflight.ok ? 'bg-emerald-500/10 border-emerald-500/30' : 'bg-red-500/10 border-red-500/30'}`}>
                <div className="font-semibold flex items-center gap-1.5">
                  {preflight.ok ? <CheckCircle2 className="w-4 h-4 text-emerald-400" /> : <AlertTriangle className="w-4 h-4 text-red-400" />}
                  Preflight {preflight.ok ? 'Passed' : 'Blocked'} — {preflight.os} ({preflight.arch})
                </div>
                <div className="text-slate-300">
                  RAM: {preflight.ramTotalMB} MB • Free Disk: {preflight.diskAvailGB} GB • Public IP: {preflight.publicIP} • Port {appPort}: {preflight.portAvailable ? 'Available' : 'In Use'}
                </div>
                <div className="text-slate-300">
                  systemd: {preflight.hasSystemd ? 'Yes' : 'No'} • Nginx: {preflight.hasNginx ? 'Yes' : 'No'} • Certbot: {preflight.hasCertbot ? 'Yes' : 'No'}
                </div>
                {preflight.domainCheck && (
                  <div className="text-slate-300">
                    Domain {preflight.domainCheck.domain}: DNS {preflight.domainCheck.dnsMatchesIP ? 'matches VPS' : 'mismatch'} • Nginx Conflict: {preflight.domainCheck.nginxConflict ? 'YES (blocked)' : 'None'}
                  </div>
                )}
                {preflight.warnings.map((w, i) => <div key={i} className="text-amber-300">Warning: {w}</div>)}
                {preflight.errors.map((e, i) => <div key={i} className="text-red-300">Error: {e}</div>)}
              </div>
            )}

            {deployReport && (
              <div className={`p-3.5 rounded-xl border text-xs space-y-2 ${deployReport.success ? 'bg-sky-500/10 border-sky-500/30' : 'bg-red-500/10 border-red-500/30'}`}>
                <div className="font-semibold">{deployReport.success ? `Deployed Successfully: ${deployReport.serverUrl}` : `Deployment Failed: ${deployReport.error}`}</div>
                {deployReport.resourcesCreated.length > 0 && (
                  <div>
                    <div className="text-slate-400 mb-1">Manifest-Tracked Resources Created:</div>
                    <ul className="list-disc pl-4 font-mono text-[11px] space-y-0.5">
                      {deployReport.resourcesCreated.map((r) => <li key={r}>{r}</li>)}
                    </ul>
                  </div>
                )}
                {deployReport.success && (
                  <button
                    onClick={() => {
                      setServerBaseUrl(deployReport.serverUrl);
                      onServerReady?.(deployReport.serverUrl);
                    }}
                    className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-medium"
                  >
                    Connect Desktop Controller to {deployReport.serverUrl} <ArrowRight className="w-3.5 h-3.5" />
                  </button>
                )}
              </div>
            )}
          </div>

          <div className="p-5 rounded-xl bg-slate-950 border border-slate-800 flex flex-col">
            <div className="text-xs font-semibold text-sky-400 flex items-center gap-1.5 mb-2">
              <Terminal className="w-4 h-4" /> Deployment Progress Console
            </div>
            <pre className="flex-1 min-h-[300px] max-h-[440px] overflow-y-auto terminal-scroll text-[11px] font-mono text-slate-300 whitespace-pre-wrap">
              {logs.length > 0 ? logs.join('\n') : 'Enter SSH details and run Preflight Check to begin.'}
            </pre>
          </div>
        </div>
      )}

      {subTab === 'lifecycle' && (
        <div className="space-y-5">
          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
            <div className="text-sm font-semibold">Service & Domain Management</div>
            <div className="flex flex-wrap gap-2">
              <button disabled={busy || !host} onClick={() => runLifecycle('status')} className="px-3 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 text-white text-xs">Health & Status</button>
              <button disabled={busy || !host} onClick={() => runLifecycle('start')} className="flex items-center gap-1 px-3 py-2 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white text-xs"><Play className="w-3.5 h-3.5" /> Start</button>
              <button disabled={busy || !host} onClick={() => runLifecycle('stop')} className="flex items-center gap-1 px-3 py-2 rounded-lg bg-amber-600 hover:bg-amber-500 text-white text-xs"><Square className="w-3.5 h-3.5" /> Stop</button>
              <button disabled={busy || !host} onClick={() => runLifecycle('restart')} className="flex items-center gap-1 px-3 py-2 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs"><RotateCw className="w-3.5 h-3.5" /> Restart</button>
              <button disabled={busy || !host} onClick={() => runLifecycle('logs')} className="flex items-center gap-1 px-3 py-2 rounded-lg bg-indigo-600 hover:bg-indigo-500 text-white text-xs"><Terminal className="w-3.5 h-3.5" /> View Logs</button>
              <button disabled={busy || !host} onClick={() => runLifecycle('backup')} className="flex items-center gap-1 px-3 py-2 rounded-lg bg-teal-600 hover:bg-teal-500 text-white text-xs"><Database className="w-3.5 h-3.5" /> Trigger Backup</button>
              <button disabled={busy || !host} onClick={() => runLifecycle('diagnose')} className="flex items-center gap-1 px-3 py-2 rounded-lg bg-slate-700 hover:bg-slate-600 text-white text-xs"><Stethoscope className="w-3.5 h-3.5" /> Diagnose</button>
            </div>

            <div className="flex flex-wrap items-center gap-2 pt-3 border-t border-slate-200 dark:border-slate-800">
              <Globe className="w-4 h-4 text-sky-400" />
              <input value={domain} onChange={(e) => setDomain(e.target.value)} placeholder="Add or update domain (e.g. aegis.yourdomain.com)" className="flex-1 min-w-[220px] bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
              <button disabled={busy || !host || !domain} onClick={handleUpdateDomain} className="px-3.5 py-2 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-medium">
                Configure Isolated Nginx & HTTPS
              </button>
            </div>

            <div className="pt-3 border-t border-slate-200 dark:border-slate-800 space-y-3">
              <div className="flex items-center justify-between">
                <div>
                  <div className="text-xs font-semibold text-red-400">Safe Manifest-Tracked Uninstallation</div>
                  <div className="text-[11px] text-slate-400">Inspects <code>/etc/tsl-aegis/install-manifest.json</code> and removes ONLY TSL Aegis resources — unrelated Nginx sites, certs, and services are never touched.</div>
                </div>
                <button disabled={busy || !host} onClick={handlePreviewUninstall} className="flex items-center gap-1.5 px-3 py-2 rounded-lg bg-red-600/20 hover:bg-red-600/30 border border-red-500/40 text-red-300 text-xs font-medium">
                  <Trash2 className="w-3.5 h-3.5" /> Preview Uninstall
                </button>
              </div>

              {uninstallPreview && (
                <div className="p-4 rounded-xl bg-red-500/10 border border-red-500/30 text-xs space-y-2">
                  <div className="font-semibold text-red-300">Pre-Uninstallation Report ({uninstallPreview.resourcesToRemove.length} TSL Aegis resources)</div>
                  <ul className="list-disc pl-4 font-mono text-[11px] text-slate-300 space-y-0.5">
                    {uninstallPreview.resourcesToRemove.map((r) => <li key={r}>{r}</li>)}
                  </ul>
                  <p className="text-emerald-300">{uninstallPreview.unrelatedPreservedNote}</p>
                  <label className="flex items-center gap-2 text-slate-200">
                    <input type="checkbox" checked={confirmDeleteData} onChange={(e) => setConfirmDeleteData(e.target.checked)} />
                    Also delete <code>/var/lib/tsl-aegis</code> database & backups
                  </label>
                  <div className="flex gap-2">
                    <button onClick={handleConfirmUninstall} className="px-3.5 py-2 rounded-lg bg-red-600 hover:bg-red-500 text-white text-xs font-semibold">Confirm Clean Uninstall</button>
                    <button onClick={() => setUninstallPreview(null)} className="px-3.5 py-2 rounded-lg bg-slate-800 text-slate-300 text-xs">Cancel</button>
                  </div>
                </div>
              )}
            </div>
          </div>

          {actionOutput && (
            <pre className="p-4 rounded-xl bg-slate-950 border border-slate-800 text-[11px] font-mono text-slate-300 whitespace-pre-wrap max-h-80 overflow-y-auto terminal-scroll">
              {actionOutput}
            </pre>
          )}
        </div>
      )}
    </div>
  );
};
