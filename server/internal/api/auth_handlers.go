package api

import (
	"net/http"
	"strings"
	"time"

	"github.com/TheHackitect/tsl-aegis/server/internal/config"
	"github.com/TheHackitect/tsl-aegis/server/internal/mailer"
	"github.com/TheHackitect/tsl-aegis/server/internal/security"
	"github.com/TheHackitect/tsl-aegis/server/internal/storage"
)

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	users, _ := s.store.UserCount()
	devices, _ := s.store.ListDevices(false)
	online := 0
	for i := range devices {
		if s.isDeviceOnline(&devices[i]) {
			online++
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"status":         "ok",
		"product":        "TSL Aegis",
		"vendor":         "Thehackitect Solutions Limited",
		"website":        "https://tslweb.site",
		"version":        config.AppVersion,
		"uptime_sec":     int64(time.Since(s.startedAt).Seconds()),
		"initialized":    users > 0,
		"devices_total":  len(devices),
		"devices_online": online,
		"ws_devices":     s.hub.OnlineCount(),
		"admins_online":  s.hub.AdminCount(),
	})
}

func (s *Server) handleSetupStatus(w http.ResponseWriter, r *http.Request) {
	n, _ := s.store.UserCount()
	smtpCfg := s.loadSMTPConfig()
	writeJSON(w, http.StatusOK, map[string]any{
		"initialized":     n > 0,
		"smtp_configured": smtpCfg.Configured(),
		"version":         config.AppVersion,
	})
}

func (s *Server) handleInitialSetup(w http.ResponseWriter, r *http.Request) {
	n, err := s.store.UserCount()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "database error")
		return
	}
	if n > 0 {
		writeError(w, http.StatusConflict, "server is already initialized")
		return
	}
	var req struct {
		Email    string `json:"email"`
		Name     string `json:"name"`
		Password string `json:"password"`
	}
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON payload")
		return
	}
	if !strings.Contains(req.Email, "@") || len(req.Name) < 2 || len(req.Password) < 8 {
		writeError(w, http.StatusBadRequest, "valid email, name (2+ chars), and password (8+ chars) are required")
		return
	}
	hash, err := security.HashPassword(req.Password)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	u, err := s.store.CreateUser(req.Email, req.Name, hash, "super_admin")
	if err != nil {
		writeError(w, http.StatusConflict, "unable to create initial administrator")
		return
	}
	// Create default device group
	_, _ = s.store.CreateGroup("Primary Fleet", "Default group for enrolled devices", "#0ea5e9", `{}`)
	_ = s.store.AppendAudit(u.ID, u.Email, u.Role, "auth.initial_setup", "user", u.ID, clientIP(r), nil)

	s.issueSessionResponse(w, r, u)
}

func (s *Server) handleLogin(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email    string `json:"email"`
		Password string `json:"password"`
	}
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	u, err := s.store.GetUserByEmail(req.Email)
	if err != nil || !u.Active || !security.VerifyPassword(req.Password, u.PasswordHash) {
		_ = s.store.AppendAudit("", req.Email, "", "auth.login_failed", "user", req.Email, clientIP(r), nil)
		writeError(w, http.StatusUnauthorized, "invalid email or password")
		return
	}

	if u.MFAEnabled {
		smtpCfg := s.loadSMTPConfig()
		if !smtpCfg.Configured() {
			writeError(w, http.StatusServiceUnavailable, "MFA is enabled but SMTP is not configured")
			return
		}
		code, err := security.GenerateOTP()
		if err != nil {
			writeError(w, http.StatusInternalServerError, "failed to generate OTP")
			return
		}
		_, err = s.store.CreateOTP(u.ID, u.Email, "login_mfa", security.SHA256Hex([]byte(code)), 10*time.Minute)
		if err != nil {
			writeError(w, http.StatusInternalServerError, "failed to save OTP")
			return
		}
		if err := mailer.SendOTP(smtpCfg, u.Email, "Administrator Login", code); err != nil {
			writeError(w, http.StatusBadGateway, "failed to deliver OTP email: "+err.Error())
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"mfa_required": true,
			"email":        u.Email,
			"message":      "A 6-digit verification code has been sent to your email.",
		})
		return
	}

	_ = s.store.UpdateUserLogin(u.ID)
	_ = s.store.AppendAudit(u.ID, u.Email, u.Role, "auth.login", "user", u.ID, clientIP(r), nil)
	s.issueSessionResponse(w, r, u)
}

