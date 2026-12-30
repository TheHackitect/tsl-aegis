import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowLeft, Lock, AlertTriangle, Terminal, Monitor, Camera, Mic, MicOff, MapPin, ShieldCheck, ShieldAlert,
  Send, RefreshCw, Ban, Trash2, Volume2, VolumeX, BellRing, BellOff, Wifi, Signal, RotateCw,
  Power, ChevronLeft, Home, Square, Download, Radio, Wrench, Phone, PhoneIncoming, PhoneOff, MessageSquare, Users,
  FolderOpen, FileText, ArrowUpCircle, Keyboard, Activity, Clock, Shield, Unlock, Globe, StopCircle,
} from 'lucide-react';
import { ResponsiveContainer, AreaChart, Area, XAxis, YAxis, Tooltip, CartesianGrid, Legend } from 'recharts';
import { apiFetch, type AdminSocket } from '../api/client';
import type { Device, DeviceCommand, Geofence, LocationPoint, RemoteSession, TelemetrySample, User } from '../types/aegis';
import { FleetMap } from '../components/FleetMap';
import { PasswordInput } from '../components/PasswordInput';
import { DynamicMdmPanel } from '../components/DynamicMdmPanel';
import { formatLastSeen, useNowTick } from '../utils/time';

const SciFiSvgGauge: React.FC<{ label: string; pct: number; subtitle: string; color: string }> = ({ label, pct, subtitle, color }) => {
  const clamped = Math.max(0, Math.min(100, Math.round(pct)));
  const r = 42;
  const circ = 2 * Math.PI * r;
  const arcLen = circ * 0.75;
  const dashOffset = arcLen - (clamped / 100) * arcLen;
  return (
    <div className="p-3.5 rounded-2xl bg-slate-950/90 border border-slate-800/90 hover:border-sky-500/40 transition flex flex-col items-center justify-center relative overflow-hidden">
      <div className="relative w-28 h-28 flex items-center justify-center">
        <svg className="w-28 h-28 rotate-[135deg]" viewBox="0 0 100 100">
          <circle cx="50" cy="50" r={r} fill="none" stroke="#1e293b" strokeWidth="7" strokeDasharray={`${arcLen} ${circ}`} strokeLinecap="round" />
          <circle
            cx="50" cy="50" r={r} fill="none" stroke={color} strokeWidth="7"
            strokeDasharray={`${arcLen} ${circ}`} strokeDashoffset={dashOffset} strokeLinecap="round"
            style={{ transition: 'stroke-dashoffset 450ms ease-out', filter: `drop-shadow(0 0 6px ${color}80)` }}
          />
        </svg>
        <div className="absolute inset-0 flex flex-col items-center justify-center">
          <span className="text-[9px] font-mono tracking-wider text-slate-400 uppercase">{label}</span>
          <span className="text-xl font-bold font-mono text-white">{clamped}%</span>
        </div>
      </div>
      <div className="text-[11px] font-mono text-slate-400 truncate max-w-full mt-1">{subtitle}</div>
    </div>
  );
};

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
  const [tab, setTab] = useState<'overview' | 'location' | 'remote' | 'comms' | 'data' | 'shell' | 'protection'>('overview');

  // Shell & Remote state
  const [shellInput, setShellInput] = useState('');
  const [useRoot, setUseRoot] = useState(false);
  const [lostMessage, setLostMessage] = useState('This device is protected by Thehackitect Solutions Limited (TSL Aegis). Please contact the owner.');
  const [hasLiveFrame, setHasLiveFrame] = useState(false);
  const [frameCount, setFrameCount] = useState(0);
  const [activeSession, setActiveSession] = useState<RemoteSession | null>(null);
  const [resolution, setResolution] = useState('720p');
  const [fps, setFps] = useState(10);
  const [cameraLens, setCameraLens] = useState<'back' | 'front'>('back');
  const [withAudio, setWithAudio] = useState(true);
  const [streamAudioOn, setStreamAudioOn] = useState(false);
  const [showFnKeys, setShowFnKeys] = useState(false);
  const [remoteText, setRemoteText] = useState('');
  const [captureKeyboard, setCaptureKeyboard] = useState(false);
  const [telemetrySec, setTelemetrySec] = useState(5);
  const [locationSec, setLocationSec] = useState(10);
  const [busyAction, setBusyAction] = useState<string | null>(null);
  const [notice, setNotice] = useState('');
  const [noticeTone, setNoticeTone] = useState<'info' | 'ok' | 'err'>('info');

  // Flicker-free double-buffered canvas refs
  const streamCanvasRef = useRef<HTMLCanvasElement | null>(null);
  const latestFrameUrlRef = useRef<string | null>(null);
  const lastMoveSentRef = useRef<number>(0);
  const longPressTimerRef = useRef<number | null>(null);
  const longPressFiredRef = useRef<boolean>(false);

  // Telephony, SMS, Calls, Contacts & VoIP/SIP state
  const [telephonyFull, setTelephonyFull] = useState<any>(null);
  const [smsList, setSmsList] = useState<any[]>([]);
  const [smsBox, setSmsBox] = useState<'all' | 'inbox' | 'sent'>('all');
  const [smsTo, setSmsTo] = useState('');
  const [smsBody, setSmsBody] = useState('');
  const [callLogs, setCallLogs] = useState<any[]>([]);
  const [dialNumber, setDialNumber] = useState('');
  const [dialSpeaker, setDialSpeaker] = useState(true);
  const [callSpeakerOn, setCallSpeakerOn] = useState(false);
  const [callMicMuted, setCallMicMuted] = useState(false);
  const [callVolumePct, setCallVolumePct] = useState(80);
  const [sipServer, setSipServer] = useState('');
  const [sipPort, setSipPort] = useState(5060);
  const [sipUsername, setSipUsername] = useState('');
  const [sipPassword, setSipPassword] = useState('');
  const [sipDisplayName, setSipDisplayName] = useState('TSL Aegis');
  const [sipTarget, setSipTarget] = useState('');
  const [sipStatus, setSipStatus] = useState<any>(null);
  const [contacts, setContacts] = useState<any[]>([]);
  const [contactFilter, setContactFilter] = useState('');

  // Dynamic DPM & Root Catalog + GitHub Release Update state
  const [dpmCatalog, setDpmCatalog] = useState<any>(null);
  const [rootCatalog, setRootCatalog] = useState<any>(null);
  const [latestRelease, setLatestRelease] = useState<any>(null);
  const nowMs = useNowTick(5000);

  // Storage, Accounts, App Usage state
  const [storagePath, setStoragePath] = useState('/storage/emulated/0');
  const [storageParent, setStorageParent] = useState('/storage/emulated/0');
  const [storageEntries, setStorageEntries] = useState<any[]>([]);
  const [accounts, setAccounts] = useState<any[]>([]);
  const [appUsage, setAppUsage] = useState<any[]>([]);
  const [usageGranted, setUsageGranted] = useState<boolean | null>(null);
  const [appSearch, setAppSearch] = useState('');

  // Device Owner Toggle Locks state
  const [locks, setLocks] = useState<Record<string, boolean>>({
    lock_location: false,
    lock_mobile_data: false,
    lock_wifi: false,
    lock_airplane_mode: false,
    lock_factory_reset: true,
    lock_safe_boot: true,
    lock_uninstall: true,
    lock_usb_transfer: false,
    lock_add_user: true,
  });

  // Track pending structured command IDs so results auto-populate Telephony/SMS/Files/Apps panels
  const pendingCmdMapRef = useRef<Map<string, string>>(new Map());

  // Audio playback state
  const [audioMuted, setAudioMuted] = useState(false);
  const [audioLevel, setAudioLevel] = useState(0);
  const [audioChunks, setAudioChunks] = useState(0);
  const audioCtxRef = useRef<AudioContext | null>(null);
  const nextPlayTimeRef = useRef<number>(0);
  const audioMutedRef = useRef(audioMuted);
  audioMutedRef.current = audioMuted;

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
      setAudioLevel(Math.min(100, Math.round(Math.sqrt(sumSq / samples) * 320)));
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
      if (startAt - now > 0.6) nextPlayTimeRef.current = now + 0.03;
      src.start(Math.max(now + 0.02, nextPlayTimeRef.current));
      nextPlayTimeRef.current = Math.max(now + 0.02, nextPlayTimeRef.current) + buf.duration;
    } catch {}
  };

  const consumeStructuredResult = (cmdType: string, stdout: string, stderr: string) => {
    if (cmdType === 'dpm_execute') {
      if (stderr && !stdout) {
        flash(`DPM failed: ${stderr}`, 'err');
      } else {
        flash(stdout || 'DPM policy updated.', 'ok');
      }
      dispatchCommand('Sync DPM State', 'dpm_catalog', {}, false, true);
      return;
    }
    if (stderr && !stdout) {
      flash(`${cmdType} error: ${stderr}`, 'err');
      return;
    }
    try {
      const parsed = JSON.parse(stdout || '{}');
      if (parsed.error) {
        flash(`${cmdType}: ${parsed.error}`, 'err');
        return;
      }
      switch (cmdType) {
        case 'telephony_info':
          setTelephonyFull(parsed);
          flash('Full telephony & SIM telemetry refreshed.', 'ok');
          break;
        case 'sms_list':
          setSmsList(parsed.messages || []);
          flash(`Loaded ${(parsed.messages || []).length} SMS message(s).`, 'ok');
          break;
        case 'call_logs':
          setCallLogs(parsed.calls || []);
          flash(`Loaded ${(parsed.calls || []).length} call log entries.`, 'ok');
          break;
        case 'contacts_list':
          setContacts(parsed.contacts || []);
          flash(`Loaded ${(parsed.contacts || []).length} contact(s).`, 'ok');
          break;
        case 'storage_list':
          setStoragePath(parsed.path || '/storage/emulated/0');
          setStorageParent(parsed.parent || '/storage/emulated/0');
          setStorageEntries(parsed.entries || []);
          flash(`Opened ${parsed.path} (${(parsed.entries || []).length} items).`, 'ok');
          break;
        case 'storage_download':
          if (parsed.content_base64 && parsed.name) {
            const bin = atob(parsed.content_base64);
            const bytes = new Uint8Array(bin.length);
            for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
            const blob = new Blob([bytes]);
            const url = URL.createObjectURL(blob);
            const a = document.createElement('a');
            a.href = url;
            a.download = parsed.name;
            a.click();
            URL.revokeObjectURL(url);
            flash(`Downloaded ${parsed.name} (${(parsed.size_bytes / 1024).toFixed(1)} KB).`, 'ok');
          }
          break;
        case 'accounts_list':
          setAccounts(parsed.accounts || []);
          flash(`Found ${(parsed.accounts || []).length} synced account(s).`, 'ok');
          break;
        case 'app_usage':
          setAppUsage(parsed.apps || []);
          setUsageGranted(!!parsed.usage_stats_granted);
          flash(`Loaded ${(parsed.apps || []).length} apps (usage access: ${parsed.usage_stats_granted ? 'active' : 'limited'}).`, 'ok');
          break;
        case 'sip_status':
        case 'sip_register':
        case 'sip_configure':
        case 'sip_dial':
        case 'sip_hangup':
          setSipStatus(parsed);
          flash(parsed.message || `SIP ${cmdType}: ${parsed.status || (parsed.registered ? 'Registered' : 'Updated')}`, parsed.ok === false ? 'err' : 'ok');
          break;
        case 'call_audio_control':
          if (typeof parsed.speakerphone === 'boolean') setCallSpeakerOn(parsed.speakerphone);
          if (typeof parsed.mic_muted === 'boolean') setCallMicMuted(parsed.mic_muted);
          if (typeof parsed.volume_pct === 'number') setCallVolumePct(parsed.volume_pct);
          flash(`Call Audio updated: Speaker=${parsed.speakerphone ? 'ON' : 'OFF'}, Mic=${parsed.mic_muted ? 'MUTED' : 'LIVE'}, Vol=${parsed.volume_pct ?? callVolumePct}%`, 'ok');
          break;
        case 'dpm_catalog':
          setDpmCatalog(parsed);
          flash(`Loaded ${parsed.total_controls || (parsed.controls || []).length} live Device Owner DPM controls (Android ${parsed.android_release || ''} API ${parsed.sdk_int || ''}).`, 'ok');
          break;
        case 'root_catalog':
          setRootCatalog(parsed);
          flash(`Loaded ${parsed.total_controls || (parsed.controls || []).length} root hardening & power controls.`, 'ok');
          break;
        case 'check_update':
          setLatestRelease({ version: parsed.latest_version, tag_name: parsed.tag_name, client_apk_url: parsed.apk_url, release_notes: parsed.release_notes });
          flash(
            parsed.update_available
              ? `Update available on GitHub: v${parsed.latest_version} (device is on v${parsed.current_version}).`
              : `Device is up to date (v${parsed.current_version}).`,
            'ok'
          );
          break;
      }
    } catch {
      if (stdout) flash(stdout.slice(0, 160), 'ok');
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
      try {
        const ex = JSON.parse(dRes.device.latest_telemetry?.extra_json || '{}');
        if (ex.locks && typeof ex.locks === 'object') setLocks((prev) => ({ ...prev, ...ex.locks }));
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
          d ? { ...d, latest_telemetry: env.payload, online: true, last_seen_at: env.payload.recorded_at || new Date().toISOString() } : d
        );
        try {
          const ex = JSON.parse(env.payload?.extra_json || '{}');
          if (ex.locks && typeof ex.locks === 'object') setLocks((prev) => ({ ...prev, ...ex.locks }));
        } catch {}
      } else if (env.type === 'device.location') {
        setLocations((prev) => [env.payload, ...prev].slice(0, 120));
        setDevice((d) =>
          d ? { ...d, latest_location: env.payload, online: true, last_seen_at: env.payload.recorded_at || new Date().toISOString() } : d
        );
      } else if (env.type === 'device.status') {
        setDevice((d) => (d ? { ...d, online: !!env.payload?.online } : d));
      } else if (env.type === 'command.result') {
        const cid = env.payload?.command_id;
        const trackedType = cid ? pendingCmdMapRef.current.get(cid) : undefined;
        if (trackedType) {
          pendingCmdMapRef.current.delete(cid);
          consumeStructuredResult(trackedType, env.payload?.stdout || '', env.payload?.stderr || '');
        } else if (env.payload?.stderr && env.payload?.exit_code !== 0) {
          flash(`Command failed: ${String(env.payload.stderr).slice(0, 160)}`, 'err');
        } else if (env.payload?.stdout) {
          flash(`Command ${env.payload.status}: ${String(env.payload.stdout).slice(0, 140)}`, 'ok');
        }
        apiFetch<{ commands: DeviceCommand[] }>(`/api/v1/devices/${deviceId}/commands`)
          .then((r) => setCommands(r.commands || []))
          .catch(() => {});
      } else if (env.type === 'security.event' && env.payload?.title) {
        if (env.payload.event_type === 'screen_stream_error' || env.payload.event_type === 'root_not_granted') {
          flash(env.payload.title, 'err');
        }
      } else if (env.type === 'media.frame' && env.payload?.image_base64) {
        const dataUrl = `data:image/jpeg;base64,${env.payload.image_base64}`;
        latestFrameUrlRef.current = dataUrl;
        const img = new Image();
        img.onload = () => {
          const canvas = streamCanvasRef.current;
          if (!canvas) return;
          if (canvas.width !== img.naturalWidth || canvas.height !== img.naturalHeight) {
            canvas.width = img.naturalWidth;
            canvas.height = img.naturalHeight;
          }
          const ctx = canvas.getContext('2d');
          if (ctx) ctx.drawImage(img, 0, 0);
        };
        img.src = dataUrl;
        setHasLiveFrame((prev) => (prev ? prev : true));
        setFrameCount((n) => n + 1);
      } else if (env.type === 'media.audio' && env.payload?.audio_base64) {
        playPcm16Base64(env.payload.audio_base64, env.payload.sample_rate || 16000);
      } else if (env.type === 'session.created' || env.type === 'session.accepted' || env.type === 'session.denied' || env.type === 'session.ended') {
        apiFetch<{ sessions: RemoteSession[] }>(`/api/v1/devices/${deviceId}/sessions`)
          .then((r) => {
            const list = r.sessions || [];
            setSessions(list);
            const cur = list.find((x) => x.status === 'active' || x.status === 'pending_consent');
            setActiveSession(cur || null);
            if (!cur) {
              setHasLiveFrame(false);
              latestFrameUrlRef.current = null;
              setStreamAudioOn(false);
              setAudioLevel(0);
              setCaptureKeyboard(false);
            }
          })
          .catch(() => {});
        if (env.type === 'session.accepted') {
          if (env.payload && typeof env.payload.with_audio === 'boolean') {
            setStreamAudioOn(env.payload.with_audio);
          }
          flash('Remote session ACTIVE and streaming live.', 'ok');
        } else if (env.type === 'session.denied' || env.type === 'session.ended') {
          flash(env.type === 'session.denied' ? 'Session denied on device.' : 'Remote session terminated.', 'info');
        }
      }
    });
    return () => {
      unsub();
      try { audioCtxRef.current?.close(); } catch {}
      audioCtxRef.current = null;
    };
  }, [deviceId]);

  // RustDesk-style live keyboard capture listener when enabled on Remote tab (PC & Android)
  useEffect(() => {
    if (!captureKeyboard || !activeSession) return;
    const onKeyDown = (e: KeyboardEvent) => {
      // Ignore bare modifier presses; send actual keys with modifier flags
      if (e.key === 'Control' || e.key === 'Alt' || e.key === 'Shift' || e.key === 'Meta') return;
      e.preventDefault();
      sendRemoteInput({
        action: 'key',
        key: e.key,
        ctrl: e.ctrlKey,
        alt: e.altKey,
        shift: e.shiftKey,
        meta: e.metaKey,
      });
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [captureKeyboard, activeSession]);

  const dispatchCommand = async (
    label: string,
    type: string,
    payload: Record<string, any> = {},
    requiresRoot = false,
    structuredTrack = false,
    confirmAuth?: { confirm_phrase: string; confirm_password: string; otp_code?: string }
  ) => {
    setBusyAction(label);
    try {
      const res = await apiFetch<{ command: DeviceCommand; delivered: boolean }>(`/api/v1/devices/${deviceId}/commands`, {
        method: 'POST',
        body: JSON.stringify({
          type,
          payload,
          requires_root: requiresRoot,
          ...(confirmAuth || {}),
        }),
      });
      if (structuredTrack && res.command?.id) {
        pendingCmdMapRef.current.set(res.command.id, type);
      }
      setCommands((prev) => [res.command, ...prev]);
      flash(
        res.delivered ? `${label}: dispatched live...` : `${label}: queued (device offline).`,
        'info'
      );
    } catch (e: any) {
      flash(`${label} failed: ${e.message}`, 'err');
      if (confirmAuth) throw e;
    } finally {
      setBusyAction(null);
    }
  };

  const sendShellCommand = async (cmdText?: string) => {
    const command = (cmdText ?? shellInput).trim();
    if (!command) return;
    setShellInput('');
    await dispatchCommand('Shell', 'shell', { command }, useRoot);
  };

  const requestSession = async (
    sessionType: RemoteSession['session_type'],
    extraCfg: Record<string, any> = {},
    joinIfActive = false
  ) => {
    const wantAudio = sessionType === 'audio' || ((sessionType === 'screen' || sessionType === 'camera' || sessionType === 'pc') && withAudio);
    if (wantAudio) {
      ensureAudioContext();
      setAudioChunks(0);
    }
    setBusyAction(`session-${sessionType}`);
    setFrameCount(0);
    setHasLiveFrame(false);
    latestFrameUrlRef.current = null;
    try {
      const res = await apiFetch<{ session: RemoteSession; delivered: boolean; joined?: boolean }>(`/api/v1/devices/${deviceId}/sessions`, {
        method: 'POST',
        body: JSON.stringify({
          session_type: sessionType,
          join_if_active: joinIfActive,
          config: { resolution, fps, lens: cameraLens, sample_rate: 16000, with_audio: wantAudio, ...extraCfg },
        }),
      });
      setActiveSession(res.session);
      setStreamAudioOn(wantAudio);
      flash(
        res.joined
          ? `Attached to live ${sessionType.toUpperCase()} stream.`
          : res.delivered
            ? `Started ${sessionType.toUpperCase()} stream${wantAudio && sessionType !== 'audio' ? ' + LIVE AUDIO' : ''}...`
            : 'Session queued (device offline).',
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

  const endSessionById = async (sid: string) => {
    setCaptureKeyboard(false);
    setBusyAction(`end-${sid}`);
    try {
      await apiFetch(`/api/v1/sessions/${sid}/end`, {
        method: 'POST',
        body: JSON.stringify({ device_id: deviceId }),
      });
      if (activeSession?.id === sid) {
        setActiveSession(null);
        setHasLiveFrame(false);
        latestFrameUrlRef.current = null;
        setStreamAudioOn(false);
        setAudioLevel(0);
      }
      flash('Remote session terminated.', 'info');
      const sRes = await apiFetch<{ sessions: RemoteSession[] }>(`/api/v1/devices/${deviceId}/sessions`);
      setSessions(sRes.sessions || []);
    } catch (e: any) {
      flash(e.message, 'err');
    } finally {
      setBusyAction(null);
    }
  };

  const endAllSessions = async () => {
    setCaptureKeyboard(false);
    setBusyAction('end-all-sessions');
    try {
      const res = await apiFetch<{ closed_count: number }>(`/api/v1/devices/${deviceId}/sessions/end-all`, {
        method: 'POST',
        body: JSON.stringify({}),
      });
      setActiveSession(null);
      setHasLiveFrame(false);
      latestFrameUrlRef.current = null;
      setStreamAudioOn(false);
      setAudioLevel(0);
      flash(`Terminated all active streams (${res.closed_count} closed).`, 'ok');
      const sRes = await apiFetch<{ sessions: RemoteSession[] }>(`/api/v1/devices/${deviceId}/sessions`);
      setSessions(sRes.sessions || []);
    } catch (e: any) {
      flash(e.message, 'err');
    } finally {
      setBusyAction(null);
    }
  };

  const toggleLiveAudio = () => {
    if (!activeSession) return;
    const next = !streamAudioOn;
    if (next) ensureAudioContext();
    setStreamAudioOn(next);
    socket.send({
      type: 'session.control',
      device_id: deviceId,
      session_id: activeSession.id,
      payload: { action: 'toggle_audio', enabled: next },
    });
    flash(next ? 'Live voice/audio stream ENABLED.' : 'Live voice/audio stream MUTED on device.', 'info');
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

  const clearLongPressTimer = () => {
    if (longPressTimerRef.current !== null) {
      window.clearTimeout(longPressTimerRef.current);
      longPressTimerRef.current = null;
    }
  };

  const handleStreamPointerDown = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (!activeSession || (activeSession.session_type !== 'screen' && activeSession.session_type !== 'pc')) return;
    e.currentTarget.setPointerCapture?.(e.pointerId);
    const rect = e.currentTarget.getBoundingClientRect();
    const nx = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
    const ny = Math.max(0, Math.min(1, (e.clientY - rect.top) / rect.height));
    dragStartRef.current = { nx, ny, time: Date.now() };
    longPressFiredRef.current = false;
    clearLongPressTimer();

    if (activeSession.session_type === 'pc') {
      if (e.button !== 2) {
        sendRemoteInput({ action: 'mousedown', button: 'left', norm_x: Number(nx.toFixed(4)), norm_y: Number(ny.toFixed(4)) });
      }
    } else {
      // Android real-time long-press detection (>550ms hold without drag)
      longPressTimerRef.current = window.setTimeout(() => {
        longPressFiredRef.current = true;
        sendRemoteInput({ action: 'longpress', norm_x: Number(nx.toFixed(4)), norm_y: Number(ny.toFixed(4)), duration_ms: 650 });
      }, 550);
    }
  };

  const handleStreamPointerMove = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (!activeSession || (activeSession.session_type !== 'screen' && activeSession.session_type !== 'pc')) return;
    const rect = e.currentTarget.getBoundingClientRect();
    const nx = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
    const ny = Math.max(0, Math.min(1, (e.clientY - rect.top) / rect.height));
    if (dragStartRef.current) {
      const dist = Math.hypot(nx - dragStartRef.current.nx, ny - dragStartRef.current.ny);
      if (dist > 0.025) clearLongPressTimer();
    }
    if (activeSession.session_type === 'pc') {
      const now = Date.now();
      if (now - lastMoveSentRef.current >= 45) {
        lastMoveSentRef.current = now;
        sendRemoteInput({ action: 'move', norm_x: Number(nx.toFixed(4)), norm_y: Number(ny.toFixed(4)) });
      }
    }
  };

  const handleStreamPointerUp = (e: React.PointerEvent<HTMLCanvasElement>) => {
    clearLongPressTimer();
    const start = dragStartRef.current;
    dragStartRef.current = null;
    if (!start || !activeSession || (activeSession.session_type !== 'screen' && activeSession.session_type !== 'pc')) return;
    if (e.button === 2) return; // handled by contextmenu right-click
    const rect = e.currentTarget.getBoundingClientRect();
    const nx2 = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
    const ny2 = Math.max(0, Math.min(1, (e.clientY - rect.top) / rect.height));
    const dist = Math.hypot(nx2 - start.nx, ny2 - start.ny);

    if (activeSession.session_type === 'pc') {
      sendRemoteInput({ action: 'mouseup', button: 'left', norm_x: Number(nx2.toFixed(4)), norm_y: Number(ny2.toFixed(4)) });
      return;
    }
    if (longPressFiredRef.current) {
      longPressFiredRef.current = false;
      return;
    }
    if (dist > 0.03) {
      sendRemoteInput({
        action: 'swipe',
        x1: Number(start.nx.toFixed(4)),
        y1: Number(start.ny.toFixed(4)),
        x2: Number(nx2.toFixed(4)),
        y2: Number(ny2.toFixed(4)),
        duration_ms: Math.min(750, Math.max(100, Date.now() - start.time)),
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
    try { return JSON.parse(device?.latest_telemetry?.extra_json || '{}'); } catch { return {}; }
  }, [device?.latest_telemetry?.extra_json]);

  if (!device) {
    return <div className="p-8 text-sm text-slate-400">Loading device intelligence...</div>;
  }

  const latest = device.latest_telemetry;
  const chartData = [...telemetry].reverse().map((t) => {
    let ex: any = {};
    try { ex = JSON.parse(t.extra_json || '{}'); } catch {}
    return {
      time: new Date(t.recorded_at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' }),
      battery: t.battery_pct,
      cpu: Math.round(t.cpu_pct),
      dl: Number(ex.net_rx_kbps || 0),
      ul: Number(ex.net_tx_kbps || 0),
    };
  });

  const ramPct = latest && latest.ram_total_mb > 0 ? Math.round((latest.ram_used_mb / latest.ram_total_mb) * 100) : 0;
  const storagePct = latest && latest.storage_total_mb > 0 ? Math.round((latest.storage_used_mb / latest.storage_total_mb) * 100) : 0;
  const isRootedDevice =
    device.root_status === 'rooted' ||
    device.root_status === 'su_available' ||
    device.root_status === 'su_available_not_granted';
  const canUseRoot = (currentUser.role === 'admin' || currentUser.role === 'super_admin') && isRootedDevice;
  const activeSessions = sessions.filter((s) => s.status === 'active' || s.status === 'pending_consent');

  const noticeClass =
    noticeTone === 'ok'
      ? 'bg-emerald-500/10 border-emerald-500/40 text-emerald-300'
      : noticeTone === 'err'
        ? 'bg-red-500/10 border-red-500/40 text-red-300'
        : 'bg-sky-500/10 border-sky-500/30 text-sky-300';

  const filteredContacts = contacts.filter((c) => {
    const q = contactFilter.trim().toLowerCase();
    return !q || (c.name || '').toLowerCase().includes(q) || (c.number || '').toLowerCase().includes(q);
  });

  const filteredApps = appUsage.filter((a) => {
    const q = appSearch.trim().toLowerCase();
    return !q || (a.label || '').toLowerCase().includes(q) || (a.package || '').toLowerCase().includes(q);
  });

  return (
    <div className="space-y-5">
      {/* Header */}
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
                <span className="px-2 py-0.5 text-xs rounded-full bg-amber-500/15 text-amber-400 font-medium">Rooted</span>
              )}
              {device.device_owner && (
                <span className="px-2 py-0.5 text-xs rounded-full bg-sky-500/15 text-sky-400 font-medium">Device Owner</span>
              )}
              {extraInfo.unattended_owner_access && (
                <span className="px-2 py-0.5 text-xs rounded-full bg-cyan-500/15 text-cyan-300 font-medium">Unattended</span>
              )}
              {device.revoked && (
                <span className="px-2 py-0.5 text-xs rounded-full bg-red-500/20 text-red-400 font-bold">REVOKED</span>
              )}
              {device.lost_mode && (
                <span className="px-2 py-0.5 text-xs rounded-full bg-red-500/20 text-red-400 font-semibold animate-pulse">LOST MODE</span>
              )}
              {activeSessions.length > 0 && (
                <button
                  type="button"
                  onClick={() => setTab('remote')}
                  className="px-2.5 py-0.5 text-xs rounded-full bg-rose-500/20 border border-rose-500/50 text-rose-300 font-semibold flex items-center gap-1.5 hover:bg-rose-500/30"
                >
                  <span className="w-2 h-2 rounded-full bg-rose-400 animate-ping" />
                  LIVE STREAM ({activeSessions.length}: {activeSessions.map((s) => s.session_type.toUpperCase()).join(', ')})
                </button>
              )}
            </div>
            <p className="text-xs text-slate-500 dark:text-slate-400">
              {device.manufacturer} {device.model} • {device.os_version} ({device.arch}) • App v{device.app_version || '1.0.0'} • IP {device.last_ip || 'N/A'}
            </p>
            <p className="text-[11px] text-slate-400 mt-0.5">
              Last seen: <strong className="text-slate-200">{formatLastSeen(device.last_seen_at, nowMs).relative}</strong>{' '}
              <span className="text-slate-500">({formatLastSeen(device.last_seen_at, nowMs).exact})</span>
            </p>
          </div>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <button disabled={busyAction !== null} onClick={() => dispatchCommand('Sync Telemetry', 'sync_telemetry')} className="flex items-center gap-1.5 px-3 py-2 text-xs rounded-lg bg-sky-600 hover:bg-sky-500 disabled:opacity-50 text-white font-medium">
            <Radio className="w-3.5 h-3.5" /> Sync Now
          </button>
          <button disabled={busyAction !== null} onClick={() => dispatchCommand('Enable GPS & Locate', 'force_locate', {}, device.root_status === 'rooted')} className="flex items-center gap-1.5 px-3 py-2 text-xs rounded-lg bg-emerald-600 hover:bg-emerald-500 disabled:opacity-50 text-white font-medium">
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

      {/* Navigation Tabs */}
      <div className="flex flex-wrap gap-1.5 border-b border-slate-200 dark:border-slate-800 pb-2">
        {[
          { id: 'overview', label: 'Sci-Fi HUD & Traffic' },
          { id: 'location', label: 'Map & Proximity' },
          { id: 'remote', label: 'Screen / Cam / Audio / PC' },
          { id: 'comms', label: 'Telephony, SMS & Calls' },
          { id: 'data', label: 'Storage, Apps & Accounts' },
          { id: 'shell', label: 'ADB & Root Shell' },
          { id: 'protection', label: 'DPM, Root, Locks & Updates' },
        ].map((item) => (
          <button
            key={item.id}
            onClick={() => setTab(item.id as any)}
            className={`px-3 py-2 text-xs font-medium rounded-lg transition ${
              tab === item.id ? 'bg-sky-600 text-white shadow-sm shadow-sky-500/30' : 'text-slate-500 hover:bg-slate-100 dark:hover:bg-slate-800'
            }`}
          >
            {item.label}
          </button>
        ))}
      </div>

      {/* TAB 1: SCI-FI TELEMETRY HUD & REAL-TIME DATA USAGE */}
      {tab === 'overview' && (
        <div className="space-y-5">
          {/* Sci-Fi Circular Gauges */}
          <div className="grid grid-cols-2 md:grid-cols-4 gap-4">
            <SciFiSvgGauge
              label="Battery"
              pct={latest?.battery_pct ?? 0}
              subtitle={`${latest?.charging ? 'CHG' : 'BAT'} • ${latest ? `${latest.battery_temp.toFixed(1)}°C` : '—'}`}
              color={(latest?.battery_pct ?? 100) <= 20 ? '#ef4444' : '#10b981'}
            />
            <SciFiSvgGauge
              label="CPU Load"
              pct={latest?.cpu_pct ?? 0}
              subtitle={`${device.arch || 'CPU'} • Live`}
              color="#38bdf8"
            />
            <SciFiSvgGauge
              label="Memory"
              pct={ramPct}
              subtitle={latest ? `${latest.ram_used_mb}/${latest.ram_total_mb} MB` : '—'}
              color="#818cf8"
            />
            <SciFiSvgGauge
              label="Storage"
              pct={storagePct}
              subtitle={latest ? `${(latest.storage_used_mb / 1024).toFixed(1)}/${(latest.storage_total_mb / 1024).toFixed(1)} GB` : '—'}
              color="#f59e0b"
            />
          </div>

          {/* Live Network Traffic & Radio Strip */}
          <div className="grid grid-cols-1 md:grid-cols-4 gap-3 text-xs">
            <div className="p-3.5 rounded-xl bg-slate-950 border border-slate-800">
              <div className="text-slate-400 flex items-center justify-between"><span>Download Speed</span><Activity className="w-3.5 h-3.5 text-emerald-400" /></div>
              <div className="text-xl font-bold font-mono text-emerald-400 mt-1">↓ {Number(extraInfo.net_rx_kbps || 0).toFixed(1)} KB/s</div>
              <div className="text-[11px] text-slate-500 mt-0.5">Total RX: {Number(extraInfo.net_rx_total_mb || 0).toFixed(1)} MB</div>
            </div>
            <div className="p-3.5 rounded-xl bg-slate-950 border border-slate-800">
              <div className="text-slate-400 flex items-center justify-between"><span>Upload Speed</span><Activity className="w-3.5 h-3.5 text-amber-400" /></div>
              <div className="text-xl font-bold font-mono text-amber-400 mt-1">↑ {Number(extraInfo.net_tx_kbps || 0).toFixed(1)} KB/s</div>
              <div className="text-[11px] text-slate-500 mt-0.5">Total TX: {Number(extraInfo.net_tx_total_mb || 0).toFixed(1)} MB</div>
            </div>
            <div className="p-3.5 rounded-xl bg-slate-950 border border-slate-800">
              <div className="text-slate-400 flex items-center justify-between"><span>Network & Carrier</span><Signal className="w-3.5 h-3.5 text-cyan-400" /></div>
              <div className="text-sm font-bold text-white truncate mt-1">{latest?.wifi_ssid || latest?.network_type || 'Unknown'}</div>
              <div className="text-[11px] text-slate-500 mt-0.5">{extraInfo.carrier || 'Wi-Fi Only'} • {latest?.signal_dbm ? `${latest.signal_dbm} dBm` : 'Signal N/A'}</div>
            </div>
            <div className="p-3.5 rounded-xl bg-slate-950 border border-slate-800">
              <div className="text-slate-400 flex items-center justify-between"><span>Security & GPS</span><ShieldCheck className="w-3.5 h-3.5 text-sky-400" /></div>
              <div className="text-sm font-bold text-white mt-1">GPS {extraInfo.gps_enabled ? 'ON' : 'OFF'} • ADB {extraInfo.adb_enabled ? 'ON' : 'OFF'}</div>
              <div className="text-[11px] text-slate-500 mt-0.5">Sync: {extraInfo.telemetry_interval_sec ?? telemetrySec}s • Loc: {extraInfo.location_interval_sec ?? locationSec}s</div>
            </div>
          </div>

          {/* Real Data-Driven Live Throughput & CPU/Battery Charts */}
          <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
            <div className="p-5 rounded-xl bg-slate-950 border border-slate-800">
              <h3 className="text-sm font-semibold text-sky-300 mb-3 flex items-center gap-2"><Activity className="w-4 h-4" /> Real-Time Data Throughput (Download vs Upload KB/s)</h3>
              {chartData.length > 0 ? (
                <div className="h-56">
                  <ResponsiveContainer width="100%" height="100%">
                    <AreaChart data={chartData}>
                      <CartesianGrid strokeDasharray="3 3" stroke="#1e293b" />
                      <XAxis dataKey="time" stroke="#64748b" fontSize={10} />
                      <YAxis stroke="#64748b" fontSize={10} />
                      <Tooltip contentStyle={{ backgroundColor: '#020617', border: '1px solid #334155', borderRadius: 8, fontSize: 12 }} />
                      <Legend wrapperStyle={{ fontSize: 11 }} />
                      <Area type="monotone" dataKey="dl" name="Download (KB/s)" stroke="#10b981" fill="#10b981" fillOpacity={0.2} isAnimationActive={false} />
                      <Area type="monotone" dataKey="ul" name="Upload (KB/s)" stroke="#f59e0b" fill="#f59e0b" fillOpacity={0.18} isAnimationActive={false} />
                    </AreaChart>
                  </ResponsiveContainer>
                </div>
              ) : (
                <p className="text-xs text-slate-500">Waiting for real-time traffic samples...</p>
              )}
            </div>

            <div className="p-5 rounded-xl bg-slate-950 border border-slate-800">
              <h3 className="text-sm font-semibold text-emerald-300 mb-3">Real-Time Battery % & CPU % Pulse</h3>
              {chartData.length > 0 ? (
                <div className="h-56">
                  <ResponsiveContainer width="100%" height="100%">
                    <AreaChart data={chartData}>
                      <CartesianGrid strokeDasharray="3 3" stroke="#1e293b" />
                      <XAxis dataKey="time" stroke="#64748b" fontSize={10} />
                      <YAxis domain={[0, 100]} stroke="#64748b" fontSize={10} />
                      <Tooltip contentStyle={{ backgroundColor: '#020617', border: '1px solid #334155', borderRadius: 8, fontSize: 12 }} />
                      <Legend wrapperStyle={{ fontSize: 11 }} />
                      <Area type="monotone" dataKey="battery" name="Battery %" stroke="#10b981" fill="#10b981" fillOpacity={0.18} isAnimationActive={false} />
                      <Area type="monotone" dataKey="cpu" name="CPU %" stroke="#38bdf8" fill="#38bdf8" fillOpacity={0.18} isAnimationActive={false} />
                    </AreaChart>
                  </ResponsiveContainer>
                </div>
              ) : (
                <p className="text-xs text-slate-500">Waiting for telemetry samples...</p>
              )}
            </div>
          </div>
        </div>
      )}

      {/* TAB 2: LIVE MAP & PROXIMITY */}
      {tab === 'location' && (
        <div className="space-y-4">
          <div className="flex flex-wrap items-center justify-between gap-2 p-3 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 text-xs">
            <span className="text-slate-400">Switch between Google Hybrid / Satellite / Roads / OSM without losing zoom, and enable <strong>My Proximity</strong> for real-time distance & bearing.</span>
            <button disabled={busyAction !== null} onClick={() => dispatchCommand('Turn ON GPS & Locate', 'force_locate', {}, device.root_status === 'rooted')} className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white font-medium">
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
              {locations.length === 0 && <div className="py-4 text-slate-500">No location reports yet.</div>}
            </div>
          </div>
        </div>
      )}

      {/* TAB 3: LIVE SCREEN / CAMERA / AUDIO / RUSTDESK-STYLE REMOTE DESKTOP */}
      {tab === 'remote' && (
        <div className="space-y-4">
          {/* Active Streams Registry Banner — Prevents hidden/ghost unattended streams */}
          {activeSessions.length > 0 && (
            <div className="p-3.5 rounded-xl bg-rose-950/40 border border-rose-500/40 flex flex-wrap items-center justify-between gap-3 text-xs">
              <div className="space-y-1">
                <div className="font-semibold text-rose-300 flex items-center gap-2">
                  <span className="w-2.5 h-2.5 rounded-full bg-rose-500 animate-ping" />
                  Active Media Stream Monitor ({activeSessions.length} running on this device)
                </div>
                <div className="flex flex-wrap gap-2">
                  {activeSessions.map((s) => (
                    <div key={s.id} className="inline-flex items-center gap-2 px-2.5 py-1 rounded-lg bg-slate-950/90 border border-rose-500/30 text-slate-200">
                      <span className="font-mono uppercase text-rose-300 font-bold">{s.session_type}</span>
                      <span className="text-slate-400">({s.status})</span>
                      <span className="text-slate-500">by {s.initiated_by}</span>
                      {activeSession?.id !== s.id && (
                        <button
                          type="button"
                          onClick={() => requestSession(s.session_type, {}, true)}
                          className="px-1.5 py-0.5 rounded bg-sky-600/30 text-sky-300 hover:bg-sky-600/50"
                        >
                          Attach
                        </button>
                      )}
                      <button
                        type="button"
                        onClick={() => endSessionById(s.id)}
                        className="px-1.5 py-0.5 rounded bg-red-600/30 text-red-300 hover:bg-red-600/50"
                      >
                        End
                      </button>
                    </div>
                  ))}
                </div>
              </div>
              <button
                type="button"
                disabled={busyAction !== null}
                onClick={endAllSessions}
                className="flex items-center gap-1.5 px-3.5 py-2 rounded-lg bg-red-600 hover:bg-red-500 text-white font-semibold shrink-0"
              >
                <StopCircle className="w-4 h-4" /> Terminate All Streams
              </button>
            </div>
          )}

          <div className="grid grid-cols-1 lg:grid-cols-3 gap-5">
            <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
              <div className="flex items-center justify-between gap-2">
                <h3 className="text-sm font-semibold">Live Multimedia & Remote Control</h3>
                <span className={`px-2 py-0.5 rounded-full text-[10px] font-semibold ${isRootedDevice || device.platform !== 'android' ? 'bg-amber-500/15 text-amber-300' : 'bg-sky-500/15 text-sky-300'}`}>
                  {device.platform !== 'android'
                    ? 'Desktop Agent'
                    : isRootedDevice
                      ? 'Root Unattended Ready'
                      : 'Standard (Unrooted)'}
                </span>
              </div>
              <p className="text-xs text-slate-400">
                {device.platform === 'android'
                  ? isRootedDevice
                    ? 'Persistent root capture (zero su toast spam), full live gestures (tap, long-press, swipe, scroll), keyboard + F1-F12, and optional live audio.'
                    : 'All-Phones mode: Camera & Audio stream immediately; Live Screen uses Android MediaProjection consent + Accessibility Service for touch.'
                  : 'RustDesk-grade Remote Desktop: real-time cursor, drag-and-drop, right/double click, wheel scroll, full keyboard & F1-F12 combos.'}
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

              {/* Optional synchronized live voice/audio toggle for Screen & Camera streams */}
              <label className="flex items-center justify-between p-2.5 rounded-lg bg-slate-100 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-xs cursor-pointer">
                <span className="flex items-center gap-2 font-medium">
                  <Mic className={`w-3.5 h-3.5 ${withAudio ? 'text-emerald-400' : 'text-slate-500'}`} />
                  Include Live Voice / Audio (Multimedia)
                </span>
                <input
                  type="checkbox"
                  checked={withAudio}
                  onChange={(e) => setWithAudio(e.target.checked)}
                  className="accent-emerald-500"
                />
              </label>

              <div className="grid grid-cols-2 gap-2">
                <button disabled={busyAction !== null} onClick={() => requestSession(device.platform === 'android' ? 'screen' : 'pc')} className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-medium">
                  <Monitor className="w-4 h-4" /> {device.platform === 'android' ? 'Live Screen' : 'Remote Desktop'}
                </button>
                <button disabled={busyAction !== null} onClick={() => requestSession('camera')} className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-indigo-600 hover:bg-indigo-500 text-white text-xs font-medium">
                  <Camera className="w-4 h-4" /> Live Camera
                </button>
                <button disabled={busyAction !== null} onClick={() => requestSession('audio')} className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white text-xs font-medium">
                  <Mic className="w-4 h-4" /> Audio Only
                </button>
                {activeSessions.length > 0 ? (
                  <button disabled={busyAction !== null} onClick={endAllSessions} className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-red-600 hover:bg-red-500 text-white text-xs font-medium">
                    <StopCircle className="w-3.5 h-3.5" /> End All ({activeSessions.length})
                  </button>
                ) : (
                  <button type="button" onClick={flipCameraLive} className="flex items-center justify-center gap-1.5 py-2.5 px-3 rounded-lg bg-slate-200 dark:bg-slate-800 text-xs font-medium">
                    <RotateCw className="w-3.5 h-3.5" /> Lens: {cameraLens}
                  </button>
                )}
              </div>

              {/* Live mid-stream multimedia controls */}
              {activeSession && (activeSession.session_type === 'screen' || activeSession.session_type === 'camera') && (
                <div className="flex flex-wrap gap-2">
                  <button
                    type="button"
                    onClick={toggleLiveAudio}
                    className={`flex-1 flex items-center justify-center gap-1.5 py-2 px-2.5 rounded-lg border text-xs font-medium ${
                      streamAudioOn
                        ? 'bg-emerald-600/20 border-emerald-500/50 text-emerald-300'
                        : 'bg-slate-800 border-slate-700 text-slate-300'
                    }`}
                  >
                    {streamAudioOn ? <Mic className="w-3.5 h-3.5" /> : <MicOff className="w-3.5 h-3.5" />}
                    {streamAudioOn ? 'Voice Capture: ON' : 'Voice Capture: OFF'}
                  </button>
                  {activeSession.session_type === 'camera' && (
                    <button type="button" onClick={flipCameraLive} className="flex-1 flex items-center justify-center gap-1.5 py-2 px-2.5 rounded-lg bg-indigo-500/20 border border-indigo-500/40 text-indigo-300 text-xs font-medium">
                      <RotateCw className="w-3.5 h-3.5" /> Flip ({cameraLens === 'back' ? 'Front' : 'Rear'})
                    </button>
                  )}
                </div>
              )}

              {(activeSession?.session_type === 'screen' || activeSession?.session_type === 'pc') && (
                <button
                  type="button"
                  onClick={() => setCaptureKeyboard((k) => !k)}
                  className={`w-full flex items-center justify-center gap-1.5 py-2 rounded-lg border text-xs font-medium ${captureKeyboard ? 'bg-amber-600 border-amber-400 text-white' : 'bg-slate-800 border-slate-700 text-slate-300'}`}
                >
                  <Keyboard className="w-3.5 h-3.5" /> {captureKeyboard ? 'Live Keyboard Capture ON (Keys -> Device)' : 'Enable Full Keyboard Capture (F1-F12 & Combos)'}
                </button>
              )}

              {(activeSession?.session_type === 'audio' || (activeSession && streamAudioOn) || audioChunks > 0) && (
                <div className="p-3 rounded-xl bg-emerald-950/40 border border-emerald-500/30 space-y-2 text-xs">
                  <div className="flex items-center justify-between">
                    <span className="font-medium text-emerald-300 flex items-center gap-1.5"><Mic className="w-3.5 h-3.5 animate-pulse" /> Live Audio ({audioChunks} pkts)</span>
                    <button onClick={() => setAudioMuted((m) => !m)} className="p-1.5 rounded bg-slate-800 text-slate-200" title="Mute local speaker">
                      {audioMuted ? <VolumeX className="w-3.5 h-3.5 text-red-400" /> : <Volume2 className="w-3.5 h-3.5 text-emerald-400" />}
                    </button>
                  </div>
                  <div className="w-full h-2 bg-slate-900 rounded-full overflow-hidden">
                    <div className="h-full bg-emerald-400 transition-all duration-100" style={{ width: `${audioLevel}%` }} />
                  </div>
                </div>
              )}

              <div className="pt-3 border-t border-slate-200 dark:border-slate-800">
                <div className="text-xs font-medium mb-2">Session History ({sessions.length})</div>
                <div className="space-y-1.5 max-h-36 overflow-y-auto text-xs">
                  {sessions.slice(0, 10).map((s) => (
                    <div key={s.id} className="flex items-center justify-between text-slate-400">
                      <span className="uppercase font-mono">{s.session_type}</span>
                      <span className={s.status === 'active' ? 'text-emerald-400 font-semibold' : s.status === 'pending_consent' ? 'text-amber-400' : 'text-slate-500'}>
                        {s.status}
                      </span>
                    </div>
                  ))}
                </div>
              </div>
            </div>

            {/* Flicker-Free Double-Buffered Canvas Stream & Interactive Control Deck */}
            <div className="lg:col-span-2 p-4 rounded-xl bg-slate-950 border border-slate-800 flex flex-col items-center justify-between min-h-[460px] gap-3">
              <div className="w-full flex flex-wrap items-center justify-between gap-2 text-[11px] text-slate-400">
                <span className="flex items-center gap-2">
                  {activeSession ? (
                    <>
                      <span className="w-2 h-2 rounded-full bg-emerald-400 animate-pulse" />
                      Session: <strong className="text-slate-200">{activeSession.session_type.toUpperCase()}</strong> ({activeSession.status})
                      {streamAudioOn && <span className="px-1.5 py-0.5 rounded bg-emerald-500/20 text-emerald-300 font-mono">+AUDIO</span>}
                      • Frames: {frameCount}
                    </>
                  ) : 'Standby — Ready'}
                </span>
                {hasLiveFrame && (
                  <button
                    type="button"
                    onClick={() => {
                      const url = latestFrameUrlRef.current;
                      if (!url) return;
                      const a = document.createElement('a');
                      a.href = url;
                      a.download = `aegis-${device.name}-${Date.now()}.jpg`;
                      a.click();
                    }}
                    className="flex items-center gap-1 px-2 py-1 rounded bg-slate-800 hover:bg-slate-700 text-sky-300"
                  >
                    <Download className="w-3 h-3" /> Save Snapshot
                  </button>
                )}
              </div>

              <div className="relative w-full flex-1 flex items-center justify-center min-h-[320px]">
                <canvas
                  ref={streamCanvasRef}
                  onPointerDown={handleStreamPointerDown}
                  onPointerMove={handleStreamPointerMove}
                  onPointerUp={handleStreamPointerUp}
                  onDoubleClick={(e) => {
                    if (activeSession?.session_type !== 'pc') return;
                    const rect = e.currentTarget.getBoundingClientRect();
                    sendRemoteInput({
                      action: 'dblclick',
                      norm_x: Number(((e.clientX - rect.left) / rect.width).toFixed(4)),
                      norm_y: Number(((e.clientY - rect.top) / rect.height).toFixed(4)),
                    });
                  }}
                  onContextMenu={(e) => {
                    if (!activeSession || (activeSession.session_type !== 'pc' && activeSession.session_type !== 'screen')) return;
                    e.preventDefault();
                    const rect = e.currentTarget.getBoundingClientRect();
                    const nx = Number(((e.clientX - rect.left) / rect.width).toFixed(4));
                    const ny = Number(((e.clientY - rect.top) / rect.height).toFixed(4));
                    if (activeSession.session_type === 'pc') {
                      sendRemoteInput({ action: 'click', button: 'right', norm_x: nx, norm_y: ny });
                    } else {
                      sendRemoteInput({ action: 'longpress', norm_x: nx, norm_y: ny, duration_ms: 650 });
                    }
                  }}
                  onWheel={(e) => {
                    if (!activeSession || (activeSession.session_type !== 'pc' && activeSession.session_type !== 'screen')) return;
                    sendRemoteInput({ action: 'scroll', delta_y: e.deltaY > 0 ? -3 : 3 });
                  }}
                  className={`${hasLiveFrame ? 'block' : 'hidden'} max-h-[500px] max-w-full rounded-lg border border-slate-700 cursor-crosshair select-none touch-none`}
                />
                {!hasLiveFrame && (
                  <div className="text-center text-slate-500 space-y-2 py-12">
                    {activeSession?.session_type === 'audio' ? <Mic className="w-12 h-12 mx-auto text-emerald-400 animate-pulse" /> : <Monitor className="w-10 h-10 mx-auto opacity-40" />}
                    <div className="text-sm font-medium text-slate-300">
                      {activeSession ? `${activeSession.session_type.toUpperCase()} Session: ${activeSession.status}` : 'No Active Media Session'}
                    </div>
                    <p className="text-xs max-w-sm mx-auto">
                      Click <strong>{device.platform === 'android' ? 'Live Screen' : 'Remote Desktop'}</strong>, <strong>Live Camera</strong>, or <strong>Audio Only</strong>. Toggle <em>Include Live Voice</em> for synchronized multimedia streaming.
                    </p>
                  </div>
                )}
              </div>

              {(activeSession?.session_type === 'screen' || activeSession?.session_type === 'pc') && (
                <div className="w-full space-y-2 pt-2 border-t border-slate-800">
                  {device.platform === 'android' ? (
                    <div className="flex flex-wrap items-center justify-center gap-1.5 text-xs">
                      <button onClick={() => sendRemoteInput({ action: 'keyevent', keycode: 4 })} className="flex items-center gap-1 px-2.5 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200"><ChevronLeft className="w-3.5 h-3.5" /> Back</button>
                      <button onClick={() => sendRemoteInput({ action: 'keyevent', keycode: 3 })} className="flex items-center gap-1 px-2.5 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200"><Home className="w-3.5 h-3.5" /> Home</button>
                      <button onClick={() => sendRemoteInput({ action: 'keyevent', keycode: 187 })} className="flex items-center gap-1 px-2.5 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200"><Square className="w-3 h-3" /> Recents</button>
                      <button onClick={() => sendRemoteInput({ action: 'keyevent', keycode: 224 })} className="flex items-center gap-1 px-2.5 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-amber-300"><Power className="w-3.5 h-3.5" /> Wake</button>
                      <button onClick={() => sendRemoteInput({ action: 'keyevent', keycode: 25 })} className="px-2 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200">Vol-</button>
                      <button onClick={() => sendRemoteInput({ action: 'keyevent', keycode: 24 })} className="px-2 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200">Vol+</button>
                      <button onClick={() => sendRemoteInput({ action: 'key', key: 'Enter' })} className="px-2 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 font-mono text-slate-200">Enter</button>
                      <button onClick={() => sendRemoteInput({ action: 'key', key: 'Backspace' })} className="px-2 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 font-mono text-slate-200">Bksp</button>
                      <button onClick={() => sendRemoteInput({ action: 'key', key: 'c', ctrl: true })} className="px-2 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 font-mono text-sky-300">Ctrl+C</button>
                      <button onClick={() => sendRemoteInput({ action: 'key', key: 'v', ctrl: true })} className="px-2 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 font-mono text-sky-300">Ctrl+V</button>
                      <button onClick={() => setShowFnKeys((v) => !v)} className="px-2 py-1.5 rounded-lg bg-slate-900 border border-slate-700 font-mono text-amber-300">F1-F12</button>
                    </div>
                  ) : (
                    <div className="flex flex-wrap items-center justify-center gap-1.5 text-xs">
                      {[
                        { label: 'Enter', payload: { action: 'key', key: 'Enter' } },
                        { label: 'Bksp', payload: { action: 'key', key: 'Backspace' } },
                        { label: 'Tab', payload: { action: 'key', key: 'Tab' } },
                        { label: 'Esc', payload: { action: 'key', key: 'Escape' } },
                        { label: 'Del', payload: { action: 'key', key: 'Delete' } },
                        { label: 'Super/Win', payload: { action: 'key', key: 'Meta' } },
                        { label: 'Ctrl+C', payload: { action: 'key', key: 'c', ctrl: true } },
                        { label: 'Ctrl+V', payload: { action: 'key', key: 'v', ctrl: true } },
                        { label: 'Ctrl+A', payload: { action: 'key', key: 'a', ctrl: true } },
                        { label: 'Ctrl+Z', payload: { action: 'key', key: 'z', ctrl: true } },
                        { label: 'Alt+Tab', payload: { action: 'key', key: 'Tab', alt: true } },
                        { label: 'Alt+F4', payload: { action: 'key', key: 'F4', alt: true } },
                      ].map((btn) => (
                        <button key={btn.label} onClick={() => sendRemoteInput(btn.payload)} className="px-2 py-1 rounded bg-slate-800 hover:bg-slate-700 font-mono text-slate-200">{btn.label}</button>
                      ))}
                      <button onClick={() => setShowFnKeys((v) => !v)} className="px-2 py-1 rounded bg-slate-900 border border-slate-700 font-mono text-amber-300">F1-F12</button>
                    </div>
                  )}

                  {showFnKeys && (
                    <div className="flex flex-wrap items-center justify-center gap-1 text-[11px] pt-1">
                      {['F1', 'F2', 'F3', 'F4', 'F5', 'F6', 'F7', 'F8', 'F9', 'F10', 'F11', 'F12', 'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight', 'Home', 'End', 'PageUp', 'PageDown'].map((fk) => (
                        <button
                          key={fk}
                          onClick={() => sendRemoteInput({ action: 'key', key: fk })}
                          className="px-2 py-1 rounded bg-slate-900 hover:bg-sky-700 border border-slate-700 font-mono text-slate-200"
                        >
                          {fk.replace('Arrow', '')}
                        </button>
                      ))}
                    </div>
                  )}

                  <form
                    onSubmit={(e) => {
                      e.preventDefault();
                      if (!remoteText.trim()) return;
                      sendRemoteInput({ action: 'text', text: remoteText });
                      setRemoteText('');
                    }}
                    className="flex gap-2"
                  >
                    <input value={remoteText} onChange={(e) => setRemoteText(e.target.value)} placeholder="Type text to inject remotely..." className="flex-1 bg-slate-900 border border-slate-700 rounded-lg px-3 py-1.5 text-xs text-slate-100" />
                    <button type="submit" className="px-3 py-1.5 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-medium">Send Text</button>
                  </form>
                </div>
              )}
            </div>
          </div>
        </div>
      )}

      {/* TAB 4: FULL TELEPHONY, SMS, CALLS & CONTACTS */}
      {tab === 'comms' && (
        <div className="space-y-5">
          {/* Full Telephony Card */}
          <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-3 text-xs">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <h3 className="text-sm font-semibold flex items-center gap-2"><Signal className="w-4 h-4 text-cyan-400" /> Live SIM, Carrier & Radio Intelligence</h3>
              <button disabled={busyAction !== null} onClick={() => dispatchCommand('Full Telephony', 'telephony_info', {}, false, true)} className="px-3 py-1.5 rounded-lg bg-cyan-600 hover:bg-cyan-500 text-white font-medium">
                Load Full Telephony
              </button>
            </div>
            {telephonyFull ? (
              <div className="grid grid-cols-2 md:grid-cols-4 gap-2">
                <div className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950"><span className="text-slate-400">Carrier:</span> <div className="font-semibold">{telephonyFull.carrier}</div></div>
                <div className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950"><span className="text-slate-400">Radio / Signal:</span> <div className="font-semibold">{telephonyFull.radio_generation || 'N/A'} • {telephonyFull.cell_signal_dbm ?? 'N/A'} dBm</div></div>
                <div className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950"><span className="text-slate-400">SIM / Call State:</span> <div className="font-semibold">{telephonyFull.sim_state} • {telephonyFull.call_state}</div></div>
                <div className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950"><span className="text-slate-400">Phone / Data:</span> <div className="font-semibold">{telephonyFull.phone_number || 'Hidden by SIM'} • {telephonyFull.data_enabled ? 'Data ON' : 'OFF'}</div></div>
              </div>
            ) : (
              <div className="text-slate-400">Click <strong>Load Full Telephony</strong> to inspect all SIM slots, radio generation, signal dBm, and live call state.</div>
            )}
          </div>

          <div className="grid grid-cols-1 lg:grid-cols-2 gap-5">
            {/* SMS Inbox / Sent + Compose */}
            <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-3 text-xs">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <h3 className="text-sm font-semibold flex items-center gap-2"><MessageSquare className="w-4 h-4 text-sky-400" /> Live SMS Manager</h3>
                <div className="flex gap-1.5">
                  <select value={smsBox} onChange={(e) => setSmsBox(e.target.value as any)} className="px-2 py-1 rounded bg-slate-100 dark:bg-slate-950 border border-slate-700">
                    <option value="all">All</option>
                    <option value="inbox">Inbox</option>
                    <option value="sent">Sent</option>
                  </select>
                  <button disabled={busyAction !== null} onClick={() => dispatchCommand('Load SMS', 'sms_list', { box: smsBox, limit: 60 }, false, true)} className="px-3 py-1.5 rounded-lg bg-sky-600 hover:bg-sky-500 text-white font-medium">
                    Fetch Messages
                  </button>
                </div>
              </div>
              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  if (!smsTo.trim() || !smsBody.trim()) return;
                  dispatchCommand('Send SMS', 'sms_send', { number: smsTo.trim(), message: smsBody.trim() });
                  setSmsBody('');
                }}
                className="space-y-2 p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-800"
              >
                <div className="font-medium text-sky-300">Send Custom SMS From Device</div>
                <input value={smsTo} onChange={(e) => setSmsTo(e.target.value)} placeholder="Recipient phone number (+234...)" className="w-full px-2.5 py-1.5 rounded bg-slate-900 border border-slate-700" />
                <div className="flex gap-2">
                  <input value={smsBody} onChange={(e) => setSmsBody(e.target.value)} placeholder="Type SMS message..." className="flex-1 px-2.5 py-1.5 rounded bg-slate-900 border border-slate-700" />
                  <button type="submit" disabled={busyAction !== null} className="px-3 py-1.5 rounded bg-emerald-600 hover:bg-emerald-500 text-white font-medium">Send SMS</button>
                </div>
              </form>
              <div className="max-h-72 overflow-y-auto space-y-2">
                {smsList.map((m, i) => (
                  <div key={m.id || i} className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-800">
                    <div className="flex justify-between items-center">
                      <span className="font-semibold text-sky-300">{m.address} <span className="uppercase text-[10px] text-slate-500">({m.type})</span></span>
                      <div className="flex items-center gap-2">
                        <span className="text-[10px] text-slate-500">{m.date_ms ? new Date(m.date_ms).toLocaleString() : ''}</span>
                        <button onClick={() => setSmsTo(m.address || '')} className="text-[10px] text-emerald-400 hover:underline">Reply</button>
                      </div>
                    </div>
                    <div className="text-slate-300 mt-1 whitespace-pre-wrap">{m.body}</div>
                  </div>
                ))}
                {smsList.length === 0 && <div className="text-slate-500 py-4 text-center">Click <strong>Fetch Messages</strong> to load recent SMS threads.</div>}
              </div>
            </div>

            {/* Dialer, Call Audio Controls, DTMF, Call Logs & Contacts */}
            <div className="space-y-4">
              <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-3 text-xs">
                <div className="flex items-center justify-between">
                  <h3 className="text-sm font-semibold flex items-center gap-2"><Phone className="w-4 h-4 text-emerald-400" /> Live Call Controls (Uplink / Downlink)</h3>
                  <button disabled={busyAction !== null} onClick={() => dispatchCommand('Load Call Logs', 'call_logs', { limit: 60 }, false, true)} className="px-3 py-1.5 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white font-medium">
                    Fetch Calls
                  </button>
                </div>
                <form
                  onSubmit={(e) => {
                    e.preventDefault();
                    if (!dialNumber.trim()) return;
                    dispatchCommand('Place Call', 'call_place', { number: dialNumber.trim(), speakerphone: dialSpeaker });
                  }}
                  className="space-y-2"
                >
                  <div className="flex gap-2">
                    <input value={dialNumber} onChange={(e) => setDialNumber(e.target.value)} placeholder="Number to dial remotely..." className="flex-1 px-2.5 py-1.5 rounded bg-slate-950 border border-slate-700" />
                    <button type="submit" disabled={busyAction !== null} className="px-3 py-1.5 rounded bg-emerald-600 hover:bg-emerald-500 text-white font-medium flex items-center gap-1"><Phone className="w-3.5 h-3.5" /> Dial</button>
                  </div>
                  <div className="flex flex-wrap items-center gap-2">
                    <label className="inline-flex items-center gap-1.5 text-[11px] text-slate-400 cursor-pointer">
                      <input type="checkbox" checked={dialSpeaker} onChange={(e) => setDialSpeaker(e.target.checked)} className="accent-emerald-500" />
                      Auto-Speakerphone
                    </label>
                    <button
                      type="button"
                      disabled={busyAction !== null}
                      onClick={() => dispatchCommand('Answer Call', 'call_answer')}
                      className="flex items-center gap-1 px-2.5 py-1 rounded bg-emerald-600/20 border border-emerald-500/40 text-emerald-300 hover:bg-emerald-600/30 font-medium"
                    >
                      <PhoneIncoming className="w-3.5 h-3.5" /> Answer
                    </button>
                    <button
                      type="button"
                      disabled={busyAction !== null}
                      onClick={() => dispatchCommand('Terminate Call', 'call_end')}
                      className="flex items-center gap-1 px-2.5 py-1 rounded bg-red-600/20 border border-red-500/40 text-red-300 hover:bg-red-600/30 font-medium"
                    >
                      <PhoneOff className="w-3.5 h-3.5" /> End / Hangup
                    </button>
                    <button
                      type="button"
                      disabled={busyAction !== null}
                      onClick={() => {
                        const next = !callSpeakerOn;
                        setCallSpeakerOn(next);
                        dispatchCommand('Speakerphone', 'call_audio_control', { speakerphone: next }, false, true);
                      }}
                      className={`flex items-center gap-1 px-2.5 py-1 rounded border font-medium ${callSpeakerOn ? 'bg-sky-600/25 border-sky-500/50 text-sky-300' : 'bg-slate-800 border-slate-700 text-slate-300'}`}
                    >
                      <Volume2 className="w-3.5 h-3.5" /> Speaker: {callSpeakerOn ? 'ON' : 'OFF'}
                    </button>
                    <button
                      type="button"
                      disabled={busyAction !== null}
                      onClick={() => {
                        const next = !callMicMuted;
                        setCallMicMuted(next);
                        dispatchCommand('Uplink Mic Mute', 'call_audio_control', { mic_muted: next }, false, true);
                      }}
                      className={`flex items-center gap-1 px-2.5 py-1 rounded border font-medium ${callMicMuted ? 'bg-amber-600/25 border-amber-500/50 text-amber-300' : 'bg-slate-800 border-slate-700 text-slate-300'}`}
                    >
                      {callMicMuted ? <MicOff className="w-3.5 h-3.5" /> : <Mic className="w-3.5 h-3.5" />} Uplink Mic: {callMicMuted ? 'MUTED' : 'LIVE'}
                    </button>
                  </div>
                </form>

                {/* Downlink Volume & DTMF Keypad */}
                <div className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-800 space-y-2">
                  <div className="flex items-center gap-3">
                    <span className="text-[11px] text-slate-400 shrink-0">Downlink Call Vol ({callVolumePct}%)</span>
                    <input
                      type="range"
                      min={0}
                      max={100}
                      value={callVolumePct}
                      onChange={(e) => setCallVolumePct(Number(e.target.value))}
                      onMouseUp={() => dispatchCommand('Set Call Volume', 'call_audio_control', { volume_pct: callVolumePct }, false, true)}
                      onTouchEnd={() => dispatchCommand('Set Call Volume', 'call_audio_control', { volume_pct: callVolumePct }, false, true)}
                      className="flex-1 accent-sky-500"
                    />
                  </div>
                  <div className="flex flex-wrap items-center gap-1">
                    <span className="text-[10px] text-slate-500 mr-1">DTMF:</span>
                    {['1', '2', '3', '4', '5', '6', '7', '8', '9', '*', '0', '#'].map((d) => (
                      <button
                        key={d}
                        type="button"
                        onClick={() => dispatchCommand(`DTMF ${d}`, 'call_dtmf', { digits: d })}
                        className="w-7 h-7 rounded bg-slate-800 hover:bg-sky-600 text-slate-200 font-mono font-bold"
                      >
                        {d}
                      </button>
                    ))}
                  </div>
                </div>

                <div className="max-h-40 overflow-y-auto divide-y divide-slate-800">
                  {callLogs.map((c, i) => (
                    <div key={c.id || i} className="py-1.5 flex items-center justify-between">
                      <div>
                        <span className="font-semibold">{c.name || c.number}</span> <span className="text-slate-500 font-mono">{c.name ? c.number : ''}</span>
                        <span className={`ml-2 text-[10px] uppercase px-1.5 py-0.5 rounded ${c.type === 'missed' ? 'bg-red-500/20 text-red-400' : c.type === 'incoming' ? 'bg-emerald-500/20 text-emerald-400' : 'bg-sky-500/20 text-sky-400'}`}>{c.type}</span>
                      </div>
                      <span className="text-slate-400 font-mono">{c.duration_sec}s • {c.date_ms ? new Date(c.date_ms).toLocaleTimeString() : ''}</span>
                    </div>
                  ))}
                  {callLogs.length === 0 && <div className="text-slate-500 py-3 text-center">Click <strong>Fetch Calls</strong> to load call history.</div>}
                </div>
              </div>

              <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-2.5 text-xs">
                <div className="flex items-center justify-between gap-2">
                  <h3 className="text-sm font-semibold flex items-center gap-2"><Users className="w-4 h-4 text-indigo-400" /> Contacts ({filteredContacts.length})</h3>
                  <button disabled={busyAction !== null} onClick={() => dispatchCommand('Load Contacts', 'contacts_list', { limit: 200 }, false, true)} className="px-3 py-1.5 rounded-lg bg-indigo-600 hover:bg-indigo-500 text-white font-medium">
                    Load Contacts
                  </button>
                </div>
                <input value={contactFilter} onChange={(e) => setContactFilter(e.target.value)} placeholder="Search contacts by name or number..." className="w-full px-2.5 py-1.5 rounded bg-slate-950 border border-slate-700" />
                <div className="max-h-44 overflow-y-auto divide-y divide-slate-800">
                  {filteredContacts.map((c, i) => (
                    <div key={i} className="py-1.5 flex items-center justify-between">
                      <div><span className="font-semibold">{c.name}</span> <span className="text-slate-400 font-mono ml-1">{c.number}</span></div>
                      <div className="flex gap-1.5">
                        <button onClick={() => setSmsTo(c.number)} className="px-2 py-0.5 rounded bg-sky-600/20 text-sky-300">SMS</button>
                        <button onClick={() => setDialNumber(c.number)} className="px-2 py-0.5 rounded bg-emerald-600/20 text-emerald-300">Call</button>
                      </div>
                    </div>
                  ))}
                  {filteredContacts.length === 0 && <div className="text-slate-500 py-3 text-center">Click <strong>Load Contacts</strong> to inspect contacts directory.</div>}
                </div>
              </div>
            </div>
          </div>

          {/* VoIP / SIP Full Control Card */}
          <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-3 text-xs">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div>
                <h3 className="text-sm font-semibold flex items-center gap-2"><Globe className="w-4 h-4 text-indigo-400" /> VoIP / SIP Full Control (RFC 3261 Engine)</h3>
                <p className="text-[11px] text-slate-400">Configure SIP trunk/PBX credentials (encrypted in Android Keystore), register with Digest MD5 auth, and place/terminate VoIP calls remotely.</p>
              </div>
              <div className="flex items-center gap-2">
                {sipStatus && (
                  <span className={`px-2 py-0.5 rounded-full text-[10px] font-mono ${sipStatus.registered ? 'bg-emerald-500/20 text-emerald-300' : 'bg-slate-800 text-slate-300'}`}>
                    {sipStatus.registered ? `REGISTERED (${sipStatus.server || 'SIP'})` : sipStatus.status || 'STANDBY'}
                  </span>
                )}
                <button type="button" disabled={busyAction !== null} onClick={() => dispatchCommand('SIP Status', 'sip_status', {}, false, true)} className="px-2.5 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200">
                  Check Status
                </button>
              </div>
            </div>
            <div className="grid grid-cols-2 md:grid-cols-5 gap-2">
              <input value={sipServer} onChange={(e) => setSipServer(e.target.value)} placeholder="SIP Server / PBX host" className="px-2.5 py-1.5 rounded bg-slate-950 border border-slate-700" />
              <input type="number" value={sipPort} onChange={(e) => setSipPort(Number(e.target.value) || 5060)} placeholder="Port (5060)" className="px-2.5 py-1.5 rounded bg-slate-950 border border-slate-700" />
              <input value={sipUsername} onChange={(e) => setSipUsername(e.target.value)} placeholder="SIP Username / Ext" className="px-2.5 py-1.5 rounded bg-slate-950 border border-slate-700" />
              <PasswordInput value={sipPassword} onChange={(e) => setSipPassword(e.target.value)} placeholder="SIP Password" className="w-full px-2.5 py-1.5 rounded bg-slate-950 border border-slate-700" />
              <input value={sipDisplayName} onChange={(e) => setSipDisplayName(e.target.value)} placeholder="Display Name" className="px-2.5 py-1.5 rounded bg-slate-950 border border-slate-700" />
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <button
                type="button"
                disabled={busyAction !== null || !sipServer.trim() || !sipUsername.trim()}
                onClick={() =>
                  dispatchCommand(
                    'Save SIP Profile',
                    'sip_configure',
                    { server: sipServer.trim(), port: sipPort, username: sipUsername.trim(), password: sipPassword, display_name: sipDisplayName.trim() },
                    false,
                    true
                  )
                }
                className="px-3 py-1.5 rounded-lg bg-indigo-600 hover:bg-indigo-500 disabled:opacity-50 text-white font-medium"
              >
                Save SIP Profile
              </button>
              <button
                type="button"
                disabled={busyAction !== null}
                onClick={() => dispatchCommand('Register SIP', 'sip_register', {}, false, true)}
                className="px-3 py-1.5 rounded-lg bg-sky-600 hover:bg-sky-500 text-white font-medium"
              >
                Register SIP
              </button>
              <div className="flex-1 min-w-[220px] flex gap-2">
                <input value={sipTarget} onChange={(e) => setSipTarget(e.target.value)} placeholder="SIP URI or extension to dial (e.g. 1002 or sip:bob@pbx.local)" className="flex-1 px-2.5 py-1.5 rounded bg-slate-950 border border-slate-700" />
                <button
                  type="button"
                  disabled={busyAction !== null || !sipTarget.trim()}
                  onClick={() => dispatchCommand('VoIP Dial', 'sip_dial', { target: sipTarget.trim() }, false, true)}
                  className="px-3 py-1.5 rounded-lg bg-emerald-600 hover:bg-emerald-500 disabled:opacity-50 text-white font-medium flex items-center gap-1"
                >
                  <Phone className="w-3.5 h-3.5" /> Dial VoIP
                </button>
                <button
                  type="button"
                  disabled={busyAction !== null}
                  onClick={() => dispatchCommand('VoIP Hangup', 'sip_hangup', {}, false, true)}
                  className="px-3 py-1.5 rounded-lg bg-red-600 hover:bg-red-500 text-white font-medium flex items-center gap-1"
                >
                  <PhoneOff className="w-3.5 h-3.5" /> Hangup
                </button>
              </div>
            </div>
          </div>
        </div>
      )}

      {/* TAB 5: STORAGE FILE MANAGER, ACCOUNTS & APP USAGE */}
      {tab === 'data' && (
        <div className="space-y-5">
          {/* Interactive Storage Browser */}
          <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-3 text-xs">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <h3 className="text-sm font-semibold flex items-center gap-2"><FolderOpen className="w-4 h-4 text-amber-400" /> Remote Storage & File Manager</h3>
              <div className="flex flex-wrap gap-1.5">
                <button onClick={() => dispatchCommand('Browse Storage', 'storage_list', { path: storageParent }, false, true)} className="flex items-center gap-1 px-2.5 py-1.5 rounded bg-slate-800 text-slate-200"><ArrowUpCircle className="w-3.5 h-3.5" /> Up</button>
                <button onClick={() => dispatchCommand('Browse Storage', 'storage_list', { path: '/storage/emulated/0' }, false, true)} className="px-2.5 py-1.5 rounded bg-slate-800 text-slate-200">/sdcard</button>
                <button onClick={() => dispatchCommand('Browse Downloads', 'storage_list', { path: '/storage/emulated/0/Download' }, false, true)} className="px-2.5 py-1.5 rounded bg-slate-800 text-slate-200">Download</button>
                <button onClick={() => dispatchCommand('Browse DCIM', 'storage_list', { path: '/storage/emulated/0/DCIM' }, false, true)} className="px-2.5 py-1.5 rounded bg-slate-800 text-slate-200">DCIM</button>
                <button onClick={() => dispatchCommand('Browse Storage', 'storage_list', { path: storagePath }, false, true)} className="px-3 py-1.5 rounded bg-amber-600 hover:bg-amber-500 text-white font-medium">Load Directory</button>
              </div>
            </div>
            <div className="font-mono text-[11px] px-2.5 py-1.5 rounded bg-slate-950 border border-slate-800 text-amber-300">{storagePath}</div>
            <div className="max-h-64 overflow-y-auto divide-y divide-slate-800">
              {storageEntries.map((entry) => (
                <div key={entry.path} className="py-2 flex items-center justify-between gap-2">
                  <button
                    type="button"
                    onClick={() => entry.is_dir && dispatchCommand('Open Folder', 'storage_list', { path: entry.path }, false, true)}
                    className={`flex items-center gap-2 text-left truncate ${entry.is_dir ? 'text-sky-300 hover:underline font-semibold' : 'text-slate-200'}`}
                  >
                    {entry.is_dir ? <FolderOpen className="w-4 h-4 text-amber-400 shrink-0" /> : <FileText className="w-4 h-4 text-slate-400 shrink-0" />}
                    <span className="truncate">{entry.name}</span>
                  </button>
                  <div className="flex items-center gap-2 shrink-0">
                    {!entry.is_dir && <span className="text-slate-500 font-mono">{(entry.size_bytes / 1024).toFixed(1)} KB</span>}
                    {!entry.is_dir && (
                      <button onClick={() => dispatchCommand('Download File', 'storage_download', { path: entry.path }, false, true)} className="px-2 py-0.5 rounded bg-sky-600/20 text-sky-300">Download</button>
                    )}
                    <button
                      onClick={() => {
                        if (confirm(`Delete ${entry.path} from device?`)) {
                          dispatchCommand('Delete File', 'storage_delete', { path: entry.path });
                        }
                      }}
                      className="px-2 py-0.5 rounded bg-red-600/20 text-red-400"
                    >
                      Delete
                    </button>
                  </div>
                </div>
              ))}
              {storageEntries.length === 0 && <div className="text-slate-500 py-4 text-center">Click <strong>Load Directory</strong> to browse phone storage.</div>}
            </div>
          </div>

          <div className="grid grid-cols-1 lg:grid-cols-2 gap-5">
            {/* Logged-in Accounts */}
            <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-3 text-xs">
              <div className="flex items-center justify-between">
                <h3 className="text-sm font-semibold flex items-center gap-2"><Users className="w-4 h-4 text-emerald-400" /> Logged-In Device Accounts ({accounts.length})</h3>
                <button disabled={busyAction !== null} onClick={() => dispatchCommand('Load Accounts', 'accounts_list', {}, false, true)} className="px-3 py-1.5 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white font-medium">Fetch Accounts</button>
              </div>
              <div className="max-h-56 overflow-y-auto divide-y divide-slate-800">
                {accounts.map((a, i) => (
                  <div key={i} className="py-2 flex items-center justify-between">
                    <span className="font-semibold text-slate-200">{a.name}</span>
                    <span className="px-2 py-0.5 rounded bg-slate-800 font-mono text-[10px] text-sky-300">{a.type}</span>
                  </div>
                ))}
                {accounts.length === 0 && <div className="text-slate-500 py-4 text-center">Click <strong>Fetch Accounts</strong> to inspect signed-in accounts.</div>}
              </div>
            </div>

            {/* App Usage Analytics & Inventory */}
            <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-3 text-xs">
              <div className="flex items-center justify-between gap-2">
                <h3 className="text-sm font-semibold flex items-center gap-2"><Clock className="w-4 h-4 text-indigo-400" /> App Usage & Inventory ({filteredApps.length})</h3>
                <div className="flex gap-1.5">
                  <button disabled={busyAction !== null} onClick={() => dispatchCommand('App Usage 24h', 'app_usage', { hours: 24 }, false, true)} className="px-2.5 py-1.5 rounded bg-indigo-600 text-white font-medium">24h Usage</button>
                  <button disabled={busyAction !== null} onClick={() => dispatchCommand('App Usage 7d', 'app_usage', { hours: 168 }, false, true)} className="px-2.5 py-1.5 rounded bg-slate-800 text-slate-200">7d</button>
                </div>
              </div>
              {usageGranted === false && (
                <div className="text-[11px] text-amber-300">Note: Grant Usage Access in Client CONTROL tab for foreground screen-time minutes.</div>
              )}
              <input value={appSearch} onChange={(e) => setAppSearch(e.target.value)} placeholder="Filter apps by name or package..." className="w-full px-2.5 py-1.5 rounded bg-slate-950 border border-slate-700" />
              <div className="max-h-56 overflow-y-auto divide-y divide-slate-800">
                {filteredApps.map((a) => (
                  <div key={a.package} className="py-1.5 flex items-center justify-between gap-2">
                    <div className="min-w-0">
                      <div className="font-semibold truncate">{a.label} <span className="text-[10px] text-slate-500">v{a.version}</span></div>
                      <div className="font-mono text-[10px] text-slate-500 truncate">{a.package}</div>
                    </div>
                    <div className="shrink-0 font-mono text-[11px] text-sky-300">
                      {a.foreground_sec > 0 ? `${Math.round(a.foreground_sec / 60)}m` : a.is_system ? 'sys' : 'user'}
                    </div>
                  </div>
                ))}
                {filteredApps.length === 0 && <div className="text-slate-500 py-4 text-center">Click <strong>24h Usage</strong> to load app usage stats.</div>}
              </div>
            </div>
          </div>
        </div>
      )}

      {/* TAB 6: ADB & ROOT SHELL */}
      {tab === 'shell' && (
        <div className="space-y-4">
          <div className="p-4 rounded-xl bg-slate-950 border border-slate-800 text-slate-100">
            <div className="flex flex-wrap items-center justify-between gap-2 mb-3">
              <div className="flex items-center gap-2 text-xs font-medium text-sky-400">
                <Terminal className="w-4 h-4" /> Authenticated ADB & Root Shell (supports <code>adb shell ...</code>, <code>pm</code>, <code>dpm</code>, <code>dumpsys</code>, <code>settings</code>)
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
                <button key={preset} onClick={() => sendShellCommand(preset)} className="px-2 py-1 text-[11px] font-mono rounded bg-slate-800 hover:bg-slate-700 text-sky-200">{preset}</button>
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
                    {c.stdout && <pre className="text-emerald-300 whitespace-pre-wrap mt-1 max-h-48 overflow-y-auto">{c.stdout.slice(0, 4000)}</pre>}
                    {c.stderr && <pre className="text-red-400 whitespace-pre-wrap mt-1">{c.stderr}</pre>}
                  </div>
                );
              })}
              {commands.length === 0 && <div className="text-slate-500">No commands executed yet.</div>}
            </div>
            <form onSubmit={(e) => { e.preventDefault(); sendShellCommand(); }} className="flex flex-wrap gap-2">
              <input value={shellInput} onChange={(e) => setShellInput(e.target.value)} placeholder="e.g. adb shell dumpsys battery  OR  pm list packages" className="flex-1 min-w-[240px] bg-slate-900 border border-slate-700 rounded-lg px-3 py-2 font-mono text-xs" />
              {canUseRoot && (
                <label className="flex items-center gap-1.5 px-3 py-2 rounded-lg bg-amber-500/10 border border-amber-500/30 text-amber-300 text-xs cursor-pointer">
                  <input type="checkbox" checked={useRoot} onChange={(e) => setUseRoot(e.target.checked)} /> Root (su)
                </label>
              )}
              <button disabled={busyAction !== null} type="submit" className="flex items-center gap-1.5 px-4 py-2 rounded-lg bg-sky-600 hover:bg-sky-500 text-xs font-medium"><Send className="w-3.5 h-3.5" /> Execute</button>
            </form>
          </div>
        </div>
      )}

      {/* TAB 7: CAPABILITY-SEPARATED CONTROLS (ALL PHONES vs DEVICE OWNER vs ROOT-ONLY) */}
      {tab === 'protection' && (
        <div className="space-y-5">
          {/* DYNAMIC ENTERPRISE DPM + ROOT HARDENING + GITHUB SELF-UPDATE ENGINE */}
          {device.platform === 'android' && (
            <DynamicMdmPanel
              device={device}
              isRootedDevice={isRootedDevice}
              dpmCatalog={dpmCatalog}
              rootCatalog={rootCatalog}
              latestRelease={latestRelease}
              busyAction={busyAction}
              onRefreshDpm={() => dispatchCommand('Fetch Live DPM Catalog', 'dpm_catalog', {}, false, true)}
              onRefreshRoot={() => dispatchCommand('Fetch Root Power Catalog', 'root_catalog', {}, true, true)}
              onCheckUpdate={async () => {
                try {
                  const rel = await apiFetch<any>('/api/v1/updates/latest?force=true');
                  setLatestRelease(rel);
                  flash(`Latest GitHub Release: v${rel.version} (Device is on v${device.app_version || '1.0.0'})`, 'ok');
                } catch {
                  dispatchCommand('Check Device Update', 'check_update', {}, false, true);
                }
              }}
              onSelfUpdate={(apkUrl) => {
                if (!confirm(`Trigger silent self-update on ${device.name}?`)) return;
                dispatchCommand('Silent Self-Update', 'self_update', apkUrl ? { apk_url: apkUrl } : {}, false, false);
              }}
              onExecuteCommand={dispatchCommand}
            />
          )}

          {/* TIER 1: UNIVERSAL FEATURES (ALL DEVICES — ROOTED & UNROOTED) */}
          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-sky-500/30 space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div>
                <h3 className="text-sm font-semibold flex items-center gap-2 text-sky-300">
                  <ShieldCheck className="w-4 h-4" /> Universal Controls (All Phones & Desktops — No Root Needed)
                </h3>
                <p className="text-xs text-slate-400">Available on every enrolled Android device (rooted or unrooted) and desktop client.</p>
              </div>
              <span className="px-2.5 py-0.5 rounded-full text-[10px] font-semibold bg-sky-500/15 text-sky-300">ALL DEVICES</span>
            </div>
            <textarea rows={2} value={lostMessage} onChange={(e) => setLostMessage(e.target.value)} className="w-full bg-slate-100 dark:bg-slate-950 border border-slate-300 dark:border-slate-700 rounded-lg p-2.5 text-xs" />
            <div className="grid grid-cols-2 md:grid-cols-3 gap-2">
              <button disabled={busyAction !== null} onClick={async () => { await apiFetch(`/api/v1/devices/${deviceId}/lock`, { method: 'POST' }); flash('Remote lock dispatched.', 'ok'); }} className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-medium"><Lock className="w-3.5 h-3.5" /> Remote Lock</button>
              <button
                disabled={busyAction !== null}
                onClick={async () => {
                  await apiFetch(`/api/v1/devices/${deviceId}/lost-mode`, { method: 'POST', body: JSON.stringify({ enabled: !device.lost_mode, message: lostMessage, alarm: !device.lost_mode }) });
                  flash(!device.lost_mode ? 'Lost Mode ACTIVATED.' : 'Lost Mode disabled.', 'ok');
                  loadAll();
                }}
                className={`flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg text-white text-xs font-medium ${device.lost_mode ? 'bg-emerald-600' : 'bg-red-600'}`}
              >
                <AlertTriangle className="w-3.5 h-3.5" /> {device.lost_mode ? 'Disable Lost Mode' : 'Activate Lost Mode'}
              </button>
              <button disabled={busyAction !== null} onClick={() => dispatchCommand('Locate Device', 'force_locate', {}, false)} className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white text-xs font-medium"><MapPin className="w-3.5 h-3.5" /> Fetch Location</button>
              <button disabled={busyAction !== null} onClick={() => dispatchCommand('Ring Recovery Alarm', 'ring_alarm', { duration_sec: 30 })} className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-amber-600 hover:bg-amber-500 text-white text-xs font-medium"><BellRing className="w-3.5 h-3.5" /> Ring Alarm</button>
              <button disabled={busyAction !== null} onClick={() => dispatchCommand('Stop Alarm', 'stop_alarm')} className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-slate-700 hover:bg-slate-600 text-white text-xs font-medium"><BellOff className="w-3.5 h-3.5" /> Stop Alarm</button>
              <button disabled={busyAction !== null} onClick={() => dispatchCommand('Sync Telemetry', 'sync_telemetry')} className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 text-sky-300 text-xs font-medium"><Radio className="w-3.5 h-3.5" /> Force Sync Now</button>
            </div>
          </div>

          {/* TIER 2: ENTERPRISE DEVICE OWNER MDM (ALL PHONES — NO ROOT REQUIRED) */}
          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-emerald-500/30 space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div>
                <h3 className="text-sm font-semibold flex items-center gap-2 text-emerald-300">
                  <Shield className="w-4 h-4" /> Enterprise Device Owner MDM (All Phones — No Root Required)
                </h3>
                <p className="text-xs text-slate-400">
                  Hardware toggle locks, lockscreen banners, and silent runtime permission grants via Android Enterprise Device Owner.
                </p>
              </div>
              <div className="flex items-center gap-2">
                <span className={`px-2.5 py-0.5 rounded-full text-[10px] font-semibold ${device.device_owner ? 'bg-emerald-500/15 text-emerald-300' : 'bg-slate-700 text-slate-400'}`}>
                  {device.device_owner ? 'DEVICE OWNER ACTIVE' : 'NOT DEVICE OWNER'}
                </span>
                <button
                  disabled={busyAction !== null || !device.device_owner}
                  onClick={() => dispatchCommand('Apply Toggle Locks', 'apply_toggle_locks', locks)}
                  className="px-3.5 py-1.5 rounded-lg bg-emerald-600 hover:bg-emerald-500 disabled:opacity-40 text-white text-xs font-medium"
                >
                  Apply Toggle Locks
                </button>
              </div>
            </div>
            <div className="grid grid-cols-2 md:grid-cols-3 gap-2.5 text-xs">
              {[
                { key: 'lock_location', label: 'Lock Location ON (Block GPS Off)' },
                { key: 'lock_mobile_data', label: 'Lock Mobile Data Config' },
                { key: 'lock_wifi', label: 'Lock Wi-Fi Config' },
                { key: 'lock_airplane_mode', label: 'Block Airplane Mode' },
                { key: 'lock_factory_reset', label: 'Block Factory Reset' },
                { key: 'lock_safe_boot', label: 'Block Safe Boot' },
                { key: 'lock_uninstall', label: 'Block App Uninstall' },
                { key: 'lock_usb_transfer', label: 'Block USB File Transfer' },
                { key: 'lock_modify_accounts', label: 'Block Gmail / Google Account Changes' },
                { key: 'lock_add_user', label: 'Block Adding OS User Profiles' },
              ].map((item) => {
                const active = !!locks[item.key];
                return (
                  <button
                    key={item.key}
                    type="button"
                    disabled={!device.device_owner}
                    onClick={() => setLocks((prev) => ({ ...prev, [item.key]: !prev[item.key] }))}
                    className={`p-3 rounded-xl border text-left flex items-center justify-between gap-2 transition disabled:opacity-45 ${
                      active
                        ? 'bg-emerald-500/10 border-emerald-500/50 text-emerald-300'
                        : 'bg-slate-50 dark:bg-slate-950 border-slate-200 dark:border-slate-800 text-slate-400'
                    }`}
                  >
                    <span className="font-medium">{item.label}</span>
                    {active ? <Lock className="w-3.5 h-3.5 shrink-0 text-emerald-400" /> : <Unlock className="w-3.5 h-3.5 shrink-0 text-slate-500" />}
                  </button>
                );
              })}
            </div>
            <div className="flex flex-wrap gap-2 pt-1">
              <button disabled={busyAction !== null || !device.device_owner} onClick={() => dispatchCommand('Lock Screen Banner', 'set_lockscreen_msg', { message: lostMessage })} className="flex items-center gap-1.5 px-3 py-2 rounded-lg bg-indigo-600 hover:bg-indigo-500 disabled:opacity-40 text-white text-xs font-medium"><ShieldCheck className="w-3.5 h-3.5" /> Set Lockscreen Banner</button>
              <button disabled={busyAction !== null || !device.device_owner} onClick={() => dispatchCommand('Grant All Permissions', 'grant_all_permissions')} className="flex items-center gap-1.5 px-3 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 disabled:opacity-40 text-cyan-300 text-xs font-medium"><Wrench className="w-3.5 h-3.5" /> Auto-Grant All Permissions</button>
            </div>
          </div>

          {/* TIER 3: ROOT-ENHANCED CONTROLS (ROOTED PHONES ONLY) */}
          {device.platform === 'android' && (
            <div className={`p-5 rounded-xl bg-white dark:bg-slate-900 border space-y-4 ${isRootedDevice ? 'border-amber-500/40' : 'border-slate-800 opacity-75'}`}>
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <h3 className="text-sm font-semibold flex items-center gap-2 text-amber-300">
                    <Terminal className="w-4 h-4" /> Root-Enhanced Controls (Rooted Android Phones Only)
                  </h3>
                  <p className="text-xs text-slate-400">
                    {isRootedDevice
                      ? 'Persistent root shell active: hardware radio overrides, forced GPS enable, unattended screen capture, and remote reboot.'
                      : 'This Android device is UNROOTED. Root-only controls are safely disabled — use Universal and Device Owner controls above.'}
                  </p>
                </div>
                <span className={`px-2.5 py-0.5 rounded-full text-[10px] font-semibold ${isRootedDevice ? 'bg-amber-500/20 text-amber-300' : 'bg-slate-800 text-slate-500'}`}>
                  {isRootedDevice ? `ROOT ONLY (${device.root_status.toUpperCase()})` : 'ROOT REQUIRED — DISABLED'}
                </span>
              </div>
              <div className="grid grid-cols-2 md:grid-cols-4 gap-2">
                <button disabled={busyAction !== null || !isRootedDevice} onClick={() => dispatchCommand('Force GPS ON & Locate', 'force_locate', {}, true)} className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-amber-600/20 border border-amber-500/40 hover:bg-amber-600/30 disabled:opacity-35 text-amber-200 text-xs font-medium"><MapPin className="w-3.5 h-3.5" /> Force GPS ON (Root)</button>
                <button disabled={busyAction !== null || !isRootedDevice} onClick={() => dispatchCommand('Force Wi-Fi ON', 'toggle_wifi', { enabled: true }, true)} className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 disabled:opacity-35 text-sky-300 text-xs font-medium"><Wifi className="w-3.5 h-3.5" /> Force Wi-Fi ON</button>
                <button disabled={busyAction !== null || !isRootedDevice} onClick={() => dispatchCommand('Force Mobile Data ON', 'toggle_mobile_data', { enabled: true }, true)} className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 disabled:opacity-35 text-emerald-300 text-xs font-medium"><Signal className="w-3.5 h-3.5" /> Force Mobile Data ON</button>
                <button disabled={busyAction !== null || !isRootedDevice} onClick={() => { if (confirm(`Reboot ${device.name}?`)) dispatchCommand('Root Reboot', 'reboot_device', {}, true); }} className="flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg bg-red-900/80 hover:bg-red-800 disabled:opacity-35 text-red-100 text-xs font-medium"><Power className="w-3.5 h-3.5" /> Root Reboot</button>
              </div>
            </div>
          )}

          {/* Sync Policy & Device-Owner-Safe Lifecycle */}
          <div className="p-5 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-4">
              <h3 className="text-sm font-semibold flex items-center gap-2"><ShieldAlert className="w-4 h-4 text-amber-400" /> Unrestricted Sync Policy & Credential Safety</h3>
              <div className="flex flex-wrap gap-1.5">
                {[
                  { label: '1s Live', t: 1, l: 2 },
                  { label: '3s Fast', t: 3, l: 5 },
                  { label: '5s Active', t: 5, l: 10 },
                  { label: '15s Balanced', t: 15, l: 30 },
                  { label: '30s Standard', t: 30, l: 60 },
                ].map((p) => (
                  <button key={p.label} type="button" onClick={() => { setTelemetrySec(p.t); setLocationSec(p.l); }} className="px-2.5 py-1 rounded-lg bg-slate-100 dark:bg-slate-800 hover:bg-sky-600 hover:text-white text-[11px] font-medium">{p.label}</button>
                ))}
              </div>
              <div className="grid grid-cols-2 gap-3 text-xs">
                <div>
                  <label className="text-slate-400">Telemetry Interval (1–3600s)</label>
                  <input type="number" min={1} max={3600} value={telemetrySec} onChange={(e) => setTelemetrySec(Number(e.target.value))} className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-700 rounded-lg px-2.5 py-1.5" />
                </div>
                <div>
                  <label className="text-slate-400">Location Interval (1–3600s)</label>
                  <input type="number" min={1} max={3600} value={locationSec} onChange={(e) => setLocationSec(Number(e.target.value))} className="w-full mt-1 bg-slate-100 dark:bg-slate-950 border border-slate-700 rounded-lg px-2.5 py-1.5" />
                </div>
              </div>
              <button
                disabled={busyAction !== null}
                onClick={async () => {
                  const policyJson = JSON.stringify({ telemetry_interval_sec: Math.max(1, Math.min(3600, telemetrySec)), location_interval_sec: Math.max(1, Math.min(3600, locationSec)) });
                  await apiFetch(`/api/v1/devices/${deviceId}`, { method: 'PATCH', body: JSON.stringify({ policy_json: policyJson }) });
                  flash(`Live policy pushed (${telemetrySec}s telemetry / ${locationSec}s location).`, 'ok');
                  loadAll();
                }}
                className="px-4 py-2 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-medium"
              >
                Save & Push Live Policy
              </button>

              <div className="pt-3 border-t border-slate-200 dark:border-slate-800 space-y-2">
                <div className="text-[11px] text-slate-400">
                  <strong>Device Owner Protection:</strong> Revoking an enrollment token NEVER disconnects this device. Revoking this device requires explicit confirmation if Device Owner is active and can be reversed anytime with <strong>Re-Activate</strong>.
                </div>
                <div className="flex flex-wrap gap-2">
                  {device.revoked ? (
                    <button
                      onClick={async () => {
                        await apiFetch(`/api/v1/devices/${deviceId}/reactivate`, { method: 'POST' });
                        flash('Device credentials restored and reactivated!', 'ok');
                        loadAll();
                      }}
                      className="flex items-center gap-1.5 px-3.5 py-2 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white text-xs font-medium"
                    >
                      <ShieldCheck className="w-3.5 h-3.5" /> Re-Activate Device
                    </button>
                  ) : (
                    <button
                      onClick={async () => {
                        const warn = device.device_owner
                          ? `WARNING: ${device.name} is provisioned as DEVICE OWNER. Revoking disconnects remote management until you click Re-Activate. Proceed?`
                          : `Revoke credentials for ${device.name}?`;
                        if (!confirm(warn)) return;
                        await apiFetch(`/api/v1/devices/${deviceId}/revoke`, {
                          method: 'POST',
                          body: JSON.stringify({ confirm_device_owner_override: true }),
                        });
                        flash('Device credentials revoked (can be restored via Re-Activate).', 'ok');
                        loadAll();
                      }}
                      className="flex items-center gap-1.5 px-3.5 py-2 rounded-lg bg-amber-600 hover:bg-amber-500 text-white text-xs font-medium"
                    >
                      <Ban className="w-3.5 h-3.5" /> Revoke Device
                    </button>
                  )}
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
        </div>
      )}
    </div>
  );
};
