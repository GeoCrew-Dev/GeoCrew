package realtime

import (
	"encoding/json"
	"slices"
	"sort"
	"sync"
	"time"
)

// Protocol v1 realtime (protocol/docs/protocol-v1.md, section 10): reminders
// that data changed, presence, and position sharing. Data itself is always
// pulled (8.2), so a lost message loses nothing.

// Message types of the v1 realtime channel (10.2).
const (
	V1Hello           = "hello"
	V1Changes         = "changes"
	V1AccessChanged   = "access_changed"
	V1MembersChanged  = "members_changed"
	V1SettingsChanged = "settings_changed"
	V1Workspace       = "workspace_changed"
	V1Presence        = "presence"
	V1Position        = "position"
	V1PositionStop    = "position_stop"
	V1Ping            = "ping"
	V1Pong            = "pong"
	V1Error           = "error"
)

// CloseGone is the close code for a revoked device or a removed member
// (10.1): the client does not reconnect.
const CloseGone = 4401

// Positions older than PositionTTL are forgotten (10.3); a member sends at
// most one position per PositionEvery, the rest are dropped.
const (
	PositionTTL   = 15 * time.Minute
	PositionEvery = time.Second
)

// V1Client is one v1 connection: a device of a member. Sees says whether the
// member may see others' positions (view_locations); Version is the access
// version the client was last told of. Send is drained by the transport; a
// client whose queue is full is dropped rather than blocking the others.
type V1Client struct {
	Member  string
	Device  string
	Sees    bool
	Version int64
	Send    chan []byte
	// Close ends the connection with a WebSocket close code; called at most once.
	Close func(code int, reason string)

	closed bool
}

type v1Room struct {
	clients   map[*V1Client]bool
	positions map[string]v1Position // member -> last position
	sent      map[string]time.Time  // member -> when their last position was taken
	seq       int64                 // the last seq announced
}

type v1Position struct {
	msg []byte
	got time.Time
}

// V1Hub routes v1 realtime messages between the connections of each workspace.
type V1Hub struct {
	mu    sync.Mutex
	rooms map[string]*v1Room
	now   func() time.Time
}

// NewV1Hub returns an empty hub on the system clock.
func NewV1Hub() *V1Hub { return &V1Hub{rooms: map[string]*v1Room{}, now: time.Now} }

// Stats reports how many workspaces have a device connected, and how many connections are open.
func (h *V1Hub) Stats() (workspaces, connections int) {
	h.mu.Lock()
	defer h.mu.Unlock()
	for _, r := range h.rooms {
		if len(r.clients) > 0 {
			workspaces++
		}
		connections += len(r.clients)
	}
	return
}

func (h *V1Hub) room(ws string) *v1Room {
	r := h.rooms[ws]
	if r == nil {
		r = &v1Room{clients: map[*V1Client]bool{}, positions: map[string]v1Position{}, sent: map[string]time.Time{}}
		h.rooms[ws] = r
	}
	return r
}

// Join adds c to workspace ws. hello is given the members online, c among
// them, and the recent positions c may see, and its message goes to c before
// anything else; the others learn c's member came online, if it was not yet.
func (h *V1Hub) Join(ws string, c *V1Client, hello func(online []string, positions []json.RawMessage) []byte) {
	h.mu.Lock()
	defer h.mu.Unlock()
	r := h.room(ws)
	already := h.memberOnline(r, c.Member)
	r.clients[c] = true
	positions := []json.RawMessage{}
	if c.Sees {
		positions = h.recentLocked(r)
	}
	h.sendLocked(ws, c, hello(h.onlineLocked(r), positions))
	if !already {
		h.broadcastLocked(ws, r, marshal(map[string]any{"type": V1Presence, "member": c.Member, "online": true}), c)
	}
}

// Leave removes c; the others learn when its member's last connection went.
// It is safe to call more than once.
func (h *V1Hub) Leave(ws string, c *V1Client) {
	h.mu.Lock()
	defer h.mu.Unlock()
	r := h.rooms[ws]
	if r == nil || !r.clients[c] {
		return
	}
	delete(r.clients, c)
	if !h.memberOnline(r, c.Member) {
		h.broadcastLocked(ws, r, marshal(map[string]any{"type": V1Presence, "member": c.Member, "online": false}), nil)
	}
	if len(r.clients) == 0 && len(r.positions) == 0 {
		delete(h.rooms, ws)
	}
}

