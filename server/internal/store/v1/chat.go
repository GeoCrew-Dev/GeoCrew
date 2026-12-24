package v1

import (
	"context"
	"errors"
	"time"
)

// Chat (protocol v1 section 11, ADR 0022): channels, direct messages and
// their messages.

// Channel kinds, and the lobby every workspace has.
const (
	KindChannel = "channel"
	KindDM      = "dm"
	Lobby       = "lobby"
	LobbyName   = "大厅"
)

// Channel is a channel as one member sees it (protocol 11.1). Member is the
// other side of a direct message. ViewRoles and SendRoles are nil for
// everyone; an empty SendRoles leaves speaking to the leader. CanSend,
// LastSeq, ReadSeq and Unread are the asking member's.
type Channel struct {
	ID        string
	Kind      string
	Name      string
	Member    string
	ViewRoles []string
	SendRoles []string
	Version   int64
	CanSend   bool
	LastSeq   int64
	ReadSeq   int64
	Unread    int
}

// RoleList says who: All for everyone, or the roles in IDs.
type RoleList struct {
	All bool
	IDs []string
}

// ChannelInput makes a channel; nil lists are everyone (protocol 11.1).
type ChannelInput struct {
	ID        string
	Name      string
	ViewRoles *RoleList
	SendRoles *RoleList
}

// ChannelUpdate changes a channel; nil fields stay as they are.
type ChannelUpdate struct {
	Name      *string
	ViewRoles *RoleList
	SendRoles *RoleList
}

// MessageFile is a file a message carries (protocol 11.3); a voice message
// is audio/mp4 with DurationMS.
type MessageFile struct {
	SHA256     string `json:"sha256"`
	Type       string `json:"type"`
	Size       int64  `json:"size"`
	Name       string `json:"name"`
	Thumb      string `json:"thumb,omitempty"`
	DurationMS int64  `json:"duration_ms,omitempty"`
}

// MessageRef is the place or feature a message points at; Hidden for a
// reader who cannot see the feature, with nothing else said.
type MessageRef struct {
	Kind   string   `json:"kind"`
	Lon    *float64 `json:"lon,omitempty"`
	Lat    *float64 `json:"lat,omitempty"`
	Layer  string   `json:"layer,omitempty"`
	Row    string   `json:"row,omitempty"`
	Hidden bool     `json:"hidden,omitempty"`
}

// Message is a message as stored, or as one reader sees it (protocol 11.3).
type Message struct {
	ID        string
	Seq       int64
	Channel   string
	Author    string
	At        time.Time
	Text      string
	Mentions  []string
	Files     []MessageFile
	Ref       *MessageRef
	ReplyTo   string
	EditedAt  *time.Time
	Deleted   bool
	Reactions map[string][]string
	Call      *Call // a call for help, a roll call or an outing (11.6)
}

// MessageInput is what a member sends.
type MessageInput struct {
	ID       string
	Text     string
	Mentions []string
	Files    []MessageFile
	Ref      *MessageRef
	ReplyTo  string
}

// Limits of chat (protocol 11.1, 11.3).
const (
	MaxChannelName   = 32
	MaxMessageText   = 2000
	MaxMessageFiles  = 9
	MaxVoiceMS       = 120_000
	MaxMessagesPage  = 200
	DefaultPage      = 50
	MessageEditGrace = 5 * time.Minute
)

// Reactions are the emoji a message may get (protocol 11.3).
var Reactions = map[string]bool{"👍": true, "✅": true, "❓": true, "❤️": true}

// ErrNameTaken means another channel has the name (409 name_taken).
var ErrNameTaken = errors.New("channel name taken")

// ErrTooLate means a message is no longer editable (409 too_late).
var ErrTooLate = errors.New("too late to edit")

// NotUploadedError names a file a message carries that is not up yet (409 not_uploaded).
type NotUploadedError struct{ SHA256 string }

func (e NotUploadedError) Error() string { return "file not uploaded: " + e.SHA256 }

// StaleChannelError is a refused channel update and the channel as it stands (409 stale).
type StaleChannelError struct{ Channel Channel }

func (e StaleChannelError) Error() string { return "stale channel" }

// Chat is the storage of protocol section 11.
type Chat interface {
	// Channels lists the channels and direct messages actor sees, lobby first.
	Channels(ctx context.Context, workspaceID, actor string) ([]Channel, error)
	// CreateChannel makes a channel (manage_channels); the same id again
	// gives the one made before and created false.
	CreateChannel(ctx context.Context, workspaceID, actor string, in ChannelInput) (ch Channel, created bool, err error)
	// UpdateChannel changes a channel from baseVersion (manage_channels); the
	// lobby only renames.
	UpdateChannel(ctx context.Context, workspaceID, actor, id string, u ChannelUpdate, baseVersion int64) (Channel, error)
	// DeleteChannel deletes a channel and its messages; not the lobby nor a direct message.
	DeleteChannel(ctx context.Context, workspaceID, actor, id string) error
	// DirectMessages is actor's direct message channel with member, made the first time.
	DirectMessages(ctx context.Context, workspaceID, actor, member string) (ch Channel, created bool, err error)
	// Messages is a page of a channel's messages oldest first, as actor sees them.
	Messages(ctx context.Context, workspaceID, actor, channel string, before, after int64, limit int) ([]Message, bool, error)
	// PostMessage sends a message; the same id again gives the one sent before and created false.
	PostMessage(ctx context.Context, workspaceID, actor, channel string, in MessageInput) (m Message, created bool, err error)
	// EditMessage changes the text of actor's own message within MessageEditGrace.
	EditMessage(ctx context.Context, workspaceID, actor, channel, id, text string) (Message, error)
	// DeleteMessage deletes a message: its author, or one with delete_messages in a channel.
	DeleteMessage(ctx context.Context, workspaceID, actor, channel, id string) (Message, error)
	// React adds (on) or takes back actor's reaction to a message.
	React(ctx context.Context, workspaceID, actor, channel, id, emoji string, on bool) (Message, error)
	// MarkRead moves actor's read position in a channel forward to seq.
	MarkRead(ctx context.Context, workspaceID, actor, channel string, seq int64) error
	// Audience is who sees a channel now, the members a new message goes to.
	Audience(ctx context.Context, workspaceID, channel string) ([]string, error)
	// MessageFor is m as reader sees it: a feature reader cannot see is hidden.
	MessageFor(ctx context.Context, workspaceID, reader string, m Message) (Message, error)
}
