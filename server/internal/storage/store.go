package storage

import (
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"strings"
	"time"

	"github.com/google/uuid"
)

// ---------------- App-Lock User Profiles (Client & Admin Internal Security) ----------------

type AppLockProfile struct {
	ID            string    `json:"id"`
	Email         string    `json:"email"`
	AppType       string    `json:"app_type"`
	DeviceID      string    `json:"device_id"`
	DisplayName   string    `json:"display_name"`
	PasswordHash  string    `json:"-"`
	EmailVerified bool      `json:"email_verified"`
	CreatedAt     time.Time `json:"created_at"`
	UpdatedAt     time.Time `json:"updated_at"`
}

func (s *Store) UpsertAppLockProfile(email, appType, deviceID, displayName, passwordHash string, verified bool) (*AppLockProfile, error) {
	emailNorm := strings.ToLower(strings.TrimSpace(email))
	if appType != "client" && appType != "admin" {
		appType = "client"
	}
	now := time.Now().UTC()
	id := uuid.NewString()
	_, err := s.db.Exec(
		`INSERT INTO app_lock_profiles (id, email, app_type, device_id, display_name, password_hash, email_verified, created_at, updated_at)
		 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
		 ON CONFLICT(email, app_type) DO UPDATE SET
		   device_id = CASE WHEN excluded.device_id != '' THEN excluded.device_id ELSE app_lock_profiles.device_id END,
		   display_name = CASE WHEN excluded.display_name != '' THEN excluded.display_name ELSE app_lock_profiles.display_name END,
		   password_hash = excluded.password_hash,
		   email_verified = CASE WHEN excluded.email_verified = 1 THEN 1 ELSE app_lock_profiles.email_verified END,
		   updated_at = excluded.updated_at`,
		id, emailNorm, appType, deviceID, strings.TrimSpace(displayName), passwordHash, boolToInt(verified),
		now.Format(time.RFC3339Nano), now.Format(time.RFC3339Nano),
	)
	if err != nil {
		return nil, err
	}
	return s.GetAppLockProfile(emailNorm, appType)
}

func (s *Store) GetAppLockProfile(email, appType string) (*AppLockProfile, error) {
	var p AppLockProfile
	var ver int
	var cr, up string
	err := s.db.QueryRow(
		`SELECT id, email, app_type, device_id, display_name, password_hash, email_verified, created_at, updated_at
		 FROM app_lock_profiles WHERE email = ? AND app_type = ?`,
		strings.ToLower(strings.TrimSpace(email)), appType,
	).Scan(&p.ID, &p.Email, &p.AppType, &p.DeviceID, &p.DisplayName, &p.PasswordHash, &ver, &cr, &up)
	if err != nil {
		return nil, err
	}
	p.EmailVerified = ver == 1
	p.CreatedAt, _ = time.Parse(time.RFC3339Nano, cr)
	p.UpdatedAt, _ = time.Parse(time.RFC3339Nano, up)
	return &p, nil
}

func (s *Store) MarkAppLockEmailVerified(email, appType string) error {
	_, err := s.db.Exec(
		`UPDATE app_lock_profiles SET email_verified = 1, updated_at = ? WHERE email = ? AND app_type = ?`,
		time.Now().UTC().Format(time.RFC3339Nano), strings.ToLower(strings.TrimSpace(email)), appType,
	)
	return err
}

func (s *Store) UpdateAppLockPassword(email, appType, passwordHash string) error {
	_, err := s.db.Exec(
		`UPDATE app_lock_profiles SET password_hash = ?, email_verified = 1, updated_at = ? WHERE email = ? AND app_type = ?`,
		passwordHash, time.Now().UTC().Format(time.RFC3339Nano), strings.ToLower(strings.TrimSpace(email)), appType,
	)
	return err
}

// ---------------- Users & Sessions ----------------

func (s *Store) UserCount() (int, error) {
	var n int
	err := s.db.QueryRow("SELECT COUNT(*) FROM users").Scan(&n)
	return n, err
}

func (s *Store) CreateUser(email, name, passwordHash, role string) (*User, error) {
	u := &User{
		ID:           uuid.NewString(),
		Email:        strings.ToLower(strings.TrimSpace(email)),
		Name:         strings.TrimSpace(name),
		PasswordHash: passwordHash,
		Role:         role,
		MFAEnabled:   false,
		Active:       true,
		CreatedAt:    time.Now().UTC(),
	}
	_, err := s.db.Exec(
		`INSERT INTO users (id, email, name, password_hash, role, mfa_enabled, active, created_at) VALUES (?, ?, ?, ?, ?, 0, 1, ?)`,
		u.ID, u.Email, u.Name, u.PasswordHash, u.Role, u.CreatedAt.Format(time.RFC3339Nano),
	)
	if err != nil {
		return nil, err
	}
	return u, nil
}

func (s *Store) GetUserByEmail(email string) (*User, error) {
	return s.scanUser(s.db.QueryRow(
		`SELECT id, email, name, password_hash, role, mfa_enabled, active, created_at, last_login_at FROM users WHERE email = ?`,
		strings.ToLower(strings.TrimSpace(email)),
	))
}

func (s *Store) GetUserByID(id string) (*User, error) {
	return s.scanUser(s.db.QueryRow(
		`SELECT id, email, name, password_hash, role, mfa_enabled, active, created_at, last_login_at FROM users WHERE id = ?`, id,
	))
}

func (s *Store) scanUser(row *sql.Row) (*User, error) {
	var u User
	var mfa, active int
	var createdStr string
	var lastLogin sql.NullString
	if err := row.Scan(&u.ID, &u.Email, &u.Name, &u.PasswordHash, &u.Role, &mfa, &active, &createdStr, &lastLogin); err != nil {
		return nil, err
	}
	u.MFAEnabled = mfa == 1
	u.Active = active == 1
	u.CreatedAt, _ = time.Parse(time.RFC3339Nano, createdStr)
	if lastLogin.Valid && lastLogin.String != "" {
		t, _ := time.Parse(time.RFC3339Nano, lastLogin.String)
		u.LastLoginAt = &t
	}
	return &u, nil
}

