package api

import (
	"encoding/json"
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/TheHackitect/tsl-aegis/server/internal/config"
	"github.com/TheHackitect/tsl-aegis/server/internal/realtime"
	"github.com/TheHackitect/tsl-aegis/server/internal/security"
	"github.com/TheHackitect/tsl-aegis/server/internal/storage"
	"github.com/google/uuid"
	"github.com/gorilla/websocket"
)

var wsUpgrader = websocket.Upgrader{
	ReadBufferSize:  8192,
	WriteBufferSize: 8192,
	CheckOrigin:     func(r *http.Request) bool { return true },
}

func (s *Server) isDeviceOnline(d *storage.Device) bool {
	if s.hub.IsDeviceOnline(d.ID) {
		return true
	}
	if d.LastSeenAt != nil && time.Since(*d.LastSeenAt) <= 90*time.Second {
		return true
	}
	return false
}

// ---------------- Fleet & Groups ----------------

func (s *Server) handleFleetSummary(w http.ResponseWriter, r *http.Request) {
	devices, err := s.store.ListDevices(false)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to load fleet")
		return
	}
	var online, rooted, deviceOwners, lostCount, lowBattery int
	platforms := map[string]int{"android": 0, "linux": 0, "windows": 0, "macos": 0}
	for i := range devices {
		d := &devices[i]
		if s.isDeviceOnline(d) {
			d.Online = true
			online++
		}
		if d.RootStatus == "rooted" {
			rooted++
		}
		if d.DeviceOwner {
			deviceOwners++
		}
		if d.LostMode {
			lostCount++
		}
		if d.LatestTelemetry != nil && d.LatestTelemetry.BatteryPct >= 0 && d.LatestTelemetry.BatteryPct <= 20 && !d.LatestTelemetry.Charging {
			lowBattery++
		}
		platforms[d.Platform]++
	}
	events, _ := s.store.ListSecurityEvents("", 25)
	unacked := 0
	for _, ev := range events {
		if !ev.Acknowledged {
			unacked++
		}
	}
	groups, _ := s.store.ListGroups()
	fences, _ := s.store.ListGeofences()
	writeJSON(w, http.StatusOK, map[string]any{
		"total_devices":   len(devices),
		"online_devices":  online,
		"offline_devices": len(devices) - online,
		"rooted_devices":  rooted,
		"device_owners":   deviceOwners,
		"lost_mode_count": lostCount,
		"low_battery":     lowBattery,
		"unacked_alerts":  unacked,
		"groups_count":    len(groups),
		"geofences_count": len(fences),
		"platforms":       platforms,
		"recent_events":   events,
	})
}

func (s *Server) handleListGroups(w http.ResponseWriter, r *http.Request) {
	groups, err := s.store.ListGroups()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to list groups")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"groups": groups})
}

func (s *Server) handleCreateGroup(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	var req struct {
		Name        string `json:"name"`
		Description string `json:"description"`
		Color       string `json:"color"`
		PolicyJSON  string `json:"policy_json"`
	}
	if err := readJSON(r, &req); err != nil || strings.TrimSpace(req.Name) == "" {
		writeError(w, http.StatusBadRequest, "group name is required")
		return
	}
	g, err := s.store.CreateGroup(req.Name, req.Description, req.Color, req.PolicyJSON)
	if err != nil {
		writeError(w, http.StatusConflict, "group already exists or invalid")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "group.create", "group", g.ID, clientIP(r), map[string]any{"name": g.Name})
	writeJSON(w, http.StatusCreated, map[string]any{"group": g})
}

