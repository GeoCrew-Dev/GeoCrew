package v1

import (
	"context"
	"errors"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
)

// AI links (protocol v1 section 18): what an AI tool on a computer signs in
// with, in place of a member's own token. A link sees and does what its maker
// may, and less.

// Limits of AI links (protocol 18.1).
const (
	DefaultAILinkDays = 7
	MaxAILinkDays     = 30
	MaxAILinks        = 10
)

// ErrAIWriteOff means the leader has not let AI tools change anything (409 ai_write_off).
var ErrAIWriteOff = errors.New("the leader has not turned writing by AI tools on")

// AILink is a link as listed: its token is no one's to read again.
type AILink struct {
	ID         string
	Member     string
	Name       string
	Write      bool
	CreatedAt  time.Time
	ExpiresAt  time.Time
	LastUsedAt *time.Time
}

// AILinks is the storage of protocol section 18.
type AILinks interface {
	// CreateAILink makes actor a link for days days and returns its token,
	// this once. Actor needs create_ai_links; more than MaxAILinks working
	// ones, or a bad name or days, are store.ErrInvalid; write needs the
	// leader's switch (ErrAIWriteOff).
	CreateAILink(ctx context.Context, workspaceID, actor, name string, days int, write bool) (AILink, string, error)
	// AILinks lists the working links, the newest first: the leader sees all,
	// others their own; and whether the leader lets AI tools write.
	AILinks(ctx context.Context, workspaceID, actor string) (bool, []AILink, error)
	// DeleteAILink ends a link, actor's own or, for the leader, anyone's;
	// another's is store.ErrNotFound.
	DeleteAILink(ctx context.Context, workspaceID, actor, id string) error
	// SetAIWrite turns writing by AI tools on or off: the leader only.
	SetAIWrite(ctx context.Context, workspaceID, actor string, on bool) error
	// UseAILink resolves a link's token to the link and its maker, and notes
	// when it was used. Write is whether it may write now. One that is ended,
	// past its time or another workspace's is store.ErrUnauthorized; one whose
	// maker may not make links any more store.ErrForbidden.
	UseAILink(ctx context.Context, workspaceID, token string) (AILink, Member, error)
}

// Takes is whose rows of layer member may take out of the team's hands, into
// a file or to an AI tool (protocol 4.9): all, their own, or none.
func Takes(acc perm.Workspace, member, layer string) perm.Level {
	if member == acc.Leader {
		return perm.All
	}
	if !acc.Has(member, perm.ExportData) || acc.Level(member, perm.ViewLayer, layer) == perm.None {
		return perm.None
	}
	switch acc.Level(member, perm.KeepRows, layer) {
	case perm.None:
		return perm.None
	case perm.All:
		return min(perm.All, max(perm.Own, acc.Level(member, perm.ViewRows, layer)))
	}
	return perm.Own
}

// RowFile is a file on a row, by what is told of it: its name and type.
type RowFile struct {
	Name, Type string
	Size       int64
}

// AIRows is what the tools read rows with (protocol 18.3).
type AIRows interface {
	// TakeRows hands fn the rows of a layer that actor may take out ([Takes]),
	// deleted ones left out, and returns whose those are. A layer that is not
	// there, or not theirs to see, is store.ErrNotFound.
	TakeRows(ctx context.Context, workspaceID, actor, layer string, fn func(Row) error) (perm.Level, error)
	// CountRows is how many rows of each layer actor sees, by layer; those of
	// a layer without any are not there.
	CountRows(ctx context.Context, workspaceID, actor string) (map[string]int, error)
	// RowFiles are the files on a row.
	RowFiles(ctx context.Context, workspaceID, row string) ([]RowFile, error)
	// RowReview is where a row stands; nil when its layer is not under review.
	RowReview(ctx context.Context, workspaceID, layer, row string) (*Review, error)
	// NoteAITask puts in the audit log that a task was given through a link.
	NoteAITask(ctx context.Context, workspaceID string, link AILink, task string) error
}
