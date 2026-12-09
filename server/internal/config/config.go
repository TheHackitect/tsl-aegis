package config

import (
	"crypto/rand"
	"encoding/hex"
	"os"
	"path/filepath"
	"strconv"
	"strings"
)

const AppVersion = "1.1.0"

// Config holds runtime server configuration loaded from environment variables.
type Config struct {
	BindAddr              string
	DataDir               string
	PublicURL             string
	JWTSecret             string
	EncKeyHex             string
	AccessTokenTTLMin     int
	RefreshTokenTTLDays   int
	RateLimitRPM          int
	BootstrapAdminEmail   string
	BootstrapAdminPass    string
	BootstrapAdminName    string
	LogLevel              string
}

func Load() (*Config, error) {
	dataDir := getEnv("AEGIS_DATA_DIR", "./data")
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return nil, err
	}
	if err := os.MkdirAll(filepath.Join(dataDir, "backups"), 0o700); err != nil {
		return nil, err
	}
	if err := os.MkdirAll(filepath.Join(dataDir, "files"), 0o700); err != nil {
		return nil, err
	}

	jwtSecret := getEnv("AEGIS_JWT_SECRET", "")
	if len(jwtSecret) < 32 {
		jwtSecret = loadOrGenerateSecret(filepath.Join(dataDir, ".jwt_secret"))
	}

	encKey := getEnv("AEGIS_ENC_KEY", "")
	if len(encKey) != 64 {
		encKey = loadOrGenerateSecret(filepath.Join(dataDir, ".enc_key"))
	}

	return &Config{
		BindAddr:            getEnv("AEGIS_BIND_ADDR", "0.0.0.0:8440"),
		DataDir:             dataDir,
		PublicURL:           strings.TrimRight(getEnv("AEGIS_PUBLIC_URL", "http://127.0.0.1:8440"), "/"),
		JWTSecret:           jwtSecret,
		EncKeyHex:           encKey,
		AccessTokenTTLMin:   getEnvInt("AEGIS_ACCESS_TOKEN_TTL_MIN", 15),
		RefreshTokenTTLDays: getEnvInt("AEGIS_REFRESH_TOKEN_TTL_DAYS", 7),
		RateLimitRPM:        getEnvInt("AEGIS_RATE_LIMIT_RPM", 120),
		BootstrapAdminEmail: getEnv("AEGIS_BOOTSTRAP_ADMIN_EMAIL", ""),
		BootstrapAdminPass:  getEnv("AEGIS_BOOTSTRAP_ADMIN_PASSWORD", ""),
		BootstrapAdminName:  getEnv("AEGIS_BOOTSTRAP_ADMIN_NAME", "TSL Administrator"),
		LogLevel:            getEnv("AEGIS_LOG_LEVEL", "info"),
	}, nil
}

func loadOrGenerateSecret(path string) string {
	if raw, err := os.ReadFile(path); err == nil {
		s := strings.TrimSpace(string(raw))
		if len(s) == 64 {
			return s
		}
	}
	buf := make([]byte, 32)
	_, _ = rand.Read(buf)
	secret := hex.EncodeToString(buf)
	_ = os.WriteFile(path, []byte(secret+"\n"), 0o600)
	return secret
}

func getEnv(key, fallback string) string {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		return v
	}
	return fallback
}

func getEnvInt(key string, fallback int) int {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		if n, err := strconv.Atoi(v); err == nil && n > 0 {
			return n
		}
	}
	return fallback
}
