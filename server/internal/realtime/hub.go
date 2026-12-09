package realtime

import (
	"encoding/json"
	"sync"
	"time"

	"github.com/gorilla/websocket"
)

// Envelope is the canonical real-time WebSocket message structure.
type Envelope struct {
	Type      string          `json:"type"`
	DeviceID  string          `json:"device_id,omitempty"`
	SessionID string          `json:"session_id,omitempty"`
	Timestamp int64           `json:"timestamp"`
	Payload   json.RawMessage `json:"payload,omitempty"`
}

type Client struct {
	conn     *websocket.Conn
	send     chan []byte
	isAdmin  bool
	id       string // userID for admin, deviceID for device
	mu       sync.Mutex
	closed   bool
}

func NewClient(conn *websocket.Conn, id string, isAdmin bool) *Client {
	return &Client{
		conn:    conn,
		send:    make(chan []byte, 128),
		isAdmin: isAdmin,
		id:      id,
	}
}

func (c *Client) Send(data []byte) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed {
		return false
	}
	select {
	case c.send <- data:
		return true
	default:
		return false
	}
}

func (c *Client) Close() {
	c.mu.Lock()
	defer c.mu.Unlock()
	if !c.closed {
		c.closed = true
		close(c.send)
		_ = c.conn.Close()
	}
}

// WritePump drains queued frames to the WebSocket connection with periodic pings.
func (c *Client) WritePump() {
	ticker := time.NewTicker(25 * time.Second)
	defer func() {
		ticker.Stop()
		c.Close()
	}()
	for {
		select {
		case msg, ok := <-c.send:
			_ = c.conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
			if !ok {
				_ = c.conn.WriteMessage(websocket.CloseMessage, []byte{})
				return
			}
			if err := c.conn.WriteMessage(websocket.TextMessage, msg); err != nil {
				return
			}
		case <-ticker.C:
			_ = c.conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
			if err := c.conn.WriteMessage(websocket.PingMessage, nil); err != nil {
				return
			}
		}
	}
}

// Hub manages active admin and device WebSocket connections.
type Hub struct {
	mu      sync.RWMutex
	admins  map[*Client]struct{}
	devices map[string]*Client
}

func NewHub() *Hub {
	return &Hub{
		admins:  make(map[*Client]struct{}),
		devices: make(map[string]*Client),
	}
}

func (h *Hub) RegisterAdmin(c *Client) {
	h.mu.Lock()
	h.admins[c] = struct{}{}
	h.mu.Unlock()
}

func (h *Hub) UnregisterAdmin(c *Client) {
	h.mu.Lock()
	delete(h.admins, c)
	h.mu.Unlock()
	c.Close()
}

func (h *Hub) RegisterDevice(deviceID string, c *Client) {
	h.mu.Lock()
	if prev, ok := h.devices[deviceID]; ok && prev != c {
		prev.Close()
	}
	h.devices[deviceID] = c
	h.mu.Unlock()
	h.BroadcastAdmins("device.status", deviceID, map[string]any{"online": true})
}

func (h *Hub) UnregisterDevice(deviceID string, c *Client) {
	h.mu.Lock()
	removed := false
	if cur, ok := h.devices[deviceID]; ok && cur == c {
		delete(h.devices, deviceID)
		removed = true
	}
	h.mu.Unlock()
	c.Close()
	if removed {
		h.BroadcastAdmins("device.status", deviceID, map[string]any{"online": false})
	}
}

func (h *Hub) KickDevice(deviceID string) {
	h.mu.Lock()
	if cur, ok := h.devices[deviceID]; ok {
		delete(h.devices, deviceID)
		cur.Close()
	}
	h.mu.Unlock()
}

func (h *Hub) IsDeviceOnline(deviceID string) bool {
	h.mu.RLock()
	_, ok := h.devices[deviceID]
	h.mu.RUnlock()
	return ok
}

func (h *Hub) OnlineCount() int {
	h.mu.RLock()
	defer h.mu.RUnlock()
	return len(h.devices)
}

func (h *Hub) AdminCount() int {
	h.mu.RLock()
	defer h.mu.RUnlock()
	return len(h.admins)
}

func (h *Hub) SendToDevice(deviceID, msgType, sessionID string, payload any) bool {
	h.mu.RLock()
	c, ok := h.devices[deviceID]
	h.mu.RUnlock()
	if !ok {
		return false
	}
	raw, err := marshalEnvelope(msgType, deviceID, sessionID, payload)
	if err != nil {
		return false
	}
	return c.Send(raw)
}

func (h *Hub) BroadcastAdmins(msgType, deviceID string, payload any) {
	h.BroadcastAdminsSession(msgType, deviceID, "", payload)
}

func (h *Hub) BroadcastAdminsSession(msgType, deviceID, sessionID string, payload any) {
	raw, err := marshalEnvelope(msgType, deviceID, sessionID, payload)
	if err != nil {
		return
	}
	h.mu.RLock()
	defer h.mu.RUnlock()
	for c := range h.admins {
		c.Send(raw)
	}
}

func marshalEnvelope(msgType, deviceID, sessionID string, payload any) ([]byte, error) {
	var pRaw json.RawMessage
	if payload != nil {
		switch v := payload.(type) {
		case json.RawMessage:
			pRaw = v
		default:
			b, err := json.Marshal(v)
			if err != nil {
				return nil, err
			}
			pRaw = b
		}
	}
	return json.Marshal(Envelope{
		Type:      msgType,
		DeviceID:  deviceID,
		SessionID: sessionID,
		Timestamp: time.Now().UTC().UnixMilli(),
		Payload:   pRaw,
	})
}
