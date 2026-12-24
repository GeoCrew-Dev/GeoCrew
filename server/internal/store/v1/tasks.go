package v1

import (
	"context"
	"encoding/json"
	"errors"
	"time"
)

// Tasks (protocol v1 section 14): a place or a feature given to members, who
// report how far they are. Tasks are no rows: they are in no layer.

// How far an assignee is (protocol 14.1).
const (
	TaskSent  = "sent"  // given, not seen yet
	TaskSeen  = "seen"  // seen on a device
	TaskDoing = "doing" // on it
	TaskDone  = "done"
)

// Limits of tasks (protocol 14.2, 14.3, 14.4).
const (
	MaxTaskText      = 2000
	MaxTaskAssignees = 100
	MaxTasksPage     = 500
	DefaultTasksPage = 200
)

// Task is a task as one member sees it. Geometry is GeoJSON in WGS84, nil for
// a feature without one, or when Ref is hidden from the reader. CanEdit is the
// reader's.
type Task struct {
	ID          string
	Seq         int64
	Version     int64
	By          string
	At          time.Time
	EditedAt    *time.Time
	Text        string
	Due         *time.Time
	Geometry    json.RawMessage
	Ref         *MessageRef
	CancelledAt *time.Time
	CanEdit     bool
	Assignees   []TaskAssignee
}

// TaskAssignee is how far one member is with a task. Note and Files are for
// that member and those who may change the task only.
type TaskAssignee struct {
	Member string
	State  string
	At     *time.Time
	Note   string
	Files  []MessageFile
}

// TaskInput gives a task.
type TaskInput struct {
	ID        string
	Text      string
	Due       *time.Time
	Geometry  json.RawMessage
	Ref       *MessageRef
	Assignees []string
}

// TaskUpdate changes a task; nil fields stay as they are.
type TaskUpdate struct {
	Text *string
	// Due, when SetDue, replaces the due time; nil takes it away.
	SetDue bool
	Due    *time.Time
	// Place, when set, replaces the geometry and the feature together.
	Place     *TaskPlace
	Assignees []string
	Cancelled *bool
}

// TaskPlace is where a task is: a geometry, and the feature it was taken from.
type TaskPlace struct {
	Geometry json.RawMessage
	Ref      *MessageRef
}

// TaskReport is what an assignee reports. At is by the phone's clock, which
// read ClientNow when it sent this; zero times mean now.
type TaskReport struct {
	State     string
	Note      string
	Files     []MessageFile
	At        time.Time
	ClientNow time.Time
}

// TaskPage is the tasks that changed after a seq (protocol 14.4). Gone are
// those once given to the reader, who no longer sees them.
type TaskPage struct {
	Tasks []Task
	Gone  []string
	Seq   int64
	More  bool
}

// ErrUnknownRow means a task names a feature the server does not have, or
// that its giver cannot see (409 unknown_row).
var ErrUnknownRow = errors.New("the server does not have this feature")

// CannotSeeError names the assignees who cannot see the feature (409 cannot_see).
type CannotSeeError struct{ Members []string }

func (e CannotSeeError) Error() string { return "assignees cannot see the feature" }

// StaleTaskError is a refused change and the task as it stands (409 stale).
type StaleTaskError struct{ Task Task }

func (e StaleTaskError) Error() string { return "stale task" }

// Tasks is the storage of protocol section 14.
type Tasks interface {
	// CreateTask gives a task (assign_tasks); the same id again gives the one
	// made before and created false.
	CreateTask(ctx context.Context, workspaceID, actor string, in TaskInput) (t Task, created bool, err error)
	// UpdateTask changes a task from baseVersion: its giver, the leader, or
	// one with assign_tasks who outranks the giver.
	UpdateTask(ctx context.Context, workspaceID, actor, id string, u TaskUpdate, baseVersion int64) (Task, error)
	// ReportTask records how far actor, an assignee, is. A report older than
	// the one kept changes nothing.
	ReportTask(ctx context.Context, workspaceID, actor, id string, r TaskReport) (Task, error)
	// Task is one task as actor sees it; store.ErrNotFound when they do not.
	Task(ctx context.Context, workspaceID, actor, id string) (Task, error)
	// Tasks is a page of what changed after seq after, oldest change first.
	Tasks(ctx context.Context, workspaceID, actor string, after int64, limit int) (TaskPage, error)
	// TaskAudience is who a change of the task concerns: those who see it now,
	// and those it was given to before.
	TaskAudience(ctx context.Context, workspaceID, id string) ([]string, error)
}
