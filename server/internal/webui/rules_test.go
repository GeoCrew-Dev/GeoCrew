package webui

import (
	"database/sql"
	"encoding/json"
	"os"
	"slices"
	"strings"
	"testing"

	_ "modernc.org/sqlite"
)

// The answers of protocol/testdata/styles/rules.json, which the console works out by itself (web/src/sql.js), are
// SQLite's: asked here, as the phone asks it for a layer drawn by rules.
func TestSharedStyleRulesAreWhatSQLiteSays(t *testing.T) {
	raw, err := os.ReadFile("../../../protocol/testdata/styles/rules.json")
	if err != nil {
		t.Fatal(err)
	}
	var shared struct {
		Fields []struct{ ID, Name, Type string }
		Rows   []map[string]any
		Cases  []struct {
			Where string
			Meets []int
		}
		Unusable []string
	}
	dec := json.NewDecoder(strings.NewReader(string(raw)))
	dec.UseNumber()
	if err := dec.Decode(&shared); err != nil {
		t.Fatal(err)
	}
	db, err := sql.Open("sqlite", ":memory:")
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	db.SetMaxOpenConns(1)
	columns := map[string]string{"string": "TEXT", "real": "DOUBLE", "integer": "INTEGER", "boolean": "BOOLEAN", "date": "DATE"}
	create := "CREATE TABLE t (place INTEGER"
	for _, f := range shared.Fields {
		create += `, "` + strings.ReplaceAll(f.Name, `"`, `""`) + `" ` + columns[f.Type]
	}
	if _, err := db.Exec(create + ")"); err != nil {
		t.Fatal(err)
	}
	for i, row := range shared.Rows {
		values := []any{i}
		for _, f := range shared.Fields {
			v := row[f.ID]
			if n, ok := v.(json.Number); ok {
				if whole, err := n.Int64(); err == nil {
					v = whole
				} else if v, err = n.Float64(); err != nil {
					t.Fatal(err)
				}
			}
			values = append(values, v)
		}
		if _, err := db.Exec("INSERT INTO t VALUES (?"+strings.Repeat(", ?", len(shared.Fields))+")", values...); err != nil {
			t.Fatal(err)
		}
	}
	ask := func(where string) ([]int, error) {
		rows, err := db.Query("SELECT place FROM t WHERE (" + where + "\n) ORDER BY place")
		if err != nil {
			return nil, err
		}
		defer rows.Close()
		got := []int{}
		for rows.Next() {
			var i int
			if err := rows.Scan(&i); err != nil {
				return nil, err
			}
			got = append(got, i)
		}
		return got, rows.Err()
	}
	if len(shared.Cases) < 100 {
		t.Fatalf("only %d cases", len(shared.Cases))
	}
	for _, c := range shared.Cases {
		got, err := ask(c.Where)
		if err != nil || !slices.Equal(got, c.Meets) {
			t.Errorf("%s: SQLite says %v (%v), the file %v", c.Where, got, err, c.Meets)
		}
	}
}
