package v1test

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"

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

// The leader's record of what members ask (protocol 13.3): off by default,
// the leader alone turns it on, it keeps what is asked while on, for its days.
func aiLogs(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, l, a, b := tm.s, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID

	got, _ := s.AISettings(ctx, tm.ws)
	if got.LogEnabled || got.LogDays != v1.DefaultAILogDays || got.LogSince != nil {
		t.Fatalf("off at first: %+v", got)
	}
	if kept, err := s.AddAILog(ctx, tm.ws, a, []byte(`{"q":0}`), []byte(`{}`)); err != nil || kept {
		t.Fatalf("kept while off: %v %v", kept, err)
	}
	if _, _, err := s.SetAILogging(ctx, tm.ws, a, true, 0); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a member turns it on: %v", err)
	}
	for _, days := range []int{-1, v1.MaxAILogDays + 1} {
		if _, _, err := s.SetAILogging(ctx, tm.ws, l, true, days); !errors.Is(err, store.ErrInvalid) {
			t.Fatalf("days %d: %v", days, err)
		}
	}
	// On before any service is set: the setting holds, the service stays off.
	got, changed, err := s.SetAILogging(ctx, tm.ws, l, true, 0)
	if err != nil || !changed || !got.LogEnabled || got.LogDays != v1.DefaultAILogDays || got.LogSince == nil || got.Enabled {
		t.Fatalf("on: %v %v %+v", err, changed, got)
	}
	since := *got.LogSince
	if _, changed, err = s.SetAILogging(ctx, tm.ws, l, true, v1.DefaultAILogDays); err != nil || changed {
		t.Fatalf("the same again: %v %v", err, changed)
	}
	if got, changed, err = s.SetAILogging(ctx, tm.ws, l, true, 2); err != nil || !changed || got.LogDays != 2 || !got.LogSince.Equal(since) {
		t.Fatalf("days changed, since kept: %v %v %+v", err, changed, got)
	}
	// Setting the service keeps the record as it is.
	key := "sk"
	if got, err = s.SetAISettings(ctx, tm.ws, l, v1.AISettingsUpdate{Enabled: true, BaseURL: "https://m.example/v1", Model: "m", Key: &key}); err != nil || !got.LogEnabled || got.LogDays != 2 {
		t.Fatalf("service set: %v %+v", err, got)
	}

	var ids []string
	for i, m := range []string{a, b, a} {
		kept, err := s.AddAILog(ctx, tm.ws, m, []byte(fmt.Sprintf(`{"q":%d}`, i)), []byte(`{"a":1}`))
		if err != nil || !kept {
			t.Fatalf("keep %d: %v %v", i, kept, err)
		}
	}
	all, err := s.AILogs(ctx, tm.ws, "", "", v1.DefaultAILogPage)
	if err != nil || len(all) != 3 || string(all[0].Request) != `{"q":2}` || all[0].Member != a || string(all[2].Reply) != `{"a":1}` {
		t.Fatalf("all, newest first: %v %+v", err, all)
	}
	for _, e := range all {
		ids = append(ids, e.ID)
	}
	if page, err := s.AILogs(ctx, tm.ws, "", ids[0], 1); err != nil || len(page) != 1 || page[0].ID != ids[1] {
		t.Fatalf("next page: %v %+v", err, page)
	}
	if mine, err := s.AILogs(ctx, tm.ws, a, "", 10); err != nil || len(mine) != 2 {
		t.Fatalf("one member's: %v %+v", err, mine)
	}
	if none, err := s.AILogs(ctx, tm.ws, "", "gone", 10); err != nil || len(none) != 0 {
		t.Fatalf("after an entry that is gone: %v %+v", err, none)
	}
	if _, err := s.AILogs(ctx, tm.ws, "", "", v1.MaxAILogPage+1); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("too many a page: %v", err)
	}

	// Older than its days, it goes.
	c.Advance(36 * time.Hour)
	if kept, _ := s.AddAILog(ctx, tm.ws, b, []byte(`{"q":3}`), []byte(`{}`)); !kept {
		t.Fatal("keep a later one")
	}
	n, err := s.PruneAILogs(ctx, c.Now().Add(24*time.Hour))
	if err != nil || n != 3 {
		t.Fatalf("prune: %d %v", n, err)
	}
	if left, _ := s.AILogs(ctx, tm.ws, "", "", 10); len(left) != 1 || string(left[0].Request) != `{"q":3}` {
		t.Fatalf("left: %+v", left)
	}

	// Off, it is all deleted and nothing more is kept; audited each time.
	if got, changed, err = s.SetAILogging(ctx, tm.ws, l, false, 2); err != nil || !changed || got.LogEnabled || got.LogSince != nil {
		t.Fatalf("off: %v %v %+v", err, changed, got)
	}
	if left, _ := s.AILogs(ctx, tm.ws, "", "", 10); len(left) != 0 {
		t.Fatalf("kept after off: %+v", left)
	}
	if kept, _ := s.AddAILog(ctx, tm.ws, a, []byte(`{}`), []byte(`{}`)); kept {
		t.Fatal("kept while off")
	}
	if got, _, _ = s.SetAILogging(ctx, tm.ws, l, true, 0); got.LogDays != 2 {
		t.Fatalf("days kept across off: %+v", got)
	}
	s.SetAILogging(ctx, tm.ws, l, false, 0)
	log, _ := s.Audit(ctx, tm.ws, l, 0, 0)
	n = 0
	for _, e := range log {
		if e.Action == v1.AuditAILogging {
			n++
		}
	}
	if n != 5 { // on, days, off, on again, off again
		t.Fatalf("audited %d times: %+v", n, log)
	}
	yes := true
	if _, err := s.UpdateWorkspace(ctx, tm.ws, l, v1.WorkspaceUpdate{Archived: &yes}); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.SetAILogging(ctx, tm.ws, l, true, 0); !errors.Is(err, store.ErrArchived) {
		t.Fatalf("archived: %v", err)
	}
}
