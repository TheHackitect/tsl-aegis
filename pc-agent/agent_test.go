package main

import "testing"

func TestSignatureDeterminism(t *testing.T) {
	s1 := ComputeSignature("secret123", "POST", "/api/v1/device/telemetry", "1700000000", "abc", []byte(`{"ok":true}`))
	s2 := ComputeSignature("secret123", "post", "/api/v1/device/telemetry", "1700000000", "abc", []byte(`{"ok":true}`))
	if s1 != s2 || len(s1) != 64 {
		t.Fatalf("expected deterministic 64-hex HMAC signature, got %s vs %s", s1, s2)
	}
	s3 := ComputeSignature("wrong", "POST", "/api/v1/device/telemetry", "1700000000", "abc", []byte(`{"ok":true}`))
	if s1 == s3 {
		t.Fatalf("different secrets must produce different signatures")
	}
}

func TestCollectTelemetryAndShell(t *testing.T) {
	tel := collectTelemetry()
	if tel["app_version"] != AppVersion {
		t.Fatalf("unexpected app_version: %v", tel["app_version"])
	}
	out, _, code := runShellCommand("echo aegis-ok")
	if code != 0 || out == "" {
		t.Fatalf("shell command failed: code=%d out=%q", code, out)
	}
}
