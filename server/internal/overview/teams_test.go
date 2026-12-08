package overview

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/blob"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store/sqlite"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// The teams phones make now (protocol v1) are counted beside the old
// workspaces, so the console does not show an empty server.
func TestBuildCountsTeams(t *testing.T) {
	ctx := context.Background()
	db, err := sqlite.Open(filepath.Join(t.TempDir(), "geocrew.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	s := db.V1()
	lead, err := s.CreateWorkspace(ctx, "北山填图", "老王", "S24", "")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := s.Join(ctx, lead.Workspace.InviteCode, "小李", "Mate"); err != nil {
		t.Fatal(err)
	}
	layer := "00000000-0000-4000-8000-0000000000a1"
	if _, err := s.CreateLayer(ctx, lead.Workspace.ID, lead.Member.ID, v1.LayerInput{
		ID: layer, Name: "地质点", GeometryType: "Point", CRS: "EPSG:4490",
		Fields: []v1.FieldDef{{ID: "f1", Name: "岩性", Type: "string"}},
	}); err != nil {
		t.Fatal(err)
	}
	at := time.Now().UTC().Add(-time.Minute)
	seqs := map[string]int64{} // each row's last seq, for the next change's base
	push := func(c v1.Change) {
		t.Helper()
		c.BaseSeq = seqs[c.Row]
		res, _, err := s.Push(ctx, lead.Workspace.ID, lead.Member.ID, at, []v1.Change{c})
		if err != nil || res[0].Status != v1.Applied {
			t.Fatalf("push %s: %v %+v", c.ID, err, res)
		}
		seqs[c.Row] = res[0].Seq
	}
	b1, b2, b3 := "00000000-0000-4000-8000-0000000000b1", "00000000-0000-4000-8000-0000000000b2", "00000000-0000-4000-8000-0000000000b3"
	for i, id := range []string{b1, b2, b3} {
		push(v1.Change{ID: "00000000-0000-4000-8000-0000000000c" + string(rune('1'+i)), Layer: layer, Row: id,
			Set: map[string]merge.Edit{"f1": {Value: []byte(`"灰岩"`), EditedAt: at}}})
	}
	// Records are the rows not deleted, a restored one among them; attachments are not records.
	for i, id := range []string{"00000000-0000-4000-8000-0000000000a2", "00000000-0000-4000-8000-0000000000a3"} {
		push(v1.Change{ID: "00000000-0000-4000-8000-0000000000d" + string(rune('1'+i)), Layer: v1.TableAttachments, Row: id,
			Set: map[string]merge.Edit{"target_layer": {Value: []byte(`"` + layer + `"`), EditedAt: at}, "target_row": {Value: []byte(`"` + b1 + `"`), EditedAt: at},
				"file": {Value: []byte(`"` + sha("photo") + `"`), EditedAt: at}, "type": {Value: []byte(`"image/jpeg"`), EditedAt: at}, "size": {Value: []byte(`5`), EditedAt: at}}})
	}
	push(v1.Change{ID: "00000000-0000-4000-8000-0000000000e1", Layer: layer, Row: b2, Delete: &merge.Edit{Value: []byte(`true`), EditedAt: at.Add(time.Second)}})
	push(v1.Change{ID: "00000000-0000-4000-8000-0000000000e2", Layer: layer, Row: b2, Delete: &merge.Edit{Value: []byte(`false`), EditedAt: at.Add(2 * time.Second)}})
	push(v1.Change{ID: "00000000-0000-4000-8000-0000000000e3", Layer: layer, Row: b3, Delete: &merge.Edit{Value: []byte(`true`), EditedAt: at.Add(time.Second)}})
	files := &blob.Disk{Root: t.TempDir()}
	if _, err := files.Put(lead.Workspace.ID, sha("photo"), strings.NewReader("photo")); err != nil {
		t.Fatal(err)
	}

	o, err := Build(ctx, db, Options{Files: files, Teams: s.Summaries})
	if err != nil {
		t.Fatal(err)
	}
	if len(o.Workspaces) != 1 {
		t.Fatalf("workspaces %+v", o.Workspaces)
	}
	w := o.Workspaces[0]
	if w.Legacy || w.Name != "北山填图" || w.Members != 2 || w.Records != 2 || w.Files != 1 ||
		len(w.Leaders) != 1 || w.Leaders[0] != "老王" || w.Changes == 0 {
		t.Fatalf("team row %+v", w)
	}
	if o.Members != 2 || o.Records != 2 || o.FileBytes != 5 {
		t.Fatalf("totals %+v", o)
	}
	if o, err := Build(ctx, db, Options{}); err != nil || len(o.Workspaces) != 0 {
		t.Fatalf("without Teams the teams are left out: %v %+v", err, o.Workspaces)
	}
}

func sha(s string) string {
	sum := sha256.Sum256([]byte(s))
	return hex.EncodeToString(sum[:])
}
