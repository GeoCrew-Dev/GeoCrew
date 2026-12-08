package realtime

import (
	"encoding/json"
	"fmt"
	"reflect"
	"testing"
	"time"
)

type closed struct {
	code   int
	reason string
}

func closer(c *V1Client) chan closed {
	ch := make(chan closed, 1)
	c.Close = func(code int, reason string) { ch <- closed{code, reason} }
	return ch
}

func waitClosed(t *testing.T, ch chan closed) closed {
	t.Helper()
	select {
	case c := <-ch:
		return c
	case <-time.After(5 * time.Second):
		t.Fatal("connection was not closed")
		return closed{}
	}
}

func TestV1BroadcastsGoToEveryone(t *testing.T) {
	x := newV1Test()
	a, b := x.join("m1", false), x.join("m2", true)
	got(a)
	got(b)
	x.h.MembersChanged("w")
	x.h.WorkspaceChanged("w", "北山", nil)
	at := time.Date(2026, 12, 1, 9, 0, 0, 0, time.FixedZone("CST", 8*3600))
	x.h.WorkspaceChanged("w", "北山", &at)
	for _, c := range []*V1Client{a, b} {
		ms := got(c)
		if !reflect.DeepEqual(types(ms), []string{V1MembersChanged, V1Workspace, V1Workspace}) {
			t.Fatalf("%s got %v", c.Member, types(ms))
		}
		if _, ok := ms[1]["archived_at"]; ok {
			t.Fatal("an open workspace has no archived_at")
		}
		if ms[2]["archived_at"] != "2026-12-01T01:00:00Z" || ms[2]["name"] != "北山" {
			t.Fatalf("archived %v", ms[2])
		}
	}
	x.h.MembersChanged("other")              // nobody there: nothing happens
	x.h.Send("w", a, []byte(`{"type":"x"}`)) // to one connection only
	if len(got(a)) != 1 || len(got(b)) != 0 {
		t.Fatal("Send reaches its connection alone")
	}
}

func TestV1OnlineIsSortedAndNeverNil(t *testing.T) {
	x := newV1Test()
	if got := x.h.Online("w"); got == nil || len(got) != 0 {
		t.Fatalf("empty room: %#v", got)
	}
	x.join("m3", false)
	x.join("m1", false)
	x.join("m1", false) // a second phone of the same member
	if got := x.h.Online("w"); !reflect.DeepEqual(got, []string{"m1", "m3"}) {
		t.Fatalf("online %v", got)
	}
}

func TestV1SendEachAsksOncePerMember(t *testing.T) {
	x := newV1Test()
	a1, a2, b := x.join("m1", false), x.join("m1", false), x.join("m2", false)
	got(a1)
	got(a2)
	got(b)
	asked := map[string]int{}
	x.h.SendEach("w", func(m string) []byte {
		asked[m]++
		if m == "m2" {
			return nil
		}
		return []byte(fmt.Sprintf(`{"type":"for_%s"}`, m))
	})
	if !reflect.DeepEqual(asked, map[string]int{"m1": 1, "m2": 1}) {
		t.Fatalf("asked %v", asked)
	}
	for _, c := range []*V1Client{a1, a2} {
		if ms := got(c); !reflect.DeepEqual(types(ms), []string{"for_m1"}) {
			t.Fatalf("each phone of m1 gets it: %v", types(ms))
		}
	}
	if ms := got(b); len(ms) != 0 {
		t.Fatalf("nil sends nothing: %v", ms)
	}
}

func TestV1KickDeviceLeavesTheMembersOtherPhone(t *testing.T) {
	x := newV1Test()
	phone := &V1Client{Member: "m1", Device: "d1", Send: make(chan []byte, 8)}
	tablet := &V1Client{Member: "m1", Device: "d2", Send: make(chan []byte, 8)}
	other := x.join("m2", false)
	hello := func([]string, []json.RawMessage) []byte { return []byte(`{"type":"hello"}`) }
	gone, stays := closer(phone), closer(tablet)
	x.h.Join("w", phone, hello)
	x.h.Join("w", tablet, hello)
	got(other)
	x.h.KickDevice("w", "d1")
	if c := waitClosed(t, gone); c.code != CloseGone {
		t.Fatalf("closed with %d", c.code)
	}
	select {
	case c := <-stays:
		t.Fatalf("the other phone was closed too: %v", c)
	default:
	}
	if ms := got(other); len(ms) != 0 {
		t.Fatalf("m1 is still online on the other phone: %v", types(ms))
	}
	if !reflect.DeepEqual(x.h.Online("w"), []string{"m1", "m2"}) {
		t.Fatalf("online %v", x.h.Online("w"))
	}
}

func TestV1AClientThatCannotKeepUpIsDropped(t *testing.T) {
	x := newV1Test()
	other := x.join("m2", false)
	slow := &V1Client{Member: "m1", Device: "d1", Send: make(chan []byte, 1)}
	ch := closer(slow)
	x.h.Join("w", slow, func([]string, []json.RawMessage) []byte { return []byte(`{"type":"hello"}`) })
	got(other)
	x.h.MembersChanged("w") // the hello still fills slow's queue
	if c := waitClosed(t, ch); c.code != 1008 {
		t.Fatalf("closed with %d", c.code)
	}
	// The order depends on which connection the broadcast reached first.
	left := false
	for _, m := range got(other) {
		if m["type"] == V1Presence && m["online"] == false && m["member"] == "m1" {
			left = true
		}
	}
	if !left {
		t.Fatal("the others learn m1 went")
	}
	if !reflect.DeepEqual(x.h.Online("w"), []string{"m2"}) {
		t.Fatalf("online %v", x.h.Online("w"))
	}
}
