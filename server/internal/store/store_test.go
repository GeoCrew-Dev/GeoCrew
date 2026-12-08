package store

import (
	"reflect"
	"testing"
	"time"
)

func TestRoles(t *testing.T) {
	for _, c := range []struct {
		r            Role
		valid, write bool
	}{
		{RoleLeader, true, true},
		{RoleMember, true, true},
		{RoleReadonly, true, false},
		{"admin", false, false},
		{"", false, false},
	} {
		if c.r.Valid() != c.valid || c.r.CanWrite() != c.write {
			t.Errorf("%q: valid %v write %v", c.r, c.r.Valid(), c.r.CanWrite())
		}
	}
}

// The v0 rule: higher version wins, then later updated_at, then the larger
// updated_by, so every server and phone picks the same winner.
func TestNewerAndSameRevision(t *testing.T) {
	at := time.Date(2026, 12, 1, 9, 0, 0, 0, time.UTC)
	cur := Feature{Version: 3, UpdatedAt: at, UpdatedBy: "m2"}
	for _, c := range []struct {
		name  string
		f     Feature
		newer bool
	}{
		{"higher version wins even if older", Feature{Version: 4, UpdatedAt: at.Add(-time.Hour), UpdatedBy: "m1"}, true},
		{"lower version loses even if later", Feature{Version: 2, UpdatedAt: at.Add(time.Hour), UpdatedBy: "m9"}, false},
		{"same version, later time wins", Feature{Version: 3, UpdatedAt: at.Add(time.Second), UpdatedBy: "m1"}, true},
		{"same version, earlier time loses", Feature{Version: 3, UpdatedAt: at.Add(-time.Second), UpdatedBy: "m9"}, false},
		{"tie broken by larger member id", Feature{Version: 3, UpdatedAt: at, UpdatedBy: "m3"}, true},
		{"smaller member id loses", Feature{Version: 3, UpdatedAt: at, UpdatedBy: "m1"}, false},
		{"the same revision is not newer", cur, false},
	} {
		if got := c.f.Newer(cur); got != c.newer {
			t.Errorf("%s: newer %v", c.name, got)
		}
	}
	if !(Feature{Version: 3, UpdatedAt: at.In(time.FixedZone("CST", 8*3600)), UpdatedBy: "m2"}).SameRevision(cur) {
		t.Error("the same instant in another zone is the same revision")
	}
	if (Feature{Version: 3, UpdatedAt: at, UpdatedBy: "m1"}).SameRevision(cur) {
		t.Error("another member is another revision")
	}
}

func TestPushOptions(t *testing.T) {
	if c := NewPushConfig(nil); c.LockedProps != nil {
		t.Fatalf("no options lock nothing: %v", c.LockedProps)
	}
	c := NewPushConfig([]PushOption{LockProps("review"), LockProps("a", "b")})
	if !reflect.DeepEqual(c.LockedProps, []string{"review", "a", "b"}) {
		t.Fatalf("locked %v", c.LockedProps)
	}
}
