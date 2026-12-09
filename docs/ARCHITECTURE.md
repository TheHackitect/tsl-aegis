# TSL Aegis — System Architecture & Technical Specification

**Owner:** Thehackitect Solutions Limited ([https://tslweb.site](https://tslweb.site))  
**Version:** 1.0.0

---

## 1. Ecosystem Overview

TSL Aegis is a self-hosted, multi-device security, telemetry, and remote-administration ecosystem comprising six tightly integrated components:

```
┌───────────────────────────┐   HTTPS / WSS   ┌──────────────────────────────────────────┐
│  Android Device Client    │ ──────────────▶ │                                          │
│  site.tslweb.aegis.client │                 │         TSL Aegis Server (Go)            │
│  (Non-root + Root-Aware)  │                 │  • REST API + WebSocket Real-Time Hub    │
└───────────────────────────┘                 │  • WebRTC / Frame Signaling Relay        │
                                              │  • SQLite (WAL) + Encrypted Secrets      │
┌───────────────────────────┐   HTTPS / WSS   │  • Argon2id + JWT + SMTP OTP/MFA + RBAC  │
│  Remote PC Companion      │ ──────────────▶ │  • Hash-Chained Audit Log                │
│  tsl-aegis-pc-agent (Go)  │                 │  • Embedded Web Management Portal        │
└───────────────────────────┘                 └────────────────────┬─────────────────────┘
                                                                   │
                       ┌───────────────────────────┬───────────────┴──────────────────┐
                       ▼                           ▼                                  ▼
         ┌─────────────────────────┐  ┌─────────────────────────┐     ┌──────────────────────────────┐
         │  Web Management Portal  │  │  Mobile Admin App (APK) │     │  Desktop Controller (Electron)│
         │  (Responsive Browser)   │  │  site.tslweb.aegis.admin│     │  • Fleet Dashboard           │
         └─────────────────────────┘  └─────────────────────────┘     │  • Embedded Server Binaries  │
                                                                      │  • SSH VPS Deployer & Nginx  │
                                                                      │    Lifecycle / Safe Uninstall│
                                                                      └──────────────────────────────┘
```

---

## 2. Security Architecture

### Administrator Authentication & RBAC
- **Password Hashing**: Argon2id (`time=2, memory=64 MiB, threads=4, keyLen=32`).
- **Session Tokens**:
  - Short-lived JWT Access Token (`HS256`, 15 min TTL, signed with per-installation 256-bit random secret).
  - Rotating Refresh Token (`7 day` TTL, SHA-256 hashed in SQLite, revocable individually or globally).
- **SMTP OTP / MFA**:
  - 6-digit cryptographically random OTPs (`10 min` expiry, max 5 attempts) delivered via administrator-configured SMTP (STARTTLS or TLS).
  - Used for login MFA (when enabled), password recovery, and high-impact policy confirmations.
- **Role-Based Access Control (RBAC)**:
  - `super_admin`: Full server configuration, SMTP, user/role management, backups, destructive device actions, privileged shell.
  - `admin`: Device enrollment/revocation, policies, geofences, remote assistance, shell, audit log inspection.
  - `operator`: Telemetry viewing, location tracking, remote assistance requests, non-destructive diagnostics.
  - `viewer`: Read-only fleet dashboards, maps, and health metrics.

### Device Authentication & Replay Protection
- **Enrollment**: Administrator generates a short-lived, single-use (or bounded-use) enrollment token (`AEGIS-XXXX-XXXX-XXXX`) optionally scoped to a device group.
- **Device Identity**: On enrollment, the server issues a unique `device_id` (UUIDv4) and a 256-bit `device_secret` (stored encrypted in Android Keystore / EncryptedSharedPreferences or 0600 file on PC).
- **Authenticated Requests & Replay Protection**:
  - Devices authenticate using `X-Device-ID`, `X-Device-Timestamp` (Unix seconds, ±300s window), `X-Device-Nonce` (unique per request, cached in memory to reject replays), and `X-Device-Signature` (`HMAC-SHA256(device_secret, method + path + timestamp + nonce + bodySHA256)`).
  - Revoking a device immediately invalidates its secret and drops active WebSocket connections.

### Tamper-Evident Audit Logging
- Every administrative action (login, OTP, enrollment, device revocation, remote shell command, remote lock, policy change, backup, SMTP update) is appended to `audit_logs` with `prev_hash` and `entry_hash = SHA256(prev_hash || timestamp || actor || action || target || metadata)`.
- `GET /api/v1/audit/verify` cryptographically verifies the integrity of the entire audit chain.

---

## 3. Android Device Protection & Realistic Boundaries

TSL Aegis implements **layered, legitimate protection**:

| Layer | Non-Root Android | Device Owner (`dpm`) | Root-Enhanced Android |
| :--- | :---: | :---: | :---: |
| Persistent Foreground Service & Status Indicator | Yes | Yes | Yes |
| Telemetry (Battery, RAM, Storage, Network, Apps) | Yes | Yes | Expanded (`/proc`, `dumpsys`) |
| Authorized Location & Geofencing | Yes | Yes | Yes |
| Consented Live Screen Stream (`MediaProjection`) | Yes | Yes | Yes |
| Consented Camera & Audio Assistance (Visible Indicator) | Yes | Yes | Yes |
| Remote Lock (`DevicePolicyManager.lockNow`) | With Device Admin | Yes | Yes |
| Block Factory Reset (`DISALLOW_FACTORY_RESET`) | No | **Yes** | Via `dpm` setup helper |
| Block Uninstall (`setUninstallBlocked`) | No | **Yes** | Via `dpm` setup helper |
| Block Safe Boot (`DISALLOW_SAFE_BOOT`) | No | **Yes** | Via `dpm` setup helper |
| Authenticated Remote Shell | Restricted (`sh`) | Restricted (`sh`) | Full (`su` with audit & policy) |
| Integrity & Tamper Alerts (Boot/SIM/Root/App Sig) | Yes | Yes | Expanded |

**Honest Platform Limitations:**
No Android application — even with Device Owner or root privileges — can permanently stop an attacker with physical access from wiping a device via hardware recovery buttons, unlocked fastboot, MediaTek BROM/Qualcomm EDL flashing, or motherboard replacement. TSL Aegis explicitly documents this boundary and focuses on:
1. Preventing casual/software factory resets & app removal via Android Enterprise Device Owner.
2. Immediate tamper/SIM/config-change detection and alerting.
3. Lost-mode remote lock + recovery banner + encrypted device identity backup for rapid re-enrollment.

---

## 4. VPS Deployment Isolation & Manifest Specification

The Desktop VPS Deployment Engine enforces **strict multi-tenant server hygiene**:

- **Managed Paths Only**:
  - Application binaries: `/opt/tsl-aegis/`
  - Configuration & manifest: `/etc/tsl-aegis/config.env`, `/etc/tsl-aegis/install-manifest.json`
  - Database & backups: `/var/lib/tsl-aegis/`
  - Service unit: `/etc/systemd/system/tsl-aegis.service`
  - Dedicated Nginx site (optional): `/etc/nginx/sites-available/tsl-aegis-<sanitized-domain>.conf`
- **Preflight Safety Checks**:
  - Verifies Linux OS, architecture (`x86_64` / `aarch64`), free disk/RAM, `systemd`, and target port availability (`ss -tlnp`).
  - When a domain is requested: verifies DNS `A` record matches target VPS IP, scans all existing `/etc/nginx/sites-enabled/*` and `/etc/nginx/conf.d/*` for conflicting `server_name` directives, checks existing Certbot certificates, tests configuration via `nginx -t` BEFORE reloading, and aborts cleanly if any conflict is detected.
- **Zero-Collateral Uninstallation**:
  - Reads `/etc/tsl-aegis/install-manifest.json`, presents an exact pre-uninstall summary of every tracked resource, requires explicit confirmation, and deletes **only** manifest-recorded items — leaving all unrelated sites, certificates, databases, and services untouched.