func (s *Server) handleDeleteGroup(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id := r.PathValue("id")
	if err := s.store.DeleteGroup(id); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to delete group")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "group.delete", "group", id, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// ---------------- Enrollment Tokens ----------------

func (s *Server) handleListEnrollmentTokens(w http.ResponseWriter, r *http.Request) {
	tokens, err := s.store.ListEnrollmentTokens()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to list enrollment tokens")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"tokens": tokens})
}

func (s *Server) handleCreateEnrollmentToken(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	var req struct {
		Label    string `json:"label"`
		GroupID  string `json:"group_id"`
		MaxUses  int    `json:"max_uses"`
		TTLHours int    `json:"ttl_hours"`
	}
	_ = readJSON(r, &req)
	if req.TTLHours <= 0 || req.TTLHours > 720 {
		req.TTLHours = 24
	}
	if req.MaxUses <= 0 {
		req.MaxUses = 1
	}
	code := security.GenerateEnrollmentCode()
	et, err := s.store.CreateEnrollmentToken(code, req.Label, req.GroupID, c.Email, req.MaxUses, time.Duration(req.TTLHours)*time.Hour)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to create enrollment token")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "enrollment.create_token", "enrollment_token", et.Token, clientIP(r), map[string]any{"max_uses": et.MaxUses, "group_id": et.GroupID})
	writeJSON(w, http.StatusCreated, map[string]any{"token": et})
}

func (s *Server) handleRevokeEnrollmentToken(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	tok := r.PathValue("token")
	if err := s.store.RevokeEnrollmentToken(tok); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to revoke token")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "enrollment.revoke_token", "enrollment_token", tok, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// ---------------- Devices Admin CRUD ----------------

func (s *Server) handleListDevices(w http.ResponseWriter, r *http.Request) {
	includeRevoked := r.URL.Query().Get("include_revoked") == "true"
	devices, err := s.store.ListDevices(includeRevoked)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to list devices")
		return
	}
	for i := range devices {
		devices[i].Online = s.isDeviceOnline(&devices[i])
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": devices})
}

func (s *Server) handleGetDevice(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	d, err := s.store.GetDevice(id)
	if err != nil {
		writeError(w, http.StatusNotFound, "device not found")
		return
	}
	d.Online = s.isDeviceOnline(d)
	writeJSON(w, http.StatusOK, map[string]any{"device": d})
}

func (s *Server) handleUpdateDevice(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id := r.PathValue("id")
	existing, err := s.store.GetDevice(id)
	if err != nil {
		writeError(w, http.StatusNotFound, "device not found")
		return
	}
	var req struct {
		Name       string   `json:"name"`
		GroupID    *string  `json:"group_id"`
		Labels     []string `json:"labels"`
		PolicyJSON string   `json:"policy_json"`
	}
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	name := existing.Name
	if strings.TrimSpace(req.Name) != "" {
		name = strings.TrimSpace(req.Name)
	}
	groupID := existing.GroupID
	if req.GroupID != nil {
		groupID = *req.GroupID
	}
	labels := existing.Labels
	if req.Labels != nil {
		labels = req.Labels
	}
	if err := s.store.UpdateDeviceMeta(id, name, groupID, labels, req.PolicyJSON); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to update device")
		return
	}
	if req.PolicyJSON != "" {
		s.hub.SendToDevice(id, "policy.update", "", json.RawMessage(req.PolicyJSON))
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "device.update", "device", id, clientIP(r), map[string]any{"name": name, "group_id": groupID})
	updated, _ := s.store.GetDevice(id)
	if updated != nil {
		updated.Online = s.hub.IsDeviceOnline(id)
	}
	writeJSON(w, http.StatusOK, map[string]any{"device": updated})
}

func (s *Server) handleRevokeDevice(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id := r.PathValue("id")
	dev, err := s.store.GetDevice(id)
	if err != nil {
		writeError(w, http.StatusNotFound, "device not found")
		return
	}
	var req struct {
		ConfirmDeviceOwnerOverride bool `json:"confirm_device_owner_override"`
	}
	_ = readJSON(r, &req)
	if dev.DeviceOwner && !req.ConfirmDeviceOwnerOverride {
		writeError(w, http.StatusConflict, "Device Owner safeguard: revoking a Device Owner device disconnects remote control until reactivated. Pass confirm_device_owner_override=true to confirm.")
		return
	}
	if err := s.store.RevokeDevice(id); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to revoke device")
		return
	}
	s.hub.KickDevice(id)
	_, _ = s.store.CreateSecurityEvent(id, "warning", "device_revoked", "Device credentials revoked by administrator", map[string]any{"actor": c.Email})
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "device.revoke", "device", id, clientIP(r), map[string]any{"device_owner": dev.DeviceOwner})
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) handleReactivateDevice(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id := r.PathValue("id")
	if err := s.store.ReactivateDevice(id); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to reactivate device")
		return
	}
	_, _ = s.store.CreateSecurityEvent(id, "info", "device_reactivated", "Device credentials restored by administrator", map[string]any{"actor": c.Email})
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "device.reactivate", "device", id, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) handleDeleteDevice(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id := r.PathValue("id")
	s.hub.KickDevice(id)
	if err := s.store.DeleteDevice(id); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to delete device")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "device.delete", "device", id, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) handleLostMode(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id := r.PathValue("id")
	var req struct {
		Enabled bool   `json:"enabled"`
		Message string `json:"message"`
		Alarm   bool   `json:"alarm"`
	}
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	if err := s.store.SetDeviceLostMode(id, req.Enabled, req.Message); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to update lost mode")
		return
	}
	payloadBytes, _ := json.Marshal(req)
	cmd := &storage.Command{
		DeviceID:    id,
		IssuedBy:    c.UserID,
		ActorEmail:  c.Email,
		Type:        "lost_mode",
		PayloadJSON: string(payloadBytes),
		Status:      "queued",
	}
	_ = s.store.CreateCommand(cmd)
	s.hub.SendToDevice(id, "command.dispatch", "", cmd)

	sev := "warning"
	title := "Lost mode disabled"
	if req.Enabled {
		sev = "critical"
		title = "Lost mode activated"
	}
	ev, _ := s.store.CreateSecurityEvent(id, sev, "lost_mode", title, map[string]any{"actor": c.Email, "message": req.Message})
	if ev != nil {
		s.hub.BroadcastAdmins("security.event", id, ev)
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "device.lost_mode", "device", id, clientIP(r), req)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "command": cmd})
}

func (s *Server) handleRemoteLock(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id := r.PathValue("id")
	cmd := &storage.Command{
		DeviceID:    id,
		IssuedBy:    c.UserID,
		ActorEmail:  c.Email,
		Type:        "lock_device",
		PayloadJSON: "{}",
		Status:      "queued",
	}
	if err := s.store.CreateCommand(cmd); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to queue lock command")
		return
	}
	delivered := s.hub.SendToDevice(id, "command.dispatch", "", cmd)
	_, _ = s.store.CreateSecurityEvent(id, "warning", "remote_lock", "Remote lock initiated by administrator", map[string]any{"actor": c.Email})
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "device.lock", "device", id, clientIP(r), map[string]any{"delivered": delivered})
	writeJSON(w, http.StatusOK, map[string]any{"command": cmd, "delivered": delivered})
}