func (s *Server) handleVerifyOTP(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email string `json:"email"`
		Code  string `json:"code"`
	}
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	userID, err := s.store.VerifyOTP(req.Email, "login_mfa", security.SHA256Hex([]byte(strings.TrimSpace(req.Code))))
	if err != nil {
		writeError(w, http.StatusUnauthorized, err.Error())
		return
	}
	u, err := s.store.GetUserByID(userID)
	if err != nil || !u.Active {
		writeError(w, http.StatusUnauthorized, "account not active")
		return
	}
	_ = s.store.UpdateUserLogin(u.ID)
	_ = s.store.AppendAudit(u.ID, u.Email, u.Role, "auth.login_mfa", "user", u.ID, clientIP(r), nil)
	s.issueSessionResponse(w, r, u)
}

func (s *Server) handleRefresh(w http.ResponseWriter, r *http.Request) {
	var req struct {
		RefreshToken string `json:"refresh_token"`
	}
	if err := readJSON(r, &req); err != nil || req.RefreshToken == "" {
		writeError(w, http.StatusBadRequest, "refresh_token is required")
		return
	}
	userID, err := s.store.ConsumeRefreshToken(security.SHA256Hex([]byte(req.RefreshToken)))
	if err != nil {
		writeError(w, http.StatusUnauthorized, err.Error())
		return
	}
	u, err := s.store.GetUserByID(userID)
	if err != nil || !u.Active {
		writeError(w, http.StatusUnauthorized, "account inactive")
		return
	}
	s.issueSessionResponse(w, r, u)
}

func (s *Server) handleLogout(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	_ = s.store.RevokeUserTokens(c.UserID)
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "auth.logout", "user", c.UserID, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) handleMe(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	u, err := s.store.GetUserByID(c.UserID)
	if err != nil {
		writeError(w, http.StatusNotFound, "user not found")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"user": u})
}

func (s *Server) handleToggleMyMFA(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	var req struct {
		Enabled bool `json:"enabled"`
	}
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	if req.Enabled && !s.loadSMTPConfig().Configured() {
		writeError(w, http.StatusBadRequest, "configure SMTP settings before enabling email OTP MFA")
		return
	}
	u, err := s.store.GetUserByID(c.UserID)
	if err != nil {
		writeError(w, http.StatusNotFound, "user not found")
		return
	}
	if err := s.store.UpdateUser(u.ID, u.Name, u.Role, u.Active, req.Enabled); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to update MFA")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "auth.mfa_updated", "user", u.ID, clientIP(r), map[string]any{"enabled": req.Enabled})
	writeJSON(w, http.StatusOK, map[string]any{"mfa_enabled": req.Enabled})
}

func (s *Server) handlePasswordResetRequest(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email string `json:"email"`
	}
	if err := readJSON(r, &req); err != nil || !strings.Contains(req.Email, "@") {
		writeError(w, http.StatusBadRequest, "valid email required")
		return
	}
	smtpCfg := s.loadSMTPConfig()
	if !smtpCfg.Configured() {
		writeError(w, http.StatusServiceUnavailable, "SMTP is not configured on this server")
		return
	}
	u, err := s.store.GetUserByEmail(req.Email)
	if err == nil && u.Active {
		code, err := security.GenerateOTP()
		if err == nil {
			_, _ = s.store.CreateOTP(u.ID, u.Email, "password_reset", security.SHA256Hex([]byte(code)), 10*time.Minute)
			_ = mailer.SendOTP(smtpCfg, u.Email, "Password Recovery", code)
			_ = s.store.AppendAudit(u.ID, u.Email, u.Role, "auth.password_reset_requested", "user", u.ID, clientIP(r), nil)
		}
	}
	// Always return generic OK to avoid email enumeration
	writeJSON(w, http.StatusOK, map[string]any{"message": "If an account exists for that email, a 6-digit recovery code has been sent."})
}

