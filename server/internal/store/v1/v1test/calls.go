package v1test

import (
	"context"
	"errors"
	"strings"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Calls for help, roll calls and outings (protocol 11.6).

// said is each answer as member=state, in the order kept; names stand for ids.
func said(m v1.Message, names map[string]string) string {
	var out []string
	for _, a := range m.Call.Answers {
		out = append(out, names[a.Member]+"="+a.State)
	}
	return strings.Join(out, ",")
}

func named(ids []string, names map[string]string) string {
	var out []string
	for _, id := range ids {
		out = append(out, names[id])
	}
	return strings.Join(out, ",")
}

// mute takes every permission from ordinary members: calls are everyone's right all the same.
func mute(t *testing.T, tm team) {
	t.Helper()
	ctx, s, ws, l := context.Background(), tm.s, tm.ws, tm.lead.Member.ID
	rs, err := s.Roles(ctx, ws)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := s.UpdateRole(ctx, ws, l, perm.Base, v1.RoleUpdate{Permissions: map[string]perm.Level{}}, rs[len(rs)-1].Version); err != nil {
		t.Fatal(err)
	}
}

func callsForHelp(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	names := map[string]string{l: "l", a: "a", b: "b"}
	mute(t, tm)
	if _, _, err := s.PostMessage(ctx, ws, a, v1.Lobby, v1.MessageInput{ID: uuid(50), Text: "x"}); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a may not speak: %v", err)
	}

	// Tapped at 07:00 by a phone an hour slow, sent twenty minutes later; no words, no place.
	phone := c.Now().Add(-time.Hour)
	when := v1.PhoneTime{At: phone.Add(-20 * time.Minute), Now: phone}
	m, created, err := s.StartCall(ctx, ws, a, v1.CallInput{ID: uuid(1), Kind: v1.CallHelp, When: when})
	if err != nil || !created || m.Channel != v1.Lobby || m.Author != a || m.Ref != nil || m.Call == nil || m.Call.Place != nil || m.Call.Due != nil || m.Call.Waiting != nil {
		t.Fatalf("help: %v %v %+v", err, created, m)
	}
	if ago := m.At.Sub(m.Call.At); ago < 20*time.Minute-5*time.Second || ago > 20*time.Minute+5*time.Second {
		t.Fatalf("made 20 minutes before it came, by the server's clock: %v", ago)
	}
	if again, created, err := s.StartCall(ctx, ws, a, v1.CallInput{ID: uuid(1), Kind: v1.CallHelp}); err != nil || created || again.Seq != m.Seq || again.Call == nil {
		t.Fatalf("sent again: %v %v %+v", err, created, again)
	}
	if _, _, err := s.StartCall(ctx, ws, b, v1.CallInput{ID: uuid(1), Kind: v1.CallHelp}); !errors.Is(err, store.ErrConflict) {
		t.Fatalf("another's id: %v", err)
	}
	due := c.Now().Add(time.Hour)
	minus := -1.0
	for name, bad := range map[string]v1.CallInput{
		"no kind":          {ID: uuid(9)},
		"help with a due":  {ID: uuid(9), Kind: v1.CallHelp, Due: &due},
		"metres":           {ID: uuid(9), Kind: v1.CallHelp, Place: &v1.Place{Lon: 448000, Lat: 4419000}},
		"worse than exact": {ID: uuid(9), Kind: v1.CallHelp, Place: &v1.Place{Lon: 1, Lat: 1, Accuracy: &minus}},
		"too long":         {ID: uuid(9), Kind: v1.CallHelp, Text: strings.Repeat("救", v1.MaxMessageText+1)},
	} {
		if _, _, err := s.StartCall(ctx, ws, a, bad); !errors.Is(err, store.ErrInvalid) {
			t.Errorf("%s: %v", name, err)
		}
	}

	// Where they are comes later, and moves on; an older place changes nothing.
	eight, first := 8.0, c.Now()
	m, moved, err := s.MoveCall(ctx, ws, a, uuid(1), v1.Place{Lon: 116.391, Lat: 39.907, Accuracy: &eight, At: &first}, time.Time{})
	if err != nil || !moved || m.Call.Place == nil || *m.Call.Place.Accuracy != 8 || m.Ref == nil || m.Ref.Kind != "place" || *m.Ref.Lon != 116.391 {
		t.Fatalf("move: %v %v %+v", err, moved, m)
	}
	old := first.Add(-time.Minute)
	if m, moved, err := s.MoveCall(ctx, ws, a, uuid(1), v1.Place{Lon: 1, Lat: 1, At: &old}, time.Time{}); err != nil || moved || m.Call.Place.Lon != 116.391 {
		t.Fatalf("an older place: %v %v %+v", err, moved, m)
	}
	if _, _, err := s.MoveCall(ctx, ws, l, uuid(1), v1.Place{Lon: 1, Lat: 1}, time.Time{}); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("the leader moves them: %v", err)
	}

	// Answers: seen does not take back coming; an older one changes nothing.
	answer := func(who, state string, at time.Time) (v1.Message, bool) {
		t.Helper()
		m, changed, err := s.AnswerCall(ctx, ws, who, uuid(1), v1.AnswerInput{State: state, Text: " 二十分钟到 ", When: v1.PhoneTime{At: at}})
		if err != nil {
			t.Fatalf("%s: %v", state, err)
		}
		return m, changed
	}
	answer(b, v1.AnswerSeen, time.Time{})
	early := c.Now()
	if m, _ := answer(l, v1.AnswerComing, time.Time{}); said(m, names) != "b=seen,l=coming" || m.Call.Answers[1].Text != "二十分钟到" {
		t.Fatalf("answers: %s", said(m, names))
	}
	if m, changed := answer(l, v1.AnswerSeen, time.Time{}); changed || said(m, names) != "b=seen,l=coming" {
		t.Fatalf("seen after coming: %v %s", changed, said(m, names))
	}
	if m, changed := answer(l, v1.AnswerCannot, early.Add(-2*time.Minute)); changed || said(m, names) != "b=seen,l=coming" {
		t.Fatalf("an older answer: %v %s", changed, said(m, names))
	}
	if m, _ := answer(b, v1.AnswerComing, time.Time{}); said(m, names) != "l=coming,b=coming" {
		t.Fatalf("b comes too: %s", said(m, names))
	}
	if m, _ := answer(l, v1.AnswerCannot, time.Time{}); said(m, names) != "b=coming,l=cannot" {
		t.Fatalf("l turns back: %s", said(m, names))
	}
	for name, who := range map[string]string{"the one calling": a} {
		if _, _, err := s.AnswerCall(ctx, ws, who, uuid(1), v1.AnswerInput{State: v1.AnswerComing}); !errors.Is(err, store.ErrInvalid) {
			t.Errorf("%s answers: %v", name, err)
		}
	}
	if _, _, err := s.AnswerCall(ctx, ws, b, uuid(1), v1.AnswerInput{State: v1.AnswerHere}); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("here is no answer to help: %v", err)
	}

	// Among the messages it is whole, a reaction keeps the call, and it cannot be deleted while open.
	ms, _, err := s.Messages(ctx, ws, b, v1.Lobby, 0, 0, 10)
	if err != nil || len(ms) != 1 || ms[0].Call == nil || said(ms[0], names) != "b=coming,l=cannot" {
		t.Fatalf("among the messages: %v %+v", err, ms)
	}
	if m, err := s.React(ctx, ws, b, v1.Lobby, uuid(1), "✅", true); err != nil || m.Call == nil || len(m.Reactions) != 1 {
		t.Fatalf("react: %v %+v", err, m)
	}
	if m, err := s.EditMessage(ctx, ws, a, v1.Lobby, uuid(1), "脚崴了"); err != nil || m.Call == nil || m.Text != "脚崴了" {
		t.Fatalf("edit: %v %+v", err, m)
	}
	for _, who := range []string{a, l} {
		if _, err := s.DeleteMessage(ctx, ws, who, v1.Lobby, uuid(1)); !errors.Is(err, v1.ErrOpenCall) {
			t.Fatalf("delete while open: %v", err)
		}
	}
	if _, _, err := s.EndCall(ctx, ws, b, uuid(1), v1.PhoneTime{}); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("b ends it: %v", err)
	}
	m, ended, err := s.EndCall(ctx, ws, a, uuid(1), v1.PhoneTime{})
	if err != nil || !ended || m.Call.EndedAt == nil || m.Call.EndedBy != a || m.Text != "脚崴了" {
		t.Fatalf("end: %v %v %+v", err, ended, m)
	}
	if m, ended, err := s.EndCall(ctx, ws, l, uuid(1), v1.PhoneTime{}); err != nil || ended || m.Call.EndedBy != a {
		t.Fatalf("end again: %v %v %+v", err, ended, m)
	}
	if m, changed := answer(l, v1.AnswerComing, time.Time{}); changed || said(m, names) != "b=coming,l=cannot" {
		t.Fatalf("an answer after the end: %v %s", changed, said(m, names))
	}
	if m, moved, err := s.MoveCall(ctx, ws, a, uuid(1), v1.Place{Lon: 1, Lat: 1}, time.Time{}); err != nil || moved || m.Call.Place.Lon != 116.391 {
		t.Fatalf("a place after the end: %v %v", err, moved)
	}
	if list, err := s.Calls(ctx, ws, b); err != nil || len(list) != 1 || list[0].Call.EndedAt == nil {
		t.Fatalf("just ended: %v %+v", err, list)
	}
	c.Advance(25 * time.Hour)
	if list, err := s.Calls(ctx, ws, b); err != nil || len(list) != 0 {
		t.Fatalf("ended yesterday: %v %+v", err, list)
	}
	if m, err := s.Call(ctx, ws, b, uuid(1)); err != nil || m.Call.EndedAt == nil {
		t.Fatalf("still there by id: %v", err)
	}
	if m, err := s.DeleteMessage(ctx, ws, a, v1.Lobby, uuid(1)); err != nil || m.Call != nil {
		t.Fatalf("delete after the end: %v %+v", err, m)
	}
	if _, err := s.Call(ctx, ws, b, uuid(1)); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("a deleted call: %v", err)
	}
	// An ordinary message is no call.
	if _, _, err := s.PostMessage(ctx, ws, l, v1.Lobby, v1.MessageInput{ID: uuid(51), Text: "x"}); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.EndCall(ctx, ws, l, uuid(51), v1.PhoneTime{}); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("ending a message: %v", err)
	}
}