func (s *Server) handleBulkAction(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	var req struct {
		DeviceIDs  []string `json:"device_ids"`
		Action     string   `json:"action"` // ping | sync_telemetry | assign_group | self_update | check_update
		GroupID    string   `json:"group_id"`
		AllDevices bool     `json:"all_devices"`
		OnlineOnly bool     `json:"online_only"`
		Platform   string   `json:"platform"`
		ApkURL     string   `json:"apk_url"`
		Force      bool     `json:"force"`
	}
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	if len(req.DeviceIDs) == 0 && !req.AllDevices {
		writeError(w, http.StatusBadRequest, "device_ids (or all_devices=true) and action are required")
		return
	}
	allowed := map[string]bool{
		"ping":           true,
		"sync_telemetry": true,
		"assign_group":   true,
		"self_update":    true,
		"check_update":   true,
	}
	if !allowed[req.Action] {
		writeError(w, http.StatusBadRequest, "only non-destructive bulk actions (ping, sync_telemetry, assign_group, self_update, check_update) are permitted")
		return
	}

	var targets []storage.Device
	if req.AllDevices {
		all, err := s.store.ListDevices(false)
		if err != nil {
			writeError(w, http.StatusInternalServerError, "failed to load devices")
			return
		}
		for _, d := range all {
			if d.Revoked {
				continue
			}
			if req.Platform != "" && !strings.EqualFold(d.Platform, req.Platform) {
				continue
			}
			if req.OnlineOnly && !s.isDeviceOnline(&d) {
				continue
			}
			targets = append(targets, d)
		}
	} else {
		seen := make(map[string]bool, len(req.DeviceIDs))
		for _, devID := range req.DeviceIDs {
			if seen[devID] {
				continue
			}
			seen[devID] = true
			d, err := s.store.GetDevice(devID)
			if err != nil || d.Revoked {
				continue
			}
			if req.Platform != "" && !strings.EqualFold(d.Platform, req.Platform) {
				continue
			}
			if req.OnlineOnly && !s.isDeviceOnline(d) {
				continue
			}
			targets = append(targets, *d)
		}
	}

	targetVersion := ""
	resolvedApkURL := strings.TrimSpace(req.ApkURL)
	if req.Action == "self_update" && resolvedApkURL == "" {
		rel := s.resolveLatestRelease(false)
		if v, ok := rel["version"].(string); ok {
			targetVersion = v
		}
		if u, ok := rel["client_apk_url"].(string); ok {
			resolvedApkURL = u
		}
	}

	type bulkDeviceResult struct {
		DeviceID       string `json:"device_id"`
		Name           string `json:"name"`
		Platform       string `json:"platform"`
		CurrentVersion string `json:"current_version"`
		Online         bool   `json:"online"`
		Delivered      bool   `json:"delivered"`
		CommandID      string `json:"command_id,omitempty"`
		SkippedReason  string `json:"skipped_reason,omitempty"`
	}

	results := make([]bulkDeviceResult, 0, len(targets))
	count := 0
	deliveredLive := 0
	queuedOffline := 0
	skipped := 0

	for _, d := range targets {
		online := s.isDeviceOnline(&d)
		if req.Action == "assign_group" {
			_ = s.store.UpdateDeviceMeta(d.ID, d.Name, req.GroupID, d.Labels, "")
			count++
			results = append(results, bulkDeviceResult{
				DeviceID: d.ID, Name: d.Name, Platform: d.Platform, CurrentVersion: d.AppVersion, Online: online, Delivered: true,
			})
			continue
		}

		if (req.Action == "self_update" || req.Action == "check_update") && d.Platform != "android" {
			skipped++
			results = append(results, bulkDeviceResult{
				DeviceID: d.ID, Name: d.Name, Platform: d.Platform, CurrentVersion: d.AppVersion, Online: online,
				SkippedReason: "Desktop/PC agent updates via platform package installer",
			})
			continue
		}

		payloadStr := "{}"
		if req.Action == "self_update" {
			pBytes, _ := json.Marshal(map[string]any{
				"apk_url": resolvedApkURL,
				"force":   req.Force,
			})
			payloadStr = string(pBytes)
		}

		cmd := &storage.Command{
			DeviceID:    d.ID,
			IssuedBy:    c.UserID,
			ActorEmail:  c.Email,
			Type:        req.Action,
			PayloadJSON: payloadStr,
			Status:      "queued",
		}
		if err := s.store.CreateCommand(cmd); err != nil {
			skipped++
			results = append(results, bulkDeviceResult{
				DeviceID: d.ID, Name: d.Name, Platform: d.Platform, CurrentVersion: d.AppVersion, Online: online,
				SkippedReason: "Failed to queue command",
			})
			continue
		}
		delivered := s.hub.SendToDevice(d.ID, "command.dispatch", "", cmd)
		count++
		if delivered {
			deliveredLive++
		} else {
			queuedOffline++
		}
		results = append(results, bulkDeviceResult{
			DeviceID: d.ID, Name: d.Name, Platform: d.Platform, CurrentVersion: d.AppVersion,
			Online: online, Delivered: delivered, CommandID: cmd.ID,
		})
	}

	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "device.bulk_"+req.Action, "fleet", strconv.Itoa(count), clientIP(r), map[string]any{
		"processed":      count,
		"delivered_live": deliveredLive,
		"queued_offline": queuedOffline,
		"skipped":        skipped,
		"all_devices":    req.AllDevices,
		"online_only":    req.OnlineOnly,
		"force":          req.Force,
		"target_version": targetVersion,
	})
	writeJSON(w, http.StatusOK, map[string]any{
		"processed":      count,
		"delivered_live": deliveredLive,
		"queued_offline": queuedOffline,
		"skipped":        skipped,
		"target_version": targetVersion,
		"apk_url":        resolvedApkURL,
		"results":        results,
	})
}

// ---------------- Telemetry, Location & Geofences ----------------

func (s *Server) handleGetTelemetry(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	samples, err := s.store.GetTelemetryHistory(id, limit)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to load telemetry")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"telemetry": samples})
}

func (s *Server) handleGetLocations(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	pts, err := s.store.GetLocationHistory(id, limit)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to load locations")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"locations": pts})
}

func (s *Server) handleListGeofences(w http.ResponseWriter, r *http.Request) {
	fences, err := s.store.ListGeofences()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to list geofences")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"geofences": fences})
}

func (s *Server) handleCreateGeofence(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	var g storage.Geofence
	if err := readJSON(r, &g); err != nil || strings.TrimSpace(g.Name) == "" || g.RadiusM <= 0 {
		writeError(w, http.StatusBadRequest, "name, lat, lng, and positive radius_m are required")
		return
	}
	if err := s.store.CreateGeofence(&g); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to create geofence")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "geofence.create", "geofence", g.ID, clientIP(r), g)
	writeJSON(w, http.StatusCreated, map[string]any{"geofence": g})
}

