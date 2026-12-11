package main

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/gorilla/websocket"
)

const AppVersion = "1.2.0"

type AgentConfig struct {
	ServerURL    string `json:"server_url"`
	DeviceID     string `json:"device_id"`
	DeviceSecret string `json:"device_secret"`
	DeviceName   string `json:"device_name"`
}

func configPath() string {
	dir, err := os.UserConfigDir()
	if err != nil {
		dir = "."
	}
	return filepath.Join(dir, "tsl-aegis", "agent.json")
}

func randomNonce() string {
	b := make([]byte, 12)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func ComputeSignature(secret, method, path, ts, nonce string, body []byte) string {
	sum := sha256.Sum256(body)
	payload := strings.Join([]string{strings.ToUpper(method), path, ts, nonce, hex.EncodeToString(sum[:])}, "\n")
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(payload))
	return hex.EncodeToString(mac.Sum(nil))
}

func signedPost(cfg *AgentConfig, path string, body any) error {
	raw, _ := json.Marshal(body)
	ts := strconv.FormatInt(time.Now().Unix(), 10)
	nonce := randomNonce()
	sig := ComputeSignature(cfg.DeviceSecret, "POST", path, ts, nonce, raw)

	req, err := http.NewRequest("POST", strings.TrimRight(cfg.ServerURL, "/")+path, bytes.NewReader(raw))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("X-Device-ID", cfg.DeviceID)
	req.Header.Set("X-Device-Timestamp", ts)
	req.Header.Set("X-Device-Nonce", nonce)
	req.Header.Set("X-Device-Signature", sig)

	client := &http.Client{Timeout: 15 * time.Second}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 300 {
		errBody, _ := io.ReadAll(io.LimitReader(resp.Body, 512))
		return fmt.Errorf("server %d: %s", resp.StatusCode, strings.TrimSpace(string(errBody)))
	}
	return nil
}

func collectTelemetry() map[string]any {
	var memTotalMB, memUsedMB int64
	if runtime.GOOS == "linux" {
		if raw, err := os.ReadFile("/proc/meminfo"); err == nil {
			var totalKB, availKB int64
			for _, line := range strings.Split(string(raw), "\n") {
				if strings.HasPrefix(line, "MemTotal:") {
					fields := strings.Fields(line)
					if len(fields) >= 2 {
						totalKB, _ = strconv.ParseInt(fields[1], 10, 64)
					}
				} else if strings.HasPrefix(line, "MemAvailable:") {
					fields := strings.Fields(line)
					if len(fields) >= 2 {
						availKB, _ = strconv.ParseInt(fields[1], 10, 64)
					}
				}
			}
			memTotalMB = totalKB / 1024
			memUsedMB = (totalKB - availKB) / 1024
		}
	}

	batteryPct := -1
	charging := false
	if runtime.GOOS == "linux" {
		if b, err := os.ReadFile("/sys/class/power_supply/BAT0/capacity"); err == nil {
			batteryPct, _ = strconv.Atoi(strings.TrimSpace(string(b)))
		}
		if st, err := os.ReadFile("/sys/class/power_supply/BAT0/status"); err == nil {
			charging = strings.Contains(strings.ToLower(string(st)), "charg")
		}
	}

	return map[string]any{
		"battery_pct":   batteryPct,
		"charging":      charging,
		"battery_health": "good",
		"ram_used_mb":   memUsedMB,
		"ram_total_mb":  memTotalMB,
		"network_type":  "ETHERNET/WIFI",
		"os_version":    runtime.GOOS + " " + runtime.GOARCH,
		"root_status":   detectPrivilege(),
		"app_version":   AppVersion,
	}
}

func detectPrivilege() string {
	if runtime.GOOS != "windows" && os.Geteuid() == 0 {
		return "rooted"
	}
	return "unrooted"
}

