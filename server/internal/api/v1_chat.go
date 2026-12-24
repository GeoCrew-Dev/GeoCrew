package api

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Chat (protocol v1 section 11): channels, direct messages, messages and
// read positions, with what changed sent on the realtime channel (11.7).

// Realtime message types of chat (11.7).
const (
	liveMessage         = "message"
	liveMessageChanged  = "message_changed"
	liveChannelsChanged = "channels_changed"
)

func (s *Server) v1ChatRoutes(mux *http.ServeMux) {
	ws := "/api/v1/workspaces/{ws}"
	mux.Handle("GET "+ws+"/channels", s.v1Auth(s.v1Channels))
	mux.Handle("POST "+ws+"/channels", s.v1Auth(s.v1CreateChannel))
	mux.Handle("PATCH "+ws+"/channels/{channel}", s.v1Auth(s.v1UpdateChannel))
	mux.Handle("DELETE "+ws+"/channels/{channel}", s.v1Auth(s.v1DeleteChannel))
	mux.Handle("POST "+ws+"/dms", s.v1Auth(s.v1DirectMessages))
	mux.Handle("GET "+ws+"/channels/{channel}/messages", s.v1Auth(s.v1Messages))
	mux.Handle("POST "+ws+"/channels/{channel}/messages", s.v1Auth(s.v1PostMessage))
	mux.Handle("PATCH "+ws+"/channels/{channel}/messages/{message}", s.v1Auth(s.v1EditMessage))
	mux.Handle("DELETE "+ws+"/channels/{channel}/messages/{message}", s.v1Auth(s.v1DeleteMessage))
	mux.Handle("PUT "+ws+"/channels/{channel}/messages/{message}/reactions/{emoji}", s.v1Auth(s.v1React(true)))
	mux.Handle("DELETE "+ws+"/channels/{channel}/messages/{message}/reactions/{emoji}", s.v1Auth(s.v1React(false)))
	mux.Handle("PUT "+ws+"/channels/{channel}/read", s.v1Auth(s.v1MarkRead))
}

type v1ChannelJSON struct {
	ID      string `json:"id"`
	Kind    string `json:"kind"`
	Name    string `json:"name,omitempty"`
	Member  string `json:"member,omitempty"`
	CanSend bool   `json:"can_send"`
	LastSeq int64  `json:"last_seq"`
	ReadSeq int64  `json:"read_seq"`
	Unread  int    `json:"unread"`
	Version int64  `json:"version"`
}

// v1Channel is c as its member sees it; the role lists only for those who
// manage channels, null there for everyone.
func v1Channel(c v1.Channel, manages bool) any {
	out := v1ChannelJSON{ID: c.ID, Kind: c.Kind, Name: c.Name, Member: c.Member, CanSend: c.CanSend,
		LastSeq: c.LastSeq, ReadSeq: c.ReadSeq, Unread: c.Unread, Version: c.Version}
	if !manages || c.Kind != v1.KindChannel {
		return out
	}
	// The lists are sent even when null: null says everyone.
	type withRoles struct {
		v1ChannelJSON
		ViewRoles []string `json:"view_roles"`
		SendRoles []string `json:"send_roles"`
	}
	return withRoles{out, c.ViewRoles, c.SendRoles}
}

// v1Roles is a role list in a request: absent, null for everyone, or ids.
type v1Roles struct {
	set  bool
	list *v1.RoleList
}

func (r *v1Roles) UnmarshalJSON(b []byte) error {
	r.set = true
	if string(b) == "null" {
		r.list = &v1.RoleList{All: true}
		return nil
	}
	var ids []string
	if err := json.Unmarshal(b, &ids); err != nil {
		return err
	}
	if ids == nil {
		ids = []string{}
	}
	r.list = &v1.RoleList{IDs: ids}
	return nil
}

func (s *Server) manages(ctx context.Context, ws, member string) bool {
	acc, err := s.V1.Access(ctx, ws)
	return err == nil && acc.Has(member, perm.ManageChannels)
}

