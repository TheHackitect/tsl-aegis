import crypto from 'crypto';
import fs from 'fs';
import os from 'os';
import path from 'path';
import { exec, execFile } from 'child_process';
import { EventEmitter } from 'events';
import WebSocket from 'ws';

export const APP_VERSION = '1.4.0';

export interface DesktopClientConfig {
  serverUrl: string;
  deviceId: string;
  deviceSecret: string;
  deviceName: string;
  unattendedRemote: boolean;
  telemetryIntervalSec: number;
}

export interface TelemetrySnapshot {
  cpuPct: number;
  ramUsedMB: number;
  ramTotalMB: number;
  storageUsedMB: number;
  storageTotalMB: number;
  netRxKbps: number;
  netTxKbps: number;
  netRxTotalMB: number;
  netTxTotalMB: number;
  platform: string;
  osVersion: string;
  arch: string;
  rootStatus: string;
  hostname: string;
  uptimeSec: number;
}

export type FrameCapturer = (width: number, height: number, quality: number) => Promise<string | null>;

export function computeDeviceSignature(
  secret: string,
  method: string,
  reqPath: string,
  ts: string,
  nonce: string,
  body: Buffer | string
): string {
  const buf = typeof body === 'string' ? Buffer.from(body, 'utf8') : body;
  const bodyHash = crypto.createHash('sha256').update(buf).digest('hex');
  const payload = [method.toUpperCase(), reqPath, ts, nonce, bodyHash].join('\n');
  return crypto.createHmac('sha256', secret).update(payload).digest('hex');
}

export function mapBrowserKeyToXdo(key: string): string {
  switch (key) {
    case 'Enter':
    case 'Return':
      return 'Return';
    case 'Backspace':
    case 'BackSpace':
      return 'BackSpace';
    case 'Delete':
      return 'Delete';
    case 'Escape':
      return 'Escape';
    case 'Tab':
      return 'Tab';
    case 'ArrowUp':
    case 'Up':
      return 'Up';
    case 'ArrowDown':
    case 'Down':
      return 'Down';
    case 'ArrowLeft':
    case 'Left':
      return 'Left';
    case 'ArrowRight':
    case 'Right':
      return 'Right';
    case 'Home':
      return 'Home';
    case 'End':
      return 'End';
    case 'PageUp':
      return 'Prior';
    case 'PageDown':
      return 'Next';
    case 'Insert':
      return 'Insert';
    case 'Meta':
    case 'Super_L':
      return 'Super_L';
    case ' ':
      return 'space';
    default:
      if (key.length === 1 || /^F([1-9]|1[0-2])$/.test(key)) return key;
      return key;
  }
}

export function mapBrowserKeyToSendKeys(key: string): string {
  switch (key) {
    case 'Enter':
    case 'Return':
      return '{ENTER}';
    case 'Backspace':
    case 'BackSpace':
      return '{BACKSPACE}';
    case 'Delete':
      return '{DELETE}';
    case 'Escape':
      return '{ESC}';
    case 'Tab':
      return '{TAB}';
    case 'ArrowUp':
    case 'Up':
      return '{UP}';
    case 'ArrowDown':
    case 'Down':
      return '{DOWN}';
    case 'ArrowLeft':
    case 'Left':
      return '{LEFT}';
    case 'ArrowRight':
    case 'Right':
      return '{RIGHT}';
    case 'Home':
      return '{HOME}';
    case 'End':
      return '{END}';
    case 'PageUp':
      return '{PGUP}';
    case 'PageDown':
      return '{PGDN}';
    case 'Insert':
      return '{INS}';
    case ' ':
      return ' ';
    default:
      if (/^F([1-9]|1[0-2])$/.test(key)) return `{${key}}`;
      if (key.length === 1) return key;
      return '';
  }
}

export function detectDesktopPrivilege(): 'rooted' | 'unrooted' {
  if (process.platform !== 'win32' && typeof process.getuid === 'function') {
    return process.getuid() === 0 ? 'rooted' : 'unrooted';
  }
  return 'unrooted';
}

export function normalizePlatformName(): 'linux' | 'windows' | 'macos' {
  if (process.platform === 'win32') return 'windows';
  if (process.platform === 'darwin') return 'macos';
  return 'linux';
}

