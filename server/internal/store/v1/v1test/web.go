package v1test

import (
	"context"
	"errors"
	"testing"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// A phone approving a browser's login adds a device for its own member (protocol 12.1).
func addDevice(t *testing.T, open Opener) {
	ctx := context.Background()
	tm := newTeam(t, open(t, clock()))
	s, a := tm.s, tm.a.Member.ID
	if _, err := s.AddDevice(ctx, tm.ws, a, " "); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("no name: %v", err)
	}
	if _, err := s.AddDevice(ctx, tm.ws, "nobody", "Chrome"); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("not a member: %v", err)
	}
	j, err := s.AddDevice(ctx, tm.ws, a, "Windows · Chrome")
	if err != nil || j.Member.ID != a || j.Device.Name != "Windows · Chrome" || j.Token == "" {
		t.Fatalf("add: %v %+v", err, j)
	}
	m, d, err := s.Authenticate(ctx, tm.ws, j.Token)
	if err != nil || m.ID != a || d.ID != j.Device.ID {
		t.Fatalf("the browser signs in as a: %v %+v %+v", err, m, d)
	}
	if !tm.works(t, tm.a.Token) {
		t.Fatal("the phone's own token still works")
	}
	devs, err := s.Devices(ctx, tm.ws, a, a)
	if err != nil || len(devs) != 2 {
		t.Fatalf("devices: %v %+v", err, devs)
	}
	log, err := s.Audit(ctx, tm.ws, tm.lead.Member.ID, 0, 0)
	if err != nil || len(log) == 0 || log[0].Action != v1.AuditWebLogin || log[0].Target != j.Device.ID {
		t.Fatalf("audit: %v %+v", err, log)
	}
	if err := s.RevokeDevice(ctx, tm.ws, a, j.Device.ID); err != nil {
		t.Fatal(err)
	}
	if tm.works(t, j.Token) {
		t.Fatal("a revoked browser still signs in")
	}
}
