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
	if _, err := run(t, db, "role", ws.ID, "", "readonly"); err == nil || !strings.Contains(err.Error(), "多个成员") {
		t.Fatalf("a prefix that fits two members: %v", err)
	}
	if _, err := run(t, db, "role", ws.ID, "zzzz", "readonly"); err == nil || !strings.Contains(err.Error(), "没有成员") {
		t.Fatalf("no such member: %v", err)
	}
	if _, err := run(t, db, "revoke", ws.ID, m.ID); err != nil {
		t.Fatal(err)
	}
	// A removed member is no longer found, so the leader alone fits "".
	if _, err := run(t, db, "role", ws.ID, m.ID, "member"); err == nil {
		t.Fatal("a removed member must not be found")
	}
	if _, err := run(t, db, "role", ws.ID, "", "leader"); err != nil {
		t.Fatalf("only %s is left: %v", leader.ID, err)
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
