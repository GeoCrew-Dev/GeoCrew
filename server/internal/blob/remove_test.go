package blob

import (
	"errors"
	"os"
	"strings"
	"testing"
)

func TestRemoveAndRemoveWorkspace(t *testing.T) {
	d := &Disk{Root: t.TempDir()}
	for _, body := range []string{"a", "b"} {
		if _, err := d.Put("ab12", sum(body), strings.NewReader(body)); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := d.Put("cd34", sum("c"), strings.NewReader("c")); err != nil {
		t.Fatal(err)
	}
	if err := d.Remove("ab12", sum("a")); err != nil {
		t.Fatal(err)
	}
	if err := d.Remove("ab12", sum("a")); err != nil {
		t.Fatalf("already gone is not an error: %v", err)
	}
	if _, err := d.Open("ab12", sum("a")); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("removed file still opens: %v", err)
	}
	if err := d.Remove("../x", sum("b")); !errors.Is(err, ErrBadHash) {
		t.Fatalf("traversal: %v", err)
	}
	if err := d.Remove("ab12", "nothash"); !errors.Is(err, ErrBadHash) {
		t.Fatalf("bad hash: %v", err)
	}

	if err := d.RemoveWorkspace("ab12"); err != nil {
		t.Fatal(err)
	}
	if got, err := d.List("ab12"); err != nil || len(got) != 0 {
		t.Fatalf("workspace files left: %v %v", got, err)
	}
	if got, _ := d.List("cd34"); len(got) != 1 {
		t.Fatalf("another workspace's files must stay: %v", got)
	}
	if err := d.RemoveWorkspace("ef56"); err != nil {
		t.Fatalf("a workspace with no files is not an error: %v", err)
	}
	if err := d.RemoveWorkspace("../"); !errors.Is(err, ErrBadHash) {
		t.Fatalf("traversal: %v", err)
	}
}

func TestDiscardAndOpenRefuseBadNames(t *testing.T) {
	d := &Disk{Root: t.TempDir()}
	if err := d.Discard("ab12", "u_01"); err != nil {
		t.Fatalf("nothing to discard is not an error: %v", err)
	}
	if err := d.Discard("ab12", "../u_01"); !errors.Is(err, ErrBadHash) {
		t.Fatalf("bad upload id: %v", err)
	}
	if _, err := d.Open("../ab", sum("a")); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("bad workspace id: %v", err)
	}
}
