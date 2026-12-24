package api

import (
	"context"
	"encoding/json"
	"net/http"
	"time"

	"github.com/coder/websocket"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/realtime"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Protocol v1 realtime channel (section 10): the WebSocket, and what the
// other v1 requests tell it once they succeed.

// v1Realtime upgrades to the realtime channel (10.1): hello first (10.2),
// then reminders, presence and positions until either side closes.
func (s *Server) v1Realtime(w http.ResponseWriter, r *http.Request) {
	who, ws := v1Who(r), r.PathValue("ws")
	access, err := s.V1.Access(r.Context(), ws)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	seq, err := s.V1.Seq(r.Context(), ws)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	last, err := s.v1LastDevice(r.Context(), ws, who)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	conn, err := websocket.Accept(w, r, &websocket.AcceptOptions{
		// Signed in by token, not cookies: another origin's page gains nothing.
		OriginPatterns: []string{"*"},
	})
	if err != nil {
		return // Accept wrote the HTTP error.
	}
	conn.SetReadLimit(wsReadLimit)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	me := who.Member.ID
	c := &realtime.V1Client{
		Member: me, Device: who.Device.ID, Version: who.Member.AccessVersion,
		Sees: access.Has(me, perm.ViewLocations), Send: make(chan []byte, 64),
	}
	c.Close = func(code int, reason string) {
		// The close frame first: cancelling first lets the read loop drop the socket without it, and the phone
		// would not hear 4401 (10.1).
		conn.Close(websocket.StatusCode(code), reason)
		cancel()
	}
	s.Live.Join(ws, c, func(online []string, positions []json.RawMessage) []byte {
		b, _ := json.Marshal(map[string]any{
			"type": realtime.V1Hello, "member": me, "seq": seq, "access_version": who.Member.AccessVersion,
			"online": online, "positions": positions, "last_device": last,
		})
		return b
	})
	defer s.Live.Leave(ws, c)
	go s.v1LiveWriter(ctx, conn, c)

	for {
		_, data, err := conn.Read(ctx)
		if err != nil {
			conn.CloseNow()
			return
		}
		var env struct {
			Type string `json:"type"`
		}
		if json.Unmarshal(data, &env) != nil {
			s.Live.Send(ws, c, v1LiveError("bad_json"))
			continue
		}
		switch env.Type {
		case realtime.V1Ping:
			s.Live.Send(ws, c, []byte(`{"type":"pong"}`))
		case realtime.V1Position:
			var p realtime.V1Pos
			if json.Unmarshal(data, &p) != nil {
				s.Live.Send(ws, c, v1LiveError("bad_position"))
				continue
			}
			s.Live.UpdatePosition(ws, c, p) // dropped silently when too soon or out of range (10.3)
		case realtime.V1PositionStop:
			s.Live.StopPosition(ws, c)
		default:
			// Unknown types are ignored (3.1).
		}
	}
}

type v1NewDeviceJSON struct {
	ID        string    `json:"id"`
	Device    string    `json:"device"`
	CreatedAt time.Time `json:"created_at"`
}

// v1LastDevice is the device the caller's member added last besides the one
// calling, nil for none: how a phone that was not connected learns of it.
func (s *Server) v1LastDevice(ctx context.Context, ws string, who v1Caller) (*v1NewDeviceJSON, error) {
	devices, err := s.V1.Devices(ctx, ws, who.Member.ID, who.Member.ID)
	if err != nil {
		return nil, err
	}
	for i := len(devices) - 1; i >= 0; i-- {
		if d := devices[i]; d.ID != who.Device.ID {
			return &v1NewDeviceJSON{d.ID, d.Name, d.CreatedAt.UTC()}, nil
		}
	}
	return nil, nil
}

// v1DeviceAdded tells member's other devices of a new one (10.2): [via] is
// "transfer_code" or "web_login", [by] the device that let it in here and now.
func (s *Server) v1DeviceAdded(ws, member string, d v1.Device, via, by string) {
	b, _ := json.Marshal(map[string]any{"type": "device_added", "device": v1NewDeviceJSON{d.ID, d.Name, d.CreatedAt.UTC()}, "via": via})
	s.Live.OwnDevices(ws, member, b, d.ID, by)
}

func v1LiveError(code string) []byte {
	b, _ := json.Marshal(map[string]string{"type": realtime.V1Error, "error": code})
	return b
}

// v1LiveWriter drains c's queue onto the socket and pings every 30 seconds (10.1).
func (s *Server) v1LiveWriter(ctx context.Context, conn *websocket.Conn, c *realtime.V1Client) {
	s.wsWriter(ctx, conn, &realtime.Client{Send: c.Send})
}

// What a request, once it succeeded, tells the realtime channel.
type liveKind int

const (
	liveChanges   liveKind = iota // rows, layers or conflicts changed: pull (changes)
	liveAccess                    // members, roles or overrides changed (members_changed, access_changed)
	liveRemoved                   // a member left or was removed: their connections close
	liveRevoked                   // a device was revoked: its connections close
	liveWorkspace                 // renamed, archived or reopened (workspace_changed)
)

// statusRecorder keeps the status a handler wrote.
type statusRecorder struct {
	http.ResponseWriter
	status int
}

func (r *statusRecorder) WriteHeader(code int) {
	r.status = code
	r.ResponseWriter.WriteHeader(code)
}

// v1Notify runs next and, when it succeeded, tells the connected members
// what changed (protocol 5.7, 10.2). A failure to tell is only logged: the
// channel is a reminder, and every change is pulled anyway.
func (s *Server) v1Notify(kind liveKind, next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		rec := &statusRecorder{ResponseWriter: w, status: http.StatusOK}
		next(rec, r)
		if rec.status >= 300 {
			return
		}
		ws := r.PathValue("ws")
		ctx := context.WithoutCancel(r.Context())
		switch kind {
		case liveChanges:
			if seq, err := s.V1.Seq(ctx, ws); err == nil {
				s.Live.Changes(ws, seq)
				s.v1ReviewsChanged(ctx, ws)
			} else {
				s.logger().Warn("realtime: seq", "err", err)
			}
		case liveRemoved:
			s.Live.Kick(ws, r.PathValue("member"))
			s.v1LiveAccess(ctx, ws)
		case liveRevoked:
			s.Live.KickDevice(ws, r.PathValue("device"))
		case liveAccess:
			s.v1LiveAccess(ctx, ws)
		case liveWorkspace:
			if got, err := s.V1.Workspace(ctx, ws); err == nil {
				s.Live.WorkspaceChanged(ws, got.Name, got.ArchivedAt)
			}
		}
	}
}

// v1LiveAccess tells everyone the members or roles changed, and each member
// whose access version moved that their access changed (5.7, 10.4).
func (s *Server) v1LiveAccess(ctx context.Context, ws string) {
	s.Live.MembersChanged(ws)
	members, err := s.V1.Members(ctx, ws)
	if err != nil {
		s.logger().Warn("realtime: members", "err", err)
		return
	}
	access, err := s.V1.Access(ctx, ws)
	if err != nil {
		s.logger().Warn("realtime: access", "err", err)
		return
	}
	versions := make(map[string]int64, len(members))
	for _, m := range members {
		versions[m.ID] = m.AccessVersion
	}
	s.Live.Refresh(ws, versions, func(member string) bool { return access.Has(member, perm.ViewLocations) })
}
