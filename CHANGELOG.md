# Changelog

All notable changes to **TSL Aegis** by **Thehackitect Solutions Limited** ([https://tslweb.site](https://tslweb.site)) are documented in this file.

## [1.0.0] - 2026-12-09

### Added
- **Self-Hosted Management Server (`server/`)**: Go 1.22 static binary with WAL-mode SQLite, Argon2id + JWT + rotating refresh tokens, RBAC, SMTP OTP/MFA, rate limiting, hash-chained audit logs, WebSocket real-time hub, WebRTC signaling, geofencing & proximity alerts, authenticated shell coordination, file transfer, backup/restore, and embedded Web Portal.
- **Web Management Portal (`web/`)**: Modern light/dark fleet dashboard with interactive Leaflet maps, geofences, Recharts battery/system telemetry, live remote assistance viewer, xterm.js authenticated shell, security event center, RBAC user management, SMTP setup, server health, and built-in interactive guides.
- **Desktop Controller & VPS Deployer (`desktop/`)**: Cross-platform Electron app combining the full management dashboard with an automated SSH VPS Deployment Wizard (preflight checks, isolated Nginx & Certbot HTTPS provisioning, IP:port fallback, manifest-tracked lifecycle management, and zero-collateral safe uninstallation).
- **Android Device Management Client (`android-client/`)**: Native Kotlin app (`minSdk 26`, `targetSdk 35`) supporting both standard non-root mode and explicitly authorized root-enhanced mode, telemetry, authorized location/geofencing, `MediaProjection` screen assistance, consented camera/audio inspection with visible indicators, Android Enterprise Device Owner anti-tampering, tamper alerts, and lost-mode recovery.
- **Mobile Administration App (`android-admin/`)**: Dedicated Android APK (`site.tslweb.aegis.admin`) for managing fleets and servers on mobile.
- **Cross-Platform Remote PC Agent (`pc-agent/`)**: Go daemon for Linux, Windows, and macOS bringing desktop systems into the unified TSL Aegis fleet.
- **CI/CD & Documentation**: GitHub Actions cross-platform build/release workflows, full API/deployment/security/troubleshooting documentation.
