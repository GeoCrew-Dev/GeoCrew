package sqldb

import "context"

// AheadBy is how far the numbers of a restored database go on: more changes
// than any team makes between a backup and the day it is needed.
const AheadBy = 10_000_000

// Ahead are the counters, by table, that must never give a number twice.
// Access versions are among them, so that every phone reads its rights again.
var Ahead = map[string][]string{
	"workspaces":    {"last_seq", "settings_version", "comment_seq"},
	"v1_workspaces": {"last_seq", "last_message_seq", "last_task_seq", "last_review_seq"},
	"v1_members":    {"access_version"},
}

// SkipAhead goes on counting far beyond what a database brought back from a
// backup knows of. Phones hold the numbers the lost database gave out after
// that backup; given out again, new changes would pass for ones the phones
// have seen: they would not fetch them, and would write over them unasked.
func (d *DB) SkipAhead(ctx context.Context) error {
	tx, err := d.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for table, columns := range Ahead {
		for _, c := range columns {
			if _, err := tx.ExecContext(ctx, `UPDATE `+table+` SET `+c+` = `+c+` + ?`, AheadBy); err != nil {
				return err
			}
		}
	}
	return tx.Commit()
}

// SkipAhead is [DB.SkipAhead].
func (v *V1) SkipAhead(ctx context.Context) error { return v.d.SkipAhead(ctx) }
