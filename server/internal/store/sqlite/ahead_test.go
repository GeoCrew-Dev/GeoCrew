package sqlite

import (
	"context"
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store/sqldb"
)

// The database of the version before knows none of the newer tables and columns, and stays as it is but for the numbers.
func TestSkipAheadInAnOlderDatabase(t *testing.T) {
	path := filepath.Join(t.TempDir(), "old.db")
	db, err := sql.Open("sqlite", "file:"+path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if _, err := db.Exec(`CREATE TABLE workspaces (id TEXT, last_seq INTEGER NOT NULL DEFAULT 0); INSERT INTO workspaces VALUES ('w', 7); PRAGMA user_version = 1`); err != nil {
		t.Fatal(err)
	}
	if err := SkipAhead(context.Background(), path); err != nil {
		t.Fatal(err)
	}
	var seq, version, tables int
	if err := db.QueryRow(`SELECT last_seq, (SELECT user_version FROM pragma_user_version), (SELECT COUNT(*) FROM sqlite_master) FROM workspaces`).Scan(&seq, &version, &tables); err != nil {
		t.Fatal(err)
	}
	if seq != 7+sqldb.AheadBy || version != 1 || tables != 1 {
		t.Fatalf("%d %d %d", seq, version, tables)
	}
}
