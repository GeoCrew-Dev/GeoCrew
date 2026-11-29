package v1test

import (
	"context"
	"errors"
	"strings"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Chat (protocol 11): channels, direct messages, messages, files in them,
// reactions and read positions.

const voiceSHA = "2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae"

func uploaded(t *testing.T, s v1.Store, ws, actor, sha string) {
	t.Helper()
	ctx := context.Background()
	u, exists, err := s.StartUpload(ctx, ws, actor, sha, 3, "audio/mp4")
	if err != nil || exists {
		t.Fatalf("start: %v %v", err, exists)
	}
	if _, err := s.Received(ctx, ws, actor, u.ID, 0, 3); err != nil {
		t.Fatal(err)
	}
	if err := s.FinishUpload(ctx, ws, actor, u.ID, true); err != nil {
		t.Fatal(err)
	}
}

func channelByID(t *testing.T, s v1.Store, ws, actor, id string) (v1.Channel, bool) {
	t.Helper()
	chs, err := s.Channels(context.Background(), ws, actor)
	if err != nil {
		t.Fatal(err)
	}
	for _, c := range chs {
		if c.ID == id {
			return c, true
		}
	}
	return v1.Channel{}, false
}

func chat(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID

	// Every workspace has its lobby, for everyone.
	chs, err := s.Channels(ctx, ws, a)
	if err != nil || len(chs) != 1 || chs[0].ID != v1.Lobby || chs[0].Name != v1.LobbyName || !chs[0].CanSend || chs[0].ViewRoles != nil {
		t.Fatalf("lobby: %v %+v", err, chs)
	}

	// Channels: manage_channels makes them; a role list limits who sees and speaks.
	if _, _, err := s.CreateChannel(ctx, ws, a, v1.ChannelInput{ID: uuid(1), Name: "外业"}); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a makes a channel: %v", err)
	}
	role, err := s.CreateRole(ctx, ws, l, "测绘", 10, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := s.SetMemberRoles(ctx, ws, l, a, []string{role.ID}); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.CreateChannel(ctx, ws, l, v1.ChannelInput{ID: uuid(1), Name: "外业", ViewRoles: &v1.RoleList{IDs: []string{"nope"}}}); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("an unknown role: %v", err)
	}
	field, created, err := s.CreateChannel(ctx, ws, l, v1.ChannelInput{ID: uuid(1), Name: "外业", ViewRoles: &v1.RoleList{IDs: []string{role.ID}}})
	if err != nil || !created || field.Version != 1 || len(field.ViewRoles) != 1 || field.SendRoles != nil {
		t.Fatalf("make: %v %v %+v", err, created, field)
	}
	if again, created, err := s.CreateChannel(ctx, ws, l, v1.ChannelInput{ID: uuid(1), Name: "外业"}); err != nil || created || again.ID != field.ID {
		t.Fatalf("the same id again: %v %v %+v", err, created, again)
	}
	if _, _, err := s.CreateChannel(ctx, ws, l, v1.ChannelInput{ID: "a/b", Name: "斜杠"}); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("an id no path can name: %v", err)
	}
	if _, _, err := s.CreateChannel(ctx, ws, l, v1.ChannelInput{ID: uuid(2), Name: " 外业 "}); !errors.Is(err, v1.ErrNameTaken) {
		t.Fatalf("the same name: %v", err)
	}
	news, _, err := s.CreateChannel(ctx, ws, l, v1.ChannelInput{ID: uuid(3), Name: "通知", SendRoles: &v1.RoleList{IDs: []string{}}})
	if err != nil {
		t.Fatal(err)
	}
	if _, ok := channelByID(t, s, ws, b, field.ID); ok {
		t.Fatal("b sees a channel of a role b does not have")
	}
	if got, ok := channelByID(t, s, ws, a, field.ID); !ok || !got.CanSend || got.ViewRoles != nil {
		t.Fatalf("a's view of the channel: %v %+v", ok, got)
	}
	if got, _ := channelByID(t, s, ws, a, news.ID); got.CanSend {
		t.Fatal("an empty send list leaves speaking to the leader")
	}
	if _, _, err := s.PostMessage(ctx, ws, a, news.ID, v1.MessageInput{ID: uuid(100), Text: "hi"}); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a speaks in the notices: %v", err)
	}
	if _, _, err := s.PostMessage(ctx, ws, l, news.ID, v1.MessageInput{ID: uuid(101), Text: "明天七点出发"}); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.PostMessage(ctx, ws, b, field.ID, v1.MessageInput{ID: uuid(102), Text: "hi"}); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("b posts where b cannot see: %v", err)
	}

	// Updates go from the version; the lobby only renames.
	name := "外业一组"
	if _, err := s.UpdateChannel(ctx, ws, l, field.ID, v1.ChannelUpdate{Name: &name}, 7); !errors.As(err, new(v1.StaleChannelError)) {
		t.Fatalf("stale: %v", err)
	}
	if field, err = s.UpdateChannel(ctx, ws, l, field.ID, v1.ChannelUpdate{Name: &name}, 1); err != nil || field.Name != name || field.Version != 2 {
		t.Fatalf("rename: %v %+v", err, field)
	}
	if _, err := s.UpdateChannel(ctx, ws, l, v1.Lobby, v1.ChannelUpdate{ViewRoles: &v1.RoleList{All: true}}, 1); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("lobby roles: %v", err)
	}
	if err := s.DeleteChannel(ctx, ws, l, v1.Lobby); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("delete the lobby: %v", err)
	}

	// Messages: numbered across the workspace, sent once however often retried.
	hello, created, err := s.PostMessage(ctx, ws, a, v1.Lobby, v1.MessageInput{ID: uuid(110), Text: "到了 @b", Mentions: []string{b}})
	if err != nil || !created || hello.Seq != 2 || hello.Author != a {
		t.Fatalf("post: %v %v %+v", err, created, hello)
	}
	if again, created, err := s.PostMessage(ctx, ws, a, v1.Lobby, v1.MessageInput{ID: uuid(110), Text: "到了 @b"}); err != nil || created || again.Seq != hello.Seq {
		t.Fatalf("again: %v %v %+v", err, created, again)
	}
	if _, _, err := s.PostMessage(ctx, ws, b, v1.Lobby, v1.MessageInput{ID: uuid(110), Text: "x"}); !errors.Is(err, store.ErrConflict) {
		t.Fatalf("someone else's id: %v", err)
	}
	lon, lat, far := 116.4, 39.9, 200.0
	for i, bad := range []v1.MessageInput{
		{Text: "  "},
		{Text: strings.Repeat("字", v1.MaxMessageText+1)},
		{Text: "x", Mentions: []string{"nobody"}},
		{Ref: &v1.MessageRef{Kind: "place", Lon: &far, Lat: &lat}},
		{Ref: &v1.MessageRef{Kind: "shape"}},
		{Text: "x", ReplyTo: uuid(999)},
		{Files: []v1.MessageFile{{SHA256: voiceSHA, Type: "audio/mp4", Size: 3, Name: "语音.m4a", DurationMS: v1.MaxVoiceMS + 1}}},
		{Files: []v1.MessageFile{{SHA256: "abc", Type: "audio/mp4", Size: 3, Name: "x"}}},
	} {
		bad.ID = uuid(120 + i)
		if _, _, err := s.PostMessage(ctx, ws, a, v1.Lobby, bad); !errors.Is(err, store.ErrInvalid) {
			t.Fatalf("bad message %d: %v", i, err)
		}
	}
	if _, _, err := s.PostMessage(ctx, ws, a, field.ID, v1.MessageInput{ID: uuid(130), Text: "x", Mentions: []string{b}}); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("a mention of one who cannot see the channel: %v", err)
	}
	if _, _, err := s.PostMessage(ctx, ws, a, v1.Lobby, v1.MessageInput{ID: uuid(131), Ref: &v1.MessageRef{Kind: "place", Lon: &lon, Lat: &lat}, ReplyTo: hello.ID}); err != nil {
		t.Fatal(err)
	}

	// Unread counts others' messages after the read position, which only moves forward.
	if got, _ := channelByID(t, s, ws, b, v1.Lobby); got.Unread != 2 || got.LastSeq < hello.Seq {
		t.Fatalf("b's lobby: %+v", got)
	}
	if got, _ := channelByID(t, s, ws, a, v1.Lobby); got.Unread != 0 {
		t.Fatalf("a's own messages are not unread: %+v", got)
	}
	if err := s.MarkRead(ctx, ws, b, v1.Lobby, 1000); err != nil {
		t.Fatal(err)
	}
	if err := s.MarkRead(ctx, ws, b, v1.Lobby, 1); err != nil {
		t.Fatal(err)
	}
	if got, _ := channelByID(t, s, ws, b, v1.Lobby); got.Unread != 0 || got.ReadSeq != got.LastSeq {
		t.Fatalf("after reading, not past the newest: %+v", got)
	}
	if _, _, err := s.PostMessage(ctx, ws, a, v1.Lobby, v1.MessageInput{ID: uuid(132), Text: "还在吗"}); err != nil {
		t.Fatal(err)
	}
	if got, _ := channelByID(t, s, ws, b, v1.Lobby); got.Unread != 1 {
		t.Fatalf("a message after reading far ahead: %+v", got)
	}
	if err := s.MarkRead(ctx, ws, b, field.ID, 1); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("b reads where b cannot see: %v", err)
	}

	// Files: a voice message's file must be up, and is then the channel's to download.
	voice := []v1.MessageFile{{SHA256: voiceSHA, Type: "audio/mp4", Size: 3, Name: "语音.m4a", DurationMS: 6400}}
	var missing v1.NotUploadedError
	if _, _, err := s.PostMessage(ctx, ws, a, field.ID, v1.MessageInput{ID: uuid(140), Files: voice}); !errors.As(err, &missing) || missing.SHA256 != voiceSHA {
		t.Fatalf("not uploaded: %v", err)
	}
	uploaded(t, s, ws, a, voiceSHA)
	wrong := []v1.MessageFile{{SHA256: voiceSHA, Type: "image/jpeg", Size: 3, Name: "x.jpg"}}
	if _, _, err := s.PostMessage(ctx, ws, a, v1.Lobby, v1.MessageInput{ID: uuid(144), Files: wrong}); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("a file said to be what it is not: %v", err)
	}
	if _, _, err := s.PostMessage(ctx, ws, b, v1.Lobby, v1.MessageInput{ID: uuid(141), Files: voice}); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("b sends a file b may not have: %v", err)
	}
	if _, _, err := s.PostMessage(ctx, ws, a, field.ID, v1.MessageInput{ID: uuid(140), Files: voice}); err != nil {
		t.Fatal(err)
	}
	if visible, up, err := s.FileAccess(ctx, ws, b, voiceSHA); err != nil || visible || up {
		t.Fatalf("b and a file of a channel b cannot see: %v %v %v", err, visible, up)
	}
	if visible, up, err := s.FileAccess(ctx, ws, l, voiceSHA); err != nil || !visible || !up {
		t.Fatalf("the leader and the file: %v %v %v", err, visible, up)
	}
	inLobby, _, err := s.PostMessage(ctx, ws, a, v1.Lobby, v1.MessageInput{ID: uuid(142), Files: voice})
	if err != nil {
		t.Fatal(err)
	}
	if visible, _, err := s.FileAccess(ctx, ws, b, voiceSHA); err != nil || !visible {
		t.Fatalf("b and a file in the lobby: %v %v", err, visible)
	}
	if _, _, err := s.PostMessage(ctx, ws, b, v1.Lobby, v1.MessageInput{ID: uuid(143), Files: voice}); err != nil {
		t.Fatalf("b passes on a file b may download: %v", err)
	}

	// Edits: the author's, within five minutes.
	if _, err := s.EditMessage(ctx, ws, b, v1.Lobby, hello.ID, "x"); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("b edits a's message: %v", err)
	}
	if got, err := s.EditMessage(ctx, ws, a, v1.Lobby, hello.ID, "到了，在路口"); err != nil || got.Text != "到了，在路口" || got.EditedAt == nil {
		t.Fatalf("edit: %v %+v", err, got)
	}
	c.Advance(6 * time.Minute)
	if _, err := s.EditMessage(ctx, ws, a, v1.Lobby, hello.ID, "x"); !errors.Is(err, v1.ErrTooLate) {
		t.Fatalf("too late: %v", err)
	}

	// Reactions: a few emoji, once per member.
	if _, err := s.React(ctx, ws, b, v1.Lobby, hello.ID, "🙂", true); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("another emoji: %v", err)
	}
	for range 2 {
		if _, err := s.React(ctx, ws, b, v1.Lobby, hello.ID, "👍", true); err != nil {
			t.Fatal(err)
		}
	}
	got, err := s.React(ctx, ws, l, v1.Lobby, hello.ID, "👍", true)
	if err != nil || strings.Join(got.Reactions["👍"], ",") != b+","+l {
		t.Fatalf("reactions: %v %+v", err, got.Reactions)
	}
	if got, err = s.React(ctx, ws, b, v1.Lobby, hello.ID, "👍", false); err != nil || len(got.Reactions["👍"]) != 1 {
		t.Fatalf("taken back: %v %+v", err, got.Reactions)
	}

	// Deleting: the author, or delete_messages in a channel; nothing of it stays.
	if _, err := s.DeleteMessage(ctx, ws, b, v1.Lobby, inLobby.ID); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("b deletes a's message: %v", err)
	}
	gone, err := s.DeleteMessage(ctx, ws, l, v1.Lobby, inLobby.ID)
	if err != nil || !gone.Deleted || gone.Files != nil {
		t.Fatalf("delete: %v %+v", err, gone)
	}
	if _, err := s.DeleteMessage(ctx, ws, b, v1.Lobby, uuid(143)); err != nil {
		t.Fatal(err)
	}
	if visible, _, err := s.FileAccess(ctx, ws, b, voiceSHA); err != nil || visible {
		t.Fatalf("a deleted message keeps no file: %v %v", err, visible)
	}

	// Paging: newest page first, then back with before, forward with after.
	for i := range 5 {
		if _, _, err := s.PostMessage(ctx, ws, l, news.ID, v1.MessageInput{ID: uuid(200 + i), Text: "n"}); err != nil {
			t.Fatal(err)
		}
	}
	page, more, err := s.Messages(ctx, ws, a, news.ID, 0, 0, 2)
	if err != nil || len(page) != 2 || !more || page[0].ID != uuid(203) || page[1].ID != uuid(204) {
		t.Fatalf("newest: %v %v %+v", err, more, page)
	}
	if page, more, err = s.Messages(ctx, ws, a, news.ID, page[0].Seq, 0, 10); err != nil || len(page) != 4 || more || page[0].ID != uuid(101) {
		t.Fatalf("before: %v %v %+v", err, more, page)
	}
	if page, _, err = s.Messages(ctx, ws, a, news.ID, 0, page[1].Seq, 10); err != nil || len(page) != 4 || page[0].ID != uuid(201) {
		t.Fatalf("after: %v %+v", err, page)
	}
	if _, _, err := s.Messages(ctx, ws, b, field.ID, 0, 0, 0); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("b reads where b cannot see: %v", err)
	}

	// A feature the reader cannot see is hidden, with nothing else said.
	feat, _, err := s.PostMessage(ctx, ws, a, v1.Lobby, v1.MessageInput{ID: uuid(150), Ref: &v1.MessageRef{Kind: "feature", Layer: layerA, Row: uuid(60)}})
	if err != nil {
		t.Fatal(err)
	}
	if view, err := s.MessageFor(ctx, ws, b, feat); err != nil || view.Ref == nil || !view.Ref.Hidden || view.Ref.Layer != "" {
		t.Fatalf("a feature on no layer: %v %+v", err, view.Ref)
	}

	// Who a channel's messages go to.
	if got, err := s.Audience(ctx, ws, field.ID); err != nil || len(got) != 2 {
		t.Fatalf("audience: %v %v", err, got)
	}

	// Direct messages: one per pair, theirs alone.
	if _, _, err := s.DirectMessages(ctx, ws, a, a); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("with oneself: %v", err)
	}
	if _, _, err := s.DirectMessages(ctx, ws, a, "nobody"); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("with nobody: %v", err)
	}
	dm, created, err := s.DirectMessages(ctx, ws, a, b)
	if err != nil || !created || dm.Kind != v1.KindDM || dm.Member != b || !dm.CanSend {
		t.Fatalf("dm: %v %v %+v", err, created, dm)
	}
	if back, created, err := s.DirectMessages(ctx, ws, b, a); err != nil || created || back.ID != dm.ID || back.Member != a {
		t.Fatalf("the other way: %v %v %+v", err, created, back)
	}
	secret, _, err := s.PostMessage(ctx, ws, a, dm.ID, v1.MessageInput{ID: uuid(160), Text: "悄悄话"})
	if err != nil {
		t.Fatal(err)
	}
	if _, ok := channelByID(t, s, ws, l, dm.ID); ok {
		t.Fatal("the leader sees others' direct messages")
	}
	if _, _, err := s.Messages(ctx, ws, l, dm.ID, 0, 0, 0); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("the leader reads them: %v", err)
	}
	if _, err := s.DeleteMessage(ctx, ws, l, dm.ID, secret.ID); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("the leader deletes in them: %v", err)
	}
	if got, err := s.Audience(ctx, ws, dm.ID); err != nil || len(got) != 2 {
		t.Fatalf("dm audience: %v %v", err, got)
	}

	// member_dms off: members no longer speak to each other, the leader still does.
	no := false
	if _, err := s.UpdateWorkspace(ctx, ws, l, v1.WorkspaceUpdate{MemberDMs: &no}); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.PostMessage(ctx, ws, a, dm.ID, v1.MessageInput{ID: uuid(161), Text: "x"}); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("members' direct messages off: %v", err)
	}
	if got, _ := channelByID(t, s, ws, b, dm.ID); got.CanSend {
		t.Fatal("can_send stays on")
	}
	withLead, _, err := s.DirectMessages(ctx, ws, a, l)
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.PostMessage(ctx, ws, a, withLead.ID, v1.MessageInput{ID: uuid(162), Text: "组长好"}); err != nil {
		t.Fatal(err)
	}

	// Deleting a role takes it out of the lists; deleting a channel takes its messages.
	if err := s.DeleteRole(ctx, ws, l, role.ID); err != nil {
		t.Fatal(err)
	}
	if _, ok := channelByID(t, s, ws, a, field.ID); ok {
		t.Fatal("a still sees the channel of a deleted role")
	}
	if got, _ := channelByID(t, s, ws, l, field.ID); got.Version != 3 || len(got.ViewRoles) != 0 || got.ViewRoles == nil {
		t.Fatalf("after the role went: %+v", got)
	}
	if err := s.DeleteChannel(ctx, ws, l, field.ID); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.Messages(ctx, ws, l, field.ID, 0, 0, 0); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("a deleted channel: %v", err)
	}

	// An archived workspace keeps its chat to read only.
	yes := true
	if _, err := s.UpdateWorkspace(ctx, ws, l, v1.WorkspaceUpdate{Archived: &yes}); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.PostMessage(ctx, ws, l, v1.Lobby, v1.MessageInput{ID: uuid(170), Text: "x"}); !errors.Is(err, store.ErrArchived) {
		t.Fatalf("archived: %v", err)
	}
	if _, err := s.React(ctx, ws, b, v1.Lobby, hello.ID, "✅", true); !errors.Is(err, store.ErrArchived) {
		t.Fatalf("a reaction when archived: %v", err)
	}
	if _, err := s.DeleteMessage(ctx, ws, a, v1.Lobby, hello.ID); !errors.Is(err, store.ErrArchived) {
		t.Fatalf("a delete when archived: %v", err)
	}
	if err := s.DeleteChannel(ctx, ws, l, news.ID); !errors.Is(err, store.ErrArchived) {
		t.Fatalf("a channel delete when archived: %v", err)
	}
	if _, _, err := s.Messages(ctx, ws, b, v1.Lobby, 0, 0, 0); err != nil {
		t.Fatalf("reading when archived: %v", err)
	}

	// Members of a "keep your own" workspace do not message each other.
	own, err := s.CreateWorkspace(ctx, "各自", "lead", "p", v1.TypeOwn)
	if err != nil || own.Workspace.MemberDMs {
		t.Fatalf("own: %v %+v", err, own.Workspace)
	}
	if tm.lead.Workspace.MemberDMs != true {
		t.Fatal("a shared workspace lets members message each other")
	}
}