func (s *Store) ListUsers() ([]User, error) {
	rows, err := s.db.Query(`SELECT id, email, name, password_hash, role, mfa_enabled, active, created_at, last_login_at FROM users ORDER BY created_at ASC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]User, 0)
	for rows.Next() {
		var u User
		var mfa, active int
		var createdStr string
		var lastLogin sql.NullString
		if err := rows.Scan(&u.ID, &u.Email, &u.Name, &u.PasswordHash, &u.Role, &mfa, &active, &createdStr, &lastLogin); err != nil {
			return nil, err
		}
		u.MFAEnabled = mfa == 1
		u.Active = active == 1
		u.CreatedAt, _ = time.Parse(time.RFC3339Nano, createdStr)
		if lastLogin.Valid && lastLogin.String != "" {
			t, _ := time.Parse(time.RFC3339Nano, lastLogin.String)
			u.LastLoginAt = &t
		}
		out = append(out, u)
	}
	return out, nil
}

func (s *Store) UpdateUserLogin(userID string) error {
	_, err := s.db.Exec(`UPDATE users SET last_login_at = ? WHERE id = ?`, time.Now().UTC().Format(time.RFC3339Nano), userID)
	return err
}

func (s *Store) UpdateUser(id, name, role string, active, mfaEnabled bool) error {
	_, err := s.db.Exec(`UPDATE users SET name = ?, role = ?, active = ?, mfa_enabled = ? WHERE id = ?`,
		name, role, boolToInt(active), boolToInt(mfaEnabled), id)
	return err
}

func (s *Store) UpdateUserPassword(id, passwordHash string) error {
	_, err := s.db.Exec(`UPDATE users SET password_hash = ? WHERE id = ?`, passwordHash, id)
	return err
}

func (s *Store) DeleteUser(id string) error {
	_, err := s.db.Exec(`DELETE FROM users WHERE id = ?`, id)
	return err
}

func (s *Store) SaveRefreshToken(userID, tokenHash, ua, ip string, expiresAt time.Time) error {
	_, err := s.db.Exec(
		`INSERT INTO refresh_tokens (id, user_id, token_hash, user_agent, ip, expires_at, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)`,
		uuid.NewString(), userID, tokenHash, ua, ip, expiresAt.UTC().Format(time.RFC3339Nano), time.Now().UTC().Format(time.RFC3339Nano),
	)
	return err
}

func (s *Store) ConsumeRefreshToken(tokenHash string) (string, error) {
	var id, userID, expStr string
	var revoked sql.NullString
	err := s.db.QueryRow(`SELECT id, user_id, expires_at, revoked_at FROM refresh_tokens WHERE token_hash = ?`, tokenHash).
		Scan(&id, &userID, &expStr, &revoked)
	if err != nil {
		return "", errors.New("invalid refresh token")
	}
	if revoked.Valid {
		return "", errors.New("refresh token revoked")
	}
	exp, _ := time.Parse(time.RFC3339Nano, expStr)
	if time.Now().UTC().After(exp) {
		return "", errors.New("refresh token expired")
	}
	_, _ = s.db.Exec(`UPDATE refresh_tokens SET revoked_at = ? WHERE id = ?`, time.Now().UTC().Format(time.RFC3339Nano), id)
	return userID, nil
}

func (s *Store) RevokeUserTokens(userID string) error {
	_, err := s.db.Exec(`UPDATE refresh_tokens SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL`,
		time.Now().UTC().Format(time.RFC3339Nano), userID)
	return err
}

// ---------------- OTP Codes ----------------

func (s *Store) CreateOTP(userID, email, purpose, codeHash string, ttl time.Duration) (string, error) {
	id := uuid.NewString()
	now := time.Now().UTC()
	_, err := s.db.Exec(
		`INSERT INTO otp_codes (id, user_id, email, purpose, code_hash, attempts, expires_at, created_at) VALUES (?, ?, ?, ?, ?, 0, ?, ?)`,
		id, userID, strings.ToLower(email), purpose, codeHash, now.Add(ttl).Format(time.RFC3339Nano), now.Format(time.RFC3339Nano),
	)
	return id, err
}

func (s *Store) VerifyOTP(email, purpose, codeHash string) (string, error) {
	var id, userID, expectedHash, expStr string
	var attempts int
	var usedAt sql.NullString
	err := s.db.QueryRow(
		`SELECT id, user_id, code_hash, attempts, expires_at, used_at FROM otp_codes
		 WHERE email = ? AND purpose = ? AND used_at IS NULL ORDER BY created_at DESC LIMIT 1`,
		strings.ToLower(strings.TrimSpace(email)), purpose,
	).Scan(&id, &userID, &expectedHash, &attempts, &expStr, &usedAt)
	if err != nil {
		return "", errors.New("no active verification code found")
	}
	if attempts >= 5 {
		return "", errors.New("maximum OTP attempts exceeded")
	}
	exp, _ := time.Parse(time.RFC3339Nano, expStr)
	if time.Now().UTC().After(exp) {
		return "", errors.New("verification code expired")
	}
	if expectedHash != codeHash {
		_, _ = s.db.Exec(`UPDATE otp_codes SET attempts = attempts + 1 WHERE id = ?`, id)
		return "", errors.New("invalid verification code")
	}
	_, _ = s.db.Exec(`UPDATE otp_codes SET used_at = ? WHERE id = ?`, time.Now().UTC().Format(time.RFC3339Nano), id)
	return userID, nil
}

// ---------------- Groups & Enrollment ----------------

func (s *Store) CreateGroup(name, desc, color, policyJSON string) (*DeviceGroup, error) {
	if color == "" {
		color = "#0ea5e9"
	}
	if policyJSON == "" {
		policyJSON = "{}"
	}
	g := &DeviceGroup{
		ID:          uuid.NewString(),
		Name:        strings.TrimSpace(name),
		Description: strings.TrimSpace(desc),
		Color:       color,
		PolicyJSON:  policyJSON,
		CreatedAt:   time.Now().UTC(),
	}
	_, err := s.db.Exec(
		`INSERT INTO device_groups (id, name, description, color, policy_json, created_at) VALUES (?, ?, ?, ?, ?, ?)`,
		g.ID, g.Name, g.Description, g.Color, g.PolicyJSON, g.CreatedAt.Format(time.RFC3339Nano),
	)
	return g, err
}

func (s *Store) ListGroups() ([]DeviceGroup, error) {
	rows, err := s.db.Query(`
		SELECT g.id, g.name, g.description, g.color, g.policy_json, g.created_at,
		       (SELECT COUNT(*) FROM devices d WHERE d.group_id = g.id AND d.revoked = 0) AS device_count
		FROM device_groups g ORDER BY g.name ASC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]DeviceGroup, 0)
	for rows.Next() {
		var g DeviceGroup
		var ts string
		if err := rows.Scan(&g.ID, &g.Name, &g.Description, &g.Color, &g.PolicyJSON, &ts, &g.DeviceCount); err != nil {
			return nil, err
		}
		g.CreatedAt, _ = time.Parse(time.RFC3339Nano, ts)
		out = append(out, g)
	}
	return out, nil
}

