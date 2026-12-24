package api

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store/postgres"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store/sqlite"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// A whole team comes back into signal at once: everyone sends days of work
// and takes everyone else's, and someone new takes the project from the
// start. The sizes are small so that every run checks that nothing is lost;
// GEOCREW_STRESS=200000 (rows there before, for 50 people with 450 changes
// each) measures, and logs how long requests take and the memory in use:
//
//	GEOCREW_STRESS=200000 go test ./internal/api -run TestV1Stress -v -timeout 30m
//
// It runs on SQLite in a file, or on the PostgreSQL that
// GEOCREW_STRESS_POSTGRES names (an empty database: the tables stay in it).
func TestV1Stress(t *testing.T) {
	people, before, fresh, edits := 5, 600, 30, 15
	big, _ := strconv.Atoi(os.Getenv("GEOCREW_STRESS"))
	if big > 0 {
		people, before, fresh, edits = 50, big, 300, 150
	}
	var vs v1.Store
	e := newEnvWith(t, func(s *Server) {
		s.JoinPerMinute = 10000
		if dsn := os.Getenv("GEOCREW_STRESS_POSTGRES"); dsn != "" {
			db, err := postgres.Open(dsn)
			if err != nil {
				t.Fatal(err)
			}
			t.Cleanup(func() { db.Close() })
			s.Store, s.V1 = db, db.V1()
		} else {
			db, err := sqlite.Open(filepath.Join(t.TempDir(), "stress.db"))
			if err != nil {
				t.Fatal(err)
			}
			t.Cleanup(func() { db.Close() })
			s.Store, s.V1 = db, db.V1()
		}
		vs = s.V1
	})

	var lead v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "西山", "nickname": "组长", "device": "a"}, &lead)
	ws := "/api/v1/workspaces/" + lead.Workspace.ID
	team := make([]v1JoinedResp, people)
	for i := range team {
		if st := e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": lead.Workspace.InviteCode, "nickname": fmt.Sprintf("组员%d", i), "device": "b"}, &team[i]); st != http.StatusOK && st != http.StatusCreated {
			t.Fatalf("join %d: %d", i, st)
		}
	}
	const layer = "11111111-1111-4111-8111-111111111111"
	fields := []map[string]string{{"id": "f1", "name": "点名", "type": "string"}, {"id": "f2", "name": "倾角", "type": "integer"}, {"id": "f3", "name": "描述", "type": "string"}}
	if st := e.call("POST", ws+"/layers", lead.Token, map[string]any{"id": layer, "name": "地质点", "geometry_type": "Point", "crs": "EPSG:4490", "fields": fields}, nil); st != http.StatusOK {
		t.Fatalf("layer: %d", st)
	}
	row := func(n int) string { return fmt.Sprintf("55555555-5555-4555-8555-%012d", n) }
	made := func(at time.Time, n int) map[string]merge.Edit {
		v := func(s string) merge.Edit { return merge.Edit{Value: json.RawMessage(s), EditedAt: at} }
		return map[string]merge.Edit{
			"f1": v(fmt.Sprintf(`"D%06d"`, n)), "f2": v(strconv.Itoa(n % 90)),
			"f3":   v(`"灰白色中厚层状细粒石英砂岩，节理发育，见褐铁矿化，露头宽约 12 m，风化面黄褐色"`),
			"geom": v(fmt.Sprintf(`{"type":"Point","coordinates":[%f,%f,812.5]}`, 114+float64(n%1000)/1000, 30+float64(n/1000)/1000)),
		}
	}
	var ids atomic.Int64
	id := func() string { return fmt.Sprintf("44444444-4444-4444-8444-%012d", ids.Add(1)) }

	// What was there before, straight into the store.
	start := time.Now()
	for n := 0; n < before; n += 500 {
		var cs []v1.Change
		for k := n; k < min(n+500, before); k++ {
			cs = append(cs, v1.Change{ID: id(), Layer: layer, Row: row(k), Set: made(start.Add(-96*time.Hour), k)})
		}
		if _, _, err := vs.Push(t.Context(), lead.Workspace.ID, team[(n/500)%people].Member.ID, time.Now(), cs); err != nil {
			t.Fatal(err)
		}
	}
	t.Logf("%d rows there before, stored in %v", before, time.Since(start).Round(time.Millisecond))

	pull := func(token string, since int64, each func(rows int)) (int64, error) {
		for {
			var got struct {
				Rows []json.RawMessage `json:"rows"`
				Seq  int64             `json:"seq"`
				More bool              `json:"more"`
			}
			if err := send(e.srv, "GET", fmt.Sprintf("%s/changes?since=%d", ws, since), token, nil, &got); err != nil {
				return since, err
			}
			each(len(got.Rows))
			since = got.Seq
			if !got.More {
				return since, nil
			}
		}
	}
	// Everyone was up to date when they left.
	_, synced, err := vs.Push(t.Context(), lead.Workspace.ID, lead.Member.ID, time.Now(), nil)
	if err != nil {
		t.Fatal(err)
	}

	peak, stop := heapPeak()
	var pushes, pulls times
	errs := make(chan error, people+1)
	var all sync.WaitGroup
	background := func(f func()) {
		all.Add(1)
		go func() { defer all.Done(); f() }()
	}
	start = time.Now()
	for i := range team {
		background(func() {
			// New points, then edits to old ones: a third are to points the next person changed too.
			var cs []map[string]any
			for k := range fresh {
				cs = append(cs, map[string]any{"id": id(), "layer": layer, "row": row(before + i*fresh + k), "base_seq": 0, "set": made(start.Add(-time.Duration(k)*time.Minute), before+i*fresh+k)})
			}
			for k := range edits {
				of := i
				if k%3 == 0 {
					of = i / 2
				}
				cs = append(cs, map[string]any{"id": id(), "layer": layer, "row": row((of*edits + k) % before), "base_seq": synced,
					"set": map[string]merge.Edit{"f2": {Value: json.RawMessage(strconv.Itoa(i)), EditedAt: start.Add(-time.Duration(i+k) * time.Second)}}})
			}
			for len(cs) > 0 {
				n := min(100, len(cs))
				var got struct {
					Results []struct{ Status, Message string }
				}
				began := time.Now()
				if err := send(e.srv, "POST", ws+"/rows", team[i].Token, map[string]any{"client_now": time.Now().UTC(), "changes": cs[:n]}, &got); err != nil {
					errs <- err
					return
				}
				pushes.add(time.Since(began))
				for _, r := range got.Results {
					if r.Status != "applied" {
						errs <- fmt.Errorf("a change was %s: %s", r.Status, r.Message)
						return
					}
				}
				cs = cs[n:]
			}
			began := time.Now()
			if _, err := pull(team[i].Token, synced, func(int) { pulls.add(time.Since(began)); began = time.Now() }); err != nil {
				errs <- err
			}
		})
	}
	// Someone new, meanwhile.
	total := 0
	background(func() {
		if _, err := pull(lead.Token, 0, func(n int) { total += n }); err != nil {
			errs <- err
		}
	})
	all.Wait()
	took := time.Since(start)
	stop()
	close(errs)
	for err := range errs {
		t.Fatal(err)
	}
	if total < before {
		t.Errorf("the newcomer took %d rows of %d", total, before)
	}
	// Everything everyone sent is there.
	seen := 0
	if _, err := pull(lead.Token, 0, func(n int) { seen += n }); err != nil || seen != before+people*fresh {
		t.Errorf("%d rows at the end, want %d (%v)", seen, before+people*fresh, err)
	}
	t.Logf("%d people back at once: %v in all; a push of 100 %s; a pulled page %s; heap at most %d MB", people, took.Round(time.Millisecond), &pushes, &pulls, peak.Load()>>20)
}

