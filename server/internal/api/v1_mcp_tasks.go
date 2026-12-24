package api

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"slices"
	"strings"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/geodesy"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/mcp"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Tasks for an AI tool (protocol v1 18.4): reading them, and giving one when
// the leader lets AI tools write.

const mostTasks = 100

func (t mcpTeam) taskOut(task v1.Task, people people) map[string]any {
	to := []map[string]any{}
	for _, a := range task.Assignees {
		one := map[string]any{"name": people.name(a.Member), "state": a.State}
		if a.At != nil {
			one["at"] = a.At.UTC().Format(time.RFC3339)
		}
		if a.Note != "" {
			one["note"] = a.Note
		}
		to = append(to, one)
	}
	out := map[string]any{"id": task.ID, "text": task.Text, "by": people.name(task.By), "at": task.At.UTC().Format(time.RFC3339), "to": to}
	if task.Due != nil {
		out["due"] = task.Due.UTC().Format(time.RFC3339)
	}
	if lon, lat, ok := placeOf(task.Geometry, geodesy.Degrees("OGC:CRS84")); ok {
		out["lon"], out["lat"] = lon, lat
	}
	if r := task.Ref; r != nil && !r.Hidden {
		out["feature"] = r.Row
	}
	if task.CancelledAt != nil {
		out["cancelled_at"] = task.CancelledAt.UTC().Format(time.RFC3339)
	}
	return out
}

func (t mcpTeam) listTasks() mcp.Tool {
	return mcp.Tool{Name: "list_tasks", Title: "任务",
		Description: "The tasks the maker of this link sees, the newest first: what is to be done, by when and where, who gave it, who it was given to and how far each is (sent, seen, doing, done). Those cancelled or done by all are left out unless all is true.",
		InputSchema: schema(`"person":{"type":"string","description":"nickname: only tasks given to them"},"state":{"type":"string","enum":["sent","seen","doing","done"],"description":"only tasks someone (or person) is this far with"},"all":{"type":"boolean"}`),
		Call: func(ctx context.Context, raw json.RawMessage) (any, error) {
			a, err := args[struct {
				Person, State string
				All           bool
			}](raw)
			if err != nil {
				return nil, err
			}
			if a.State != "" && !slices.Contains([]string{v1.TaskSent, v1.TaskSeen, v1.TaskDoing, v1.TaskDone}, a.State) {
				return nil, mcp.BadArgs("state is sent, seen, doing or done")
			}
			people, err := t.people(ctx)
			if err != nil {
				return nil, err
			}
			who := ""
			if a.Person != "" {
				if who, err = people.find(a.Person); err != nil {
					return nil, err
				}
			}
			tasks := []v1.Task{}
			for after := int64(0); ; {
				page, err := t.s.V1.Tasks(ctx, t.ws, t.me.ID, after, v1.MaxTasksPage)
				if err != nil {
					return nil, err
				}
				for _, task := range page.Tasks {
					if isOver(task) && !a.All && (a.State != v1.TaskDone || task.CancelledAt != nil) {
						continue
					}
					if (who != "" || a.State != "") && !slices.ContainsFunc(task.Assignees, func(x v1.TaskAssignee) bool {
						return (who == "" || x.Member == who) && (a.State == "" || x.State == a.State)
					}) {
						continue
					}
					tasks = append(tasks, task)
				}
				if !page.More || page.Seq <= after {
					break
				}
				after = page.Seq
			}
			slices.SortFunc(tasks, func(x, y v1.Task) int {
				if c := y.At.Compare(x.At); c != 0 {
					return c
				}
				return strings.Compare(x.ID, y.ID)
			})
			out := []map[string]any{}
			for _, task := range tasks[:min(len(tasks), mostTasks)] {
				out = append(out, t.taskOut(task, people))
			}
			return map[string]any{"matched": len(tasks), "tasks": out}, nil
		}}
}

// isOver is true of a task that was cancelled, or that everyone has done.
func isOver(task v1.Task) bool {
	return task.CancelledAt != nil || !slices.ContainsFunc(task.Assignees, func(a v1.TaskAssignee) bool { return a.State != v1.TaskDone })
}

// taskWindow is how long the same task again is the one already given: AI
// tools try again when an answer is slow.
const taskWindow = time.Hour

func (t mcpTeam) giveTask() mcp.Tool {
	return mcp.Tool{Name: "give_task", Title: "派任务", Effect: mcp.Destructive,
		Description: "Gives members of the team a task, in the name of the maker of this link; they are told on their phones at once. Show the user the exact text, people, place and due time first and call this only after they say yes. The place is a feature, or lon and lat.",
		InputSchema: schema(`"text":{"type":"string","maxLength":2000},"to":{"type":"array","items":{"type":"string"},"minItems":1,"description":"nicknames"},`+
			`"feature":{"type":"string","description":"id of the feature it is about"},"lon":{"type":"number"},"lat":{"type":"number"},`+
			`"due":{"type":"string","description":"a day (its end, in tz) or a time such as 2026-12-24T18:00:00+08:00; not in the past, list_layers says what day it is"},`+tzSchema, "text", "to"),
		Call: t.give}
}

