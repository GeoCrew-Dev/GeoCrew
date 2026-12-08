package update

import (
	"os"
	"path/filepath"
	"sort"
	"testing"
)

// Snapshots are kept by when they were taken, not by version: a downgrade
// test to an older version must not throw away the newest copy.
func TestPruneSnapshotsKeepsTheNewest(t *testing.T) {
	dir := t.TempDir()
	for _, n := range []string{
		"before-0.9.0-20261120-080000.db",
		"before-0.10.0-20261121-080000.db",
		"before-0.2.0-20261123-080000.db",
		"before-0.3.0-20261122-080000.db",
		"notes.db",
	} {
		if err := os.WriteFile(filepath.Join(dir, n), []byte("x"), 0o640); err != nil {
			t.Fatal(err)
		}
	}
	pruneSnapshots(dir, 2)
	entries, _ := os.ReadDir(dir)
	var left []string
	for _, e := range entries {
		left = append(left, e.Name())
	}
	sort.Strings(left)
	want := []string{"before-0.2.0-20261123-080000.db", "before-0.3.0-20261122-080000.db", "notes.db"}
	if len(left) != len(want) {
		t.Fatalf("left %v", left)
	}
	for i := range want {
		if left[i] != want[i] {
			t.Fatalf("left %v", left)
		}
	}
	pruneSnapshots(filepath.Join(dir, "none"), 1) // a missing folder is fine
}

func TestCopyFileReplacesTheDatabaseAndItsLog(t *testing.T) {
	dir := t.TempDir()
	src, db := filepath.Join(dir, "snap.db"), filepath.Join(dir, "geocrew.db")
	for p, body := range map[string]string{src: "snapshot", db: "current", db + "-wal": "log", db + "-shm": "shm"} {
		if err := os.WriteFile(p, []byte(body), 0o640); err != nil {
			t.Fatal(err)
		}
	}
	if err := CopyFile(src, db); err != nil {
		t.Fatal(err)
	}
	if b, _ := os.ReadFile(db); string(b) != "snapshot" {
		t.Fatalf("got %q", b)
	}
	for _, s := range []string{"-wal", "-shm", ".restore"} {
		if _, err := os.Stat(db + s); err == nil {
			t.Fatalf("%s left behind", s)
		}
	}
	if b, _ := os.ReadFile(src); string(b) != "snapshot" {
		t.Fatal("the source must stay")
	}
	if err := CopyFile(filepath.Join(dir, "none.db"), db); err == nil {
		t.Fatal("a missing source must be an error")
	}
	if b, _ := os.ReadFile(db); string(b) != "snapshot" {
		t.Fatal("a failed copy must leave the database alone")
	}
}

func TestRestorePreviousNeedsAFinishedUpdateAndTheOldProgram(t *testing.T) {
	data := t.TempDir()
	if _, err := RestorePrevious(data, State{Status: StatusRolledBack}); err == nil {
		t.Fatal("nothing finished to go back from")
	}
	st := State{Status: StatusDone, Binary: filepath.Join(data, "geocrew-server"), Previous: filepath.Join(data, "geocrew-server.prev")}
	os.WriteFile(st.Binary, []byte("new"), 0o750)
	if _, err := RestorePrevious(data, st); err == nil {
		t.Fatal("the old program is gone")
	}
	if b, _ := os.ReadFile(st.Binary); string(b) != "new" {
		t.Fatal("a refused restore must leave the program alone")
	}
}

func TestStamp(t *testing.T) {
	if got := stamp("before-0.3.0-20261125-010203.db"); got != "20261125-010203" {
		t.Fatalf("got %q", got)
	}
	if got := stamp("x.db"); got != "x" {
		t.Fatalf("short names sort as they are: %q", got)
	}
}
