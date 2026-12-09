import React, { useEffect, useState } from 'react';
import { Shield, Server, KeyRound, Mail, ArrowRight, CheckCircle2, Rocket } from 'lucide-react';
import { apiFetch, getServerBaseUrl, setServerBaseUrl, setTokens } from '../api/client';
import type { User } from '../types/aegis';

interface AuthPageProps {
  onAuthenticated: (user: User) => void;
  onOpenDeployer?: () => void;
}

export const AuthPage: React.FC<AuthPageProps> = ({ onAuthenticated, onOpenDeployer }) => {
  const [serverUrl, setServerUrlInput] = useState(getServerBaseUrl());
  const [mode, setMode] = useState<'loading' | 'setup' | 'login' | 'otp' | 'reset_req' | 'reset_confirm'>('loading');
  const [email, setEmail] = useState('');
  const [name, setName] = useState('');
  const [password, setPassword] = useState('');
  const [otpCode, setOtpCode] = useState('');
  const [error, setError] = useState('');
  const [info, setInfo] = useState('');
  const [busy, setBusy] = useState(false);

  const checkServer = async (urlOverride?: string) => {
    setError('');
    if (urlOverride !== undefined) setServerBaseUrl(urlOverride);
    try {
      const status = await apiFetch<{ initialized: boolean }>('/api/v1/auth/setup-status');
      setMode(status.initialized ? 'login' : 'setup');
    } catch (e: any) {
      setMode('login');
      setError(`Cannot reach server at ${getServerBaseUrl()} — ${e.message}`);
    }
  };

  useEffect(() => {
    checkServer();
  }, []);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError('');
    setInfo('');
    setBusy(true);
    try {
      setServerBaseUrl(serverUrl);
      if (mode === 'setup') {
        const res = await apiFetch<{ access_token: string; refresh_token: string; user: User }>('/api/v1/auth/setup', {
          method: 'POST',
          body: JSON.stringify({ email, name, password }),
        });
        setTokens(res.access_token, res.refresh_token);
        onAuthenticated(res.user);
      } else if (mode === 'login') {
        const res = await apiFetch<any>('/api/v1/auth/login', {
          method: 'POST',
          body: JSON.stringify({ email, password }),
        });
        if (res.mfa_required) {
          setInfo(res.message || 'Verification code sent to your email.');
          setMode('otp');
        } else {
          setTokens(res.access_token, res.refresh_token);
          onAuthenticated(res.user);
        }
      } else if (mode === 'otp') {
        const res = await apiFetch<{ access_token: string; refresh_token: string; user: User }>('/api/v1/auth/verify-otp', {
          method: 'POST',
          body: JSON.stringify({ email, code: otpCode }),
        });
        setTokens(res.access_token, res.refresh_token);
        onAuthenticated(res.user);
      } else if (mode === 'reset_req') {
        const res = await apiFetch<{ message: string }>('/api/v1/auth/password-reset/request', {
          method: 'POST',
          body: JSON.stringify({ email }),
        });
        setInfo(res.message);
        setMode('reset_confirm');
      } else if (mode === 'reset_confirm') {
        await apiFetch('/api/v1/auth/password-reset/confirm', {
          method: 'POST',
          body: JSON.stringify({ email, code: otpCode, new_password: password }),
        });
        setInfo('Password updated! You can sign in now.');
        setPassword('');
        setOtpCode('');
        setMode('login');
      }
    } catch (err: any) {
      setError(err.message || 'Authentication failed');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="min-h-screen flex items-center justify-center p-4 bg-gradient-to-br from-slate-950 via-slate-900 to-sky-950 text-slate-100">
      <div className="w-full max-w-md bg-slate-900/90 border border-slate-800 rounded-2xl shadow-2xl p-8 backdrop-blur">
        <div className="flex items-center gap-3 mb-6">
          <div className="p-2.5 rounded-xl bg-sky-500/15 border border-sky-500/30 text-sky-400">
            <Shield className="w-7 h-7" />
          </div>
          <div>
            <h1 className="text-xl font-bold tracking-tight">TSL Aegis</h1>
            <p className="text-xs text-slate-400">Thehackitect Solutions Limited • tslweb.site</p>
          </div>
        </div>

        <div className="mb-5">
          <label className="text-xs font-medium text-slate-400 flex items-center gap-1.5 mb-1.5">
            <Server className="w-3.5 h-3.5" /> Management Server URL
          </label>
          <div className="flex gap-2">
            <input
              type="url"
              value={serverUrl}
              onChange={(e) => setServerUrlInput(e.target.value)}
              placeholder="https://aegis.yourdomain.com"
              className="flex-1 bg-slate-950 border border-slate-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-sky-500"
            />
            <button
              type="button"
              onClick={() => checkServer(serverUrl)}
              className="px-3 py-2 text-xs font-medium rounded-lg bg-slate-800 hover:bg-slate-700 border border-slate-700"
            >
              Connect
            </button>
          </div>
        </div>

        {onOpenDeployer && (
          <button
            type="button"
            onClick={onOpenDeployer}
            className="w-full mb-5 flex items-center justify-center gap-2 py-2.5 px-4 rounded-xl bg-emerald-500/15 hover:bg-emerald-500/25 border border-emerald-500/30 text-emerald-300 text-sm font-medium transition"
          >
            <Rocket className="w-4 h-4" /> Deploy New Self-Hosted Server via SSH
          </button>
        )}

        <h2 className="text-lg font-semibold mb-1">
          {mode === 'setup' && 'Initialize Super Administrator'}
          {mode === 'login' && 'Administrator Sign In'}
          {mode === 'otp' && 'Two-Factor Verification'}
          {mode === 'reset_req' && 'Recover Password'}
          {mode === 'reset_confirm' && 'Confirm New Password'}
          {mode === 'loading' && 'Connecting to Server...'}
        </h2>
        <p className="text-xs text-slate-400 mb-5">
          {mode === 'setup' && 'Create the primary super_admin account for your self-hosted TSL Aegis server.'}
          {mode === 'login' && 'Authenticate to manage your registered Android and desktop fleet.'}
          {mode === 'otp' && 'Enter the 6-digit OTP sent via your configured SMTP server.'}
          {mode === 'reset_req' && 'We will email a 6-digit recovery code using your server SMTP settings.'}
          {mode === 'reset_confirm' && 'Enter the 6-digit OTP code and choose a new password.'}
        </p>

        {error && <div className="mb-4 p-3 rounded-lg bg-red-500/15 border border-red-500/30 text-red-300 text-xs">{error}</div>}
        {info && (
          <div className="mb-4 p-3 rounded-lg bg-emerald-500/15 border border-emerald-500/30 text-emerald-300 text-xs flex items-center gap-2">
            <CheckCircle2 className="w-4 h-4 shrink-0" /> {info}
          </div>
        )}

        <form onSubmit={handleSubmit} className="space-y-3.5">
          {mode === 'setup' && (
            <div>
              <label className="block text-xs text-slate-400 mb-1">Full Name</label>
              <input
                type="text"
                required
                value={name}
                onChange={(e) => setName(e.target.value)}
                placeholder="TSL Administrator"
                className="w-full bg-slate-950 border border-slate-700 rounded-lg px-3 py-2.5 text-sm focus:outline-none focus:border-sky-500"
              />
            </div>
          )}

          <div>
            <label className="block text-xs text-slate-400 mb-1">Email Address</label>
            <input
              type="email"
              required
              value={email}
              onChange={(e) => setEmail(e.target.value)}
              placeholder="admin@tslweb.site"
              className="w-full bg-slate-950 border border-slate-700 rounded-lg px-3 py-2.5 text-sm focus:outline-none focus:border-sky-500"
            />
          </div>

          {(mode === 'setup' || mode === 'login' || mode === 'reset_confirm') && (
            <div>
              <label className="block text-xs text-slate-400 mb-1">
                {mode === 'reset_confirm' ? 'New Password (8+ chars)' : 'Password'}
              </label>
              <input
                type="password"
                required
                minLength={8}
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="••••••••••••"
                className="w-full bg-slate-950 border border-slate-700 rounded-lg px-3 py-2.5 text-sm focus:outline-none focus:border-sky-500"
              />
            </div>
          )}

          {(mode === 'otp' || mode === 'reset_confirm') && (
            <div>
              <label className="block text-xs text-slate-400 mb-1">6-Digit OTP Code</label>
              <input
                type="text"
                required
                maxLength={6}
                value={otpCode}
                onChange={(e) => setOtpCode(e.target.value)}
                placeholder="123456"
                className="w-full bg-slate-950 border border-slate-700 rounded-lg px-3 py-2.5 text-sm tracking-widest font-mono focus:outline-none focus:border-sky-500"
              />
            </div>
          )}

          <button
            type="submit"
            disabled={busy || mode === 'loading'}
            className="w-full flex items-center justify-center gap-2 py-2.5 px-4 rounded-xl bg-sky-600 hover:bg-sky-500 disabled:opacity-50 font-medium text-sm transition"
          >
            {mode === 'otp' ? <KeyRound className="w-4 h-4" /> : mode === 'reset_req' ? <Mail className="w-4 h-4" /> : <ArrowRight className="w-4 h-4" />}
            {busy ? 'Please wait...' : mode === 'setup' ? 'Create Admin & Launch' : mode === 'login' ? 'Sign In' : mode === 'otp' ? 'Verify Code' : mode === 'reset_req' ? 'Send Recovery Code' : 'Reset Password'}
          </button>
        </form>

        <div className="mt-5 flex items-center justify-between text-xs text-slate-400">
          {mode === 'login' ? (
            <button onClick={() => setMode('reset_req')} className="hover:text-sky-400">Forgot password?</button>
          ) : (
            <button onClick={() => setMode('login')} className="hover:text-sky-400">Back to Sign In</button>
          )}
          <a href="https://tslweb.site" target="_blank" rel="noreferrer" className="hover:text-sky-400">
            tslweb.site
          </a>
        </div>
      </div>
    </div>
  );
};
