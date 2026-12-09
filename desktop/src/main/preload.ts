import { contextBridge, ipcRenderer } from 'electron';
import type { DeployOptions, SSHConnectionConfig } from './deployer/types';

contextBridge.exposeInMainWorld('aegisDesktop', {
  isDesktop: true,
  platform: process.platform,
  appVersion: '1.0.0',
  preflightCheck: (ssh: SSHConnectionConfig, port: number, domain?: string) =>
    ipcRenderer.invoke('aegis:preflight', ssh, port, domain),
  deployServer: (opts: DeployOptions) =>
    ipcRenderer.invoke('aegis:deploy', opts),
  serverAction: (ssh: SSHConnectionConfig, action: string) =>
    ipcRenderer.invoke('aegis:server-action', ssh, action),
  updateDomain: (ssh: SSHConnectionConfig, domain: string, certEmail: string, port: number) =>
    ipcRenderer.invoke('aegis:update-domain', ssh, domain, certEmail, port),
  previewUninstall: (ssh: SSHConnectionConfig) =>
    ipcRenderer.invoke('aegis:preview-uninstall', ssh),
  uninstallServer: (ssh: SSHConnectionConfig, confirmDeleteData: boolean) =>
    ipcRenderer.invoke('aegis:uninstall', ssh, confirmDeleteData),
  onDeployLog: (cb: (line: string) => void) => {
    const listener = (_ev: Electron.IpcRendererEvent, line: string) => cb(line);
    ipcRenderer.on('aegis:deploy-log', listener);
    return () => ipcRenderer.removeListener('aegis:deploy-log', listener);
  },
});