export class DesktopClientAgent extends EventEmitter {
  private configPath: string;
  private config: DesktopClientConfig | null = null;
  private ws: WebSocket | null = null;
  private connected = false;
  private stopped = false;
  private reconnectTimer: NodeJS.Timeout | null = null;
  private heartbeatTimer: NodeJS.Timeout | null = null;
  private telemetryTimer: NodeJS.Timeout | null = null;
  private streamTimer: NodeJS.Timeout | null = null;
  private activeSessionId: string | null = null;
  private activeSessionType: string | null = null;
  private frameCapturer: FrameCapturer | null = null;
  private lastCpuTimes: { idle: number; total: number } | null = null;
  private lastNetSample: { rx: number; tx: number; at: number } | null = null;
  private lastTelemetry: TelemetrySnapshot | null = null;
  private logs: string[] = [];

  constructor(configDir: string, frameCapturer?: FrameCapturer) {
    super();
    this.configPath = path.join(configDir, 'desktop-client.json');
    this.frameCapturer = frameCapturer ?? null;
    this.loadConfig();
  }

  public setFrameCapturer(fn: FrameCapturer) {
    this.frameCapturer = fn;
  }

  public getConfig(): DesktopClientConfig | null {
    return this.config ? { ...this.config, deviceSecret: '' } : null;
  }

  public isEnrolled(): boolean {
    return !!(this.config?.serverUrl && this.config?.deviceId && this.config?.deviceSecret);
  }

  public getStatus() {
    return {
      version: APP_VERSION,
      enrolled: this.isEnrolled(),
      connected: this.connected,
      serverUrl: this.config?.serverUrl ?? '',
      deviceId: this.config?.deviceId ?? '',
      deviceName: this.config?.deviceName ?? os.hostname(),
      unattendedRemote: this.config?.unattendedRemote ?? true,
      telemetryIntervalSec: this.config?.telemetryIntervalSec ?? 5,
      activeSessionId: this.activeSessionId,
      activeSessionType: this.activeSessionType,
      platform: normalizePlatformName(),
      osVersion: `${os.type()} ${os.release()} (${os.arch()})`,
      rootStatus: detectDesktopPrivilege(),
      telemetry: this.lastTelemetry,
      logs: this.logs.slice(-120),
    };
  }

  public log(msg: string) {
    const line = `[${new Date().toLocaleTimeString()}] ${msg}`;
    this.logs.push(line);
    if (this.logs.length > 250) this.logs.shift();
    this.emit('log', line);
  }

  private emitState() {
    this.emit('state', this.getStatus());
  }

  private loadConfig() {
    try {
      if (fs.existsSync(this.configPath)) {
        const raw = fs.readFileSync(this.configPath, 'utf8');
        const parsed = JSON.parse(raw);
        if (parsed.serverUrl && parsed.deviceId && parsed.deviceSecret) {
          this.config = {
            serverUrl: String(parsed.serverUrl).replace(/\/+$/, ''),
            deviceId: String(parsed.deviceId),
            deviceSecret: String(parsed.deviceSecret),
            deviceName: String(parsed.deviceName || os.hostname()),
            unattendedRemote: parsed.unattendedRemote !== false,
            telemetryIntervalSec: Math.max(1, Math.min(3600, Number(parsed.telemetryIntervalSec) || 5)),
          };
        }
      }
    } catch {
      this.config = null;
    }
  }

  private saveConfig() {
    if (!this.config) return;
    fs.mkdirSync(path.dirname(this.configPath), { recursive: true });
    fs.writeFileSync(this.configPath, JSON.stringify(this.config, null, 2), { mode: 0o600 });
  }

