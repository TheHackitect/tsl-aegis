package security

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"math/big"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/argon2"
)

const (
	argonTime    = 2
	argonMemory  = 64 * 1024
	argonThreads = 4
	argonKeyLen  = 32
)

// HashPassword hashes a plaintext password with Argon2id and a 16-byte CSPRNG salt.
func HashPassword(password string) (string, error) {
	if len(password) < 8 {
		return "", errors.New("password must be at least 8 characters")
	}
	salt := make([]byte, 16)
	if _, err := rand.Read(salt); err != nil {
		return "", err
	}
	hash := argon2.IDKey([]byte(password), salt, argonTime, argonMemory, argonThreads, argonKeyLen)
	return fmt.Sprintf("argon2id$v19$m=%d,t=%d,p=%d$%s$%s",
		argonMemory, argonTime, argonThreads,
		base64.RawStdEncoding.EncodeToString(salt),
		base64.RawStdEncoding.EncodeToString(hash),
	), nil
}

// VerifyPassword verifies a plaintext password against an Argon2id hash string.
func VerifyPassword(password, encoded string) bool {
	parts := strings.Split(encoded, "$")
	if len(parts) != 5 || parts[0] != "argon2id" {
		return false
	}
	salt, err := base64.RawStdEncoding.DecodeString(parts[3])
	if err != nil {
		return false
	}
	expected, err := base64.RawStdEncoding.DecodeString(parts[4])
	if err != nil {
		return false
	}
	actual := argon2.IDKey([]byte(password), salt, argonTime, argonMemory, argonThreads, uint32(len(expected)))
	return subtle.ConstantTimeCompare(actual, expected) == 1
}

// RandomHex generates n random bytes encoded as lowercase hex.
func RandomHex(n int) string {
	b := make([]byte, n)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// GenerateOTP generates a cryptographically secure 6-digit numeric OTP.
func GenerateOTP() (string, error) {
	max := big.NewInt(1000000)
	n, err := rand.Int(rand.Reader, max)
	if err != nil {
		return "", err
	}
	return fmt.Sprintf("%06d", n.Int64()), nil
}

// GenerateEnrollmentCode creates a human-friendly enrollment token: AEGIS-XXXX-XXXX-XXXX.
func GenerateEnrollmentCode() string {
	const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
	part := func() string {
		b := make([]byte, 4)
		for i := range b {
			n, _ := rand.Int(rand.Reader, big.NewInt(int64(len(alphabet))))
			b[i] = alphabet[n.Int64()]
		}
		return string(b)
	}
	return fmt.Sprintf("AEGIS-%s-%s-%s", part(), part(), part())
}

// SHA256Hex computes hex-encoded SHA-256 of raw bytes.
func SHA256Hex(data []byte) string {
	sum := sha256.Sum256(data)
	return hex.EncodeToString(sum[:])
}

// SecretBox provides AES-256-GCM authenticated encryption for secrets at rest.
type SecretBox struct {
	key []byte
}

func NewSecretBox(hexKey string) (*SecretBox, error) {
	k, err := hex.DecodeString(hexKey)
	if err != nil || len(k) != 32 {
		return nil, errors.New("encryption key must be 32 bytes (64 hex chars)")
	}
	return &SecretBox{key: k}, nil
}

func (s *SecretBox) Encrypt(plaintext string) (string, error) {
	if plaintext == "" {
		return "", nil
	}
	block, err := aes.NewCipher(s.key)
	if err != nil {
		return "", err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return "", err
	}
	nonce := make([]byte, gcm.NonceSize())
	if _, err := rand.Read(nonce); err != nil {
		return "", err
	}
	ct := gcm.Seal(nonce, nonce, []byte(plaintext), nil)
	return "enc:" + base64.StdEncoding.EncodeToString(ct), nil
}

func (s *SecretBox) Decrypt(ciphertext string) (string, error) {
	if ciphertext == "" {
		return "", nil
	}
	if !strings.HasPrefix(ciphertext, "enc:") {
		return ciphertext, nil
	}
	raw, err := base64.StdEncoding.DecodeString(strings.TrimPrefix(ciphertext, "enc:"))
	if err != nil {
		return "", err
	}
	block, err := aes.NewCipher(s.key)
	if err != nil {
		return "", err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return "", err
	}
	if len(raw) < gcm.NonceSize() {
		return "", errors.New("ciphertext too short")
	}
	nonce, ct := raw[:gcm.NonceSize()], raw[gcm.NonceSize():]
	pt, err := gcm.Open(nil, nonce, ct, nil)
	if err != nil {
		return "", err
	}
	return string(pt), nil
}

// ComputeDeviceSignature computes the canonical HMAC-SHA256 signature for device requests.
func ComputeDeviceSignature(secret, method, path, timestamp, nonce string, body []byte) string {
	bodyHash := SHA256Hex(body)
	payload := strings.Join([]string{strings.ToUpper(method), path, timestamp, nonce, bodyHash}, "\n")
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(payload))
	return hex.EncodeToString(mac.Sum(nil))
}

// NonceCache prevents replay attacks within a configurable time window.
type NonceCache struct {
	mu      sync.Mutex
	seen    map[string]time.Time
	window  time.Duration
	lastGC  time.Time
}

func NewNonceCache(window time.Duration) *NonceCache {
	return &NonceCache{
		seen:   make(map[string]time.Time),
		window: window,
		lastGC: time.Now(),
	}
}

// VerifyDeviceRequest validates timestamp freshness, nonce uniqueness, and HMAC signature.
func (nc *NonceCache) VerifyDeviceRequest(secret, deviceID, method, path, timestampStr, nonce, signature string, body []byte) error {
	if secret == "" || deviceID == "" || timestampStr == "" || nonce == "" || signature == "" {
		return errors.New("missing device authentication headers")
	}
	ts, err := strconv.ParseInt(timestampStr, 10, 64)
	if err != nil {
		return errors.New("invalid timestamp header")
	}
	now := time.Now()
	diff := now.Sub(time.Unix(ts, 0))
	if diff < 0 {
		diff = -diff
	}
	if diff > nc.window {
		return errors.New("request timestamp outside allowed window")
	}

	expected := ComputeDeviceSignature(secret, method, path, timestampStr, nonce, body)
	if subtle.ConstantTimeCompare([]byte(strings.ToLower(signature)), []byte(expected)) != 1 {
		return errors.New("invalid device signature")
	}

	key := deviceID + ":" + nonce
	nc.mu.Lock()
	defer nc.mu.Unlock()
	if now.Sub(nc.lastGC) > time.Minute {
		cutoff := now.Add(-nc.window)
		for k, t := range nc.seen {
			if t.Before(cutoff) {
				delete(nc.seen, k)
			}
		}
		nc.lastGC = now
	}
	if _, exists := nc.seen[key]; exists {
		return errors.New("replay detected: nonce already used")
	}
	nc.seen[key] = now
	return nil
}

// RandomUint64 returns a cryptographically random uint64.
func RandomUint64() uint64 {
	var b [8]byte
	_, _ = rand.Read(b[:])
	return binary.LittleEndian.Uint64(b[:])
}