// V1Pos is a position as a client sends it (10.3).
type V1Pos struct {
	Lon       float64    `json:"lon"`
	Lat       float64    `json:"lat"`
	Alt       *float64   `json:"alt,omitempty"`
	Accuracy  *float64   `json:"accuracy,omitempty"`
	Heading   *float64   `json:"heading,omitempty"`
	Speed     *float64   `json:"speed,omitempty"`
	At        time.Time  `json:"at"`
	ClientNow *time.Time `json:"client_now,omitempty"`
}

// UpdatePosition relays c's position p to those who may see positions, at
// most one a second per member, with its time moved onto the server's clock
// as edit times are (6.3); it is kept a while for those who connect later.
// It reports whether p was taken: coordinates out of range, or too soon after
// the last, are dropped.
func (h *V1Hub) UpdatePosition(ws string, c *V1Client, p V1Pos) bool {
	if p.Lon < -180 || p.Lon > 180 || p.Lat < -90 || p.Lat > 90 || (p.Accuracy != nil && *p.Accuracy < 0) {
		return false
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	now := h.now()
	r := h.room(ws)
	if last, ok := r.sent[c.Member]; ok && now.Sub(last) < PositionEvery {
		return false
	}
	r.sent[c.Member] = now
	at := p.At
	if p.ClientNow != nil {
		at = at.Add(now.Sub(*p.ClientNow))
	}
	if at.IsZero() || at.After(now) {
		at = now
	}
	out := map[string]any{"type": V1Position, "member": c.Member, "lon": p.Lon, "lat": p.Lat, "at": at.UTC()}
	for k, v := range map[string]*float64{"alt": p.Alt, "accuracy": p.Accuracy, "heading": p.Heading, "speed": p.Speed} {
		if v != nil {
			out[k] = *v
		}
	}
	msg := marshal(out)
	r.positions[c.Member] = v1Position{msg: msg, got: now}
	for o := range r.clients {
		if o.Sees && o != c {
			h.sendLocked(ws, o, msg)
		}
	}
	return true
}

// StopPosition forgets c's member's position and tells those who saw it.
func (h *V1Hub) StopPosition(ws string, c *V1Client) {
	h.mu.Lock()
	defer h.mu.Unlock()
	r := h.room(ws)
	delete(r.positions, c.Member)
	msg := marshal(map[string]any{"type": V1PositionStop, "member": c.Member})
	for o := range r.clients {
		if o.Sees && o != c {
			h.sendLocked(ws, o, msg)
		}
	}
}

// Changes tells everyone in ws that changes up to seq can be pulled; a seq
// already announced is not announced again.
func (h *V1Hub) Changes(ws string, seq int64) {
	h.mu.Lock()
	defer h.mu.Unlock()
	r := h.rooms[ws]
	if r == nil || seq <= r.seq {
		return
	}
	r.seq = seq
	h.broadcastLocked(ws, r, marshal(map[string]any{"type": V1Changes, "seq": seq}), nil)
}

// MembersChanged tells everyone in ws to read the members and roles again.
func (h *V1Hub) MembersChanged(ws string) {
	h.Broadcast(ws, marshal(map[string]any{"type": V1MembersChanged}))
}

// WorkspaceChanged tells everyone in ws its name or archived state changed.
func (h *V1Hub) WorkspaceChanged(ws, name string, archivedAt *time.Time) {
	m := map[string]any{"type": V1Workspace, "name": name}
	if archivedAt != nil {
		m["archived_at"] = archivedAt.UTC()
	}
	h.Broadcast(ws, marshal(m))
}

// Refresh tells each connected member whose access version moved
// (versions: member -> version) that their access changed (10.4). Who may
// see positions is read again (sees); one who may now gets the recent
// positions right after.
func (h *V1Hub) Refresh(ws string, versions map[string]int64, sees func(member string) bool) {
	h.mu.Lock()
	defer h.mu.Unlock()
	r := h.rooms[ws]
	if r == nil {
		return
	}
	changed := marshal(map[string]any{"type": V1AccessChanged})
	for c := range r.clients {
		v, ok := versions[c.Member]
		if !ok || v == c.Version {
			continue
		}
		c.Version = v
		h.sendLocked(ws, c, changed)
		was := c.Sees
		c.Sees = sees(c.Member)
		if c.Sees && !was {
			for _, p := range h.recentLocked(r) {
				h.sendLocked(ws, c, p)
			}
		}
	}
}

// Kick closes every connection of member in ws with CloseGone: removed.
func (h *V1Hub) Kick(ws, member string) {
	h.kick(ws, func(c *V1Client) bool { return c.Member == member })
}

// KickDevice closes device's connections in ws with CloseGone: revoked.
func (h *V1Hub) KickDevice(ws, device string) {
	h.kick(ws, func(c *V1Client) bool { return c.Device == device })
}

func (h *V1Hub) kick(ws string, which func(*V1Client) bool) {
	h.mu.Lock()
	r := h.rooms[ws]
	var gone []*V1Client
	if r != nil {
		for c := range r.clients {
			if which(c) {
				gone = append(gone, c)
			}
		}
	}
	h.mu.Unlock()
	for _, c := range gone {
		h.Leave(ws, c)
		// The close handshake waits on the phone: not in the request that removed it.
		go h.closeClient(c, CloseGone, "no longer in the workspace")
	}
}

// OwnDevices sends msg to member's connections in ws, but for those of the
// devices that [know] already.
func (h *V1Hub) OwnDevices(ws, member string, msg []byte, know ...string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if r := h.rooms[ws]; r != nil {
		for c := range r.clients {
			if c.Member == member && !slices.Contains(know, c.Device) {
				h.sendLocked(ws, c, msg)
			}
		}
	}
}

// Broadcast sends msg to every connection in ws.
func (h *V1Hub) Broadcast(ws string, msg []byte) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if r := h.rooms[ws]; r != nil {
		h.broadcastLocked(ws, r, msg, nil)
	}
}

