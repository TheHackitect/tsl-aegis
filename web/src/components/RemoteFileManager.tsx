import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Folder, FolderPlus, File, FileText, FileCode, FileArchive, FileSpreadsheet, Image as ImageIcon,
  Film, Music, Package, Database, ArrowUpCircle, RefreshCw, Search, Upload, Download, Trash2,
  Eye, Edit3, Copy, Scissors, ClipboardPaste, Info, X, Check, ShieldAlert, HardDrive,
  LayoutGrid, LayoutList, EyeOff, Terminal, FilePlus, Save, Sparkles, ChevronRight, Gauge,
} from 'lucide-react';
import { apiFetch, type AdminSocket } from '../api/client';
import type { Device, DeviceCommand } from '../types/aegis';

export interface StorageEntry {
  name: string;
  path: string;
  is_dir: boolean;
  size_bytes: number;
  modified_ms: number;
  ext?: string;
  category?: string;
  mime?: string;
  hidden?: boolean;
  readable?: boolean;
  writable?: boolean;
  perms?: string;
}

interface RemoteFileManagerProps {
  device: Device;
  isRootedDevice: boolean;
  socket: AdminSocket;
  onFlash: (msg: string, tone?: 'info' | 'ok' | 'err') => void;
}

const formatBytes = (bytes: number): string => {
  if (!bytes || bytes <= 0) return '0 B';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
};

