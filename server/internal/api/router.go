package api

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"io/fs"
	"net"
	"net/http"
	"path"
	"strings"
	"sync"
	"time"

	"github.com/TheHackitect/tsl-aegis/server/internal/config"
	"github.com/TheHackitect/tsl-aegis/server/internal/mailer"
	"github.com/TheHackitect/tsl-aegis/server/internal/realtime"
	"github.com/TheHackitect/tsl-aegis/server/internal/security"
	"github.com/TheHackitect/tsl-aegis/server/internal/storage"
	"github.com/TheHackitect/tsl-aegis/server/webdist"
)

type ctxKey string

const (
	ctxClaimsKey ctxKey = "claims"
	ctxDeviceKey ctxKey = "device"
)

type Server struct {
	cfg            *config.Config
	store          *storage.Store
	box            *security.SecretBox
	tokens         *security.TokenManager
	nonces         *security.NonceCache
	limiter        *security.RateLimiter
	authLimit      *security.RateLimiter
	hub            *realtime.Hub
	startedAt      time.Time
	mux            *http.ServeMux
	alertMu        sync.Mutex
	lowBatLastSent map[string]time.Time
	updateCacheMu  sync.Mutex
	updateCache    map[string]any
	updateCachedAt time.Time
}

func NewServer(cfg *config.Config, store *storage.Store) (*Server, error) {
	box, err := security.NewSecretBox(cfg.EncKeyHex)
	if err != nil {
		return nil, err
	}
	s := &Server{
		cfg:       cfg,
		store:     store,
		box:       box,
		tokens:    security.NewTokenManager(cfg.JWTSecret, cfg.AccessTokenTTLMin, cfg.RefreshTokenTTLDays),
		nonces:    security.NewNonceCache(5 * time.Minute),
		limiter:   security.NewRateLimiter(cfg.RateLimitRPM),
		authLimit: security.NewRateLimiter(30),
		hub:            realtime.NewHub(),
		startedAt:      time.Now().UTC(),
		mux:            http.NewServeMux(),
		lowBatLastSent: make(map[string]time.Time),
	}
	s.bootstrapInitialAdmin()
	s.registerRoutes()
	return s, nil
}

func (s *Server) bootstrapInitialAdmin() {
	n, err := s.store.UserCount()
	if err != nil || n > 0 {
		return
	}
	if s.cfg.BootstrapAdminEmail != "" && s.cfg.BootstrapAdminPass != "" {
		hash, err := security.HashPassword(s.cfg.BootstrapAdminPass)
		if err == nil {
			u, err := s.store.CreateUser(s.cfg.BootstrapAdminEmail, s.cfg.BootstrapAdminName, hash, "super_admin")
			if err == nil {
				_ = s.store.AppendAudit(u.ID, u.Email, u.Role, "auth.bootstrap_admin", "user", u.ID, "localhost", map[string]any{"source": "env"})
			}
		}
	}
}

func (s *Server) Handler() http.Handler {
	return s.securityHeaders(s.cors(s.rateLimitMiddleware(s.mux)))
}

