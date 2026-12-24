package v1

import (
	"context"
	"errors"
	"time"
)

// OGC is protocol section 17: read-only tokens for desktop GIS, and what
// they read.
type OGC interface {
	// CreateOGCToken makes a token for actor and returns it, this once; actor
	// needs export_data. Past MaxOGCTokens working ones it is ErrTooMany.
	CreateOGCToken(ctx context.Context, workspaceID, actor, name string) (OGCToken, string, error)
	// OGCTokens lists the working tokens, oldest first: actor's own, or
	// everyone's for the leader.
	OGCTokens(ctx context.Context, workspaceID, actor string) ([]OGCToken, error)
	// RevokeOGCToken ends a token; its member and the leader may. Someone
	// else's is store.ErrNotFound, as one that is not there.
	RevokeOGCToken(ctx context.Context, workspaceID, actor, id string) error
	// AuthenticateOGC resolves a token, however it is spaced and cased, to
	// its workspace and member, and notes that it was used. A revoked one, or
	// one of a member who left, is store.ErrUnauthorized.
	AuthenticateOGC(ctx context.Context, token string) (Workspace, Member, error)

	// OGCLayers are the layers whose rows member may take away (protocol 4.9
	// and 17.3), by id; without export_data it is store.ErrForbidden.
	OGCLayers(ctx context.Context, workspaceID, member string) ([]OGCLayer, error)
	// OGCRows hands the rows of l to each, those not deleted, by id and after
	// the id [after], until each says false. They are read [batch] at a time,
	// so that others are answered in between.
	OGCRows(ctx context.Context, workspaceID string, l OGCLayer, after string, batch int, each func(Row) (bool, error)) error
	// OGCRow is one of those rows, or store.ErrNotFound.
	OGCRow(ctx context.Context, workspaceID string, l OGCLayer, id string) (Row, error)
	// OGCCount is how many there are.
	OGCCount(ctx context.Context, workspaceID string, l OGCLayer) (int, error)
	// OGCSeq is the seq of the last change to any row of l, deleted ones too.
	OGCSeq(ctx context.Context, workspaceID string, l OGCLayer) (int64, error)
}

// MaxOGCTokens is how many working tokens a member may have.
const MaxOGCTokens = 20

// ErrTooMany means there are as many as there may be.
var ErrTooMany = errors.New("too many")

// OGCToken is a read-only token, without the token itself.
type OGCToken struct {
	ID, Name, Member string
	CreatedAt        time.Time
	LastUsedAt       *time.Time // to the minute; nil if it never was
}

// OGCLayer is a layer someone may take away. Owner is whose rows only, ""
// for every row; Since only those changed after that seq, 0 for every one.
type OGCLayer struct {
	Layer
	Owner string
	Since int64
}