func (s *Store) DeleteGroup(id string) error {
	_, _ = s.db.Exec(`UPDATE devices SET group_id = '' WHERE group_id = ?`, id)
	_, err := s.db.Exec(`DELETE FROM device_groups WHERE id = ?`, id)
	return err
}

func (s *Store) CreateEnrollmentToken(token, label, groupID, createdBy string, maxUses int, ttl time.Duration) (*EnrollmentToken, error) {
	if maxUses <= 0 {
		maxUses = 1
	}
	now := time.Now().UTC()
	et := &EnrollmentToken{
		Token:     token,
		Label:     label,
		GroupID:   groupID,
		MaxUses:   maxUses,
		Uses:      0,
		CreatedBy: createdBy,
		ExpiresAt: now.Add(ttl),
		Revoked:   false,
		CreatedAt: now,
	}
	_, err := s.db.Exec(
		`INSERT INTO enrollment_tokens (token, label, group_id, max_uses, uses, created_by, expires_at, revoked, created_at)
		 VALUES (?, ?, ?, ?, 0, ?, ?, 0, ?)`,
		et.Token, et.Label, et.GroupID, et.MaxUses, et.CreatedBy, et.ExpiresAt.Format(time.RFC3339Nano), et.CreatedAt.Format(time.RFC3339Nano),
	)
	return et, err
}

func (s *Store) ListEnrollmentTokens() ([]EnrollmentToken, error) {
	rows, err := s.db.Query(`SELECT token, label, group_id, max_uses, uses, created_by, expires_at, revoked, created_at FROM enrollment_tokens ORDER BY created_at DESC LIMIT 100`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]EnrollmentToken, 0)
	for rows.Next() {
		var et EnrollmentToken
		var rev int
		var expStr, crStr string
		if err := rows.Scan(&et.Token, &et.Label, &et.GroupID, &et.MaxUses, &et.Uses, &et.CreatedBy, &expStr, &rev, &crStr); err != nil {
			return nil, err
		}
		et.Revoked = rev == 1
		et.ExpiresAt, _ = time.Parse(time.RFC3339Nano, expStr)
		et.CreatedAt, _ = time.Parse(time.RFC3339Nano, crStr)
		out = append(out, et)
	}
	return out, nil
}

func (s *Store) RevokeEnrollmentToken(token string) error {
	_, err := s.db.Exec(`UPDATE enrollment_tokens SET revoked = 1 WHERE token = ?`, token)
	return err
}

func (s *Store) ConsumeEnrollmentToken(token string) (*EnrollmentToken, error) {
	var et EnrollmentToken
	var rev int
	var expStr, crStr string
	err := s.db.QueryRow(
		`SELECT token, label, group_id, max_uses, uses, created_by, expires_at, revoked, created_at FROM enrollment_tokens WHERE token = ?`,
		strings.TrimSpace(token),
	).Scan(&et.Token, &et.Label, &et.GroupID, &et.MaxUses, &et.Uses, &et.CreatedBy, &expStr, &rev, &crStr)
	if err != nil {
		return nil, errors.New("invalid enrollment token")
	}
	et.Revoked = rev == 1
	et.ExpiresAt, _ = time.Parse(time.RFC3339Nano, expStr)
	et.CreatedAt, _ = time.Parse(time.RFC3339Nano, crStr)
	if et.Revoked {
		return nil, errors.New("enrollment token has been revoked")
	}
	if time.Now().UTC().After(et.ExpiresAt) {
		return nil, errors.New("enrollment token has expired")
	}
	if et.Uses >= et.MaxUses {
		return nil, errors.New("enrollment token usage limit reached")
	}
	_, err = s.db.Exec(`UPDATE enrollment_tokens SET uses = uses + 1 WHERE token = ?`, et.Token)
	if err != nil {
		return nil, err
	}
	et.Uses++
	return &et, nil
}

// ---------------- Devices ----------------

