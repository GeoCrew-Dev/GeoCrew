package v1

import (
	"context"
	"encoding/json"
	"time"
)

// Stats is protocol section 16: what was collected, by day, member and layer.
type Stats interface {
	// Stats counts the rows actor sees, deleted ones and attachments left out.
	// A layer or field that is not there, or not theirs to see, is
	// store.ErrNotFound; a json field is store.ErrInvalid.
	Stats(ctx context.Context, workspaceID, actor string, q StatsQuery) (TeamStats, error)
}

// StatsQuery is what to count. Days are in Zone; From and To are the first
// and last of them (YYYY-MM-DD, "" for no end). Field, one of Layer's, divides
// the count by its values too.
type StatsQuery struct {
	Zone         *time.Location
	From, To     string
	Layer, Field string
}

const (
	// MaxStatsValues is how many values of a field are told apart, the most
	// frequent first; the rest are counted together.
	MaxStatsValues = 50
	// MaxStatsText is how much of a long text counts as its value.
	MaxStatsText = 200
)

// StatsCell is one day of one member on one layer. Metres is the length of
// their lines together, nil on layers of no lines. With a field, Value is its
// value (JSON, null for none), or Other is set.
type StatsCell struct {
	Day, Member, Layer string
	Value              json.RawMessage
	Other              bool
	Rows               int
	Metres             *float64
}

// TeamStats are the cells in order of day, member, layer and value.
// Unmeasured counts lines in coordinate systems the server cannot measure in,
// Values the different values of the field asked for.
type TeamStats struct {
	Cells      []StatsCell
	Unmeasured int
	Values     int
}