  public async enroll(serverUrl: string, token: string, customName?: string): Promise<{ ok: boolean; error?: string; deviceId?: string }> {
    const cleanUrl = serverUrl.trim().replace(/\/+$/, '');
    const cleanToken = token.trim();
    if (!cleanUrl || !cleanToken) {
      return { ok: false, error: 'Server URL and Enrollment Token are required.' };
    }
    const displayName = (customName || '').trim() || os.hostname();
    const payload = {
      enrollment_token: cleanToken,
      name: displayName,
      platform: normalizePlatformName(),
      manufacturer: process.platform === 'win32' ? 'Windows PC' : process.platform === 'darwin' ? 'Apple Mac' : 'Linux PC',
      model: os.hostname(),
      os_version: `${os.type()} ${os.release()}`,
      arch: os.arch(),
      root_status: detectDesktopPrivilege(),
      device_owner: false,
      app_version: APP_VERSION,
      identity_hash: crypto.createHash('sha256').update(`${os.hostname()}-${os.arch()}-${os.platform()}`).digest('hex').slice(0, 32),
    };

    try {
      const resp = await fetch(`${cleanUrl}/api/v1/device/enroll`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
      });
      const text = await resp.text();
      if (!resp.ok) {
        let errMsg = text;
        try {
          errMsg = JSON.parse(text).error || text;
        } catch {}
        this.log(`Enrollment rejected (${resp.status}): ${errMsg}`);
        return { ok: false, error: errMsg || `HTTP ${resp.status}` };
      }
      const data = JSON.parse(text);
      this.config = {
        serverUrl: cleanUrl,
        deviceId: data.device_id,
        deviceSecret: data.device_secret,
        deviceName: displayName,
        unattendedRemote: true,
        telemetryIntervalSec: 5,
      };
      this.saveConfig();
      this.log(`Enrolled desktop client successfully! Device ID: ${this.config.deviceId}`);
      this.start();
      this.emitState();
      return { ok: true, deviceId: this.config.deviceId };
    } catch (e: any) {
      const msg = e?.message || 'Network error during enrollment';
      this.log(`Enrollment failed: ${msg}`);
      return { ok: false, error: msg };
    }
  }

  public unenroll() {
    this.stop();
    this.config = null;
    try {
      if (fs.existsSync(this.configPath)) fs.unlinkSync(this.configPath);
    } catch {}
    this.log('Desktop client unenrolled and local credentials cleared.');
    this.emitState();
  }

  public setUnattendedRemote(enabled: boolean) {
    if (!this.config) return;
    this.config.unattendedRemote = enabled;
    this.saveConfig();
    this.log(`Unattended Remote Desktop ${enabled ? 'ENABLED' : 'DISABLED'}.`);
    this.emitState();
  }

  public setTelemetryInterval(sec: number) {
    const clamped = Math.max(1, Math.min(3600, Math.round(sec)));
    if (this.config) {
      this.config.telemetryIntervalSec = clamped;
      this.saveConfig();
    }
    this.restartTelemetryLoop();
    this.emitState();
  }

  public start() {
    this.stopped = false;
    this.restartTelemetryLoop();
    if (this.isEnrolled()) {
      this.connectWebSocket();
    }
    this.emitState();
  }

  public stop() {
    this.stopped = true;
    this.stopActiveStream('agent_stopped');
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    if (this.heartbeatTimer) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
    if (this.telemetryTimer) {
      clearInterval(this.telemetryTimer);
      this.telemetryTimer = null;
    }
    if (this.ws) {
      try {
        this.ws.close();
      } catch {}
      this.ws = null;
    }
    this.connected = false;
    this.emitState();
  }

  public reconnect() {
    if (!this.isEnrolled()) return;
    this.log('Manual reconnect requested...');
    if (this.ws) {
      try {
        this.ws.close();
      } catch {}
      this.ws = null;
    }
    this.connected = false;
    this.connectWebSocket();
  }

  public async syncNow(): Promise<boolean> {
    const snap = this.collectTelemetry();
    this.lastTelemetry = snap;
    this.emit('telemetry', snap);
    this.emitState();
    if (!this.isEnrolled()) return false;
    const payload = this.buildTelemetryWirePayload(snap);
    if (this.connected && this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.wsSend({
        type: 'telemetry.push',
        device_id: this.config!.deviceId,
        timestamp: Date.now(),
        payload,
      });
      return true;
    }
    return this.signedPost('/api/v1/device/telemetry', payload);
  }

  private restartTelemetryLoop() {
    if (this.telemetryTimer) clearInterval(this.telemetryTimer);
    const intervalMs = (this.config?.telemetryIntervalSec ?? 5) * 1000;
    this.telemetryTimer = setInterval(() => {
      void this.syncNow();
    }, intervalMs);
    void this.syncNow();
  }

  private connectWebSocket() {
    if (this.stopped || !this.config) return;
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    if (this.ws) {
      try {
        this.ws.removeAllListeners();
        this.ws.close();
      } catch {}
      this.ws = null;
    }

    const ts = Math.floor(Date.now() / 1000).toString();
    const nonce = crypto.randomBytes(12).toString('hex');
    const sig = computeDeviceSignature(this.config.deviceSecret, 'GET', '/ws/device', ts, nonce, '');
    const wsBase = this.config.serverUrl.replace(/^http:\/\//i, 'ws://').replace(/^https:\/\//i, 'wss://');
    const url = `${wsBase}/ws/device?device_id=${encodeURIComponent(this.config.deviceId)}&ts=${ts}&nonce=${nonce}&sig=${sig}`;

    const ws = new WebSocket(url);
    this.ws = ws;

    ws.on('open', () => {
      this.connected = true;
      this.log(`WebSocket connected to ${this.config?.serverUrl}`);
      this.emitState();
      if (this.heartbeatTimer) clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = setInterval(() => {
        if (this.connected && this.config) {
          this.wsSend({ type: 'heartbeat', device_id: this.config.deviceId, timestamp: Date.now() });
        }
      }, 20_000);
      void this.syncNow();
    });

    ws.on('message', (raw) => {
      try {
        const env = JSON.parse(raw.toString('utf8'));
        void this.handleEnvelope(env);
      } catch {}
    });

    ws.on('close', (code) => {
      this.connected = false;
      if (this.heartbeatTimer) {
        clearInterval(this.heartbeatTimer);
        this.heartbeatTimer = null;
      }
      this.stopActiveStream('ws_disconnected');
      this.log(`WebSocket closed (${code}). Reconnecting in 5s...`);
      this.emitState();
      if (!this.stopped && this.isEnrolled()) {
        this.reconnectTimer = setTimeout(() => this.connectWebSocket(), 5000);
      }
    });

    ws.on('error', (err) => {
      this.log(`WebSocket error: ${err.message}`);
    });
  }

  private wsSend(obj: Record<string, any>) {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      try {
        this.ws.send(JSON.stringify(obj));
      } catch {}
    }
  }

  private async signedPost(reqPath: string, body: Record<string, any>): Promise<boolean> {
    if (!this.config) return false;
    const raw = JSON.stringify(body);
    const ts = Math.floor(Date.now() / 1000).toString();
    const nonce = crypto.randomBytes(12).toString('hex');
    const sig = computeDeviceSignature(this.config.deviceSecret, 'POST', reqPath, ts, nonce, raw);
    try {
      const resp = await fetch(`${this.config.serverUrl}${reqPath}`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'X-Device-ID': this.config.deviceId,
          'X-Device-Timestamp': ts,
          'X-Device-Nonce': nonce,
          'X-Device-Signature': sig,
        },
        body: raw,
      });
      return resp.ok;
    } catch {
      return false;
    }
  }

  private async handleEnvelope(env: any) {
    if (!this.config) return;
    switch (env.type) {
      case 'policy.update': {
        const pol = env.payload || {};
        if (typeof pol.telemetry_interval_sec === 'number') {
          this.setTelemetryInterval(pol.telemetry_interval_sec);
          this.log(`Live policy updated: telemetry=${pol.telemetry_interval_sec}s`);
        }
        break;
      }
      case 'command.dispatch': {
        const cmd = env.payload || {};
        await this.executeCommand(cmd.id, cmd.type, cmd.payload_json || '{}');
        break;
      }
      case 'session.request': {
        const rs = env.payload || {};
        const sid = rs.id || env.session_id;
        const stype = rs.session_type || 'pc';
        let cfg: any = {};
        try {
          cfg = JSON.parse(rs.config_json || '{}');
        } catch {}
        if (!this.config.unattendedRemote) {
          this.wsSend({
            type: 'session.denied',
            device_id: this.config.deviceId,
            session_id: sid,
            timestamp: Date.now(),
            payload: { reason: 'unattended_disabled_on_client' },
          });
          this.log(`Denied ${stype} stream request (Unattended Remote Desktop is toggled OFF).`);
          return;
        }
        if (stype === 'pc' || stype === 'screen') {
          this.startScreenStream(sid, stype, cfg);
        } else {
          this.wsSend({
            type: 'session.denied',
            device_id: this.config.deviceId,
            session_id: sid,
            timestamp: Date.now(),
            payload: { reason: `unsupported_desktop_session_type_${stype}` },
          });
        }
        break;
      }
      case 'session.end': {
        const targetSid = env.session_id || '';
        if (!targetSid || targetSid === this.activeSessionId) {
          this.stopActiveStream('ended_by_admin');
        }
        break;
      }
      case 'remote.input': {
        if (this.activeSessionId) {
          this.handleDesktopRemoteInput(env.payload || {});
        }
        break;
      }
    }
  }

  public stopActiveStream(reason = 'stopped') {
    if (this.streamTimer) {
      clearInterval(this.streamTimer);
      this.streamTimer = null;
    }
    const prevSid = this.activeSessionId;
    this.activeSessionId = null;
    this.activeSessionType = null;
    if (prevSid && this.config) {
      this.wsSend({
        type: 'session.ended',
        device_id: this.config.deviceId,
        session_id: prevSid,
        timestamp: Date.now(),
        payload: { reason },
      });
      this.log(`Remote desktop stream ended (${reason}).`);
    }
    this.emitState();
  }

  private startScreenStream(sessionId: string, sessionType: string, cfg: any) {
    // Always enforce single active stream (zero ghost streams)
    this.stopActiveStream('replaced');
    if (!this.config) return;

    this.activeSessionId = sessionId;
    this.activeSessionType = sessionType;
    const fps = Math.max(1, Math.min(15, Number(cfg.fps) || 8));
    const res = String(cfg.resolution || '720p').toLowerCase();
    const width = res === '1080p' ? 1920 : res === '480p' ? 854 : 1280;
    const height = res === '1080p' ? 1080 : res === '480p' ? 480 : 720;
    const quality = res === '1080p' ? 68 : res === '480p' ? 50 : 60;

    this.wsSend({
      type: 'session.accepted',
      device_id: this.config.deviceId,
      session_id: sessionId,
      timestamp: Date.now(),
      payload: { with_audio: false, resolution: res, fps },
    });
    this.log(`Started live Remote Desktop stream (${res} @ ${fps} FPS).`);
    this.emitState();

    let inFlight = false;
    this.streamTimer = setInterval(async () => {
      if (inFlight || !this.activeSessionId || !this.frameCapturer || !this.config) return;
      inFlight = true;
      try {
        const b64 = await this.frameCapturer(width, height, quality);
        if (b64 && this.activeSessionId === sessionId) {
          this.wsSend({
            type: 'media.frame',
            device_id: this.config.deviceId,
            session_id: sessionId,
            timestamp: Date.now(),
            payload: { image_base64: b64 },
          });
        }
      } catch {
      } finally {
        inFlight = false;
      }
    }, Math.max(66, Math.round(1000 / fps)));
  }

  private async executeCommand(cmdId: string, cmdType: string, payloadJson: string) {
    let payload: any = {};
    try {
      payload = JSON.parse(payloadJson || '{}');
    } catch {}
    let stdout = '';
    let stderr = '';
    let exitCode = 0;

    try {
      switch (cmdType) {
        case 'ping':
          stdout = `pong (${this.config?.deviceName || os.hostname()} / v${APP_VERSION})`;
          break;
        case 'sync_telemetry':
          await this.syncNow();
          stdout = 'telemetry synced';
          break;
        case 'shell': {
          const command = String(payload.command || '').trim();
          this.log(`[AUDIT] Shell: ${command}`);
          const res = await this.runShell(command);
          stdout = res.stdout;
          stderr = res.stderr;
          exitCode = res.exitCode;
          break;
        }
        case 'lock_device': {
          const lockCmd =
            process.platform === 'win32'
              ? 'rundll32.exe user32.dll,LockWorkStation'
              : process.platform === 'darwin'
                ? 'pmset displaysleepnow'
                : 'loginctl lock-session || xdg-screensaver lock';
          const res = await this.runShell(lockCmd);
          stdout = res.stdout || 'Workstation lock triggered';
          stderr = res.stderr;
          exitCode = res.exitCode;
          this.log('Remote workstation lock triggered by administrator.');
          break;
        }
        case 'reboot_device': {
          const rebCmd = process.platform === 'win32' ? 'shutdown /r /t 5' : 'systemctl reboot || reboot';
          const res = await this.runShell(rebCmd);
          stdout = res.stdout || 'Reboot initiated';
          stderr = res.stderr;
          exitCode = res.exitCode;
          break;
        }
        default:
          stderr = `Unsupported command on desktop client: ${cmdType}`;
          exitCode = 1;
      }
    } catch (e: any) {
      stderr = e?.message || 'command error';
      exitCode = 1;
    }

    await this.signedPost(`/api/v1/device/commands/${cmdId}/result`, {
      status: exitCode === 0 ? 'completed' : 'failed',
      stdout: stdout.slice(0, 65536),
      stderr: stderr.slice(0, 32768),
      exit_code: exitCode,
    });
  }

  private runShell(command: string): Promise<{ stdout: string; stderr: string; exitCode: number }> {
    return new Promise((resolve) => {
      exec(command, { timeout: 30_000, maxBuffer: 1024 * 1024 }, (err, stdout, stderr) => {
        if (err) {
          resolve({
            stdout: stdout || '',
            stderr: stderr || err.message,
            exitCode: typeof err.code === 'number' ? err.code : 1,
          });
        } else {
          resolve({ stdout: stdout || '', stderr: stderr || '', exitCode: 0 });
        }
      });
    });
  }

  private handleDesktopRemoteInput(p: any) {
    const action = String(p.action || '');
    const button = p.button === 'right' ? 'right' : 'left';
    const nx = Number(p.norm_x || 0);
    const ny = Number(p.norm_y || 0);

    if (process.platform === 'linux') {
      execFile('xdotool', ['getdisplaygeometry'], { timeout: 1500 }, (_err, out) => {
        const parts = (out || '').trim().split(/\s+/);
        const w = Number(parts[0]) || 1920;
        const h = Number(parts[1]) || 1080;
        const x = Math.round(nx * w);
        const y = Math.round(ny * h);
        const btn = button === 'right' ? '3' : '1';
        switch (action) {
          case 'move':
            execFile('xdotool', ['mousemove', String(x), String(y)], () => {});
            break;
          case 'mousedown':
            execFile('xdotool', ['mousemove', String(x), String(y), 'mousedown', btn], () => {});
            break;
          case 'mouseup':
            execFile('xdotool', ['mousemove', String(x), String(y), 'mouseup', btn], () => {});
            break;
          case 'click':
          case 'tap':
            execFile('xdotool', ['mousemove', String(x), String(y), 'click', btn], () => {});
            break;
          case 'dblclick':
            execFile('xdotool', ['mousemove', String(x), String(y), 'click', '--repeat', '2', '1'], () => {});
            break;
          case 'scroll': {
            const sbtn = Number(p.delta_y || 0) < 0 ? '5' : '4';
            execFile('xdotool', ['click', '--repeat', '3', sbtn], () => {});
            break;
          }
          case 'text':
            if (p.text) execFile('xdotool', ['type', '--clearmodifiers', '--delay', '5', String(p.text)], () => {});
            break;
          case 'key': {
            const k = mapBrowserKeyToXdo(String(p.key || ''));
            if (!k) break;
            const combo: string[] = [];
            if (p.ctrl) combo.push('ctrl');
            if (p.alt) combo.push('alt');
            if (p.shift && k.length > 1) combo.push('shift');
            if (p.meta) combo.push('super');
            combo.push(k);
            execFile('xdotool', ['key', '--clearmodifiers', combo.join('+')], () => {});
            break;
          }
        }
      });
    } else if (process.platform === 'win32') {
      const runPs = (script: string) => execFile('powershell', ['-NoProfile', '-Command', script], { timeout: 3000 }, () => {});
      switch (action) {
        case 'move':
          runPs(`Add-Type -AssemblyName System.Windows.Forms; $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds; [System.Windows.Forms.Cursor]::Position=New-Object System.Drawing.Point([int](${nx.toFixed(4)}*$b.Width),[int](${ny.toFixed(4)}*$b.Height))`);
          break;
        case 'mousedown': {
          const fl = button === 'right' ? '0x0008' : '0x0002';
          runPs(`Add-Type -AssemblyName System.Windows.Forms; $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds; [System.Windows.Forms.Cursor]::Position=New-Object System.Drawing.Point([int](${nx.toFixed(4)}*$b.Width),[int](${ny.toFixed(4)}*$b.Height)); Add-Type -MemberDefinition '[DllImport("user32.dll")] public static extern void mouse_event(int f,int dx,int dy,int c,int i);' -Name U -Namespace W; [W.U]::mouse_event(${fl},0,0,0,0)`);
          break;
        }
        case 'mouseup': {
          const fl = button === 'right' ? '0x0010' : '0x0004';
          runPs(`Add-Type -AssemblyName System.Windows.Forms; $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds; [System.Windows.Forms.Cursor]::Position=New-Object System.Drawing.Point([int](${nx.toFixed(4)}*$b.Width),[int](${ny.toFixed(4)}*$b.Height)); Add-Type -MemberDefinition '[DllImport("user32.dll")] public static extern void mouse_event(int f,int dx,int dy,int c,int i);' -Name U -Namespace W; [W.U]::mouse_event(${fl},0,0,0,0)`);
          break;
        }
        case 'click':
        case 'tap':
        case 'dblclick': {
          const df = button === 'right' ? '0x0008' : '0x0002';
          const uf = button === 'right' ? '0x0010' : '0x0004';
          const cnt = action === 'dblclick' ? 2 : 1;
          runPs(`Add-Type -AssemblyName System.Windows.Forms; $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds; [System.Windows.Forms.Cursor]::Position=New-Object System.Drawing.Point([int](${nx.toFixed(4)}*$b.Width),[int](${ny.toFixed(4)}*$b.Height)); Add-Type -MemberDefinition '[DllImport("user32.dll")] public static extern void mouse_event(int f,int dx,int dy,int c,int i);' -Name U -Namespace W; for($i=0;$i -lt ${cnt};$i++){[W.U]::mouse_event(${df},0,0,0,0);[W.U]::mouse_event(${uf},0,0,0,0)}`);
          break;
        }
        case 'scroll': {
          const delta = Math.round(Number(p.delta_y || 0) * 120);
          runPs(`Add-Type -MemberDefinition '[DllImport("user32.dll")] public static extern void mouse_event(int f,int dx,int dy,int c,int i);' -Name U -Namespace W; [W.U]::mouse_event(0x0800,0,0,${delta},0)`);
          break;
        }
        case 'text':
          if (p.text) {
            const safe = String(p.text).replace(/'/g, "''");
            runPs(`Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait('${safe}')`);
          }
          break;
        case 'key': {
          if (p.key === 'Meta' || p.key === 'Super_L') {
            runPs(`Add-Type -MemberDefinition '[DllImport("user32.dll")] public static extern void keybd_event(byte bVk,byte bScan,int dwFlags,int dwExtraInfo);' -Name K -Namespace W; [W.K]::keybd_event(0x5B,0,0,0); [W.K]::keybd_event(0x5B,0,2,0)`);
            break;
          }
          const sk = mapBrowserKeyToSendKeys(String(p.key || ''));
          if (sk) {
            const prefix = `${p.ctrl ? '^' : ''}${p.alt ? '%' : ''}${p.shift && sk.length > 1 ? '+' : ''}`;
            runPs(`Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait('${prefix}${sk}')`);
          }
          break;
        }
      }
    }
  }

  public collectTelemetry(): TelemetrySnapshot {
    // CPU % delta
    const cpus = os.cpus();
    let idle = 0;
    let total = 0;
    for (const c of cpus) {
      idle += c.times.idle;
      total += c.times.user + c.times.nice + c.times.sys + c.times.irq + c.times.idle;
    }
    let cpuPct = 0;
    if (this.lastCpuTimes && total > this.lastCpuTimes.total) {
      const idleDiff = idle - this.lastCpuTimes.idle;
      const totalDiff = total - this.lastCpuTimes.total;
      cpuPct = Math.max(0, Math.min(100, (1 - idleDiff / totalDiff) * 100));
    }
    this.lastCpuTimes = { idle, total };

    const ramTotalMB = Math.round(os.totalmem() / (1024 * 1024));
    const ramUsedMB = Math.round((os.totalmem() - os.freemem()) / (1024 * 1024));

    let storageTotalMB = 0;
    let storageUsedMB = 0;
    try {
      const rootPath = process.platform === 'win32' ? 'C:\\' : '/';
      const st = fs.statfsSync(rootPath);
      storageTotalMB = Math.round((st.blocks * st.bsize) / (1024 * 1024));
      storageUsedMB = Math.round(((st.blocks - st.bfree) * st.bsize) / (1024 * 1024));
    } catch {}

    let netRxKbps = 0;
    let netTxKbps = 0;
    let netRxTotalMB = 0;
    let netTxTotalMB = 0;
    if (process.platform === 'linux') {
      try {
        const raw = fs.readFileSync('/proc/net/dev', 'utf8');
        let rxSum = 0;
        let txSum = 0;
        for (const line of raw.split('\n')) {
          if (!line.includes(':')) continue;
          const [iface, rest] = line.split(':');
          if (iface.trim() === 'lo') continue;
          const cols = rest.trim().split(/\s+/);
          if (cols.length >= 9) {
            rxSum += Number(cols[0]) || 0;
            txSum += Number(cols[8]) || 0;
          }
        }
        const now = Date.now();
        if (this.lastNetSample && rxSum >= this.lastNetSample.rx && txSum >= this.lastNetSample.tx) {
          const dt = (now - this.lastNetSample.at) / 1000;
          if (dt > 0.2) {
            netRxKbps = (rxSum - this.lastNetSample.rx) / 1024 / dt;
            netTxKbps = (txSum - this.lastNetSample.tx) / 1024 / dt;
          }
        }
        this.lastNetSample = { rx: rxSum, tx: txSum, at: now };
        netRxTotalMB = rxSum / (1024 * 1024);
        netTxTotalMB = txSum / (1024 * 1024);
      } catch {}
    }

    return {
      cpuPct: Number(cpuPct.toFixed(1)),
      ramUsedMB,
      ramTotalMB,
      storageUsedMB,
      storageTotalMB,
      netRxKbps: Number(netRxKbps.toFixed(1)),
      netTxKbps: Number(netTxKbps.toFixed(1)),
      netRxTotalMB: Number(netRxTotalMB.toFixed(1)),
      netTxTotalMB: Number(netTxTotalMB.toFixed(1)),
      platform: normalizePlatformName(),
      osVersion: `${os.type()} ${os.release()}`,
      arch: os.arch(),
      rootStatus: detectDesktopPrivilege(),
      hostname: os.hostname(),
      uptimeSec: Math.round(os.uptime()),
    };
  }

  private buildTelemetryWirePayload(snap: TelemetrySnapshot) {
    return {
      battery_pct: 100,
      charging: true,
      battery_temp: 0,
      battery_health: 'ac_power',
      ram_used_mb: snap.ramUsedMB,
      ram_total_mb: snap.ramTotalMB,
      storage_used_mb: snap.storageUsedMB,
      storage_total_mb: snap.storageTotalMB,
      cpu_pct: snap.cpuPct,
      wifi_ssid: snap.hostname,
      network_type: 'DESKTOP_LAN/WIFI',
      signal_dbm: 0,
      os_version: snap.osVersion,
      root_status: snap.rootStatus,
      device_owner: false,
      app_version: APP_VERSION,
      extra_json: JSON.stringify({
        net_rx_kbps: snap.netRxKbps,
        net_tx_kbps: snap.netTxKbps,
        net_rx_total_mb: snap.netRxTotalMB,
        net_tx_total_mb: snap.netTxTotalMB,
        unattended_owner_access: this.config?.unattendedRemote ?? true,
        telemetry_interval_sec: this.config?.telemetryIntervalSec ?? 5,
      }),
    };
  }
}
