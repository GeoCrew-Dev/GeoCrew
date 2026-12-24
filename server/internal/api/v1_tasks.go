package api

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Tasks (protocol v1 section 14): giving them, reporting on them, and
// telling those concerned on the realtime channel (14.4).

const liveTasksChanged = "tasks_changed"

func (s *Server) v1TaskRoutes(mux *http.ServeMux) {
	ws := "/api/v1/workspaces/{ws}"
	mux.Handle("GET "+ws+"/tasks", s.v1Auth(s.v1Tasks))
	mux.Handle("POST "+ws+"/tasks", s.v1Auth(s.v1CreateTask))
	mux.Handle("GET "+ws+"/tasks/{task}", s.v1Auth(s.v1Task))
	mux.Handle("PATCH "+ws+"/tasks/{task}", s.v1Auth(s.v1UpdateTask))
	mux.Handle("PUT "+ws+"/tasks/{task}/report", s.v1Auth(s.v1ReportTask))
}

type v1TaskAssigneeJSON struct {
	Member string           `json:"member"`
	State  string           `json:"state"`
	At     *time.Time       `json:"at"`
	Note   string           `json:"note,omitempty"`
	Files  []v1.MessageFile `json:"files,omitempty"`
}

type v1TaskJSON struct {
	ID          string               `json:"id"`
	Seq         int64                `json:"seq"`
	Version     int64                `json:"version"`
	By          string               `json:"by"`
	At          time.Time            `json:"at"`
	EditedAt    *time.Time           `json:"edited_at"`
	Text        string               `json:"text"`
	Due         *time.Time           `json:"due"`
	Geometry    json.RawMessage      `json:"geometry"`
	Ref         *v1.MessageRef       `json:"ref"`
	CancelledAt *time.Time           `json:"cancelled_at"`
	CanEdit     bool                 `json:"can_edit"`
	Assignees   []v1TaskAssigneeJSON `json:"assignees"`
}

func utcTime(t *time.Time) *time.Time {
	if t == nil {
		return nil
	}
	u := t.UTC()
	return &u
}

func v1TaskOut(t v1.Task) v1TaskJSON {
	out := v1TaskJSON{ID: t.ID, Seq: t.Seq, Version: t.Version, By: t.By, At: t.At.UTC(), EditedAt: utcTime(t.EditedAt), Text: t.Text, Due: utcTime(t.Due),
		Geometry: t.Geometry, Ref: t.Ref, CancelledAt: utcTime(t.CancelledAt), CanEdit: t.CanEdit, Assignees: []v1TaskAssigneeJSON{}}
	for _, a := range t.Assignees {
		out.Assignees = append(out.Assignees, v1TaskAssigneeJSON{a.Member, a.State, utcTime(a.At), a.Note, a.Files})
	}
	return out
}

func (s *Server) v1Tasks(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	var after, limit int64
	for _, p := range []struct {
		name     string
		to       *int64
		min, max int64
	}{{"after", &after, 0, 1<<63 - 1}, {"limit", &limit, 1, v1.MaxTasksPage}} {
		if v := q.Get(p.name); v != "" {
			x, err := strconv.ParseInt(v, 10, 64)
			if err != nil || x < p.min || x > p.max {
				writeErr(w, http.StatusBadRequest, "invalid", p.name+" must be a whole number in range")
				return
			}
			*p.to = x
		}
	}
	page, err := s.V1.Tasks(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, after, int(limit))
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	tasks := make([]v1TaskJSON, 0, len(page.Tasks))
	for _, t := range page.Tasks {
		tasks = append(tasks, v1TaskOut(t))
	}
	writeJSON(w, http.StatusOK, map[string]any{"tasks": tasks, "gone": page.Gone, "seq": page.Seq, "more": page.More})
}

func (s *Server) v1Task(w http.ResponseWriter, r *http.Request) {
	t, err := s.V1.Task(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, r.PathValue("task"))
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, v1TaskOut(t))
}

func (s *Server) v1CreateTask(w http.ResponseWriter, r *http.Request) {
	var req struct {
		ID        string          `json:"id"`
		Text      string          `json:"text"`
		Due       *time.Time      `json:"due"`
		Geometry  json.RawMessage `json:"geometry"`
		Ref       *v1.MessageRef  `json:"ref"`
		Assignees []string        `json:"assignees"`
	}
	if !decode(w, r, &req) {
		return
	}
	ws := r.PathValue("ws")
	t, created, err := s.V1.CreateTask(r.Context(), ws, v1Who(r).Member.ID,
		v1.TaskInput{ID: req.ID, Text: req.Text, Due: req.Due, Geometry: req.Geometry, Ref: req.Ref, Assignees: req.Assignees})
	if err != nil {
		s.v1TaskFail(w, r, err)
		return
	}
	status := http.StatusOK
	if created {
		status = http.StatusCreated
		s.v1TasksChanged(ws, t)
	}
	writeJSON(w, status, v1TaskOut(t))
}