func rollCalls(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	names := map[string]string{l: "l", a: "a", b: "b"}
	mute(t, tm)
	due := time.Date(2026, 11, 26, 10, 0, 0, 500, time.UTC)
	in := v1.CallInput{ID: uuid(1), Kind: v1.CallRoll, Text: "18 点前报平安", Due: &due}
	if _, _, err := s.StartCall(ctx, ws, a, in); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a calls the roll: %v", err)
	}
	if _, _, err := s.StartCall(ctx, ws, l, v1.CallInput{ID: uuid(1), Kind: v1.CallRoll}); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("no due: %v", err)
	}
	m, _, err := s.StartCall(ctx, ws, l, in)
	if err != nil || named(m.Call.Waiting, names) != "a,b" || m.Call.Due.Nanosecond() != 0 {
		t.Fatalf("roll call: %v %+v", err, m.Call)
	}
	// Who joins later is not asked; who leaves is not waited for.
	late, err := s.Join(ctx, tm.lead.Workspace.InviteCode, "d", "d phone")
	if err != nil {
		t.Fatal(err)
	}
	at := v1.Place{Lon: 116.391, Lat: 39.907}
	m, _, err = s.AnswerCall(ctx, ws, a, uuid(1), v1.AnswerInput{State: v1.AnswerHere, Text: "平安", Place: &at})
	if err != nil || said(m, names) != "a=here" || named(m.Call.Waiting, names) != "b" {
		t.Fatalf("a is here: %v %+v", err, m.Call)
	}
	if _, _, err := s.AnswerCall(ctx, ws, a, uuid(1), v1.AnswerInput{State: v1.AnswerSeen}); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("seen is no answer to a roll call: %v", err)
	}
	// Where a is: for the leader and a, not for b, who may not see positions; and the message itself stays whole.
	for who, sees := range map[string]bool{l: true, a: true, b: false} {
		view, err := s.MessageFor(ctx, ws, who, m)
		if err != nil || (view.Call.Answers[0].Place != nil) != sees || view.Call.Answers[0].Text != "平安" {
			t.Errorf("%s's view: %v %+v", names[who], err, view.Call)
		}
	}
	if m.Call.Answers[0].Place == nil {
		t.Fatal("a reader's view changed the message")
	}

	// Its time passes: told once, and whom it still waits for. After the leader ends it, b's answer still counts.
	if late, err := s.LateCalls(ctx, due.Add(-time.Second), 10); err != nil || len(late) != 0 {
		t.Fatalf("before its time: %v %+v", err, late)
	}
	got, err := s.LateCalls(ctx, due.Add(time.Second), 10)
	if err != nil || len(got) != 1 || got[0].WorkspaceID != ws || got[0].Message.Call.LateAt == nil || named(got[0].Message.Call.Waiting, names) != "b" {
		t.Fatalf("its time: %v %+v", err, got)
	}
	if got, err := s.LateCalls(ctx, due.Add(time.Hour), 10); err != nil || len(got) != 0 {
		t.Fatalf("told twice: %v %+v", err, got)
	}
	if _, _, err := s.EndCall(ctx, ws, l, uuid(1), v1.PhoneTime{}); err != nil {
		t.Fatal(err)
	}
	if m, changed, err := s.AnswerCall(ctx, ws, b, uuid(1), v1.AnswerInput{State: v1.AnswerHere}); err != nil || !changed || said(m, names) != "a=here,b=here" || len(m.Call.Waiting) != 0 || m.Call.Waiting == nil {
		t.Fatalf("b after the end: %v %+v", err, m.Call)
	}
	if _, _, err := s.StartCall(ctx, ws, l, v1.CallInput{ID: uuid(2), Kind: v1.CallRoll, Due: &due}); err != nil {
		t.Fatal(err)
	}
	if err := s.RemoveMember(ctx, ws, l, a); err != nil {
		t.Fatal(err)
	}
	names[late.Member.ID] = "d"
	if m, err := s.Call(ctx, ws, l, uuid(2)); err != nil || named(m.Call.Waiting, names) != "b,d" {
		t.Fatalf("without the one who left: %v %+v", err, m.Call)
	}
}

