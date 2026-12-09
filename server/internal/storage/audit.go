package storage

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"time"
)

const genesisHash = "0000000000000000000000000000000000000000000000000000000000000000"

func computeAuditHash(prevHash string, ts time.Time, actorID, actorEmail, actorRole, action, targetType, targetID, ip, metaJSON string) string {
	payload := fmt.Sprintf("%s|%s|%s|%s|%s|%s|%s|%s|%s|%s",
		prevHash, ts.UTC().Format(time.RFC3339Nano), actorID, actorEmail, actorRole, action, targetType, targetID, ip, metaJSON,
	)
	sum := sha256.Sum256([]byte(payload))
	return hex.EncodeToString(sum[:])
}

// AppendAudit writes a tamper-evident hash-chained audit record.
func (s *Store) AppendAudit(actorID, actorEmail, actorRole, action, targetType, targetID, ip string, metadata any) error {
	s.auditMu.Lock()
	defer s.auditMu.Unlock()

	metaBytes, err := json.Marshal(metadata)
	if err != nil || string(metaBytes) == "null" {
		metaBytes = []byte("{}")
	}
	prevHash := genesisHash
	_ = s.db.QueryRow("SELECT entry_hash FROM audit_logs ORDER BY id DESC LIMIT 1").Scan(&prevHash)

	now := time.Now().UTC()
	entryHash := computeAuditHash(prevHash, now, actorID, actorEmail, actorRole, action, targetType, targetID, ip, string(metaBytes))

	_, err = s.db.Exec(
		`INSERT INTO audit_logs (prev_hash, entry_hash, actor_id, actor_email, actor_role, action, target_type, target_id, ip, metadata_json, created_at)
		 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		prevHash, entryHash, actorID, actorEmail, actorRole, action, targetType, targetID, ip, string(metaBytes), now.Format(time.RFC3339Nano),
	)
	return err
}

func (s *Store) ListAuditLogs(limit int) ([]AuditLog, error) {
	if limit <= 0 || limit > 500 {
		limit = 100
	}
	rows, err := s.db.Query(
		`SELECT id, prev_hash, entry_hash, actor_id, actor_email, actor_role, action, target_type, target_id, ip, metadata_json, created_at
		 FROM audit_logs ORDER BY id DESC LIMIT ?`, limit,
	)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]AuditLog, 0)
	for rows.Next() {
		var a AuditLog
		var tsStr string
		if err := rows.Scan(&a.ID, &a.PrevHash, &a.EntryHash, &a.ActorID, &a.ActorEmail, &a.ActorRole, &a.Action, &a.TargetType, &a.TargetID, &a.IP, &a.MetadataJSON, &tsStr); err != nil {
			return nil, err
		}
		a.CreatedAt, _ = time.Parse(time.RFC3339Nano, tsStr)
		out = append(out, a)
	}
	return out, nil
}

// VerifyAuditChain checks the entire hash chain from genesis to latest entry.
func (s *Store) VerifyAuditChain() (valid bool, count int, brokenID int64, err error) {
	rows, err := s.db.Query(
		`SELECT id, prev_hash, entry_hash, actor_id, actor_email, actor_role, action, target_type, target_id, ip, metadata_json, created_at
		 FROM audit_logs ORDER BY id ASC`,
	)
	if err != nil {
		return false, 0, 0, err
	}
	defer rows.Close()

	expectedPrev := genesisHash
	for rows.Next() {
		var a AuditLog
		var tsStr string
		if err := rows.Scan(&a.ID, &a.PrevHash, &a.EntryHash, &a.ActorID, &a.ActorEmail, &a.ActorRole, &a.Action, &a.TargetType, &a.TargetID, &a.IP, &a.MetadataJSON, &tsStr); err != nil {
			return false, count, 0, err
		}
		ts, _ := time.Parse(time.RFC3339Nano, tsStr)
		recomputed := computeAuditHash(a.PrevHash, ts, a.ActorID, a.ActorEmail, a.ActorRole, a.Action, a.TargetType, a.TargetID, a.IP, a.MetadataJSON)
		if a.PrevHash != expectedPrev || a.EntryHash != recomputed {
			return false, count, a.ID, nil
		}
		expectedPrev = a.EntryHash
		count++
	}
	return true, count, 0, nil
}
