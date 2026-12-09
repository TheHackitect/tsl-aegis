# Changelog

All notable changes to **TSL Aegis** by **Thehackitect Solutions Limited** ([https://tslweb.site](https://tslweb.site)) are documented in this file.

## [1.0.1] - 2026-12-09

### Fixed
- **VPS SSH Deployer Quoting (`desktop/src/main/deployer/executor.ts`)**: Replaced double-quoted `JSON.stringify` remote command wrapping with strict POSIX single-quote escaping (`shellSingleQuote`), fixing premature shell expansion of `awk` variables (`$1`, `$2`, `$4`) during preflight RAM/Disk/IP/DNS checks and fixing `bash: -c: unexpected EOF` errors when writing remote config files.
- **Multi-Interface VPS IP & DNS Matching (`engine.ts`)**: Preflight now detects the VPS public IPv4 plus all host interface IPs cleanly (handling Docker bridges like `172.17.0.1`) and matches DNS `A` records accurately.
- **Systemd `EnvironmentFile` Quoting & Retry Idempotency**: Quoted `config.env` values safely for passwords/names with spaces or special characters, unconditionally stop any running `tsl-aegis` unit before binary replacement, poll `/api/v1/health` for startup confirmation, and persist updated domains into `install-manifest.json`.
- **Non-Root `sudo` Password Support**: `SSHRemoteExecutor` now supports password-authenticated `sudo -S` over stdin when connecting as a non-root user.
- **Linux `.deb` Sandbox Launch Fix (`electron-builder.yml`)**: Removed spaces from the Linux install directory (`/opt/TSL-Aegis-Desktop`) and added a Debian `afterInstall` hook setting `4755` on `chrome-sandbox` so native Electron sandboxing works out of the box on Ubuntu 24.04+.
- **Regression Tests**: Added real `/bin/bash` execution tests in `engine.test.ts` validating `free -m`, `df -BG`, `awk`, and `writeText` base64 quoting with special characters.

## [1.0.0] - 2026-12-09

### Added
- **Self-Hosted Management Server (`server/`)**: Go 1.22 static binary with WAL-mode SQLite, Argon2id + JWT + rotating refresh tokens, RBAC, SMTP OTP/MFA, rate limiting, hash-chained audit logs, WebSocket real-time hub, WebRTC signaling, geofencing & proximity alerts, authenticated shell coordination, file transfer, backup/restore, and embedded Web Portal.
- **Web Management Portal (`web/`)**: Modern light/dark fleet dashboard with interactive Leaflet maps, geofences, Recharts battery/system telemetry, live remote assistance viewer, xterm.js authenticated shell, security event center, RBAC user management, SMTP setup, server health, and built-in interactive guides.
- **Desktop Controller & VPS Deployer (`desktop/`)**: Cross-platform Electron app combining the full management dashboard with an automated SSH VPS Deployment Wizard (preflight checks, isolated Nginx & Certbot HTTPS provisioning, IP:port fallback, manifest-tracked lifecycle management, and zero-collateral safe uninstallation).
- **Android Device Management Client (`android-client/`)**: Native Kotlin app (`minSdk 26`, `targetSdk 35`) supporting both standard non-root mode and explicitly authorized root-enhanced mode, telemetry, authorized location/geofencing, `MediaProjection` screen assistance, consented camera/audio inspection with visible indicators, Android Enterprise Device Owner anti-tampering, tamper alerts, and lost-mode recovery.
- **Mobile Administration App (`android-admin/`)**: Dedicated Android APK (`site.tslweb.aegis.admin`) for managing fleets and servers on mobile.
- **Cross-Platform Remote PC Agent (`pc-agent/`)**: Go daemon for Linux, Windows, and macOS bringing desktop systems into the unified TSL Aegis fleet.
- **CI/CD & Documentation**: GitHub Actions cross-platform build/release workflows, full API/deployment/security/troubleshooting documentation.