func runShellCommand(cmdStr string) (stdout, stderr string, exitCode int) {
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	var cmd *exec.Cmd
	if runtime.GOOS == "windows" {
		cmd = exec.CommandContext(ctx, "cmd", "/C", cmdStr)
	} else {
		cmd = exec.CommandContext(ctx, "/bin/sh", "-c", cmdStr)
	}
	var outBuf, errBuf bytes.Buffer
	cmd.Stdout = &outBuf
	cmd.Stderr = &errBuf
	err := cmd.Run()
	if err != nil {
		if exitErr, ok := err.(*exec.ExitError); ok {
			exitCode = exitErr.ExitCode()
		} else {
			exitCode = 1
			errBuf.WriteString(err.Error())
		}
	}
	return outBuf.String(), errBuf.String(), exitCode
}

func cmdEnroll(args []string) {
	fs := flag.NewFlagSet("enroll", flag.ExitOnError)
	serverURL := fs.String("server", "", "TSL Aegis server URL (e.g. https://aegis.yourdomain.com)")
	token := fs.String("token", "", "Enrollment token (AEGIS-XXXX-XXXX-XXXX)")
	name := fs.String("name", "", "Custom display name (defaults to hostname)")
	_ = fs.Parse(args)

	if *serverURL == "" || *token == "" {
		log.Fatalf("Usage: tsl-aegis-pc-agent enroll --server <url> --token <token> [--name <name>]")
	}
	hostName, _ := os.Hostname()
	if *name == "" {
		*name = hostName
	}

	payload := map[string]any{
		"enrollment_token": *token,
		"name":             *name,
		"platform":         runtime.GOOS,
		"manufacturer":     runtime.GOOS,
		"model":            hostName,
		"os_version":       runtime.GOOS + "/" + runtime.GOARCH,
		"arch":             runtime.GOARCH,
		"root_status":      detectPrivilege(),
		"app_version":      AppVersion,
	}
	raw, _ := json.Marshal(payload)
	resp, err := http.Post(strings.TrimRight(*serverURL, "/")+"/api/v1/device/enroll", "application/json", bytes.NewReader(raw))
	if err != nil {
		log.Fatalf("enrollment request failed: %v", err)
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	if resp.StatusCode != 201 {
		log.Fatalf("enrollment rejected (%d): %s", resp.StatusCode, string(body))
	}
	var res struct {
		DeviceID     string `json:"device_id"`
		DeviceSecret string `json:"device_secret"`
	}
	if err := json.Unmarshal(body, &res); err != nil {
		log.Fatalf("invalid server response: %v", err)
	}

	cfg := AgentConfig{
		ServerURL:    strings.TrimRight(*serverURL, "/"),
		DeviceID:     res.DeviceID,
		DeviceSecret: res.DeviceSecret,
		DeviceName:   *name,
	}
	cp := configPath()
	_ = os.MkdirAll(filepath.Dir(cp), 0o700)
	out, _ := json.MarshalIndent(cfg, "", "  ")
	if err := os.WriteFile(cp, out, 0o600); err != nil {
		log.Fatalf("failed to write config: %v", err)
	}
	fmt.Printf("Enrolled successfully! Device ID: %s\nConfig saved to: %s\nStart the agent with: tsl-aegis-pc-agent run\n", cfg.DeviceID, cp)
}

func cmdRun() {
	raw, err := os.ReadFile(configPath())
	if err != nil {
		log.Fatalf("not enrolled yet (%v). Run: tsl-aegis-pc-agent enroll --server <url> --token <token>", err)
	}
	var cfg AgentConfig
	if err := json.Unmarshal(raw, &cfg); err != nil {
		log.Fatalf("invalid config: %v", err)
	}

	stop := make(chan os.Signal, 1)
	signal.Notify(stop, syscall.SIGINT, syscall.SIGTERM)

	log.Printf("TSL Aegis PC Agent v%s starting for %s (%s)", AppVersion, cfg.DeviceName, cfg.DeviceID)
	_ = signedPost(&cfg, "/api/v1/device/telemetry", collectTelemetry())

	go func() {
		ticker := time.NewTicker(30 * time.Second)
		defer ticker.Stop()
		for range ticker.C {
			if err := signedPost(&cfg, "/api/v1/device/telemetry", collectTelemetry()); err != nil {
				log.Printf("telemetry error: %v", err)
			}
		}
	}()

	go func() {
		for {
			runWSLoop(&cfg)
			time.Sleep(5 * time.Second)
		}
	}()

	<-stop
	log.Println("TSL Aegis PC Agent stopped.")
}

func runWSLoop(cfg *AgentConfig) {
	ts := strconv.FormatInt(time.Now().Unix(), 10)
	nonce := randomNonce()
	sig := ComputeSignature(cfg.DeviceSecret, "GET", "/ws/device", ts, nonce, nil)
	wsBase := strings.Replace(cfg.ServerURL, "http://", "ws://", 1)
	wsBase = strings.Replace(wsBase, "https://", "wss://", 1)
	wsURL := fmt.Sprintf("%s/ws/device?device_id=%s&ts=%s&nonce=%s&sig=%s", wsBase, cfg.DeviceID, ts, nonce, sig)

	conn, _, err := websocket.DefaultDialer.Dial(wsURL, nil)
	if err != nil {
		log.Printf("ws connect retry: %v", err)
		return
	}
	defer conn.Close()
	log.Printf("Connected to TSL Aegis Hub (%s)", cfg.ServerURL)

	var wsMu sync.Mutex
	sendJSON := func(v any) error {
		wsMu.Lock()
		defer wsMu.Unlock()
		_ = conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
		return conn.WriteJSON(v)
	}

	stopHB := make(chan struct{})
	defer close(stopHB)
	go func() {
		t := time.NewTicker(20 * time.Second)
		defer t.Stop()
		for {
			select {
			case <-stopHB:
				return
			case <-t.C:
				_ = sendJSON(map[string]any{
					"type":      "heartbeat",
					"device_id": cfg.DeviceID,
					"timestamp": time.Now().UnixMilli(),
				})
			}
		}
	}()

	var streamMu sync.Mutex
	var streamStop chan struct{}
	stopStream := func() {
		streamMu.Lock()
		if streamStop != nil {
			close(streamStop)
			streamStop = nil
		}
		streamMu.Unlock()
	}
	defer stopStream()

	for {
		_, data, err := conn.ReadMessage()
		if err != nil {
			return
		}
		var env struct {
			Type      string          `json:"type"`
			SessionID string          `json:"session_id"`
			Payload   json.RawMessage `json:"payload"`
		}
		if err := json.Unmarshal(data, &env); err != nil {
			continue
		}
		switch env.Type {
		case "command.dispatch":
			var cmd struct {
				ID          string `json:"id"`
				Type        string `json:"type"`
				PayloadJSON string `json:"payload_json"`
			}
			if err := json.Unmarshal(env.Payload, &cmd); err == nil {
				go handleCommand(cfg, cmd.ID, cmd.Type, cmd.PayloadJSON)
			}
		case "session.request":
			var rs struct {
				ID          string `json:"id"`
				SessionType string `json:"session_type"`
				ConfigJSON  string `json:"config_json"`
			}
			if err := json.Unmarshal(env.Payload, &rs); err == nil && (rs.SessionType == "pc" || rs.SessionType == "screen") {
				stopStream()
				var sCfg struct {
					FPS int `json:"fps"`
				}
				_ = json.Unmarshal([]byte(rs.ConfigJSON), &sCfg)
				fps := sCfg.FPS
				if fps <= 0 || fps > 10 {
					fps = 3
				}
				_ = sendJSON(map[string]any{
					"type":       "session.accepted",
					"device_id":  cfg.DeviceID,
					"session_id": rs.ID,
					"timestamp":  time.Now().UnixMilli(),
				})
				ch := make(chan struct{})
				streamMu.Lock()
				streamStop = ch
				streamMu.Unlock()
				go func(sid string, stopCh chan struct{}, targetFPS int) {
					ticker := time.NewTicker(time.Second / time.Duration(targetFPS))
					defer ticker.Stop()
					for {
						select {
						case <-stopCh:
							return
						case <-ticker.C:
							if b64, ok := captureDesktopJPEG(); ok {
								_ = sendJSON(map[string]any{
									"type":       "media.frame",
									"device_id":  cfg.DeviceID,
									"session_id": sid,
									"timestamp":  time.Now().UnixMilli(),
									"payload":    map[string]any{"image_base64": b64},
								})
							}
						}
					}
				}(rs.ID, ch, fps)
			}
		case "session.end":
			stopStream()
		}
	}
}

func captureDesktopJPEG() (string, bool) {
	tmpFile := filepath.Join(os.TempDir(), fmt.Sprintf("aegis-pc-frame-%d.jpg", time.Now().UnixNano()))
	defer os.Remove(tmpFile)
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()

	var attempts []*exec.Cmd
	switch runtime.GOOS {
	case "darwin":
		attempts = []*exec.Cmd{exec.CommandContext(ctx, "screencapture", "-x", "-t", "jpg", tmpFile)}
	case "windows":
		ps := fmt.Sprintf(`Add-Type -AssemblyName System.Windows.Forms,System.Drawing; $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds; $bmp=New-Object System.Drawing.Bitmap $b.Width,$b.Height; $g=[System.Drawing.Graphics]::FromImage($bmp); $g.CopyFromScreen($b.Location,[System.Drawing.Point]::Empty,$b.Size); $bmp.Save('%s',[System.Drawing.Imaging.ImageFormat]::Jpeg); $g.Dispose(); $bmp.Dispose()`, tmpFile)
		attempts = []*exec.Cmd{exec.CommandContext(ctx, "powershell", "-NoProfile", "-Command", ps)}
	default:
		attempts = []*exec.Cmd{
			exec.CommandContext(ctx, "scrot", "-q", "55", "-o", tmpFile),
			exec.CommandContext(ctx, "import", "-window", "root", "-quality", "55", tmpFile),
			exec.CommandContext(ctx, "grim", "-t", "jpeg", "-q", "55", tmpFile),
		}
	}

	for _, cmd := range attempts {
		if err := cmd.Run(); err == nil {
			if raw, err := os.ReadFile(tmpFile); err == nil && len(raw) > 200 {
				return base64.StdEncoding.EncodeToString(raw), true
			}
		}
	}
	return "", false
}

func handleCommand(cfg *AgentConfig, cmdID, cmdType, payloadJSON string) {
	switch cmdType {
	case "ping":
		_ = signedPost(cfg, "/api/v1/device/commands/"+cmdID+"/result", map[string]any{
			"status": "completed", "stdout": "pong (" + cfg.DeviceName + ")", "exit_code": 0,
		})
	case "sync_telemetry":
		_ = signedPost(cfg, "/api/v1/device/telemetry", collectTelemetry())
		_ = signedPost(cfg, "/api/v1/device/commands/"+cmdID+"/result", map[string]any{
			"status": "completed", "stdout": "telemetry synced", "exit_code": 0,
		})
	case "shell":
		var p struct {
			Command string `json:"command"`
		}
		_ = json.Unmarshal([]byte(payloadJSON), &p)
		log.Printf("[AUDIT] Executing authenticated shell command %s: %s", cmdID, p.Command)
		out, errOut, code := runShellCommand(p.Command)
		_ = signedPost(cfg, "/api/v1/device/commands/"+cmdID+"/result", map[string]any{
			"status": "completed", "stdout": out, "stderr": errOut, "exit_code": code,
		})
	}
}

func printGuide() {
	fmt.Printf(`TSL Aegis Cross-Platform PC Companion Agent v%s
Thehackitect Solutions Limited — https://tslweb.site

Quick Start:
  1. Generate an enrollment token in the TSL Aegis Web Portal or Desktop Controller.
  2. Enroll this computer:
       tsl-aegis-pc-agent enroll --server https://your-server --token AEGIS-XXXX-XXXX-XXXX
  3. Run the agent:
       tsl-aegis-pc-agent run

Security & Transparency:
  - Credentials are stored with 0600 permissions at %s
  - Every request is authenticated with HMAC-SHA256 + timestamp + single-use nonce.
  - Every remote shell command is logged locally and in the server's hash-chained audit log.
`, AppVersion, configPath())
}

func main() {
	if len(os.Args) < 2 {
		printGuide()
		return
	}
	switch os.Args[1] {
	case "enroll":
		cmdEnroll(os.Args[2:])
	case "run":
		cmdRun()
	case "guide", "help", "-h", "--help":
		printGuide()
	case "version", "--version":
		fmt.Printf("TSL Aegis PC Agent v%s (Thehackitect Solutions Limited — https://tslweb.site)\n", AppVersion)
	default:
		printGuide()
		os.Exit(1)
	}
}