func (s *Store) CreateDevice(d *Device) error {
	labelsBytes, _ := json.Marshal(d.Labels)
	if len(labelsBytes) == 0 || string(labelsBytes) == "null" {
		labelsBytes = []byte("[]")
	}
	if d.PolicyJSON == "" {
		d.PolicyJSON = `{"telemetry_interval_sec":30,"location_interval_sec":60,"allow_remote_shell":true,"allow_root_shell":false}`
	}
	now := time.Now().UTC()
	d.EnrolledAt = now
	d.LastSeenAt = &now
	_, err := s.db.Exec(
		`INSERT INTO devices (id, name, platform, group_id, labels_json, manufacturer, model, os_version, security_patch, arch, root_status, device_owner, app_version, secret_enc, identity_hash, status, lost_mode, lost_message, policy_json, last_ip, last_seen_at, enrolled_at, revoked)
		 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, '', ?, ?, ?, ?, 0)`,
		d.ID, d.Name, d.Platform, d.GroupID, string(labelsBytes), d.Manufacturer, d.Model, d.OSVersion, d.SecurityPatch,
		d.Arch, d.RootStatus, boolToInt(d.DeviceOwner), d.AppVersion, d.SecretEnc, d.IdentityHash, "enrolled", d.PolicyJSON,
		d.LastIP, now.Format(time.RFC3339Nano), now.Format(time.RFC3339Nano),
	)
	return err
}

func (s *Store) GetDevice(id string) (*Device, error) {
	row := s.db.QueryRow(
		`SELECT id, name, platform, group_id, labels_json, manufacturer, model, os_version, security_patch, arch, root_status, device_owner, app_version, secret_enc, identity_hash, status, lost_mode, lost_message, policy_json, last_ip, last_seen_at, enrolled_at, revoked
		 FROM devices WHERE id = ?`, id,
	)
	d, err := scanDeviceRow(row)
	if err != nil {
		return nil, err
	}
	d.LatestTelemetry, _ = s.GetLatestTelemetry(d.ID)
	d.LatestLocation, _ = s.GetLatestLocation(d.ID)
	return d, nil
}

func (s *Store) ListDevices(includeRevoked bool) ([]Device, error) {
	q := `SELECT id, name, platform, group_id, labels_json, manufacturer, model, os_version, security_patch, arch, root_status, device_owner, app_version, secret_enc, identity_hash, status, lost_mode, lost_message, policy_json, last_ip, last_seen_at, enrolled_at, revoked
	      FROM devices`
	if !includeRevoked {
		q += ` WHERE revoked = 0`
	}
	q += ` ORDER BY enrolled_at DESC`
	rows, err := s.db.Query(q)
	if err != nil {
		return nil, err
	}
	out := make([]Device, 0)
	for rows.Next() {
		d, err := scanDeviceRows(rows)
		if err != nil {
			_ = rows.Close()
			return nil, err
		}
		out = append(out, *d)
	}
	_ = rows.Close()
	for i := range out {
		out[i].LatestTelemetry, _ = s.GetLatestTelemetry(out[i].ID)
		out[i].LatestLocation, _ = s.GetLatestLocation(out[i].ID)
	}
	return out, nil
}

func (s *Store) TouchDevice(id, ip, osVersion, securityPatch, rootStatus, appVersion string, deviceOwner bool) error {
	now := time.Now().UTC().Format(time.RFC3339Nano)
	_, err := s.db.Exec(
		`UPDATE devices SET last_seen_at = ?, last_ip = CASE WHEN ? != '' THEN ? ELSE last_ip END,
		 os_version = CASE WHEN ? != '' THEN ? ELSE os_version END,
		 security_patch = CASE WHEN ? != '' THEN ? ELSE security_patch END,
		 root_status = CASE WHEN ? != '' THEN ? ELSE root_status END,
		 app_version = CASE WHEN ? != '' THEN ? ELSE app_version END,
		 device_owner = ? WHERE id = ?`,
		now, ip, ip, osVersion, osVersion, securityPatch, securityPatch, rootStatus, rootStatus, appVersion, appVersion, boolToInt(deviceOwner), id,
	)
	return err
}

func (s *Store) UpdateDeviceMeta(id, name, groupID string, labels []string, policyJSON string) error {
	labelsBytes, _ := json.Marshal(labels)
	if len(labelsBytes) == 0 || string(labelsBytes) == "null" {
		labelsBytes = []byte("[]")
	}
	_, err := s.db.Exec(
		`UPDATE devices SET name = ?, group_id = ?, labels_json = ?, policy_json = CASE WHEN ? != '' THEN ? ELSE policy_json END WHERE id = ?`,
		name, groupID, string(labelsBytes), policyJSON, policyJSON, id,
	)
	return err
}

func (s *Store) SetDeviceLostMode(id string, enabled bool, message string) error {
	_, err := s.db.Exec(`UPDATE devices SET lost_mode = ?, lost_message = ? WHERE id = ?`, boolToInt(enabled), message, id)
	return err
}

func (s *Store) RevokeDevice(id string) error {
	_, err := s.db.Exec(`UPDATE devices SET revoked = 1, status = 'revoked' WHERE id = ?`, id)
	return err
}

func (s *Store) ReactivateDevice(id string) error {
	_, err := s.db.Exec(`UPDATE devices SET revoked = 0, status = 'enrolled' WHERE id = ?`, id)
	return err
}

func (s *Store) AckAllSecurityEvents() error {
	_, err := s.db.Exec(`UPDATE security_events SET acknowledged = 1 WHERE acknowledged = 0`)
	return err
}

func (s *Store) DeleteDevice(id string) error {
	_, err := s.db.Exec(`DELETE FROM devices WHERE id = ?`, id)
	return err
}

// ---------------- Telemetry & Location ----------------

