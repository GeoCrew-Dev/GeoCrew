package sqldb

import (
	"context"

	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Summaries sums up every team, for the operator console and metrics.
func (v *V1) Summaries(ctx context.Context) ([]v1.Summary, error) {
	rows, err := v.d.db.QueryContext(ctx, v1WorkspaceSelect+` ORDER BY created_at, id`)
	if err != nil {
		return nil, err
	}
	var out []v1.Summary
	for rows.Next() {
		ws, err := scanV1Workspace(rows)
		if err != nil {
			rows.Close()
			return nil, err
		}
		out = append(out, v1.Summary{Workspace: ws})
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}
	for i := range out {
		s := &out[i]
		id := s.Workspace.ID
		if err := v.d.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM v1_members WHERE workspace_id = ? AND removed_at = ''`, id).Scan(&s.Members); err != nil {
			return nil, err
		}
		var leader []string
		if err := scanStrings(ctx, v.d.db, &leader, `SELECT nickname FROM v1_members WHERE workspace_id = ? AND id = ?`, id, s.Workspace.Leader); err != nil {
			return nil, err
		}
		if len(leader) > 0 {
			s.Leader = leader[0]
		}
		// The records: rows not deleted, a restored one among them; attachments are not records of their own.
		if err := v.d.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM v1_rows WHERE workspace_id = ? AND layer_id <> ? AND (deleted = '' OR deleted LIKE ?)`,
			id, v1.TableAttachments, `%"value":false%`).Scan(&s.Rows); err != nil {
			return nil, err
		}
		if err := v.d.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM v1_changes WHERE workspace_id = ?`, id).Scan(&s.Changes); err != nil {
			return nil, err
		}
		var seen []string
		if err := scanStrings(ctx, v.d.db, &seen, `SELECT last_seen_at FROM v1_devices WHERE workspace_id = ? AND last_seen_at <> ''`, id); err != nil {
			return nil, err
		}
		for _, t := range seen {
			if at := parseTime(t); at.After(s.LastSeen) {
				s.LastSeen = at
			}
		}
	}
	return out, nil
}

// CountTeams counts the teams stored, for the metrics: every scrape asks, so it sums nothing up.
func (v *V1) CountTeams(ctx context.Context) (int, error) {
	var n int
	err := v.d.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM v1_workspaces`).Scan(&n)
	return n, err
}

func scanStrings(ctx context.Context, q querier, out *[]string, query string, args ...any) error {
	rows, err := q.QueryContext(ctx, query, args...)
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var s string
		if err := rows.Scan(&s); err != nil {
			return err
		}
		*out = append(*out, s)
	}
	return rows.Err()
}