func (s *Server) v1Channels(w http.ResponseWriter, r *http.Request) {
	ws, me := r.PathValue("ws"), v1Who(r).Member.ID
	chs, err := s.V1.Channels(r.Context(), ws, me)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	manages := s.manages(r.Context(), ws, me)
	out := make([]any, 0, len(chs))
	for _, c := range chs {
		out = append(out, v1Channel(c, manages))
	}
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) v1CreateChannel(w http.ResponseWriter, r *http.Request) {
	var req struct {
		ID        string  `json:"id"`
		Name      string  `json:"name"`
		ViewRoles v1Roles `json:"view_roles"`
		SendRoles v1Roles `json:"send_roles"`
	}
	if !decode(w, r, &req) {
		return
	}
	ws, me := r.PathValue("ws"), v1Who(r).Member.ID
	c, created, err := s.V1.CreateChannel(r.Context(), ws, me, v1.ChannelInput{ID: req.ID, Name: req.Name, ViewRoles: req.ViewRoles.list, SendRoles: req.SendRoles.list})
	if err != nil {
		s.v1ChatFail(w, r, err, perm.ManageChannels)
		return
	}
	status := http.StatusOK
	if created {
		status = http.StatusCreated
		s.v1ChannelsChanged(ws, nil)
	}
	writeJSON(w, status, v1Channel(c, true))
}

func (s *Server) v1UpdateChannel(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name        *string `json:"name"`
		ViewRoles   v1Roles `json:"view_roles"`
		SendRoles   v1Roles `json:"send_roles"`
		BaseVersion *int64  `json:"base_version"`
	}
	if !decode(w, r, &req) {
		return
	}
	if req.BaseVersion == nil {
		writeErr(w, http.StatusBadRequest, "invalid", "base_version is required")
		return
	}
	ws, me := r.PathValue("ws"), v1Who(r).Member.ID
	c, err := s.V1.UpdateChannel(r.Context(), ws, me, r.PathValue("channel"), v1.ChannelUpdate{Name: req.Name, ViewRoles: req.ViewRoles.list, SendRoles: req.SendRoles.list}, *req.BaseVersion)
	if err != nil {
		s.v1ChatFail(w, r, err, perm.ManageChannels)
		return
	}
	s.v1ChannelsChanged(ws, nil)
	writeJSON(w, http.StatusOK, v1Channel(c, true))
}

func (s *Server) v1DeleteChannel(w http.ResponseWriter, r *http.Request) {
	ws := r.PathValue("ws")
	if err := s.V1.DeleteChannel(r.Context(), ws, v1Who(r).Member.ID, r.PathValue("channel")); err != nil {
		s.v1ChatFail(w, r, err, perm.ManageChannels)
		return
	}
	s.v1ChannelsChanged(ws, nil)
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) v1DirectMessages(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Member string `json:"member"`
	}
	if !decode(w, r, &req) {
		return
	}
	ws, me := r.PathValue("ws"), v1Who(r).Member.ID
	c, created, err := s.V1.DirectMessages(r.Context(), ws, me, req.Member)
	if err != nil {
		s.v1ChatFail(w, r, err, "")
		return
	}
	if created {
		s.v1ChannelsChanged(ws, []string{me, req.Member})
	}
	writeJSON(w, http.StatusOK, v1Channel(c, false))
}

type v1MessageJSON struct {
	ID        string              `json:"id"`
	Seq       int64               `json:"seq"`
	Channel   string              `json:"channel"`
	Author    string              `json:"author"`
	At        time.Time           `json:"at"`
	Text      string              `json:"text,omitempty"`
	Mentions  []string            `json:"mentions,omitempty"`
	Files     []v1.MessageFile    `json:"files,omitempty"`
	Ref       *v1.MessageRef      `json:"ref,omitempty"`
	ReplyTo   string              `json:"reply_to,omitempty"`
	EditedAt  *time.Time          `json:"edited_at"`
	Deleted   bool                `json:"deleted,omitempty"`
	Reactions map[string][]string `json:"reactions"`
	Call      *v1CallJSON         `json:"call,omitempty"`
}