func (s *Store) InsertTelemetry(t *TelemetrySample) error {
	appsBytes, _ := json.Marshal(t.RunningApps)
	if len(appsBytes) == 0 || string(appsBytes) == "null" {
		appsBytes = []byte("[]")
	}
	if t.ExtraJSON == "" {
		t.ExtraJSON = "{}"
	}
	if t.RecordedAt.IsZero() {
		t.RecordedAt = time.Now().UTC()
	}
	res, err := s.db.Exec(
		`INSERT INTO telemetry_samples (device_id, battery_pct, charging, battery_temp, battery_health, ram_used_mb, ram_total_mb, storage_used_mb, storage_total_mb, cpu_pct, wifi_ssid, network_type, signal_dbm, running_apps_json, extra_json, recorded_at)
		 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		t.DeviceID, t.BatteryPct, boolToInt(t.Charging), t.BatteryTemp, t.BatteryHealth,
		t.RAMUsedMB, t.RAMTotalMB, t.StorageUsedMB, t.StorageTotalMB, t.CPUPct,
		t.WifiSSID, t.NetworkType, t.SignalDBM, string(appsBytes), t.ExtraJSON, t.RecordedAt.Format(time.RFC3339Nano),
	)
	if err == nil {
		t.ID, _ = res.LastInsertId()
	}
	return err
}

func (s *Store) GetLatestTelemetry(deviceID string) (*TelemetrySample, error) {
	samples, err := s.GetTelemetryHistory(deviceID, 1)
	if err != nil || len(samples) == 0 {
		return nil, err
	}
	return &samples[0], nil
}

func (s *Store) GetTelemetryHistory(deviceID string, limit int) ([]TelemetrySample, error) {
	if limit <= 0 || limit > 500 {
		limit = 60
	}
	rows, err := s.db.Query(
		`SELECT id, device_id, battery_pct, charging, battery_temp, battery_health, ram_used_mb, ram_total_mb, storage_used_mb, storage_total_mb, cpu_pct, wifi_ssid, network_type, signal_dbm, running_apps_json, extra_json, recorded_at
		 FROM telemetry_samples WHERE device_id = ? ORDER BY recorded_at DESC LIMIT ?`, deviceID, limit,
	)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]TelemetrySample, 0)
	for rows.Next() {
		var t TelemetrySample
		var chg int
		var appsStr, tsStr string
		if err := rows.Scan(&t.ID, &t.DeviceID, &t.BatteryPct, &chg, &t.BatteryTemp, &t.BatteryHealth,
			&t.RAMUsedMB, &t.RAMTotalMB, &t.StorageUsedMB, &t.StorageTotalMB, &t.CPUPct,
			&t.WifiSSID, &t.NetworkType, &t.SignalDBM, &appsStr, &t.ExtraJSON, &tsStr); err != nil {
			return nil, err
		}
		t.Charging = chg == 1
		_ = json.Unmarshal([]byte(appsStr), &t.RunningApps)
		if t.RunningApps == nil {
			t.RunningApps = []string{}
		}
		t.RecordedAt, _ = time.Parse(time.RFC3339Nano, tsStr)
		out = append(out, t)
	}
	return out, nil
}

func (s *Store) InsertLocation(loc *LocationPoint) ([]SecurityEvent, error) {
	if loc.RecordedAt.IsZero() {
		loc.RecordedAt = time.Now().UTC()
	}
	res, err := s.db.Exec(
		`INSERT INTO location_points (device_id, lat, lng, accuracy_m, speed_mps, bearing, provider, recorded_at)
		 VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
		loc.DeviceID, loc.Lat, loc.Lng, loc.AccuracyM, loc.SpeedMPS, loc.Bearing, loc.Provider, loc.RecordedAt.Format(time.RFC3339Nano),
	)
	if err != nil {
		return nil, err
	}
	loc.ID, _ = res.LastInsertId()
	events := s.evaluateGeofences(loc)
	return events, nil
}

func (s *Store) GetLatestLocation(deviceID string) (*LocationPoint, error) {
	pts, err := s.GetLocationHistory(deviceID, 1)
	if err != nil || len(pts) == 0 {
		return nil, err
	}
	return &pts[0], nil
}

func (s *Store) GetLocationHistory(deviceID string, limit int) ([]LocationPoint, error) {
	if limit <= 0 || limit > 1000 {
		limit = 200
	}
	rows, err := s.db.Query(
		`SELECT id, device_id, lat, lng, accuracy_m, speed_mps, bearing, provider, recorded_at
		 FROM location_points WHERE device_id = ? ORDER BY recorded_at DESC LIMIT ?`, deviceID, limit,
	)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]LocationPoint, 0)
	for rows.Next() {
		var p LocationPoint
		var tsStr string
		if err := rows.Scan(&p.ID, &p.DeviceID, &p.Lat, &p.Lng, &p.AccuracyM, &p.SpeedMPS, &p.Bearing, &p.Provider, &tsStr); err != nil {
			return nil, err
		}
		p.RecordedAt, _ = time.Parse(time.RFC3339Nano, tsStr)
		out = append(out, p)
	}
	return out, nil
}

// ---------------- Geofences & Proximity ----------------

func (s *Store) CreateGeofence(g *Geofence) error {
	g.ID = uuid.NewString()
	g.CreatedAt = time.Now().UTC()
	_, err := s.db.Exec(
		`INSERT INTO geofences (id, name, device_id, group_id, lat, lng, radius_m, notify_enter, notify_exit, active, created_at)
		 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)`,
		g.ID, g.Name, g.DeviceID, g.GroupID, g.Lat, g.Lng, g.RadiusM, boolToInt(g.NotifyEnter), boolToInt(g.NotifyExit), g.CreatedAt.Format(time.RFC3339Nano),
	)
	return err
}