func (s *Server) handlePasswordResetConfirm(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email       string `json:"email"`
		Code        string `json:"code"`
		NewPassword string `json:"new_password"`
	}
	if err := readJSON(r, &req); err != nil || len(req.NewPassword) < 8 {
		writeError(w, http.StatusBadRequest, "email, code, and new_password (8+ chars) are required")
		return
	}
	userID, err := s.store.VerifyOTP(req.Email, "password_reset", security.SHA256Hex([]byte(strings.TrimSpace(req.Code))))
	if err != nil {
		writeError(w, http.StatusUnauthorized, err.Error())
		return
	}
	hash, err := security.HashPassword(req.NewPassword)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	if err := s.store.UpdateUserPassword(userID, hash); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to update password")
		return
	}
	_ = s.store.RevokeUserTokens(userID)
	_ = s.store.AppendAudit(userID, req.Email, "", "auth.password_reset_completed", "user", userID, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) handleChangeMyPassword(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	var req struct {
		CurrentPassword string `json:"current_password"`
		NewPassword     string `json:"new_password"`
	}
	if err := readJSON(r, &req); err != nil || len(req.NewPassword) < 8 || req.CurrentPassword == "" {
		writeError(w, http.StatusBadRequest, "current_password and new_password (8+ chars) are required")
		return
	}
	u, err := s.store.GetUserByID(c.UserID)
	if err != nil || !u.Active {
		writeError(w, http.StatusUnauthorized, "account not found")
		return
	}
	if !security.VerifyPassword(req.CurrentPassword, u.PasswordHash) {
		writeError(w, http.StatusUnauthorized, "current password is incorrect")
		return
	}
	hash, err := security.HashPassword(req.NewPassword)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	if err := s.store.UpdateUserPassword(u.ID, hash); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to update password")
		return
	}
	_ = s.store.AppendAudit(u.ID, u.Email, u.Role, "auth.password_changed", "user", u.ID, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// handleRequestActionOTP issues a single-use 6-digit SMTP OTP bound to a specific destructive device action.
func (s *Server) handleRequestActionOTP(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	var req struct {
		DeviceID string `json:"device_id"`
		Action   string `json:"action"`
	}
	if err := readJSON(r, &req); err != nil || strings.TrimSpace(req.DeviceID) == "" || strings.TrimSpace(req.Action) == "" {
		writeError(w, http.StatusBadRequest, "device_id and action are required")
		return
	}
	smtpCfg := s.loadSMTPConfig()
	if !smtpCfg.Configured() {
		writeJSON(w, http.StatusOK, map[string]any{
			"sent":            false,
			"smtp_configured": false,
			"email":           c.Email,
			"message":         "SMTP is not configured on this server. Account password + explicit confirmation phrase are still required.",
		})
		return
	}
	code, err := security.GenerateOTP()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to generate action OTP")
		return
	}
	purpose := "destructive_action:" + strings.TrimSpace(req.DeviceID) + ":" + strings.TrimSpace(req.Action)
	if _, err := s.store.CreateOTP(c.UserID, c.Email, purpose, security.SHA256Hex([]byte(code)), 5*time.Minute); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to store action OTP")
		return
	}
	if err := mailer.SendOTP(smtpCfg, c.Email, "Destructive Device Command ("+req.Action+")", code); err != nil {
		writeError(w, http.StatusBadGateway, "failed to send verification OTP email: "+err.Error())
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "auth.action_otp_sent", "device", req.DeviceID, clientIP(r), map[string]any{"action": req.Action})
	writeJSON(w, http.StatusOK, map[string]any{
		"sent":            true,
		"smtp_configured": true,
		"email":           c.Email,
		"message":         "A 6-digit confirmation OTP was sent to " + c.Email + " (valid 5 minutes).",
	})
}

