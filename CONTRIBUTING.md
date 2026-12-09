# Contributing to TSL Aegis

Thank you for contributing to **TSL Aegis** by **Thehackitect Solutions Limited** ([https://tslweb.site](https://tslweb.site))!

## Repository Layout

- `server/` — Self-hosted Go management server (REST API, WebSocket hub, WebRTC signaling, SQLite WAL, embedded Web Portal)
- `web/` — React + TypeScript + Tailwind Web Management Portal
- `desktop/` — Cross-platform Electron Desktop Controller & Automated VPS SSH Deployment Engine
- `android-client/` — Native Kotlin Android Device Management Client (`site.tslweb.aegis.client`)
- `android-admin/` — Native Kotlin Mobile Administration App (`site.tslweb.aegis.admin`)
- `pc-agent/` — Cross-platform Go Remote PC Companion Agent (Linux / Windows / macOS)
- `docs/` — Architecture, API, Deployment, Security, and User Guides

## Development Guidelines

1. **Consent & Transparency First**: Never add hidden/covert surveillance features, silent privileged execution, or consent bypasses.
2. **Tests Required**: All server handlers, deployer logic, and agent protocols must include automated unit/integration tests.
3. **Never Commit Secrets**: Exclude `.env`, SSH keys, keystores, `.db` files, and personal device identifiers.
4. **Pull Requests**: Branch from `main`, keep commits focused, ensure CI passes (`go test`, `pnpm test`, `pnpm build`, Gradle assemble), and update `CHANGELOG.md`.