func (s *Store) ListGeofences() ([]Geofence, error) {
	rows, err := s.db.Query(`SELECT id, name, device_id, group_id, lat, lng, radius_m, notify_enter, notify_exit, active, created_at FROM geofences ORDER BY created_at DESC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]Geofence, 0)
	for rows.Next() {
		var g Geofence
		var ne, nx, act int
		var ts string
		if err := rows.Scan(&g.ID, &g.Name, &g.DeviceID, &g.GroupID, &g.Lat, &g.Lng, &g.RadiusM, &ne, &nx, &act, &ts); err != nil {
			return nil, err
		}
		g.NotifyEnter, g.NotifyExit, g.Active = ne == 1, nx == 1, act == 1
		g.CreatedAt, _ = time.Parse(time.RFC3339Nano, ts)
		out = append(out, g)
	}
	return out, nil
}

func (s *Store) DeleteGeofence(id string) error {
	_, _ = s.db.Exec(`DELETE FROM device_geofence_state WHERE geofence_id = ?`, id)
	_, err := s.db.Exec(`DELETE FROM geofences WHERE id = ?`, id)
	return err
}

func (s *Store) evaluateGeofences(loc *LocationPoint) []SecurityEvent {
	var groupID string
	_ = s.db.QueryRow(`SELECT group_id FROM devices WHERE id = ?`, loc.DeviceID).Scan(&groupID)
	fences, err := s.ListGeofences()
	if err != nil {
		return nil
	}
	var triggered []SecurityEvent
	for _, f := range fences {
		if !f.Active {
			continue
		}
		if f.DeviceID != "" && f.DeviceID != loc.DeviceID {
			continue
		}
		if f.GroupID != "" && f.GroupID != groupID {
			continue
		}
		dist := haversineMeters(loc.Lat, loc.Lng, f.Lat, f.Lng)
		nowInside := dist <= f.RadiusM

		var prevInside int
		err := s.db.QueryRow(`SELECT inside FROM device_geofence_state WHERE device_id = ? AND geofence_id = ?`, loc.DeviceID, f.ID).Scan(&prevInside)
		hasPrev := err == nil
		_, _ = s.db.Exec(
			`INSERT INTO device_geofence_state (device_id, geofence_id, inside, updated_at) VALUES (?, ?, ?, ?)
			 ON CONFLICT(device_id, geofence_id) DO UPDATE SET inside = excluded.inside, updated_at = excluded.updated_at`,
			loc.DeviceID, f.ID, boolToInt(nowInside), time.Now().UTC().Format(time.RFC3339Nano),
		)

		if !hasPrev {
			continue
		}
		wasInside := prevInside == 1
		if !wasInside && nowInside && f.NotifyEnter {
			ev, _ := s.CreateSecurityEvent(loc.DeviceID, "info", "geofence_enter",
				fmt.Sprintf("Entered geofence: %s", f.Name),
				map[string]any{"geofence_id": f.ID, "distance_m": math.Round(dist), "lat": loc.Lat, "lng": loc.Lng})
			if ev != nil {
				triggered = append(triggered, *ev)
			}
		} else if wasInside && !nowInside && f.NotifyExit {
			ev, _ := s.CreateSecurityEvent(loc.DeviceID, "warning", "geofence_exit",
				fmt.Sprintf("Departed geofence: %s", f.Name),
				map[string]any{"geofence_id": f.ID, "distance_m": math.Round(dist), "lat": loc.Lat, "lng": loc.Lng})
			if ev != nil {
				triggered = append(triggered, *ev)
			}
		}
	}
	return triggered
}

func haversineMeters(lat1, lng1, lat2, lng2 float64) float64 {
	const earthR = 6371000.0
	dLat := (lat2 - lat1) * math.Pi / 180.0
	dLng := (lng2 - lng1) * math.Pi / 180.0
	a := math.Sin(dLat/2)*math.Sin(dLat/2) +
		math.Cos(lat1*math.Pi/180.0)*math.Cos(lat2*math.Pi/180.0)*math.Sin(dLng/2)*math.Sin(dLng/2)
	return earthR * 2 * math.Atan2(math.Sqrt(a), math.Sqrt(1-a))
}

// ---------------- Commands & Remote Sessions ----------------

func (s *Store) CreateCommand(c *Command) error {
	c.ID = uuid.NewString()
	now := time.Now().UTC()
	c.CreatedAt = now
	c.UpdatedAt = now
	if c.Status == "" {
		c.Status = "queued"
	}
	if c.PayloadJSON == "" {
		c.PayloadJSON = "{}"
	}
	_, err := s.db.Exec(
		`INSERT INTO commands (id, device_id, issued_by, actor_email, type, payload_json, requires_root, status, stdout, stderr, exit_code, created_at, updated_at)
		 VALUES (?, ?, ?, ?, ?, ?, ?, ?, '', '', 0, ?, ?)`,
		c.ID, c.DeviceID, c.IssuedBy, c.ActorEmail, c.Type, c.PayloadJSON, boolToInt(c.RequiresRoot), c.Status,
		now.Format(time.RFC3339Nano), now.Format(time.RFC3339Nano),
	)
	return err
}

func (s *Store) UpdateCommandResult(id, status, stdout, stderr string, exitCode int) error {
	_, err := s.db.Exec(
		`UPDATE commands SET status = ?, stdout = ?, stderr = ?, exit_code = ?, updated_at = ? WHERE id = ?`,
		status, stdout, stderr, exitCode, time.Now().UTC().Format(time.RFC3339Nano), id,
	)
	return err
}

func (s *Store) ListCommands(deviceID string, limit int) ([]Command, error) {
	if limit <= 0 || limit > 200 {
		limit = 50
	}
	rows, err := s.db.Query(
		`SELECT id, device_id, issued_by, actor_email, type, payload_json, requires_root, status, stdout, stderr, exit_code, created_at, updated_at
		 FROM commands WHERE device_id = ? ORDER BY created_at DESC LIMIT ?`, deviceID, limit,
	)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]Command, 0)
	for rows.Next() {
		var c Command
		var rr int
		var cr, up string
		if err := rows.Scan(&c.ID, &c.DeviceID, &c.IssuedBy, &c.ActorEmail, &c.Type, &c.PayloadJSON, &rr, &c.Status, &c.Stdout, &c.Stderr, &c.ExitCode, &cr, &up); err != nil {
			return nil, err
		}
		c.RequiresRoot = rr == 1
		c.CreatedAt, _ = time.Parse(time.RFC3339Nano, cr)
		c.UpdatedAt, _ = time.Parse(time.RFC3339Nano, up)
		out = append(out, c)
	}
	return out, nil
}

func (s *Store) ListPendingCommands(deviceID string) ([]Command, error) {
	rows, err := s.db.Query(
		`SELECT id, device_id, issued_by, actor_email, type, payload_json, requires_root, status, stdout, stderr, exit_code, created_at, updated_at
		 FROM commands WHERE device_id = ? AND status = 'queued' ORDER BY created_at ASC`, deviceID,
	)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]Command, 0)
	for rows.Next() {
		var c Command
		var rr int
		var cr, up string
		if err := rows.Scan(&c.ID, &c.DeviceID, &c.IssuedBy, &c.ActorEmail, &c.Type, &c.PayloadJSON, &rr, &c.Status, &c.Stdout, &c.Stderr, &c.ExitCode, &cr, &up); err != nil {
			return nil, err
		}
		c.RequiresRoot = rr == 1
		c.CreatedAt, _ = time.Parse(time.RFC3339Nano, cr)
		c.UpdatedAt, _ = time.Parse(time.RFC3339Nano, up)
		out = append(out, c)
	}
	return out, nil
}

func (s *Store) CreateRemoteSession(rs *RemoteSession) error {
	rs.ID = uuid.NewString()
	rs.CreatedAt = time.Now().UTC()
	if rs.Status == "" {
		rs.Status = "pending_consent"
	}
	if rs.ConfigJSON == "" {
		rs.ConfigJSON = "{}"
	}
	_, err := s.db.Exec(
		`INSERT INTO remote_sessions (id, device_id, session_type, initiated_by, status, consent_required, config_json, created_at)
		 VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
		rs.ID, rs.DeviceID, rs.SessionType, rs.InitiatedBy, rs.Status, boolToInt(rs.ConsentRequired), rs.ConfigJSON, rs.CreatedAt.Format(time.RFC3339Nano),
	)
	return err
}

