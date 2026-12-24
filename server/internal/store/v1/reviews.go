package v1

import (
	"context"
	"time"
)

// Reviews (protocol v1 section 15): someone with review passes the rows of
// the layers the leader put under review, or returns them with a reason. A
// review is no field of its row.

// Where a row stands (protocol 15.1); one without a review is pending.
const (
	ReviewPending  = "pending"
	ReviewPassed   = "passed"
	ReviewReturned = "returned"
)

// Limits of reviews (protocol 15.3, 15.4).
const (
	MaxReviewNote      = 2000
	MaxReviewRows      = 200
	MaxReviewsPage     = 1000
	DefaultReviewsPage = 500
)

// Why a row was not reviewed (protocol 15.3).
const (
	ReviewUnknownRow  = "unknown_row"
	ReviewNotReviewed = "not_reviewed"
	ReviewChanged     = "changed"
)

// ReviewRow names a row to review.
type ReviewRow struct {
	Layer string `json:"layer"`
	Row   string `json:"row"`
}

// Verdict is what the last reviewer said of a row.
type Verdict struct {
	State string    `json:"state"`
	Note  string    `json:"note"`
	By    string    `json:"by"`
	At    time.Time `json:"at"`
}

// Review is where a row stands: State now, Verdict as last given, kept when
// the row has changed since; nil when none stands. Owner collected the row.
type Review struct {
	ReviewRow
	Owner   string   `json:"owner"`
	Seq     int64    `json:"seq"`
	State   string   `json:"state"`
	Verdict *Verdict `json:"verdict"`
}

// ReviewInput marks rows. BaseSeq is how far the reviewer had pulled: a row
// changed since is refused, as it is not what they saw.
type ReviewInput struct {
	State   string
	Note    string
	BaseSeq int64
	Rows    []ReviewRow
}

// ReviewRefusal is a row that was not marked, and why.
type ReviewRefusal struct {
	ReviewRow
	Error string `json:"error"`
}

// ReviewPage is the reviews that changed after a seq (protocol 15.4), and all
// the layers under review the reader sees.
type ReviewPage struct {
	Layers  []string
	Reviews []Review
	Seq     int64
	More    bool
}

// Reviews is the storage of protocol section 15. A change to a row, or to an
// attachment on it, makes a passed or returned one pending again (Push).
type Reviews interface {
	// SetReviewLayer puts a layer under review, or no longer: the leader only.
	// An unknown layer is store.ErrNotFound.
	SetReviewLayer(ctx context.Context, workspaceID, actor, layer string, on bool) ([]string, error)
	// Review marks rows; those it cannot are refused one by one.
	Review(ctx context.Context, workspaceID, actor string, in ReviewInput) ([]Review, []ReviewRefusal, error)
	// Reviews is a page of what changed after seq after, oldest change first,
	// of the rows actor sees.
	Reviews(ctx context.Context, workspaceID, actor string, after int64, limit int) (ReviewPage, error)
	// ReviewSeq is the seq of the latest change of a review or of the layers under review.
	ReviewSeq(ctx context.Context, workspaceID string) (int64, error)
}
