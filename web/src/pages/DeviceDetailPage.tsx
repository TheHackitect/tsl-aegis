import React, { useEffect, useState } from 'react';
import {
  ArrowLeft, BatteryCharging, Cpu, HardDrive, Lock, AlertTriangle, Terminal,
  Monitor, Camera, Mic, MapPin, ShieldCheck, ShieldAlert, Send, RefreshCw, Ban, Trash2,
} from 'lucide-react';
import { ResponsiveContainer, AreaChart, Area, XAxis, YAxis, Tooltip, CartesianGrid } from 'recharts';
import { apiFetch, type AdminSocket } from '../api/client';
import type { Device, DeviceCommand, Geofence, LocationPoint, RemoteSession, TelemetrySample, User } from '../types/aegis';
import { FleetMap } from '../components/FleetMap';

interface DeviceDetailProps {
  deviceId: string;
  currentUser: User;
  socket: AdminSocket;
  geofences: Geofence[];
  onBack: () => void;
}

export const DeviceDetailPage: React.FC<DeviceDetailProps> = ({ deviceId, currentUser, socket, geofences, onBack }) => {
  const [device, setDevice] = useState<Device | null>(null);
  const [telemetry, setTelemetry] = useState<TelemetrySample[]>([]);
  const [locations, setLocations] = useState<LocationPoint[]>([]);
  const [commands, setCommands] = useState<DeviceCommand[]>([]);
  const [sessions, setSessions] = useState<RemoteSession[]>([]);
  const [tab, setTab] = useState<'overview' | 'location' | 'remote' | 'shell' | 'protection'>('overview');

  const [shellInput, setShellInput] = useState('');
  const [useRoot, setUseRoot] = useState(false);
  const [lostMessage, setLostMessage] = useState('This device is protected by Thehackitect Solutions Limited (TSL Aegis). Please contact the owner.');
  const [liveFrame, setLiveFrame] = useState<string | null>(null);
  const [activeSession, setActiveSession] = useState<RemoteSession | null>(null);
  const [resolution, setResolution] = useState('720p');
  const [fps, setFps] = useState(10);
  const [telemetrySec, setTelemetrySec] = useState(30);
  const [locationSec, setLocationSec] = useState(60);
  const [notice, setNotice] = useState('');

  const loadAll = async () => {
    try {
      const [dRes, tRes, lRes, cRes, sRes] = await Promise.all([
        apiFetch<{ device: Device }>(`/api/v1/devices/${deviceId}`),
        apiFetch<{ telemetry: TelemetrySample[] }>(`/api/v1/devices/${deviceId}/telemetry?limit=40`),
        apiFetch<{ locations: LocationPoint[] }>(`/api/v1/devices/${deviceId}/locations?limit=100`),
        apiFetch<{ commands: DeviceCommand[] }>(`/api/v1/devices/${deviceId}/commands`),
        apiFetch<{ sessions: RemoteSession[] }>(`/api/v1/devices/${deviceId}/sessions`),
      ]);
      setDevice(dRes.device);
      if (dRes.device.lost_message) setLostMessage(dRes.device.lost_message);
      try {
        const pol = JSON.parse(dRes.device.policy_json || '{}');
        if (typeof pol.telemetry_interval_sec === 'number') setTelemetrySec(pol.telemetry_interval_sec);
        if (typeof pol.location_interval_sec === 'number') setLocationSec(pol.location_interval_sec);
      } catch {}
      setTelemetry(tRes.telemetry || []);
      setLocations(lRes.locations || []);
      setCommands(cRes.commands || []);
      setSessions(sRes.sessions || []);
      const cur = (sRes.sessions || []).find((x) => x.status === 'active' || x.status === 'pending_consent');
      if (cur) setActiveSession(cur);
    } catch (e: any) {
      setNotice(e.message);
    }
  };

  useEffect(() => {
    loadAll();
    const unsub = socket.subscribe((env) => {
      if (env.device_id !== deviceId) return;
      if (env.type === 'device.telemetry') {
        setTelemetry((prev) => [env.payload, ...prev].slice(0, 40));
        setDevice((d) => (d ? { ...d, latest_telemetry: env.payload, online: true } : d));
      } else if (env.type === 'device.location') {
        setLocations((prev) => [env.payload, ...prev].slice(0, 100));
        setDevice((d) => (d ? { ...d, latest_location: env.payload, online: true } : d));
      } else if (env.type === 'device.status') {
        setDevice((d) => (d ? { ...d, online: !!env.payload?.online } : d));
      } else if (env.type === 'command.result') {
        loadAll();
      } else if (env.type === 'media.frame' && env.payload?.image_base64) {
        setLiveFrame(`data:image/jpeg;base64,${env.payload.image_base64}`);
      } else if (env.type === 'session.accepted' || env.type === 'session.denied' || env.type === 'session.ended') {
        loadAll();
        if (env.type === 'session.ended' || env.type === 'session.denied') {
          setLiveFrame(null);
          setActiveSession(null);
        }
      }
    });
    return unsub;
  }, [deviceId]);

  const sendShellCommand = async (cmdText?: string) => {
    const command = (cmdText ?? shellInput).trim();
    if (!command) return;
    try {
      await apiFetch(`/api/v1/devices/${deviceId}/commands`, {
        method: 'POST',
        body: JSON.stringify({ type: 'shell', payload: { command }, requires_root: useRoot }),
      });
      setShellInput('');
      setNotice(`Queued ${useRoot ? 'ROOT ' : ''}command: ${command}`);
      loadAll();
    } catch (e: any) {
      setNotice(e.message);
    }
  };

  const requestSession = async (sessionType: RemoteSession['session_type']) => {
    try {
      const res = await apiFetch<{ session: RemoteSession; delivered: boolean }>(`/api/v1/devices/${deviceId}/sessions`, {
        method: 'POST',
        body: JSON.stringify({ session_type: sessionType, config: { resolution, fps } }),
      });
      setActiveSession(res.session);
      setNotice(res.delivered
        ? `Requested ${sessionType} assistance session — awaiting explicit user consent on device.`
        : `Session created (device currently offline; will prompt when connected).`);
      loadAll();
    } catch (e: any) {
      setNotice(e.message);
    }
  };

  const endSession = async () => {
    if (!activeSession) return;
    await apiFetch(`/api/v1/sessions/${activeSession.id}/end`, {
      method: 'POST',
      body: JSON.stringify({ device_id: deviceId }),
    });
    setActiveSession(null);
    setLiveFrame(null);
    loadAll();
  };

  const handleRemoteTap = (e: React.MouseEvent<HTMLImageElement>) => {
    if (!activeSession || activeSession.status !== 'active') return;
    const rect = e.currentTarget.getBoundingClientRect();
    const rx = (e.clientX - rect.left) / rect.width;
    const ry = (e.clientY - rect.top) / rect.height;
    socket.send({
      type: 'remote.input',
      device_id: deviceId,
      session_id: activeSession.id,
      payload: { action: 'tap', norm_x: Number(rx.toFixed(4)), norm_y: Number(ry.toFixed(4)) },
    });
  };

  if (!device) {
    return <div className="p-8 text-sm text-slate-400">Loading device intelligence...</div>;
  }

  const latest = device.latest_telemetry;
  const chartData = [...telemetry].reverse().map((t) => ({
    time: new Date(t.recorded_at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }),
    battery: t.battery_pct,
    cpu: Math.round(t.cpu_pct),
  }));

  const ramPct = latest && latest.ram_total_mb > 0 ? Math.round((latest.ram_used_mb / latest.ram_total_mb) * 100) : 0;
  const storagePct = latest && latest.storage_total_mb > 0 ? Math.round((latest.storage_used_mb / latest.storage_total_mb) * 100) : 0;

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-3">
          <button onClick={onBack} className="p-2 rounded-lg border border-slate-200 dark:border-slate-800 hover:bg-slate-100 dark:hover:bg-slate-800">
            <ArrowLeft className="w-4 h-4" />
          </button>
          <div>
            <div className="flex items-center gap-2">
              <h2 className="text-xl font-bold">{device.name}</h2>
              <span className={`px-2 py-0.5 text-xs rounded-full font-medium ${device.online ? 'bg-emerald-500/15 text-emerald-400' : 'bg-slate-500/15 text-slate-400'}`}>
                {device.online ? 'Online' : 'Offline'}
              </span>
              {device.root_status === 'rooted' && (
                <span className="px-2 py-0.5 text-xs rounded-full bg-amber-500/15 text-amber-400 font-medium">Root Enabled</span>
              )}
              {device.device_owner && (
                <span className="px-2 py-0.5 text-xs rounded-full bg-sky-500/15 text-sky-400 font-medium">Device Owner</span>
              )}
              {device.lost_mode && (
                <span className="px-2 py-0.5 text-xs rounded-full bg-red-500/20 text-red-400 font-semibold">LOST MODE</span>
              )}
            </div>
            <p className="text-xs text-slate-500 dark:text-slate-400">
              {device.manufacturer} {device.model} • {device.os_version} ({device.arch}) • Patch {device.security_patch || 'N/A'} • App v{device.app_version || '1.0.0'} • IP {device.last_ip || 'N/A'}
            </p>
          </div>
        </div>
        <button onClick={loadAll} className="flex items-center gap-1.5 px-3 py-2 text-xs rounded-lg border border-slate-200 dark:border-slate-700 hover:bg-slate-100 dark:hover:bg-slate-800">
          <RefreshCw className="w-3.5 h-3.5" /> Refresh
        </button>
      </div>

      {notice && (
        <div className="p-3 rounded-xl bg-sky-500/10 border border-sky-500/30 text-sky-400 text-xs flex justify-between">
          <span>{notice}</span>
          <button onClick={() => setNotice('')} className="opacity-70 hover:opacity-100">Dismiss</button>
        </div>
      )}

      <div className="flex flex-wrap gap-2 border-b border-slate-200 dark:border-slate-800 pb-2">
        {[
          { id: 'overview', label: 'Telemetry & Health' },
          { id: 'location', label: 'Live Location & Trail' },
          { id: 'remote', label: 'Remote Assistance' },
          { id: 'shell', label: 'Authenticated Shell' },
          { id: 'protection', label: 'Protection & Policy' },
        ].map((item) => (
          <button
            key={item.id}
            onClick={() => setTab(item.id as any)}
            className={`px-3.5 py-2 text-xs font-medium rounded-lg transition ${
              tab === item.id ? 'bg-sky-600 text-white' : 'text-slate-500 hover:bg-slate-100 dark:hover:bg-slate-800'
            }`}
          >
            {item.label}
          </button>
        ))}
      </div>

      {tab === 'overview' && (
        <div className="space-y-5">
          <div className="grid grid-cols-1 md:grid-cols-4 gap-4">
            <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
              <div className="flex items-center justify-between text-xs text-slate-400 mb-2">
                <span>Battery</span> <BatteryCharging className="w-4 h-4 text-emerald-400" />
              </div>
              <div className="text-2xl font-bold">{latest ? `${latest.battery_pct}%` : '—'}</div>
              <div className="text-xs text-slate-500 mt-1">
                {latest?.charging ? 'Charging' : 'On Battery'} • {latest ? `${latest.battery_temp.toFixed(1)}°C` : '—'} • {latest?.battery_health || 'unknown'}
              </div>
            </div>
            <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
              <div className="flex items-center justify-between text-xs text-slate-400 mb-2">
                <span>Memory (RAM)</span> <Cpu className="w-4 h-4 text-sky-400" />
              </div>
              <div className="text-2xl font-bold">{ramPct}%</div>
              <div className="w-full h-1.5 bg-slate-200 dark:bg-slate-800 rounded-full mt-2 overflow-hidden">
                <div className="h-full bg-sky-500" style={{ width: `${ramPct}%` }} />
              </div>
              <div className="text-xs text-slate-500 mt-1">{latest ? `${latest.ram_used_mb} / ${latest.ram_total_mb} MB` : '—'}</div>
            </div>
            <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
              <div className="flex items-center justify-between text-xs text-slate-400 mb-2">
                <span>Storage</span> <HardDrive className="w-4 h-4 text-indigo-400" />
              </div>
              <div className="text-2xl font-bold">{storagePct}%</div>
              <div className="w-full h-1.5 bg-slate-200 dark:bg-slate-800 rounded-full mt-2 overflow-hidden">
                <div className="h-full bg-indigo-500" style={{ width: `${storagePct}%` }} />
              </div>
              <div className="text-xs text-slate-500 mt-1">{latest ? `${(latest.storage_used_mb / 1024).toFixed(1)} / ${(latest.storage_total_mb / 1024).toFixed(1)} GB` : '—'}</div>
            </div>
            <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
              <div className="flex items-center justify-between text-xs text-slate-400 mb-2">
                <span>Connectivity</span> <ShieldCheck className="w-4 h-4 text-emerald-400" />
              </div>
              <div className="text-lg font-bold truncate">{latest?.wifi_ssid || latest?.network_type || 'Unknown'}</div>
              <div className="text-xs text-slate-500 mt-1">
                {latest?.network_type || '—'} • Signal {latest?.signal_dbm ? `${latest.signal_dbm} dBm` : 'N/A'}
              </div>
            </div>
          </div>

          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
            <h3 className="text-sm font-semibold mb-4">Battery & CPU Telemetry Trend</h3>
            {chartData.length > 0 ? (
              <div className="h-60">
                <ResponsiveContainer width="100%" height="100%">
                  <AreaChart data={chartData}>
                    <CartesianGrid strokeDasharray="3 3" stroke="#334155" opacity={0.25} />
                    <XAxis dataKey="time" stroke="#94a3b8" fontSize={11} />
                    <YAxis domain={[0, 100]} stroke="#94a3b8" fontSize={11} />
                    <Tooltip contentStyle={{ backgroundColor: '#0f172a', border: '1px solid #334155', borderRadius: 8, fontSize: 12 }} />
                    <Area type="monotone" dataKey="battery" name="Battery %" stroke="#10b981" fill="#10b981" fillOpacity={0.18} />
                    <Area type="monotone" dataKey="cpu" name="CPU %" stroke="#38bdf8" fill="#38bdf8" fillOpacity={0.15} />
                  </AreaChart>
                </ResponsiveContainer>
              </div>
            ) : (
              <p className="text-xs text-slate-500">Waiting for telemetry samples from the device agent.</p>
            )}
          </div>
        </div>
      )}

      {tab === 'location' && (
        <div className="space-y-4">
          <FleetMap devices={[device]} geofences={geofences} trail={locations} height="430px" />
          <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
            <h3 className="text-sm font-semibold mb-3 flex items-center gap-2"><MapPin className="w-4 h-4 text-sky-400" /> Recent Location Points ({locations.length})</h3>
            <div className="max-h-56 overflow-y-auto text-xs divide-y divide-slate-200 dark:divide-slate-800">
              {locations.slice(0, 20).map((p) => (
                <div key={p.id} className="py-2 flex items-center justify-between">
                  <span className="font-mono">{p.lat.toFixed(5)}, {p.lng.toFixed(5)}</span>
                  <span className="text-slate-400">±{Math.round(p.accuracy_m)}m ({p.provider})</span>
                  <span className="text-slate-500">{new Date(p.recorded_at).toLocaleString()}</span>
                </div>
              ))}
              {locations.length === 0 && <div className="py-4 text-slate-500">No authorized location reports yet.</div>}
            </div>
          </div>
        </div>
      )}

      {tab === 'remote' && (
        <div className="grid grid-cols-1 lg:grid-cols-3 gap-5">
          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
            <h3 className="text-sm font-semibold">Consented Remote Assistance</h3>
            <p className="text-xs text-slate-400">
              All screen, camera, and audio assistance sessions require explicit on-device user consent and show a visible active indicator on the device.
            </p>
            <div className="grid grid-cols-2 gap-2">
              <div>
                <label className="text-xs text-slate-400">Resolution</label>
                <select value={resolution} onChange={(e) => setResolution(e.target.value)} className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-2 py-1.5 text-xs">
                  <option value="480p">480p (Low BW)</option>
                  <option value="720p">720p (Balanced)</option>
                  <option value="1080p">1080p (HD)</option>
                </select>
              </div>
              <div>
                <label className="text-xs text-slate-400">Frame Rate</label>
                <select value={fps} onChange={(e) => setFps(Number(e.target.value))} className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-2 py-1.5 text-xs">
                  <option value={5}>5 FPS</option>
                  <option value={10}>10 FPS</option>
                  <option value={20}>20 FPS</option>
                </select>
              </div>
            </div>
            <div className="grid grid-cols-2 gap-2">
              <button onClick={() => requestSession(device.platform === 'android' ? 'screen' : 'pc')} className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-medium">
                <Monitor className="w-4 h-4" /> Live Screen
              </button>
              <button onClick={() => requestSession('camera')} className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-indigo-600 hover:bg-indigo-500 text-white text-xs font-medium">
                <Camera className="w-4 h-4" /> Camera Assist
              </button>
              <button onClick={() => requestSession('audio')} className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white text-xs font-medium">
                <Mic className="w-4 h-4" /> Audio Assist
              </button>
              {activeSession && (
                <button onClick={endSession} className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-red-600 hover:bg-red-500 text-white text-xs font-medium">
                  End Session
                </button>
              )}
            </div>
            <div className="pt-3 border-t border-slate-200 dark:border-slate-800">
              <div className="text-xs font-medium mb-2">Session History</div>
              <div className="space-y-1.5 max-h-40 overflow-y-auto text-xs">
                {sessions.slice(0, 8).map((s) => (
                  <div key={s.id} className="flex justify-between text-slate-400">
                    <span className="uppercase font-mono">{s.session_type}</span>
                    <span>{s.status}</span>
                  </div>
                ))}
              </div>
            </div>
          </div>

          <div className="lg:col-span-2 p-5 rounded-xl bg-slate-950 border border-slate-800 flex flex-col items-center justify-center min-h-[380px]">
            {liveFrame ? (
              <img
                src={liveFrame}
                alt="Live Authorized Stream"
                onClick={handleRemoteTap}
                className="max-h-[480px] rounded-lg border border-slate-700 cursor-crosshair"
              />
            ) : (
              <div className="text-center text-slate-500 space-y-2">
                <Monitor className="w-10 h-10 mx-auto opacity-40" />
                <div className="text-sm font-medium text-slate-300">
                  {activeSession ? `Session (${activeSession.session_type}): ${activeSession.status}` : 'No Active Media Session'}
                </div>
                <p className="text-xs max-w-sm">
                  Start a consented screen, camera, or audio session to view live frames and send authorized touch navigation.
                </p>
              </div>
            )}
          </div>
        </div>
      )}

      {tab === 'shell' && (
        <div className="space-y-4">
          <div className="p-4 rounded-xl bg-slate-950 border border-slate-800 text-slate-100">
            <div className="flex flex-wrap items-center justify-between gap-2 mb-3">
              <div className="flex items-center gap-2 text-xs font-medium text-sky-400">
                <Terminal className="w-4 h-4" /> Authenticated Administrative Shell (Audit Logged)
              </div>
              <div className="flex flex-wrap gap-1.5">
                {['uname -a', 'uptime', 'df -h', 'id'].map((preset) => (
                  <button key={preset} onClick={() => sendShellCommand(preset)} className="px-2 py-1 text-[11px] font-mono rounded bg-slate-800 hover:bg-slate-700">
                    {preset}
                  </button>
                ))}
              </div>
            </div>

            <div className="h-72 overflow-y-auto terminal-scroll bg-black/50 rounded-lg p-3 font-mono text-xs space-y-3 mb-3">
              {commands.filter((c) => c.type === 'shell').slice(0, 25).reverse().map((c) => {
                let parsedCmd = c.payload_json;
                try { parsedCmd = JSON.parse(c.payload_json).command || c.payload_json; } catch {}
                return (
                  <div key={c.id} className="border-b border-slate-800/80 pb-2">
                    <div className="text-sky-400">
                      {c.requires_root ? '[ROOT] ' : ''}$ {parsedCmd}{' '}
                      <span className="text-slate-500">({c.status} • {c.actor_email})</span>
                    </div>
                    {c.stdout && <pre className="text-emerald-300 whitespace-pre-wrap mt-1">{c.stdout}</pre>}
                    {c.stderr && <pre className="text-red-400 whitespace-pre-wrap mt-1">{c.stderr}</pre>}
                  </div>
                );
              })}
              {commands.filter((c) => c.type === 'shell').length === 0 && (
                <div className="text-slate-500">No shell commands executed on this device yet.</div>
              )}
            </div>

            <form onSubmit={(e) => { e.preventDefault(); sendShellCommand(); }} className="flex flex-wrap gap-2">
              <input
                value={shellInput}
                onChange={(e) => setShellInput(e.target.value)}
                placeholder="Enter diagnostic or administrative command..."
                className="flex-1 min-w-[220px] bg-slate-900 border border-slate-700 rounded-lg px-3 py-2 font-mono text-xs focus:outline-none focus:border-sky-500"
              />
              {(currentUser.role === 'admin' || currentUser.role === 'super_admin') && device.root_status === 'rooted' && (
                <label className="flex items-center gap-1.5 px-3 py-2 rounded-lg bg-amber-500/10 border border-amber-500/30 text-amber-300 text-xs cursor-pointer">
                  <input type="checkbox" checked={useRoot} onChange={(e) => setUseRoot(e.target.checked)} /> Root (su)
                </label>
              )}
              <button type="submit" className="flex items-center gap-1.5 px-4 py-2 rounded-lg bg-sky-600 hover:bg-sky-500 text-xs font-medium">
                <Send className="w-3.5 h-3.5" /> Execute
              </button>
            </form>
          </div>
        </div>
      )}

      {tab === 'protection' && (
        <div className="grid grid-cols-1 md:grid-cols-2 gap-5">
          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
            <h3 className="text-sm font-semibold flex items-center gap-2"><Lock className="w-4 h-4 text-sky-400" /> Device Protection & Lost Mode</h3>
            <p className="text-xs text-slate-400">
              Remote Lock uses Android <code>DevicePolicyManager.lockNow()</code> (requires Device Admin or Device Owner provisioning). Lost Mode displays your recovery message and raises high-priority telemetry.
            </p>
            <textarea
              rows={3}
              value={lostMessage}
              onChange={(e) => setLostMessage(e.target.value)}
              className="w-full bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg p-2.5 text-xs"
            />
            <div className="flex flex-wrap gap-2">
              <button
                onClick={async () => {
                  await apiFetch(`/api/v1/devices/${deviceId}/lock`, { method: 'POST' });
                  setNotice('Remote lock command dispatched.');
                }}
                className="flex items-center gap-1.5 px-3.5 py-2 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-medium"
              >
                <Lock className="w-3.5 h-3.5" /> Remote Lock Now
              </button>
              <button
                onClick={async () => {
                  await apiFetch(`/api/v1/devices/${deviceId}/lost-mode`, {
                    method: 'POST',
                    body: JSON.stringify({ enabled: !device.lost_mode, message: lostMessage, alarm: !device.lost_mode }),
                  });
                  setNotice(!device.lost_mode ? 'Lost Mode enabled.' : 'Lost Mode disabled.');
                  loadAll();
                }}
                className={`flex items-center gap-1.5 px-3.5 py-2 rounded-lg text-white text-xs font-medium ${device.lost_mode ? 'bg-emerald-600 hover:bg-emerald-500' : 'bg-red-600 hover:bg-red-500'}`}
              >
                <AlertTriangle className="w-3.5 h-3.5" /> {device.lost_mode ? 'Disable Lost Mode' : 'Activate Lost Mode'}
              </button>
            </div>
          </div>

          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
            <h3 className="text-sm font-semibold flex items-center gap-2"><ShieldAlert className="w-4 h-4 text-amber-400" /> Sync Policy & Credentials</h3>
            <div className="grid grid-cols-2 gap-3 text-xs">
              <div>
                <label className="text-slate-400">Telemetry Interval (sec)</label>
                <input
                  type="number"
                  min={15}
                  max={3600}
                  value={telemetrySec}
                  onChange={(e) => setTelemetrySec(Number(e.target.value))}
                  className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-2.5 py-1.5"
                />
              </div>
              <div>
                <label className="text-slate-400">Location Interval (sec)</label>
                <input
                  type="number"
                  min={15}
                  max={3600}
                  value={locationSec}
                  onChange={(e) => setLocationSec(Number(e.target.value))}
                  className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-2.5 py-1.5"
                />
              </div>
            </div>
            <button
              onClick={async () => {
                const policyJson = JSON.stringify({
                  telemetry_interval_sec: Math.max(15, Math.min(3600, telemetrySec)),
                  location_interval_sec: Math.max(15, Math.min(3600, locationSec)),
                });
                await apiFetch(`/api/v1/devices/${deviceId}`, {
                  method: 'PATCH',
                  body: JSON.stringify({ policy_json: policyJson }),
                });
                setNotice('Sync policy updated and pushed to device.');
                loadAll();
              }}
              className="px-3.5 py-2 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-medium"
            >
              Save & Push Policy
            </button>
            {device.identity_hash && (
              <div className="text-[11px] font-mono text-slate-500 break-all">
                Identity Hash: {device.identity_hash.slice(0, 24)}…
              </div>
            )}
            <p className="text-xs text-slate-400 pt-2 border-t border-slate-200 dark:border-slate-800">
              Revoking a device immediately invalidates its HMAC secret and terminates active WebSocket sessions. Deleting permanently removes telemetry and history.
            </p>
            <div className="flex flex-wrap gap-2">
              <button
                onClick={async () => {
                  if (!confirm(`Revoke credentials for ${device.name}?`)) return;
                  await apiFetch(`/api/v1/devices/${deviceId}/revoke`, { method: 'POST' });
                  setNotice('Device credentials revoked.');
                  loadAll();
                }}
                className="flex items-center gap-1.5 px-3.5 py-2 rounded-lg bg-amber-600 hover:bg-amber-500 text-white text-xs font-medium"
              >
                <Ban className="w-3.5 h-3.5" /> Revoke Device
              </button>
              {currentUser.role === 'super_admin' && (
                <button
                  onClick={async () => {
                    if (!confirm(`Permanently delete ${device.name} and all history?`)) return;
                    await apiFetch(`/api/v1/devices/${deviceId}`, { method: 'DELETE' });
                    onBack();
                  }}
                  className="flex items-center gap-1.5 px-3.5 py-2 rounded-lg bg-red-600/90 hover:bg-red-500 text-white text-xs font-medium"
                >
                  <Trash2 className="w-3.5 h-3.5" /> Delete Device
                </button>
              )}
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
