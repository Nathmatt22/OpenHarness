import { contextBridge, ipcRenderer } from 'electron';
import { EVENT_CHANNELS, INVOKE_CHANNELS } from '../shared/ipc-channels';
// The main process reads the very same lists: a channel can never be declared
// on one side and rejected on the other ("IPC method not allowed").
const invokeChannels = new Set<string>(INVOKE_CHANNELS);
const eventChannels = new Set<string>(EVENT_CHANNELS);
contextBridge.exposeInMainWorld('openharness', {
  invoke: (channel: string, data?: unknown) => { if (!invokeChannels.has(channel)) return Promise.reject(new Error('IPC method not allowed')); return ipcRenderer.invoke(channel, data); },
  on: (channel: string, callback: (data: unknown) => void) => { if (!eventChannels.has(channel)) throw new Error('IPC event not allowed'); const listener = (_: Electron.IpcRendererEvent, data: unknown) => callback(data); ipcRenderer.on(channel, listener); return () => ipcRenderer.removeListener(channel, listener); }
});