// send is env.call for many at once: it returns its error.
func send(srv *httptest.Server, method, path, token string, body, out any) error {
	var r io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return err
		}
		r = bytes.NewReader(b)
	}
	req, err := http.NewRequest(method, srv.URL+path, r)
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+token)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		b, _ := io.ReadAll(io.LimitReader(resp.Body, 300))
		return fmt.Errorf("%s %s: %d %s", method, path, resp.StatusCode, b)
	}
	return json.NewDecoder(resp.Body).Decode(out)
}

// heapPeak watches the most memory in use until stop is called.
func heapPeak() (*atomic.Uint64, func()) {
	peak, done := &atomic.Uint64{}, make(chan struct{})
	go func() {
		for {
			var m runtime.MemStats
			runtime.ReadMemStats(&m)
			if m.HeapInuse > peak.Load() {
				peak.Store(m.HeapInuse)
			}
			select {
			case <-done:
				return
			case <-time.After(20 * time.Millisecond):
			}
		}
	}()
	return peak, func() { close(done) }
}

type times struct {
	mu  sync.Mutex
	all []time.Duration
}

func (s *times) add(d time.Duration) { s.mu.Lock(); defer s.mu.Unlock(); s.all = append(s.all, d) }

func (s *times) String() string {
	slices.Sort(s.all)
	at := func(p int) time.Duration { return s.all[(len(s.all)-1)*p/100].Round(time.Millisecond) }
	return fmt.Sprintf("takes %v (half), %v (95%%), %v at most", at(50), at(95), at(100))
}
