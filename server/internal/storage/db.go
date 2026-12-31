package storage

import (
	"database/sql"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	_ "modernc.org/sqlite"
)

type Store struct {
	db      *sql.DB
	dbMu    sync.RWMutex
	dbPath  string
	dataDir string
	auditMu sync.Mutex
}

func (s *Store) getDB() *sql.DB {
	s.dbMu.RLock()
	defer s.dbMu.RUnlock()
	return s.db
}

func Open(dataDir string) (*Store, error) {
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return nil, err
	}
	if err := os.MkdirAll(filepath.Join(dataDir, "backups"), 0o700); err != nil {
		return nil, err
	}
	dbPath := filepath.Join(dataDir, "aegis.db")
	dsn := fmt.Sprintf("file:%s?_pragma=journal_mode(WAL)&_pragma=foreign_keys(ON)&_pragma=busy_timeout(5000)&_pragma=synchronous(NORMAL)", dbPath)
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1) // Serialize SQLite writes cleanly with zero SQLITE_BUSY contention
	if err := db.Ping(); err != nil {
		_ = db.Close()
		return nil, err
	}
	s := &Store{db: db, dbPath: dbPath, dataDir: dataDir}
	if err := s.migrate(); err != nil {
		_ = db.Close()
		return nil, err
	}
	return s, nil
}

func (s *Store) Close() error {
	if s.db != nil {
		return s.db.Close()
	}
	return nil
}

func (s *Store) DB() *sql.DB {
	return s.db
}