func (s *Store) UpdateRemoteSessionStatus(id, status string) error {
	if status == "ended" || status == "denied" {
		_, err := s.db.Exec(`UPDATE remote_sessions SET status = ?, ended_at = ? WHERE id = ?`, status, time.Now().UTC().Format(time.RFC3339Nano), id)
		return err
	}
	_, err := s.db.Exec(`UPDATE remote_sessions SET status = ? WHERE id = ?`, status, id)
	return err
}

func (s *Store) GetRemoteSession(id string) (*RemoteSession, error) {
	var rs RemoteSession
	var cr int
	var createdStr string
	var ended sql.NullString
	err := s.db.QueryRow(
		`SELECT id, device_id, session_type, initiated_by, status, consent_required, config_json, created_at, ended_at
		 FROM remote_sessions WHERE id = ?`, id,
	).Scan(&rs.ID, &rs.DeviceID, &rs.SessionType, &rs.InitiatedBy, &rs.Status, &cr, &rs.ConfigJSON, &createdStr, &ended)
	if err != nil {
		return nil, err
	}
	rs.ConsentRequired = cr == 1
	rs.CreatedAt, _ = time.Parse(time.RFC3339Nano, createdStr)
	if ended.Valid && ended.String != "" {
		t, _ := time.Parse(time.RFC3339Nano, ended.String)
		rs.EndedAt = &t
	}
	return &rs, nil
}

func (s *Store) ListActiveRemoteSessions(deviceID string) ([]RemoteSession, error) {
	db := s.getDB()
	rows, err := db.Query(
		`SELECT id, device_id, session_type, initiated_by, status, consent_required, config_json, created_at, ended_at
		 FROM remote_sessions WHERE device_id = ? AND status IN ('active', 'pending_consent') ORDER BY created_at DESC`, deviceID,
	)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]RemoteSession, 0)
	for rows.Next() {
		var rs RemoteSession
		var cr int
		var createdStr string
		var ended sql.NullString
		if err := rows.Scan(&rs.ID, &rs.DeviceID, &rs.SessionType, &rs.InitiatedBy, &rs.Status, &cr, &rs.ConfigJSON, &createdStr, &ended); err != nil {
			return nil, err
		}
		rs.ConsentRequired = cr == 1
		rs.CreatedAt, _ = time.Parse(time.RFC3339Nano, createdStr)
		if ended.Valid && ended.String != "" {
			t, _ := time.Parse(time.RFC3339Nano, ended.String)
			rs.EndedAt = &t
		}
		out = append(out, rs)
	}
	return out, nil
}

// EndActiveRemoteSessionsForDevice cleanly terminates any lingering active/pending sessions
// for a device (optionally preserving one excludeSessionID) and returns the closed session IDs.
func (s *Store) EndActiveRemoteSessionsForDevice(deviceID string, excludeSessionID string) ([]string, error) {
	active, err := s.ListActiveRemoteSessions(deviceID)
	if err != nil {
		return nil, err
	}
	now := time.Now().UTC().Format(time.RFC3339Nano)
	closed := make([]string, 0, len(active))
	db := s.getDB()
	for _, rs := range active {
		if excludeSessionID != "" && rs.ID == excludeSessionID {
			continue
		}
		if _, err := db.Exec(
			`UPDATE remote_sessions SET status = 'ended', ended_at = ? WHERE id = ?`,
			now, rs.ID,
		); err == nil {
			closed = append(closed, rs.ID)
		}
	}
	return closed, nil
}

