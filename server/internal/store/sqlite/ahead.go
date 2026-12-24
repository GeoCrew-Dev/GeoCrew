package sqlite

import (
	"context"
	"database/sql"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store/sqldb"
)

// SkipAhead does what [DB.SkipAhead] does to the database at path as it is,
// without bringing it up to date: an update that failed puts the database
// back, and the program before it, which knows no newer tables.
func SkipAhead(ctx context.Context, path string) error {
	db, err := sql.Open("sqlite", "file:"+path+"?_pragma=busy_timeout(5000)")
	if err != nil {
		return err
	}
	defer db.Close()
	db.SetMaxOpenConns(1)
	tx, err := db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for table, columns := range sqldb.Ahead {
		for _, c := range columns {
			var there int
			if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM pragma_table_info(?) WHERE name = ?`, table, c).Scan(&there); err != nil {
				return err
			}
			if there == 0 {
				continue
			}
			if _, err := tx.ExecContext(ctx, `UPDATE `+table+` SET `+c+` = `+c+` + ?`, sqldb.AheadBy); err != nil {
				return err
			}
		}
	}
	return tx.Commit()
}