func outings(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	mute(t, tm)
	now := c.Now()
	at := func(d time.Duration) *time.Time { t := now.Add(d); return &t }
	for _, d := range []time.Duration{-7*24*time.Hour - time.Minute, 7*24*time.Hour + time.Minute} {
		if _, _, err := s.StartCall(ctx, ws, a, v1.CallInput{ID: uuid(9), Kind: v1.CallOuting, Text: "北坡", Due: at(d)}); !errors.Is(err, store.ErrInvalid) {
			t.Errorf("back in %v: %v", d, err)
		}
	}
	start := func(n int, who string, d time.Duration) {
		t.Helper()
		if _, _, err := s.StartCall(ctx, ws, who, v1.CallInput{ID: uuid(n), Kind: v1.CallOuting, Text: "北坡", Due: at(d)}); err != nil {
			t.Fatal(err)
		}
	}
	start(1, a, time.Hour)
	start(2, b, 2*time.Hour)
	start(3, l, -time.Hour) // written without a signal, come through after its time
	if _, _, err := s.AnswerCall(ctx, ws, l, uuid(1), v1.AnswerInput{State: v1.AnswerSeen}); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("an outing has no answers: %v", err)
	}
	if _, _, err := s.EndCall(ctx, ws, b, uuid(1), v1.PhoneTime{}); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("b reports a back: %v", err)
	}
	late := func(d time.Duration, limit int) string {
		t.Helper()
		got, err := s.LateCalls(ctx, *at(d), limit)
		if err != nil {
			t.Fatal(err)
		}
		var out []string
		for _, g := range got {
			out = append(out, g.Message.ID[len(g.Message.ID)-1:])
		}
		return strings.Join(out, ",")
	}
	if got := late(time.Minute, 10); got != "3" {
		t.Fatalf("late at once: %q", got)
	}
	// The leader reports b back: never late. Back after being late ends it all the same.
	if m, _, err := s.EndCall(ctx, ws, l, uuid(2), v1.PhoneTime{}); err != nil || m.Call.EndedBy != l {
		t.Fatalf("the leader for b: %v", err)
	}
	if got := late(3*time.Hour, 10); got != "1" {
		t.Fatalf("late after three hours: %q", got)
	}
	if m, _, err := s.EndCall(ctx, ws, a, uuid(1), v1.PhoneTime{}); err != nil || m.Call.LateAt == nil || m.Call.EndedAt == nil {
		t.Fatalf("back late: %v %+v", err, m.Call)
	}

	// A dissolved team is not told, and nothing new starts in it.
	start(4, a, time.Hour)
	yes := true
	if _, err := s.UpdateWorkspace(ctx, ws, l, v1.WorkspaceUpdate{Archived: &yes}); err != nil {
		t.Fatal(err)
	}
	if got := late(3*time.Hour, 10); got != "" {
		t.Fatalf("late in a dissolved team: %q", got)
	}
	if _, _, err := s.StartCall(ctx, ws, a, v1.CallInput{ID: uuid(5), Kind: v1.CallHelp}); !errors.Is(err, store.ErrArchived) {
		t.Fatalf("help in a dissolved team: %v", err)
	}
}