func (s *Store) migrate() error {
	schema := `
CREATE TABLE IF NOT EXISTS users (
	id TEXT PRIMARY KEY,
	email TEXT NOT NULL UNIQUE,
	name TEXT NOT NULL,
	password_hash TEXT NOT NULL,
	role TEXT NOT NULL DEFAULT 'viewer',
	mfa_enabled INTEGER NOT NULL DEFAULT 0,
	active INTEGER NOT NULL DEFAULT 1,
	created_at DATETIME NOT NULL,
	last_login_at DATETIME
);

CREATE TABLE IF NOT EXISTS refresh_tokens (
	id TEXT PRIMARY KEY,
	user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
	token_hash TEXT NOT NULL UNIQUE,
	user_agent TEXT NOT NULL DEFAULT '',
	ip TEXT NOT NULL DEFAULT '',
	expires_at DATETIME NOT NULL,
	revoked_at DATETIME,
	created_at DATETIME NOT NULL
);

CREATE TABLE IF NOT EXISTS otp_codes (
	id TEXT PRIMARY KEY,
	user_id TEXT NOT NULL,
	email TEXT NOT NULL,
	purpose TEXT NOT NULL,
	code_hash TEXT NOT NULL,
	attempts INTEGER NOT NULL DEFAULT 0,
	expires_at DATETIME NOT NULL,
	used_at DATETIME,
	created_at DATETIME NOT NULL
);

CREATE TABLE IF NOT EXISTS device_groups (
	id TEXT PRIMARY KEY,
	name TEXT NOT NULL UNIQUE,
	description TEXT NOT NULL DEFAULT '',
	color TEXT NOT NULL DEFAULT '#0ea5e9',
	policy_json TEXT NOT NULL DEFAULT '{}',
	created_at DATETIME NOT NULL
);

CREATE TABLE IF NOT EXISTS enrollment_tokens (
	token TEXT PRIMARY KEY,
	label TEXT NOT NULL DEFAULT '',
	group_id TEXT NOT NULL DEFAULT '',
	max_uses INTEGER NOT NULL DEFAULT 1,
	uses INTEGER NOT NULL DEFAULT 0,
	created_by TEXT NOT NULL,
	expires_at DATETIME NOT NULL,
	revoked INTEGER NOT NULL DEFAULT 0,
	created_at DATETIME NOT NULL
);

CREATE TABLE IF NOT EXISTS devices (
	id TEXT PRIMARY KEY,
	name TEXT NOT NULL,
	platform TEXT NOT NULL DEFAULT 'android',
	group_id TEXT NOT NULL DEFAULT '',
	labels_json TEXT NOT NULL DEFAULT '[]',
	manufacturer TEXT NOT NULL DEFAULT '',
	model TEXT NOT NULL DEFAULT '',
	os_version TEXT NOT NULL DEFAULT '',
	security_patch TEXT NOT NULL DEFAULT '',
	arch TEXT NOT NULL DEFAULT '',
	root_status TEXT NOT NULL DEFAULT 'unknown',
	device_owner INTEGER NOT NULL DEFAULT 0,
	app_version TEXT NOT NULL DEFAULT '',
	secret_enc TEXT NOT NULL,
	identity_hash TEXT NOT NULL DEFAULT '',
	status TEXT NOT NULL DEFAULT 'enrolled',
	lost_mode INTEGER NOT NULL DEFAULT 0,
	lost_message TEXT NOT NULL DEFAULT '',
	policy_json TEXT NOT NULL DEFAULT '{}',
	last_ip TEXT NOT NULL DEFAULT '',
	last_seen_at DATETIME,
	enrolled_at DATETIME NOT NULL,
	revoked INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS telemetry_samples (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
	battery_pct INTEGER NOT NULL DEFAULT -1,
	charging INTEGER NOT NULL DEFAULT 0,
	battery_temp REAL NOT NULL DEFAULT 0,
	battery_health TEXT NOT NULL DEFAULT 'unknown',
	ram_used_mb INTEGER NOT NULL DEFAULT 0,
	ram_total_mb INTEGER NOT NULL DEFAULT 0,
	storage_used_mb INTEGER NOT NULL DEFAULT 0,
	storage_total_mb INTEGER NOT NULL DEFAULT 0,
	cpu_pct REAL NOT NULL DEFAULT 0,
	wifi_ssid TEXT NOT NULL DEFAULT '',
	network_type TEXT NOT NULL DEFAULT '',
	signal_dbm INTEGER NOT NULL DEFAULT 0,
	running_apps_json TEXT NOT NULL DEFAULT '[]',
	extra_json TEXT NOT NULL DEFAULT '{}',
	recorded_at DATETIME NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_telemetry_device_time ON telemetry_samples(device_id, recorded_at DESC);

CREATE TABLE IF NOT EXISTS location_points (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
	lat REAL NOT NULL,
	lng REAL NOT NULL,
	accuracy_m REAL NOT NULL DEFAULT 0,
	speed_mps REAL NOT NULL DEFAULT 0,
	bearing REAL NOT NULL DEFAULT 0,
	provider TEXT NOT NULL DEFAULT 'fused',
	recorded_at DATETIME NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_location_device_time ON location_points(device_id, recorded_at DESC);

CREATE TABLE IF NOT EXISTS geofences (
	id TEXT PRIMARY KEY,
	name TEXT NOT NULL,
	device_id TEXT NOT NULL DEFAULT '',
	group_id TEXT NOT NULL DEFAULT '',
	lat REAL NOT NULL,
	lng REAL NOT NULL,
	radius_m REAL NOT NULL,
	notify_enter INTEGER NOT NULL DEFAULT 1,
	notify_exit INTEGER NOT NULL DEFAULT 1,
	active INTEGER NOT NULL DEFAULT 1,
	created_at DATETIME NOT NULL
);

CREATE TABLE IF NOT EXISTS device_geofence_state (
	device_id TEXT NOT NULL,
	geofence_id TEXT NOT NULL,
	inside INTEGER NOT NULL DEFAULT 0,
	updated_at DATETIME NOT NULL,
	PRIMARY KEY (device_id, geofence_id)
);

CREATE TABLE IF NOT EXISTS commands (
	id TEXT PRIMARY KEY,
	device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
	issued_by TEXT NOT NULL,
	actor_email TEXT NOT NULL,
	type TEXT NOT NULL,
	payload_json TEXT NOT NULL DEFAULT '{}',
	requires_root INTEGER NOT NULL DEFAULT 0,
	status TEXT NOT NULL DEFAULT 'queued',
	stdout TEXT NOT NULL DEFAULT '',
	stderr TEXT NOT NULL DEFAULT '',
	exit_code INTEGER NOT NULL DEFAULT 0,
	created_at DATETIME NOT NULL,
	updated_at DATETIME NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_commands_device_time ON commands(device_id, created_at DESC);

CREATE TABLE IF NOT EXISTS security_events (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	device_id TEXT NOT NULL DEFAULT '',
	severity TEXT NOT NULL DEFAULT 'info',
	event_type TEXT NOT NULL,
	title TEXT NOT NULL,
	details_json TEXT NOT NULL DEFAULT '{}',
	acknowledged INTEGER NOT NULL DEFAULT 0,
	created_at DATETIME NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_sec_events_time ON security_events(created_at DESC);

CREATE TABLE IF NOT EXISTS remote_sessions (
	id TEXT PRIMARY KEY,
	device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
	session_type TEXT NOT NULL,
	initiated_by TEXT NOT NULL,
	status TEXT NOT NULL DEFAULT 'pending_consent',
	consent_required INTEGER NOT NULL DEFAULT 1,
	config_json TEXT NOT NULL DEFAULT '{}',
	created_at DATETIME NOT NULL,
	ended_at DATETIME
);

CREATE TABLE IF NOT EXISTS audit_logs (
	id INTEGER PRIMARY KEY AUTOINCREMENT,
	prev_hash TEXT NOT NULL,
	entry_hash TEXT NOT NULL,
	actor_id TEXT NOT NULL,
	actor_email TEXT NOT NULL,
	actor_role TEXT NOT NULL,
	action TEXT NOT NULL,
	target_type TEXT NOT NULL,
	target_id TEXT NOT NULL,
	ip TEXT NOT NULL,
	metadata_json TEXT NOT NULL DEFAULT '{}',
	created_at DATETIME NOT NULL
);

CREATE TABLE IF NOT EXISTS settings (
	key TEXT PRIMARY KEY,
	value TEXT NOT NULL,
	updated_at DATETIME NOT NULL
);

CREATE TABLE IF NOT EXISTS app_lock_profiles (
	id TEXT PRIMARY KEY,
	email TEXT NOT NULL,
	app_type TEXT NOT NULL,
	device_id TEXT NOT NULL DEFAULT '',
	display_name TEXT NOT NULL DEFAULT '',
	password_hash TEXT NOT NULL,
	email_verified INTEGER NOT NULL DEFAULT 0,
	created_at DATETIME NOT NULL,
	updated_at DATETIME NOT NULL,
	UNIQUE(email, app_type)
);
`
	_, err := s.db.Exec(schema)
	return err
}