const formatDuration = (ms: number): string => {
  if (!ms || ms <= 0) return '0:00';
  const totalSec = Math.floor(ms / 1000);
  const h = Math.floor(totalSec / 3600);
  const m = Math.floor((totalSec % 3600) / 60);
  const s = totalSec % 60;
  return h > 0
    ? `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
    : `${m}:${String(s).padStart(2, '0')}`;
};

const renderFileIcon = (entry: { is_dir?: boolean; category?: string; ext?: string }, sizeClass = 'w-4 h-4') => {
  if (entry.is_dir || entry.category === 'folder') return <Folder className={`${sizeClass} text-amber-400 shrink-0`} />;
  switch (entry.category) {
    case 'image':
      return <ImageIcon className={`${sizeClass} text-emerald-400 shrink-0`} />;
    case 'video':
      return <Film className={`${sizeClass} text-purple-400 shrink-0`} />;
    case 'audio':
      return <Music className={`${sizeClass} text-pink-400 shrink-0`} />;
    case 'apk':
      return <Package className={`${sizeClass} text-cyan-400 shrink-0`} />;
    case 'archive':
      return <FileArchive className={`${sizeClass} text-orange-400 shrink-0`} />;
    case 'code':
      return <FileCode className={`${sizeClass} text-sky-400 shrink-0`} />;
    case 'spreadsheet':
      return <FileSpreadsheet className={`${sizeClass} text-green-400 shrink-0`} />;
    case 'database':
      return <Database className={`${sizeClass} text-indigo-400 shrink-0`} />;
    case 'document':
      return <FileText className={`${sizeClass} ${entry.ext === 'pdf' ? 'text-rose-400' : 'text-blue-400'} shrink-0`} />;
    default:
      return <File className={`${sizeClass} text-slate-400 shrink-0`} />;
  }
};

export const RemoteFileManager: React.FC<RemoteFileManagerProps> = ({ device, isRootedDevice, socket, onFlash }) => {
  const [currentPath, setCurrentPath] = useState('/storage/emulated/0');
  const [parentPath, setParentPath] = useState('/storage/emulated/0');
  const [pathInput, setPathInput] = useState('/storage/emulated/0');
  const [editingPath, setEditingPath] = useState(false);

  const [entries, setEntries] = useState<StorageEntry[]>([]);
  const [totalCount, setTotalCount] = useState(0);
  const [dirCount, setDirCount] = useState(0);
  const [fileCount, setFileCount] = useState(0);
  const [totalDirBytes, setTotalDirBytes] = useState(0);
  const [hasMore, setHasMore] = useState(false);
  const [nextOffset, setNextOffset] = useState(0);

  const [allFilesAccess, setAllFilesAccess] = useState<boolean | null>(null);
  const [rootFsUsed, setRootFsUsed] = useState(false);
  const [canUseRoot, setCanUseRoot] = useState(isRootedDevice);
  const [useRootFs, setUseRootFs] = useState(false);
  const [accessHint, setAccessHint] = useState('');
  const [storageFree, setStorageFree] = useState(0);
  const [storageTotal, setStorageTotal] = useState(0);

  // Lazy-loading, filter, sort & Data-Saver controls
  const [dataSaver, setDataSaver] = useState(true);
  const [sessionBytes, setSessionBytes] = useState(0);
  const [searchQuery, setSearchQuery] = useState('');
  const [filterType, setFilterType] = useState('all');
  const [sortBy, setSortBy] = useState<'name' | 'size' | 'modified' | 'type'>('name');
  const [sortDir, setSortDir] = useState<'asc' | 'desc'>('asc');
  const [showHidden, setShowHidden] = useState(false);
  const [viewMode, setViewMode] = useState<'list' | 'grid'>('list');

  // Loading & selection / clipboard CRUD state
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [selectedPaths, setSelectedPaths] = useState<string[]>([]);
  const [clipboard, setClipboard] = useState<{ mode: 'copy' | 'move'; paths: string[] } | null>(null);

  // Modals: Preview/Edit, Properties, New Folder, New File, Rename
  const [previewData, setPreviewData] = useState<any>(null);
  const [previewLoading, setPreviewLoading] = useState(false);
  const [isEditingText, setIsEditingText] = useState(false);
  const [editTextContent, setEditTextContent] = useState('');
  const [infoData, setInfoData] = useState<any>(null);
  const [newFolderOpen, setNewFolderOpen] = useState(false);
  const [newFolderName, setNewFolderName] = useState('');
  const [newFileOpen, setNewFileOpen] = useState(false);
  const [newFileName, setNewFileName] = useState('');
  const [newFileContent, setNewFileContent] = useState('');
  const [renameTarget, setRenameTarget] = useState<StorageEntry | null>(null);
  const [renameValue, setRenameValue] = useState('');

  const fileUploadRef = useRef<HTMLInputElement | null>(null);
  const pendingOpsRef = useRef<Map<string, { type: string; append?: boolean; label?: string }>>(new Map());
  const currentPathRef = useRef(currentPath);
  currentPathRef.current = currentPath;

  const pageLimit = dataSaver ? 50 : 100;

  const sendFsCommand = async (
    label: string,
    type: string,
    payload: Record<string, any>,
    opts: { append?: boolean; requiresRoot?: boolean } = {}
  ) => {
    try {
      const res = await apiFetch<{ command: DeviceCommand; delivered: boolean }>(`/api/v1/devices/${device.id}/commands`, {
        method: 'POST',
        body: JSON.stringify({
          type,
          payload,
          requires_root: !!opts.requiresRoot,
        }),
      });
      if (res.command?.id) {
        pendingOpsRef.current.set(res.command.id, { type, append: opts.append, label });
      }
      if (!res.delivered) {
        onFlash(`${label}: queued (device appears offline).`, 'info');
        setLoading(false);
        setLoadingMore(false);
        setPreviewLoading(false);
      }
    } catch (e: any) {
      onFlash(`${label} failed: ${e.message}`, 'err');
      setLoading(false);
      setLoadingMore(false);
      setPreviewLoading(false);
    }
  };

  const fetchDirectory = (
    targetPath = currentPath,
    overrides: Partial<{
      offset: number;
      append: boolean;
      search: string;
      filterType: string;
      sortBy: 'name' | 'size' | 'modified' | 'type';
      sortDir: 'asc' | 'desc';
      showHidden: boolean;
      useRoot: boolean;
    }> = {}
  ) => {
    const append = !!overrides.append;
    if (append) setLoadingMore(true);
    else {
      setLoading(true);
      setSelectedPaths([]);
    }
    const off = overrides.offset ?? 0;
    sendFsCommand(
      append ? 'Load More Files' : 'Browse Storage',
      'storage_list',
      {
        path: targetPath,
        offset: off,
        limit: pageLimit,
        search: overrides.search ?? searchQuery,
        sort_by: overrides.sortBy ?? sortBy,
        sort_dir: overrides.sortDir ?? sortDir,
        show_hidden: overrides.showHidden ?? showHidden,
        filter_type: overrides.filterType ?? filterType,
        use_root: overrides.useRoot ?? useRootFs,
      },
      { append }
    );
  };

  useEffect(() => {
    const unsub = socket.subscribe((env) => {
      if (env.device_id !== device.id || env.type !== 'command.result') return;
      const cid = env.payload?.command_id;
      if (!cid) return;
      const meta = pendingOpsRef.current.get(cid);
      if (!meta) return;
      pendingOpsRef.current.delete(cid);

      const stdout = String(env.payload?.stdout || '');
      const stderr = String(env.payload?.stderr || '');
      const byteCost = stdout.length;
      if (byteCost > 0) setSessionBytes((prev) => prev + byteCost);

      if (meta.type === 'storage_list') {
        setLoading(false);
        setLoadingMore(false);
        if (stderr && !stdout) {
          onFlash(`Storage error: ${stderr}`, 'err');
          return;
        }
        try {
          const d = JSON.parse(stdout || '{}');
          if (d.error) {
            onFlash(d.error, 'err');
            if (typeof d.all_files_access === 'boolean') setAllFilesAccess(d.all_files_access);
            return;
          }
          const incoming: StorageEntry[] = d.entries || [];
          setCurrentPath(d.path || '/storage/emulated/0');
          setPathInput(d.path || '/storage/emulated/0');
          setParentPath(d.parent || '/storage/emulated/0');
          setEntries((prev) => (meta.append ? [...prev, ...incoming] : incoming));
          setTotalCount(d.total_count ?? incoming.length);
          setDirCount(d.dir_count ?? 0);
          setFileCount(d.file_count ?? 0);
          setTotalDirBytes(d.total_dir_bytes ?? 0);
          setHasMore(!!d.has_more);
          setNextOffset((d.offset ?? 0) + incoming.length);
          setAllFilesAccess(typeof d.all_files_access === 'boolean' ? d.all_files_access : true);
          setRootFsUsed(!!d.root_fs_used);
          if (typeof d.can_use_root === 'boolean') setCanUseRoot(d.can_use_root);
          setAccessHint(d.access_hint || '');
          setStorageFree(d.storage_free_bytes ?? 0);
          setStorageTotal(d.storage_total_bytes ?? 0);
        } catch {
          onFlash('Failed to parse storage listing.', 'err');
        }
      } else if (meta.type === 'storage_preview') {
        setPreviewLoading(false);
        if (stderr && !stdout) {
          onFlash(`Preview error: ${stderr}`, 'err');
          return;
        }
        try {
          const d = JSON.parse(stdout || '{}');
          if (d.error) {
            onFlash(d.error, 'err');
            return;
          }
          setPreviewData(d);
          setIsEditingText(false);
          setEditTextContent(d.text_content || '');
        } catch {
          onFlash('Failed to parse file preview.', 'err');
        }
      } else if (meta.type === 'storage_download') {
        if (stderr && !stdout) {
          onFlash(`Download error: ${stderr}`, 'err');
          return;
        }
        try {
          const d = JSON.parse(stdout || '{}');
          if (d.error) {
            onFlash(d.error, 'err');
            return;
          }
          if (d.content_base64 && d.name) {
            const bin = atob(d.content_base64);
            const bytes = new Uint8Array(bin.length);
            for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
            const blob = new Blob([bytes], { type: d.mime || 'application/octet-stream' });
            const url = URL.createObjectURL(blob);
            const a = document.createElement('a');
            a.href = url;
            a.download = d.name;
            a.click();
            URL.revokeObjectURL(url);
            onFlash(`Downloaded ${d.name} (${formatBytes(d.size_bytes)}).`, 'ok');
          }
        } catch {
          onFlash('Failed to decode downloaded file.', 'err');
        }
      } else if (meta.type === 'storage_info') {
        if (stderr && !stdout) {
          onFlash(`Properties error: ${stderr}`, 'err');
          return;
        }
        try {
          const d = JSON.parse(stdout || '{}');
          if (d.error) onFlash(d.error, 'err');
          else setInfoData(d);
        } catch {}
      } else {
        // CRUD mutations: mkdir, upload, write_text, rename, move, copy, delete, request_access
        if (env.payload?.exit_code !== 0 || (stderr && !stdout)) {
          onFlash(`${meta.label || meta.type} failed: ${stderr || 'error'}`, 'err');
        } else {
          onFlash(stdout || `${meta.label || meta.type} completed.`, 'ok');
          if (meta.type === 'storage_write_text' && previewData) {
            setPreviewData((p: any) => (p ? { ...p, text_content: editTextContent } : p));
            setIsEditingText(false);
          }
          if (meta.type === 'storage_move') setClipboard(null);
          // Refresh directory cleanly
          fetchDirectory(currentPathRef.current, { offset: 0, append: false });
        }
      }
    });
    return () => unsub();
  }, [device.id, editTextContent, previewData]);

  // Initial lightweight lazy load on mount
  useEffect(() => {
    fetchDirectory('/storage/emulated/0', { offset: 0, append: false });
  }, [device.id]);

  const openPreview = (entry: StorageEntry, hdMode = false) => {
    if (entry.is_dir) {
      fetchDirectory(entry.path, { offset: 0, append: false });
      return;
    }
    setPreviewLoading(true);
    setPreviewData({ name: entry.name, path: entry.path, category: entry.category, original_size_bytes: entry.size_bytes, loading: true });
    const useHd = hdMode || !dataSaver;
    sendFsCommand('Preview File', 'storage_preview', {
      path: entry.path,
      max_width: useHd ? 1440 : 720,
      quality: useHd ? 85 : 65,
      max_text_bytes: useHd ? 262144 : 65536,
      use_root: useRootFs,
    });
  };

  const triggerDownload = (path: string, name: string, sizeBytes?: number) => {
    if (sizeBytes && sizeBytes > 10 * 1024 * 1024) {
      onFlash(`${name} is ${formatBytes(sizeBytes)} (exceeds 10 MB inline download limit).`, 'err');
      return;
    }
    if (sizeBytes && sizeBytes > 2 * 1024 * 1024) {
      if (!confirm(`Download ${name} (${formatBytes(sizeBytes)}) over device network?`)) return;
    }
    onFlash(`Downloading ${name}...`, 'info');
    sendFsCommand(`Download ${name}`, 'storage_download', { path, use_root: useRootFs });
  };

  const handleFileUpload = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    if (file.size > 10 * 1024 * 1024) {
      onFlash(`File '${file.name}' is ${formatBytes(file.size)} — max inline upload is 10 MB.`, 'err');
      return;
    }
    const reader = new FileReader();
    reader.onload = () => {
      const dataUrl = String(reader.result || '');
      const b64 = dataUrl.includes(',') ? dataUrl.split(',')[1] : dataUrl;
      onFlash(`Uploading ${file.name} (${formatBytes(file.size)}) to ${currentPath}...`, 'info');
      sendFsCommand(`Upload ${file.name}`, 'storage_upload', {
        path: currentPath,
        filename: file.name,
        content_base64: b64,
        overwrite: true,
        use_root: useRootFs,
      });
    };
    reader.readAsDataURL(file);
  };

  const toggleSelect = (path: string) => {
    setSelectedPaths((prev) => (prev.includes(path) ? prev.filter((p) => p !== path) : [...prev, path]));
  };

  const breadcrumbs = useMemo(() => {
    if (currentPath === '/') return [{ label: '/', path: '/' }];
    const parts = currentPath.split('/').filter(Boolean);
    const out: { label: string; path: string }[] = [];
    if (canUseRoot || useRootFs) out.push({ label: '/', path: '/' });
    let acc = '';
    for (const part of parts) {
      acc += `/${part}`;
      out.push({ label: part, path: acc });
    }
    return out;
  }, [currentPath, canUseRoot, useRootFs]);

  const storageUsedPct = storageTotal > 0 ? Math.round(((storageTotal - storageFree) / storageTotal) * 100) : 0;

  return (
    <div className="p-4 rounded-xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 space-y-3.5 text-xs">
      {/* Header Row */}
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <HardDrive className="w-4 h-4 text-amber-400" />
          <h3 className="text-sm font-semibold">Remote Storage &amp; File Manager</h3>
          <span className="px-2 py-0.5 rounded-full bg-slate-800 text-[10px] font-mono text-sky-300 flex items-center gap-1" title="Data transferred during this file manager session">
            <Gauge className="w-3 h-3" /> {formatBytes(sessionBytes)} used
          </span>
        </div>

        <div className="flex flex-wrap items-center gap-1.5">
          <button
            type="button"
            onClick={() => setDataSaver((v) => !v)}
            className={`px-2.5 py-1 rounded-lg border text-[11px] font-medium flex items-center gap-1 ${
              dataSaver
                ? 'bg-emerald-500/15 border-emerald-500/40 text-emerald-300'
                : 'bg-slate-800 border-slate-700 text-slate-300'
            }`}
            title="Data Saver loads 50 items/page & compressed 720px previews to minimize mobile data usage"
          >
            <Sparkles className="w-3 h-3" /> Data Saver: {dataSaver ? 'ON' : 'HD'}
          </button>

          {canUseRoot && (
            <button
              type="button"
              onClick={() => {
                const next = !useRootFs;
                setUseRootFs(next);
                fetchDirectory(next ? '/' : '/storage/emulated/0', { offset: 0, append: false, useRoot: next });
              }}
              className={`px-2.5 py-1 rounded-lg border text-[11px] font-medium flex items-center gap-1 ${
                useRootFs
                  ? 'bg-amber-500/20 border-amber-500/50 text-amber-300'
                  : 'bg-slate-800 border-slate-700 text-slate-300'
              }`}
            >
              <Terminal className="w-3 h-3" /> Root FS: {useRootFs ? 'ON' : 'OFF'}
            </button>
          )}

          <button
            type="button"
            onClick={() => fetchDirectory(currentPath, { offset: 0, append: false })}
            disabled={loading}
            className="px-2.5 py-1 rounded-lg bg-amber-600 hover:bg-amber-500 disabled:opacity-50 text-white font-medium flex items-center gap-1"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} /> Refresh
          </button>
        </div>
      </div>

      {/* Storage Capacity + Access Status Strip */}
      <div className="grid grid-cols-1 md:grid-cols-2 gap-2.5">
        {storageTotal > 0 && (
          <div className="p-2.5 rounded-lg bg-slate-950 border border-slate-800 space-y-1.5">
            <div className="flex items-center justify-between text-[11px]">
              <span className="text-slate-400">Volume Space ({storageUsedPct}% used)</span>
              <span className="font-mono text-slate-200">{formatBytes(storageFree)} free / {formatBytes(storageTotal)}</span>
            </div>
            <div className="w-full h-1.5 rounded-full bg-slate-800 overflow-hidden">
              <div className={`h-full rounded-full ${storageUsedPct > 85 ? 'bg-red-500' : 'bg-amber-400'}`} style={{ width: `${storageUsedPct}%` }} />
            </div>
          </div>
        )}

        <div className={`p-2.5 rounded-lg border flex items-center justify-between gap-2 text-[11px] ${
          allFilesAccess === false && !rootFsUsed
            ? 'bg-amber-950/35 border-amber-500/45 text-amber-200'
            : 'bg-emerald-950/25 border-emerald-500/30 text-emerald-300'
        }`}>
          <div className="flex items-center gap-2 min-w-0">
            <ShieldAlert className="w-4 h-4 shrink-0" />
            <span className="truncate">{accessHint || (allFilesAccess ? 'Full All-Files Storage Access Active' : 'Checking storage permissions...')}</span>
          </div>
          {allFilesAccess === false && !rootFsUsed && (
            <button
              type="button"
              onClick={() => sendFsCommand('Grant All Files Access', 'storage_request_access', {})}
              className="px-2.5 py-1 rounded bg-amber-600 hover:bg-amber-500 text-white font-semibold shrink-0"
            >
              Grant All Files Access
            </button>
          )}
        </div>
      </div>

      {/* Quick Jump Shortcuts + CRUD Action Buttons */}
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-1.5">
          <button
            type="button"
            onClick={() => fetchDirectory(parentPath, { offset: 0, append: false })}
            className="flex items-center gap-1 px-2 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200 font-medium"
          >
            <ArrowUpCircle className="w-3.5 h-3.5" /> Up
          </button>
          {[
            { label: '/sdcard', path: '/storage/emulated/0' },
            { label: 'Download', path: '/storage/emulated/0/Download' },
            { label: 'DCIM', path: '/storage/emulated/0/DCIM' },
            { label: 'Pictures', path: '/storage/emulated/0/Pictures' },
            { label: 'Documents', path: '/storage/emulated/0/Documents' },
            { label: 'Music', path: '/storage/emulated/0/Music' },
            { label: 'Movies', path: '/storage/emulated/0/Movies' },
            ...(canUseRoot ? [{ label: '/ Root', path: '/' }] : []),
          ].map((s) => (
            <button
              key={s.path}
              type="button"
              onClick={() => {
                const needRoot = s.path === '/' ? true : useRootFs;
                if (s.path === '/') setUseRootFs(true);
                fetchDirectory(s.path, { offset: 0, append: false, useRoot: needRoot });
              }}
              className={`px-2 py-1.5 rounded-lg text-[11px] transition ${
                currentPath === s.path ? 'bg-sky-600 text-white font-semibold' : 'bg-slate-800 hover:bg-slate-700 text-slate-300'
              }`}
            >
              {s.label}
            </button>
          ))}
        </div>

        {/* CRUD Create & Upload Controls */}
        <div className="flex flex-wrap items-center gap-1.5">
          <button
            type="button"
            onClick={() => { setNewFolderName(''); setNewFolderOpen(true); }}
            className="flex items-center gap-1 px-2.5 py-1.5 rounded-lg bg-emerald-600/20 border border-emerald-500/40 hover:bg-emerald-600/30 text-emerald-300 font-medium"
          >
            <FolderPlus className="w-3.5 h-3.5" /> New Folder
          </button>
          <button
            type="button"
            onClick={() => { setNewFileName(''); setNewFileContent(''); setNewFileOpen(true); }}
            className="flex items-center gap-1 px-2.5 py-1.5 rounded-lg bg-sky-600/20 border border-sky-500/40 hover:bg-sky-600/30 text-sky-300 font-medium"
          >
            <FilePlus className="w-3.5 h-3.5" /> New File
          </button>
          <button
            type="button"
            onClick={() => fileUploadRef.current?.click()}
            className="flex items-center gap-1 px-2.5 py-1.5 rounded-lg bg-indigo-600 hover:bg-indigo-500 text-white font-medium"
          >
            <Upload className="w-3.5 h-3.5" /> Upload
          </button>
          <input ref={fileUploadRef} type="file" onChange={handleFileUpload} className="hidden" />
        </div>
      </div>

      {/* Breadcrumbs / Direct Path Editor */}
      <div className="px-2.5 py-1.5 rounded-lg bg-slate-950 border border-slate-800 flex items-center justify-between gap-2">
        {editingPath ? (
          <form
            onSubmit={(e) => {
              e.preventDefault();
              setEditingPath(false);
              fetchDirectory(pathInput.trim() || '/storage/emulated/0', { offset: 0, append: false });
            }}
            className="flex-1 flex gap-1.5"
          >
            <input
              autoFocus
              value={pathInput}
              onChange={(e) => setPathInput(e.target.value)}
              className="flex-1 bg-slate-900 border border-sky-500/50 rounded px-2 py-1 font-mono text-[11px] text-amber-300"
            />
            <button type="submit" className="px-2.5 py-1 rounded bg-sky-600 text-white font-medium">Go</button>
            <button type="button" onClick={() => setEditingPath(false)} className="px-2 py-1 rounded bg-slate-800 text-slate-300">Cancel</button>
          </form>
        ) : (
          <div className="flex flex-wrap items-center gap-0.5 font-mono text-[11px] overflow-x-auto flex-1">
            {breadcrumbs.map((b, i) => (
              <React.Fragment key={b.path}>
                {i > 0 && <ChevronRight className="w-3 h-3 text-slate-600 shrink-0" />}
                <button
                  type="button"
                  onClick={() => fetchDirectory(b.path, { offset: 0, append: false })}
                  className="px-1.5 py-0.5 rounded hover:bg-slate-800 text-amber-300 hover:text-amber-200"
                >
                  {b.label}
                </button>
              </React.Fragment>
            ))}
          </div>
        )}
        {!editingPath && (
          <button type="button" onClick={() => setEditingPath(true)} className="text-[10px] text-slate-400 hover:text-sky-300 px-1.5 py-0.5 rounded bg-slate-900 shrink-0">
            Edit Path
          </button>
        )}
      </div>

      {/* Search, Filter, Sort & View Mode Toolbar */}
      <div className="flex flex-wrap items-center gap-2">
        <form
          onSubmit={(e) => {
            e.preventDefault();
            fetchDirectory(currentPath, { offset: 0, append: false, search: searchQuery });
          }}
          className="relative flex-1 min-w-[180px] flex gap-1.5"
        >
          <div className="relative flex-1">
            <Search className="w-3.5 h-3.5 text-slate-400 absolute left-2.5 top-2" />
            <input
              value={searchQuery}
              onChange={(e) => setSearchQuery(e.target.value)}
              placeholder="Search in folder (press Enter)..."
              className="w-full pl-8 pr-2.5 py-1.5 rounded-lg bg-slate-950 border border-slate-700 text-xs"
            />
          </div>
          <button type="submit" className="px-2.5 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200">Find</button>
        </form>

        <select
          value={filterType}
          onChange={(e) => {
            setFilterType(e.target.value);
            fetchDirectory(currentPath, { offset: 0, append: false, filterType: e.target.value });
          }}
          className="px-2 py-1.5 rounded-lg bg-slate-950 border border-slate-700 text-xs"
        >
          <option value="all">All Types</option>
          <option value="folder">Folders Only</option>
          <option value="image">Images</option>
          <option value="video">Videos</option>
          <option value="audio">Audio</option>
          <option value="document">Documents / PDF</option>
          <option value="spreadsheet">Spreadsheets</option>
          <option value="archive">Archives / ZIP</option>
          <option value="apk">APKs</option>
          <option value="code">Code / Text / Logs</option>
        </select>

        <select
          value={sortBy}
          onChange={(e) => {
            const val = e.target.value as any;
            setSortBy(val);
            fetchDirectory(currentPath, { offset: 0, append: false, sortBy: val });
          }}
          className="px-2 py-1.5 rounded-lg bg-slate-950 border border-slate-700 text-xs"
        >
          <option value="name">Sort: Name</option>
          <option value="size">Sort: Size</option>
          <option value="modified">Sort: Modified</option>
          <option value="type">Sort: Type</option>
        </select>

        <button
          type="button"
          onClick={() => {
            const next = sortDir === 'asc' ? 'desc' : 'asc';
            setSortDir(next);
            fetchDirectory(currentPath, { offset: 0, append: false, sortDir: next });
          }}
          className="px-2 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200 font-mono text-[11px]"
          title="Toggle sort direction"
        >
          {sortDir === 'asc' ? 'A→Z' : 'Z→A'}
        </button>

        <button
          type="button"
          onClick={() => {
            const next = !showHidden;
            setShowHidden(next);
            fetchDirectory(currentPath, { offset: 0, append: false, showHidden: next });
          }}
          className={`px-2 py-1.5 rounded-lg border text-[11px] flex items-center gap-1 ${
            showHidden ? 'bg-sky-600/20 border-sky-500/40 text-sky-300' : 'bg-slate-900 border-slate-700 text-slate-400'
          }`}
          title="Toggle hidden dotfiles"
        >
          <EyeOff className="w-3.5 h-3.5" /> Hidden
        </button>

        <div className="inline-flex rounded-lg overflow-hidden border border-slate-700">
          <button type="button" onClick={() => setViewMode('list')} className={`p-1.5 ${viewMode === 'list' ? 'bg-sky-600 text-white' : 'bg-slate-900 text-slate-400'}`} title="List View"><LayoutList className="w-3.5 h-3.5" /></button>
          <button type="button" onClick={() => setViewMode('grid')} className={`p-1.5 ${viewMode === 'grid' ? 'bg-sky-600 text-white' : 'bg-slate-900 text-slate-400'}`} title="Grid View"><LayoutGrid className="w-3.5 h-3.5" /></button>
        </div>
      </div>

      {/* Bulk Selection & Clipboard Action Bars */}
      {selectedPaths.length > 0 && (
        <div className="p-2.5 rounded-lg bg-sky-950/40 border border-sky-500/40 flex flex-wrap items-center justify-between gap-2">
          <span className="text-sky-200 font-semibold">{selectedPaths.length} item(s) selected</span>
          <div className="flex flex-wrap gap-1.5">
            <button
              type="button"
              onClick={() => { setClipboard({ mode: 'copy', paths: [...selectedPaths] }); setSelectedPaths([]); onFlash(`Copied ${selectedPaths.length} item(s) — navigate to destination and click Paste Here.`, 'info'); }}
              className="flex items-center gap-1 px-2.5 py-1 rounded bg-slate-800 hover:bg-slate-700 text-sky-300"
            >
              <Copy className="w-3 h-3" /> Copy
            </button>
            <button
              type="button"
              onClick={() => { setClipboard({ mode: 'move', paths: [...selectedPaths] }); setSelectedPaths([]); onFlash(`Cut ${selectedPaths.length} item(s) — navigate to destination and click Paste Here.`, 'info'); }}
              className="flex items-center gap-1 px-2.5 py-1 rounded bg-slate-800 hover:bg-slate-700 text-amber-300"
            >
              <Scissors className="w-3 h-3" /> Move / Cut
            </button>
            <button
              type="button"
              onClick={() => {
                if (!confirm(`Permanently delete ${selectedPaths.length} selected item(s) from ${device.name}?`)) return;
                sendFsCommand(`Delete ${selectedPaths.length} items`, 'storage_delete', { paths: selectedPaths, use_root: useRootFs });
                setSelectedPaths([]);
              }}
              className="flex items-center gap-1 px-2.5 py-1 rounded bg-red-600 hover:bg-red-500 text-white font-medium"
            >
              <Trash2 className="w-3 h-3" /> Delete Selected
            </button>
            <button type="button" onClick={() => setSelectedPaths([])} className="px-2 py-1 rounded bg-slate-900 text-slate-400">Clear</button>
          </div>
        </div>
      )}

      {clipboard && (
        <div className="p-2.5 rounded-lg bg-emerald-950/35 border border-emerald-500/40 flex flex-wrap items-center justify-between gap-2">
          <span className="text-emerald-200">
            Clipboard ({clipboard.mode === 'copy' ? 'COPY' : 'MOVE'}): <strong>{clipboard.paths.length} item(s)</strong> ready to paste into <code className="text-amber-300">{currentPath}</code>
          </span>
          <div className="flex gap-1.5">
            <button
              type="button"
              onClick={() => {
                sendFsCommand(
                  clipboard.mode === 'copy' ? 'Copy Items' : 'Move Items',
                  clipboard.mode === 'copy' ? 'storage_copy' : 'storage_move',
                  { paths: clipboard.paths, dest_dir: currentPath, use_root: useRootFs }
                );
              }}
              className="flex items-center gap-1 px-3 py-1 rounded bg-emerald-600 hover:bg-emerald-500 text-white font-semibold"
            >
              <ClipboardPaste className="w-3.5 h-3.5" /> Paste Here
            </button>
            <button type="button" onClick={() => setClipboard(null)} className="px-2 py-1 rounded bg-slate-800 text-slate-300">Cancel</button>
          </div>
        </div>
      )}

      {/* Summary Line */}
      <div className="flex flex-wrap items-center justify-between text-[11px] text-slate-400 px-1">
        <div className="flex items-center gap-3">
          <label className="inline-flex items-center gap-1.5 cursor-pointer">
            <input
              type="checkbox"
              checked={entries.length > 0 && selectedPaths.length === entries.length}
              onChange={(e) => setSelectedPaths(e.target.checked ? entries.map((x) => x.path) : [])}
              className="accent-sky-500"
            />
            <span>Select Loaded ({entries.length})</span>
          </label>
          <span>
            Showing <strong>{entries.length}</strong> of <strong>{totalCount}</strong> ({dirCount} folders, {fileCount} files • {formatBytes(totalDirBytes)})
          </span>
        </div>
        {loading && <span className="text-sky-400 animate-pulse">Loading directory...</span>}
      </div>

      {/* Directory Listing (List View vs Grid View) */}
      {viewMode === 'list' ? (
        <div className="max-h-[440px] overflow-y-auto divide-y divide-slate-800/80 border border-slate-800 rounded-lg bg-slate-950/60">
          {entries.map((entry) => {
            const isSel = selectedPaths.includes(entry.path);
            return (
              <div key={entry.path} className={`px-3 py-2 flex items-center justify-between gap-2 hover:bg-slate-900/90 transition ${isSel ? 'bg-sky-950/30' : ''}`}>
                <div className="flex items-center gap-2.5 min-w-0 flex-1">
                  <input
                    type="checkbox"
                    checked={isSel}
                    onChange={() => toggleSelect(entry.path)}
                    className="accent-sky-500 shrink-0"
                  />
                  <button
                    type="button"
                    onClick={() => openPreview(entry)}
                    className="flex items-center gap-2.5 min-w-0 flex-1 text-left group"
                  >
                    {renderFileIcon(entry)}
                    <div className="min-w-0 flex-1">
                      <div className={`truncate ${entry.is_dir ? 'text-sky-300 font-semibold group-hover:underline' : 'text-slate-100 group-hover:text-sky-300'}`}>
                        {entry.name}
                      </div>
                      <div className="text-[10px] text-slate-500 flex flex-wrap items-center gap-2">
                        <span>{entry.is_dir ? 'Folder' : formatBytes(entry.size_bytes)}</span>
                        {entry.ext && <span className="uppercase font-mono px-1 rounded bg-slate-800/90 text-slate-400">{entry.ext}</span>}
                        {entry.modified_ms > 0 && <span>{new Date(entry.modified_ms).toLocaleString()}</span>}
                        {entry.perms && <span className="font-mono text-amber-400/80">{entry.perms}</span>}
                      </div>
                    </div>
                  </button>
                </div>

                <div className="flex items-center gap-1 shrink-0">
                  {!entry.is_dir && (
                    <button
                      type="button"
                      onClick={() => openPreview(entry)}
                      className="p-1.5 rounded bg-slate-800 hover:bg-sky-600 text-sky-300 hover:text-white"
                      title="Smart Low-Data Preview"
                    >
                      <Eye className="w-3.5 h-3.5" />
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={() => sendFsCommand(`Inspect ${entry.name}`, 'storage_info', { path: entry.path, use_root: useRootFs })}
                    className="p-1.5 rounded bg-slate-800 hover:bg-indigo-600 text-slate-300 hover:text-white"
                    title="Properties & SHA-256"
                  >
                    <Info className="w-3.5 h-3.5" />
                  </button>
                  <button
                    type="button"
                    onClick={() => { setRenameTarget(entry); setRenameValue(entry.name); }}
                    className="p-1.5 rounded bg-slate-800 hover:bg-amber-600 text-slate-300 hover:text-white"
                    title="Rename"
                  >
                    <Edit3 className="w-3.5 h-3.5" />
                  </button>
                  {!entry.is_dir && (
                    <button
                      type="button"
                      onClick={() => triggerDownload(entry.path, entry.name, entry.size_bytes)}
                      className="p-1.5 rounded bg-slate-800 hover:bg-emerald-600 text-emerald-300 hover:text-white"
                      title={`Download (${formatBytes(entry.size_bytes)})`}
                    >
                      <Download className="w-3.5 h-3.5" />
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={() => {
                      if (confirm(`Delete ${entry.is_dir ? 'folder (and all contents)' : 'file'}: ${entry.path}?`)) {
                        sendFsCommand(`Delete ${entry.name}`, 'storage_delete', { paths: [entry.path], use_root: useRootFs });
                      }
                    }}
                    className="p-1.5 rounded bg-slate-800 hover:bg-red-600 text-red-400 hover:text-white"
                    title="Delete"
                  >
                    <Trash2 className="w-3.5 h-3.5" />
                  </button>
                </div>
              </div>
            );
          })}
          {!loading && entries.length === 0 && (
            <div className="p-8 text-center text-slate-500">
              Folder is empty or no files match your filter.
            </div>
          )}
        </div>
      ) : (
        <div className="max-h-[440px] overflow-y-auto grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-5 gap-2.5 p-2 border border-slate-800 rounded-lg bg-slate-950/60">
          {entries.map((entry) => {
            const isSel = selectedPaths.includes(entry.path);
            return (
              <div
                key={entry.path}
                className={`p-2.5 rounded-xl border flex flex-col justify-between gap-2 transition ${
                  isSel ? 'bg-sky-950/40 border-sky-500/60' : 'bg-slate-900/90 border-slate-800 hover:border-slate-600'
                }`}
              >
                <div className="flex items-start justify-between">
                  <input type="checkbox" checked={isSel} onChange={() => toggleSelect(entry.path)} className="accent-sky-500" />
                  {entry.ext && <span className="text-[9px] uppercase font-mono px-1.5 py-0.5 rounded bg-slate-800 text-slate-400">{entry.ext}</span>}
                </div>
                <button type="button" onClick={() => openPreview(entry)} className="flex flex-col items-center text-center gap-1.5 py-1">
                  {renderFileIcon(entry, 'w-8 h-8')}
                  <span className={`text-[11px] line-clamp-2 break-all ${entry.is_dir ? 'text-sky-300 font-semibold' : 'text-slate-200'}`}>{entry.name}</span>
                  <span className="text-[10px] text-slate-500">{entry.is_dir ? 'Folder' : formatBytes(entry.size_bytes)}</span>
                </button>
                <div className="flex items-center justify-center gap-1 pt-1 border-t border-slate-800">
                  <button type="button" onClick={() => { setRenameTarget(entry); setRenameValue(entry.name); }} className="p-1 rounded hover:bg-slate-800 text-slate-400" title="Rename"><Edit3 className="w-3 h-3" /></button>
                  {!entry.is_dir && <button type="button" onClick={() => triggerDownload(entry.path, entry.name, entry.size_bytes)} className="p-1 rounded hover:bg-slate-800 text-emerald-400" title="Download"><Download className="w-3 h-3" /></button>}
                  <button
                    type="button"
                    onClick={() => {
                      if (confirm(`Delete ${entry.path}?`)) sendFsCommand(`Delete ${entry.name}`, 'storage_delete', { paths: [entry.path], use_root: useRootFs });
                    }}
                    className="p-1 rounded hover:bg-slate-800 text-red-400"
                    title="Delete"
                  >
                    <Trash2 className="w-3 h-3" />
                  </button>
                </div>
              </div>
            );
          })}
          {!loading && entries.length === 0 && (
            <div className="col-span-full p-8 text-center text-slate-500">Folder is empty.</div>
          )}
        </div>
      )}

      {/* Smart Lazy-Load Pagination Footer */}
      {hasMore && (
        <div className="flex items-center justify-center pt-1">
          <button
            type="button"
            disabled={loadingMore}
            onClick={() => fetchDirectory(currentPath, { offset: nextOffset, append: true })}
            className="px-4 py-2 rounded-lg bg-slate-800 hover:bg-sky-600 text-slate-200 hover:text-white font-medium transition flex items-center gap-2"
          >
            {loadingMore ? <RefreshCw className="w-3.5 h-3.5 animate-spin" /> : null}
            Load Next {Math.min(pageLimit, totalCount - entries.length)} Items ({totalCount - entries.length} remaining)
          </button>
        </div>
      )}

      {/* SMART PREVIEW & INLINE EDITOR MODAL */}
      {previewData && (
        <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-4" onClick={() => setPreviewData(null)}>
          <div className="w-full max-w-3xl max-h-[90vh] flex flex-col rounded-2xl bg-slate-950 border border-slate-700 overflow-hidden shadow-2xl" onClick={(e) => e.stopPropagation()}>
            <div className="px-5 py-3.5 border-b border-slate-800 flex items-center justify-between gap-2 bg-slate-900">
              <div className="flex items-center gap-2.5 min-w-0">
                {renderFileIcon(previewData, 'w-5 h-5')}
                <div className="min-w-0">
                  <div className="font-semibold text-sm text-white truncate">{previewData.name}</div>
                  <div className="text-[11px] text-slate-400 font-mono truncate">
                    {previewData.path} • Original: {formatBytes(previewData.original_size_bytes)}
                    {previewData.preview_bytes > 0 && previewData.original_size_bytes > previewData.preview_bytes && (
                      <span className="ml-2 text-emerald-400">
                        (Preview: {formatBytes(previewData.preview_bytes)} — {Math.max(1, Math.round((1 - previewData.preview_bytes / previewData.original_size_bytes) * 100))}% data saved!)
                      </span>
                    )}
                  </div>
                </div>
              </div>
              <button type="button" onClick={() => setPreviewData(null)} className="p-1.5 rounded-lg hover:bg-slate-800 text-slate-400"><X className="w-4 h-4" /></button>
            </div>

            <div className="p-5 overflow-y-auto flex-1 space-y-4">
              {previewLoading || previewData.loading ? (
                <div className="py-12 text-center text-sky-400 flex flex-col items-center gap-2">
                  <RefreshCw className="w-6 h-6 animate-spin" />
                  <span>Generating compressed low-data preview on device...</span>
                </div>
              ) : previewData.preview_type === 'image' && previewData.content_base64 ? (
                <div className="space-y-3 text-center">
                  <img
                    src={`data:image/jpeg;base64,${previewData.content_base64}`}
                    alt={previewData.name}
                    className="max-h-[58vh] mx-auto rounded-lg border border-slate-800 object-contain"
                  />
                  <div className="text-[11px] text-slate-400">
                    Original Resolution: {previewData.width}×{previewData.height} • Preview: {previewData.preview_width}×{previewData.preview_height}
                  </div>
                </div>
              ) : previewData.preview_type === 'video' ? (
                <div className="space-y-3 text-center">
                  {previewData.thumb_base64 ? (
                    <img
                      src={`data:image/jpeg;base64,${previewData.thumb_base64}`}
                      alt="Video thumbnail"
                      className="max-h-[50vh] mx-auto rounded-lg border border-slate-800"
                    />
                  ) : (
                    <Film className="w-16 h-16 mx-auto text-purple-400 opacity-60" />
                  )}
                  <div className="text-slate-300 text-xs">
                    Video • Duration: <strong>{formatDuration(previewData.duration_ms)}</strong> • {previewData.width}×{previewData.height} • Size: {formatBytes(previewData.original_size_bytes)}
                  </div>
                  <div className="text-[11px] text-emerald-400">Only a single keyframe was transferred to protect mobile data. Click Download below to fetch the video.</div>
                </div>
              ) : previewData.preview_type === 'audio' ? (
                <div className="space-y-3 text-center py-4">
                  <Music className="w-12 h-12 mx-auto text-pink-400" />
                  <div className="text-sm font-semibold text-white">{previewData.title || previewData.name}</div>
                  <div className="text-xs text-slate-400">
                    {previewData.artist ? `${previewData.artist} • ` : ''}Duration: {formatDuration(previewData.duration_ms)} • Size: {formatBytes(previewData.original_size_bytes)}
                  </div>
                  {previewData.audio_base64 ? (
                    <audio controls className="mx-auto mt-2" src={`data:${previewData.mime || 'audio/mpeg'};base64,${previewData.audio_base64}`} />
                  ) : (
                    <div className="text-[11px] text-amber-300">Audio exceeds 2 MB auto-preview cap (Data Saver). Click Download to listen.</div>
                  )}
                </div>
              ) : previewData.preview_type === 'apk' ? (
                <div className="p-4 rounded-xl bg-slate-900 border border-cyan-500/30 space-y-2 text-xs">
                  <div className="text-cyan-300 font-semibold text-sm flex items-center gap-2"><Package className="w-4 h-4" /> Android Package (APK) Manifest Preview</div>
                  <div className="grid grid-cols-2 gap-2 pt-1">
                    <div><span className="text-slate-400">App Name:</span> <strong className="text-white">{previewData.app_label}</strong></div>
                    <div><span className="text-slate-400">Package ID:</span> <code className="text-sky-300">{previewData.package_name}</code></div>
                    <div><span className="text-slate-400">Version:</span> <strong className="text-emerald-300">{previewData.version_name}</strong> (code {previewData.version_code})</div>
                    <div><span className="text-slate-400">APK Size:</span> {formatBytes(previewData.original_size_bytes)}</div>
                  </div>
                </div>
              ) : previewData.preview_type === 'archive' ? (
                <div className="space-y-2">
                  <div className="text-orange-300 font-semibold">Archive Contents ({previewData.archive_total_count} entries inspected on device — 0 bytes archive download!)</div>
                  <div className="max-h-72 overflow-y-auto divide-y divide-slate-800 border border-slate-800 rounded-lg bg-slate-900/70 font-mono text-[11px]">
                    {(previewData.archive_entries || []).map((ae: any, i: number) => (
                      <div key={i} className="px-3 py-1.5 flex items-center justify-between gap-2">
                        <span className="truncate text-slate-200">{ae.name}</span>
                        <span className="text-slate-400 shrink-0">{ae.is_dir ? 'DIR' : formatBytes(ae.size_bytes)}</span>
                      </div>
                    ))}
                  </div>
                </div>
              ) : previewData.preview_type === 'text' ? (
                <div className="space-y-2.5">
                  <div className="flex items-center justify-between">
                    <span className="text-[11px] text-slate-400">
                      {previewData.truncated ? 'Showing preview slice (file truncated to save data)' : 'Full text content loaded'}
                    </span>
                    {previewData.editable && !previewData.truncated && (
                      <button
                        type="button"
                        onClick={() => setIsEditingText((v) => !v)}
                        className="px-2.5 py-1 rounded bg-sky-600/20 border border-sky-500/40 text-sky-300 font-medium flex items-center gap-1"
                      >
                        <Edit3 className="w-3 h-3" /> {isEditingText ? 'View Mode' : 'Edit Inline'}
                      </button>
                    )}
                  </div>
                  {isEditingText ? (
                    <div className="space-y-2">
                      <textarea
                        rows={16}
                        value={editTextContent}
                        onChange={(e) => setEditTextContent(e.target.value)}
                        className="w-full p-3 rounded-lg bg-black/70 border border-sky-500/50 font-mono text-xs text-emerald-300"
                      />
                      <div className="flex justify-end gap-2">
                        <button type="button" onClick={() => setIsEditingText(false)} className="px-3 py-1.5 rounded bg-slate-800 text-slate-300">Cancel</button>
                        <button
                          type="button"
                          onClick={() => sendFsCommand(`Save ${previewData.name}`, 'storage_write_text', { path: previewData.path, content: editTextContent, use_root: useRootFs })}
                          className="px-3.5 py-1.5 rounded bg-emerald-600 hover:bg-emerald-500 text-white font-semibold flex items-center gap-1.5"
                        >
                          <Save className="w-3.5 h-3.5" /> Save to Device
                        </button>
                      </div>
                    </div>
                  ) : (
                    <pre className="p-3.5 rounded-lg bg-black/70 border border-slate-800 font-mono text-[11px] text-emerald-300 overflow-x-auto max-h-[55vh] whitespace-pre-wrap break-words">
                      {previewData.text_content}
                    </pre>
                  )}
                </div>
              ) : (
                <div className="py-8 text-center space-y-2 text-slate-300">
                  {renderFileIcon(previewData, 'w-12 h-12 mx-auto')}
                  <div className="font-semibold">{previewData.name}</div>
                  <div className="text-xs text-slate-400">MIME: {previewData.mime} • Size: {formatBytes(previewData.original_size_bytes)}</div>
                  <div className="text-[11px] text-slate-500">Binary/Document format — use Download below to open locally.</div>
                </div>
              )}
            </div>

            <div className="px-5 py-3 border-t border-slate-800 bg-slate-900 flex flex-wrap items-center justify-between gap-2">
              <div className="flex gap-2">
                {previewData.preview_type === 'image' && (
                  <button
                    type="button"
                    onClick={() => openPreview({ name: previewData.name, path: previewData.path, is_dir: false, size_bytes: previewData.original_size_bytes, modified_ms: 0, category: 'image' }, true)}
                    className="px-3 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-sky-300 font-medium"
                  >
                    Load HD Preview
                  </button>
                )}
              </div>
              <div className="flex gap-2">
                <button
                  type="button"
                  onClick={() => triggerDownload(previewData.path, previewData.name, previewData.original_size_bytes)}
                  className="px-3.5 py-1.5 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white font-semibold flex items-center gap-1.5"
                >
                  <Download className="w-3.5 h-3.5" /> Download ({formatBytes(previewData.original_size_bytes)})
                </button>
                <button type="button" onClick={() => setPreviewData(null)} className="px-3 py-1.5 rounded-lg bg-slate-800 text-slate-200">Close</button>
              </div>
            </div>
          </div>
        </div>
      )}

      {/* PROPERTIES / SHA-256 MODAL */}
      {infoData && (
        <div className="fixed inset-0 z-50 bg-black/75 flex items-center justify-center p-4" onClick={() => setInfoData(null)}>
          <div className="w-full max-w-lg rounded-2xl bg-slate-950 border border-slate-700 p-5 space-y-3" onClick={(e) => e.stopPropagation()}>
            <div className="flex items-center justify-between border-b border-slate-800 pb-2">
              <div className="font-semibold text-sm text-sky-300 flex items-center gap-2">{renderFileIcon(infoData)} File Properties</div>
              <button onClick={() => setInfoData(null)} className="p-1 hover:bg-slate-800 rounded"><X className="w-4 h-4" /></button>
            </div>
            <div className="space-y-1.5 text-xs">
              <div><span className="text-slate-400">Name:</span> <strong className="text-white">{infoData.name}</strong></div>
              <div className="break-all"><span className="text-slate-400">Path:</span> <code className="text-amber-300">{infoData.path}</code></div>
              <div><span className="text-slate-400">Type / MIME:</span> {infoData.category} ({infoData.mime})</div>
              <div><span className="text-slate-400">Size:</span> <strong>{formatBytes(infoData.size_bytes)}</strong> ({infoData.size_bytes?.toLocaleString()} bytes)</div>
              {infoData.is_dir && <div><span className="text-slate-400">Contents:</span> {infoData.recursive_items} items{infoData.recursive_truncated ? '+' : ''}</div>}
              <div><span className="text-slate-400">Modified:</span> {infoData.modified_ms ? new Date(infoData.modified_ms).toLocaleString() : 'Unknown'}</div>
              <div><span className="text-slate-400">Permissions:</span> Read={infoData.readable ? 'Yes' : 'No'} • Write={infoData.writable ? 'Yes' : 'No'}</div>
              {infoData.sha256 && (
                <div className="pt-1">
                  <div className="text-slate-400">SHA-256 Checksum:</div>
                  <code className="block p-2 mt-1 rounded bg-slate-900 border border-slate-800 font-mono text-[10px] text-emerald-300 break-all">{infoData.sha256}</code>
                </div>
              )}
            </div>
          </div>
        </div>
      )}

      {/* NEW FOLDER MODAL */}
      {newFolderOpen && (
        <div className="fixed inset-0 z-50 bg-black/75 flex items-center justify-center p-4" onClick={() => setNewFolderOpen(false)}>
          <form
            onSubmit={(e) => {
              e.preventDefault();
              if (!newFolderName.trim()) return;
              sendFsCommand('Create Folder', 'storage_mkdir', { path: currentPath, name: newFolderName.trim(), use_root: useRootFs });
              setNewFolderOpen(false);
            }}
            className="w-full max-w-md rounded-2xl bg-slate-950 border border-slate-700 p-5 space-y-3"
            onClick={(e) => e.stopPropagation()}
          >
            <h4 className="font-semibold text-sm text-emerald-300 flex items-center gap-2"><FolderPlus className="w-4 h-4" /> Create New Folder</h4>
            <div className="text-[11px] text-slate-400 font-mono truncate">In: {currentPath}</div>
            <input autoFocus required value={newFolderName} onChange={(e) => setNewFolderName(e.target.value)} placeholder="Folder name..." className="w-full px-3 py-2 rounded-lg bg-slate-900 border border-slate-700 text-xs" />
            <div className="flex justify-end gap-2">
              <button type="button" onClick={() => setNewFolderOpen(false)} className="px-3 py-1.5 rounded-lg bg-slate-800 text-slate-300">Cancel</button>
              <button type="submit" className="px-4 py-1.5 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white font-semibold">Create</button>
            </div>
          </form>
        </div>
      )}

      {/* NEW TEXT FILE MODAL */}
      {newFileOpen && (
        <div className="fixed inset-0 z-50 bg-black/75 flex items-center justify-center p-4" onClick={() => setNewFileOpen(false)}>
          <form
            onSubmit={(e) => {
              e.preventDefault();
              const clean = newFileName.trim().replace(/[\\/]/g, '_');
              if (!clean) return;
              const target = `${currentPath.replace(/\/+$/, '')}/${clean}`;
              sendFsCommand(`Create ${clean}`, 'storage_write_text', { path: target, content: newFileContent, use_root: useRootFs });
              setNewFileOpen(false);
            }}
            className="w-full max-w-lg rounded-2xl bg-slate-950 border border-slate-700 p-5 space-y-3"
            onClick={(e) => e.stopPropagation()}
          >
            <h4 className="font-semibold text-sm text-sky-300 flex items-center gap-2"><FilePlus className="w-4 h-4" /> Create New Text / Config File</h4>
            <input autoFocus required value={newFileName} onChange={(e) => setNewFileName(e.target.value)} placeholder="Filename (e.g. notes.txt, config.json)" className="w-full px-3 py-2 rounded-lg bg-slate-900 border border-slate-700 text-xs" />
            <textarea rows={8} value={newFileContent} onChange={(e) => setNewFileContent(e.target.value)} placeholder="File contents..." className="w-full px-3 py-2 rounded-lg bg-slate-900 border border-slate-700 font-mono text-xs text-emerald-300" />
            <div className="flex justify-end gap-2">
              <button type="button" onClick={() => setNewFileOpen(false)} className="px-3 py-1.5 rounded-lg bg-slate-800 text-slate-300">Cancel</button>
              <button type="submit" className="px-4 py-1.5 rounded-lg bg-sky-600 hover:bg-sky-500 text-white font-semibold">Create &amp; Save</button>
            </div>
          </form>
        </div>
      )}

      {/* RENAME MODAL */}
      {renameTarget && (
        <div className="fixed inset-0 z-50 bg-black/75 flex items-center justify-center p-4" onClick={() => setRenameTarget(null)}>
          <form
            onSubmit={(e) => {
              e.preventDefault();
              if (!renameValue.trim() || renameValue.trim() === renameTarget.name) return;
              sendFsCommand(`Rename ${renameTarget.name}`, 'storage_rename', { path: renameTarget.path, new_name: renameValue.trim(), use_root: useRootFs });
              setRenameTarget(null);
            }}
            className="w-full max-w-md rounded-2xl bg-slate-950 border border-slate-700 p-5 space-y-3"
            onClick={(e) => e.stopPropagation()}
          >
            <h4 className="font-semibold text-sm text-amber-300 flex items-center gap-2"><Edit3 className="w-4 h-4" /> Rename {renameTarget.is_dir ? 'Folder' : 'File'}</h4>
            <input autoFocus required value={renameValue} onChange={(e) => setRenameValue(e.target.value)} className="w-full px-3 py-2 rounded-lg bg-slate-900 border border-slate-700 text-xs" />
            <div className="flex justify-end gap-2">
              <button type="button" onClick={() => setRenameTarget(null)} className="px-3 py-1.5 rounded-lg bg-slate-800 text-slate-300">Cancel</button>
              <button type="submit" className="px-4 py-1.5 rounded-lg bg-amber-600 hover:bg-amber-500 text-white font-semibold flex items-center gap-1"><Check className="w-3.5 h-3.5" /> Rename</button>
            </div>
          </form>
        </div>
      )}
    </div>
  );
};
