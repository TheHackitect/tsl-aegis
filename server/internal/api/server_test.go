package api_test

import (
	"bytes"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/TheHackitect/tsl-aegis/server/internal/api"
	"github.com/TheHackitect/tsl-aegis/server/internal/config"
	"github.com/TheHackitect/tsl-aegis/server/internal/security"
	"github.com/TheHackitect/tsl-aegis/server/internal/storage"
	"github.com/gorilla/websocket"
)

func setupTestServer(t *testing.T) (*httptest.Server, *storage.Store) {
	t.Helper()
	dir := t.TempDir()
	cfg := &config.Config{
		BindAddr:            "127.0.0.1:0",
		DataDir:             dir,
		PublicURL:           "http://127.0.0.1",
		JWTSecret:           security.RandomHex(32),
		EncKeyHex:           security.RandomHex(32),
		AccessTokenTTLMin:   15,
		RefreshTokenTTLDays: 7,
		RateLimitRPM:        1000,
	}
	store, err := storage.Open(dir)
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = store.Close() })
	srv, err := api.NewServer(cfg, store)
	if err != nil {
		t.Fatalf("new server: %v", err)
	}
	ts := httptest.NewServer(srv.Handler())
	t.Cleanup(ts.Close)
	return ts, store
}

func doJSON(t *testing.T, method, url, bearer string, body any) (*http.Response, map[string]any) {
	t.Helper()
	var r io.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		r = bytes.NewReader(b)
	}
	req, err := http.NewRequest(method, url, r)
	if err != nil {
		t.Fatalf("new req: %v", err)
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if bearer != "" {
		req.Header.Set("Authorization", "Bearer "+bearer)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("http %s %s: %v", method, url, err)
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(resp.Body)
	var out map[string]any
	_ = json.Unmarshal(raw, &out)
	return resp, out
}

func doDeviceSigned(t *testing.T, method, baseURL, path, deviceID, secret, nonce string, body any) (*http.Response, map[string]any) {
	t.Helper()
	var bodyBytes []byte
	if body != nil {
		bodyBytes, _ = json.Marshal(body)
	}
	ts := strconv.FormatInt(time.Now().Unix(), 10)
	sig := security.ComputeDeviceSignature(secret, method, path, ts, nonce, bodyBytes)
	req, err := http.NewRequest(method, baseURL+path, bytes.NewReader(bodyBytes))
	if err != nil {
		t.Fatalf("new device req: %v", err)
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("X-Device-ID", deviceID)
	req.Header.Set("X-Device-Timestamp", ts)
	req.Header.Set("X-Device-Nonce", nonce)
	req.Header.Set("X-Device-Signature", sig)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("device http: %v", err)
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(resp.Body)
	var out map[string]any
	_ = json.Unmarshal(raw, &out)
	return resp, out
}

func TestEndToEndLifecycleSecurityAndRealtime(t *testing.T) {
	ts, _ := setupTestServer(t)

	// 1. Setup status -> uninitialized
	resp, body := doJSON(t, "GET", ts.URL+"/api/v1/auth/setup-status", "", nil)
	if resp.StatusCode != 200 || body["initialized"] != false {
		t.Fatalf("expected uninitialized server, got %d %v", resp.StatusCode, body)
	}

	// 2. Initial super_admin setup
	resp, body = doJSON(t, "POST", ts.URL+"/api/v1/auth/setup", "", map[string]any{
		"email":    "founder@tslweb.site",
		"name":     "TSL Founder",
		"password": "StrongPassword!2026",
	})
	if resp.StatusCode != 200 {
		t.Fatalf("setup failed: %d %v", resp.StatusCode, body)
	}
	accessToken := body["access_token"].(string)
	refreshToken := body["refresh_token"].(string)

	// Duplicate setup must be rejected
	resp, _ = doJSON(t, "POST", ts.URL+"/api/v1/auth/setup", "", map[string]any{
		"email": "attacker@evil.test", "name": "Bad", "password": "StrongPassword!2026",
	})
	if resp.StatusCode != http.StatusConflict {
		t.Fatalf("expected 409 on second setup, got %d", resp.StatusCode)
	}

	// 3. Refresh token rotation & replay prevention
	resp, refBody := doJSON(t, "POST", ts.URL+"/api/v1/auth/refresh", "", map[string]any{"refresh_token": refreshToken})
	if resp.StatusCode != 200 || refBody["access_token"].(string) == "" {
		t.Fatalf("refresh failed: %d %v", resp.StatusCode, refBody)
	}
	accessToken = refBody["access_token"].(string)
	// Reusing old refresh token must fail
	resp, _ = doJSON(t, "POST", ts.URL+"/api/v1/auth/refresh", "", map[string]any{"refresh_token": refreshToken})
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 on reused refresh token, got %d", resp.StatusCode)
	}

	// 4. Create viewer user and verify RBAC enforcement
	resp, _ = doJSON(t, "POST", ts.URL+"/api/v1/users", accessToken, map[string]any{
		"email": "viewer@tslweb.site", "name": "Viewer", "password": "ViewerPassword!26", "role": "viewer",
	})
	if resp.StatusCode != 201 {
		t.Fatalf("create viewer failed: %d", resp.StatusCode)
	}
	resp, viewerLogin := doJSON(t, "POST", ts.URL+"/api/v1/auth/login", "", map[string]any{
		"email": "viewer@tslweb.site", "password": "ViewerPassword!26",
	})
	if resp.StatusCode != 200 {
		t.Fatalf("viewer login failed: %d", resp.StatusCode)
	}
	viewerToken := viewerLogin["access_token"].(string)
	resp, _ = doJSON(t, "POST", ts.URL+"/api/v1/enrollment-tokens", viewerToken, map[string]any{"label": "Nope"})
	if resp.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 for viewer creating enrollment token, got %d", resp.StatusCode)
	}

	// 5. Create enrollment token & enroll Android device
	resp, tokBody := doJSON(t, "POST", ts.URL+"/api/v1/enrollment-tokens", accessToken, map[string]any{
		"label": "S11+ Ultra Test", "max_uses": 1, "ttl_hours": 24,
	})
	if resp.StatusCode != 201 {
		t.Fatalf("create enrollment token failed: %d %v", resp.StatusCode, tokBody)
	}
	enrollCode := tokBody["token"].(map[string]any)["token"].(string)

	resp, enrollBody := doJSON(t, "POST", ts.URL+"/api/v1/device/enroll", "", map[string]any{
		"enrollment_token": enrollCode,
		"name":             "S11+ Ultra",
		"platform":         "android",
		"manufacturer":     "alps",
		"model":            "S11+ Ultra",
		"os_version":       "Android 10",
		"security_patch":   "2020-11-05",
		"arch":             "arm64-v8a",
		"root_status":      "rooted",
		"device_owner":     true,
		"app_version":      "1.0.0",
	})
	if resp.StatusCode != 201 {
		t.Fatalf("device enroll failed: %d %v", resp.StatusCode, enrollBody)
	}
	deviceID := enrollBody["device_id"].(string)
	deviceSecret := enrollBody["device_secret"].(string)

	// Second use of single-use token must fail
	resp, _ = doJSON(t, "POST", ts.URL+"/api/v1/device/enroll", "", map[string]any{"enrollment_token": enrollCode})
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 on exhausted enrollment token, got %d", resp.StatusCode)
	}

	// 6. Signed Telemetry + Replay attack test
	nonce := security.RandomHex(12)
	resp, _ = doDeviceSigned(t, "POST", ts.URL, "/api/v1/device/telemetry", deviceID, deviceSecret, nonce, map[string]any{
		"battery_pct": 12, "charging": false, "battery_temp": 34.5, "ram_used_mb": 1800, "ram_total_mb": 3800,
		"storage_used_mb": 17000, "storage_total_mb": 50000, "wifi_ssid": "TSL-Lab", "network_type": "WIFI", "root_status": "rooted",
	})
	if resp.StatusCode != 200 {
		t.Fatalf("telemetry failed: %d", resp.StatusCode)
	}
	// Replay same nonce -> must fail 401
	resp, _ = doDeviceSigned(t, "POST", ts.URL, "/api/v1/device/telemetry", deviceID, deviceSecret, nonce, map[string]any{
		"battery_pct": 12, "charging": false,
	})
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 on replayed nonce, got %d", resp.StatusCode)
	}

	// 7. Geofence + Proximity enter/exit detection
	resp, _ = doJSON(t, "POST", ts.URL+"/api/v1/geofences", accessToken, map[string]any{
		"name": "TSL HQ", "device_id": deviceID, "lat": 6.5244, "lng": 3.3792, "radius_m": 200, "notify_enter": true, "notify_exit": true,
	})
	if resp.StatusCode != 201 {
		t.Fatalf("create geofence failed: %d", resp.StatusCode)
	}
	// First point inside HQ (establishes initial state)
	resp, _ = doDeviceSigned(t, "POST", ts.URL, "/api/v1/device/location", deviceID, deviceSecret, security.RandomHex(12), map[string]any{
		"lat": 6.5244, "lng": 3.3792, "accuracy_m": 8.0, "provider": "gps",
	})
	if resp.StatusCode != 200 {
		t.Fatalf("location 1 failed: %d", resp.StatusCode)
	}
	// Second point outside HQ -> triggers geofence_exit event
	resp, locRes := doDeviceSigned(t, "POST", ts.URL, "/api/v1/device/location", deviceID, deviceSecret, security.RandomHex(12), map[string]any{
		"lat": 6.6000, "lng": 3.4500, "accuracy_m": 10.0, "provider": "gps",
	})
	if resp.StatusCode != 200 || locRes["geofence_events"].(float64) < 1 {
		t.Fatalf("expected geofence_exit event, got %d %v", resp.StatusCode, locRes)
	}

	// 8. WebSocket device connection + Command dispatch + Result reporting
	wsTS := strconv.FormatInt(time.Now().Unix(), 10)
	wsNonce := security.RandomHex(12)
	wsSig := security.ComputeDeviceSignature(deviceSecret, "GET", "/ws/device", wsTS, wsNonce, nil)
	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/ws/device?device_id=" + deviceID + "&ts=" + wsTS + "&nonce=" + wsNonce + "&sig=" + wsSig
	devConn, _, err := websocket.DefaultDialer.Dial(wsURL, nil)
	if err != nil {
		t.Fatalf("device ws dial failed: %v", err)
	}
	defer devConn.Close()

	resp, cmdBody := doJSON(t, "POST", ts.URL+"/api/v1/devices/"+deviceID+"/commands", accessToken, map[string]any{
		"type": "shell", "payload": map[string]any{"command": "uname -a"}, "requires_root": true,
	})
	if resp.StatusCode != 201 || cmdBody["delivered"] != true {
		t.Fatalf("expected command delivered over ws, got %d %v", resp.StatusCode, cmdBody)
	}
	cmdID := cmdBody["command"].(map[string]any)["id"].(string)

	_ = devConn.SetReadDeadline(time.Now().Add(3 * time.Second))
	_, msg, err := devConn.ReadMessage()
	if err != nil || !strings.Contains(string(msg), cmdID) {
		t.Fatalf("device did not receive command frame: err=%v msg=%s", err, string(msg))
	}

	// Report command output back
	resp, _ = doDeviceSigned(t, "POST", ts.URL, "/api/v1/device/commands/"+cmdID+"/result", deviceID, deviceSecret, security.RandomHex(12), map[string]any{
		"status": "completed", "stdout": "Linux S11+Ultra aarch64", "exit_code": 0,
	})
	if resp.StatusCode != 200 {
		t.Fatalf("command result failed: %d", resp.StatusCode)
	}

	// 9. List devices & fleet summary (verifies no SQLite cursor lock deadlock)
	resp, listRes := doJSON(t, "GET", ts.URL+"/api/v1/devices", accessToken, nil)
	if resp.StatusCode != 200 || len(listRes["devices"].([]any)) != 1 {
		t.Fatalf("list devices failed: %d %v", resp.StatusCode, listRes)
	}
	resp, sumRes := doJSON(t, "GET", ts.URL+"/api/v1/fleet/summary", accessToken, nil)
	if resp.StatusCode != 200 || sumRes["total_devices"].(float64) != 1 {
		t.Fatalf("fleet summary failed: %d %v", resp.StatusCode, sumRes)
	}

	// 10. Audit chain cryptographic verification
	resp, auditVerify := doJSON(t, "GET", ts.URL+"/api/v1/audit/verify", accessToken, nil)
	if resp.StatusCode != 200 || auditVerify["valid"] != true || auditVerify["entries"].(float64) < 5 {
		t.Fatalf("audit chain verification failed: %d %v", resp.StatusCode, auditVerify)
	}

	// 11. Single-stream deduplication & end-all remote session cleanup (zero ghost streams)
	resp, s1 := doJSON(t, "POST", ts.URL+"/api/v1/devices/"+deviceID+"/sessions", accessToken, map[string]any{
		"session_type": "screen", "config": map[string]any{"with_audio": true, "fps": 10},
	})
	if resp.StatusCode != 201 {
		t.Fatalf("create session 1 failed: %d %v", resp.StatusCode, s1)
	}
	resp, s2 := doJSON(t, "POST", ts.URL+"/api/v1/devices/"+deviceID+"/sessions", accessToken, map[string]any{
		"session_type": "camera", "config": map[string]any{"with_audio": true, "facing": "back"},
	})
	if resp.StatusCode != 201 {
		t.Fatalf("create session 2 failed: %d %v", resp.StatusCode, s2)
	}
	resp, listSess := doJSON(t, "GET", ts.URL+"/api/v1/devices/"+deviceID+"/sessions", accessToken, nil)
	if resp.StatusCode != 200 {
		t.Fatalf("list sessions failed: %d", resp.StatusCode)
	}
	activeCount := 0
	for _, raw := range listSess["sessions"].([]any) {
		st := raw.(map[string]any)["status"].(string)
		if st == "active" || st == "pending_consent" {
			activeCount++
		}
	}
	if activeCount != 1 {
		t.Fatalf("expected exactly 1 active/pending session after replacement, got %d", activeCount)
	}
	resp, endAll := doJSON(t, "POST", ts.URL+"/api/v1/devices/"+deviceID+"/sessions/end-all", accessToken, map[string]any{})
	if resp.StatusCode != 200 || endAll["closed_count"].(float64) != 1 {
		t.Fatalf("end-all failed: %d %v", resp.StatusCode, endAll)
	}

	// 12. Destructive DPM command safeguard + App-Lock Profile + Change Password test
	resp, _ = doJSON(t, "POST", ts.URL+"/api/v1/devices/"+deviceID+"/commands", accessToken, map[string]any{
		"type": "dpm_execute", "payload": map[string]any{"method": "wipeData"},
	})
	if resp.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 blocking unconfirmed wipeData, got %d", resp.StatusCode)
	}
	resp, _ = doJSON(t, "POST", ts.URL+"/api/v1/devices/"+deviceID+"/commands", accessToken, map[string]any{
		"type":             "dpm_execute",
		"payload":          map[string]any{"method": "wipeData", "flags": 0},
		"confirm_phrase":   "WIPE DEVICE",
		"confirm_password": "StrongPassword!2026",
	})
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("expected 201 for verified wipeData command, got %d", resp.StatusCode)
	}
	// App-lock profile register + verify
	resp, _ = doJSON(t, "POST", ts.URL+"/api/v1/app-lock/register", "", map[string]any{
		"email": "owner@tslweb.site", "display_name": "Device Owner", "password": "MyLockPass!99", "app_type": "client", "device_id": deviceID,
	})
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("app-lock register failed: %d", resp.StatusCode)
	}
	resp, _ = doJSON(t, "POST", ts.URL+"/api/v1/app-lock/verify", "", map[string]any{
		"email": "owner@tslweb.site", "password": "MyLockPass!99", "app_type": "client",
	})
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("app-lock verify failed: %d", resp.StatusCode)
	}

	// 13. Bulk self-update & flashlight command verification
	resp, bulkRes := doJSON(t, "POST", ts.URL+"/api/v1/devices/bulk", accessToken, map[string]any{
		"all_devices": true,
		"platform":    "android",
		"action":      "self_update",
		"apk_url":     "https://github.com/TheHackitect/tsl-aegis/releases/latest/download/tsl-aegis-client.apk",
	})
	if resp.StatusCode != 200 || bulkRes["processed"].(float64) != 1 || bulkRes["delivered_live"].(float64) != 1 {
		t.Fatalf("bulk self_update failed: %d %v", resp.StatusCode, bulkRes)
	}
	resp, torchRes := doJSON(t, "POST", ts.URL+"/api/v1/devices/"+deviceID+"/commands", accessToken, map[string]any{
		"type": "toggle_flashlight", "payload": map[string]any{"enabled": true},
	})
	if resp.StatusCode != 201 || torchRes["delivered"] != true {
		t.Fatalf("flashlight command failed: %d %v", resp.StatusCode, torchRes)
	}

	// 14. Hot SQLite backup & restore test
	_ = devConn.Close()
	time.Sleep(50 * time.Millisecond)
	resp, bkBody := doJSON(t, "POST", ts.URL+"/api/v1/backups", accessToken, nil)
	if resp.StatusCode != 201 {
		t.Fatalf("backup failed: %d %v", resp.StatusCode, bkBody)
	}
	bkName := bkBody["backup"].(map[string]any)["filename"].(string)
	resp, _ = doJSON(t, "POST", ts.URL+"/api/v1/backups/"+bkName+"/restore", accessToken, nil)
	if resp.StatusCode != 200 {
		t.Fatalf("restore failed: %d", resp.StatusCode)
	}
}
