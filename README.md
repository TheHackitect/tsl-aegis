# TSL Aegis — Universal Device Security & Management Ecosystem

**By [Thehackitect Solutions Limited](https://tslweb.site)** • Apache-2.0 License • Cross-Platform & Self-Hosted

TSL Aegis is a production-grade, self-hosted device security, real-time telemetry, location/geofencing, and owner-consented remote administration platform designed for managing fleets of **Android devices (both non-root and root-enhanced)** and **desktop computers (Linux, Windows, macOS)** from infrastructure you fully own and control.

---

## Ecosystem Components

| Component | Path | Technology | Responsibility |
| :--- | :--- | :--- | :--- |
| **Self-Hosted Management Server** | `server/` | Go 1.22, SQLite (WAL), WebSockets, `go:embed` | Single static `linux/amd64` & `linux/arm64` binary serving REST API, real-time WS hub, auth/MFA/RBAC, hash-chained audit logs, backups, and the embedded Web Portal |
| **Web Management Portal** | `web/` | React 18, TypeScript, Tailwind CSS, Leaflet, Recharts | Responsive dark/light fleet dashboard, interactive maps & geofences, live telemetry charts, consented remote assistance viewer, authenticated shell, SMTP & user management |
| **Desktop Controller & VPS Deployer** | `desktop/` | Electron, TypeScript, `ssh2`, Vitest | Cross-platform desktop admin app (Linux, Windows, macOS) embedding the server binaries and a manifest-tracked SSH VPS Deployment & Safe-Uninstall engine with strict Nginx/Certbot isolation |
| **Desktop Device Client (GUI)** | `desktop-client/` | Electron, TypeScript, WebSockets, `desktopCapturer` | Dedicated GUI desktop client app (Linux `.AppImage`/`.deb`, Windows `.exe`, macOS `.dmg`) with System Tray operation, Sci-Fi HUD, live telemetry, and RustDesk-grade remote desktop control |
| **Android Device Client** | `android-client/` | Native Kotlin (`minSdk 26`, `targetSdk 35`) | Transparent, consent-first device management client supporting non-root devices, Android Enterprise Device Owner anti-tampering, persistent root shell, multimedia streaming, and telephony/VoIP-SIP controls |
| **Mobile Administration App** | `android-admin/` | Native Kotlin (`minSdk 26`, `targetSdk 35`) | Separate mobile controller APK (`site.tslweb.aegis.admin`) for fleet monitoring and remote management without a computer |
| **Cross-Platform PC Agent** | `pc-agent/` | Go 1.22 (Linux, Windows, macOS) | Lightweight desktop companion bringing PCs into the same TSL Aegis fleet |

---

## Key Capabilities

- **Zero-Dependency Self-Hosted VPS Deployment**: Deploy straight from the Desktop Controller via SSH (credentials kept strictly in memory). Includes OS/RAM/disk/port preflight checks, DNS & Nginx conflict scanning, isolated `/etc/nginx/sites-available/tsl-aegis-*.conf` blocks, Let's Encrypt HTTPS, and manifest-tracked zero-collateral uninstallation.
- **Real-Time Device Intelligence**: Hardware specs, root & Device Owner status, battery %, charging, temperature, health trends, RAM/storage utilization, connectivity, and interactive Leaflet maps with movement trails and geofence arrival/departure alerts.
- **Consented Remote Assistance & Audited Shell**: Live `MediaProjection` screen streaming (configurable resolution/FPS), authorized camera & audio assistance with mandatory on-device consent and visible status indicators, and an authenticated remote shell (with optional audited `su` mode on rooted devices).
- **Security by Design**: Argon2id password hashing, 15-minute JWT access tokens + rotating revocable refresh tokens, SMTP OTP MFA & password recovery, RBAC (`super_admin`, `admin`, `operator`, `viewer`), HMAC-SHA256 device authentication with replay-nonce protection, rate limiting, and cryptographically verifiable hash-chained audit logs.
- **Honest Android Anti-Tamper Protection**: Leverages legitimate Android Enterprise Device Owner (`DevicePolicyManager`) policies (`DISALLOW_FACTORY_RESET`, `DISALLOW_SAFE_BOOT`, `setUninstallBlocked`, `lockNow()`) plus lost mode and tamper detection — while clearly documenting physical hardware/bootloader boundaries in [SECURITY.md](SECURITY.md) and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

---

## Quick Start

### 1. Run or Deploy the Server
- **Via Desktop Controller**: Download `TSL Aegis Desktop` from [GitHub Releases](https://github.com/TheHackitect/tsl-aegis/releases), open **VPS Deployer**, enter your Linux VPS SSH credentials, run Preflight, and click **Deploy Server**.
- **Locally / Manual Linux**:
  ```bash
  ./tsl-aegis-server-linux-amd64
  # Open http://127.0.0.1:8440 to complete Initial Super Admin Setup
  ```

### 2. Enroll Devices
1. In the Web Portal or Desktop Controller, open **Groups & Enrollment** and generate an enrollment token (`AEGIS-XXXX-XXXX-XXXX`).
2. **Android**: Install `tsl-aegis-client-v1.0.0.apk`, enter your server URL and enrollment token, and tap **Enroll**.
   - Optional Android Enterprise Device Owner hardening (on a clean/account-free device):
     ```bash
     adb shell dpm set-device-owner site.tslweb.aegis.client/.admin.AegisDeviceAdminReceiver
     ```
3. **Linux / Windows / macOS PC**:
   - **GUI Desktop Client**: Download `tsl-aegis-client-*.AppImage` / `.deb` (Linux), `.exe` (Windows), or `.dmg` (macOS) from [GitHub Releases](https://github.com/TheHackitect/tsl-aegis/releases), open the **Server** tab, and enter your server URL + enrollment token.
   - **Headless CLI PC Agent**:
     ```bash
     ./tsl-aegis-pc-agent enroll --server https://your-server --token AEGIS-XXXX-XXXX-XXXX
     ./tsl-aegis-pc-agent run
     ```
4. **Mobile Admin**: Install `tsl-aegis-admin-v1.0.0.apk` on your personal phone/tablet to monitor and manage your fleet anywhere.

---

## Documentation
- [Architecture & Security Specification](docs/ARCHITECTURE.md)
- [REST API & Device HMAC Protocol](docs/API.md)
- [Deployment, Isolation & Troubleshooting](docs/DEPLOYMENT.md)
- [Security Policy](SECURITY.md)
- [Changelog](CHANGELOG.md)

---

## License & Credits
Copyright © 2026 **Thehackitect Solutions Limited** — [https://tslweb.site](https://tslweb.site)  
Licensed under the [Apache License 2.0](LICENSE).