func (s *Server) handleDeleteGeofence(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id := r.PathValue("id")
	if err := s.store.DeleteGeofence(id); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to delete geofence")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "geofence.delete", "geofence", id, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// ---------------- Commands & Remote Sessions ----------------

func (s *Server) handleListCommands(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	cmds, err := s.store.ListCommands(id, 100)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to load commands")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"commands": cmds})
}

var destructiveDpmMethods = map[string]bool{
	"wipeData":                true,
	"clearDeviceOwnerApp":     true,
	"clearApplicationUserData": true,
	"removeUser":              true,
	"resetPasswordWithToken":  true,
	"uninstallAllUserCaCerts": true,
}

var destructiveRootActions = map[string]bool{
	"pm_clear":          true,
	"pm_uninstall":      true,
	"power_off":         true,
	"reboot_recovery":   true,
	"reboot_bootloader": true,
}

func destructiveActionKey(cmdType string, payload map[string]any) (string, bool) {
	if cmdType == "dpm_execute" {
		if m, ok := payload["method"].(string); ok && destructiveDpmMethods[m] {
			return "dpm:" + m, true
		}
	}
	if cmdType == "root_execute" {
		if a, ok := payload["action"].(string); ok && destructiveRootActions[a] {
			return "root:" + a, true
		}
	}
	return "", false
}

func (s *Server) handleCreateCommand(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id := r.PathValue("id")
	d, err := s.store.GetDevice(id)
	if err != nil || d.Revoked {
		writeError(w, http.StatusNotFound, "device not found or revoked")
		return
	}
	var req struct {
		Type            string         `json:"type"`
		Payload         map[string]any `json:"payload"`
		RequiresRoot    bool           `json:"requires_root"`
		ConfirmPhrase   string         `json:"confirm_phrase"`
		ConfirmPassword string         `json:"confirm_password"`
		OTPCode         string         `json:"otp_code"`
	}
	if err := readJSON(r, &req); err != nil || strings.TrimSpace(req.Type) == "" {
		writeError(w, http.StatusBadRequest, "command type is required")
		return
	}
	if req.RequiresRoot && roleRank[c.Role] < roleRank["admin"] {
		writeError(w, http.StatusForbidden, "root-level commands require admin or super_admin role")
		return
	}

	// Strict multi-factor safeguard on destructive DPM & root commands (wipeData, clearDeviceOwnerApp, etc.)
	if actionKey, isDestructive := destructiveActionKey(req.Type, req.Payload); isDestructive {
		if roleRank[c.Role] < roleRank["admin"] {
			writeError(w, http.StatusForbidden, "destructive device commands require admin or super_admin role")
			return
		}
		if strings.TrimSpace(req.ConfirmPhrase) == "" || req.ConfirmPassword == "" {
			writeError(w, http.StatusForbidden, "Destructive action blocked: explicit confirmation phrase and administrator password verification are required.")
			return
		}
		actor, err := s.store.GetUserByID(c.UserID)
		if err != nil || !actor.Active || !security.VerifyPassword(req.ConfirmPassword, actor.PasswordHash) {
			_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "command.destructive_denied_password", "device", id, clientIP(r), map[string]any{"action": actionKey})
			writeError(w, http.StatusUnauthorized, "Administrator password verification failed for destructive command.")
			return
		}
		if s.loadSMTPConfig().Configured() {
			if strings.TrimSpace(req.OTPCode) == "" {
				writeError(w, http.StatusForbidden, "Destructive action blocked: SMTP is configured, so a 6-digit email OTP code is required.")
				return
			}
			purpose := "destructive_action:" + id + ":" + actionKey
			if _, err := s.store.VerifyOTP(c.Email, purpose, security.SHA256Hex([]byte(strings.TrimSpace(req.OTPCode)))); err != nil {
				_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "command.destructive_denied_otp", "device", id, clientIP(r), map[string]any{"action": actionKey, "error": err.Error()})
				writeError(w, http.StatusUnauthorized, "Destructive action OTP verification failed: "+err.Error())
				return
			}
		}
		ev, _ := s.store.CreateSecurityEvent(id, "critical", "destructive_command_authorized",
			"Destructive command authorized by "+c.Email+": "+actionKey,
			map[string]any{"actor": c.Email, "action": actionKey, "confirm_phrase": req.ConfirmPhrase})
		if ev != nil {
			s.hub.BroadcastAdmins("security.event", id, ev)
		}
	}

	payloadBytes, _ := json.Marshal(req.Payload)
	if len(payloadBytes) == 0 || string(payloadBytes) == "null" {
		payloadBytes = []byte("{}")
	}
	cmd := &storage.Command{
		DeviceID:     id,
		IssuedBy:     c.UserID,
		ActorEmail:   c.Email,
		Type:         req.Type,
		PayloadJSON:  string(payloadBytes),
		RequiresRoot: req.RequiresRoot,
		Status:       "queued",
	}
	if err := s.store.CreateCommand(cmd); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to create command")
		return
	}
	delivered := s.hub.SendToDevice(id, "command.dispatch", "", cmd)
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "command.issue", "device", id, clientIP(r), map[string]any{
		"command_id":    cmd.ID,
		"type":          cmd.Type,
		"requires_root": cmd.RequiresRoot,
	})
	writeJSON(w, http.StatusCreated, map[string]any{"command": cmd, "delivered": delivered})
}

