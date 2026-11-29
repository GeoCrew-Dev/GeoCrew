package v1

import (
	"context"
	"time"
)

// The team's AI model service (protocol v1 section 13, ADR 0011): one
// OpenAI-compatible service the members' assistants ask through the server.

// AISettings is the team's model service. Key never leaves the server.
// MonthlyTokens is each member's quota a month, nil for no limit; Quotas
// are members' own quotas, which replace it (0 keeps a member from it).
type AISettings struct {
	Enabled       bool
	BaseURL       string
	Model         string
	Key           string
	MonthlyTokens *int64
	MaxTokens     int
	Quotas        map[string]int64
	// The leader's record of what members ask (protocol 13.3): whether it is
	// on, how many days it keeps, and since when it has been on (nil when off).
	LogEnabled bool
	LogDays    int
	LogSince   *time.Time
}

// QuotaOf is member's monthly tokens: their own quota, else the team's; nil for no limit.
func (s AISettings) QuotaOf(member string) *int64 {
	if q, ok := s.Quotas[member]; ok {
		return &q
	}
	return s.MonthlyTokens
}

// AISettingsUpdate sets the service; a nil Key keeps the key, "" clears it.
type AISettingsUpdate struct {
	Enabled       bool
	BaseURL       string
	Model         string
	Key           *string
	MonthlyTokens *int64
	MaxTokens     int
}

// AIUse is a member's use of the service in a month.
type AIUse struct {
	Member   string
	Requests int64
	Tokens   int64
}

// AILog is one question a member asked and the model's answer, kept while
// the leader's record was on (protocol 13.3). Request and Reply are JSON.
type AILog struct {
	ID      string
	Member  string
	At      time.Time
	Request []byte
	Reply   []byte
}

// Bounds of a reply's tokens (protocol 13.1) and of the record (13.3).
const (
	DefaultAIMaxTokens = 1024
	MaxAIMaxTokens     = 8192
	DefaultAILogDays   = 7
	MaxAILogDays       = 30
	DefaultAILogPage   = 50
	MaxAILogPage       = 200
)

// AI is the storage of protocol section 13.
type AI interface {
	// AISettings is the team's service as stored, key included: for the
	// server's own use, never to be answered as it is.
	AISettings(ctx context.Context, workspaceID string) (AISettings, error)
	// SetAISettings sets the service; only the leader may (store.ErrForbidden).
	// A model or, when enabled, a key missing, or MaxTokens out of range, is
	// store.ErrInvalid; MaxTokens 0 is DefaultAIMaxTokens. It is audited.
	SetAISettings(ctx context.Context, workspaceID, actor string, u AISettingsUpdate) (AISettings, error)
	// SetAIQuota gives member their own monthly tokens, or with nil takes it
	// back; only the leader may. An unknown member is store.ErrNotFound.
	SetAIQuota(ctx context.Context, workspaceID, actor, member string, tokens *int64) error
	// AIUsage is every member's use in month ("2026-11"), the ones who used it.
	AIUsage(ctx context.Context, workspaceID, month string) ([]AIUse, error)
	// AddAIUse counts one request of member's, and its tokens, to month.
	AddAIUse(ctx context.Context, workspaceID, member, month string, tokens int64) error
	// SetAILogging turns the record on or off and sets the days it keeps
	// (0 keeps them as they were, DefaultAILogDays at first); only the leader may (store.ErrForbidden), not
	// in an archived workspace (store.ErrArchived), days out of range is
	// store.ErrInvalid. Turning it off deletes what it kept. It is audited.
	// changed tells whether anything changed, for telling the team.
	SetAILogging(ctx context.Context, workspaceID, actor string, enabled bool, days int) (s AISettings, changed bool, err error)
	// AddAILog keeps one question and answer of member's if the record is
	// on at that moment, and tells whether it did.
	AddAILog(ctx context.Context, workspaceID, member string, request, reply []byte) (bool, error)
	// AILogs is the record newest first, of member only when not "", after
	// the entry before (none when that is gone), at most limit entries.
	AILogs(ctx context.Context, workspaceID, member, before string, limit int) ([]AILog, error)
	// PruneAILogs deletes what every workspace's record has kept longer than its days, as of now.
	PruneAILogs(ctx context.Context, now time.Time) (int64, error)
}
