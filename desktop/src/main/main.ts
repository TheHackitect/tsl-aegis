import { app, BrowserWindow, ipcMain } from 'electron';
import path from 'path';
import { SSHRemoteExecutor } from './deployer/executor';
import { VPSDeployEngine, sanitizeDomain } from './deployer/engine';
import type { DeployOptions, SSHConnectionConfig } from './deployer/types';

let mainWindow: BrowserWindow | null = null;

function resolveServerBinDir(): string {
  if (app.isPackaged) {
    return path.join(process.resourcesPath, 'server-bin');
  }
  return path.join(__dirname, '..', '..', 'resources', 'server-bin');
}

function resolveWebIndex(): string {
  if (app.isPackaged) {
    return path.join(process.resourcesPath, 'web-dist', 'index.html');
  }
  return path.join(__dirname, '..', '..', '..', 'web', 'dist', 'index.html');
}

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1360,
    height: 860,
    minWidth: 1024,
    minHeight: 680,
    title: 'TSL Aegis Desktop Controller — Thehackitect Solutions Limited',
    backgroundColor: '#020617',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
    },
  });

  mainWindow.setMenuBarVisibility(false);
  const devUrl = process.env.AEGIS_DEV_URL;
  if (devUrl) {
    mainWindow.loadURL(devUrl);
  } else {
    mainWindow.loadFile(resolveWebIndex());
  }
}

async function withSSH<T>(cfg: SSHConnectionConfig, fn: (engine: VPSDeployEngine) => Promise<T>): Promise<T> {
  const exec = await SSHRemoteExecutor.connect(cfg);
  try {
    const engine = new VPSDeployEngine(exec, resolveServerBinDir(), (line) => {
      mainWindow?.webContents.send('aegis:deploy-log', line);
    });
    return await fn(engine);
  } finally {
    exec.close();
  }
}

ipcMain.handle('aegis:preflight', async (_ev, ssh: SSHConnectionConfig, port: number, domain?: string) => {
  return withSSH(ssh, (engine) => engine.runPreflight(port, domain));
});

ipcMain.handle('aegis:deploy', async (_ev, opts: DeployOptions) => {
  return withSSH(opts.ssh, (engine) => engine.deploy(opts));
});

ipcMain.handle('aegis:server-action', async (_ev, ssh: SSHConnectionConfig, action: 'status' | 'start' | 'stop' | 'restart' | 'logs' | 'diagnose' | 'backup') => {
  return withSSH(ssh, (engine) => engine.serverAction(action));
});

ipcMain.handle('aegis:update-domain', async (_ev, ssh: SSHConnectionConfig, domain: string, certEmail: string, port: number) => {
  return withSSH(ssh, async (engine) => {
    const logs: string[] = [];
    const emit = (m: string) => {
      logs.push(m);
      mainWindow?.webContents.send('aegis:deploy-log', m);
    };
    const pre = await engine.runPreflight(port, domain);
    if (pre.domainCheck?.nginxConflict) {
      return { success: false, serverUrl: '', resourcesCreated: [], logs, error: pre.errors.join(' | ') };
    }
    const clean = sanitizeDomain(domain);
    const res = await engine.configureIsolatedDomain(clean, certEmail, port, pre.hasCertbot, emit);
    await engine.updateManifestDomain(clean, res.available, res.enabled);
    return { success: true, serverUrl: res.url, resourcesCreated: [res.available, res.enabled], logs };
  });
});

ipcMain.handle('aegis:preview-uninstall', async (_ev, ssh: SSHConnectionConfig) => {
  return withSSH(ssh, (engine) => engine.previewUninstall());
});

ipcMain.handle('aegis:uninstall', async (_ev, ssh: SSHConnectionConfig, deleteData: boolean) => {
  return withSSH(ssh, (engine) => engine.uninstall(deleteData));
});

app.whenReady().then(() => {
  createWindow();
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
  });
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit();
});
