package admin

import (
	"context"
	"strings"
	"testing"

	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// A team (protocol v1) whose leader lost their phone gets a new leader from
// the operator: the members list shows who, the audit log records it with
// no member as the one who did it, and only the two concerned are bumped.
func TestTeamLeaderByOperator(t *testing.T) {
	ctx := context.Background()
	db := open(t)
	v := db.V1()
	team, err := v.CreateWorkspace(ctx, "南山填图", "老王", "老王的手机", "")
	if err != nil {
		t.Fatal(err)
	}
	li, err := v.Join(ctx, team.Workspace.InviteCode, "小李", "小李的手机")
	if err != nil {
		t.Fatal(err)
	}
	zhang, err := v.Join(ctx, team.Workspace.InviteCode, "小张", "小张的手机")
	if err != nil {
		t.Fatal(err)
	}

	out, err := run(t, db, "teams")
	if err != nil || !strings.Contains(out, "南山填图") || !strings.Contains(out, "老王") {
		t.Fatalf("teams: %v\n%s", err, out)
	}
	if out, err := run(t, db, "workspaces"); err != nil || strings.Contains(out, "南山填图") {
		t.Fatalf("workspaces lists only the old kind: %v\n%s", err, out)
	}
	ref := team.Workspace.ID[:8]
	out, err = run(t, db, "team-members", ref)
	if err != nil || !strings.Contains(out, "小李") || !strings.Contains(out, "组长") {
		t.Fatalf("team-members: %v\n%s", err, out)
	}

	if _, err := run(t, db, "team-leader", ref, team.Member.ID); err == nil {
		t.Fatal("making the leader the leader again passed")
	}
	if _, err := run(t, db, "team-leader", ref, "nobody"); err == nil {
		t.Fatal("an unknown member passed")
	}
	if _, err := run(t, db, "team-leader", ref); err == nil {
		t.Fatal("a missing member passed")
	}
	if out, err := run(t, db, "team-leader", ref, li.Member.ID); err != nil || !strings.Contains(out, "小李") {
		t.Fatalf("team-leader: %v\n%s", err, out)
	}

	ws, err := v.Workspace(ctx, team.Workspace.ID)
	if err != nil || ws.Leader != li.Member.ID {
		t.Fatalf("leader is %q, want 小李 (%v)", ws.Leader, err)
	}
	log, err := v.Audit(ctx, ws.ID, li.Member.ID, 0, 10)
	if err != nil || len(log) == 0 || log[0].Action != v1.AuditTransferLeader || log[0].By != "" || log[0].Target != li.Member.ID {
		t.Fatalf("audit: %+v %v", log, err)
	}
	ms, err := v.Members(ctx, ws.ID)
	if err != nil {
		t.Fatal(err)
	}
	for _, m := range ms {
		bumped := m.AccessVersion > 1
		if want := m.ID != zhang.Member.ID; bumped != want {
			t.Fatalf("%s access_version %d", m.Nickname, m.AccessVersion)
		}
	}
	// The old leader is a plain member now and can't hand it back.
	if err := v.TransferLeader(ctx, ws.ID, team.Member.ID, team.Member.ID); err == nil {
		t.Fatal("the old leader still leads")
	}
	// The API never passes an empty actor; the store refuses it anyway.
	if err := v.TransferLeader(ctx, ws.ID, "", zhang.Member.ID); err == nil {
		t.Fatal("an empty actor transferred the leadership")
	}

	// Roles show by their names, not their IDs.
	surveyor, err := v.CreateRole(ctx, ws.ID, li.Member.ID, "记录员", 1, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := v.SetMemberRoles(ctx, ws.ID, li.Member.ID, zhang.Member.ID, []string{surveyor.ID}); err != nil {
		t.Fatal(err)
	}
	if out, err := run(t, db, "team-members", ref); err != nil || !strings.Contains(out, "记录员") || strings.Contains(out, surveyor.ID) {
		t.Fatalf("team-members, with role names: %v\n%s", err, out)
	}

	// Dissolved from the leader's phone, which then let go: the operator opens it again.
	if _, err := run(t, db, "team-reopen", ref); err == nil {
		t.Fatal("reopening an open team passed")
	}
	archived := true
	if _, err := v.UpdateWorkspace(ctx, ws.ID, li.Member.ID, v1.WorkspaceUpdate{Archived: &archived}); err != nil {
		t.Fatal(err)
	}
	if out, err := run(t, db, "teams"); err != nil || !strings.Contains(out, "已归档") {
		t.Fatalf("teams after dissolving: %v\n%s", err, out)
	}
	// Still led by the member whose phone dissolved it: the operator is told to hand it on.
	if out, err := run(t, db, "team-reopen", ref); err != nil || !strings.Contains(out, "南山填图") || !strings.Contains(out, "team-leader") || !strings.Contains(out, "小李") {
		t.Fatalf("team-reopen: %v\n%s", err, out)
	}
	if ws, err := v.Workspace(ctx, ws.ID); err != nil || ws.ArchivedAt != nil {
		t.Fatalf("still archived: %+v %v", ws, err)
	}
}
