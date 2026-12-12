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

const AppVersion = "1.4.0"

var (
	netStatsMu     sync.Mutex
	lastNetRxBytes uint64
	lastNetTxBytes uint64
	lastNetTime    time.Time
)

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

	var rxKbps, txKbps, rxTotalMB, txTotalMB float64
	if runtime.GOOS == "linux" {
		if raw, err := os.ReadFile("/proc/net/dev"); err == nil {
			var rxSum, txSum uint64
			for _, line := range strings.Split(string(raw), "\n") {
				if !strings.Contains(line, ":") {
					continue
				}
				parts := strings.SplitN(line, ":", 2)
				iface := strings.TrimSpace(parts[0])
				if iface == "lo" {
					continue
				}
				fields := strings.Fields(parts[1])
				if len(fields) >= 9 {
					rx, _ := strconv.ParseUint(fields[0], 10, 64)
					tx, _ := strconv.ParseUint(fields[8], 10, 64)
					rxSum += rx
					txSum += tx
				}
			}
			now := time.Now()
			netStatsMu.Lock()
			if !lastNetTime.IsZero() && rxSum >= lastNetRxBytes && txSum >= lastNetTxBytes {
				dt := now.Sub(lastNetTime).Seconds()
				if dt > 0.2 {
					rxKbps = float64(rxSum-lastNetRxBytes) / 1024.0 / dt
					txKbps = float64(txSum-lastNetTxBytes) / 1024.0 / dt
				}
			}
			lastNetRxBytes = rxSum
			lastNetTxBytes = txSum
			lastNetTime = now
			netStatsMu.Unlock()
			rxTotalMB = float64(rxSum) / (1024.0 * 1024.0)
			txTotalMB = float64(txSum) / (1024.0 * 1024.0)
		}
	}

	var cpuPct float64
	if runtime.GOOS == "linux" {
		if raw, err := os.ReadFile("/proc/loadavg"); err == nil {
			fields := strings.Fields(string(raw))
			if len(fields) > 0 {
				if load1, err := strconv.ParseFloat(fields[0], 64); err == nil {
					cpuPct = (load1 / float64(runtime.NumCPU())) * 100.0
					if cpuPct > 100 {
						cpuPct = 100
					}
				}
			}
		}
	}

	extraBytes, _ := json.Marshal(map[string]any{
		"net_rx_kbps":             rxKbps,
		"net_tx_kbps":             txKbps,
		"net_rx_total_mb":         rxTotalMB,
		"net_tx_total_mb":         txTotalMB,
		"unattended_owner_access": true,
	})

	return map[string]any{
		"battery_pct":    batteryPct,
		"charging":       charging,
		"battery_health": "good",
		"ram_used_mb":    memUsedMB,
		"ram_total_mb":   memTotalMB,
		"cpu_pct":        cpuPct,
		"network_type":   "ETHERNET/WIFI",
		"extra_json":     string(extraBytes),
		"os_version":     runtime.GOOS + " " + runtime.GOARCH,
		"root_status":    detectPrivilege(),
		"app_version":    AppVersion,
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
				if fps <= 0 || fps > 15 {
					fps = 6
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
		case "remote.input":
			go handleDesktopRemoteInput(env.Payload)
		}
	}
}