func (s *Server) registerRoutes() {
	// Health & Public status
	s.mux.HandleFunc("GET /api/v1/health", s.handleHealth)
	s.mux.HandleFunc("GET /api/v1/updates/latest", s.handleLatestRelease)
	s.mux.HandleFunc("GET /api/v1/auth/setup-status", s.handleSetupStatus)
	s.mux.HandleFunc("POST /api/v1/auth/setup", s.handleInitialSetup)
	s.mux.HandleFunc("POST /api/v1/auth/login", s.handleLogin)
	s.mux.HandleFunc("POST /api/v1/auth/verify-otp", s.handleVerifyOTP)
	s.mux.HandleFunc("POST /api/v1/auth/refresh", s.handleRefresh)
	s.mux.HandleFunc("POST /api/v1/auth/password-reset/request", s.handlePasswordResetRequest)
	s.mux.HandleFunc("POST /api/v1/auth/password-reset/confirm", s.handlePasswordResetConfirm)

	// Client & Mobile Admin Internal App-Lock Profile & SMTP Password Reset
	s.mux.HandleFunc("POST /api/v1/app-lock/register", s.handleAppLockRegister)
	s.mux.HandleFunc("POST /api/v1/app-lock/verify-email", s.handleAppLockVerifyEmail)
	s.mux.HandleFunc("POST /api/v1/app-lock/verify", s.handleAppLockVerify)
	s.mux.HandleFunc("POST /api/v1/app-lock/reset/request", s.handleAppLockResetRequest)
	s.mux.HandleFunc("POST /api/v1/app-lock/reset/confirm", s.handleAppLockResetConfirm)

	// Authenticated Admin endpoints
	s.mux.Handle("POST /api/v1/auth/logout", s.requireAuth("viewer", s.handleLogout))
	s.mux.Handle("GET /api/v1/auth/me", s.requireAuth("viewer", s.handleMe))
	s.mux.Handle("PUT /api/v1/auth/me/mfa", s.requireAuth("viewer", s.handleToggleMyMFA))
	s.mux.Handle("PUT /api/v1/auth/me/password", s.requireAuth("viewer", s.handleChangeMyPassword))
	s.mux.Handle("POST /api/v1/auth/action-otp", s.requireAuth("admin", s.handleRequestActionOTP))

	// Fleet Overview, Groups & Enrollment
	s.mux.Handle("GET /api/v1/fleet/summary", s.requireAuth("viewer", s.handleFleetSummary))
	s.mux.Handle("GET /api/v1/groups", s.requireAuth("viewer", s.handleListGroups))
	s.mux.Handle("POST /api/v1/groups", s.requireAuth("admin", s.handleCreateGroup))
	s.mux.Handle("DELETE /api/v1/groups/{id}", s.requireAuth("admin", s.handleDeleteGroup))

	s.mux.Handle("GET /api/v1/enrollment-tokens", s.requireAuth("admin", s.handleListEnrollmentTokens))
	s.mux.Handle("POST /api/v1/enrollment-tokens", s.requireAuth("admin", s.handleCreateEnrollmentToken))
	s.mux.Handle("DELETE /api/v1/enrollment-tokens/{token}", s.requireAuth("admin", s.handleRevokeEnrollmentToken))

	// Devices Management
	s.mux.Handle("GET /api/v1/devices", s.requireAuth("viewer", s.handleListDevices))
	s.mux.Handle("GET /api/v1/devices/{id}", s.requireAuth("viewer", s.handleGetDevice))
	s.mux.Handle("PATCH /api/v1/devices/{id}", s.requireAuth("admin", s.handleUpdateDevice))
	s.mux.Handle("POST /api/v1/devices/{id}/revoke", s.requireAuth("admin", s.handleRevokeDevice))
	s.mux.Handle("POST /api/v1/devices/{id}/reactivate", s.requireAuth("admin", s.handleReactivateDevice))
	s.mux.Handle("DELETE /api/v1/devices/{id}", s.requireAuth("super_admin", s.handleDeleteDevice))
	s.mux.Handle("POST /api/v1/devices/{id}/lost-mode", s.requireAuth("admin", s.handleLostMode))
	s.mux.Handle("POST /api/v1/devices/{id}/lock", s.requireAuth("admin", s.handleRemoteLock))
	s.mux.Handle("POST /api/v1/devices/bulk", s.requireAuth("admin", s.handleBulkAction))

	// Telemetry, Locations & Geofences
	s.mux.Handle("GET /api/v1/devices/{id}/telemetry", s.requireAuth("viewer", s.handleGetTelemetry))
	s.mux.Handle("GET /api/v1/devices/{id}/locations", s.requireAuth("viewer", s.handleGetLocations))
	s.mux.Handle("GET /api/v1/geofences", s.requireAuth("viewer", s.handleListGeofences))
	s.mux.Handle("POST /api/v1/geofences", s.requireAuth("operator", s.handleCreateGeofence))
	s.mux.Handle("DELETE /api/v1/geofences/{id}", s.requireAuth("admin", s.handleDeleteGeofence))

	// Commands, Remote Shell & Remote Assistance Sessions
	s.mux.Handle("GET /api/v1/devices/{id}/commands", s.requireAuth("viewer", s.handleListCommands))
	s.mux.Handle("POST /api/v1/devices/{id}/commands", s.requireAuth("operator", s.handleCreateCommand))
	s.mux.Handle("GET /api/v1/devices/{id}/sessions", s.requireAuth("viewer", s.handleListRemoteSessions))
	s.mux.Handle("POST /api/v1/devices/{id}/sessions", s.requireAuth("operator", s.handleCreateRemoteSession))
	s.mux.Handle("POST /api/v1/devices/{id}/sessions/end-all", s.requireAuth("operator", s.handleEndAllRemoteSessions))
	s.mux.Handle("POST /api/v1/sessions/{id}/end", s.requireAuth("operator", s.handleEndRemoteSession))

	// Security Events
	s.mux.Handle("GET /api/v1/events", s.requireAuth("viewer", s.handleListEvents))
	s.mux.Handle("POST /api/v1/events/ack-all", s.requireAuth("operator", s.handleAckAllEvents))
	s.mux.Handle("POST /api/v1/events/{id}/ack", s.requireAuth("operator", s.handleAckEvent))

	// Administration: Users, Audit, SMTP, Backups, Versions
	s.mux.Handle("GET /api/v1/users", s.requireAuth("admin", s.handleListUsers))
	s.mux.Handle("POST /api/v1/users", s.requireAuth("super_admin", s.handleCreateUser))
	s.mux.Handle("PATCH /api/v1/users/{id}", s.requireAuth("super_admin", s.handleUpdateUser))
	s.mux.Handle("DELETE /api/v1/users/{id}", s.requireAuth("super_admin", s.handleDeleteUser))

	s.mux.Handle("GET /api/v1/audit", s.requireAuth("admin", s.handleListAudit))
	s.mux.Handle("GET /api/v1/audit/verify", s.requireAuth("admin", s.handleVerifyAudit))

	s.mux.Handle("GET /api/v1/settings/smtp", s.requireAuth("admin", s.handleGetSMTP))
	s.mux.Handle("PUT /api/v1/settings/smtp", s.requireAuth("super_admin", s.handleUpdateSMTP))
	s.mux.Handle("POST /api/v1/settings/smtp/test", s.requireAuth("super_admin", s.handleTestSMTP))

	s.mux.Handle("GET /api/v1/backups", s.requireAuth("admin", s.handleListBackups))
	s.mux.Handle("POST /api/v1/backups", s.requireAuth("super_admin", s.handleCreateBackup))
	s.mux.Handle("GET /api/v1/backups/{filename}/download", s.requireAuth("super_admin", s.handleDownloadBackup))
	s.mux.Handle("POST /api/v1/backups/{filename}/restore", s.requireAuth("super_admin", s.handleRestoreBackup))

	// Device Agent API (HMAC Authenticated except initial enrollment)
	s.mux.HandleFunc("POST /api/v1/device/enroll", s.handleDeviceEnroll)
	s.mux.Handle("POST /api/v1/device/telemetry", s.requireDeviceAuth(s.handleDeviceTelemetry))
	s.mux.Handle("POST /api/v1/device/location", s.requireDeviceAuth(s.handleDeviceLocation))
	s.mux.Handle("POST /api/v1/device/event", s.requireDeviceAuth(s.handleDeviceEvent))
	s.mux.Handle("GET /api/v1/device/commands/pending", s.requireDeviceAuth(s.handleDevicePendingCommands))
	s.mux.Handle("POST /api/v1/device/commands/{id}/result", s.requireDeviceAuth(s.handleDeviceCommandResult))
	s.mux.Handle("GET /api/v1/device/policy", s.requireDeviceAuth(s.handleDevicePolicy))

	// Real-Time WebSockets
	s.mux.HandleFunc("GET /ws/admin", s.handleAdminWS)
	s.mux.HandleFunc("GET /ws/device", s.handleDeviceWS)

	// Embedded Web Portal SPA
	dist, err := webdist.DistFS()
	if err == nil {
		s.mux.Handle("/", spaFileServer(dist))
	}
}

