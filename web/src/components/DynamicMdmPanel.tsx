import React, { useEffect, useMemo, useState } from 'react';
import {
  Shield, Terminal, Search, RefreshCw, AlertTriangle, CheckCircle2, Lock, Unlock,
  DownloadCloud, KeyRound, Mail, Flame, Wrench,
} from 'lucide-react';
import { apiFetch } from '../api/client';
import { PasswordInput } from './PasswordInput';
import type { Device } from '../types/aegis';

export interface DynamicControlField {
  name: string;
  label: string;
  type: 'text' | 'number' | 'boolean' | 'select' | 'password' | 'textarea';
  placeholder?: string;
  default?: any;
  options?: string[];
}

export interface DynamicControlItem {
  id: string;
  category: string;
  label: string;
  description: string;
  kind: 'toggle' | 'action' | 'form';
  min_sdk?: number;
  supported: boolean;
  current_value?: boolean;
  current_summary?: string;
  risk: 'normal' | 'sensitive' | 'destructive';
  requires_otp?: boolean;
  params?: Record<string, any>;
  fields?: DynamicControlField[];
}

interface DynamicMdmPanelProps {
  device: Device;
  isRootedDevice: boolean;
  dpmCatalog: { sdk_int?: number; android_release?: string; is_device_owner?: boolean; controls?: DynamicControlItem[] } | null;
  rootCatalog: { root_status?: string; su_available?: boolean; controls?: DynamicControlItem[] } | null;
  latestRelease: any;
  busyAction: string | null;
  onRefreshDpm: () => void;
  onRefreshRoot: () => void;
  onCheckUpdate: () => void;
  onSelfUpdate: (apkUrl?: string) => void;
  onExecuteCommand: (
    label: string,
    type: string,
    payload: Record<string, any>,
    requiresRoot?: boolean,
    structuredTrack?: boolean,
    confirmAuth?: { confirm_phrase: string; confirm_password: string; otp_code?: string }
  ) => Promise<void>;
}

const DPM_CATEGORIES: { id: string; label: string }[] = [
  { id: 'all', label: 'All Controls' },
  { id: 'anti_tamper', label: 'Anti-Theft Fortress' },
  { id: 'user_restrictions', label: 'User Restrictions (43)' },
  { id: 'hardware_privacy', label: 'Hardware & Privacy' },
  { id: 'password_keyguard', label: 'Password & Keyguard' },
  { id: 'apps_kiosk', label: 'Apps, Kiosk & Silent APK' },
  { id: 'network_certs', label: 'Network, VPN, Wi-Fi & Certs' },
  { id: 'branding_settings', label: 'Branding & Settings' },
  { id: 'audit_logging', label: 'OS Security/Net Logs' },
  { id: 'multi_user', label: 'Multi-User' },
  { id: 'destructive', label: 'Destructive / Wipe' },
];

