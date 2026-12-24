package v1test

import (
	"context"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// skipAhead: a store brought back from a backup counts on far from where any
// phone can be (sqldb.DB.SkipAhead): changes, tasks, messages and rights.
func skipAhead(t *testing.T, open Opener) {
	ctx := context.Background()
	tm := newTeam(t, open(t, clock()))
	s, l, a := tm.s, tm.lead.Member.ID, tm.a.Member.ID
	t0 := time.Date(2026, 12, 24, 7, 0, 0, 0, time.UTC)
	if _, err := s.CreateLayer(ctx, tm.ws, l, geoPoints()); err != nil {
		t.Fatal(err)
	}
	const phoneAt = 5000 // where a phone was when the server was lost
	version := func() int64 {
		ms, err := s.Members(ctx, tm.ws)
		if err != nil {
			t.Fatal(err)
		}
		for _, m := range ms {
			if m.ID == a {
				return int64(m.AccessVersion)
			}
		}
		t.Fatal("not a member")
		return 0
	}
	before := version()
	if err := s.(interface{ SkipAhead(context.Context) error }).SkipAhead(ctx); err != nil {
		t.Fatal(err)
	}
	if r := pushOne(t, s, tm.ws, a, t0, v1.Change{ID: uuid(700), Layer: layerA, Row: uuid(701), Set: map[string]merge.Edit{"f1": edit(`"v"`, t0)}}); r.Status != v1.Applied || r.Seq <= phoneAt {
		t.Fatalf("push: %+v", r)
	}
	got, err := s.Pull(ctx, tm.ws, l, phoneAt, 100, nil)
	if err != nil || len(got.Rows) != 1 {
		t.Fatalf("a phone ahead of the backup misses the row: %+v %v", got, err)
	}
	task, _, err := s.CreateTask(ctx, tm.ws, l, v1.TaskInput{ID: "t1", Text: "x", Assignees: []string{a}, Geometry: []byte(`{"type":"Point","coordinates":[108,34]}`)})
	if err != nil || task.Seq <= phoneAt {
		t.Fatalf("task: %+v %v", task, err)
	}
	if version() <= before+100 {
		t.Fatalf("rights are read again: %d, then %d", before, version())
	}
}
