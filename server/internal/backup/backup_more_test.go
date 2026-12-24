package backup

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"
)

// failing is a store whose backup always fails after leaving a half file.
type failing struct{}

func (failing) Backup(_ context.Context, dest string) error {
	os.WriteFile(dest, []byte("half"), 0o640)
	return errors.New("disk full")
}

func TestSnapshotTimeReadsTheName(t *testing.T) {
	at, err := SnapshotTime(filepath.Join("x", "geocrew-20261125-013002.db"))
	if err != nil || !at.Equal(time.Date(2026, 11, 25, 1, 30, 2, 0, time.UTC)) {
		t.Fatalf("got %v %v", at, err)
	}
	if _, err := SnapshotTime("geocrew-notes.db"); err == nil {
		t.Fatal("a name that is not a time must be an error")
	}
}

func TestOnceFailedBackupLeavesNoSnapshot(t *testing.T) {
	o := Options{Dir: t.TempDir(), Keep: 1}
	if _, err := Once(context.Background(), failing{}, o); err == nil {
		t.Fatal("want the store's error")
	}
	entries, _ := os.ReadDir(o.Dir)
	if len(entries) != 0 {
		t.Fatalf("half snapshot left behind: %v", entries)
	}
}

func TestPruneKeepsAtLeastOne(t *testing.T) {
	dir := t.TempDir()
	for _, n := range []string{"geocrew-20261125-010000.db", "geocrew-20261125-020000.db"} {
		write(t, filepath.Join(dir, n), "db")
	}
	if err := prune(dir, 0); err != nil {
		t.Fatal(err)
	}
	snaps, _ := Snapshots(dir)
	if len(snaps) != 1 || filepath.Base(snaps[0]) != "geocrew-20261125-020000.db" {
		t.Fatalf("kept %v", snaps)
	}
}

func TestMirrorSkipsSameSizeAndMissingSource(t *testing.T) {
	dst := t.TempDir()
	if err := Mirror(filepath.Join(t.TempDir(), "none"), dst); err != nil {
		t.Fatalf("missing source: %v", err)
	}
	src := t.TempDir()
	write(t, filepath.Join(src, "ab", "abcd"), "new!")
	write(t, filepath.Join(dst, "ab", "abcd"), "old!")
	write(t, filepath.Join(src, "ab", "abce"), "longer")
	write(t, filepath.Join(dst, "ab", "abce"), "short")
	if err := Mirror(src, dst); err != nil {
		t.Fatal(err)
	}
	if b, _ := os.ReadFile(filepath.Join(dst, "ab", "abcd")); string(b) != "old!" {
		t.Fatalf("same size must count as copied, got %q", b)
	}
	if b, _ := os.ReadFile(filepath.Join(dst, "ab", "abce")); string(b) != "longer" {
		t.Fatalf("a different size must be copied again, got %q", b)
	}
	if _, err := os.Stat(filepath.Join(dst, "ab", "abce.partial")); err == nil {
		t.Fatal("temporary copy left behind")
	}
}

func TestRunStopsWhenCancelled(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	done := make(chan struct{})
	go func() {
		Run(ctx, failing{}, Options{Dir: t.TempDir(), Every: time.Hour})
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(5 * time.Second):
		t.Fatal("Run did not return after cancel")
	}
}

func TestMirrorSkipsUploadsInProgress(t *testing.T) {
	src, dst := t.TempDir(), t.TempDir()
	for _, name := range []string{"w1/ab12", "w1/.uploads/u1", "w1/.upload-x"} {
		p := filepath.Join(src, name)
		if err := os.MkdirAll(filepath.Dir(p), 0o750); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte("data"), 0o640); err != nil {
			t.Fatal(err)
		}
	}
	if err := Mirror(src, dst); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(dst, "w1/ab12")); err != nil {
		t.Fatalf("finished file not copied: %v", err)
	}
	for _, name := range []string{"w1/.uploads", "w1/.upload-x"} {
		if _, err := os.Stat(filepath.Join(dst, name)); !os.IsNotExist(err) {
			t.Fatalf("%s copied into the backup (err %v)", name, err)
		}
	}
}

// A server that lost its key makes another; the one the phones know must not go with it.
func TestKeysOfBeforeAreKept(t *testing.T) {
	keys, dir := t.TempDir(), t.TempDir()
	put := func(key string) {
		t.Helper()
		if err := os.WriteFile(filepath.Join(keys, "key.pem"), []byte(key), 0o600); err != nil {
			t.Fatal(err)
		}
		if ok, err := copyKeys(keys, filepath.Join(dir, "tls")); err != nil || !ok {
			t.Fatal(ok, err)
		}
	}
	put("first")
	put("first")
	put("second")
	kept, _ := filepath.Glob(filepath.Join(dir, "tls-until-*", "key.pem"))
	if len(kept) != 1 {
		t.Fatalf("kept: %v", kept)
	}
	if b, _ := os.ReadFile(kept[0]); string(b) != "first" {
		t.Fatalf("kept %q", b)
	}
	if b, _ := os.ReadFile(filepath.Join(dir, "tls", "key.pem")); string(b) != "second" {
		t.Fatalf("now %q", b)
	}
}
