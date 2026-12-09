package api

import (
	"encoding/json"
	"net/http"
	"strconv"
	"strings"

	"github.com/TheHackitect/tsl-aegis/server/internal/mailer"
	"github.com/TheHackitect/tsl-aegis/server/internal/security"
	"github.com/TheHackitect/tsl-aegis/server/internal/storage"
)

func (s *Server) handleListUsers(w http.ResponseWriter, r *http.Request) {
	users, err := s.store.ListUsers()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to list users")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"users": users})
}

func (s *Server) handleCreateUser(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	var req struct {
		Email    string `json:"email"`
		Name     string `json:"name"`
		Password string `json:"password"`
		Role     string `json:"role"`
	}
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	if _, ok := roleRank[req.Role]; !ok {
		req.Role = "viewer"
	}
	hash, err := security.HashPassword(req.Password)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	u, err := s.store.CreateUser(req.Email, req.Name, hash, req.Role)
	if err != nil {
		writeError(w, http.StatusConflict, "user email already exists")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "user.create", "user", u.ID, clientIP(r), map[string]any{"email": u.Email, "role": u.Role})
	writeJSON(w, http.StatusCreated, map[string]any{"user": u})
}

func (s *Server) handleUpdateUser(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id := r.PathValue("id")
	u, err := s.store.GetUserByID(id)
	if err != nil {
		writeError(w, http.StatusNotFound, "user not found")
		return
	}
	var req struct {
		Name       string `json:"name"`
		Role       string `json:"role"`
		Active     *bool  `json:"active"`
		MFAEnabled *bool  `json:"mfa_enabled"`
	}
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	name := u.Name
	if strings.TrimSpace(req.Name) != "" {
		name = strings.TrimSpace(req.Name)
	}
	role := u.Role
	if _, ok := roleRank[req.Role]; ok {
		role = req.Role
	}
	active := u.Active
	if req.Active != nil {
		active = *req.Active
	}
	mfa := u.MFAEnabled
	if req.MFAEnabled != nil {
		mfa = *req.MFAEnabled
	}
	if err := s.store.UpdateUser(id, name, role, active, mfa); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to update user")
		return
	}
	if !active {
		_ = s.store.RevokeUserTokens(id)
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "user.update", "user", id, clientIP(r), map[string]any{"role": role, "active": active})
	updated, _ := s.store.GetUserByID(id)
	writeJSON(w, http.StatusOK, map[string]any{"user": updated})
}

func (s *Server) handleDeleteUser(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	id := r.PathValue("id")
	if id == c.UserID {
		writeError(w, http.StatusBadRequest, "cannot delete your own account")
		return
	}
	if err := s.store.DeleteUser(id); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to delete user")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "user.delete", "user", id, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) handleListAudit(w http.ResponseWriter, r *http.Request) {
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	logs, err := s.store.ListAuditLogs(limit)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to load audit logs")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"logs": logs})
}

func (s *Server) handleVerifyAudit(w http.ResponseWriter, r *http.Request) {
	valid, count, brokenID, err := s.store.VerifyAuditChain()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to verify audit chain")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"valid":     valid,
		"entries":   count,
		"broken_id": brokenID,
	})
}

func (s *Server) handleGetSMTP(w http.ResponseWriter, r *http.Request) {
	cfg := s.loadSMTPConfig()
	hasPass := cfg.Password != ""
	cfg.Password = ""
	writeJSON(w, http.StatusOK, map[string]any{
		"smtp":         cfg,
		"has_password": hasPass,
		"configured":   cfg.Configured(),
	})
}

func (s *Server) handleUpdateSMTP(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	var req mailer.SMTPConfig
	if err := readJSON(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid SMTP JSON")
		return
	}
	existing := s.loadSMTPConfig()
	if req.Password == "" && existing.Password != "" {
		req.Password = existing.Password
	}
	if req.Password != "" {
		enc, err := s.box.Encrypt(req.Password)
		if err != nil {
			writeError(w, http.StatusInternalServerError, "failed to encrypt SMTP password")
			return
		}
		req.Password = enc
	}
	raw, _ := json.Marshal(req)
	if err := s.store.SetSetting("smtp_config", string(raw)); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to persist SMTP config")
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "settings.smtp_update", "settings", "smtp_config", clientIP(r), map[string]any{"host": req.Host, "port": req.Port})
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) handleTestSMTP(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	var req struct {
		To string `json:"to"`
	}
	_ = readJSON(r, &req)
	if req.To == "" {
		req.To = c.Email
	}
	cfg := s.loadSMTPConfig()
	if err := mailer.SendMail(cfg, req.To, "TSL Aegis SMTP Verification", "This is a verified SMTP test message from your TSL Aegis Server (Thehackitect Solutions Limited — https://tslweb.site)."); err != nil {
		writeError(w, http.StatusBadGateway, err.Error())
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "settings.smtp_test", "settings", req.To, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "sent_to": req.To})
}

func (s *Server) handleListBackups(w http.ResponseWriter, r *http.Request) {
	list, err := s.store.ListBackups()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to list backups")
		return
	}
	if list == nil {
		list = make([]storage.BackupInfo, 0)
	}
	writeJSON(w, http.StatusOK, map[string]any{"backups": list})
}

func (s *Server) handleCreateBackup(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	info, err := s.store.CreateBackup()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "backup failed: "+err.Error())
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "backup.create", "backup", info.Filename, clientIP(r), info)
	writeJSON(w, http.StatusCreated, map[string]any{"backup": info})
}

func (s *Server) handleDownloadBackup(w http.ResponseWriter, r *http.Request) {
	fn := r.PathValue("filename")
	p, err := s.store.BackupPath(fn)
	if err != nil {
		writeError(w, http.StatusNotFound, "backup not found")
		return
	}
	w.Header().Set("Content-Disposition", "attachment; filename=\""+fn+"\"")
	http.ServeFile(w, r, p)
}

func (s *Server) handleRestoreBackup(w http.ResponseWriter, r *http.Request) {
	c := getClaims(r)
	fn := r.PathValue("filename")
	if err := s.store.RestoreBackup(fn); err != nil {
		writeError(w, http.StatusBadRequest, "restore failed: "+err.Error())
		return
	}
	_ = s.store.AppendAudit(c.UserID, c.Email, c.Role, "backup.restore", "backup", fn, clientIP(r), nil)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "restored": fn})
}