func spaFileServer(root fs.FS) http.Handler {
	fileServer := http.FileServer(http.FS(root))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.URL.Path, "/api/") || strings.HasPrefix(r.URL.Path, "/ws/") {
			http.NotFound(w, r)
			return
		}
		clean := strings.TrimPrefix(path.Clean(r.URL.Path), "/")
		if clean == "" {
			clean = "index.html"
		}
		if f, err := root.Open(clean); err == nil {
			_ = f.Close()
			fileServer.ServeHTTP(w, r)
			return
		}
		// Fallback to index.html for client-side routing
		indexBytes, err := fs.ReadFile(root, "index.html")
		if err != nil {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = w.Write(indexBytes)
	})
}

// ---------------- Middleware ----------------

var roleRank = map[string]int{
	"viewer":      1,
	"operator":    2,
	"admin":       3,
	"super_admin": 4,
}

func (s *Server) requireAuth(minRole string, next http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		auth := r.Header.Get("Authorization")
		if !strings.HasPrefix(auth, "Bearer ") {
			writeError(w, http.StatusUnauthorized, "missing bearer token")
			return
		}
		claims, err := s.tokens.ParseAccessToken(strings.TrimPrefix(auth, "Bearer "))
		if err != nil {
			writeError(w, http.StatusUnauthorized, "invalid or expired token")
			return
		}
		user, err := s.store.GetUserByID(claims.UserID)
		if err != nil || !user.Active {
			writeError(w, http.StatusUnauthorized, "account inactive or not found")
			return
		}
		if roleRank[user.Role] < roleRank[minRole] {
			writeError(w, http.StatusForbidden, "insufficient permissions for role: "+user.Role)
			return
		}
		claims.Role = user.Role
		ctx := context.WithValue(r.Context(), ctxClaimsKey, claims)
		next.ServeHTTP(w, r.WithContext(ctx))
	})
}