// ---------------- App-Lock User Profiles & SMTP Password Reset (Client & Admin Apps) ----------------

func (s *Server) handleAppLockRegister(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email       string `json:"email"`
		DisplayName string `json:"display_name"`
		Password    string `json:"password"`
		AppType     string `json:"app_type"` // client | admin
		DeviceID    string `json:"device_id"`
	}
	if err := readJSON(r, &req); err != nil || !strings.Contains(req.Email, "@") || len(req.Password) < 6 {
		writeError(w, http.StatusBadRequest, "valid email and password (6+ chars) are required")
		return
	}
	if req.AppType != "admin" {
		req.AppType = "client"
	}
	hash, err := security.HashPassword(req.Password)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	smtpCfg := s.loadSMTPConfig()
	autoVerify := !smtpCfg.Configured()
	prof, err := s.store.UpsertAppLockProfile(req.Email, req.AppType, req.DeviceID, req.DisplayName, hash, autoVerify)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to save app-lock profile")
		return
	}
	emailSent := false
	if smtpCfg.Configured() {
		if code, err := security.GenerateOTP(); err == nil {
			purpose := "app_lock_verify:" + req.AppType
			_, _ = s.store.CreateOTP(prof.ID, prof.Email, purpose, security.SHA256Hex([]byte(code)), 15*time.Minute)
			if err := mailer.SendOTP(smtpCfg, prof.Email, "TSL Aegis "+strings.ToUpper(req.AppType)+" Profile Verification", code); err == nil {
				emailSent = true
			}
		}
	}
	_ = s.store.AppendAudit(prof.ID, prof.Email, "app_lock_"+req.AppType, "applock.profile_register", "app_lock", prof.ID, clientIP(r), map[string]any{"device_id": req.DeviceID, "smtp_sent": emailSent})
	writeJSON(w, http.StatusCreated, map[string]any{
		"ok":                          true,
		"profile":                     prof,
		"smtp_configured":             smtpCfg.Configured(),
		"email_verification_required": emailSent,
		"message": func() string {
			if emailSent {
				return "Profile created! Enter the 6-digit verification code sent to " + prof.Email + "."
			}
			return "Profile created and secured locally & on server. Configure SMTP in Settings to enable email verification & OTP password recovery."
		}(),
	})
}

func (s *Server) handleAppLockVerifyEmail(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email   string `json:"email"`
		AppType string `json:"app_type"`
		Code    string `json:"code"`
	}
	if err := readJSON(r, &req); err != nil || !strings.Contains(req.Email, "@") || strings.TrimSpace(req.Code) == "" {
		writeError(w, http.StatusBadRequest, "email and 6-digit verification code required")
		return
	}
	if req.AppType != "admin" {
		req.AppType = "client"
	}
	purpose := "app_lock_verify:" + req.AppType
	if _, err := s.store.VerifyOTP(req.Email, purpose, security.SHA256Hex([]byte(strings.TrimSpace(req.Code)))); err != nil {
		writeError(w, http.StatusUnauthorized, err.Error())
		return
	}
	_ = s.store.MarkAppLockEmailVerified(req.Email, req.AppType)
	_ = s.store.AppendAudit("", req.Email, "app_lock_"+req.AppType, "applock.email_verified", "app_lock", req.Email, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "email_verified": true})
}

