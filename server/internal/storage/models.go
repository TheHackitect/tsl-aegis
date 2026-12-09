package storage

import "time"

type User struct {
	ID           string     `json:"id"`
	Email        string     `json:"email"`
	Name         string     `json:"name"`
	PasswordHash string     `json:"-"`
	Role         string     `json:"role"`
	MFAEnabled   bool       `json:"mfa_enabled"`
	Active       bool       `json:"active"`
	CreatedAt    time.Time  `json:"created_at"`
	LastLoginAt  *time.Time `json:"last_login_at,omitempty"`
}

type DeviceGroup struct {
	ID          string    `json:"id"`
	Name        string    `json:"name"`
	Description string    `json:"description"`
	Color       string    `json:"color"`
	PolicyJSON  string    `json:"policy_json"`
	DeviceCount int       `json:"device_count"`
	CreatedAt   time.Time `json:"created_at"`
}

type EnrollmentToken struct {
	Token     string    `json:"token"`
	Label     string    `json:"label"`
	GroupID   string    `json:"group_id"`
	MaxUses   int       `json:"max_uses"`
	Uses      int       `json:"uses"`
	CreatedBy string    `json:"created_by"`
	ExpiresAt time.Time `json:"expires_at"`
	Revoked   bool      `json:"revoked"`
	CreatedAt time.Time `json:"created_at"`
}

type Device struct {
	ID              string            `json:"id"`
	Name            string            `json:"name"`
	Platform        string            `json:"platform"`
	GroupID         string            `json:"group_id"`
	Labels          []string          `json:"labels"`
	Manufacturer    string            `json:"manufacturer"`
	Model           string            `json:"model"`
	OSVersion       string            `json:"os_version"`
	SecurityPatch   string            `json:"security_patch"`
	Arch            string            `json:"arch"`
	RootStatus      string            `json:"root_status"`
	DeviceOwner     bool              `json:"device_owner"`
	AppVersion      string            `json:"app_version"`
	SecretEnc       string            `json:"-"`
	IdentityHash    string            `json:"identity_hash"`
	Status          string            `json:"status"`
	Online          bool              `json:"online"`
	LostMode        bool              `json:"lost_mode"`
	LostMessage     string            `json:"lost_message"`
	PolicyJSON      string            `json:"policy_json"`
	LastIP          string            `json:"last_ip"`
	LastSeenAt      *time.Time        `json:"last_seen_at,omitempty"`
	EnrolledAt      time.Time         `json:"enrolled_at"`
	Revoked         bool              `json:"revoked"`
	LatestTelemetry *TelemetrySample  `json:"latest_telemetry,omitempty"`
	LatestLocation  *LocationPoint    `json:"latest_location,omitempty"`
}

type TelemetrySample struct {
	ID             int64     `json:"id"`
	DeviceID       string    `json:"device_id"`
	BatteryPct     int       `json:"battery_pct"`
	Charging       bool      `json:"charging"`
	BatteryTemp    float64   `json:"battery_temp"`
	BatteryHealth  string    `json:"battery_health"`
	RAMUsedMB      int64     `json:"ram_used_mb"`
	RAMTotalMB     int64     `json:"ram_total_mb"`
	StorageUsedMB  int64     `json:"storage_used_mb"`
	StorageTotalMB int64     `json:"storage_total_mb"`
	CPUPct         float64   `json:"cpu_pct"`
	WifiSSID       string    `json:"wifi_ssid"`
	NetworkType    string    `json:"network_type"`
	SignalDBM      int       `json:"signal_dbm"`
	RunningApps    []string  `json:"running_apps"`
	ExtraJSON      string    `json:"extra_json"`
	RecordedAt     time.Time `json:"recorded_at"`
}

type LocationPoint struct {
	ID         int64     `json:"id"`
	DeviceID   string    `json:"device_id"`
	Lat        float64   `json:"lat"`
	Lng        float64   `json:"lng"`
	AccuracyM  float64   `json:"accuracy_m"`
	SpeedMPS   float64   `json:"speed_mps"`
	Bearing    float64   `json:"bearing"`
	Provider   string    `json:"provider"`
	RecordedAt time.Time `json:"recorded_at"`
}

type Geofence struct {
	ID          string    `json:"id"`
	Name        string    `json:"name"`
	DeviceID    string    `json:"device_id"`
	GroupID     string    `json:"group_id"`
	Lat         float64   `json:"lat"`
	Lng         float64   `json:"lng"`
	RadiusM     float64   `json:"radius_m"`
	NotifyEnter bool      `json:"notify_enter"`
	NotifyExit  bool      `json:"notify_exit"`
	Active      bool      `json:"active"`
	CreatedAt   time.Time `json:"created_at"`
}

type Command struct {
	ID           string    `json:"id"`
	DeviceID     string    `json:"device_id"`
	IssuedBy     string    `json:"issued_by"`
	ActorEmail   string    `json:"actor_email"`
	Type         string    `json:"type"`
	PayloadJSON  string    `json:"payload_json"`
	RequiresRoot bool      `json:"requires_root"`
	Status       string    `json:"status"`
	Stdout       string    `json:"stdout"`
	Stderr       string    `json:"stderr"`
	ExitCode     int       `json:"exit_code"`
	CreatedAt    time.Time `json:"created_at"`
	UpdatedAt    time.Time `json:"updated_at"`
}

type SecurityEvent struct {
	ID           int64     `json:"id"`
	DeviceID     string    `json:"device_id"`
	DeviceName   string    `json:"device_name,omitempty"`
	Severity     string    `json:"severity"`
	EventType    string    `json:"event_type"`
	Title        string    `json:"title"`
	DetailsJSON  string    `json:"details_json"`
	Acknowledged bool      `json:"acknowledged"`
	CreatedAt    time.Time `json:"created_at"`
}

type RemoteSession struct {
	ID              string     `json:"id"`
	DeviceID        string     `json:"device_id"`
	SessionType     string     `json:"session_type"`
	InitiatedBy     string     `json:"initiated_by"`
	Status          string     `json:"status"`
	ConsentRequired bool       `json:"consent_required"`
	ConfigJSON      string     `json:"config_json"`
	CreatedAt       time.Time  `json:"created_at"`
	EndedAt         *time.Time `json:"ended_at,omitempty"`
}

type AuditLog struct {
	ID           int64     `json:"id"`
	PrevHash     string    `json:"prev_hash"`
	EntryHash    string    `json:"entry_hash"`
	ActorID      string    `json:"actor_id"`
	ActorEmail   string    `json:"actor_email"`
	ActorRole    string    `json:"actor_role"`
	Action       string    `json:"action"`
	TargetType   string    `json:"target_type"`
	TargetID     string    `json:"target_id"`
	IP           string    `json:"ip"`
	MetadataJSON string    `json:"metadata_json"`
	CreatedAt    time.Time `json:"created_at"`
}

type BackupInfo struct {
	Filename  string    `json:"filename"`
	SizeBytes int64     `json:"size_bytes"`
	CreatedAt time.Time `json:"created_at"`
}
