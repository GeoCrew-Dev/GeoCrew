package admin

import (
	"context"
	"errors"
	"fmt"
	"io"
	"strings"
	"text/tabwriter"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store/sqldb"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Teams are protocol v1 workspaces, the ones the phones share and join
// now. Only what an operator needs when a leader lost their phone is here
// (protocol 5.1): list them, list their members, hand the leadership on.

func teamStore(st store.Store) (*sqldb.V1, error) {
	db, ok := st.(interface{ V1() *sqldb.V1 })
	if !ok {
		return nil, errors.New("这个数据库不支持团队命令")
	}
	return db.V1(), nil
}

func listTeams(ctx context.Context, v *sqldb.V1, out io.Writer) error {
	all, err := v.Summaries(ctx)
	if err != nil {
		return err
	}
	if len(all) == 0 {
		fmt.Fprintln(out, "还没有团队")
		return nil
	}
	tw := tabwriter.NewWriter(out, 0, 4, 2, ' ', 0)
	fmt.Fprintln(tw, "ID\t名称\t成员\t组长\t记录\t创建时间")
	for _, t := range all {
		name := t.Workspace.Name
		if t.Workspace.ArchivedAt != nil {
			name += "（已归档）"
		}
		fmt.Fprintf(tw, "%s\t%s\t%d\t%s\t%d\t%s\n", t.Workspace.ID, name, t.Members, t.Leader, t.Rows,
			t.Workspace.CreatedAt.Local().Format(time.DateTime))
	}
	return tw.Flush()
}

func listTeamMembers(ctx context.Context, v *sqldb.V1, ws v1.Workspace, out io.Writer) error {
	ms, err := v.Members(ctx, ws.ID)
	if err != nil {
		return err
	}
	// Members carry their roles' IDs; the operator reads the names.
	roles, err := v.Roles(ctx, ws.ID)
	if err != nil {
		return err
	}
	names := map[string]string{}
	for _, r := range roles {
		names[r.ID] = r.Name
	}
	fmt.Fprintf(out, "「%s」\n", ws.Name)
	tw := tabwriter.NewWriter(out, 0, 4, 2, ' ', 0)
	fmt.Fprintln(tw, "ID\t昵称\t身份\t加入时间")
	for _, m := range ms {
		var named []string
		for _, id := range m.Roles {
			if n := names[id]; n != "" {
				id = n
			}
			named = append(named, id)
		}
		shown := strings.Join(named, "、")
		if m.ID == ws.Leader {
			shown = "组长"
		} else if shown == "" {
			shown = "-"
		}
		fmt.Fprintf(tw, "%s\t%s\t%s\t%s\n", m.ID, m.Nickname, shown, m.JoinedAt.Local().Format(time.DateTime))
	}
	return tw.Flush()
}

func transferTeamLeader(ctx context.Context, v *sqldb.V1, ws v1.Workspace, m v1.Member, out io.Writer) error {
	if m.ID == ws.Leader {
		return fmt.Errorf("%s 已经是「%s」的组长", m.Nickname, ws.Name)
	}
	if err := v.AdminTransferLeader(ctx, ws.ID, m.ID); err != nil {
		return err
	}
	fmt.Fprintf(out, "已把「%s」的组长转给 %s，记进了操作日志；组员的手机下次同步时生效\n", ws.Name, m.Nickname)
	return nil
}

// reopenTeam undoes a dissolve (protocol 5.1: archived), which the leader's
// phone can't: it let go of the team when dissolving it.
func reopenTeam(ctx context.Context, v *sqldb.V1, ws v1.Workspace, out io.Writer) error {
	if ws.ArchivedAt == nil {
		return fmt.Errorf("「%s」没有解散，不用重新打开", ws.Name)
	}
	open := false
	if _, err := v.UpdateWorkspace(ctx, ws.ID, ws.Leader, v1.WorkspaceUpdate{Archived: &open}); err != nil {
		return err
	}
	fmt.Fprintf(out, "已重新打开「%s」；组员的手机下次同步时就能接着改\n", ws.Name)
	// The leader is still the one whose phone dissolved it and let go: nobody can manage the team until it is handed on.
	leader := ws.Leader
	if ms, err := v.Members(ctx, ws.ID); err == nil {
		for _, m := range ms {
			if m.ID == ws.Leader {
				leader = m.Nickname
			}
		}
	}
	fmt.Fprintf(out, "组长还是 %s，解散团队的那台手机已经不在团队里了。请接着把组长转给还在用的队友：admin team-leader %s <成员 ID>\n", leader, ws.ID)
	return nil
}

func findTeam(ctx context.Context, v *sqldb.V1, ref string) (v1.Workspace, error) {
	all, err := v.Summaries(ctx)
	if err != nil {
		return v1.Workspace{}, err
	}
	var hit []v1.Workspace
	for _, t := range all {
		if t.Workspace.ID == ref {
			return t.Workspace, nil
		}
		if ref != "" && strings.HasPrefix(t.Workspace.ID, ref) {
			hit = append(hit, t.Workspace)
		}
	}
	switch len(hit) {
	case 1:
		return hit[0], nil
	case 0:
		return v1.Workspace{}, fmt.Errorf("找不到团队 %q", ref)
	default:
		return v1.Workspace{}, fmt.Errorf("%q 对应多个团队，请多写几位", ref)
	}
}

func findTeamMember(ctx context.Context, v *sqldb.V1, ws v1.Workspace, ref string) (v1.Member, error) {
	ms, err := v.Members(ctx, ws.ID)
	if err != nil {
		return v1.Member{}, err
	}
	var hit []v1.Member
	for _, m := range ms {
		if m.ID == ref {
			return m, nil
		}
		if ref != "" && strings.HasPrefix(m.ID, ref) {
			hit = append(hit, m)
		}
	}
	switch len(hit) {
	case 1:
		return hit[0], nil
	case 0:
		return v1.Member{}, fmt.Errorf("「%s」里没有成员 %q", ws.Name, ref)
	default:
		return v1.Member{}, fmt.Errorf("%q 对应多个成员，请多写几位", ref)
	}
}
