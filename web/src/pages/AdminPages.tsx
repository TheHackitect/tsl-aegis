import React, { useEffect, useState } from 'react';
import {
  ShieldAlert, CheckCircle2, Key, Plus, Copy, Trash2, Users, Mail,
  Database, BookOpen, Lock, RefreshCw, Download, RotateCcw,
} from 'lucide-react';
import { apiFetch, getServerBaseUrl } from '../api/client';
import type { AuditLog, BackupInfo, DeviceGroup, EnrollmentToken, SecurityEvent, SMTPConfig, User } from '../types/aegis';

export const SecurityAuditPage: React.FC = () => {
  const [events, setEvents] = useState<SecurityEvent[]>([]);
  const [logs, setLogs] = useState<AuditLog[]>([]);
  const [chainStatus, setChainStatus] = useState<{ valid: boolean; entries: number; broken_id: number } | null>(null);

  const load = async () => {
    const [eRes, aRes] = await Promise.all([
      apiFetch<{ events: SecurityEvent[] }>('/api/v1/events?limit=100'),
      apiFetch<{ logs: AuditLog[] }>('/api/v1/audit?limit=100').catch(() => ({ logs: [] })),
    ]);
    setEvents(eRes.events || []);
    setLogs(aRes.logs || []);
  };

  useEffect(() => { load(); }, []);

  const verifyChain = async () => {
    const res = await apiFetch<{ valid: boolean; entries: number; broken_id: number }>('/api/v1/audit/verify');
    setChainStatus(res);
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div>
          <h2 className="text-xl font-bold flex items-center gap-2"><ShieldAlert className="w-5 h-5 text-amber-400" /> Security Events & Tamper-Evident Audit Chain</h2>
          <p className="text-xs text-slate-400">Real-time tamper alerts, geofence transitions, and cryptographically chained administrative audit trail.</p>
        </div>
        <div className="flex gap-2">
          <button onClick={verifyChain} className="flex items-center gap-1.5 px-3 py-2 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white text-xs font-medium">
            <CheckCircle2 className="w-3.5 h-3.5" /> Verify Audit Hash Chain
          </button>
          <button onClick={load} className="p-2 rounded-lg border border-slate-700 hover:bg-slate-800"><RefreshCw className="w-4 h-4" /></button>
        </div>
      </div>

      {chainStatus && (
        <div className={`p-3 rounded-xl border text-xs ${chainStatus.valid ? 'bg-emerald-500/10 border-emerald-500/30 text-emerald-300' : 'bg-red-500/10 border-red-500/30 text-red-300'}`}>
          Audit Chain Integrity: <strong>{chainStatus.valid ? 'VERIFIED INTACT' : `TAMPER DETECTED AT ENTRY #${chainStatus.broken_id}`}</strong> ({chainStatus.entries} chained entries verified).
        </div>
      )}

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-5">
        <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
          <h3 className="text-sm font-semibold mb-3">Security & Fleet Alerts</h3>
          <div className="space-y-2 max-h-[460px] overflow-y-auto">
            {events.map((ev) => (
              <div key={ev.id} className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 flex items-start justify-between gap-2">
                <div className="text-xs space-y-0.5">
                  <div className="flex items-center gap-2">
                    <span className={`px-1.5 py-0.5 rounded text-[10px] uppercase font-bold ${ev.severity === 'critical' ? 'bg-red-500/20 text-red-400' : ev.severity === 'warning' ? 'bg-amber-500/20 text-amber-400' : 'bg-sky-500/20 text-sky-400'}`}>
                      {ev.severity}
                    </span>
                    <span className="font-semibold">{ev.title}</span>
                  </div>
                  <div className="text-slate-400">{ev.device_name || ev.device_id || 'System'} • {new Date(ev.created_at).toLocaleString()}</div>
                </div>
                {!ev.acknowledged && (
                  <button
                    onClick={async () => { await apiFetch(`/api/v1/events/${ev.id}/ack`, { method: 'POST' }); load(); }}
                    className="px-2 py-1 rounded bg-slate-800 hover:bg-slate-700 text-slate-200 text-[11px]"
                  >
                    Ack
                  </button>
                )}
              </div>
            ))}
            {events.length === 0 && <div className="text-xs text-slate-500">No security events logged yet.</div>}
          </div>
        </div>

        <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
          <h3 className="text-sm font-semibold mb-3">Administrative Audit Trail</h3>
          <div className="space-y-2 max-h-[460px] overflow-y-auto text-xs">
            {logs.map((a) => (
              <div key={a.id} className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800">
                <div className="flex justify-between font-medium">
                  <span className="text-sky-400 font-mono">{a.action}</span>
                  <span className="text-slate-500">{new Date(a.created_at).toLocaleString()}</span>
                </div>
                <div className="text-slate-400 mt-0.5">
                  Actor: {a.actor_email} ({a.actor_role || 'system'}) • Target: {a.target_type}/{a.target_id} • IP {a.ip}
                </div>
                <div className="font-mono text-[10px] text-slate-500 truncate mt-0.5">hash: {a.entry_hash}</div>
              </div>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
};

export const GroupsTokensPage: React.FC = () => {
  const [groups, setGroups] = useState<DeviceGroup[]>([]);
  const [tokens, setTokens] = useState<EnrollmentToken[]>([]);
  const [groupName, setGroupName] = useState('');
  const [groupDesc, setGroupDesc] = useState('');
  const [tokLabel, setTokLabel] = useState('New Device Enrollment');
  const [tokGroup, setTokGroup] = useState('');
  const [tokUses, setTokUses] = useState(5);
  const [copied, setCopied] = useState('');

  const load = async () => {
    const [gRes, tRes] = await Promise.all([
      apiFetch<{ groups: DeviceGroup[] }>('/api/v1/groups'),
      apiFetch<{ tokens: EnrollmentToken[] }>('/api/v1/enrollment-tokens').catch(() => ({ tokens: [] })),
    ]);
    setGroups(gRes.groups || []);
    setTokens(tRes.tokens || []);
  };

  useEffect(() => { load(); }, []);

  return (
    <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
      <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
        <h3 className="text-sm font-semibold">Device Groups</h3>
        <form
          onSubmit={async (e) => {
            e.preventDefault();
            if (!groupName.trim()) return;
            await apiFetch('/api/v1/groups', { method: 'POST', body: JSON.stringify({ name: groupName, description: groupDesc }) });
            setGroupName('');
            setGroupDesc('');
            load();
          }}
          className="flex gap-2"
        >
          <input value={groupName} onChange={(e) => setGroupName(e.target.value)} placeholder="Group Name" className="flex-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
          <input value={groupDesc} onChange={(e) => setGroupDesc(e.target.value)} placeholder="Description" className="flex-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
          <button type="submit" className="px-3 py-2 rounded-lg bg-sky-600 text-white text-xs"><Plus className="w-4 h-4" /></button>
        </form>
        <div className="space-y-2">
          {groups.map((g) => (
            <div key={g.id} className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 flex items-center justify-between text-xs">
              <div>
                <div className="font-semibold">{g.name} <span className="text-slate-400 font-normal">({g.device_count} devices)</span></div>
                <div className="text-slate-500">{g.description || 'No description'}</div>
              </div>
              <button onClick={async () => { await apiFetch(`/api/v1/groups/${g.id}`, { method: 'DELETE' }); load(); }} className="text-red-400 hover:text-red-300"><Trash2 className="w-4 h-4" /></button>
            </div>
          ))}
        </div>
      </div>

      <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
        <h3 className="text-sm font-semibold flex items-center gap-2"><Key className="w-4 h-4 text-sky-400" /> Device Enrollment Tokens</h3>
        <form
          onSubmit={async (e) => {
            e.preventDefault();
            await apiFetch('/api/v1/enrollment-tokens', { method: 'POST', body: JSON.stringify({ label: tokLabel, group_id: tokGroup, max_uses: tokUses, ttl_hours: 48 }) });
            load();
          }}
          className="grid grid-cols-1 md:grid-cols-3 gap-2"
        >
          <input value={tokLabel} onChange={(e) => setTokLabel(e.target.value)} placeholder="Label" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 text-xs" />
          <select value={tokGroup} onChange={(e) => setTokGroup(e.target.value)} className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-2 py-2 text-xs">
            <option value="">No Group</option>
            {groups.map((g) => <option key={g.id} value={g.id}>{g.name}</option>)}
          </select>
          <div className="flex gap-2">
            <input type="number" min={1} max={100} value={tokUses} onChange={(e) => setTokUses(Number(e.target.value))} className="w-16 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-2 py-2 text-xs" />
            <button type="submit" className="flex-1 px-3 py-2 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white text-xs font-medium">Generate</button>
          </div>
        </form>
        <div className="space-y-2 max-h-96 overflow-y-auto">
          {tokens.map((t) => (
            <div key={t.token} className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-xs space-y-1">
              <div className="flex items-center justify-between">
                <span className="font-mono font-bold text-sky-400">{t.token}</span>
                <div className="flex items-center gap-2">
                  <button
                    onClick={() => { navigator.clipboard.writeText(t.token); setCopied(t.token); setTimeout(() => setCopied(''), 2000); }}
                    className="flex items-center gap-1 text-slate-400 hover:text-white"
                  >
                    <Copy className="w-3.5 h-3.5" /> {copied === t.token ? 'Copied' : 'Copy'}
                  </button>
                  {!t.revoked && (
                    <button onClick={async () => { await apiFetch(`/api/v1/enrollment-tokens/${t.token}`, { method: 'DELETE' }); load(); }} className="text-red-400">Revoke</button>
                  )}
                </div>
              </div>
              <div className="text-slate-500">
                {t.label} • Uses: {t.uses}/{t.max_uses} • {t.revoked ? 'REVOKED' : `Expires ${new Date(t.expires_at).toLocaleString()}`}
              </div>
              <div className="font-mono text-[10px] text-slate-400 bg-black/20 p-1.5 rounded">
                tsl-aegis-pc-agent enroll --server {getServerBaseUrl()} --token {t.token}
              </div>
            </div>
          ))}
        </div>
      </div>
    </div>
  );
};

export const UsersSettingsPage: React.FC<{ currentUser: User; onRefreshUser: () => void }> = ({ currentUser, onRefreshUser }) => {
  const [users, setUsers] = useState<User[]>([]);
  const [backups, setBackups] = useState<BackupInfo[]>([]);
  const [smtp, setSmtp] = useState<SMTPConfig>({ host: '', port: 587, username: '', password: '', from: 'no-reply@tslweb.site', use_tls: true });
  const [newEmail, setNewEmail] = useState('');
  const [newName, setNewName] = useState('');
  const [newPass, setNewPass] = useState('');
  const [newRole, setNewRole] = useState<'admin' | 'operator' | 'viewer'>('operator');
  const [msg, setMsg] = useState('');

  const load = async () => {
    const [uRes, sRes, bRes] = await Promise.all([
      apiFetch<{ users: User[] }>('/api/v1/users').catch(() => ({ users: [] })),
      apiFetch<{ smtp: SMTPConfig }>('/api/v1/settings/smtp').catch(() => ({ smtp })),
      apiFetch<{ backups: BackupInfo[] }>('/api/v1/backups').catch(() => ({ backups: [] })),
    ]);
    setUsers(uRes.users || []);
    if (sRes.smtp) setSmtp({ ...sRes.smtp, password: '' });
    setBackups(bRes.backups || []);
  };

  useEffect(() => { load(); }, []);

  return (
    <div className="space-y-6">
      {msg && <div className="p-3 rounded-xl bg-sky-500/10 border border-sky-500/30 text-sky-300 text-xs">{msg}</div>}

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
          <h3 className="text-sm font-semibold flex items-center gap-2"><Mail className="w-4 h-4 text-sky-400" /> SMTP Configuration (OTP & Password Recovery)</h3>
          <div className="grid grid-cols-2 gap-2 text-xs">
            <input value={smtp.host} onChange={(e) => setSmtp({ ...smtp, host: e.target.value })} placeholder="SMTP Host (smtp.mailgun.org)" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2" />
            <input type="number" value={smtp.port} onChange={(e) => setSmtp({ ...smtp, port: Number(e.target.value) })} placeholder="Port (587 / 465)" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2" />
            <input value={smtp.username} onChange={(e) => setSmtp({ ...smtp, username: e.target.value })} placeholder="SMTP Username" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2" />
            <input type="password" value={smtp.password || ''} onChange={(e) => setSmtp({ ...smtp, password: e.target.value })} placeholder="SMTP Password (blank = keep)" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2" />
            <input value={smtp.from} onChange={(e) => setSmtp({ ...smtp, from: e.target.value })} placeholder="From Address" className="col-span-2 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2" />
          </div>
          <div className="flex flex-wrap items-center gap-3 text-xs">
            <label className="flex items-center gap-1.5"><input type="checkbox" checked={smtp.use_tls} onChange={(e) => setSmtp({ ...smtp, use_tls: e.target.checked })} /> Use TLS / STARTTLS</label>
            <button onClick={async () => { await apiFetch('/api/v1/settings/smtp', { method: 'PUT', body: JSON.stringify(smtp) }); setMsg('SMTP configuration saved (password encrypted at rest).'); }} className="px-3 py-1.5 rounded-lg bg-sky-600 text-white font-medium">Save SMTP</button>
            <button onClick={async () => { try { await apiFetch('/api/v1/settings/smtp/test', { method: 'POST', body: JSON.stringify({ to: currentUser.email }) }); setMsg(`Test email sent to ${currentUser.email}`); } catch (e: any) { setMsg(e.message); } }} className="px-3 py-1.5 rounded-lg bg-slate-800 text-slate-200">Send Test Email</button>
          </div>
          <div className="pt-3 border-t border-slate-200 dark:border-slate-800 flex items-center justify-between text-xs">
            <span className="flex items-center gap-1.5"><Lock className="w-4 h-4 text-emerald-400" /> Email OTP Two-Factor Auth (Your Account)</span>
            <button
              onClick={async () => {
                try {
                  await apiFetch('/api/v1/auth/me/mfa', { method: 'PUT', body: JSON.stringify({ enabled: !currentUser.mfa_enabled }) });
                  onRefreshUser();
                  setMsg(`MFA ${!currentUser.mfa_enabled ? 'enabled' : 'disabled'}.`);
                } catch (e: any) { setMsg(e.message); }
              }}
              className={`px-3 py-1.5 rounded-lg font-medium ${currentUser.mfa_enabled ? 'bg-emerald-600 text-white' : 'bg-slate-800 text-slate-300'}`}
            >
              {currentUser.mfa_enabled ? 'MFA Active' : 'Enable MFA'}
            </button>
          </div>
        </div>

        <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
          <div className="flex items-center justify-between">
            <h3 className="text-sm font-semibold flex items-center gap-2"><Database className="w-4 h-4 text-emerald-400" /> Database Hot Backups & Recovery</h3>
            {currentUser.role === 'super_admin' && (
              <button onClick={async () => { await apiFetch('/api/v1/backups', { method: 'POST' }); setMsg('Hot SQLite backup created.'); load(); }} className="px-3 py-1.5 rounded-lg bg-emerald-600 text-white text-xs font-medium">Create Backup</button>
            )}
          </div>
          <div className="space-y-2 max-h-56 overflow-y-auto text-xs">
            {backups.map((b) => (
              <div key={b.filename} className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 flex items-center justify-between">
                <div>
                  <div className="font-mono font-medium">{b.filename}</div>
                  <div className="text-slate-500">{(b.size_bytes / 1024).toFixed(1)} KB • {new Date(b.created_at).toLocaleString()}</div>
                </div>
                {currentUser.role === 'super_admin' && (
                  <div className="flex gap-2">
                    <a href={`${getServerBaseUrl()}/api/v1/backups/${b.filename}/download`} target="_blank" rel="noreferrer" className="text-sky-400"><Download className="w-4 h-4" /></a>
                    <button onClick={async () => { if (!confirm(`Restore ${b.filename}?`)) return; await apiFetch(`/api/v1/backups/${b.filename}/restore`, { method: 'POST' }); setMsg(`Restored ${b.filename}`); }} className="text-amber-400"><RotateCcw className="w-4 h-4" /></button>
                  </div>
                )}
              </div>
            ))}
            {backups.length === 0 && <div className="text-slate-500">No backups created yet.</div>}
          </div>
        </div>
      </div>

      {currentUser.role === 'super_admin' && (
        <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
          <h3 className="text-sm font-semibold flex items-center gap-2"><Users className="w-4 h-4 text-sky-400" /> Administrators & Role-Based Access Control (RBAC)</h3>
          <form
            onSubmit={async (e) => {
              e.preventDefault();
              await apiFetch('/api/v1/users', { method: 'POST', body: JSON.stringify({ email: newEmail, name: newName, password: newPass, role: newRole }) });
              setNewEmail(''); setNewName(''); setNewPass('');
              setMsg('Administrator account created.');
              load();
            }}
            className="grid grid-cols-1 md:grid-cols-5 gap-2 text-xs"
          >
            <input required value={newName} onChange={(e) => setNewName(e.target.value)} placeholder="Full Name" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2" />
            <input required type="email" value={newEmail} onChange={(e) => setNewEmail(e.target.value)} placeholder="Email" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2" />
            <input required type="password" minLength={8} value={newPass} onChange={(e) => setNewPass(e.target.value)} placeholder="Password (8+)" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2" />
            <select value={newRole} onChange={(e) => setNewRole(e.target.value as any)} className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-2 py-2">
              <option value="admin">admin</option>
              <option value="operator">operator</option>
              <option value="viewer">viewer</option>
            </select>
            <button type="submit" className="rounded-lg bg-sky-600 text-white font-medium py-2">Add User</button>
          </form>
          <div className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
            {users.map((u) => (
              <div key={u.id} className="py-2.5 flex items-center justify-between">
                <div>
                  <span className="font-semibold">{u.name}</span> <span className="text-slate-400">({u.email})</span>
                  <span className="ml-2 px-2 py-0.5 rounded bg-sky-500/15 text-sky-400 font-mono text-[10px]">{u.role}</span>
                </div>
                {u.id !== currentUser.id && (
                  <button onClick={async () => { await apiFetch(`/api/v1/users/${u.id}`, { method: 'DELETE' }); load(); }} className="text-red-400">Delete</button>
                )}
              </div>
            ))}
          </div>
        </div>
      )}
    </div>
  );
};

export const GuidesPage: React.FC = () => (
  <div className="space-y-5 max-w-4xl">
    <div>
      <h2 className="text-xl font-bold flex items-center gap-2"><BookOpen className="w-5 h-5 text-sky-400" /> Operator & Deployment Guides</h2>
      <p className="text-xs text-slate-400">Built-in documentation for TSL Aegis — Thehackitect Solutions Limited (https://tslweb.site)</p>
    </div>

    {[
      {
        title: '1. Enrolling an Android Device (Standard & Root-Enhanced)',
        body: `1. Open Groups & Enrollment Tokens and generate a new enrollment code (AEGIS-XXXX-XXXX-XXXX).
2. Install tsl-aegis-client.apk (package: site.tslweb.aegis.client) on the Android device.
3. Open TSL Aegis Client, enter your Server URL (${getServerBaseUrl()}) and the enrollment token, then tap Enroll.
4. Review and grant the requested permissions (Notifications, Location, Battery Optimization exemption).
5. On rooted devices, TSL Aegis automatically detects su and lets you explicitly authorize root diagnostics and audited shell commands.`,
      },
      {
        title: '2. Maximum Legitimate Anti-Tamper Protection (Android Enterprise Device Owner)',
        body: `To block unauthorized software factory resets, uninstalls, and safe-boot tampering, provision TSL Aegis Client as Device Owner on a fresh/account-free device via ADB:
  adb shell dpm set-device-owner site.tslweb.aegis.client/.admin.AegisDeviceAdminReceiver

Important Security Boundary: No Android app (even with Device Owner or root) can permanently block physical bootloader flashing, EDL/BROM hardware flashing, or recovery wipes. TSL Aegis layers Device Owner restrictions with tamper alerts, lost mode, and fast re-enrollment.`,
      },
      {
        title: '3. Enrolling Linux / Windows / macOS Desktops (Remote PC Agent)',
        body: `Download tsl-aegis-pc-agent for your OS from GitHub Releases and run:
  tsl-aegis-pc-agent enroll --server ${getServerBaseUrl()} --token AEGIS-XXXX-XXXX-XXXX
  tsl-aegis-pc-agent run`,
      },
      {
        title: '4. Automated VPS Deployment & Zero-Collateral Server Isolation',
        body: `Use the TSL Aegis Desktop Controller -> VPS Deployment Wizard. It performs full preflight checks (OS, RAM, disk, ports, DNS, existing Nginx sites & SSL certificates) before installing exclusively under /opt/tsl-aegis, /etc/tsl-aegis, and /var/lib/tsl-aegis. Uninstallation reads /etc/tsl-aegis/install-manifest.json and never modifies unrelated projects.`,
      },
    ].map((g) => (
      <div key={g.title} className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
        <h3 className="text-sm font-semibold text-sky-400 mb-2">{g.title}</h3>
        <pre className="text-xs text-slate-600 dark:text-slate-300 whitespace-pre-wrap font-sans leading-relaxed">{g.body}</pre>
      </div>
    ))}
  </div>
);
