package v1test

import (
	"context"
	"errors"
	"strings"
	"testing"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// The team's AI model service (protocol 13): the leader sets it, the key stays, quotas per member, use per month.
func teamAI(t *testing.T, open Opener) {
	ctx := context.Background()
	tm := newTeam(t, open(t, clock()))
	s, l, a, b := tm.s, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID

	got, err := s.AISettings(ctx, tm.ws)
	if err != nil || got.Enabled || got.MaxTokens != v1.DefaultAIMaxTokens || got.QuotaOf(a) != nil {
		t.Fatalf("nothing set yet: %v %+v", err, got)
	}
	key := "sk-team"
	limit := int64(50000)
	set := v1.AISettingsUpdate{Enabled: true, BaseURL: "https://models.example/v1", Model: "m1", Key: &key, MonthlyTokens: &limit}
	if _, err := s.SetAISettings(ctx, tm.ws, a, set); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a member sets it: %v", err)
	}
	for _, bad := range []v1.AISettingsUpdate{
		{Enabled: true, BaseURL: set.BaseURL, Model: "", Key: &key},
		{Enabled: true, BaseURL: set.BaseURL, Model: "m1"},
		{Enabled: false, BaseURL: set.BaseURL, Model: "m1", MaxTokens: v1.MaxAIMaxTokens + 1},
	} {
		if _, err := s.SetAISettings(ctx, tm.ws, l, bad); !errors.Is(err, store.ErrInvalid) {
			t.Fatalf("bad settings %+v: %v", bad, err)
		}
	}
	if got, err = s.SetAISettings(ctx, tm.ws, l, set); err != nil || !got.Enabled || got.Key != key || *got.QuotaOf(b) != limit {
		t.Fatalf("set: %v %+v", err, got)
	}
	// Left out, the key stays; empty, it goes (and with it being on).
	set.Key, set.Model = nil, "m2"
	if got, err = s.SetAISettings(ctx, tm.ws, l, set); err != nil || got.Key != key || got.Model != "m2" {
		t.Fatalf("keep the key: %v %+v", err, got)
	}
	empty := ""
	set.Key, set.Enabled = &empty, false
	if got, err = s.SetAISettings(ctx, tm.ws, l, set); err != nil || got.Key != "" {
		t.Fatalf("clear the key: %v %+v", err, got)
	}
	log, err := s.Audit(ctx, tm.ws, l, 0, 0)
	if err != nil || log[0].Action != v1.AuditAISettings {
		t.Fatalf("audit: %v %+v", err, log)
	}
	for _, e := range log {
		if strings.Contains(string(e.Detail), key) {
			t.Fatalf("the key in the log: %s", e.Detail)
		}
	}

	// A member's own quota replaces the team's; nil gives it back.
	zero := int64(0)
	if err := s.SetAIQuota(ctx, tm.ws, a, b, &zero); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a member sets quotas: %v", err)
	}
	if err := s.SetAIQuota(ctx, tm.ws, l, "nobody", &zero); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("no such member: %v", err)
	}
	if err := s.SetAIQuota(ctx, tm.ws, l, b, &zero); err != nil {
		t.Fatal(err)
	}
	got, _ = s.AISettings(ctx, tm.ws)
	if *got.QuotaOf(b) != 0 || *got.QuotaOf(a) != limit {
		t.Fatalf("quotas: %+v", got.Quotas)
	}
	if err := s.SetAIQuota(ctx, tm.ws, l, b, nil); err != nil {
		t.Fatal(err)
	}
	if got, _ = s.AISettings(ctx, tm.ws); *got.QuotaOf(b) != limit {
		t.Fatalf("back to the team's: %+v", got.Quotas)
	}

	// Use, per member and month.
	for _, tokens := range []int64{100, 250} {
		if err := s.AddAIUse(ctx, tm.ws, a, "2026-11", tokens); err != nil {
			t.Fatal(err)
		}
	}
	if err := s.AddAIUse(ctx, tm.ws, a, "2026-12", 7); err != nil {
		t.Fatal(err)
	}
	use, err := s.AIUsage(ctx, tm.ws, "2026-11")
	if err != nil || len(use) != 1 || use[0] != (v1.AIUse{Member: a, Requests: 2, Tokens: 350}) {
		t.Fatalf("usage: %v %+v", err, use)
	}
}