// resolveLatestRelease caches and proxies GitHub's latest release metadata for internal app self-updates.
func (s *Server) resolveLatestRelease(force bool) map[string]any {
	s.updateCacheMu.Lock()
	if !force && s.updateCache != nil && time.Since(s.updateCachedAt) < 5*time.Minute {
		cached := s.updateCache
		s.updateCacheMu.Unlock()
		return cached
	}
	s.updateCacheMu.Unlock()

	httpClient := &http.Client{Timeout: 10 * time.Second}
	req, _ := http.NewRequest("GET", "https://api.github.com/repos/TheHackitect/tsl-aegis/releases/latest", nil)
	req.Header.Set("Accept", "application/vnd.github+json")
	req.Header.Set("User-Agent", "TSL-Aegis-Server/"+config.AppVersion)
	resp, err := httpClient.Do(req)
	if err != nil {
		return map[string]any{
			"version":        config.AppVersion,
			"tag_name":       "v" + config.AppVersion,
			"server_version": config.AppVersion,
			"source":         "local_fallback",
			"error":          err.Error(),
		}
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return map[string]any{
			"version":        config.AppVersion,
			"tag_name":       "v" + config.AppVersion,
			"server_version": config.AppVersion,
			"source":         "local_fallback",
			"http_status":    resp.StatusCode,
		}
	}
	var gh struct {
		TagName     string `json:"tag_name"`
		Name        string `json:"name"`
		Body        string `json:"body"`
		HTMLURL     string `json:"html_url"`
		PublishedAt string `json:"published_at"`
		Assets      []struct {
			Name               string `json:"name"`
			Size               int64  `json:"size"`
			BrowserDownloadURL string `json:"browser_download_url"`
		} `json:"assets"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&gh); err != nil {
		return map[string]any{
			"version":        config.AppVersion,
			"tag_name":       "v" + config.AppVersion,
			"server_version": config.AppVersion,
			"source":         "local_fallback",
			"error":          "failed to parse GitHub release metadata",
		}
	}
	ver := strings.TrimPrefix(strings.TrimSpace(gh.TagName), "v")
	var clientApkURL, adminApkURL string
	var clientApkSize, adminApkSize int64
	assetsOut := make([]map[string]any, 0, len(gh.Assets))
	for _, a := range gh.Assets {
		assetsOut = append(assetsOut, map[string]any{
			"name": a.Name,
			"size": a.Size,
			"url":  a.BrowserDownloadURL,
		})
		low := strings.ToLower(a.Name)
		if strings.HasSuffix(low, ".apk") {
			if strings.Contains(low, "client") {
				clientApkURL = a.BrowserDownloadURL
				clientApkSize = a.Size
			} else if strings.Contains(low, "admin") {
				adminApkURL = a.BrowserDownloadURL
				adminApkSize = a.Size
			}
		}
	}
	result := map[string]any{
		"tag_name":        gh.TagName,
		"version":         ver,
		"name":            gh.Name,
		"release_notes":   gh.Body,
		"html_url":        gh.HTMLURL,
		"published_at":    gh.PublishedAt,
		"server_version":  config.AppVersion,
		"client_apk_url":  clientApkURL,
		"client_apk_size": clientApkSize,
		"admin_apk_url":   adminApkURL,
		"admin_apk_size":  adminApkSize,
		"assets":          assetsOut,
		"source":          "github",
	}
	s.updateCacheMu.Lock()
	s.updateCache = result
	s.updateCachedAt = time.Now()
	s.updateCacheMu.Unlock()
	return result
}

// handleLatestRelease caches and proxies GitHub's latest release metadata for internal app self-updates.
func (s *Server) handleLatestRelease(w http.ResponseWriter, r *http.Request) {
	force := r.URL.Query().Get("force") == "true"
	writeJSON(w, http.StatusOK, s.resolveLatestRelease(force))
}

func (s *Server) handleListRemoteSessions(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	sessions, err := s.store.ListRemoteSessions(id)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to list sessions")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"sessions": sessions})
}

func (s *Server) handleCreateRemoteSession(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id := r.PathValue("id")
	if _, err := s.store.GetDevice(id); err != nil {
		writeError(w, http.StatusNotFound, "device not found")
		return
	}
	var req struct {
		SessionType  string         `json:"session_type"` // screen | camera | audio | pc | shell
		Config       map[string]any `json:"config"`
		JoinIfActive bool           `json:"join_if_active"`
	}
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	validTypes := map[string]bool{"screen": true, "camera": true, "audio": true, "pc": true, "shell": true}
	if !validTypes[req.SessionType] {
		writeError(w, http.StatusBadRequest, "session_type must be screen, camera, audio, pc, or shell")
		return
	}

	// Single-stream deduplication:
	// 1. If JoinIfActive is requested and an active stream of the same type already exists,
	//    attach the viewer to that existing session instead of spawning duplicate captures.
	if req.JoinIfActive {
		if activeList, err := s.store.ListActiveRemoteSessions(id); err == nil {
			for i := range activeList {
				if activeList[i].SessionType == req.SessionType && activeList[i].Status == "active" {
					writeJSON(w, http.StatusOK, map[string]any{
						"session":   &activeList[i],
						"delivered": true,
						"joined":    true,
					})
					return
				}
			}
		}
	}

	// 2. Otherwise cleanly terminate any previous active/pending sessions on this device so
	//    ghost or duplicate streams can never accumulate in the database or on the client.
	if closedIDs, err := s.store.EndActiveRemoteSessionsForDevice(id, ""); err == nil && len(closedIDs) > 0 {
		for _, oldID := range closedIDs {
			s.hub.SendToDevice(id, "session.end", oldID, map[string]any{"ended_by": c.Email, "reason": "replaced"})
			s.hub.BroadcastAdminsSession("session.ended", id, oldID, map[string]any{"ended_by": c.Email, "reason": "replaced"})
		}
	}

	cfgBytes, _ := json.Marshal(req.Config)
	if len(cfgBytes) == 0 || string(cfgBytes) == "null" {
		cfgBytes = []byte("{}")
	}
	rs := &storage.RemoteSession{
		DeviceID:        id,
		SessionType:     req.SessionType,
		InitiatedBy:     c.Email,
		Status:          "pending_consent",
		ConsentRequired: true,
		ConfigJSON:      string(cfgBytes),
	}
	if err := s.store.CreateRemoteSession(rs); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to create remote session")
		return
	}
	delivered := s.hub.SendToDevice(id, "session.request", rs.ID, rs)
	s.hub.BroadcastAdminsSession("session.created", id, rs.ID, rs)
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "session.request", "device", id, clientIP(r), map[string]any{
		"session_id":   rs.ID,
		"session_type": rs.SessionType,
	})
	writeJSON(w, http.StatusCreated, map[string]any{"session": rs, "delivered": delivered, "joined": false})
}

func (s *Server) handleEndRemoteSession(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	sessionID := r.PathValue("id")
	var req struct {
		DeviceID string `json:"device_id"`
	}
	_ = readJSON(r, &req)
	deviceID := req.DeviceID
	if deviceID == "" {
		if rs, err := s.store.GetRemoteSession(sessionID); err == nil && rs != nil {
			deviceID = rs.DeviceID
		}
	}
	_ = s.store.UpdateRemoteSessionStatus(sessionID, "ended")
	if deviceID != "" {
		s.hub.SendToDevice(deviceID, "session.end", sessionID, map[string]any{"ended_by": c.Email})
	}
	s.hub.BroadcastAdminsSession("session.ended", deviceID, sessionID, map[string]any{"ended_by": c.Email})
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "session.end", "remote_session", sessionID, clientIP(r), map[string]any{"device_id": deviceID})
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) handleEndAllRemoteSessions(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	deviceID := r.PathValue("id")
	closedIDs, err := s.store.EndActiveRemoteSessionsForDevice(deviceID, "")
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to terminate active sessions")
		return
	}
	// Wildcard session.end ("") instructs device client to call stopAllMedia() immediately.
	s.hub.SendToDevice(deviceID, "session.end", "", map[string]any{"ended_by": c.Email, "reason": "end_all"})
	for _, sid := range closedIDs {
		s.hub.BroadcastAdminsSession("session.ended", deviceID, sid, map[string]any{"ended_by": c.Email, "reason": "end_all"})
	}
	s.hub.BroadcastAdminsSession("session.ended", deviceID, "", map[string]any{"ended_by": c.Email, "reason": "end_all", "closed_count": len(closedIDs)})
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "session.end_all", "device", deviceID, clientIP(r), map[string]any{"closed_count": len(closedIDs)})
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "closed_count": len(closedIDs), "closed_ids": closedIDs})
}

// ---------------- Security Events ----------------

func (s *Server) handleListEvents(w http.ResponseWriter, r *http.Request) {
	devID := r.URL.Query().Get("device_id")
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	events, err := s.store.ListSecurityEvents(devID, limit)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to load security events")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"events": events})
}

func (s *Server) handleAckAllEvents(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	if err := s.store.AckAllSecurityEvents(); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to acknowledge events")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "event.ack_all", "security_event", "all", clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) handleAckEvent(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil {
		writeError(w, http.StatusBadRequest, "invalid event id")
		return
	}
	if err := s.store.AckSecurityEvent(id); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to acknowledge event")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "event.ack", "security_event", strconv.FormatInt(id, 10), clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// ---------------- Device Agent Endpoints ----------------

func (s *Server) handleDeviceEnroll(w http.ResponseWriter, r *http.Request) {
	var req struct {
		EnrollmentToken string `json:"enrollment_token"`
		Name            string `json:"name"`
		Platform        string `json:"platform"`
		Manufacturer    string `json:"manufacturer"`
		Model           string `json:"model"`
		OSVersion       string `json:"os_version"`
		SecurityPatch   string `json:"security_patch"`
		Arch            string `json:"arch"`
		RootStatus      string `json:"root_status"`
		DeviceOwner     bool   `json:"device_owner"`
		AppVersion      string `json:"app_version"`
		IdentityHash    string `json:"identity_hash"`
	}
	if err := readJSON(r, &req); err != nil || strings.TrimSpace(req.EnrollmentToken) == "" {
		writeError(w, http.StatusBadRequest, "enrollment_token is required")
		return
	}
	et, err := s.store.ConsumeEnrollmentToken(req.EnrollmentToken)
	if err != nil {
		writeError(w, http.StatusUnauthorized, err.Error())
		return
	}
	if req.Platform == "" {
		req.Platform = "android"
	}
	if req.Name == "" {
		req.Name = strings.TrimSpace(req.Manufacturer + " " + req.Model)
		if req.Name == "" {
			req.Name = "Managed Device"
		}
	}
	if req.RootStatus == "" {
		req.RootStatus = "unrooted"
	}

	rawSecret := security.RandomHex(32)
	encSecret, err := s.box.Encrypt(rawSecret)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "encryption error")
		return
	}
	dev := &storage.Device{
		ID:            uuid.NewString(),
		Name:          req.Name,
		Platform:      req.Platform,
		GroupID:       et.GroupID,
		Labels:        []string{req.Platform},
		Manufacturer:  req.Manufacturer,
		Model:         req.Model,
		OSVersion:     req.OSVersion,
		SecurityPatch: req.SecurityPatch,
		Arch:          req.Arch,
		RootStatus:    req.RootStatus,
		DeviceOwner:   req.DeviceOwner,
		AppVersion:    req.AppVersion,
		SecretEnc:     encSecret,
		IdentityHash:  req.IdentityHash,
		LastIP:        clientIP(r),
	}
	if err := s.store.CreateDevice(dev); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to enroll device")
		return
	}
	ev, _ := s.store.CreateSecurityEvent(dev.ID, "info", "device_enrolled", "Device enrolled: "+dev.Name, map[string]any{
		"platform":     dev.Platform,
		"root_status":  dev.RootStatus,
		"device_owner": dev.DeviceOwner,
		"token_label":  et.Label,
	})
	if ev != nil {
		s.hub.BroadcastAdmins("security.event", dev.ID, ev)
	}
	s.hub.BroadcastAdmins("device.enrolled", dev.ID, dev)
	_ = s.store.AppendAudit("device:"+dev.ID, et.CreatedBy, "device", "device.enroll", "device", dev.ID, clientIP(r), map[string]any{"name": dev.Name, "platform": dev.Platform})

	writeJSON(w, http.StatusCreated, map[string]any{
		"device_id":     dev.ID,
		"device_secret": rawSecret,
		"policy_json":   dev.PolicyJSON,
		"server_url":    s.cfg.PublicURL,
	})
}

type telemetryPayload struct {
	BatteryPct     int      `json:"battery_pct"`
	Charging       bool     `json:"charging"`
	BatteryTemp    float64  `json:"battery_temp"`
	BatteryHealth  string   `json:"battery_health"`
	RAMUsedMB      int64    `json:"ram_used_mb"`
	RAMTotalMB     int64    `json:"ram_total_mb"`
	StorageUsedMB  int64    `json:"storage_used_mb"`
	StorageTotalMB int64    `json:"storage_total_mb"`
	CPUPct         float64  `json:"cpu_pct"`
	WifiSSID       string   `json:"wifi_ssid"`
	NetworkType    string   `json:"network_type"`
	SignalDBM      int      `json:"signal_dbm"`
	RunningApps    []string `json:"running_apps"`
	ExtraJSON      string   `json:"extra_json"`
	OSVersion      string   `json:"os_version"`
	SecurityPatch  string   `json:"security_patch"`
	RootStatus     string   `json:"root_status"`
	DeviceOwner    bool     `json:"device_owner"`
	AppVersion     string   `json:"app_version"`
}

func (s *Server) ingestTelemetry(dev *storage.Device, ip string, req telemetryPayload) (*storage.TelemetrySample, error) {
	if req.RootStatus != "" && dev.RootStatus != "" && req.RootStatus != dev.RootStatus {
		ev, _ := s.store.CreateSecurityEvent(dev.ID, "critical", "root_status_changed",
			"Root privilege status changed: "+dev.RootStatus+" -> "+req.RootStatus,
			map[string]any{"previous": dev.RootStatus, "current": req.RootStatus})
		if ev != nil {
			s.hub.BroadcastAdmins("security.event", dev.ID, ev)
		}
		dev.RootStatus = req.RootStatus
	}
	_ = s.store.TouchDevice(dev.ID, ip, req.OSVersion, req.SecurityPatch, req.RootStatus, req.AppVersion, req.DeviceOwner)
	sample := &storage.TelemetrySample{
		DeviceID:       dev.ID,
		BatteryPct:     req.BatteryPct,
		Charging:       req.Charging,
		BatteryTemp:    req.BatteryTemp,
		BatteryHealth:  req.BatteryHealth,
		RAMUsedMB:      req.RAMUsedMB,
		RAMTotalMB:     req.RAMTotalMB,
		StorageUsedMB:  req.StorageUsedMB,
		StorageTotalMB: req.StorageTotalMB,
		CPUPct:         req.CPUPct,
		WifiSSID:       req.WifiSSID,
		NetworkType:    req.NetworkType,
		SignalDBM:      req.SignalDBM,
		RunningApps:    req.RunningApps,
		ExtraJSON:      req.ExtraJSON,
		RecordedAt:     time.Now().UTC(),
	}
	if err := s.store.InsertTelemetry(sample); err != nil {
		return nil, err
	}
	if sample.BatteryPct >= 0 && sample.BatteryPct <= 15 && !sample.Charging {
		s.alertMu.Lock()
		lastSent := s.lowBatLastSent[dev.ID]
		shouldAlert := lastSent.IsZero() || time.Since(lastSent) >= 30*time.Minute
		if shouldAlert {
			s.lowBatLastSent[dev.ID] = time.Now().UTC()
		}
		s.alertMu.Unlock()
		if shouldAlert {
			ev, _ := s.store.CreateSecurityEvent(dev.ID, "warning", "low_battery", "Low battery alert ("+strconv.Itoa(sample.BatteryPct)+"%)", map[string]any{"battery_pct": sample.BatteryPct})
			if ev != nil {
				s.hub.BroadcastAdmins("security.event", dev.ID, ev)
			}
		}
	} else if sample.BatteryPct > 20 || sample.Charging {
		s.alertMu.Lock()
		delete(s.lowBatLastSent, dev.ID)
		s.alertMu.Unlock()
	}
	s.hub.BroadcastAdmins("device.telemetry", dev.ID, sample)
	return sample, nil
}

func (s *Server) ingestLocation(dev *storage.Device, ip string, loc *storage.LocationPoint) ([]storage.SecurityEvent, error) {
	loc.DeviceID = dev.ID
	if loc.RecordedAt.IsZero() {
		loc.RecordedAt = time.Now().UTC()
	}
	events, err := s.store.InsertLocation(loc)
	if err != nil {
		return nil, err
	}
	_ = s.store.TouchDevice(dev.ID, ip, "", "", "", "", dev.DeviceOwner)
	s.hub.BroadcastAdmins("device.location", dev.ID, *loc)
	for _, ev := range events {
		s.hub.BroadcastAdmins("security.event", dev.ID, ev)
	}
	return events, nil
}

func (s *Server) handleDeviceTelemetry(w http.ResponseWriter, r *http.Request) {
	dev := getDevice(r)
	var req telemetryPayload
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid telemetry JSON")
		return
	}
	sample, err := s.ingestTelemetry(dev, clientIP(r), req)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to store telemetry")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "sample_id": sample.ID})
}

func (s *Server) handleDeviceLocation(w http.ResponseWriter, r *http.Request) {
	dev := getDevice(r)
	var loc storage.LocationPoint
	if err := readJSON(r, &loc); err != nil {
		writeError(w, http.StatusBadRequest, "invalid location JSON")
		return
	}
	events, err := s.ingestLocation(dev, clientIP(r), &loc)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to record location")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "location_id": loc.ID, "geofence_events": len(events)})
}

func (s *Server) handleDeviceEvent(w http.ResponseWriter, r *http.Request) {
	dev := getDevice(r)
	var req struct {
		Severity  string         `json:"severity"`
		EventType string         `json:"event_type"`
		Title     string         `json:"title"`
		Details   map[string]any `json:"details"`
	}
	if err := readJSON(r, &req); err != nil || req.EventType == "" || req.Title == "" {
		writeError(w, http.StatusBadRequest, "event_type and title required")
		return
	}
	if req.Severity == "" {
		req.Severity = "warning"
	}
	ev, err := s.store.CreateSecurityEvent(dev.ID, req.Severity, req.EventType, req.Title, req.Details)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to record event")
		return
	}
	s.hub.BroadcastAdmins("security.event", dev.ID, ev)
	writeJSON(w, http.StatusCreated, map[string]any{"event": ev})
}

func (s *Server) handleDevicePendingCommands(w http.ResponseWriter, r *http.Request) {
	dev := getDevice(r)
	cmds, err := s.store.ListPendingCommands(dev.ID)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to fetch commands")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"commands": cmds})
}

func (s *Server) handleDeviceCommandResult(w http.ResponseWriter, r *http.Request) {
	dev := getDevice(r)
	cmdID := r.PathValue("id")
	var req struct {
		Status   string `json:"status"`
		Stdout   string `json:"stdout"`
		Stderr   string `json:"stderr"`
		ExitCode int    `json:"exit_code"`
	}
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	if req.Status == "" {
		req.Status = "completed"
	}
	if err := s.store.UpdateCommandResult(cmdID, req.Status, req.Stdout, req.Stderr, req.ExitCode); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to update command")
		return
	}
	s.hub.BroadcastAdmins("command.result", dev.ID, map[string]any{
		"command_id": cmdID,
		"status":     req.Status,
		"stdout":     req.Stdout,
		"stderr":     req.Stderr,
		"exit_code":  req.ExitCode,
	})
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) handleDevicePolicy(w http.ResponseWriter, r *http.Request) {
	dev := getDevice(r)
	writeJSON(w, http.StatusOK, map[string]any{
		"policy_json":  dev.PolicyJSON,
		"lost_mode":    dev.LostMode,
		"lost_message": dev.LostMessage,
	})
}

// ---------------- WebSocket Endpoints ----------------

func (s *Server) handleAdminWS(w http.ResponseWriter, r *http.Request) {
	token := r.URL.Query().Get("token")
	if token == "" {
		auth := r.Header.Get("Authorization")
		token = strings.TrimPrefix(auth, "Bearer ")
	}
	claims, err := s.tokens.ParseAccessToken(token)
	if err != nil {
		writeError(w, http.StatusUnauthorized, "invalid ws token")
		return
	}
	conn, err := wsUpgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	client := realtime.NewClient(conn, claims.UserID, true)
	s.hub.RegisterAdmin(client)
	go client.WritePump()
	defer s.hub.UnregisterAdmin(client)

	conn.SetReadLimit(4 * 1024 * 1024)
	_ = conn.SetReadDeadline(time.Now().Add(120 * time.Second))
	conn.SetPongHandler(func(string) error {
		_ = conn.SetReadDeadline(time.Now().Add(120 * time.Second))
		return nil
	})
	conn.SetPingHandler(func(appData string) error {
		_ = conn.SetReadDeadline(time.Now().Add(120 * time.Second))
		return conn.WriteControl(websocket.PongMessage, []byte(appData), time.Now().Add(5*time.Second))
	})
	for {
		_, data, err := conn.ReadMessage()
		if err != nil {
			break
		}
		_ = conn.SetReadDeadline(time.Now().Add(120 * time.Second))
		var env realtime.Envelope
		if err := json.Unmarshal(data, &env); err != nil {
			continue
		}
		if env.Type == "heartbeat" {
			continue
		}
		// Forward authorized WebRTC/input/camera/shell signals from admin to target device
		if env.DeviceID != "" {
			switch env.Type {
			case "webrtc.offer", "webrtc.answer", "webrtc.ice", "remote.input", "session.control", "shell.stdin", "session.end":
				s.hub.SendToDevice(env.DeviceID, env.Type, env.SessionID, env.Payload)
			}
		}
	}
}

func (s *Server) handleDeviceWS(w http.ResponseWriter, r *http.Request) {
	devID := r.URL.Query().Get("device_id")
	ts := r.URL.Query().Get("ts")
	nonce := r.URL.Query().Get("nonce")
	sig := r.URL.Query().Get("sig")
	if devID == "" {
		devID = r.Header.Get("X-Device-ID")
		ts = r.Header.Get("X-Device-Timestamp")
		nonce = r.Header.Get("X-Device-Nonce")
		sig = r.Header.Get("X-Device-Signature")
	}
	dev, err := s.store.GetDevice(devID)
	if err != nil || dev.Revoked {
		writeError(w, http.StatusUnauthorized, "device not found or revoked")
		return
	}
	secret, err := s.box.Decrypt(dev.SecretEnc)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "credential error")
		return
	}
	if err := s.nonces.VerifyDeviceRequest(secret, devID, "GET", "/ws/device", ts, nonce, sig, nil); err != nil {
		writeError(w, http.StatusUnauthorized, err.Error())
		return
	}
	conn, err := wsUpgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	client := realtime.NewClient(conn, dev.ID, false)
	s.hub.RegisterDevice(dev.ID, client)
	_ = s.store.TouchDevice(dev.ID, clientIP(r), "", "", "", "", dev.DeviceOwner)
	go client.WritePump()
	defer func() {
		s.hub.UnregisterDevice(dev.ID, client)
		// Clean up any active/pending remote sessions if this device dropped offline (no ghost streams)
		if !s.hub.IsDeviceOnline(dev.ID) {
			if closedIDs, err := s.store.EndActiveRemoteSessionsForDevice(dev.ID, ""); err == nil {
				for _, sid := range closedIDs {
					s.hub.BroadcastAdminsSession("session.ended", dev.ID, sid, map[string]any{"reason": "device_disconnected"})
				}
			}
		}
	}()

	// Push any pending queued commands immediately on reconnect
	if pending, err := s.store.ListPendingCommands(dev.ID); err == nil {
		for _, cmd := range pending {
			s.hub.SendToDevice(dev.ID, "command.dispatch", "", cmd)
		}
	}

	conn.SetReadLimit(8 * 1024 * 1024)
	_ = conn.SetReadDeadline(time.Now().Add(120 * time.Second))
	conn.SetPongHandler(func(string) error {
		_ = conn.SetReadDeadline(time.Now().Add(120 * time.Second))
		return nil
	})
	conn.SetPingHandler(func(appData string) error {
		_ = conn.SetReadDeadline(time.Now().Add(120 * time.Second))
		return conn.WriteControl(websocket.PongMessage, []byte(appData), time.Now().Add(5*time.Second))
	})
	ip := clientIP(r)
	for {
		_, data, err := conn.ReadMessage()
		if err != nil {
			break
		}
		_ = conn.SetReadDeadline(time.Now().Add(120 * time.Second))
		var env realtime.Envelope
		if err := json.Unmarshal(data, &env); err != nil {
			continue
		}
		switch env.Type {
		case "session.accepted":
			_ = s.store.UpdateRemoteSessionStatus(env.SessionID, "active")
			if closedIDs, err := s.store.EndActiveRemoteSessionsForDevice(dev.ID, env.SessionID); err == nil {
				for _, oldID := range closedIDs {
					s.hub.BroadcastAdminsSession("session.ended", dev.ID, oldID, map[string]any{"reason": "superseded"})
				}
			}
			s.hub.BroadcastAdminsSession("session.accepted", dev.ID, env.SessionID, env.Payload)
		case "session.denied":
			_ = s.store.UpdateRemoteSessionStatus(env.SessionID, "denied")
			s.hub.BroadcastAdminsSession("session.denied", dev.ID, env.SessionID, env.Payload)
		case "session.ended":
			_ = s.store.UpdateRemoteSessionStatus(env.SessionID, "ended")
			s.hub.BroadcastAdminsSession("session.ended", dev.ID, env.SessionID, env.Payload)
		case "media.frame", "media.audio", "webrtc.offer", "webrtc.answer", "webrtc.ice", "shell.stdout":
			s.hub.BroadcastAdminsSession(env.Type, dev.ID, env.SessionID, env.Payload)
		case "telemetry.push":
			var tp telemetryPayload
			if err := json.Unmarshal(env.Payload, &tp); err == nil {
				_, _ = s.ingestTelemetry(dev, ip, tp)
			}
		case "location.push":
			var lp storage.LocationPoint
			if err := json.Unmarshal(env.Payload, &lp); err == nil {
				_, _ = s.ingestLocation(dev, ip, &lp)
			}
		case "heartbeat":
			_ = s.store.TouchDevice(dev.ID, ip, "", "", "", "", dev.DeviceOwner)
		}
	}
}