func v1Message(m v1.Message) v1MessageJSON {
	out := v1MessageJSON{ID: m.ID, Seq: m.Seq, Channel: m.Channel, Author: m.Author, At: m.At.UTC(), Text: m.Text,
		Mentions: m.Mentions, Files: m.Files, Ref: m.Ref, ReplyTo: m.ReplyTo, Deleted: m.Deleted, Reactions: m.Reactions, Call: v1CallOut(m.Call)}
	if m.EditedAt != nil {
		t := m.EditedAt.UTC()
		out.EditedAt = &t
	}
	if out.Reactions == nil {
		out.Reactions = map[string][]string{}
	}
	return out
}

func (s *Server) v1Messages(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	var n [3]int64
	for i, k := range []string{"before", "after", "limit"} {
		if v := q.Get(k); v != "" {
			x, err := strconv.ParseInt(v, 10, 64)
			if err != nil || x < 0 || (k == "limit" && (x < 1 || x > v1.MaxMessagesPage)) {
				writeErr(w, http.StatusBadRequest, "invalid", k+" must be a whole number in range")
				return
			}
			n[i] = x
		}
	}
	ms, more, err := s.V1.Messages(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, r.PathValue("channel"), n[0], n[1], int(n[2]))
	if err != nil {
		s.v1ChatFail(w, r, err, "")
		return
	}
	out := make([]v1MessageJSON, 0, len(ms))
	for _, m := range ms {
		out = append(out, v1Message(m))
	}
	writeJSON(w, http.StatusOK, map[string]any{"messages": out, "more": more})
}

func (s *Server) v1PostMessage(w http.ResponseWriter, r *http.Request) {
	var req struct {
		ID       string           `json:"id"`
		Text     string           `json:"text"`
		Mentions []string         `json:"mentions"`
		Files    []v1.MessageFile `json:"files"`
		Ref      *v1.MessageRef   `json:"ref"`
		ReplyTo  string           `json:"reply_to"`
	}
	if !decode(w, r, &req) {
		return
	}
	ws, me := r.PathValue("ws"), v1Who(r).Member.ID
	m, created, err := s.V1.PostMessage(r.Context(), ws, me, r.PathValue("channel"),
		v1.MessageInput{ID: req.ID, Text: req.Text, Mentions: req.Mentions, Files: req.Files, Ref: req.Ref, ReplyTo: req.ReplyTo})
	if err != nil {
		s.v1ChatFail(w, r, err, perm.SendMessages)
		return
	}
	status := http.StatusOK
	if created {
		status = http.StatusCreated
		s.v1LiveMessage(ws, liveMessage, m)
	}
	if m, err = s.V1.MessageFor(r.Context(), ws, me, m); err != nil {
		s.v1Fail(w, r, err)
		return
	}
	writeJSON(w, status, v1Message(m))
}

func (s *Server) v1EditMessage(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Text *string `json:"text"`
	}
	if !decode(w, r, &req) {
		return
	}
	if req.Text == nil {
		writeErr(w, http.StatusBadRequest, "invalid", "text is required")
		return
	}
	ws, me := r.PathValue("ws"), v1Who(r).Member.ID
	m, err := s.V1.EditMessage(r.Context(), ws, me, r.PathValue("channel"), r.PathValue("message"), *req.Text)
	s.v1MessageAnswer(w, r, ws, me, m, err)
}

func (s *Server) v1DeleteMessage(w http.ResponseWriter, r *http.Request) {
	ws, me := r.PathValue("ws"), v1Who(r).Member.ID
	m, err := s.V1.DeleteMessage(r.Context(), ws, me, r.PathValue("channel"), r.PathValue("message"))
	if err != nil {
		s.v1ChatFail(w, r, err, perm.DeleteMessages)
		return
	}
	s.v1LiveMessage(ws, liveMessageChanged, m)
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) v1React(on bool) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		ws, me := r.PathValue("ws"), v1Who(r).Member.ID
		m, err := s.V1.React(r.Context(), ws, me, r.PathValue("channel"), r.PathValue("message"), r.PathValue("emoji"), on)
		s.v1MessageAnswer(w, r, ws, me, m, err)
	}
}

