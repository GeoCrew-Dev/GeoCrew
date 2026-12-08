package sqlite

import (
	"context"
	"database/sql"
	"path/filepath"
	"testing"
)

// Every table the migrations make is copied, so a move to PostgreSQL loses
// nothing; a table added later without being listed fails here.
func TestCopyToCoversEveryTable(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "src.db")
	src, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer src.Close()
	j, err := src.V1().CreateWorkspace(ctx, "北山", "老王", "phone", "")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := src.V1().Channels(ctx, j.Workspace.ID, j.Member.ID); err != nil {
		t.Fatal(err)
	}
	dst := open(t)
	counts, err := src.CopyTo(ctx, dst)
	if err != nil {
		t.Fatal(err)
	}
	if counts["v1_channels"] != 1 {
		t.Fatalf("the lobby was not copied: %v", counts)
	}

	raw, err := sql.Open("sqlite", "file:"+path)
	if err != nil {
		t.Fatal(err)
	}
	defer raw.Close()
	rows, err := raw.QueryContext(ctx, `SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'`)
	if err != nil {
		t.Fatal(err)
	}
	defer rows.Close()
	n := 0
	for rows.Next() {
		var name string
		if err := rows.Scan(&name); err != nil {
			t.Fatal(err)
		}
		n++
		if _, ok := counts[name]; !ok {
			t.Errorf("table %s is not copied", name)
		}
	}
	if n == 0 {
		t.Fatal("no tables listed")
	}
}
