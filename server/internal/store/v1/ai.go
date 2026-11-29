package v1

import "context"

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

// Bounds of a reply's tokens (protocol 13.1).
const (
	DefaultAIMaxTokens = 1024
	MaxAIMaxTokens     = 8192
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
}
