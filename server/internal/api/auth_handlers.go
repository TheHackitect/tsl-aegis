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