export const DynamicMdmPanel: React.FC<DynamicMdmPanelProps> = ({
  device,
  isRootedDevice,
  dpmCatalog,
  rootCatalog,
  latestRelease,
  busyAction,
  onRefreshDpm,
  onRefreshRoot,
  onCheckUpdate,
  onSelfUpdate,
  onExecuteCommand,
}) => {
  const [subMode, setSubMode] = useState<'dpm' | 'root'>('dpm');
  const [dpmCat, setDpmCat] = useState('all');
  const [search, setSearch] = useState('');
  const [formValues, setFormValues] = useState<Record<string, Record<string, any>>>({});
  const [optimisticToggles, setOptimisticToggles] = useState<Record<string, boolean>>({});

  useEffect(() => {
    setOptimisticToggles({});
  }, [dpmCatalog]);

  // Multi-factor Destructive Confirmation Modal state
  const [pendingDanger, setPendingDanger] = useState<{
    kind: 'dpm' | 'root';
    item: DynamicControlItem;
    params: Record<string, any>;
    actionKey: string;
    expectedPhrase: string;
  } | null>(null);
  const [confirmPhrase, setConfirmPhrase] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [otpCode, setOtpCode] = useState('');
  const [otpSentMsg, setOtpSentMsg] = useState('');
  const [smtpRequired, setSmtpRequired] = useState<boolean | null>(null);
  const [modalError, setModalError] = useState('');
  const [modalBusy, setModalBusy] = useState(false);

  const getFieldVal = (itemId: string, field: DynamicControlField) => {
    const map = formValues[itemId];
    if (map && Object.prototype.hasOwnProperty.call(map, field.name)) {
      return map[field.name];
    }
    if (field.type === 'boolean') return !!field.default;
    return field.default ?? '';
  };

  const setFieldVal = (itemId: string, fieldName: string, val: any) => {
    setFormValues((prev) => ({
      ...prev,
      [itemId]: { ...(prev[itemId] || {}), [fieldName]: val },
    }));
  };

  const collectFormParams = (item: DynamicControlItem) => {
    const out: Record<string, any> = { ...(item.params || {}) };
    (item.fields || []).forEach((f) => {
      const v = getFieldVal(item.id, f);
      out[f.name] = f.type === 'number' ? Number(v) : v;
    });
    return out;
  };

  const triggerItem = async (kind: 'dpm' | 'root', item: DynamicControlItem, overrideParams?: Record<string, any>) => {
    const params = overrideParams ?? collectFormParams(item);
    if (item.risk === 'destructive' || item.requires_otp) {
      const actionKey = `${kind}:${item.id}`;
      setPendingDanger({
        kind,
        item,
        params,
        actionKey,
        expectedPhrase: `CONFIRM ${item.id.toUpperCase()}`,
      });
      setConfirmPhrase('');
      setConfirmPassword('');
      setOtpCode('');
      setOtpSentMsg('');
      setSmtpRequired(null);
      setModalError('');
      return;
    }
    if (item.risk === 'sensitive') {
      const isTurningOff = item.kind === 'toggle' && params.enabled === false;
      if (!isTurningOff) {
        if (!confirm(`Confirm sensitive action on ${device.name}:\n\n${item.label}\n${item.description}`)) return;
      }
    }
    if (kind === 'dpm') {
      if (item.kind === 'toggle' && typeof params.enabled === 'boolean') {
        setOptimisticToggles((prev) => ({ ...prev, [item.id]: !!params.enabled }));
      }
      await onExecuteCommand(`DPM: ${item.label}${item.kind === 'toggle' ? (params.enabled ? ' (ON)' : ' (OFF)') : ''}`, 'dpm_execute', { method: item.id, params }, false, true);
      setTimeout(onRefreshDpm, 1400);
    } else {
      await onExecuteCommand(`Root: ${item.label}`, 'root_execute', { action: item.id, params }, true, false);
    }
  };

  const requestDangerOtp = async () => {
    if (!pendingDanger) return;
    setModalError('');
    setModalBusy(true);
    try {
      const res = await apiFetch<{ sent: boolean; smtp_configured: boolean; message: string }>('/api/v1/auth/action-otp', {
        method: 'POST',
        body: JSON.stringify({ device_id: device.id, action: pendingDanger.actionKey }),
      });
      setSmtpRequired(!!res.smtp_configured);
      setOtpSentMsg(res.message);
    } catch (e: any) {
      setModalError(e.message || 'Failed to send verification OTP');
    } finally {
      setModalBusy(false);
    }
  };

  const executePendingDanger = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!pendingDanger) return;
    setModalError('');
    if (confirmPhrase.trim().toUpperCase() !== pendingDanger.expectedPhrase) {
      setModalError(`Type exact confirmation phrase: ${pendingDanger.expectedPhrase}`);
      return;
    }
    if (!confirmPassword) {
      setModalError('Enter your administrator account password.');
      return;
    }
    if (smtpRequired && otpCode.trim().length < 6) {
      setModalError('Enter the 6-digit OTP code sent to your email.');
      return;
    }
    setModalBusy(true);
    try {
      const { kind, item, params } = pendingDanger;
      if (kind === 'dpm') {
        await onExecuteCommand(
          `DPM DESTRUCTIVE: ${item.label}`,
          'dpm_execute',
          { method: item.id, params },
          false,
          false,
          { confirm_phrase: confirmPhrase.trim(), confirm_password: confirmPassword, otp_code: otpCode.trim() }
        );
      } else {
        await onExecuteCommand(
          `ROOT DESTRUCTIVE: ${item.label}`,
          'root_execute',
          { action: item.id, params },
          true,
          false,
          { confirm_phrase: confirmPhrase.trim(), confirm_password: confirmPassword, otp_code: otpCode.trim() }
        );
      }
      setPendingDanger(null);
      if (kind === 'dpm') setTimeout(onRefreshDpm, 1200);
    } catch (err: any) {
      setModalError(err.message || 'Authorization failed');
    } finally {
      setModalBusy(false);
    }
  };

  const filteredDpm = useMemo(() => {
    const list = dpmCatalog?.controls || [];
    const q = search.trim().toLowerCase();
    return list.filter((item) => {
      if (dpmCat !== 'all' && item.category !== dpmCat) return false;
      if (q && !item.label.toLowerCase().includes(q) && !item.description.toLowerCase().includes(q) && !item.id.toLowerCase().includes(q)) return false;
      return true;
    });
  }, [dpmCatalog, dpmCat, search]);

  const filteredRoot = useMemo(() => {
    const list = rootCatalog?.controls || [];
    const q = search.trim().toLowerCase();
    return list.filter((item) => !q || item.label.toLowerCase().includes(q) || item.description.toLowerCase().includes(q) || item.id.toLowerCase().includes(q));
  }, [rootCatalog, search]);

  const currentVer = device.app_version || '0.0.0';
  const latestVer = latestRelease?.version || '';
  const updateAvailable = latestVer && latestVer !== currentVer;

  return (
    <div className="space-y-5">
      {/* GitHub Self-Update Card */}
      <div className="p-4 rounded-xl bg-slate-950 border border-sky-500/30 flex flex-wrap items-center justify-between gap-3 text-xs">
        <div className="flex items-center gap-3">
          <div className="p-2 rounded-lg bg-sky-500/15 text-sky-400"><DownloadCloud className="w-5 h-5" /></div>
          <div>
            <div className="font-semibold text-slate-100">
              GitHub OTA Self-Update Engine
              {updateAvailable && <span className="ml-2 px-2 py-0.5 rounded-full bg-emerald-500/20 text-emerald-300 text-[10px]">NEW v{latestVer}</span>}
            </div>
            <div className="text-slate-400 mt-0.5">
              Installed on device: <span className="font-mono text-sky-300">v{currentVer}</span>
              {latestVer ? <> • Latest GitHub Release: <span className="font-mono text-emerald-300">v{latestVer}</span></> : ' • Click Check to query GitHub Releases'}
              {' '}• Silent in-place upgrade (zero account removal on Device Owner / Root)
            </div>
          </div>
        </div>
        <div className="flex flex-wrap gap-2">
          <button disabled={busyAction !== null} onClick={onCheckUpdate} className="px-3 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200 font-medium flex items-center gap-1.5">
            <RefreshCw className="w-3.5 h-3.5" /> Check GitHub
          </button>
          <button
            disabled={busyAction !== null}
            onClick={() => onSelfUpdate(latestRelease?.client_apk_url)}
            className="px-3.5 py-1.5 rounded-lg bg-sky-600 hover:bg-sky-500 text-white font-semibold flex items-center gap-1.5"
          >
            <DownloadCloud className="w-3.5 h-3.5" /> Push Silent Self-Update
          </button>
        </div>
      </div>

      {/* Mode Switcher: Dynamic Enterprise DPM vs Dynamic Root Hardening */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex gap-2">
          <button
            type="button"
            onClick={() => setSubMode('dpm')}
            className={`px-3.5 py-2 rounded-xl text-xs font-semibold flex items-center gap-2 transition ${
              subMode === 'dpm' ? 'bg-emerald-600 text-white shadow-sm' : 'bg-slate-900 border border-slate-800 text-slate-400 hover:text-white'
            }`}
          >
            <Shield className="w-4 h-4" /> Dynamic Device Owner DPM ({dpmCatalog?.controls?.length ?? 0})
          </button>
          <button
            type="button"
            onClick={() => setSubMode('root')}
            className={`px-3.5 py-2 rounded-xl text-xs font-semibold flex items-center gap-2 transition ${
              subMode === 'root' ? 'bg-amber-600 text-white shadow-sm' : 'bg-slate-900 border border-slate-800 text-slate-400 hover:text-white'
            }`}
          >
            <Terminal className="w-4 h-4" /> Root Power &amp; Hardening ({rootCatalog?.controls?.length ?? 0})
          </button>
        </div>

        <div className="flex items-center gap-2">
          <div className="relative">
            <Search className="w-3.5 h-3.5 text-slate-400 absolute left-2.5 top-2.5" />
            <input
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              placeholder="Search DPM / Root controls..."
              className="pl-8 pr-3 py-1.5 rounded-lg bg-slate-950 border border-slate-700 text-xs w-56"
            />
          </div>
          <button
            type="button"
            disabled={busyAction !== null}
            onClick={subMode === 'dpm' ? onRefreshDpm : onRefreshRoot}
            className="px-3 py-1.5 rounded-lg bg-sky-600 hover:bg-sky-500 text-white text-xs font-medium flex items-center gap-1.5"
          >
            <RefreshCw className="w-3.5 h-3.5" /> Fetch Live Capabilities
          </button>
        </div>
      </div>

      {/* DYNAMIC DEVICE OWNER DPM PANEL */}
      {subMode === 'dpm' && (
        <div className="space-y-4">
          {!device.device_owner && (
            <div className="p-3.5 rounded-xl bg-amber-500/10 border border-amber-500/40 text-amber-300 text-xs">
              <strong>Device Owner Not Active:</strong> Provision this phone with <code>adb shell dpm set-device-owner site.tslweb.aegis.client/.admin.AegisDeviceAdminReceiver</code> to unlock all 80+ enterprise DPM policies &amp; hardware toggle locks.
            </div>
          )}

          {/* Emergency 1-Click UI & Policy Recovery Bar (works immediately on all client versions) */}
          {device.device_owner && (
            <div className="p-3 rounded-xl bg-sky-950/30 border border-sky-500/35 flex flex-wrap items-center justify-between gap-2 text-xs">
              <div className="text-sky-200 font-medium flex items-center gap-1.5">
                <Unlock className="w-3.5 h-3.5 text-sky-400" /> Quick Recovery (Always Reversible):
              </div>
              <div className="flex flex-wrap gap-2">
                <button
                  type="button"
                  disabled={busyAction !== null}
                  onClick={async () => {
                    setOptimisticToggles((p) => ({ ...p, setStatusBarDisabled: false }));
                    await onExecuteCommand('Restore Status Bar & Quick Settings', 'dpm_execute', { method: 'setStatusBarDisabled', params: { enabled: false, value: false } }, false, true);
                  }}
                  className="px-2.5 py-1 rounded-lg bg-sky-600 hover:bg-sky-500 text-white font-semibold"
                >
                  Restore Status Bar &amp; Quick Settings
                </button>
                <button
                  type="button"
                  disabled={busyAction !== null}
                  onClick={async () => {
                    setOptimisticToggles((p) => ({ ...p, setKeyguardDisabled: false }));
                    await onExecuteCommand('Re-Enable Lockscreen Keyguard', 'dpm_execute', { method: 'setKeyguardDisabled', params: { enabled: false, value: false } }, false, true);
                  }}
                  className="px-2.5 py-1 rounded-lg bg-slate-800 hover:bg-slate-700 border border-slate-600 text-slate-200 font-medium"
                >
                  Re-Enable Keyguard
                </button>
                <button
                  type="button"
                  disabled={busyAction !== null}
                  onClick={async () => {
                    setOptimisticToggles((p) => ({
                      ...p,
                      'restriction:no_modify_accounts': false,
                      'restriction:no_config_credentials': false,
                      setGoogleAccountManagementDisabled: false,
                    }));
                    await onExecuteCommand('Unlock Account Changes (DISALLOW_MODIFY_ACCOUNTS)', 'dpm_execute', { method: 'restriction:no_modify_accounts', params: { restriction: 'no_modify_accounts', enabled: false } }, false, false);
                    await onExecuteCommand('Unlock Google Account Policy (com.google)', 'dpm_execute', { method: 'setAccountManagementDisabled', params: { account_type: 'com.google', disabled: false } }, false, false);
                    await onExecuteCommand('Unlock Credentials Policy', 'dpm_execute', { method: 'restriction:no_config_credentials', params: { restriction: 'no_config_credentials', enabled: false } }, false, true);
                  }}
                  className="px-2.5 py-1 rounded-lg bg-amber-600 hover:bg-amber-500 text-white font-semibold"
                >
                  Allow Gmail / Google Sign-In
                </button>
                <button
                  type="button"
                  disabled={busyAction !== null}
                  onClick={async () => {
                    setOptimisticToggles((p) => ({ ...p, setStatusBarDisabled: false, setKeyguardDisabled: false, setCameraDisabled: false, setScreenCaptureDisabled: false }));
                    await onExecuteCommand('Unlock All UI Locks', 'dpm_execute', { method: 'restoreUiAndRestrictions', params: { clear_restrictions: false } }, false, true);
                  }}
                  className="px-2.5 py-1 rounded-lg bg-emerald-700 hover:bg-emerald-600 text-white font-medium"
                >
                  Restore All UI Locks
                </button>
              </div>
            </div>
          )}

          {/* Category Filter Chips */}
          <div className="flex flex-wrap gap-1.5">
            {DPM_CATEGORIES.map((c) => (
              <button
                key={c.id}
                type="button"
                onClick={() => setDpmCat(c.id)}
                className={`px-2.5 py-1 rounded-lg text-[11px] font-medium transition ${
                  dpmCat === c.id
                    ? c.id === 'destructive'
                      ? 'bg-red-600 text-white'
                      : 'bg-emerald-600 text-white'
                    : 'bg-slate-900 border border-slate-800 text-slate-400 hover:text-slate-200'
                }`}
              >
                {c.label}
              </button>
            ))}
          </div>

          {!dpmCatalog ? (
            <div className="p-8 rounded-xl bg-slate-950 border border-slate-800 text-center space-y-3">
              <Shield className="w-8 h-8 mx-auto text-emerald-400 opacity-70" />
              <div className="text-sm font-medium text-slate-200">Dynamic Device Owner Capability Engine Ready</div>
              <p className="text-xs text-slate-400 max-w-md mx-auto">
                Click <strong>Fetch Live Capabilities</strong> to dynamically query this device's exact Android API level, live UserRestrictions, password rules, kiosk/app policies, FRP, and hardware locks directly from the client.
              </p>
              <button onClick={onRefreshDpm} className="px-4 py-2 rounded-lg bg-emerald-600 hover:bg-emerald-500 text-white text-xs font-semibold">
                Fetch Live DPM Catalog From Device
              </button>
            </div>
          ) : (
            <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
              {filteredDpm.map((item) => (
                <div
                  key={item.id}
                  className={`p-4 rounded-xl border space-y-2.5 text-xs ${
                    item.risk === 'destructive'
                      ? 'bg-red-950/20 border-red-500/40'
                      : item.risk === 'sensitive'
                        ? 'bg-slate-950 border-amber-500/35'
                        : 'bg-slate-950 border-slate-800'
                  } ${!item.supported ? 'opacity-50' : ''}`}
                >
                  <div className="flex items-start justify-between gap-2">
                    <div>
                      <div className="font-semibold text-slate-100 flex flex-wrap items-center gap-1.5">
                        {item.risk === 'destructive' && <Flame className="w-3.5 h-3.5 text-red-400 shrink-0" />}
                        {item.label}
                        {item.min_sdk && <span className="px-1.5 py-0.5 rounded bg-slate-800 text-[9px] font-mono text-slate-400">API {item.min_sdk}+</span>}
                        {item.requires_otp && <span className="px-1.5 py-0.5 rounded bg-red-500/20 text-red-300 text-[9px] font-bold">OTP + PASS</span>}
                      </div>
                      <p className="text-[11px] text-slate-400 mt-0.5">{item.description}</p>
                      {item.current_summary && <div className="text-[10px] font-mono text-sky-400 mt-1">Current: {item.current_summary}</div>}
                    </div>

                    {item.kind === 'toggle' && (() => {
                      const effectiveVal = Object.prototype.hasOwnProperty.call(optimisticToggles, item.id)
                        ? optimisticToggles[item.id]
                        : !!item.current_value;
                      return (
                        <div className="inline-flex rounded-lg overflow-hidden border border-slate-700 shrink-0">
                          <button
                            type="button"
                            disabled={!item.supported || busyAction !== null}
                            onClick={() => triggerItem('dpm', item, { ...(item.params || {}), enabled: true, value: true })}
                            title="Explicitly turn ON / Enable policy"
                            className={`px-2.5 py-1.5 font-semibold flex items-center gap-1 transition ${
                              effectiveVal
                                ? 'bg-emerald-600 text-white'
                                : 'bg-slate-900 text-slate-400 hover:bg-slate-800 hover:text-slate-200'
                            }`}
                          >
                            <Lock className="w-3 h-3" /> ON
                          </button>
                          <button
                            type="button"
                            disabled={!item.supported || busyAction !== null}
                            onClick={() => triggerItem('dpm', item, { ...(item.params || {}), enabled: false, value: false })}
                            title="Explicitly turn OFF / Restore default"
                            className={`px-2.5 py-1.5 font-semibold flex items-center gap-1 border-l border-slate-700 transition ${
                              !effectiveVal
                                ? 'bg-slate-700 text-white'
                                : 'bg-slate-900 text-slate-400 hover:bg-red-950/60 hover:text-red-200'
                            }`}
                          >
                            <Unlock className="w-3 h-3" /> OFF
                          </button>
                        </div>
                      );
                    })()}

                    {item.kind === 'action' && (
                      <button
                        type="button"
                        disabled={!item.supported || busyAction !== null}
                        onClick={() => triggerItem('dpm', item)}
                        className={`px-3 py-1.5 rounded-lg font-semibold shrink-0 ${
                          item.risk === 'destructive'
                            ? 'bg-red-600 hover:bg-red-500 text-white'
                            : 'bg-emerald-600 hover:bg-emerald-500 text-white'
                        }`}
                      >
                        Execute
                      </button>
                    )}
                  </div>

                  {item.kind === 'form' && item.fields && item.fields.length > 0 && (
                    <div className="space-y-2 pt-2 border-t border-slate-800/80">
                      <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                        {item.fields.map((f) => (
                          <div key={f.name} className={f.type === 'textarea' ? 'sm:col-span-2' : ''}>
                            <label className="text-[10px] text-slate-400 block mb-0.5">{f.label}</label>
                            {f.type === 'boolean' ? (
                              <label className="inline-flex items-center gap-2 text-slate-200 cursor-pointer py-1">
                                <input
                                  type="checkbox"
                                  checked={!!getFieldVal(item.id, f)}
                                  onChange={(e) => setFieldVal(item.id, f.name, e.target.checked)}
                                  className="accent-emerald-500"
                                />
                                <span>{getFieldVal(item.id, f) ? 'Enabled' : 'Disabled'}</span>
                              </label>
                            ) : f.type === 'select' ? (
                              <select
                                value={String(getFieldVal(item.id, f))}
                                onChange={(e) => setFieldVal(item.id, f.name, e.target.value)}
                                className="w-full px-2 py-1.5 rounded bg-slate-900 border border-slate-700 text-xs"
                              >
                                {(f.options || []).map((opt) => (
                                  <option key={opt} value={opt}>{opt}</option>
                                ))}
                              </select>
                            ) : f.type === 'password' ? (
                              <PasswordInput
                                value={String(getFieldVal(item.id, f))}
                                onChange={(e) => setFieldVal(item.id, f.name, e.target.value)}
                                placeholder={f.placeholder}
                                className="w-full px-2.5 py-1.5 rounded bg-slate-900 border border-slate-700 text-xs"
                              />
                            ) : f.type === 'textarea' ? (
                              <textarea
                                rows={2}
                                value={String(getFieldVal(item.id, f))}
                                onChange={(e) => setFieldVal(item.id, f.name, e.target.value)}
                                placeholder={f.placeholder}
                                className="w-full px-2.5 py-1.5 rounded bg-slate-900 border border-slate-700 text-xs"
                              />
                            ) : (
                              <input
                                type={f.type === 'number' ? 'number' : 'text'}
                                value={String(getFieldVal(item.id, f))}
                                onChange={(e) => setFieldVal(item.id, f.name, e.target.value)}
                                placeholder={f.placeholder}
                                className="w-full px-2.5 py-1.5 rounded bg-slate-900 border border-slate-700 text-xs"
                              />
                            )}
                          </div>
                        ))}
                      </div>
                      <button
                        type="button"
                        disabled={!item.supported || busyAction !== null}
                        onClick={() => triggerItem('dpm', item)}
                        className={`px-3 py-1.5 rounded-lg font-semibold ${
                          item.risk === 'destructive'
                            ? 'bg-red-600 hover:bg-red-500 text-white'
                            : 'bg-sky-600 hover:bg-sky-500 text-white'
                        }`}
                      >
                        Apply {item.label}
                      </button>
                    </div>
                  )}
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {/* DYNAMIC ROOT POWER & HARDENING PANEL */}
      {subMode === 'root' && (
        <div className="space-y-4">
          {!isRootedDevice ? (
            <div className="p-5 rounded-xl bg-slate-950 border border-slate-800 text-xs text-slate-400">
              <strong className="text-amber-300">Root-Only Capabilities Disabled:</strong> This device is currently <code>{device.root_status}</code>. Use the Device Owner DPM panel above for unrooted enterprise controls.
            </div>
          ) : !rootCatalog ? (
            <div className="p-8 rounded-xl bg-slate-950 border border-amber-500/30 text-center space-y-3">
              <Wrench className="w-8 h-8 mx-auto text-amber-400 opacity-80" />
              <div className="text-sm font-medium text-slate-200">Rooted Device Power &amp; Hardening Suite Ready</div>
              <p className="text-xs text-slate-400 max-w-md mx-auto">
                Click <strong>Fetch Live Capabilities</strong> to load iptables Lost-Mode Firewall Lockdown, Radio Recovery Boost, Doze/OOM Persistence, Kernel/SELinux/Magisk Audit, Package Freeze/AppOps, and Power Controls.
              </p>
              <button onClick={onRefreshRoot} className="px-4 py-2 rounded-lg bg-amber-600 hover:bg-amber-500 text-white text-xs font-semibold">
                Fetch Root Power Catalog
              </button>
            </div>
          ) : (
            <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
              {filteredRoot.map((item) => (
                <div
                  key={item.id}
                  className={`p-4 rounded-xl border space-y-2.5 text-xs ${
                    item.risk === 'destructive'
                      ? 'bg-red-950/20 border-red-500/40'
                      : 'bg-slate-950 border-amber-500/30'
                  }`}
                >
                  <div className="flex items-start justify-between gap-2">
                    <div>
                      <div className="font-semibold text-amber-200 flex items-center gap-1.5">
                        {item.risk === 'destructive' && <Flame className="w-3.5 h-3.5 text-red-400" />}
                        {item.label}
                        {item.requires_otp && <span className="px-1.5 py-0.5 rounded bg-red-500/20 text-red-300 text-[9px] font-bold">OTP + PASS</span>}
                      </div>
                      <p className="text-[11px] text-slate-400 mt-0.5">{item.description}</p>
                    </div>
                    {item.kind === 'action' && (
                      <button
                        type="button"
                        disabled={busyAction !== null}
                        onClick={() => triggerItem('root', item)}
                        className={`px-3 py-1.5 rounded-lg font-semibold shrink-0 ${
                          item.risk === 'destructive' ? 'bg-red-600 hover:bg-red-500 text-white' : 'bg-amber-600 hover:bg-amber-500 text-white'
                        }`}
                      >
                        Run
                      </button>
                    )}
                  </div>
                  {item.kind === 'form' && item.fields && item.fields.length > 0 && (
                    <div className="space-y-2 pt-2 border-t border-slate-800/80">
                      <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                        {item.fields.map((f) => (
                          <div key={f.name}>
                            <label className="text-[10px] text-slate-400 block mb-0.5">{f.label}</label>
                            {f.type === 'boolean' ? (
                              <label className="inline-flex items-center gap-2 text-slate-200 cursor-pointer py-1">
                                <input type="checkbox" checked={!!getFieldVal(item.id, f)} onChange={(e) => setFieldVal(item.id, f.name, e.target.checked)} className="accent-amber-500" />
                                <span>{getFieldVal(item.id, f) ? 'ON' : 'OFF'}</span>
                              </label>
                            ) : f.type === 'select' ? (
                              <select value={String(getFieldVal(item.id, f))} onChange={(e) => setFieldVal(item.id, f.name, e.target.value)} className="w-full px-2 py-1.5 rounded bg-slate-900 border border-slate-700 text-xs">
                                {(f.options || []).map((opt) => <option key={opt} value={opt}>{opt}</option>)}
                              </select>
                            ) : (
                              <input
                                type={f.type === 'number' ? 'number' : 'text'}
                                value={String(getFieldVal(item.id, f))}
                                onChange={(e) => setFieldVal(item.id, f.name, e.target.value)}
                                placeholder={f.placeholder}
                                className="w-full px-2.5 py-1.5 rounded bg-slate-900 border border-slate-700 text-xs"
                              />
                            )}
                          </div>
                        ))}
                      </div>
                      <button
                        type="button"
                        disabled={busyAction !== null}
                        onClick={() => triggerItem('root', item)}
                        className={`px-3 py-1.5 rounded-lg font-semibold ${
                          item.risk === 'destructive' ? 'bg-red-600 hover:bg-red-500 text-white' : 'bg-amber-600 hover:bg-amber-500 text-white'
                        }`}
                      >
                        Execute {item.label}
                      </button>
                    </div>
                  )}
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {/* MULTI-FACTOR DESTRUCTIVE CONFIRMATION & SMTP OTP MODAL */}
      {pendingDanger && (
        <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-4">
          <form
            onSubmit={executePendingDanger}
            className="w-full max-w-lg rounded-2xl bg-slate-950 border-2 border-red-500/70 p-6 space-y-4 shadow-2xl text-xs"
          >
            <div className="flex items-start gap-3">
              <div className="p-2.5 rounded-xl bg-red-500/20 text-red-400 shrink-0"><AlertTriangle className="w-6 h-6" /></div>
              <div>
                <h3 className="text-base font-bold text-red-300">CRITICAL DESTRUCTIVE ACTION CONFIRMATION</h3>
                <p className="text-slate-300 mt-1">
                  Target Device: <strong>{device.name}</strong> • Action: <strong className="text-red-300">{pendingDanger.item.label}</strong>
                </p>
                <p className="text-slate-400 mt-1">{pendingDanger.item.description}</p>
              </div>
            </div>

            {modalError && <div className="p-2.5 rounded-lg bg-red-500/15 border border-red-500/40 text-red-300">{modalError}</div>}
            {otpSentMsg && (
              <div className="p-2.5 rounded-lg bg-emerald-500/15 border border-emerald-500/40 text-emerald-300 flex items-center gap-2">
                <CheckCircle2 className="w-4 h-4 shrink-0" /> {otpSentMsg}
              </div>
            )}

            <div className="space-y-3">
              <div>
                <label className="block text-slate-400 mb-1">
                  1. Type exact confirmation phrase: <code className="text-red-300 font-bold">{pendingDanger.expectedPhrase}</code>
                </label>
                <input
                  required
                  value={confirmPhrase}
                  onChange={(e) => setConfirmPhrase(e.target.value)}
                  placeholder={pendingDanger.expectedPhrase}
                  className="w-full px-3 py-2 rounded-lg bg-slate-900 border border-slate-700 font-mono text-xs"
                />
              </div>

              <div>
                <label className="block text-slate-400 mb-1">2. Re-enter Your Administrator Account Password</label>
                <PasswordInput
                  required
                  value={confirmPassword}
                  onChange={(e) => setConfirmPassword(e.target.value)}
                  placeholder="Your TSL Aegis admin password"
                  className="w-full px-3 py-2 rounded-lg bg-slate-900 border border-slate-700 text-xs"
                />
              </div>

              <div className="p-3 rounded-xl bg-slate-900/90 border border-slate-800 space-y-2">
                <div className="flex items-center justify-between gap-2">
                  <span className="font-medium text-slate-200 flex items-center gap-1.5"><KeyRound className="w-3.5 h-3.5 text-amber-400" /> 3. Email OTP Verification (Required if SMTP configured)</span>
                  <button
                    type="button"
                    disabled={modalBusy}
                    onClick={requestDangerOtp}
                    className="px-2.5 py-1 rounded bg-sky-600 hover:bg-sky-500 text-white font-medium flex items-center gap-1"
                  >
                    <Mail className="w-3 h-3" /> Send OTP Code
                  </button>
                </div>
                <input
                  value={otpCode}
                  onChange={(e) => setOtpCode(e.target.value)}
                  maxLength={6}
                  placeholder="6-digit OTP from email (if SMTP is enabled)"
                  className="w-full px-3 py-2 rounded-lg bg-slate-950 border border-slate-700 font-mono tracking-widest text-xs"
                />
              </div>
            </div>

            <div className="flex justify-end gap-2 pt-2">
              <button
                type="button"
                onClick={() => setPendingDanger(null)}
                className="px-4 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200 font-medium"
              >
                Cancel
              </button>
              <button
                type="submit"
                disabled={modalBusy}
                className="px-4 py-2 rounded-lg bg-red-600 hover:bg-red-500 disabled:opacity-50 text-white font-bold"
              >
                {modalBusy ? 'Verifying...' : `EXECUTE ${pendingDanger.item.id.toUpperCase()}`}
              </button>
            </div>
          </form>
        </div>
      )}
    </div>
  );
};
