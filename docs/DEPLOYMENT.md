# TSL Aegis — Deployment, Operations & Troubleshooting Guide

**Vendor:** Thehackitect Solutions Limited ([https://tslweb.site](https://tslweb.site))

---

## 1. Automated VPS Deployment (Recommended)

Launch **TSL Aegis Desktop Controller** and open **VPS Deployer**:

1. Enter your Linux VPS SSH details (`host`, `port`, `username`, and password or SSH private key). Credentials remain strictly in RAM and are never written to disk.
2. Choose a bind port (default `8440`) and optionally enter a domain or subdomain (e.g., `aegis.yourdomain.com`).
3. Click **Step A: Run Preflight & Conflict Check**. The deployer inspects:
   - OS & CPU architecture (`amd64` / `arm64`)
   - RAM, disk space, `systemd`, `nginx`, `certbot`
   - Port availability (`ss -tlnH`)
   - DNS resolution & existing `/etc/nginx/sites-enabled/*` + `/etc/nginx/conf.d/*` server blocks for conflicting `server_name` claims
4. Click **Step B: Deploy Server**. All resources are created strictly under TSL Aegis namespaces and recorded in `/etc/tsl-aegis/install-manifest.json`.

---

## 2. Manual Linux VPS Deployment

If deploying manually without the Desktop wizard:

```bash
sudo mkdir -p /opt/tsl-aegis /etc/tsl-aegis /var/lib/tsl-aegis/backups
sudo chmod 700 /etc/tsl-aegis /var/lib/tsl-aegis
sudo cp tsl-aegis-server-linux-amd64 /opt/tsl-aegis/tsl-aegis-server
sudo chmod 755 /opt/tsl-aegis/tsl-aegis-server
sudo cp .env.example /etc/tsl-aegis/config.env
sudo chmod 600 /etc/tsl-aegis/config.env
# Edit /etc/tsl-aegis/config.env with strong random 64-hex secrets
```

Create `/etc/systemd/system/tsl-aegis.service`, then run:

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now tsl-aegis
curl -s http://127.0.0.1:8440/api/v1/health
```

---

## 3. Zero-Collateral Uninstallation

In Desktop Controller → **VPS Deployer → Server Lifecycle & Safe Uninstall**:
1. Click **Preview Uninstall** to review every path tracked in `/etc/tsl-aegis/install-manifest.json`.
2. Choose whether to preserve or delete `/var/lib/tsl-aegis` (database & backups).
3. Click **Confirm Clean Uninstall**. Only manifest-tracked TSL Aegis paths are deleted; unrelated domains, certificates, databases, and services are never modified.

---

## 4. Troubleshooting

- **Domain rejected by preflight**: Another Nginx config already contains `server_name <your-domain>`. Choose an unused subdomain (e.g., `aegis.yourdomain.com`).
- **Certbot HTTPS skipped**: Verify your domain's DNS `A` record points to your VPS public IP and port `80` is reachable, then re-run **Configure Isolated Nginx & HTTPS** from the Lifecycle tab.
- **Android Client not connecting over local IP**: Confirm the VPS firewall allows your chosen port (`ufw allow 8440/tcp` when not behind Nginx) or use an HTTPS domain on port `443`.
- **Root shell returns "denied"**: Enable **Authorize Audited Root (su) Diagnostics** inside the Android Client app and ensure your account role is `admin` or `super_admin`.
