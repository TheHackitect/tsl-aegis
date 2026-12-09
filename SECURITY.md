# Security Policy — TSL Aegis

**Maintainer:** Thehackitect Solutions Limited ([https://tslweb.site](https://tslweb.site))

## Core Security Principles

TSL Aegis is designed strictly for **authorized, owner-consented device administration and fleet security**:

1. **Zero Covert Operation**: All enrolled Android clients display a persistent foreground notification showing connection status and active remote sessions. Screen streaming (`MediaProjection`), camera inspection, and audio assistance require explicit on-device consent and display visible active-session indicators.
2. **Defense in Depth**:
   - Administrator passwords hashed with **Argon2id** (`t=2, m=64MB, p=4`).
   - Short-lived JWT access tokens (`15m`) paired with rotating, revocable refresh tokens (`7d`).
   - Mandatory OTP verification via configurable SMTP for MFA, sensitive administrative actions, and password recovery.
   - Role-Based Access Control (`super_admin`, `admin`, `operator`, `viewer`).
   - Per-device cryptographic enrollment & HMAC-SHA256 request authentication with replay protection (timestamp + nonce window).
   - Hash-chained, tamper-evident audit log recording every administrative command, session, enrollment, and configuration change.
   - Per-IP and per-account rate limiting on authentication and enrollment endpoints.
3. **Honest Android Anti-Tamper Boundaries**:
   - TSL Aegis uses legitimate Android Enterprise **Device Owner (`DevicePolicyManager`)** APIs (`DISALLOW_FACTORY_RESET`, `DISALLOW_UNINSTALL_APPS`, `DISALLOW_SAFE_BOOT`, `lockNow()`) and root-assisted diagnostics where explicitly authorized.
   - No Android application — rooted or unrooted — can permanently prevent physical bootloader reflashing, hardware EDL/BROM intervention, or recovery wipes. TSL Aegis therefore focuses on layered deterrence, real-time tamper detection, persistent device identity verification, and guided re-enrollment/recovery.
4. **VPS Isolation Guarantee**:
   - The Desktop SSH Deployment Engine stores credentials only in memory (never written to disk) and writes exclusively to manifest-tracked `/opt/tsl-aegis`, `/etc/tsl-aegis`, `/var/lib/tsl-aegis`, `tsl-aegis.service`, and isolated `/etc/nginx/sites-available/tsl-aegis-*.conf` blocks.
   - Uninstallation removes only resources recorded in `/etc/tsl-aegis/install-manifest.json`.

## Reporting a Vulnerability

If you discover a security vulnerability in TSL Aegis:

1. **Do not** open a public GitHub issue with exploit details.
2. Report responsibly via [https://tslweb.site](https://tslweb.site) or GitHub Security Advisories (`Security` → `Report a vulnerability`).
3. Include affected component (`server`, `web`, `desktop`, `android-client`, `android-admin`, `pc-agent`), reproduction steps, and potential impact.
4. We aim to acknowledge reports within **48 hours** and issue fixes promptly.