// RustDesk-style cross-platform mouse, gesture & full keyboard (F1-F12 + combos) injection for PC Remote Desktop sessions.
func handleDesktopRemoteInput(raw json.RawMessage) {
	var p struct {
		Action string  `json:"action"` // move | mousedown | mouseup | click | dblclick | swipe | scroll | key | text
		Button string  `json:"button"` // left | right
		NormX  float64 `json:"norm_x"`
		NormY  float64 `json:"norm_y"`
		X1     float64 `json:"x1"`
		Y1     float64 `json:"y1"`
		X2     float64 `json:"x2"`
		Y2     float64 `json:"y2"`
		DeltaY int     `json:"delta_y"`
		Key    string  `json:"key"`
		Ctrl   bool    `json:"ctrl"`
		Alt    bool    `json:"alt"`
		Shift  bool    `json:"shift"`
		Meta   bool    `json:"meta"`
		Text   string  `json:"text"`
	}
	if err := json.Unmarshal(raw, &p); err != nil {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()

	switch runtime.GOOS {
	case "linux":
		w, h := getLinuxScreenSize(ctx)
		if w <= 0 || h <= 0 {
			w, h = 1920, 1080
		}
		btn := "1"
		if p.Button == "right" {
			btn = "3"
		}
		switch p.Action {
		case "move":
			x, y := int(p.NormX*float64(w)), int(p.NormY*float64(h))
			_ = exec.CommandContext(ctx, "xdotool", "mousemove", strconv.Itoa(x), strconv.Itoa(y)).Run()
		case "mousedown":
			x, y := int(p.NormX*float64(w)), int(p.NormY*float64(h))
			_ = exec.CommandContext(ctx, "xdotool", "mousemove", strconv.Itoa(x), strconv.Itoa(y), "mousedown", btn).Run()
		case "mouseup":
			x, y := int(p.NormX*float64(w)), int(p.NormY*float64(h))
			_ = exec.CommandContext(ctx, "xdotool", "mousemove", strconv.Itoa(x), strconv.Itoa(y), "mouseup", btn).Run()
		case "click", "tap":
			x, y := int(p.NormX*float64(w)), int(p.NormY*float64(h))
			_ = exec.CommandContext(ctx, "xdotool", "mousemove", strconv.Itoa(x), strconv.Itoa(y), "click", btn).Run()
		case "dblclick":
			x, y := int(p.NormX*float64(w)), int(p.NormY*float64(h))
			_ = exec.CommandContext(ctx, "xdotool", "mousemove", strconv.Itoa(x), strconv.Itoa(y), "click", "--repeat", "2", "1").Run()
		case "swipe":
			x1, y1 := int(p.X1*float64(w)), int(p.Y1*float64(h))
			x2, y2 := int(p.X2*float64(w)), int(p.Y2*float64(h))
			_ = exec.CommandContext(ctx, "xdotool", "mousemove", strconv.Itoa(x1), strconv.Itoa(y1), "mousedown", "1", "mousemove", strconv.Itoa(x2), strconv.Itoa(y2), "mouseup", "1").Run()
		case "scroll":
			sbtn := "4"
			if p.DeltaY < 0 {
				sbtn = "5"
			}
			_ = exec.CommandContext(ctx, "xdotool", "click", "--repeat", "3", sbtn).Run()
		case "text":
			if p.Text != "" {
				_ = exec.CommandContext(ctx, "xdotool", "type", "--clearmodifiers", "--delay", "5", p.Text).Run()
			}
		case "key":
			k := mapBrowserKeyToXdo(p.Key)
			if k != "" {
				var parts []string
				if p.Ctrl {
					parts = append(parts, "ctrl")
				}
				if p.Alt {
					parts = append(parts, "alt")
				}
				if p.Shift && len(k) > 1 {
					parts = append(parts, "shift")
				}
				if p.Meta {
					parts = append(parts, "super")
				}
				parts = append(parts, k)
				_ = exec.CommandContext(ctx, "xdotool", "key", "--clearmodifiers", strings.Join(parts, "+")).Run()
			}
		}
	case "windows":
		switch p.Action {
		case "move":
			ps := fmt.Sprintf(`Add-Type -AssemblyName System.Windows.Forms; $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds; [System.Windows.Forms.Cursor]::Position=New-Object System.Drawing.Point([int](%.4f*$b.Width),[int](%.4f*$b.Height))`, p.NormX, p.NormY)
			_ = exec.CommandContext(ctx, "powershell", "-NoProfile", "-Command", ps).Run()
		case "mousedown":
			flag := "0x0002"
			if p.Button == "right" {
				flag = "0x0008"
			}
			ps := fmt.Sprintf(`Add-Type -AssemblyName System.Windows.Forms; $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds; [System.Windows.Forms.Cursor]::Position=New-Object System.Drawing.Point([int](%.4f*$b.Width),[int](%.4f*$b.Height)); Add-Type -MemberDefinition '[DllImport("user32.dll")] public static extern void mouse_event(int f,int dx,int dy,int c,int i);' -Name U -Namespace W; [W.U]::mouse_event(%s,0,0,0,0)`, p.NormX, p.NormY, flag)
			_ = exec.CommandContext(ctx, "powershell", "-NoProfile", "-Command", ps).Run()
		case "mouseup":
			flag := "0x0004"
			if p.Button == "right" {
				flag = "0x0010"
			}
			ps := fmt.Sprintf(`Add-Type -AssemblyName System.Windows.Forms; $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds; [System.Windows.Forms.Cursor]::Position=New-Object System.Drawing.Point([int](%.4f*$b.Width),[int](%.4f*$b.Height)); Add-Type -MemberDefinition '[DllImport("user32.dll")] public static extern void mouse_event(int f,int dx,int dy,int c,int i);' -Name U -Namespace W; [W.U]::mouse_event(%s,0,0,0,0)`, p.NormX, p.NormY, flag)
			_ = exec.CommandContext(ctx, "powershell", "-NoProfile", "-Command", ps).Run()
		case "click", "tap", "dblclick":
			downFlag, upFlag := "0x0002", "0x0004"
			if p.Button == "right" {
				downFlag, upFlag = "0x0008", "0x0010"
			}
			clicks := 1
			if p.Action == "dblclick" {
				clicks = 2
			}
			ps := fmt.Sprintf(`Add-Type -AssemblyName System.Windows.Forms; $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds; $x=[int](%.4f*$b.Width); $y=[int](%.4f*$b.Height); [System.Windows.Forms.Cursor]::Position=New-Object System.Drawing.Point($x,$y); Add-Type -MemberDefinition '[DllImport("user32.dll")] public static extern void mouse_event(int f,int dx,int dy,int c,int i);' -Name U -Namespace W; for($i=0;$i -lt %d;$i++){[W.U]::mouse_event(%s,0,0,0,0);[W.U]::mouse_event(%s,0,0,0,0)}`, p.NormX, p.NormY, clicks, downFlag, upFlag)
			_ = exec.CommandContext(ctx, "powershell", "-NoProfile", "-Command", ps).Run()
		case "scroll":
			delta := p.DeltaY * 120
			ps := fmt.Sprintf(`Add-Type -MemberDefinition '[DllImport("user32.dll")] public static extern void mouse_event(int f,int dx,int dy,int c,int i);' -Name U -Namespace W; [W.U]::mouse_event(0x0800,0,0,%d,0)`, delta)
			_ = exec.CommandContext(ctx, "powershell", "-NoProfile", "-Command", ps).Run()
		case "text":
			if p.Text != "" {
				safe := strings.ReplaceAll(p.Text, "'", "''")
				ps := fmt.Sprintf(`Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait('%s')`, safe)
				_ = exec.CommandContext(ctx, "powershell", "-NoProfile", "-Command", ps).Run()
			}
		case "key":
			if p.Key == "Meta" || p.Key == "Super_L" {
				ps := `Add-Type -MemberDefinition '[DllImport("user32.dll")] public static extern void keybd_event(byte bVk,byte bScan,int dwFlags,int dwExtraInfo);' -Name K -Namespace W; [W.K]::keybd_event(0x5B,0,0,0); [W.K]::keybd_event(0x5B,0,2,0)`
				_ = exec.CommandContext(ctx, "powershell", "-NoProfile", "-Command", ps).Run()
				return
			}
			sk := mapBrowserKeyToSendKeys(p.Key)
			if sk != "" {
				prefix := ""
				if p.Ctrl {
					prefix += "^"
				}
				if p.Alt {
					prefix += "%"
				}
				if p.Shift && len(sk) > 1 {
					prefix += "+"
				}
				ps := fmt.Sprintf(`Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait('%s%s')`, prefix, sk)
				_ = exec.CommandContext(ctx, "powershell", "-NoProfile", "-Command", ps).Run()
			}
		}
	case "darwin":
		if p.Action == "text" && p.Text != "" {
			safe := strings.ReplaceAll(p.Text, `"`, `\"`)
			_ = exec.CommandContext(ctx, "osascript", "-e", fmt.Sprintf(`tell application "System Events" to keystroke "%s"`, safe)).Run()
		}
	}
}

func getLinuxScreenSize(ctx context.Context) (int, int) {
	out, err := exec.CommandContext(ctx, "xdotool", "getdisplaygeometry").Output()
	if err == nil {
		parts := strings.Fields(string(out))
		if len(parts) == 2 {
			w, _ := strconv.Atoi(parts[0])
			h, _ := strconv.Atoi(parts[1])
			return w, h
		}
	}
	return 1920, 1080
}

func mapBrowserKeyToXdo(k string) string {
	switch k {
	case "Enter", "Return":
		return "Return"
	case "Backspace", "BackSpace":
		return "BackSpace"
	case "Delete":
		return "Delete"
	case "Escape":
		return "Escape"
	case "Tab":
		return "Tab"
	case "ArrowUp", "Up":
		return "Up"
	case "ArrowDown", "Down":
		return "Down"
	case "ArrowLeft", "Left":
		return "Left"
	case "ArrowRight", "Right":
		return "Right"
	case "Home":
		return "Home"
	case "End":
		return "End"
	case "PageUp":
		return "Prior"
	case "PageDown":
		return "Next"
	case "Insert":
		return "Insert"
	case "Meta", "Super_L":
		return "Super_L"
	case " ":
		return "space"
	default:
		if len(k) == 1 || (strings.HasPrefix(k, "F") && len(k) <= 3) {
			return k
		}
		return k
	}
}

func mapBrowserKeyToSendKeys(k string) string {
	switch k {
	case "Enter", "Return":
		return "{ENTER}"
	case "Backspace", "BackSpace":
		return "{BACKSPACE}"
	case "Delete":
		return "{DELETE}"
	case "Escape":
		return "{ESC}"
	case "Tab":
		return "{TAB}"
	case "ArrowUp", "Up":
		return "{UP}"
	case "ArrowDown", "Down":
		return "{DOWN}"
	case "ArrowLeft", "Left":
		return "{LEFT}"
	case "ArrowRight", "Right":
		return "{RIGHT}"
	case "Home":
		return "{HOME}"
	case "End":
		return "{END}"
	case "PageUp":
		return "{PGUP}"
	case "PageDown":
		return "{PGDN}"
	case "Insert":
		return "{INS}"
	case "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12":
		return "{" + k + "}"
	case " ":
		return " "
	default:
		if len(k) == 1 {
			return k
		}
		return ""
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