// CreateBackup creates a consistent hot SQLite backup using VACUUM INTO.
func (s *Store) CreateBackup() (*BackupInfo, error) {
	ts := time.Now().UTC().Format("20060102-150405")
	filename := fmt.Sprintf("aegis-backup-%s.db", ts)
	dest := filepath.Join(s.dataDir, "backups", filename)
	if _, err := s.db.Exec(fmt.Sprintf("VACUUM INTO '%s'", strings.ReplaceAll(dest, "'", "''"))); err != nil {
		return nil, err
	}
	fi, err := os.Stat(dest)
	if err != nil {
		return nil, err
	}
	return &BackupInfo{
		Filename:  filename,
		SizeBytes: fi.Size(),
		CreatedAt: fi.ModTime().UTC(),
	}, nil
}

func (s *Store) ListBackups() ([]BackupInfo, error) {
	dir := filepath.Join(s.dataDir, "backups")
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil, err
	}
	var out []BackupInfo
	for _, e := range entries {
		if e.IsDir() || !strings.HasSuffix(e.Name(), ".db") {
			continue
		}
		if fi, err := e.Info(); err == nil {
			out = append(out, BackupInfo{
				Filename:  e.Name(),
				SizeBytes: fi.Size(),
				CreatedAt: fi.ModTime().UTC(),
			})
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].CreatedAt.After(out[j].CreatedAt) })
	return out, nil
}

func (s *Store) BackupPath(filename string) (string, error) {
	clean := filepath.Base(filename)
	if !strings.HasSuffix(clean, ".db") || clean != filename {
		return "", fmt.Errorf("invalid backup filename")
	}
	p := filepath.Join(s.dataDir, "backups", clean)
	if _, err := os.Stat(p); err != nil {
		return "", err
	}
	return p, nil
}

// RestoreBackup validates and copies a backup database into place, then reopens SQLite.
func (s *Store) RestoreBackup(filename string) error {
	src, err := s.BackupPath(filename)
	if err != nil {
		return err
	}
	// Verify backup file is readable SQLite
	testDB, err := sql.Open("sqlite", "file:"+src+"?mode=ro")
	if err != nil {
		return err
	}
	var integrity string
	err = testDB.QueryRow("PRAGMA quick_check").Scan(&integrity)
	_ = testDB.Close()
	if err != nil || integrity != "ok" {
		return fmt.Errorf("backup integrity check failed: %v (%s)", err, integrity)
	}

	s.dbMu.Lock()
	defer s.dbMu.Unlock()
	if err := s.db.Close(); err != nil {
		return err
	}
	_ = os.Remove(s.dbPath + "-wal")
	_ = os.Remove(s.dbPath + "-shm")

	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	out, err := os.OpenFile(s.dbPath, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	if _, err := io.Copy(out, in); err != nil {
		_ = out.Close()
		return err
	}
	if err := out.Close(); err != nil {
		return err
	}

	dsn := fmt.Sprintf("file:%s?_pragma=journal_mode(WAL)&_pragma=foreign_keys(ON)&_pragma=busy_timeout(5000)&_pragma=synchronous(NORMAL)", s.dbPath)
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return err
	}
	db.SetMaxOpenConns(1)
	s.db = db
	return nil
}