// v1OptTime is a time in a request: absent, null to clear, or a time.
type v1OptTime struct {
	set  bool
	time *time.Time
}

func (o *v1OptTime) UnmarshalJSON(b []byte) error {
	o.set = true
	return json.Unmarshal(b, &o.time)
}

func (s *Server) v1UpdateTask(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Text        *string         `json:"text"`
		Due         v1OptTime       `json:"due"`
		Geometry    json.RawMessage `json:"geometry"`
		Ref         *v1.MessageRef  `json:"ref"`
		Assignees   *[]string       `json:"assignees"`
		Cancelled   *bool           `json:"cancelled"`
		BaseVersion *int64          `json:"base_version"`
	}
	if !decode(w, r, &req) {
		return
	}
	if req.BaseVersion == nil {
		writeErr(w, http.StatusBadRequest, "invalid", "base_version is required")
		return
	}
	u := v1.TaskUpdate{Text: req.Text, SetDue: req.Due.set, Due: req.Due.time, Cancelled: req.Cancelled}
	if req.Assignees != nil {
		u.Assignees = append([]string{}, *req.Assignees...)
	}
	switch {
	case len(req.Geometry) > 0:
		u.Place = &v1.TaskPlace{Geometry: req.Geometry, Ref: req.Ref}
	case req.Ref != nil:
		writeErr(w, http.StatusBadRequest, "invalid", "ref changes together with geometry")
		return
	}
	ws := r.PathValue("ws")
	t, err := s.V1.UpdateTask(r.Context(), ws, v1Who(r).Member.ID, r.PathValue("task"), u, *req.BaseVersion)
	if err != nil {
		s.v1TaskFail(w, r, err)
		return
	}
	s.v1TasksChanged(ws, t)
	writeJSON(w, http.StatusOK, v1TaskOut(t))
}

func (s *Server) v1ReportTask(w http.ResponseWriter, r *http.Request) {
	var req struct {
		State     string           `json:"state"`
		Note      string           `json:"note"`
		Files     []v1.MessageFile `json:"files"`
		At        time.Time        `json:"at"`
		ClientNow time.Time        `json:"client_now"`
	}
	if !decode(w, r, &req) {
		return
	}
	ws, me := r.PathValue("ws"), v1Who(r).Member.ID
	t, err := s.V1.ReportTask(r.Context(), ws, me, r.PathValue("task"),
		v1.TaskReport{State: req.State, Note: req.Note, Files: req.Files, At: req.At, ClientNow: req.ClientNow})
	if err != nil {
		s.v1ChatFail(w, r, err, "")
		return
	}
	s.v1TasksChanged(ws, t)
	writeJSON(w, http.StatusOK, v1TaskOut(t))
}

// v1TaskFail maps the errors of giving and changing tasks (protocol 14.2).
func (s *Server) v1TaskFail(w http.ResponseWriter, r *http.Request, err error) {
	var stale v1.StaleTaskError
	var blind v1.CannotSeeError
	switch {
	case errors.As(err, &stale):
		writeJSON(w, http.StatusConflict, map[string]any{"error": "stale", "message": "the task has changed; here it is as it is now", "task": v1TaskOut(stale.Task)})
	case errors.As(err, &blind):
		writeJSON(w, http.StatusConflict, map[string]any{"error": "cannot_see", "message": "some of them cannot see this feature", "members": blind.Members})
	case errors.Is(err, v1.ErrUnknownRow):
		writeErr(w, http.StatusConflict, "unknown_row", "sync the feature first")
	default:
		s.v1Refused(w, r, err, perm.AssignTasks)
	}
}

// v1TasksChanged tells the connected members t concerns to read tasks
// again. A failure is only logged: clients read them on connecting too.
func (s *Server) v1TasksChanged(ws string, t v1.Task) {
	audience, err := s.V1.TaskAudience(context.Background(), ws, t.ID)
	if err != nil {
		s.logger().Warn("realtime: task audience", "err", err)
		return
	}
	concerns := make(map[string]bool, len(audience))
	for _, m := range audience {
		concerns[m] = true
	}
	b, _ := json.Marshal(map[string]any{"type": liveTasksChanged, "seq": t.Seq})
	s.Live.SendEach(ws, func(member string) []byte {
		if !concerns[member] {
			return nil
		}
		return b
	})
}