func (t mcpTeam) give(ctx context.Context, raw json.RawMessage) (any, error) {
	a, err := args[struct {
		Text, Feature, Due, TZ string
		To                     []string
		Lon, Lat               *float64
	}](raw)
	if err != nil {
		return nil, err
	}
	people, err := t.people(ctx)
	if err != nil {
		return nil, err
	}
	in := v1.TaskInput{Text: strings.TrimSpace(a.Text)}
	for _, n := range a.To {
		id, err := people.find(n)
		if err != nil {
			return nil, err
		}
		in.Assignees = append(in.Assignees, id)
	}
	switch {
	case a.Feature != "" && a.Lon == nil && a.Lat == nil:
		r, _, l, _, err := t.seen(ctx, a.Feature)
		if err != nil {
			return nil, err
		}
		in.Ref = &v1.MessageRef{Kind: "feature", Layer: l.ID, Row: r.ID}
	case a.Feature == "" && a.Lon != nil && a.Lat != nil:
		in.Geometry, _ = json.Marshal(map[string]any{"type": "Point", "coordinates": []float64{*a.Lon, *a.Lat}})
	default:
		return nil, mcp.BadArgs("a task needs its place: feature, or both lon and lat")
	}
	if a.Due != "" {
		zone, err := span("", "", a.TZ)
		if err != nil {
			return nil, err
		}
		due, err := time.Parse(time.RFC3339, a.Due)
		if err != nil {
			day, err := time.ParseInLocation(time.DateOnly, a.Due, zone.Zone)
			if err != nil {
				return nil, mcp.BadArgs("due is a day such as 2026-12-24, or a time such as 2026-12-24T18:00:00+08:00")
			}
			due = day.AddDate(0, 0, 1).Add(-time.Minute)
		}
		if now := time.Now(); due.Before(now) {
			return nil, mcp.BadArgs("due %s is in the past: it is now %s. Work the day out again and ask the user", a.Due, now.In(zone.Zone).Format("Monday 2006-01-02 15:04 -07:00"))
		}
		in.Due = &due
	}
	// The same task has the same id within an hour of the clock; one given in
	// the hour before counts as long as it is not older than that. One that is
	// over since is not in the way: the next has an id of its own.
	hour := time.Now().Unix() / int64(taskWindow/time.Second)
	for _, h := range []int64{hour - 1, hour} {
		for again := 0; ; again++ {
			id := taskID(t.me.ID, in, h, again)
			old, err := t.s.V1.Task(ctx, t.ws, t.me.ID, id)
			if errors.Is(err, store.ErrNotFound) {
				in.ID = id // the first free one of this hour, once the loop is done
				break
			}
			if err != nil {
				return nil, err
			}
			if !isOver(old) && time.Since(old.At) < taskWindow {
				return map[string]any{"given_before": true, "task": t.taskOut(old, people)}, nil
			}
		}
	}
	task, made, err := t.s.V1.CreateTask(ctx, t.ws, t.me.ID, in)
	var cannot v1.CannotSeeError
	switch {
	case errors.As(err, &cannot):
		names := []string{}
		for _, m := range cannot.Members {
			names = append(names, people.name(m))
		}
		return nil, mcp.BadArgs("%s cannot see that feature: give lon and lat instead", strings.Join(names, ", "))
	case errors.Is(err, store.ErrForbidden):
		return nil, mcp.BadArgs("the maker of this link may not give tasks (%s)", perm.AssignTasks)
	case errors.Is(err, store.ErrArchived):
		return nil, mcp.BadArgs("the team is archived: nothing in it can change")
	case errors.Is(err, v1.ErrUnknownRow):
		return nil, mcp.ErrNotFound
	case errors.Is(err, store.ErrInvalid):
		return nil, mcp.BadArgs("a task needs text of at most %d characters, people, and a place on the earth", v1.MaxTaskText)
	case err != nil:
		return nil, err
	}
	if made {
		// The task is given: that must be told even when the log fails.
		if err := t.s.V1.NoteAITask(ctx, t.ws, t.link, task.ID); err != nil {
			t.s.logger().Error("audit of a task by an AI tool", "task", task.ID, "err", err)
		}
		t.s.v1TasksChanged(t.ws, task)
	}
	return map[string]any{"given_before": !made, "task": t.taskOut(task, people)}, nil
}

// taskID is the id of a task given in an hour of the clock; again counts the
// same ones in that hour that were over before.
func taskID(by string, in v1.TaskInput, hour int64, again int) string {
	to := slices.Clone(in.Assignees)
	slices.Sort(to)
	due := ""
	if in.Due != nil {
		due = in.Due.UTC().Format(time.RFC3339)
	}
	b, _ := json.Marshal([]any{by, in.Text, slices.Compact(to), in.Ref, in.Geometry, due, hour, again})
	sum := sha256.Sum256(b)
	return "ai-" + hex.EncodeToString(sum[:16])
}
