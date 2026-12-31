import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Shield, LayoutDashboard, Smartphone, Map, ShieldAlert, Key, Settings, BookOpen,
  Rocket, Sun, Moon, LogOut, Search, Menu, X, Wifi, WifiOff, Battery, Laptop, Plus, Trash2,
  DownloadCloud, RefreshCw, CheckSquare, Square,
} from 'lucide-react';
import { AdminSocket, apiFetch, clearTokens, getAccessToken } from './api/client';
import type { Device, DeviceGroup, FleetSummary, Geofence, User } from './types/aegis';
import { AuthPage } from './pages/AuthPage';
import { DeviceDetailPage } from './pages/DeviceDetailPage';
import { VPSDeployPage } from './pages/VPSDeployPage';
import { GuidesPage, GroupsTokensPage, SecurityAuditPage, UsersSettingsPage } from './pages/AdminPages';
import { FleetMap } from './components/FleetMap';
import { formatLastSeen, useNowTick } from './utils/time';

type NavKey = 'overview' | 'devices' | 'map' | 'security' | 'enrollment' | 'settings' | 'vps' | 'guides';

export const App: React.FC = () => {
  const [dark, setDark] = useState(() => localStorage.getItem('tsl_aegis_theme') !== 'light');
  const [user, setUser] = useState<User | null>(null);
  const [authChecked, setAuthChecked] = useState(false);
  const [preAuthDeployer, setPreAuthDeployer] = useState(false);

  const [nav, setNav] = useState<NavKey>('overview');
  const [mobileMenu, setMobileMenu] = useState(false);
  const [selectedDeviceId, setSelectedDeviceId] = useState<string | null>(null);

  const [summary, setSummary] = useState<FleetSummary | null>(null);
  const [devices, setDevices] = useState<Device[]>([]);
  const [groups, setGroups] = useState<DeviceGroup[]>([]);
  const [geofences, setGeofences] = useState<Geofence[]>([]);

  const [search, setSearch] = useState('');
  const [platformFilter, setPlatformFilter] = useState('all');
  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const [toast, setToast] = useState('');
  const [latestRelease, setLatestRelease] = useState<{ version?: string; tag_name?: string; client_apk_url?: string } | null>(null);
  const [bulkUpdating, setBulkUpdating] = useState(false);
  const [fleetUpdateReport, setFleetUpdateReport] = useState<{
    target_version?: string;
    results: Array<{
      device_id: string;
      name: string;
      platform: string;
      current_version: string;
      online: boolean;
      delivered: boolean;
      command_id?: string;
      skipped_reason?: string;
      live_status?: string;
    }>;
  } | null>(null);

  // New Geofence form state
  const [gfName, setGfName] = useState('');
  const [gfLat, setGfLat] = useState('6.5244');
  const [gfLng, setGfLng] = useState('3.3792');
  const [gfRadius, setGfRadius] = useState('250');

  const socketRef = useRef<AdminSocket | null>(null);
  if (!socketRef.current) socketRef.current = new AdminSocket();
  const nowMs = useNowTick(5000);

  useEffect(() => {
    document.documentElement.classList.toggle('dark', dark);
    localStorage.setItem('tsl_aegis_theme', dark ? 'dark' : 'light');
  }, [dark]);

  const loadProfile = async () => {
    if (!getAccessToken()) {
      setAuthChecked(true);
      return;
    }
    try {
      const res = await apiFetch<{ user: User }>('/api/v1/auth/me');
      setUser(res.user);
    } catch {
      clearTokens();
      setUser(null);
    } finally {
      setAuthChecked(true);
    }
  };

  useEffect(() => {
    loadProfile();
  }, []);

  const refreshFleet = async () => {
    try {
      const [sumRes, devRes, grpRes, gfRes] = await Promise.all([
        apiFetch<FleetSummary>('/api/v1/fleet/summary'),
        apiFetch<{ devices: Device[] }>('/api/v1/devices'),
        apiFetch<{ groups: DeviceGroup[] }>('/api/v1/groups'),
        apiFetch<{ geofences: Geofence[] }>('/api/v1/geofences'),
      ]);
      setSummary(sumRes);
      setDevices(devRes.devices || []);
      setGroups(grpRes.groups || []);
      setGeofences(gfRes.geofences || []);
    } catch {
      // handled gracefully
    }
  };

  useEffect(() => {
    if (!user) return;
    refreshFleet();
    const sock = socketRef.current!;
    sock.connect();
    const unsub = sock.subscribe((env) => {
      if (env.type === 'device.telemetry' && env.device_id && env.payload) {
        setDevices((prev) =>
          prev.map((d) =>
            d.id === env.device_id
              ? { ...d, online: true, last_seen_at: env.payload.recorded_at || new Date().toISOString(), latest_telemetry: env.payload }
              : d
          )
        );
      } else if (env.type === 'device.location' && env.device_id && env.payload) {
        setDevices((prev) =>
          prev.map((d) =>
            d.id === env.device_id
              ? { ...d, online: true, last_seen_at: env.payload.recorded_at || new Date().toISOString(), latest_location: env.payload }
              : d
          )
        );
      } else if (env.type === 'device.status' && env.device_id) {
        const isOn = !!env.payload?.online;
        setDevices((prev) => prev.map((d) => (d.id === env.device_id ? { ...d, online: isOn } : d)));
        setSummary((prev) => {
          if (!prev) return prev;
          return prev;
        });
      } else if (env.type === 'device.enrolled' || env.type === 'security.event') {
        refreshFleet();
        if (env.type === 'security.event' && env.payload?.title) {
          setToast(`Alert: ${env.payload.title}`);
          setTimeout(() => setToast(''), 5000);
        }
      } else if (env.type === 'command.result' && env.payload?.command_id) {
        const cid = env.payload.command_id;
        const msg = env.payload.stdout || env.payload.stderr || env.payload.status;
        setFleetUpdateReport((prev) => {
          if (!prev) return prev;
          const idx = prev.results.findIndex((r) => r.command_id === cid);
          if (idx < 0) return prev;
          const next = [...prev.results];
          next[idx] = { ...next[idx], live_status: `${env.payload.status}: ${String(msg).slice(0, 120)}` };
          return { ...prev, results: next };
        });
      }
    });
    return () => {
      unsub();
      sock.disconnect();
    };
  }, [user]);

  useEffect(() => {
    if (!user || nav !== 'devices') return;
    apiFetch<any>('/api/v1/updates/latest').then((rel) => setLatestRelease(rel)).catch(() => {});
  }, [user, nav]);

  const filteredDevices = useMemo(() => {
    return devices.filter((d) => {
      if (platformFilter !== 'all' && d.platform !== platformFilter) return false;
      if (search.trim()) {
        const q = search.toLowerCase();
        return (
          d.name.toLowerCase().includes(q) ||
          d.model.toLowerCase().includes(q) ||
          d.manufacturer.toLowerCase().includes(q) ||
          d.id.toLowerCase().includes(q)
        );
      }
      return true;
    });
  }, [devices, platformFilter, search]);

  if (!authChecked) {
    return <div className="min-h-screen flex items-center justify-center bg-slate-950 text-slate-400 text-sm">Loading TSL Aegis...</div>;
  }

  if (!user && preAuthDeployer && window.aegisDesktop) {
    return (
      <div className="min-h-screen bg-slate-950 text-slate-100 p-6">
        <div className="max-w-6xl mx-auto space-y-4">
          <button onClick={() => setPreAuthDeployer(false)} className="text-xs text-sky-400 hover:underline">← Back to Sign In</button>
          <VPSDeployPage onServerReady={() => setPreAuthDeployer(false)} />
        </div>
      </div>
    );
  }

  if (!user) {
    return (
      <AuthPage
        onAuthenticated={(u) => setUser(u)}
        onOpenDeployer={window.aegisDesktop ? () => setPreAuthDeployer(true) : undefined}
      />
    );
  }

  const navItems: { key: NavKey; label: string; icon: React.ReactNode }[] = [
    { key: 'overview', label: 'Fleet Overview', icon: <LayoutDashboard className="w-4 h-4" /> },
    { key: 'devices', label: 'Devices', icon: <Smartphone className="w-4 h-4" /> },
    { key: 'map', label: 'Live Map & Geofences', icon: <Map className="w-4 h-4" /> },
    { key: 'security', label: 'Security & Audit', icon: <ShieldAlert className="w-4 h-4" /> },
    { key: 'enrollment', label: 'Groups & Enrollment', icon: <Key className="w-4 h-4" /> },
    ...(window.aegisDesktop ? [{ key: 'vps' as NavKey, label: 'VPS Deployer', icon: <Rocket className="w-4 h-4" /> }] : []),
    { key: 'settings', label: 'Users & Settings', icon: <Settings className="w-4 h-4" /> },
    { key: 'guides', label: 'Guides & Docs', icon: <BookOpen className="w-4 h-4" /> },
  ];

  const isOutdatedVersion = (installed?: string, latest?: string): boolean => {
    if (!latest) return false;
    const parse = (v: string) => v.trim().replace(/^v/, '').split('.').map((x) => parseInt(x, 10) || 0);
    const a = parse(installed || '0.0.0');
    const b = parse(latest);
    for (let i = 0; i < Math.max(a.length, b.length); i++) {
      if ((b[i] || 0) !== (a[i] || 0)) return (b[i] || 0) > (a[i] || 0);
    }
    return false;
  };

  const handleBulk = async (action: 'ping' | 'sync_telemetry') => {
    if (selectedIds.length === 0) return;
    await apiFetch('/api/v1/devices/bulk', {
      method: 'POST',
      body: JSON.stringify({ device_ids: selectedIds, action }),
    });
    setToast(`Dispatched ${action} to ${selectedIds.length} device(s).`);
    setSelectedIds([]);
  };

  const handleFleetSelfUpdate = async (mode: 'selected' | 'all_online' | 'all', forceReinstall = false) => {
    const targetDesc =
      mode === 'selected'
        ? `${selectedIds.length} selected device(s)`
        : mode === 'all_online'
          ? 'ALL online Android devices'
          : 'ALL enrolled Android devices (offline devices will update when reconnected)';
    const verLabel = latestRelease?.version ? ` to v${latestRelease.version}` : ' to latest GitHub release';
    if (!confirm(`Remotely trigger silent OTA self-update${verLabel} on ${targetDesc}?\n\nDevice Owner & Rooted phones will install silently in-place and reconnect automatically.`)) {
      return;
    }
    setBulkUpdating(true);
    try {
      const body: Record<string, any> = {
        action: 'self_update',
        platform: 'android',
        force: forceReinstall,
      };
      if (latestRelease?.client_apk_url) body.apk_url = latestRelease.client_apk_url;
      if (mode === 'selected') {
        body.device_ids = selectedIds;
      } else {
        body.all_devices = true;
        body.online_only = mode === 'all_online';
      }
      const res = await apiFetch<{
        processed: number;
        delivered_live: number;
        queued_offline: number;
        skipped: number;
        target_version?: string;
        results: any[];
      }>('/api/v1/devices/bulk', {
        method: 'POST',
        body: JSON.stringify(body),
      });
      setFleetUpdateReport({ target_version: res.target_version || latestRelease?.version, results: res.results || [] });
      setToast(
        `OTA Self-Update dispatched: ${res.delivered_live} live, ${res.queued_offline} queued offline${res.skipped ? `, ${res.skipped} skipped` : ''}.`
      );
      if (mode === 'selected') setSelectedIds([]);
    } catch (e: any) {
      setToast(`Fleet self-update failed: ${e.message}`);
    } finally {
      setBulkUpdating(false);
    }
  };

  return (
    <div className="min-h-screen flex bg-slate-50 dark:bg-slate-950 text-slate-900 dark:text-slate-100">
      {/* Sidebar */}
      <aside className={`fixed inset-y-0 left-0 z-40 w-64 bg-white dark:bg-slate-900 border-r border-slate-200 dark:border-slate-800 flex flex-col transform transition-transform lg:translate-x-0 lg:static ${mobileMenu ? 'translate-x-0' : '-translate-x-full'}`}>
        <div className="p-5 border-b border-slate-200 dark:border-slate-800 flex items-center justify-between">
          <div className="flex items-center gap-2.5">
            <div className="p-2 rounded-xl bg-sky-500/15 border border-sky-500/30 text-sky-500">
              <Shield className="w-5 h-5" />
            </div>
            <div>
              <div className="font-bold text-sm tracking-tight">TSL Aegis</div>
              <div className="text-[10px] text-slate-400">Thehackitect Solutions Ltd</div>
            </div>
          </div>
          <button onClick={() => setMobileMenu(false)} className="lg:hidden"><X className="w-4 h-4" /></button>
        </div>

        <nav className="flex-1 p-3 space-y-1 overflow-y-auto">
          {navItems.map((item) => (
            <button
              key={item.key}
              onClick={() => { setNav(item.key); setSelectedDeviceId(null); setMobileMenu(false); }}
              className={`w-full flex items-center gap-2.5 px-3 py-2.5 rounded-xl text-xs font-medium transition ${
                nav === item.key && !selectedDeviceId
                  ? 'bg-sky-600 text-white shadow-sm'
                  : 'text-slate-600 dark:text-slate-300 hover:bg-slate-100 dark:hover:bg-slate-800'
              }`}
            >
              {item.icon} {item.label}
            </button>
          ))}
        </nav>

        <div className="p-4 border-t border-slate-200 dark:border-slate-800 space-y-3 text-xs">
          <div className="flex items-center justify-between">
            <div className="truncate">
              <div className="font-semibold truncate">{user.name}</div>
              <div className="text-[10px] text-slate-400 uppercase font-mono">{user.role}</div>
            </div>
            <button onClick={() => setDark((d) => !d)} className="p-2 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800" title="Toggle theme">
              {dark ? <Sun className="w-4 h-4 text-amber-400" /> : <Moon className="w-4 h-4 text-slate-600" />}
            </button>
          </div>
          <button
            onClick={async () => {
              await apiFetch('/api/v1/auth/logout', { method: 'POST' }).catch(() => {});
              clearTokens();
              setUser(null);
            }}
            className="w-full flex items-center justify-center gap-1.5 py-2 rounded-lg bg-slate-100 dark:bg-slate-800 hover:bg-red-500/15 hover:text-red-400 transition"
          >
            <LogOut className="w-3.5 h-3.5" /> Sign Out
          </button>
        </div>
      </aside>

      {/* Main Content */}
      <div className="flex-1 flex flex-col min-w-0">
        <header className="h-14 px-4 lg:px-6 border-b border-slate-200 dark:border-slate-800 bg-white/80 dark:bg-slate-900/80 backdrop-blur flex items-center justify-between">
          <div className="flex items-center gap-3">
            <button onClick={() => setMobileMenu(true)} className="lg:hidden p-1.5 rounded-lg border border-slate-700"><Menu className="w-4 h-4" /></button>
            <span className="text-xs font-medium text-slate-500 dark:text-slate-400">
              {window.aegisDesktop ? `Desktop Controller v${window.aegisDesktop.appVersion}` : 'Self-Hosted Web Portal'} • <a href="https://tslweb.site" target="_blank" rel="noreferrer" className="text-sky-400 hover:underline">tslweb.site</a>
            </span>
          </div>
          <div className="flex items-center gap-3 text-xs">
            <span className="px-2.5 py-1 rounded-full bg-emerald-500/10 text-emerald-400 font-medium">
              {summary?.online_devices ?? 0} / {summary?.total_devices ?? 0} Online
            </span>
          </div>
        </header>

        {toast && (
          <div className="mx-6 mt-4 p-3 rounded-xl bg-sky-500/15 border border-sky-500/30 text-sky-300 text-xs">{toast}</div>
        )}

        <main className="flex-1 p-4 lg:p-6 overflow-y-auto">
          {selectedDeviceId ? (
            <DeviceDetailPage
              deviceId={selectedDeviceId}
              currentUser={user}
              socket={socketRef.current!}
              geofences={geofences}
              onBack={() => { setSelectedDeviceId(null); refreshFleet(); }}
            />
          ) : nav === 'overview' ? (
            <div className="space-y-6">
              <div className="grid grid-cols-2 lg:grid-cols-5 gap-4">
                {[
                  { label: 'Total Devices', value: summary?.total_devices ?? 0, sub: `${summary?.online_devices ?? 0} online`, accent: 'text-sky-400' },
                  { label: 'Device Owner Protected', value: summary?.device_owners ?? 0, sub: 'Enterprise anti-tamper', accent: 'text-emerald-400' },
                  { label: 'Root-Enhanced', value: summary?.rooted_devices ?? 0, sub: 'Elevated diagnostics', accent: 'text-amber-400' },
                  { label: 'Low Battery', value: summary?.low_battery ?? 0, sub: '≤ 20% unplugged', accent: 'text-orange-400' },
                  { label: 'Active Alerts', value: summary?.unacked_alerts ?? 0, sub: `${summary?.lost_mode_count ?? 0} in Lost Mode`, accent: 'text-red-400' },
                ].map((k) => (
                  <div key={k.label} className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
                    <div className="text-xs text-slate-400">{k.label}</div>
                    <div className={`text-2xl font-bold mt-1 ${k.accent}`}>{k.value}</div>
                    <div className="text-[11px] text-slate-500 mt-1">{k.sub}</div>
                  </div>
                ))}
              </div>

              <div className="grid grid-cols-1 lg:grid-cols-3 gap-5">
                <div className="lg:col-span-2 p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-3">
                  <div className="flex items-center justify-between">
                    <h3 className="text-sm font-semibold">Live Fleet Geography</h3>
                    <button onClick={() => setNav('map')} className="text-xs text-sky-400 hover:underline">Open Full Map →</button>
                  </div>
                  <FleetMap devices={devices} geofences={geofences} height="340px" onSelectDevice={(id) => setSelectedDeviceId(id)} />
                </div>

                <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-3">
                  <div className="flex items-center justify-between">
                    <h3 className="text-sm font-semibold">Recent Security Events</h3>
                    <button onClick={() => setNav('security')} className="text-xs text-sky-400 hover:underline">View All</button>
                  </div>
                  <div className="space-y-2 max-h-80 overflow-y-auto text-xs">
                    {(summary?.recent_events || []).slice(0, 10).map((ev) => {
                      const ts = formatLastSeen(ev.created_at, nowMs);
                      return (
                        <div key={ev.id} className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800">
                          <div className="font-medium">{ev.title}</div>
                          <div className="text-[11px] text-slate-500 mt-0.5">{ev.device_name || 'System'} • {ts.relative} ({ts.exact})</div>
                        </div>
                      );
                    })}
                    {(summary?.recent_events || []).length === 0 && (
                      <div className="text-slate-500 py-8 text-center">Fleet is calm — enroll a device to start receiving live telemetry.</div>
                    )}
                  </div>
                </div>
              </div>
            </div>
          ) : nav === 'devices' ? (
            <div className="space-y-4">
              {/* Fleet OTA Self-Update Command Bar */}
              <div className="p-3.5 rounded-xl bg-slate-900/90 border border-sky-500/30 flex flex-wrap items-center justify-between gap-3 text-xs">
                <div className="flex items-center gap-2.5">
                  <div className="p-2 rounded-lg bg-sky-500/15 text-sky-400"><DownloadCloud className="w-4 h-4" /></div>
                  <div>
                    <div className="font-semibold text-slate-100">
                      Remote Fleet OTA Self-Update
                      {latestRelease?.version && (
                        <span className="ml-2 px-2 py-0.5 rounded-full bg-emerald-500/20 text-emerald-300 font-mono text-[10px]">
                          Latest: v{latestRelease.version}
                        </span>
                      )}
                    </div>
                    <div className="text-[11px] text-slate-400">
                      Trigger unattended silent in-place self-updates across selected or all Android devices (no manual tap needed on DO/Root).
                    </div>
                  </div>
                </div>
                <div className="flex flex-wrap items-center gap-1.5">
                  <button
                    type="button"
                    onClick={() => {
                      apiFetch<any>('/api/v1/updates/latest?force=true').then((rel) => {
                        setLatestRelease(rel);
                        setToast(`Checked GitHub Releases: latest is v${rel.version}`);
                      }).catch((e: any) => setToast(e.message));
                    }}
                    className="px-2.5 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200 flex items-center gap-1"
                  >
                    <RefreshCw className="w-3.5 h-3.5" /> Check Release
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      const allAndroidIds = filteredDevices.filter((d) => d.platform === 'android').map((d) => d.id);
                      setSelectedIds(selectedIds.length === allAndroidIds.length ? [] : allAndroidIds);
                    }}
                    className="px-2.5 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200 flex items-center gap-1"
                  >
                    {selectedIds.length > 0 ? <CheckSquare className="w-3.5 h-3.5 text-sky-400" /> : <Square className="w-3.5 h-3.5" />}
                    {selectedIds.length > 0 ? `Selected (${selectedIds.length})` : 'Select All'}
                  </button>
                  {latestRelease?.version && (
                    <button
                      type="button"
                      onClick={() => {
                        const outdated = filteredDevices
                          .filter((d) => d.platform === 'android' && isOutdatedVersion(d.app_version, latestRelease.version))
                          .map((d) => d.id);
                        setSelectedIds(outdated);
                        if (outdated.length === 0) setToast(`All Android devices are already on v${latestRelease.version}!`);
                      }}
                      className="px-2.5 py-1.5 rounded-lg bg-amber-600/20 border border-amber-500/40 hover:bg-amber-600/30 text-amber-300 font-medium"
                    >
                      Select Outdated ({filteredDevices.filter((d) => d.platform === 'android' && isOutdatedVersion(d.app_version, latestRelease.version)).length})
                    </button>
                  )}
                  {selectedIds.length > 0 && (
                    <button
                      type="button"
                      disabled={bulkUpdating}
                      onClick={() => handleFleetSelfUpdate('selected', false)}
                      className="px-3 py-1.5 rounded-lg bg-emerald-600 hover:bg-emerald-500 disabled:opacity-50 text-white font-semibold flex items-center gap-1.5"
                    >
                      <DownloadCloud className="w-3.5 h-3.5" /> Update Selected ({selectedIds.length})
                    </button>
                  )}
                  <button
                    type="button"
                    disabled={bulkUpdating}
                    onClick={() => handleFleetSelfUpdate('all_online', false)}
                    className="px-3 py-1.5 rounded-lg bg-sky-600 hover:bg-sky-500 disabled:opacity-50 text-white font-semibold flex items-center gap-1.5"
                  >
                    <DownloadCloud className="w-3.5 h-3.5" /> Update All Online
                  </button>
                  <button
                    type="button"
                    disabled={bulkUpdating}
                    onClick={() => handleFleetSelfUpdate('all', false)}
                    className="px-2.5 py-1.5 rounded-lg bg-indigo-600/80 hover:bg-indigo-500 disabled:opacity-50 text-white font-medium"
                    title="Queues self-update for every Android device, including offline ones when they reconnect"
                  >
                    Update All Fleet
                  </button>
                </div>
              </div>

              {fleetUpdateReport && (
                <div className="p-4 rounded-xl bg-slate-950 border border-emerald-500/40 space-y-2.5 text-xs">
                  <div className="flex items-center justify-between">
                    <div className="font-semibold text-emerald-300 flex items-center gap-2">
                      <DownloadCloud className="w-4 h-4" />
                      Live Fleet Self-Update Status {fleetUpdateReport.target_version ? `(Target: v${fleetUpdateReport.target_version})` : ''}
                    </div>
                    <button onClick={() => setFleetUpdateReport(null)} className="text-slate-400 hover:text-white"><X className="w-4 h-4" /></button>
                  </div>
                  <div className="divide-y divide-slate-800 max-h-52 overflow-y-auto">
                    {fleetUpdateReport.results.map((r) => (
                      <div key={r.device_id} className="py-1.5 flex flex-wrap items-center justify-between gap-2">
                        <div>
                          <span className="font-semibold text-slate-200">{r.name}</span>
                          <span className="ml-2 font-mono text-[10px] text-slate-400">v{r.current_version || '0.0.0'}</span>
                        </div>
                        <div className="text-[11px]">
                          {r.skipped_reason ? (
                            <span className="text-slate-500">Skipped: {r.skipped_reason}</span>
                          ) : r.live_status ? (
                            <span className="text-emerald-400 font-medium">{r.live_status}</span>
                          ) : r.delivered ? (
                            <span className="text-sky-400">Dispatched live — downloading &amp; installing...</span>
                          ) : (
                            <span className="text-amber-400">Queued (will self-update when online)</span>
                          )}
                        </div>
                      </div>
                    ))}
                  </div>
                </div>
              )}

              <div className="flex flex-wrap items-center justify-between gap-3">
                <div className="flex flex-wrap items-center gap-2">
                  <div className="relative">
                    <Search className="w-4 h-4 text-slate-400 absolute left-3 top-2.5" />
                    <input
                      value={search}
                      onChange={(e) => setSearch(e.target.value)}
                      placeholder="Search devices..."
                      className="pl-9 pr-3 py-2 rounded-lg bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 text-xs w-60"
                    />
                  </div>
                  <select value={platformFilter} onChange={(e) => setPlatformFilter(e.target.value)} className="px-3 py-2 rounded-lg bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 text-xs">
                    <option value="all">All Platforms</option>
                    <option value="android">Android</option>
                    <option value="linux">Linux PC</option>
                    <option value="windows">Windows PC</option>
                    <option value="macos">macOS</option>
                  </select>
                </div>
                <div className="flex gap-2">
                  {selectedIds.length > 0 && (
                    <>
                      <button onClick={() => handleBulk('ping')} className="px-3 py-2 rounded-lg bg-slate-800 text-white text-xs">Bulk Ping ({selectedIds.length})</button>
                      <button onClick={() => handleBulk('sync_telemetry')} className="px-3 py-2 rounded-lg bg-sky-600 text-white text-xs">Sync Telemetry</button>
                    </>
                  )}
                  <button onClick={() => setNav('enrollment')} className="flex items-center gap-1.5 px-3 py-2 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white text-xs font-medium">
                    <Plus className="w-3.5 h-3.5" /> Enroll Device
                  </button>
                </div>
              </div>

              <div className="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-3 gap-4">
                {filteredDevices.map((d) => {
                  const grp = groups.find((g) => g.id === d.group_id);
                  const checked = selectedIds.includes(d.id);
                  return (
                    <div
                      key={d.id}
                      className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 hover:border-sky-500/60 transition flex flex-col justify-between gap-3"
                    >
                      <div className="flex items-start justify-between gap-2">
                        <div className="flex items-center gap-2.5 cursor-pointer" onClick={() => setSelectedDeviceId(d.id)}>
                          <div className={`p-2 rounded-lg ${d.online ? 'bg-emerald-500/15 text-emerald-400' : 'bg-slate-500/15 text-slate-400'}`}>
                            {d.platform === 'android' ? <Smartphone className="w-5 h-5" /> : <Laptop className="w-5 h-5" />}
                          </div>
                          <div>
                            <div className="font-semibold text-sm hover:text-sky-400">{d.name}</div>
                            <div className="text-[11px] text-slate-400">{d.manufacturer} {d.model} • {d.os_version}</div>
                          </div>
                        </div>
                        <input
                          type="checkbox"
                          checked={checked}
                          onChange={() => setSelectedIds((prev) => (checked ? prev.filter((x) => x !== d.id) : [...prev, d.id]))}
                        />
                      </div>

                      <div className="flex flex-wrap gap-1.5 text-[10px]">
                        <span className={`px-2 py-0.5 rounded-full font-medium flex items-center gap-1 ${d.online ? 'bg-emerald-500/15 text-emerald-400' : 'bg-slate-500/15 text-slate-400'}`}>
                          {d.online ? <Wifi className="w-3 h-3" /> : <WifiOff className="w-3 h-3" />} {d.online ? 'Online' : 'Offline'}
                        </span>
                        {d.latest_telemetry && d.latest_telemetry.battery_pct >= 0 && (
                          <span className="px-2 py-0.5 rounded-full bg-slate-100 dark:bg-slate-800 flex items-center gap-1">
                            <Battery className="w-3 h-3 text-emerald-400" /> {d.latest_telemetry.battery_pct}%
                          </span>
                        )}
                        {d.root_status === 'rooted' && <span className="px-2 py-0.5 rounded-full bg-amber-500/15 text-amber-400">Rooted</span>}
                        {d.device_owner && <span className="px-2 py-0.5 rounded-full bg-sky-500/15 text-sky-400">Device Owner</span>}
                        <span className="px-2 py-0.5 rounded-full bg-slate-800 text-slate-300 font-mono">v{d.app_version || '1.0.0'}</span>
                        {d.platform === 'android' && isOutdatedVersion(d.app_version, latestRelease?.version) && (
                          <span className="px-2 py-0.5 rounded-full bg-emerald-500/20 text-emerald-300 font-semibold">
                            Update → v{latestRelease?.version}
                          </span>
                        )}
                        {grp && <span className="px-2 py-0.5 rounded-full bg-indigo-500/15 text-indigo-400">{grp.name}</span>}
                      </div>

                      <div className="flex items-center justify-between pt-2 border-t border-slate-200 dark:border-slate-800 text-xs gap-2">
                        <div className="text-[11px] text-slate-500 min-w-0">
                          {d.last_seen_at ? (
                            <>
                              <div className="font-medium text-slate-300 truncate">Last seen: {formatLastSeen(d.last_seen_at, nowMs).relative}</div>
                              <div className="text-[10px] text-slate-500 truncate">{formatLastSeen(d.last_seen_at, nowMs).exact}</div>
                            </>
                          ) : 'Never seen'}
                        </div>
                        <button onClick={() => setSelectedDeviceId(d.id)} className="text-sky-400 font-medium hover:underline shrink-0">
                          Manage →
                        </button>
                      </div>
                    </div>
                  );
                })}
                {filteredDevices.length === 0 && (
                  <div className="col-span-full p-10 text-center rounded-xl border border-dashed border-slate-300 dark:border-slate-800 text-slate-400 text-sm">
                    No enrolled devices match your filter. Go to <strong>Groups & Enrollment</strong> to generate an enrollment token.
                  </div>
                )}
              </div>
            </div>
          ) : nav === 'map' ? (
            <div className="grid grid-cols-1 lg:grid-cols-3 gap-5">
              <div className="lg:col-span-2">
                <FleetMap
                  devices={devices}
                  geofences={geofences}
                  height="560px"
                  onSelectDevice={(id) => setSelectedDeviceId(id)}
                  onMapClick={(lat, lng) => { setGfLat(lat.toFixed(5)); setGfLng(lng.toFixed(5)); }}
                />
              </div>
              <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
                <h3 className="text-sm font-semibold">Geofences & Proximity Zones</h3>
                <p className="text-xs text-slate-400">Click anywhere on the map to pre-fill coordinates, then create an arrival/departure proximity zone.</p>
                <form
                  onSubmit={async (e) => {
                    e.preventDefault();
                    if (!gfName.trim()) return;
                    await apiFetch('/api/v1/geofences', {
                      method: 'POST',
                      body: JSON.stringify({
                        name: gfName,
                        lat: Number(gfLat),
                        lng: Number(gfLng),
                        radius_m: Number(gfRadius),
                        notify_enter: true,
                        notify_exit: true,
                      }),
                    });
                    setGfName('');
                    refreshFleet();
                  }}
                  className="space-y-2 text-xs"
                >
                  <input required value={gfName} onChange={(e) => setGfName(e.target.value)} placeholder="Zone Name (e.g. Office / Home)" className="w-full bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2" />
                  <div className="grid grid-cols-2 gap-2">
                    <input value={gfLat} onChange={(e) => setGfLat(e.target.value)} placeholder="Latitude" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 font-mono" />
                    <input value={gfLng} onChange={(e) => setGfLng(e.target.value)} placeholder="Longitude" className="bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2 font-mono" />
                  </div>
                  <input type="number" min={25} value={gfRadius} onChange={(e) => setGfRadius(e.target.value)} placeholder="Radius (meters)" className="w-full bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-3 py-2" />
                  <button type="submit" className="w-full py-2 rounded-lg bg-sky-600 hover:bg-sky-500 text-white font-medium">Create Geofence</button>
                </form>

                <div className="space-y-2 max-h-64 overflow-y-auto text-xs pt-2 border-t border-slate-200 dark:border-slate-800">
                  {geofences.map((f) => (
                    <div key={f.id} className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 flex items-center justify-between">
                      <div>
                        <div className="font-semibold">{f.name}</div>
                        <div className="text-[11px] text-slate-400 font-mono">{f.lat.toFixed(4)}, {f.lng.toFixed(4)} • {Math.round(f.radius_m)}m</div>
                      </div>
                      <button onClick={async () => { await apiFetch(`/api/v1/geofences/${f.id}`, { method: 'DELETE' }); refreshFleet(); }} className="text-red-400"><Trash2 className="w-4 h-4" /></button>
                    </div>
                  ))}
                </div>
              </div>
            </div>
          ) : nav === 'security' ? (
            <SecurityAuditPage />
          ) : nav === 'enrollment' ? (
            <GroupsTokensPage />
          ) : nav === 'vps' ? (
            <VPSDeployPage onServerReady={() => { refreshFleet(); setNav('overview'); }} />
          ) : nav === 'settings' ? (
            <UsersSettingsPage currentUser={user} onRefreshUser={loadProfile} />
          ) : (
            <GuidesPage />
          )}
        </main>
      </div>
    </div>
  );
};

export default App;
