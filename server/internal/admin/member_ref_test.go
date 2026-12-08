package admin

import (
	"context"
	"strings"
	"testing"
)

func TestMemberReferences(t *testing.T) {
	ctx := context.Background()
	db := open(t)
	ws, leader, _, err := db.CreateWorkspace(ctx, "北山填图", "老王")
	if err != nil {
		t.Fatal(err)
	}
	out, err := run(t, db, "invite", ws.ID)
	if err != nil {
		t.Fatal(err)
	}
	code := strings.Fields(out[strings.LastIndex(out, "：")+len("："):])[0]
	_, m, _, err := db.Join(ctx, code, "小李")
	if err != nil {
		t.Fatal(err)
	}
	// An empty reference fits every ID, so it is refused rather than taken as a prefix.
	if _, err := run(t, db, "role", ws.ID, "", "readonly"); err == nil || !strings.Contains(err.Error(), "成员 ID") {
		t.Fatalf("an empty member reference: %v", err)
	}
	if _, err := run(t, db, "invite", ""); err == nil || !strings.Contains(err.Error(), "工作组 ID") {
		t.Fatalf("an empty workspace reference, with one workspace on the server: %v", err)
	}
	if _, err := run(t, db, "role", ws.ID, "zzzz", "readonly"); err == nil || !strings.Contains(err.Error(), "没有成员") {
		t.Fatalf("no such member: %v", err)
	}
	if _, err := run(t, db, "revoke", ws.ID, m.ID); err != nil {
		t.Fatal(err)
	}
	// A removed member is no longer found.
	if _, err := run(t, db, "role", ws.ID, m.ID, "member"); err == nil {
		t.Fatal("a removed member must not be found")
	}
	// Nor does "" pick the one member left.
	if _, err := run(t, db, "role", ws.ID, "", "leader"); err == nil {
		t.Fatalf("an empty reference must not pick %s, the one member left", leader.ID)
	}
}

func TestSize(t *testing.T) {
	for n, want := range map[int64]string{
		0:       "0 B",
		1023:    "1023 B",
		1024:    "1.0 KB",
		1536:    "1.5 KB",
		5 << 20: "5.0 MB",
		3 << 29: "1.5 GB",
	} {
		if got := size(n); got != want {
			t.Errorf("size(%d) = %q, want %q", n, got, want)
		}
	}
}
