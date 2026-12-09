# TSL Aegis — API & Device Protocol Reference

**Vendor:** Thehackitect Solutions Limited ([https://tslweb.site](https://tslweb.site))  
**Base Prefix:** `/api/v1`

---

## 1. Administrator Authentication (JWT + Rotating Refresh + SMTP OTP)

| Method | Path | Auth | Description |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/health` | Public | Server health, version, uptime, online device/admin counts |
| `GET` | `/api/v1/auth/setup-status` | Public | Returns `{ initialized, smtp_configured, version }` |
| `POST` | `/api/v1/auth/setup` | Public (1st run only) | Creates initial `super_admin` and default group |
| `POST` | `/api/v1/auth/login` | Public | Email + password login (triggers SMTP OTP if MFA enabled) |
| `POST` | `/api/v1/auth/verify-otp` | Public | Completes MFA login with 6-digit SMTP OTP |
| `POST` | `/api/v1/auth/refresh` | Public | Rotates refresh token and issues new access token |
| `POST` | `/api/v1/auth/password-reset/request` | Public | Emails 6-digit recovery OTP via SMTP |
| `POST` | `/api/v1/auth/password-reset/confirm` | Public | Resets password & revokes all existing sessions |
| `POST` | `/api/v1/auth/logout` | Bearer (`viewer+`) | Revokes refresh tokens |
| `GET` | `/api/v1/auth/me` | Bearer (`viewer+`) | Current authenticated profile |
| `PUT` | `/api/v1/auth/me/mfa` | Bearer (`viewer+`) | Toggle email OTP MFA |

---

## 2. Fleet, Devices, Geofencing, Commands & Remote Assistance

| Method | Path | Min Role | Description |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/fleet/summary` | `viewer` | Fleet-wide KPI counts, platforms, recent events |
| `GET/POST` | `/api/v1/groups` | `viewer`/`admin` | List or create device groups |
| `DELETE` | `/api/v1/groups/{id}` | `admin` | Delete group |
| `GET/POST` | `/api/v1/enrollment-tokens` | `admin` | List or generate `AEGIS-XXXX-XXXX-XXXX` tokens |
| `DELETE` | `/api/v1/enrollment-tokens/{token}` | `admin` | Revoke enrollment token |
| `GET` | `/api/v1/devices` | `viewer` | List enrolled devices with online status & latest telemetry/location |
| `GET/PATCH` | `/api/v1/devices/{id}` | `viewer`/`admin` | Inspect or update device metadata/group/policy |
| `POST` | `/api/v1/devices/{id}/lock` | `admin` | Dispatch `DevicePolicyManager.lockNow()` |
| `POST` | `/api/v1/devices/{id}/lost-mode` | `admin` | Toggle lost mode with recovery banner |
| `POST` | `/api/v1/devices/{id}/revoke` | `admin` | Revoke HMAC credentials and disconnect immediately |
| `DELETE` | `/api/v1/devices/{id}` | `super_admin` | Permanently delete device and history |
| `POST` | `/api/v1/devices/bulk` | `admin` | Non-destructive bulk actions (`ping`, `sync_telemetry`, `assign_group`) |
| `GET` | `/api/v1/devices/{id}/telemetry` | `viewer` | Historical battery/RAM/storage/CPU/network telemetry |
| `GET` | `/api/v1/devices/{id}/locations` | `viewer` | Authorized location history trail |
| `GET/POST/DELETE` | `/api/v1/geofences` | `viewer`/`operator`/`admin` | Geofences with arrival/departure proximity alerts |
| `GET/POST` | `/api/v1/devices/{id}/commands` | `viewer`/`operator` | Command history & authenticated shell (`requires_root` needs `admin+`) |
| `GET/POST` | `/api/v1/devices/{id}/sessions` | `viewer`/`operator` | Consented `screen`, `camera`, `audio`, `pc`, or `shell` sessions |
| `POST` | `/api/v1/sessions/{id}/end` | `operator` | Terminate active remote assistance session |

---

## 3. Administration, Audit, SMTP & Backups

| Method | Path | Min Role | Description |
| :--- | :--- | :--- | :--- |
| `GET/POST/PATCH/DELETE` | `/api/v1/users` | `admin`/`super_admin` | Administrator accounts & RBAC |
| `GET` | `/api/v1/audit` | `admin` | Tamper-evident hash-chained audit logs |
| `GET` | `/api/v1/audit/verify` | `admin` | Cryptographically verify entire audit hash chain |
| `GET/PUT/POST` | `/api/v1/settings/smtp` | `admin`/`super_admin` | Configure & test SMTP delivery (password encrypted at rest) |
| `GET/POST` | `/api/v1/backups` | `admin`/`super_admin` | List or trigger hot SQLite `VACUUM INTO` backups |
| `GET/POST` | `/api/v1/backups/{filename}/download\|restore` | `super_admin` | Download or integrity-verified restore |

---

## 4. Device Agent Authentication (HMAC-SHA256 + Replay Defense)

1. Enroll once via `POST /api/v1/device/enroll` with a valid `enrollment_token` → receives `{ device_id, device_secret }`.
2. Every subsequent device request includes:
   - `X-Device-ID`: `<device_id>`
   - `X-Device-Timestamp`: Unix seconds (must be within ±300s of server time)
   - `X-Device-Nonce`: Cryptographically random single-use hex nonce
   - `X-Device-Signature`: `HMAC-SHA256(device_secret, UPPER(METHOD) + "\n" + PATH + "\n" + TIMESTAMP + "\n" + NONCE + "\n" + SHA256_HEX(BODY))`
3. WebSocket Hub:
   - Admin real-time feed: `GET /ws/admin?token=<JWT>`
   - Device real-time link: `GET /ws/device?device_id=<id>&ts=<ts>&nonce=<nonce>&sig=<hmac>`
