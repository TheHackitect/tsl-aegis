import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowLeft, BatteryCharging, Cpu, HardDrive, Lock, AlertTriangle, Terminal,
  Monitor, Camera, Mic, MapPin, ShieldCheck, ShieldAlert, Send, RefreshCw, Ban, Trash2,
  Volume2, VolumeX, BellRing, BellOff, Wifi, Signal, RotateCw, Smartphone, Power,
  ChevronLeft, Home, Square, Download, Radio, Wrench,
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
  const [frameCount, setFrameCount] = useState(0);
  const [activeSession, setActiveSession] = useState<RemoteSession | null>(null);
  const [resolution, setResolution] = useState('720p');
  const [fps, setFps] = useState(10);
  const [cameraLens, setCameraLens] = useState<'back' | 'front'>('back');
  const [remoteText, setRemoteText] = useState('');
  const [telemetrySec, setTelemetrySec] = useState(5);
  const [locationSec, setLocationSec] = useState(10);
  const [busyAction, setBusyAction] = useState<string | null>(null);
  const [notice, setNotice] = useState('');
  const [noticeTone, setNoticeTone] = useState<'info' | 'ok' | 'err'>('info');

  // Audio playback state (Web Audio API PCM16 live player)
  const [audioMuted, setAudioMuted] = useState(false);
  const [audioLevel, setAudioLevel] = useState(0);
  const [audioChunks, setAudioChunks] = useState(0);
  const audioCtxRef = useRef<AudioContext | null>(null);
  const nextPlayTimeRef = useRef<number>(0);
  const audioMutedRef = useRef(audioMuted);
  audioMutedRef.current = audioMuted;

  // Touch / drag-swipe tracking on remote stream image
  const dragStartRef = useRef<{ nx: number; ny: number; time: number } | null>(null);

  const flash = (msg: string, tone: 'info' | 'ok' | 'err' = 'info') => {
    setNotice(msg);
    setNoticeTone(tone);
  };

  const ensureAudioContext = () => {
    if (!audioCtxRef.current) {
      const AC = window.AudioContext || (window as any).webkitAudioContext;
      if (AC) audioCtxRef.current = new AC();
    }
    if (audioCtxRef.current && audioCtxRef.current.state === 'suspended') {
      audioCtxRef.current.resume().catch(() => {});
    }
    return audioCtxRef.current;
  };

  const playPcm16Base64 = (b64: string, sampleRate = 16000) => {
    try {
      const bin = atob(b64);
      const samples = Math.floor(bin.length / 2);
      if (samples === 0) return;
      const f32 = new Float32Array(samples);
      let sumSq = 0;
      for (let i = 0; i < samples; i++) {
        const lo = bin.charCodeAt(i * 2);
        const hi = bin.charCodeAt(i * 2 + 1);
        let val = (hi << 8) | lo;
        if (val >= 0x8000) val -= 0x10000;
        const norm = val / 32768;
        f32[i] = norm;
        sumSq += norm * norm;
      }
      const rms = Math.sqrt(sumSq / samples);
      setAudioLevel(Math.min(100, Math.round(rms * 320)));
      setAudioChunks((c) => c + 1);

      if (audioMutedRef.current) return;
      const ctx = ensureAudioContext();
      if (!ctx) return;
      const buf = ctx.createBuffer(1, samples, sampleRate);
      buf.copyToChannel(f32, 0);
      const src = ctx.createBufferSource();
      src.buffer = buf;
      src.connect(ctx.destination);
      const now = ctx.currentTime;
      const startAt = Math.max(now + 0.02, nextPlayTimeRef.current);
      if (startAt - now > 0.6) {
        // Resync if playback drifted
        nextPlayTimeRef.current = now + 0.03;
      }
      src.start(Math.max(now + 0.02, nextPlayTimeRef.current));
      nextPlayTimeRef.current = Math.max(now + 0.02, nextPlayTimeRef.current) + buf.duration;
    } catch {
      // ignore malformed audio frame
    }
  };

  const loadAll = async () => {
    try {
      const [dRes, tRes, lRes, cRes, sRes] = await Promise.all([
        apiFetch<{ device: Device }>(`/api/v1/devices/${deviceId}`),
        apiFetch<{ telemetry: TelemetrySample[] }>(`/api/v1/devices/${deviceId}/telemetry?limit=60`),
        apiFetch<{ locations: LocationPoint[] }>(`/api/v1/devices/${deviceId}/locations?limit=120`),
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
      setActiveSession(cur || null);
    } catch (e: any) {
      flash(e.message, 'err');
    }
  };

  useEffect(() => {
    loadAll();
    const unsub = socket.subscribe((env) => {
      if (env.device_id !== deviceId) return;
      if (env.type === 'device.telemetry') {
        setTelemetry((prev) => [env.payload, ...prev].slice(0, 60));
        setDevice((d) =>
          d
            ? {
                ...d,
                latest_telemetry: env.payload,
                online: true,
                last_seen_at: env.payload.recorded_at || new Date().toISOString(),
              }
            : d
        );
      } else if (env.type === 'device.location') {
        setLocations((prev) => [env.payload, ...prev].slice(0, 120));
        setDevice((d) =>
          d
            ? {
                ...d,
                latest_location: env.payload,
                online: true,
                last_seen_at: env.payload.recorded_at || new Date().toISOString(),
              }
            : d
        );
      } else if (env.type === 'device.status') {
        setDevice((d) => (d ? { ...d, online: !!env.payload?.online } : d));
      } else if (env.type === 'command.result') {
        apiFetch<{ commands: DeviceCommand[] }>(`/api/v1/devices/${deviceId}/commands`)
          .then((r) => setCommands(r.commands || []))
          .catch(() => {});
        if (env.payload?.stdout) {
          const preview = String(env.payload.stdout).slice(0, 140);
          flash(`Command ${env.payload.status}: ${preview}`, env.payload.exit_code === 0 ? 'ok' : 'err');
        }
      } else if (env.type === 'media.frame' && env.payload?.image_base64) {
        setLiveFrame(`data:image/jpeg;base64,${env.payload.image_base64}`);
        setFrameCount((n) => n + 1);
      } else if (env.type === 'media.audio' && env.payload?.audio_base64) {
        playPcm16Base64(env.payload.audio_base64, env.payload.sample_rate || 16000);
      } else if (env.type === 'session.accepted' || env.type === 'session.denied' || env.type === 'session.ended') {
        apiFetch<{ sessions: RemoteSession[] }>(`/api/v1/devices/${deviceId}/sessions`)
          .then((r) => {
            setSessions(r.sessions || []);
            const cur = (r.sessions || []).find((x) => x.status === 'active' || x.status === 'pending_consent');
            setActiveSession(cur || null);
          })
          .catch(() => {});
        if (env.type === 'session.accepted') {
          flash('Remote session ACTIVE and streaming live.', 'ok');
        } else if (env.type === 'session.ended' || env.type === 'session.denied') {
          setLiveFrame(null);
          setActiveSession(null);
          setAudioLevel(0);
          flash(env.type === 'session.denied' ? 'Session denied on device.' : 'Remote session ended.', 'info');
        }
      }
    });
    return () => {
      unsub();
      try { audioCtxRef.current?.close(); } catch {}
      audioCtxRef.current = null;
    };
  }, [deviceId]);

  const dispatchCommand = async (
    label: string,
    type: string,
    payload: Record<string, any> = {},
    requiresRoot = false
  ) => {
    setBusyAction(label);
    try {
      const res = await apiFetch<{ command: DeviceCommand; delivered: boolean }>(`/api/v1/devices/${deviceId}/commands`, {
        method: 'POST',
        body: JSON.stringify({ type, payload, requires_root: requiresRoot }),
      });
      setCommands((prev) => [res.command, ...prev]);
      flash(
        res.delivered
          ? `${label}: dispatched live to device.`
          : `${label}: queued (will run as soon as device reconnects).`,
        'ok'
      );
    } catch (e: any) {
      flash(`${label} failed: ${e.message}`, 'err');
    } finally {
      setBusyAction(null);
    }
  };

  const sendShellCommand = async (cmdText?: string) => {
    const command = (cmdText ?? shellInput).trim();
    if (!command) return;
    setShellInput('');
    await dispatchCommand(`Shell`, 'shell', { command }, useRoot);
  };

  const requestSession = async (sessionType: RemoteSession['session_type'], extraCfg: Record<string, any> = {}) => {
    if (sessionType === 'audio') {
      ensureAudioContext();
      setAudioChunks(0);
    }
    setBusyAction(`session-${sessionType}`);
    setFrameCount(0);
    try {
      const res = await apiFetch<{ session: RemoteSession; delivered: boolean }>(`/api/v1/devices/${deviceId}/sessions`, {
        method: 'POST',
        body: JSON.stringify({
          session_type: sessionType,
          config: { resolution, fps, lens: cameraLens, sample_rate: 16000, ...extraCfg },
        }),
      });
      setActiveSession(res.session);
      flash(
        res.delivered
          ? `Started ${sessionType.toUpperCase()} session — connecting stream...`
          : `Session queued (device currently offline).`,
        'ok'
      );
      const sRes = await apiFetch<{ sessions: RemoteSession[] }>(`/api/v1/devices/${deviceId}/sessions`);
      setSessions(sRes.sessions || []);
    } catch (e: any) {
      flash(e.message, 'err');
    } finally {
      setBusyAction(null);
    }
  };

  const endSession = async () => {
    if (!activeSession) return;
    setBusyAction('end-session');
    try {
      await apiFetch(`/api/v1/sessions/${activeSession.id}/end`, {
        method: 'POST',
        body: JSON.stringify({ device_id: deviceId }),
      });
      setActiveSession(null);
      setLiveFrame(null);
      setAudioLevel(0);
      flash('Remote session terminated.', 'info');
      const sRes = await apiFetch<{ sessions: RemoteSession[] }>(`/api/v1/devices/${deviceId}/sessions`);
      setSessions(sRes.sessions || []);
    } catch (e: any) {
      flash(e.message, 'err');
    } finally {
      setBusyAction(null);
    }
  };

  const flipCameraLive = () => {
    const nextLens: 'back' | 'front' = cameraLens === 'back' ? 'front' : 'back';
    setCameraLens(nextLens);
    if (activeSession && activeSession.session_type === 'camera') {
      socket.send({
        type: 'session.control',
        device_id: deviceId,
        session_id: activeSession.id,
        payload: { action: 'switch_camera', lens: nextLens },
      });
      flash(`Switching live camera to ${nextLens.toUpperCase()} lens...`, 'info');
    }
  };

  const sendRemoteInput = (payload: Record<string, any>) => {
    if (!activeSession) return;
    socket.send({
      type: 'remote.input',
      device_id: deviceId,
      session_id: activeSession.id,
      payload,
    });
  };

  const handleStreamPointerDown = (e: React.PointerEvent<HTMLImageElement>) => {
    if (!activeSession || activeSession.session_type !== 'screen') return;
    const rect = e.currentTarget.getBoundingClientRect();
    dragStartRef.current = {
      nx: (e.clientX - rect.left) / rect.width,
      ny: (e.clientY - rect.top) / rect.height,
      time: Date.now(),
    };
  };

  const handleStreamPointerUp = (e: React.PointerEvent<HTMLImageElement>) => {
    const start = dragStartRef.current;
    dragStartRef.current = null;
    if (!start || !activeSession || activeSession.session_type !== 'screen') return;
    const rect = e.currentTarget.getBoundingClientRect();
    const nx2 = (e.clientX - rect.left) / rect.width;
    const ny2 = (e.clientY - rect.top) / rect.height;
    const dist = Math.hypot(nx2 - start.nx, ny2 - start.ny);
    if (dist > 0.04) {
      sendRemoteInput({
        action: 'swipe',
        x1: Number(start.nx.toFixed(4)),
        y1: Number(start.ny.toFixed(4)),
        x2: Number(nx2.toFixed(4)),
        y2: Number(ny2.toFixed(4)),
        duration_ms: Math.min(800, Math.max(120, Date.now() - start.time)),
      });
    } else {
      sendRemoteInput({
        action: 'tap',
        norm_x: Number(nx2.toFixed(4)),
        norm_y: Number(ny2.toFixed(4)),
      });
    }
  };

  const extraInfo = useMemo(() => {
    try {
      return JSON.parse(device?.latest_telemetry?.extra_json || '{}');
    } catch {
      return {};
    }
  }, [device?.latest_telemetry?.extra_json]);

  if (!device) {
    return <div className="p-8 text-sm text-slate-400">Loading device intelligence...</div>;
  }

  const latest = device.latest_telemetry;
  const chartData = [...telemetry].reverse().map((t) => ({
    time: new Date(t.recorded_at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' }),
    battery: t.battery_pct,
    cpu: Math.round(t.cpu_pct),
  }));

  const ramPct = latest && latest.ram_total_mb > 0 ? Math.round((latest.ram_used_mb / latest.ram_total_mb) * 100) : 0;
  const storagePct = latest && latest.storage_total_mb > 0 ? Math.round((latest.storage_used_mb / latest.storage_total_mb) * 100) : 0;
  const canUseRoot =
    (currentUser.role === 'admin' || currentUser.role === 'super_admin') &&
    (device.root_status === 'rooted' || device.root_status === 'su_available' || device.root_status === 'su_available_not_granted');

  const noticeClass =
    noticeTone === 'ok'
      ? 'bg-emerald-500/10 border-emerald-500/40 text-emerald-300'
      : noticeTone === 'err'
        ? 'bg-red-500/10 border-red-500/40 text-red-300'
        : 'bg-sky-500/10 border-sky-500/30 text-sky-300';

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-3">
          <button onClick={onBack} className="p-2 rounded-lg border border-slate-200 dark:border-slate-800 hover:bg-slate-100 dark:hover:bg-slate-800">
            <ArrowLeft className="w-4 h-4" />
          </button>
          <div>
            <div className="flex flex-wrap items-center gap-2">
              <h2 className="text-xl font-bold">{device.name}</h2>
              <span className={`px-2 py-0.5 text-xs rounded-full font-medium flex items-center gap-1.5 ${device.online ? 'bg-emerald-500/15 text-emerald-400' : 'bg-slate-500/15 text-slate-400'}`}>
                <span className={`w-2 h-2 rounded-full ${device.online ? 'bg-emerald-400 animate-pulse' : 'bg-slate-500'}`} />
                {device.online ? 'Online' : 'Offline'}
              </span>
              {device.root_status === 'rooted' && (
                <span className="px-2 py-0.5 text-xs rounded-full bg-amber-500/15 text-amber-400 font-medium">Root Enabled</span>
              )}
              {device.device_owner && (
                <span className="px-2 py-0.5 text-xs rounded-full bg-sky-500/15 text-sky-400 font-medium">Device Owner</span>
              )}
              {extraInfo.unattended_owner_access && (
                <span className="px-2 py-0.5 text-xs rounded-full bg-cyan-500/15 text-cyan-300 font-medium">Unattended Ready</span>
              )}
              {device.lost_mode && (
                <span className="px-2 py-0.5 text-xs rounded-full bg-red-500/20 text-red-400 font-semibold animate-pulse">LOST MODE</span>
              )}
            </div>
            <p className="text-xs text-slate-500 dark:text-slate-400">
              {device.manufacturer} {device.model} • {device.os_version} ({device.arch}) • Patch {device.security_patch || 'N/A'} • App v{device.app_version || '1.0.0'} • IP {device.last_ip || 'N/A'}
            </p>
          </div>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <button
            disabled={busyAction !== null}
            onClick={() => dispatchCommand('Sync Telemetry', 'sync_telemetry')}
            className="flex items-center gap-1.5 px-3 py-2 text-xs rounded-lg bg-sky-600 hover:bg-sky-500 disabled:opacity-50 text-white font-medium"
          >
            <Radio className="w-3.5 h-3.5" /> Sync Now
          </button>
          <button
            disabled={busyAction !== null}
            onClick={() => dispatchCommand('Enable GPS & Locate', 'force_locate', {}, device.root_status === 'rooted')}
            className="flex items-center gap-1.5 px-3 py-2 text-xs rounded-lg bg-emerald-600 hover:bg-emerald-500 disabled:opacity-50 text-white font-medium"
          >
            <MapPin className="w-3.5 h-3.5" /> Force Locate
          </button>
          <button onClick={loadAll} className="flex items-center gap-1.5 px-3 py-2 text-xs rounded-lg border border-slate-200 dark:border-slate-700 hover:bg-slate-100 dark:hover:bg-slate-800">
            <RefreshCw className={`w-3.5 h-3.5 ${busyAction ? 'animate-spin' : ''}`} /> Refresh
          </button>
        </div>
      </div>

      {notice && (
        <div className={`p-3 rounded-xl border text-xs flex justify-between items-center ${noticeClass}`}>
          <span>{notice}</span>
          <button onClick={() => setNotice('')} className="opacity-70 hover:opacity-100 ml-3">Dismiss</button>
        </div>
      )}

      <div className="flex flex-wrap gap-2 border-b border-slate-200 dark:border-slate-800 pb-2">
        {[
          { id: 'overview', label: 'Telemetry & Telephony' },
          { id: 'location', label: 'Live Map & Proximity' },
          { id: 'remote', label: 'Live Screen / Cam / Audio' },
          { id: 'shell', label: 'ADB & Root Shell' },
          { id: 'protection', label: 'System Control & Policy' },
        ].map((item) => (
          <button
            key={item.id}
            onClick={() => setTab(item.id as any)}
            className={`px-3.5 py-2 text-xs font-medium rounded-lg transition ${
              tab === item.id ? 'bg-sky-600 text-white shadow-sm' : 'text-slate-500 hover:bg-slate-100 dark:hover:bg-slate-800'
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
                <div className="h-full bg-sky-500 transition-all duration-300" style={{ width: `${ramPct}%` }} />
              </div>
              <div className="text-xs text-slate-500 mt-1">{latest ? `${latest.ram_used_mb} / ${latest.ram_total_mb} MB` : '—'}</div>
            </div>
            <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
              <div className="flex items-center justify-between text-xs text-slate-400 mb-2">
                <span>Storage</span> <HardDrive className="w-4 h-4 text-indigo-400" />
              </div>
              <div className="text-2xl font-bold">{storagePct}%</div>
              <div className="w-full h-1.5 bg-slate-200 dark:bg-slate-800 rounded-full mt-2 overflow-hidden">
                <div className="h-full bg-indigo-500 transition-all duration-300" style={{ width: `${storagePct}%` }} />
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

          {/* Telephony & System Hardware Intelligence */}
          <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
            <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-2 text-xs">
              <div className="flex items-center justify-between">
                <h3 className="font-semibold flex items-center gap-1.5"><Signal className="w-4 h-4 text-cyan-400" /> Telephony & System State</h3>
                <span className="font-mono text-[11px] text-slate-400">Sync {extraInfo.telemetry_interval_sec ?? telemetrySec}s</span>
              </div>
              <div className="grid grid-cols-2 gap-2 text-[11px]">
                <div className="p-2 rounded-lg bg-slate-50 dark:bg-slate-950">
                  <div className="text-slate-400">Carrier / Operator</div>
                  <div className="font-semibold mt-0.5">{extraInfo.carrier || 'No SIM / Wi-Fi Only'}</div>
                </div>
                <div className="p-2 rounded-lg bg-slate-50 dark:bg-slate-950">
                  <div className="text-slate-400">SIM State / Data</div>
                  <div className="font-semibold mt-0.5">{extraInfo.sim_state || 'Unknown'} • {extraInfo.mobile_data_enabled ? 'Data ON' : 'Data OFF'}</div>
                </div>
                <div className="p-2 rounded-lg bg-slate-50 dark:bg-slate-950">
                  <div className="text-slate-400">GPS / Location Provider</div>
                  <div className="font-semibold mt-0.5">{extraInfo.gps_enabled ? 'Enabled' : 'Disabled'}</div>
                </div>
                <div className="p-2 rounded-lg bg-slate-50 dark:bg-slate-950">
                  <div className="text-slate-400">ADB / Unattended Mode</div>
                  <div className="font-semibold mt-0.5">ADB {extraInfo.adb_enabled ? 'ON' : 'OFF'} • {extraInfo.unattended_owner_access ? 'Unattended ON' : 'Consent Mode'}</div>
                </div>
              </div>
            </div>

            <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-2 text-xs">
              <h3 className="font-semibold flex items-center gap-1.5"><Smartphone className="w-4 h-4 text-indigo-400" /> Installed User Apps ({latest?.running_apps?.length || 0})</h3>
              <div className="max-h-28 overflow-y-auto flex flex-wrap gap-1">
                {(latest?.running_apps || []).map((pkg) => (
                  <span key={pkg} className="px-2 py-0.5 rounded bg-slate-100 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 font-mono text-[10px]">
                    {pkg}
                  </span>
                ))}
                {(!latest?.running_apps || latest.running_apps.length === 0) && (
                  <span className="text-slate-500">No app inventory reported yet.</span>
                )}
              </div>
            </div>
          </div>

          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
            <h3 className="text-sm font-semibold mb-4">Real-Time Battery & CPU Telemetry Trend</h3>
            {chartData.length > 0 ? (
              <div className="h-60">
                <ResponsiveContainer width="100%" height="100%">
                  <AreaChart data={chartData}>
                    <CartesianGrid strokeDasharray="3 3" stroke="#334155" opacity={0.25} />
                    <XAxis dataKey="time" stroke="#94a3b8" fontSize={11} />
                    <YAxis domain={[0, 100]} stroke="#94a3b8" fontSize={11} />
                    <Tooltip contentStyle={{ backgroundColor: '#0f172a', border: '1px solid #334155', borderRadius: 8, fontSize: 12 }} />
                    <Area type="monotone" dataKey="battery" name="Battery %" stroke="#10b981" fill="#10b981" fillOpacity={0.18} isAnimationActive={false} />
                    <Area type="monotone" dataKey="cpu" name="CPU %" stroke="#38bdf8" fill="#38bdf8" fillOpacity={0.15} isAnimationActive={false} />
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
          <div className="flex flex-wrap items-center justify-between gap-2 p-3 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 text-xs">
            <span className="text-slate-400">
              Use <strong>Google Hybrid / Satellite</strong> for close-up building views and <strong>My Proximity</strong> for real-time distance & bearing from your controller device.
            </span>
            <button
              disabled={busyAction !== null}
              onClick={() => dispatchCommand('Turn ON GPS & Locate', 'force_locate', {}, device.root_status === 'rooted')}
              className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white font-medium"
            >
              <MapPin className="w-3.5 h-3.5" /> Turn ON Location & Fetch GPS Now
            </button>
          </div>
          <FleetMap devices={[device]} geofences={geofences} trail={locations} height="470px" />
          <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800">
            <h3 className="text-sm font-semibold mb-3 flex items-center gap-2"><MapPin className="w-4 h-4 text-sky-400" /> Recent Location Points ({locations.length})</h3>
            <div className="max-h-56 overflow-y-auto text-xs divide-y divide-slate-200 dark:divide-slate-800">
              {locations.slice(0, 30).map((p) => (
                <div key={p.id} className="py-2 flex items-center justify-between">
                  <span className="font-mono">{p.lat.toFixed(6)}, {p.lng.toFixed(6)}</span>
                  <span className="text-slate-400">±{Math.round(p.accuracy_m)}m ({p.provider})</span>
                  <span className="text-slate-500">{new Date(p.recorded_at).toLocaleString()}</span>
                </div>
              ))}
              {locations.length === 0 && <div className="py-4 text-slate-500">No location reports yet. Click "Turn ON Location & Fetch GPS Now" above.</div>}
            </div>
          </div>
        </div>
      )}

      {tab === 'remote' && (
        <div className="grid grid-cols-1 lg:grid-cols-3 gap-5">
          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
            <h3 className="text-sm font-semibold">Live Remote Media & Control</h3>
            <p className="text-xs text-slate-400">
              Streams live screen, back/front camera, or microphone audio. When <strong>Unattended Owner Access</strong> is enabled on a rooted / Device Owner device, sessions connect immediately without waiting on-device.
            </p>
            <div className="grid grid-cols-3 gap-2">
              <div>
                <label className="text-[11px] text-slate-400">Resolution</label>
                <select value={resolution} onChange={(e) => setResolution(e.target.value)} className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-2 py-1.5 text-xs">
                  <option value="480p">480p</option>
                  <option value="720p">720p</option>
                  <option value="1080p">1080p</option>
                </select>
              </div>
              <div>
                <label className="text-[11px] text-slate-400">FPS</label>
                <select value={fps} onChange={(e) => setFps(Number(e.target.value))} className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-2 py-1.5 text-xs">
                  <option value={2}>2 FPS</option>
                  <option value={5}>5 FPS</option>
                  <option value={10}>10 FPS</option>
                  <option value={15}>15 FPS</option>
                </select>
              </div>
              <div>
                <label className="text-[11px] text-slate-400">Camera</label>
                <select value={cameraLens} onChange={(e) => setCameraLens(e.target.value as 'back' | 'front')} className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-2 py-1.5 text-xs">
                  <option value="back">Rear</option>
                  <option value="front">Front</option>
                </select>
              </div>
            </div>

            <div className="grid grid-cols-2 gap-2">
              <button
                disabled={busyAction !== null}
                onClick={() => requestSession(device.platform === 'android' ? 'screen' : 'pc')}
                className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-sky-600 hover:bg-sky-500 disabled:opacity-50 text-white text-xs font-medium"
              >
                <Monitor className="w-4 h-4" /> {device.platform === 'android' ? 'Live Screen' : 'Remote PC'}
              </button>
              <button
                disabled={busyAction !== null}
                onClick={() => requestSession('camera')}
                className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-indigo-600 hover:bg-indigo-500 disabled:opacity-50 text-white text-xs font-medium"
              >
                <Camera className="w-4 h-4" /> Live Camera
              </button>
              <button
                disabled={busyAction !== null}
                onClick={() => requestSession('audio')}
                className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-emerald-600 hover:bg-emerald-500 disabled:opacity-50 text-white text-xs font-medium"
              >
                <Mic className="w-4 h-4" /> Live Audio
              </button>
              {activeSession ? (
                <button
                  disabled={busyAction !== null}
                  onClick={endSession}
                  className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-red-600 hover:bg-red-500 text-white text-xs font-medium"
                >
                  End Session
                </button>
              ) : (
                <button
                  type="button"
                  onClick={flipCameraLive}
                  className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-slate-200 dark:bg-slate-800 hover:bg-slate-300 dark:hover:bg-slate-700 text-xs font-medium"
                >
                  <RotateCw className="w-3.5 h-3.5" /> Lens: {cameraLens}
                </button>
              )}
            </div>

            {activeSession?.session_type === 'camera' && (
              <button
                type="button"
                onClick={flipCameraLive}
                className="w-full flex items-center justify-center gap-1.5 py-2 rounded-lg bg-indigo-500/20 border border-indigo-500/40 text-indigo-300 text-xs font-medium"
              >
                <RotateCw className="w-3.5 h-3.5" /> Flip Live Camera ({cameraLens === 'back' ? 'Switch to Front' : 'Switch to Rear'})
              </button>
            )}

            {/* Live Audio Meter & Mute Controls */}
            {(activeSession?.session_type === 'audio' || audioChunks > 0) && (
              <div className="p-3 rounded-xl bg-emerald-950/40 border border-emerald-500/30 space-y-2 text-xs">
                <div className="flex items-center justify-between">
                  <span className="font-medium text-emerald-300 flex items-center gap-1.5">
                    <Mic className="w-3.5 h-3.5 animate-pulse" /> Live Audio Stream ({audioChunks} pkts)
                  </span>
                  <button
                    onClick={() => setAudioMuted((m) => !m)}
                    className="p-1.5 rounded bg-slate-800 hover:bg-slate-700 text-slate-200"
                    title={audioMuted ? 'Unmute' : 'Mute'}
                  >
                    {audioMuted ? <VolumeX className="w-3.5 h-3.5 text-red-400" /> : <Volume2 className="w-3.5 h-3.5 text-emerald-400" />}
                  </button>
                </div>
                <div className="w-full h-2 bg-slate-900 rounded-full overflow-hidden">
                  <div className="h-full bg-emerald-400 transition-all duration-100" style={{ width: `${audioLevel}%` }} />
                </div>
              </div>
            )}

            <div className="pt-3 border-t border-slate-200 dark:border-slate-800">
              <div className="text-xs font-medium mb-2">Session History</div>
              <div className="space-y-1.5 max-h-36 overflow-y-auto text-xs">
                {sessions.slice(0, 8).map((s) => (
                  <div key={s.id} className="flex justify-between text-slate-400">
                    <span className="uppercase font-mono">{s.session_type}</span>
                    <span>{s.status}</span>
                  </div>
                ))}
              </div>
            </div>
          </div>

          <div className="lg:col-span-2 p-4 rounded-xl bg-slate-950 border border-slate-800 flex flex-col items-center justify-between min-h-[420px] gap-3">
            <div className="w-full flex items-center justify-between text-[11px] text-slate-400">
              <span>
                {activeSession
                  ? `Session: ${activeSession.session_type.toUpperCase()} (${activeSession.status}) • Frames: ${frameCount}`
                  : 'Standby — Ready for Live Stream'}
              </span>
              {liveFrame && (
                <a
                  href={liveFrame}
                  download={`aegis-${device.name}-${Date.now()}.jpg`}
                  className="flex items-center gap-1 px-2 py-1 rounded bg-slate-800 hover:bg-slate-700 text-sky-300"
                >
                  <Download className="w-3 h-3" /> Save Frame
                </a>
              )}
            </div>

            {liveFrame ? (
              <img
                src={liveFrame}
                alt="Live Authorized Stream"
                draggable={false}
                onPointerDown={handleStreamPointerDown}
                onPointerUp={handleStreamPointerUp}
                className="max-h-[460px] rounded-lg border border-slate-700 cursor-crosshair select-none touch-none"
              />
            ) : (
              <div className="text-center text-slate-500 space-y-2 my-auto py-12">
                {activeSession?.session_type === 'audio' ? (
                  <Mic className="w-12 h-12 mx-auto text-emerald-400 animate-pulse" />
                ) : (
                  <Monitor className="w-10 h-10 mx-auto opacity-40" />
                )}
                <div className="text-sm font-medium text-slate-300">
                  {activeSession
                    ? `${activeSession.session_type.toUpperCase()} Session: ${activeSession.status}`
                    : 'No Active Media Session'}
                </div>
                <p className="text-xs max-w-sm">
                  Click <strong>Live Screen</strong>, <strong>Live Camera</strong>, or <strong>Live Audio</strong> to connect. Click or drag on a live screen stream to tap or swipe remotely.
                </p>
              </div>
            )}

            {/* Interactive Android Remote Navigation & Text Input Bar */}
            {activeSession?.session_type === 'screen' && device.platform === 'android' && (
              <div className="w-full space-y-2 pt-2 border-t border-slate-800">
                <div className="flex flex-wrap items-center justify-center gap-2 text-xs">
                  <button onClick={() => sendRemoteInput({ action: 'keyevent', keycode: 4 })} className="flex items-center gap-1 px-3 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200"><ChevronLeft className="w-3.5 h-3.5" /> Back</button>
                  <button onClick={() => sendRemoteInput({ action: 'keyevent', keycode: 3 })} className="flex items-center gap-1 px-3 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200"><Home className="w-3.5 h-3.5" /> Home</button>
                  <button onClick={() => sendRemoteInput({ action: 'keyevent', keycode: 187 })} className="flex items-center gap-1 px-3 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200"><Square className="w-3 h-3" /> Recents</button>
                  <button onClick={() => sendRemoteInput({ action: 'keyevent', keycode: 224 })} className="flex items-center gap-1 px-3 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-amber-300"><Power className="w-3.5 h-3.5" /> Wake</button>
                  <button onClick={() => sendRemoteInput({ action: 'keyevent', keycode: 25 })} className="px-2.5 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200">Vol-</button>
                  <button onClick={() => sendRemoteInput({ action: 'keyevent', keycode: 24 })} className="px-2.5 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200">Vol+</button>
                </div>
                <form
                  onSubmit={(e) => {
                    e.preventDefault();
                    if (!remoteText.trim()) return;
                    sendRemoteInput({ action: 'text', text: remoteText });
                    setRemoteText('');
                  }}
                  className="flex gap-2"
                >
                  <input
                    value={remoteText}
                    onChange={(e) => setRemoteText(e.target.value)}
                    placeholder="Type text to inject into active field on device..."
                    className="flex-1 bg-slate-900 border border-slate-700 rounded-lg px-3 py-1.5 text-xs text-slate-100"
                  />
                  <button type="submit" className="px-3 py-1.5 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-medium">Send Text</button>
                </form>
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
                <Terminal className="w-4 h-4" /> Authenticated ADB & Root Shell (Audit Logged — supports <code>adb shell ...</code>, <code>pm</code>, <code>dpm</code>, <code>dumpsys</code>, <code>settings</code>)
              </div>
            </div>
            <div className="flex flex-wrap gap-1.5 mb-3">
              {[
                'adb shell dumpsys battery',
                'adb shell pm list packages -3',
                'adb shell dumpsys location | head -n 35',
                'adb shell dumpsys telephony.registry | head -n 35',
                'adb shell ip addr',
                'adb shell logcat -d -t 30',
                'uname -a',
                'id',
              ].map((preset) => (
                <button
                  key={preset}
                  onClick={() => sendShellCommand(preset)}
                  className="px-2 py-1 text-[11px] font-mono rounded bg-slate-800 hover:bg-slate-700 text-sky-200"
                >
                  {preset}
                </button>
              ))}
            </div>

            <div className="h-80 overflow-y-auto terminal-scroll bg-black/60 rounded-lg p-3 font-mono text-xs space-y-3 mb-3">
              {commands.slice(0, 35).reverse().map((c) => {
                let parsedCmd = c.type;
                try {
                  const j = JSON.parse(c.payload_json || '{}');
                  parsedCmd = j.command ? j.command : `${c.type} ${Object.keys(j).length ? c.payload_json : ''}`.trim();
                } catch {}
                return (
                  <div key={c.id} className="border-b border-slate-800/80 pb-2">
                    <div className="text-sky-400">
                      {c.requires_root ? '[ROOT] ' : ''}$ {parsedCmd}{' '}
                      <span className="text-slate-500">({c.status} • exit {c.exit_code} • {c.actor_email})</span>
                    </div>
                    {c.stdout && <pre className="text-emerald-300 whitespace-pre-wrap mt-1">{c.stdout}</pre>}
                    {c.stderr && <pre className="text-red-400 whitespace-pre-wrap mt-1">{c.stderr}</pre>}
                  </div>
                );
              })}
              {commands.length === 0 && (
                <div className="text-slate-500">No commands executed on this device yet. Try any <code>adb shell ...</code> or Linux command below.</div>
              )}
            </div>

            <form onSubmit={(e) => { e.preventDefault(); sendShellCommand(); }} className="flex flex-wrap gap-2">
              <input
                value={shellInput}
                onChange={(e) => setShellInput(e.target.value)}
                placeholder="e.g. adb shell dumpsys battery  OR  pm list packages  OR  settings get secure location_mode"
                className="flex-1 min-w-[240px] bg-slate-900 border border-slate-700 rounded-lg px-3 py-2 font-mono text-xs focus:outline-none focus:border-sky-500"
              />
              {canUseRoot && (
                <label className="flex items-center gap-1.5 px-3 py-2 rounded-lg bg-amber-500/10 border border-amber-500/30 text-amber-300 text-xs cursor-pointer">
                  <input type="checkbox" checked={useRoot} onChange={(e) => setUseRoot(e.target.checked)} /> Root (su)
                </label>
              )}
              <button disabled={busyAction !== null} type="submit" className="flex items-center gap-1.5 px-4 py-2 rounded-lg bg-sky-600 hover:bg-sky-500 disabled:opacity-50 text-xs font-medium">
                <Send className="w-3.5 h-3.5" /> Execute
              </button>
            </form>
          </div>
        </div>
      )}

      {tab === 'protection' && (
        <div className="grid grid-cols-1 md:grid-cols-2 gap-5">
          {/* Remote System & Lost-Device Recovery Controls */}
          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
            <h3 className="text-sm font-semibold flex items-center gap-2"><Lock className="w-4 h-4 text-sky-400" /> Lost-Device & Full System Controls</h3>
            <p className="text-xs text-slate-400">
              Direct Device Owner + Root system controls. Turn on GPS remotely, ring max-volume recovery alarm, display lockscreen owner message, manage radios, or reboot.
            </p>
            <textarea
              rows={2}
              value={lostMessage}
              onChange={(e) => setLostMessage(e.target.value)}
              className="w-full bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg p-2.5 text-xs"
            />
            <div className="grid grid-cols-2 gap-2">
              <button
                disabled={busyAction !== null}
                onClick={async () => {
                  setBusyAction('lock');
                  try {
                    await apiFetch(`/api/v1/devices/${deviceId}/lock`, { method: 'POST' });
                    flash('Remote lock dispatched.', 'ok');
                  } catch (e: any) { flash(e.message, 'err'); }
                  finally { setBusyAction(null); }
                }}
                className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-medium"
              >
                <Lock className="w-3.5 h-3.5" /> Remote Lock
              </button>
              <button
                disabled={busyAction !== null}
                onClick={async () => {
                  setBusyAction('lost');
                  try {
                    await apiFetch(`/api/v1/devices/${deviceId}/lost-mode`, {
                      method: 'POST',
                      body: JSON.stringify({ enabled: !device.lost_mode, message: lostMessage, alarm: !device.lost_mode }),
                    });
                    flash(!device.lost_mode ? 'Lost Mode ACTIVATED.' : 'Lost Mode disabled.', 'ok');
                    loadAll();
                  } catch (e: any) { flash(e.message, 'err'); }
                  finally { setBusyAction(null); }
                }}
                className={`flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg text-white text-xs font-medium ${device.lost_mode ? 'bg-emerald-600 hover:bg-emerald-500' : 'bg-red-600 hover:bg-red-500'}`}
              >
                <AlertTriangle className="w-3.5 h-3.5" /> {device.lost_mode ? 'Disable Lost Mode' : 'Activate Lost Mode'}
              </button>
              <button
                disabled={busyAction !== null}
                onClick={() => dispatchCommand('Turn ON GPS & Locate', 'force_locate', {}, device.root_status === 'rooted')}
                className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white text-xs font-medium"
              >
                <MapPin className="w-3.5 h-3.5" /> Enable GPS & Locate
              </button>
              <button
                disabled={busyAction !== null}
                onClick={() => dispatchCommand('Lock Screen Banner', 'set_lockscreen_msg', { message: lostMessage })}
                className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-indigo-600 hover:bg-indigo-500 text-white text-xs font-medium"
              >
                <ShieldCheck className="w-3.5 h-3.5" /> Set Lockscreen Msg
              </button>
              <button
                disabled={busyAction !== null}
                onClick={() => dispatchCommand('Ring Recovery Alarm', 'ring_alarm', { duration_sec: 30 })}
                className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-amber-600 hover:bg-amber-500 text-white text-xs font-medium"
              >
                <BellRing className="w-3.5 h-3.5" /> Ring Alarm (Max Vol)
              </button>
              <button
                disabled={busyAction !== null}
                onClick={() => dispatchCommand('Stop Alarm', 'stop_alarm')}
                className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-slate-700 hover:bg-slate-600 text-white text-xs font-medium"
              >
                <BellOff className="w-3.5 h-3.5" /> Stop Alarm
              </button>
              <button
                disabled={busyAction !== null}
                onClick={() => dispatchCommand('Enable Wi-Fi', 'toggle_wifi', { enabled: true }, device.root_status === 'rooted')}
                className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 text-sky-300 text-xs font-medium"
              >
                <Wifi className="w-3.5 h-3.5" /> Force Wi-Fi ON
              </button>
              <button
                disabled={busyAction !== null}
                onClick={() => dispatchCommand('Enable Mobile Data', 'toggle_mobile_data', { enabled: true }, device.root_status === 'rooted')}
                className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 text-emerald-300 text-xs font-medium"
              >
                <Signal className="w-3.5 h-3.5" /> Force Mobile Data ON
              </button>
              <button
                disabled={busyAction !== null}
                onClick={() => dispatchCommand('Auto-Grant All Permissions', 'grant_all_permissions')}
                className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 text-cyan-300 text-xs font-medium"
              >
                <Wrench className="w-3.5 h-3.5" /> Grant All Permissions
              </button>
              <button
                disabled={busyAction !== null}
                onClick={() => dispatchCommand('Wireless ADB (5555)', 'toggle_adb_wifi', { enabled: true }, true)}
                className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 text-amber-300 text-xs font-medium"
              >
                <Terminal className="w-3.5 h-3.5" /> Enable ADB Wi-Fi
              </button>
              <button
                disabled={busyAction !== null}
                onClick={() => dispatchCommand('Telephony Report', 'telephony_info')}
                className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200 text-xs font-medium"
              >
                <Signal className="w-3.5 h-3.5" /> Telephony Report
              </button>
              <button
                disabled={busyAction !== null}
                onClick={() => {
                  if (confirm(`Reboot ${device.name} remotely?`)) {
                    dispatchCommand('Reboot Device', 'reboot_device', {}, device.root_status === 'rooted');
                  }
                }}
                className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-red-900/80 hover:bg-red-800 text-red-100 text-xs font-medium"
              >
                <Power className="w-3.5 h-3.5" /> Reboot Device
              </button>
            </div>
          </div>

          {/* Unrestricted Sync Policy (1s–3600s) & Lifecycle */}
          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
            <h3 className="text-sm font-semibold flex items-center gap-2"><ShieldAlert className="w-4 h-4 text-amber-400" /> Unrestricted Telemetry & Sync Policy</h3>
            <p className="text-xs text-slate-400">
              Set any interval from <strong>1 second (Live Tracking)</strong> up to 3600 seconds. Sub-5s intervals stream directly over the persistent WebSocket with zero rate limits.
            </p>
            <div className="flex flex-wrap gap-1.5">
              {[
                { label: '1s Live', t: 1, l: 2 },
                { label: '3s Fast', t: 3, l: 5 },
                { label: '5s Active', t: 5, l: 10 },
                { label: '15s Balanced', t: 15, l: 30 },
                { label: '30s Standard', t: 30, l: 60 },
              ].map((p) => (
                <button
                  key={p.label}
                  type="button"
                  onClick={() => { setTelemetrySec(p.t); setLocationSec(p.l); }}
                  className="px-2.5 py-1 rounded-lg bg-slate-100 dark:bg-slate-800 hover:bg-sky-600 hover:text-white text-[11px] font-medium transition"
                >
                  {p.label}
                </button>
              ))}
            </div>
            <div className="grid grid-cols-2 gap-3 text-xs">
              <div>
                <label className="text-slate-400">Telemetry Interval (1–3600s)</label>
                <input
                  type="number"
                  min={1}
                  max={3600}
                  value={telemetrySec}
                  onChange={(e) => setTelemetrySec(Number(e.target.value))}
                  className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-2.5 py-1.5"
                />
              </div>
              <div>
                <label className="text-slate-400">Location Interval (1–3600s)</label>
                <input
                  type="number"
                  min={1}
                  max={3600}
                  value={locationSec}
                  onChange={(e) => setLocationSec(Number(e.target.value))}
                  className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg px-2.5 py-1.5"
                />
              </div>
            </div>
            <button
              disabled={busyAction !== null}
              onClick={async () => {
                setBusyAction('save-policy');
                try {
                  const policyJson = JSON.stringify({
                    telemetry_interval_sec: Math.max(1, Math.min(3600, telemetrySec)),
                    location_interval_sec: Math.max(1, Math.min(3600, locationSec)),
                  });
                  await apiFetch(`/api/v1/devices/${deviceId}`, {
                    method: 'PATCH',
                    body: JSON.stringify({ policy_json: policyJson }),
                  });
                  flash(`Live policy pushed (${telemetrySec}s telemetry / ${locationSec}s location).`, 'ok');
                  loadAll();
                } catch (e: any) { flash(e.message, 'err'); }
                finally { setBusyAction(null); }
              }}
              className="px-4 py-2 rounded-lg bg-sky-600 hover:bg-sky-500 disabled:opacity-50 text-white text-xs font-medium"
            >
              Save & Push Live Policy
            </button>
            {device.identity_hash && (
              <div className="text-[11px] font-mono text-slate-500 break-all">
                Identity Hash: {device.identity_hash.slice(0, 32)}…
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
                  flash('Device credentials revoked.', 'ok');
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