// Send delivers msg to c alone.
func (h *V1Hub) Send(ws string, c *V1Client, msg []byte) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.sendLocked(ws, c, msg)
}

// Online lists the members connected to ws, sorted.
func (h *V1Hub) Online(ws string) []string {
	h.mu.Lock()
	defer h.mu.Unlock()
	if r := h.rooms[ws]; r != nil {
		return h.onlineLocked(r)
	}
	return []string{}
}

func (h *V1Hub) memberOnline(r *v1Room, member string) bool {
	for c := range r.clients {
		if c.Member == member {
			return true
		}
	}
	return false
}

func (h *V1Hub) onlineLocked(r *v1Room) []string {
	seen := map[string]bool{}
	out := []string{}
	for c := range r.clients {
		if !seen[c.Member] {
			seen[c.Member] = true
			out = append(out, c.Member)
		}
	}
	sort.Strings(out)
	return out
}

// recentLocked is the positions of the last PositionTTL, oldest gone first.
func (h *V1Hub) recentLocked(r *v1Room) []json.RawMessage {
	now := h.now()
	out := []json.RawMessage{}
	members := make([]string, 0, len(r.positions))
	for m, p := range r.positions {
		if now.Sub(p.got) > PositionTTL {
			delete(r.positions, m)
			continue
		}
		members = append(members, m)
	}
	sort.Strings(members)
	for _, m := range members {
		out = append(out, r.positions[m].msg)
	}
	return out
}

func (h *V1Hub) broadcastLocked(ws string, r *v1Room, msg []byte, except *V1Client) {
	for c := range r.clients {
		if c != except {
			h.sendLocked(ws, c, msg)
		}
	}
}

// sendLocked queues msg for c; a client that cannot keep up is dropped.
func (h *V1Hub) sendLocked(ws string, c *V1Client, msg []byte) {
	select {
	case c.Send <- msg:
	default:
		if r := h.rooms[ws]; r != nil && r.clients[c] {
			delete(r.clients, c)
			if !h.memberOnline(r, c.Member) {
				h.broadcastLocked(ws, r, marshal(map[string]any{"type": V1Presence, "member": c.Member, "online": false}), nil)
			}
		}
		go h.closeClient(c, 1008, "too slow")
	}
}

func (h *V1Hub) closeClient(c *V1Client, code int, reason string) {
	h.mu.Lock()
	if c.closed {
		h.mu.Unlock()
		return
	}
	c.closed = true
	h.mu.Unlock()
	if c.Close != nil {
		c.Close(code, reason)
	}
}

// SendEach sends each connection in ws what msg gives its member; nothing
// when msg gives nil. msg runs once per member, outside the hub's lock.
func (h *V1Hub) SendEach(ws string, msg func(member string) []byte) {
	h.mu.Lock()
	var members []string
	if r := h.rooms[ws]; r != nil {
		members = h.onlineLocked(r)
	}
	h.mu.Unlock()
	out := make(map[string][]byte, len(members))
	for _, m := range members {
		if b := msg(m); b != nil {
			out[m] = b
		}
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	if r := h.rooms[ws]; r != nil {
		for c := range r.clients {
			if b, ok := out[c.Member]; ok {
				h.sendLocked(ws, c, b)
			}
		}
	}
}
