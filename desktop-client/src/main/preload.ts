import { contextBridge, ipcRenderer } from 'electron';

contextBridge.exposeInMainWorld('aegisClient', {
  getStatus: () => ipcRenderer.invoke('client:status'),
  enroll: (serverUrl: string, token: string, deviceName: string) =>
    ipcRenderer.invoke('client:enroll', { serverUrl, token, deviceName }),
  unenroll: () => ipcRenderer.invoke('client:unenroll'),
  reconnect: () => ipcRenderer.invoke('client:reconnect'),
  syncNow: () => ipcRenderer.invoke('client:sync-now'),
  setUnattended: (enabled: boolean) => ipcRenderer.invoke('client:set-unattended', enabled),
  setIntervalSec: (sec: number) => ipcRenderer.invoke('client:set-interval', sec),
  stopStream: () => ipcRenderer.invoke('client:stop-stream'),
  onState: (cb: (state: any) => void) => {
    const handler = (_: any, state: any) => cb(state);
    ipcRenderer.on('client:state', handler);
    return () => ipcRenderer.removeListener('client:state', handler);
  },
  onLog: (cb: (line: string) => void) => {
    const handler = (_: any, line: string) => cb(line);
    ipcRenderer.on('client:log', handler);
    return () => ipcRenderer.removeListener('client:log', handler);
  },
});