func (s *Store) ListRemoteSessions(deviceID string) ([]RemoteSession, error) {
	rows, err := s.db.Query(
		`SELECT id, device_id, session_type, initiated_by, status, consent_required, config_json, created_at, ended_at
		 FROM remote_sessions WHERE device_id = ? ORDER BY created_at DESC LIMIT 30`, deviceID,
	)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]RemoteSession, 0)
	for rows.Next() {
		var rs RemoteSession
		var cr int
		var createdStr string
		var ended sql.NullString
		if err := rows.Scan(&rs.ID, &rs.DeviceID, &rs.SessionType, &rs.InitiatedBy, &rs.Status, &cr, &rs.ConfigJSON, &createdStr, &ended); err != nil {
			return nil, err
		}
		rs.ConsentRequired = cr == 1
		rs.CreatedAt, _ = time.Parse(time.RFC3339Nano, createdStr)
		if ended.Valid && ended.String != "" {
			t, _ := time.Parse(time.RFC3339Nano, ended.String)
			rs.EndedAt = &t
		}
		out = append(out, rs)
	}
	return out, nil
}

// ---------------- Security Events & Settings ----------------

func (s *Store) CreateSecurityEvent(deviceID, severity, eventType, title string, details any) (*SecurityEvent, error) {
	detBytes, _ := json.Marshal(details)
	if len(detBytes) == 0 || string(detBytes) == "null" {
		detBytes = []byte("{}")
	}
	now := time.Now().UTC()
	res, err := s.db.Exec(
		`INSERT INTO security_events (device_id, severity, event_type, title, details_json, acknowledged, created_at)
		 VALUES (?, ?, ?, ?, ?, 0, ?)`,
		deviceID, severity, eventType, title, string(detBytes), now.Format(time.RFC3339Nano),
	)
	if err != nil {
		return nil, err
	}
	id, _ := res.LastInsertId()
	return &SecurityEvent{
		ID:          id,
		DeviceID:    deviceID,
		Severity:    severity,
		EventType:   eventType,
		Title:       title,
		DetailsJSON: string(detBytes),
		CreatedAt:   now,
	}, nil
}

func (s *Store) ListSecurityEvents(deviceID string, limit int) ([]SecurityEvent, error) {
	if limit <= 0 || limit > 300 {
		limit = 100
	}
	q := `SELECT e.id, e.device_id, COALESCE(d.name, ''), e.severity, e.event_type, e.title, e.details_json, e.acknowledged, e.created_at
	      FROM security_events e LEFT JOIN devices d ON d.id = e.device_id`
	args := []any{}
	if deviceID != "" {
		q += ` WHERE e.device_id = ?`
		args = append(args, deviceID)
	}
	q += ` ORDER BY e.created_at DESC LIMIT ?`
	args = append(args, limit)
	rows, err := s.db.Query(q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]SecurityEvent, 0)
	for rows.Next() {
		var e SecurityEvent
		var ack int
		var ts string
		if err := rows.Scan(&e.ID, &e.DeviceID, &e.DeviceName, &e.Severity, &e.EventType, &e.Title, &e.DetailsJSON, &ack, &ts); err != nil {
			return nil, err
		}
		e.Acknowledged = ack == 1
		e.CreatedAt, _ = time.Parse(time.RFC3339Nano, ts)
		out = append(out, e)
	}
	return out, nil
}

func (s *Store) AckSecurityEvent(id int64) error {
	_, err := s.db.Exec(`UPDATE security_events SET acknowledged = 1 WHERE id = ?`, id)
	return err
}

func (s *Store) SetSetting(key, value string) error {
	_, err := s.db.Exec(
		`INSERT INTO settings (key, value, updated_at) VALUES (?, ?, ?)
		 ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at`,
		key, value, time.Now().UTC().Format(time.RFC3339Nano),
	)
	return err
}

func (s *Store) GetSetting(key string) (string, bool) {
	var v string
	if err := s.db.QueryRow(`SELECT value FROM settings WHERE key = ?`, key).Scan(&v); err != nil {
		return "", false
	}
	return v, true
}

// ---------------- Helpers ----------------

func boolToInt(b bool) int {
	if b {
		return 1
	}
	return 0
}

type scanner interface {
	Scan(dest ...any) error
}

func scanDevice(sc scanner) (*Device, error) {
	var d Device
	var labelsStr, enrolledStr string
	var lastSeen sql.NullString
	var devOwner, lostMode, revoked int
	err := sc.Scan(
		&d.ID, &d.Name, &d.Platform, &d.GroupID, &labelsStr, &d.Manufacturer, &d.Model,
		&d.OSVersion, &d.SecurityPatch, &d.Arch, &d.RootStatus, &devOwner, &d.AppVersion,
		&d.SecretEnc, &d.IdentityHash, &d.Status, &lostMode, &d.LostMessage, &d.PolicyJSON,
		&d.LastIP, &lastSeen, &enrolledStr, &revoked,
	)
	if err != nil {
		return nil, err
	}
	d.DeviceOwner = devOwner == 1
	d.LostMode = lostMode == 1
	d.Revoked = revoked == 1
	_ = json.Unmarshal([]byte(labelsStr), &d.Labels)
	if d.Labels == nil {
		d.Labels = []string{}
	}
	d.EnrolledAt, _ = time.Parse(time.RFC3339Nano, enrolledStr)
	if lastSeen.Valid && lastSeen.String != "" {
		t, _ := time.Parse(time.RFC3339Nano, lastSeen.String)
		d.LastSeenAt = &t
	}
	return &d, nil
}

func scanDeviceRow(r *sql.Row) (*Device, error)   { return scanDevice(r) }
func scanDeviceRows(r *sql.Rows) (*Device, error) { return scanDevice(r) }