func (s *Server) requireDeviceAuth(next http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		devID := r.Header.Get("X-Device-ID")
		ts := r.Header.Get("X-Device-Timestamp")
		nonce := r.Header.Get("X-Device-Nonce")
		sig := r.Header.Get("X-Device-Signature")
		if devID == "" {
			writeError(w, http.StatusUnauthorized, "missing X-Device-ID")
			return
		}
		dev, err := s.store.GetDevice(devID)
		if err != nil || dev.Revoked {
			writeError(w, http.StatusUnauthorized, "device not found or revoked")
			return
		}
		secret, err := s.box.Decrypt(dev.SecretEnc)
		if err != nil {
			writeError(w, http.StatusInternalServerError, "device credential error")
			return
		}
		body, err := io.ReadAll(io.LimitReader(r.Body, 16*1024*1024))
		if err != nil {
			writeError(w, http.StatusBadRequest, "unable to read body")
			return
		}
		r.Body = io.NopCloser(bytes.NewReader(body))

		if err := s.nonces.VerifyDeviceRequest(secret, devID, r.Method, r.URL.Path, ts, nonce, sig, body); err != nil {
			writeError(w, http.StatusUnauthorized, err.Error())
			return
		}
		ctx := context.WithValue(r.Context(), ctxDeviceKey, dev)
		next.ServeHTTP(w, r.WithContext(ctx))
	})
}

func (s *Server) rateLimitMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		ip := clientIP(r)
		if strings.HasPrefix(r.URL.Path, "/api/v1/auth/") || r.URL.Path == "/api/v1/device/enroll" {
			if !s.authLimit.Allow("auth:" + ip) {
				writeError(w, http.StatusTooManyRequests, "rate limit exceeded")
				return
			}
		} else if strings.HasPrefix(r.URL.Path, "/api/") && !strings.HasPrefix(r.URL.Path, "/api/v1/device/") {
			if !s.limiter.Allow("api:" + ip) {
				writeError(w, http.StatusTooManyRequests, "rate limit exceeded")
				return
			}
		}
		next.ServeHTTP(w, r)
	})
}

func (s *Server) securityHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("X-Frame-Options", "SAMEORIGIN")
		w.Header().Set("Referrer-Policy", "strict-origin-when-cross-origin")
		w.Header().Set("X-Powered-By", "TSL Aegis / Thehackitect Solutions Limited")
		next.ServeHTTP(w, r)
	})
}

func (s *Server) cors(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		origin := r.Header.Get("Origin")
		if origin != "" {
			w.Header().Set("Access-Control-Allow-Origin", origin)
			w.Header().Set("Access-Control-Allow-Credentials", "true")
			w.Header().Set("Access-Control-Allow-Headers", "Authorization, Content-Type, X-Device-ID, X-Device-Timestamp, X-Device-Nonce, X-Device-Signature")
			w.Header().Set("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS")
		}
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}

// ---------------- Helpers ----------------

func getClaims(r *http.Request) *security.Claims {
	c, _ := r.Context().Value(ctxClaimsKey).(*security.Claims)
	return c
}

func getDevice(r *http.Request) *storage.Device {
	d, _ := r.Context().Value(ctxDeviceKey).(*storage.Device)
	return d
}

func clientIP(r *http.Request) string {
	if xff := r.Header.Get("X-Forwarded-For"); xff != "" {
		return strings.TrimSpace(strings.Split(xff, ",")[0])
	}
	if xr := r.Header.Get("X-Real-IP"); xr != "" {
		return strings.TrimSpace(xr)
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err == nil {
		return host
	}
	return r.RemoteAddr
}

func readJSON(r *http.Request, dst any) error {
	defer r.Body.Close()
	dec := json.NewDecoder(io.LimitReader(r.Body, 16*1024*1024))
	return dec.Decode(dst)
}

func writeJSON(w http.ResponseWriter, status int, payload any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(payload)
}

func writeError(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]any{"error": msg})
}

func (s *Server) loadSMTPConfig() mailer.SMTPConfig {
	raw, ok := s.store.GetSetting("smtp_config")
	if !ok || raw == "" {
		return mailer.SMTPConfig{}
	}
	var cfg mailer.SMTPConfig
	if err := json.Unmarshal([]byte(raw), &cfg); err != nil {
		return mailer.SMTPConfig{}
	}
	if cfg.Password != "" {
		if dec, err := s.box.Decrypt(cfg.Password); err == nil {
			cfg.Password = dec
		}
	}
	return cfg
}
