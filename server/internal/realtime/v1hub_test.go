package realtime

import (
	"encoding/json"
	"testing"
	"time"
)

type v1Test struct {
	h  *V1Hub
	at time.Time
}

func newV1Test() *v1Test {
	t := &v1Test{at: time.Date(2026, 11, 28, 8, 0, 0, 0, time.UTC)}
	t.h = NewV1Hub()
	t.h.now = func() time.Time { return t.at }
	return t
}

func (x *v1Test) join(member string, sees bool) *V1Client {
	c := &V1Client{Member: member, Device: member + "-phone", Sees: sees, Send: make(chan []byte, 32)}
	x.h.Join("w", c, func(online []string, positions []json.RawMessage) []byte {
		b, _ := json.Marshal(map[string]any{"type": V1Hello, "online": online, "positions": positions})
		return b
	})
	return c
}

// got drains c and gives the types of what it received.
func got(c *V1Client) []map[string]any {
	var out []map[string]any
	for {
		select {
		case b := <-c.Send:
			var m map[string]any
			json.Unmarshal(b, &m)
			out = append(out, m)
		default:
			return out
		}
	}
}

func types(ms []map[string]any) []string {
	var out []string
	for _, m := range ms {
		out = append(out, m["type"].(string))
	}
	return out
}

func TestV1PositionsGoOnlyToThoseWhoMaySeeThemAtMostOneASecond(t *testing.T) {
	x := newV1Test()
	a, b, blind := x.join("a", true), x.join("b", true), x.join("c", false)
	got(a)
	got(b)
	got(blind)
	acc := 4.0
	if !x.h.UpdatePosition("w", a, V1Pos{Lon: 114.3, Lat: 30.6, Accuracy: &acc, At: x.at}) {
		t.Fatal("refused")
	}
	if ms := got(b); len(ms) != 1 || ms[0]["member"] != "a" || ms[0]["accuracy"] != 4.0 {
		t.Fatalf("b got %v", ms)
	}
	if ms := got(blind); len(ms) != 0 {
		t.Fatalf("one without view_locations got %v", ms)
	}
	if ms := got(a); len(ms) != 0 {
		t.Fatalf("the sender got its own back: %v", ms)
	}
	x.at = x.at.Add(500 * time.Millisecond)
	if x.h.UpdatePosition("w", a, V1Pos{Lon: 114.3, Lat: 30.6, At: x.at}) {
		t.Fatal("a second position within a second was taken")
	}
	x.at = x.at.Add(time.Second)
	if x.h.UpdatePosition("w", a, V1Pos{Lon: 200, Lat: 30.6, At: x.at}) {
		t.Fatal("a longitude out of range was taken")
	}
	// A phone an hour behind: the time moves onto the server's clock.
	behind := x.at.Add(-time.Hour)
	x.h.UpdatePosition("w", a, V1Pos{Lon: 114.4, Lat: 30.6, At: behind, ClientNow: &behind})
	if ms := got(b); len(ms) != 1 || ms[0]["at"] != x.at.Format(time.RFC3339Nano) {
		t.Fatalf("time not moved: %v", ms)
	}

	// Stopping tells the others, and a newcomer gets no position of a.
	x.h.StopPosition("w", a)
	if ms := got(b); len(ms) != 1 || ms[0]["type"] != V1PositionStop {
		t.Fatalf("stop: %v", ms)
	}
	d := x.join("d", true)
	if ms := got(d); len(ms[0]["positions"].([]any)) != 0 {
		t.Fatalf("a stopped position came back: %v", ms)
	}
}

func TestV1PositionsAreForgottenAfterFifteenMinutes(t *testing.T) {
	x := newV1Test()
	a := x.join("a", true)
	x.h.UpdatePosition("w", a, V1Pos{Lon: 114.3, Lat: 30.6, At: x.at})
	if ms := got(x.join("b", true)); len(ms[0]["positions"].([]any)) != 1 {
		t.Fatalf("a fresh position: %v", ms)
	}
	x.at = x.at.Add(PositionTTL + time.Second)
	if ms := got(x.join("c", true)); len(ms[0]["positions"].([]any)) != 0 {
		t.Fatalf("an old position: %v", ms)
	}
}

func TestV1PresenceChangesAndAccess(t *testing.T) {
	x := newV1Test()
	a := x.join("a", true)
	b1 := x.join("b", false)
	if ms := got(a); len(ms) != 2 || ms[1]["type"] != V1Presence || ms[1]["member"] != "b" || ms[1]["online"] != true {
		t.Fatalf("b online: %v", ms)
	}
	// A second phone of b's says nothing new; b leaving one of them neither.
	b2 := x.join("b", false)
	x.h.Leave("w", b2)
	if ms := got(a); len(ms) != 0 {
		t.Fatalf("a second phone: %v", ms)
	}
	got(b1)

	x.h.Changes("w", 7)
	x.h.Changes("w", 7)
	x.h.Changes("w", 5)
	if ms := got(a); len(ms) != 1 || ms[0]["seq"] != 7.0 {
		t.Fatalf("changes once: %v", ms)
	}
	got(b1)

	// a shares a position; b, who now may see positions, is told its access changed and gets it.
	x.h.UpdatePosition("w", a, V1Pos{Lon: 114.3, Lat: 30.6, At: x.at})
	x.h.Refresh("w", map[string]int64{"a": 0, "b": 2}, func(m string) bool { return true })
	if ms := got(b1); len(ms) != 2 || ms[0]["type"] != V1AccessChanged || ms[1]["type"] != V1Position {
		t.Fatalf("b after access changed: %v", types(ms))
	}
	if ms := got(a); len(ms) != 0 {
		t.Fatalf("a, whose access did not change: %v", ms)
	}

	// b removed: closed with 4401, and a sees b go.
	codes := make(chan int, 1)
	b1.Close = func(c int, _ string) { codes <- c }
	x.h.Kick("w", "b")
	select {
	case code := <-codes:
		if code != CloseGone {
			t.Fatalf("closed with %d", code)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("not closed")
	}
	if ms := got(a); len(ms) != 1 || ms[0]["online"] != false {
		t.Fatalf("b gone: %v", ms)
	}
}