// v1MessageAnswer answers with a changed message and tells those who see it.
func (s *Server) v1MessageAnswer(w http.ResponseWriter, r *http.Request, ws, me string, m v1.Message, err error) {
	if err != nil {
		s.v1ChatFail(w, r, err, "")
		return
	}
	s.v1LiveMessage(ws, liveMessageChanged, m)
	if m, err = s.V1.MessageFor(r.Context(), ws, me, m); err != nil {
		s.v1Fail(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, v1Message(m))
}

func (s *Server) v1MarkRead(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Seq *int64 `json:"seq"`
	}
	if !decode(w, r, &req) {
		return
	}
	if req.Seq == nil || *req.Seq < 0 {
		writeErr(w, http.StatusBadRequest, "invalid", "seq is required")
		return
	}
	if err := s.V1.MarkRead(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, r.PathValue("channel"), *req.Seq); err != nil {
		s.v1ChatFail(w, r, err, "")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// v1ChatFail maps chat's own errors, then the rest as usual.
func (s *Server) v1ChatFail(w http.ResponseWriter, r *http.Request, err error, permission string) {
	var stale v1.StaleChannelError
	var missing v1.NotUploadedError
	switch {
	case errors.As(err, &stale):
		writeJSON(w, http.StatusConflict, map[string]any{"error": "stale", "message": "the channel has changed; here it is as it is now", "channel": v1Channel(stale.Channel, true)})
	case errors.As(err, &missing):
		writeJSON(w, http.StatusConflict, map[string]any{"error": "not_uploaded", "message": "upload the file first", "sha256": missing.SHA256})
	case errors.Is(err, v1.ErrNameTaken):
		writeErr(w, http.StatusConflict, "name_taken", "another channel has this name")
	case errors.Is(err, v1.ErrOpenCall):
		writeErr(w, http.StatusConflict, "open_call", "end the call first, then delete it")
	case errors.Is(err, v1.ErrTooLate):
		writeErr(w, http.StatusConflict, "too_late", "a message can only be changed in its first five minutes")
	case permission != "":
		s.v1Refused(w, r, err, permission)
	default:
		s.v1Fail(w, r, err)
	}
}

// v1LiveMessage sends a new or changed message to the connected members who
// see its channel, each as they see it (11.3, 11.7). A failure is only
// logged: clients catch up from last_seq.
func (s *Server) v1LiveMessage(ws, kind string, m v1.Message) {
	ctx := context.Background()
	audience, err := s.V1.Audience(ctx, ws, m.Channel)
	if err != nil {
		s.logger().Warn("realtime: chat audience", "err", err)
		return
	}
	sees := make(map[string]bool, len(audience))
	for _, a := range audience {
		sees[a] = true
	}
	s.Live.SendEach(ws, func(member string) []byte {
		if !sees[member] {
			return nil
		}
		view, err := s.V1.MessageFor(ctx, ws, member, m)
		if err != nil {
			s.logger().Warn("realtime: chat message", "err", err)
			return nil
		}
		b, _ := json.Marshal(map[string]any{"type": kind, "channel": m.Channel, "message": v1Message(view)})
		return b
	})
}

// v1ChannelsChanged tells who should read the channels again: only, when
// not nil, the members named.
func (s *Server) v1ChannelsChanged(ws string, only []string) {
	b, _ := json.Marshal(map[string]string{"type": liveChannelsChanged})
	if only == nil {
		s.Live.Broadcast(ws, b)
		return
	}
	s.Live.SendEach(ws, func(member string) []byte {
		for _, m := range only {
			if m == member {
				return b
			}
		}
		return nil
	})
}
