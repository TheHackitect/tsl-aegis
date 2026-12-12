import path from 'path';
import { app, BrowserWindow, desktopCapturer, ipcMain, Menu, nativeImage, Tray } from 'electron';
import { DesktopClientAgent } from './agent';

let mainWindow: BrowserWindow | null = null;
let tray: Tray | null = null;
let agent: DesktopClientAgent | null = null;
let isQuitting = false;

async function captureDesktopFrame(width: number, height: number, quality: number): Promise<string | null> {
  try {
    const sources = await desktopCapturer.getSources({
      types: ['screen'],
      thumbnailSize: { width, height },
      fetchWindowIcons: false,
    });
    if (!sources || sources.length === 0) return null;
    const jpegBuf = sources[0].thumbnail.toJPEG(Math.max(30, Math.min(85, quality)));
    if (!jpegBuf || jpegBuf.length < 100) return null;
    return jpegBuf.toString('base64');
  } catch {
    return null;
  }
}

function createTrayIcon() {
  // Minimal inline cyan shield PNG data URI for system tray across Linux/Windows/macOS
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="32" height="32" viewBox="0 0 32 32"><rect width="32" height="32" rx="8" fill="#020617"/><path d="M16 4L6 8v8c0 6.5 4.3 11.4 10 13 5.7-1.6 10-6.5 10-13V8L16 4z" fill="#0284c7" stroke="#38bdf8" stroke-width="1.5"/></svg>`;
  return nativeImage.createFromDataURL(`data:image/svg+xml;base64,${Buffer.from(svg).toString('base64')}`);
}

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 980,
    height: 700,
    minWidth: 780,
    minHeight: 560,
    backgroundColor: '#020617',
    title: 'TSL Aegis Desktop Client — Thehackitect Solutions Limited',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
    },
  });

  mainWindow.setMenuBarVisibility(false);
  mainWindow.loadFile(path.join(__dirname, '..', 'renderer', 'index.html'));

  mainWindow.on('close', (e) => {
    if (!isQuitting) {
      e.preventDefault();
      mainWindow?.hide();
    }
  });
}

function setupTray() {
  try {
    tray = new Tray(createTrayIcon());
    tray.setToolTip('TSL Aegis Desktop Client');
    const menu = Menu.buildFromTemplate([
      {
        label: 'Open TSL Aegis Client HUD',
        click: () => {
          mainWindow?.show();
          mainWindow?.focus();
        },
      },
      {
        label: 'Force Telemetry Sync',
        click: () => {
          void agent?.syncNow();
        },
      },
      {
        label: 'Reconnect Hub',
        click: () => agent?.reconnect(),
      },
      { type: 'separator' },
      {
        label: 'Quit TSL Aegis Client',
        click: () => {
          isQuitting = true;
          agent?.stop();
          app.quit();
        },
      },
    ]);
    tray.setContextMenu(menu);
    tray.on('double-click', () => {
      mainWindow?.show();
      mainWindow?.focus();
    });
  } catch {
    // Headless environments without tray support continue normally
  }
}

function registerIpc() {
  ipcMain.handle('client:status', () => agent?.getStatus());
  ipcMain.handle('client:enroll', async (_e, args: { serverUrl: string; token: string; deviceName: string }) => {
    if (!agent) return { ok: false, error: 'Agent not initialized' };
    return agent.enroll(args.serverUrl, args.token, args.deviceName);
  });
  ipcMain.handle('client:unenroll', () => {
    agent?.unenroll();
    return { ok: true };
  });
  ipcMain.handle('client:reconnect', () => {
    agent?.reconnect();
    return { ok: true };
  });
  ipcMain.handle('client:sync-now', async () => {
    const ok = await agent?.syncNow();
    return { ok: !!ok };
  });
  ipcMain.handle('client:set-unattended', (_e, enabled: boolean) => {
    agent?.setUnattendedRemote(!!enabled);
    return { ok: true };
  });
  ipcMain.handle('client:set-interval', (_e, sec: number) => {
    agent?.setTelemetryInterval(Number(sec) || 5);
    return { ok: true };
  });
  ipcMain.handle('client:stop-stream', () => {
    agent?.stopActiveStream('ended_by_local_owner');
    return { ok: true };
  });
}

app.whenReady().then(() => {
  const configDir = path.join(app.getPath('userData'), 'aegis-client-config');
  agent = new DesktopClientAgent(configDir, captureDesktopFrame);
  agent.on('state', (st) => {
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send('client:state', st);
    }
  });
  agent.on('log', (line) => {
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send('client:log', line);
    }
  });

  registerIpc();
  createWindow();
  setupTray();
  agent.start();

  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
    else mainWindow?.show();
  });
});

app.on('before-quit', () => {
  isQuitting = true;
  agent?.stop();
});