func (s *Server) handleAppLockVerify(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email    string `json:"email"`
		Password string `json:"password"`
		AppType  string `json:"app_type"`
	}
	if err := readJSON(r, &req); err != nil || !strings.Contains(req.Email, "@") || req.Password == "" {
		writeError(w, http.StatusBadRequest, "email and password required")
		return
	}
	if req.AppType != "admin" {
		req.AppType = "client"
	}
	prof, err := s.store.GetAppLockProfile(req.Email, req.AppType)
	if err != nil || !security.VerifyPassword(req.Password, prof.PasswordHash) {
		writeError(w, http.StatusUnauthorized, "invalid profile email or password")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "profile": prof})
}

func (s *Server) handleAppLockResetRequest(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email   string `json:"email"`
		AppType string `json:"app_type"`
	}
	if err := readJSON(r, &req); err != nil || !strings.Contains(req.Email, "@") {
		writeError(w, http.StatusBadRequest, "valid profile email required")
		return
	}
	if req.AppType != "admin" {
		req.AppType = "client"
	}
	smtpCfg := s.loadSMTPConfig()
	if !smtpCfg.Configured() {
		writeError(w, http.StatusServiceUnavailable, "SMTP is not configured on your TSL Aegis server. Configure SMTP in Web Portal -> Settings first.")
		return
	}
	prof, err := s.store.GetAppLockProfile(req.Email, req.AppType)
	if err == nil {
		if code, err := security.GenerateOTP(); err == nil {
			purpose := "app_lock_reset:" + req.AppType
			_, _ = s.store.CreateOTP(prof.ID, prof.Email, purpose, security.SHA256Hex([]byte(code)), 10*time.Minute)
			if err := mailer.SendOTP(smtpCfg, prof.Email, "TSL Aegis "+strings.ToUpper(req.AppType)+" App-Lock Password Reset", code); err != nil {
				writeError(w, http.StatusBadGateway, "SMTP delivery failed: "+err.Error())
				return
			}
			_ = s.store.AppendAudit(prof.ID, prof.Email, "app_lock_"+req.AppType, "applock.reset_requested", "app_lock", prof.ID, clientIP(r), nil)
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      true,
		"message": "If a profile exists for that email, a 6-digit password reset code has been sent via SMTP.",
	})
}

func (s *Server) handleAppLockResetConfirm(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email       string `json:"email"`
		AppType     string `json:"app_type"`
		Code        string `json:"code"`
		NewPassword string `json:"new_password"`
	}
	if err := readJSON(r, &req); err != nil || !strings.Contains(req.Email, "@") || len(req.NewPassword) < 6 {
		writeError(w, http.StatusBadRequest, "email, 6-digit code, and new_password (6+ chars) are required")
		return
	}
	if req.AppType != "admin" {
		req.AppType = "client"
	}
	purpose := "app_lock_reset:" + req.AppType
	if _, err := s.store.VerifyOTP(req.Email, purpose, security.SHA256Hex([]byte(strings.TrimSpace(req.Code)))); err != nil {
		writeError(w, http.StatusUnauthorized, err.Error())
		return
	}
	hash, err := security.HashPassword(req.NewPassword)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	if err := s.store.UpdateAppLockPassword(req.Email, req.AppType, hash); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to update app-lock password")
		return
	}
	_ = s.store.AppendAudit("", req.Email, "app_lock_"+req.AppType, "applock.reset_completed", "app_lock", req.Email, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "message": "App lock password reset successfully."})
}

func (s *Server) issueSessionResponse(w http.ResponseWriter, r *http.Request, u *storage.User) {
	access, exp, err := s.tokens.IssueAccessToken(u.ID, u.Email, u.Role, u.Name)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to issue token")
		return
	}
	refreshRaw := security.RandomHex(32)
	refreshExp := time.Now().UTC().Add(s.tokens.RefreshTTL())
	if err := s.store.SaveRefreshToken(u.ID, security.SHA256Hex([]byte(refreshRaw)), r.UserAgent(), clientIP(r), refreshExp); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to persist session")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"access_token":  access,
		"refresh_token": refreshRaw,
		"expires_at":    exp,
		"user":          u,
	})
}
