// Package sqlite is the default Store backend: one SQLite file, pure Go
// driver (no CGO), suitable for teams of up to a few hundred members. The
// queries live in package sqldb; this package supplies the SQLite dialect.
package sqlite

import (
	"context"
	"database/sql"
	"fmt"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store/sqldb"

	_ "modernc.org/sqlite" // registers the "sqlite" driver
)

// DB is the shared SQL store opened on SQLite.
type DB = sqldb.DB

// Open opens (or creates) the database at path and migrates it.
// Use ":memory:" for tests.
func Open(path string) (*DB, error) {
	d, _, err := opened(path)
	return d, err
}

// opened is Open, and the connection it writes on.
func opened(path string) (*DB, *sql.DB, error) {
	dsn := "file:" + path + "?_pragma=busy_timeout(5000)&_pragma=foreign_keys(1)"
	if path != ":memory:" {
		dsn += "&_pragma=journal_mode(WAL)&_pragma=synchronous(NORMAL)"
	}
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, nil, err
	}
	// SQLite has a single writer; one connection to write on keeps transactions
	// simple and is plenty for field-team traffic. It also serialises every transaction,
	// so the dialect needs no row locks.
	db.SetMaxOpenConns(1)
	d, err := sqldb.New(context.Background(), db, dialect())
	if err != nil {
		db.Close()
		return nil, nil, err
	}
	if path == ":memory:" {
		return d, db, nil // each connection would be a database of its own
	}
	// In WAL mode reading waits for no writer: a phone that pulls does not
	// queue behind fifty that send what they collected in days offline.
	read, err := sql.Open("sqlite", dsn+"&_pragma=query_only(1)")
	if err != nil {
		db.Close()
		return nil, nil, err
	}
	read.SetMaxOpenConns(readers)
	read.SetMaxIdleConns(readers)
	d.ReadFrom(read)
	return d, db, nil
}

// readers is how many connections read at a time.
const readers = 4

func dialect() sqldb.Dialect {
	return sqldb.Dialect{
		Name:       "sqlite",
		Migrations: migrations,
		Version: func(ctx context.Context, db *sql.DB) (int, error) {
			var v int
			err := db.QueryRowContext(ctx, "PRAGMA user_version").Scan(&v)
			return v, err
		},
		Migrate: func(ctx context.Context, tx *sql.Tx, n int, m string) (bool, error) {
			if _, err := tx.ExecContext(ctx, m); err != nil {
				return false, err
			}
			_, err := tx.ExecContext(ctx, fmt.Sprintf("PRAGMA user_version = %d", n))
			return err == nil, err
		},
		// A compacted copy, safe while the server is running.
		Backup: func(ctx context.Context, db *sql.DB, dest string) error {
			_, err := db.ExecContext(ctx, `VACUUM INTO ?`, dest)
			return err
		},
	}
}

// migrations are applied in order; PRAGMA user_version records progress.
// Never edit an applied migration: append a new one here and the matching
// one to package postgres.
var migrations = []string{
	`CREATE TABLE workspaces (
		id          TEXT PRIMARY KEY,
		name        TEXT NOT NULL,
		invite_code TEXT NOT NULL UNIQUE,
		created_at  TEXT NOT NULL,
		last_seq    INTEGER NOT NULL DEFAULT 0
	);
	CREATE TABLE members (
		id           TEXT PRIMARY KEY,
		workspace_id TEXT NOT NULL REFERENCES workspaces(id),
		nickname     TEXT NOT NULL,
		role         TEXT NOT NULL,
		token_hash   TEXT NOT NULL UNIQUE,
		joined_at    TEXT NOT NULL,
		revoked      INTEGER NOT NULL DEFAULT 0
	);
	CREATE INDEX members_ws ON members(workspace_id);
	CREATE TABLE features (
		workspace_id TEXT NOT NULL REFERENCES workspaces(id),
		id           TEXT NOT NULL,
		seq          INTEGER NOT NULL,
		version      INTEGER NOT NULL,
		updated_at   TEXT NOT NULL,
		updated_by   TEXT NOT NULL,
		deleted      INTEGER NOT NULL,
		geometry     TEXT NOT NULL,
		properties   TEXT NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE UNIQUE INDEX features_seq ON features(workspace_id, seq);
	CREATE TABLE feature_history (
		workspace_id TEXT NOT NULL,
		id           TEXT NOT NULL,
		seq          INTEGER NOT NULL,
		version      INTEGER NOT NULL,
		updated_at   TEXT NOT NULL,
		updated_by   TEXT NOT NULL,
		deleted      INTEGER NOT NULL,
		geometry     TEXT NOT NULL,
		properties   TEXT NOT NULL,
		replaced_at  TEXT NOT NULL
	);
	CREATE INDEX feature_history_id ON feature_history(workspace_id, id);
	CREATE TABLE files (
		workspace_id TEXT NOT NULL REFERENCES workspaces(id),
		sha256       TEXT NOT NULL,
		size         INTEGER NOT NULL,
		content_type TEXT NOT NULL,
		created_at   TEXT NOT NULL,
		created_by   TEXT NOT NULL,
		PRIMARY KEY (workspace_id, sha256)
	);`,
	`ALTER TABLE workspaces ADD COLUMN settings TEXT NOT NULL DEFAULT '{}';
	ALTER TABLE workspaces ADD COLUMN settings_version INTEGER NOT NULL DEFAULT 0;`,
	`ALTER TABLE workspaces ADD COLUMN comment_seq INTEGER NOT NULL DEFAULT 0;
	CREATE TABLE comments (
		workspace_id TEXT NOT NULL REFERENCES workspaces(id),
		id           TEXT NOT NULL,
		seq          INTEGER NOT NULL,
		feature_id   TEXT NOT NULL,
		body         TEXT NOT NULL,
		at_lng       REAL,
		at_lat       REAL,
		author_id    TEXT NOT NULL,
		created_at   TEXT NOT NULL,
		deleted      INTEGER NOT NULL DEFAULT 0,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE UNIQUE INDEX comments_seq ON comments(workspace_id, seq);`,
	`CREATE TABLE push_targets (
		workspace_id TEXT NOT NULL REFERENCES workspaces(id),
		member_id    TEXT NOT NULL REFERENCES members(id),
		endpoint     TEXT NOT NULL,
		events       TEXT NOT NULL,
		updated_at   TEXT NOT NULL,
		PRIMARY KEY (workspace_id, member_id)
	);`,
	`ALTER TABLE push_targets ADD COLUMN p256dh TEXT NOT NULL DEFAULT '';
	ALTER TABLE push_targets ADD COLUMN auth TEXT NOT NULL DEFAULT '';`,
	`ALTER TABLE members ADD COLUMN last_seen TEXT NOT NULL DEFAULT '';`,
	`ALTER TABLE comments ADD COLUMN urgent INTEGER NOT NULL DEFAULT 0;`,
	`CREATE TABLE view_links (
		token_hash   TEXT PRIMARY KEY,
		workspace_id TEXT NOT NULL REFERENCES workspaces(id),
		member_id    TEXT NOT NULL REFERENCES members(id),
		created_at   TEXT NOT NULL,
		expires_unix INTEGER NOT NULL
	);
	CREATE INDEX view_links_member ON view_links(member_id, expires_unix);`,
	`ALTER TABLE comments ADD COLUMN roll_call INTEGER NOT NULL DEFAULT 0;
	ALTER TABLE comments ADD COLUMN answer_to TEXT NOT NULL DEFAULT '';`,
	`ALTER TABLE comments ADD COLUMN back_by_unix INTEGER NOT NULL DEFAULT 0;
	ALTER TABLE comments ADD COLUMN back_from TEXT NOT NULL DEFAULT '';
	ALTER TABLE comments ADD COLUMN overdue_sent INTEGER NOT NULL DEFAULT 0;
	CREATE INDEX comments_outing ON comments(back_by_unix) WHERE back_by_unix > 0 AND overdue_sent = 0;`,
	`ALTER TABLE workspaces ADD COLUMN archived_at TEXT NOT NULL DEFAULT '';`,
	`ALTER TABLE view_links ADD COLUMN kind TEXT NOT NULL DEFAULT 'view';`,
	// Protocol v1 (package v1): workspaces, members with a token per device,
	// roles. It sits next to the v0 tables until the API moves to v1 (M3).
	`CREATE TABLE v1_workspaces (
		id          TEXT PRIMARY KEY,
		name        TEXT NOT NULL,
		invite_code TEXT NOT NULL UNIQUE,
		leader      TEXT NOT NULL,
		created_at  TEXT NOT NULL,
		archived_at TEXT NOT NULL DEFAULT '',
		last_seq    INTEGER NOT NULL DEFAULT 0
	);
	CREATE TABLE v1_members (
		workspace_id   TEXT NOT NULL REFERENCES v1_workspaces(id),
		id             TEXT PRIMARY KEY,
		nickname       TEXT NOT NULL,
		joined_at      TEXT NOT NULL,
		removed_at     TEXT NOT NULL DEFAULT '',
		access_version INTEGER NOT NULL DEFAULT 1
	);
	CREATE INDEX v1_members_ws ON v1_members(workspace_id, joined_at);
	CREATE TABLE v1_roles (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT NOT NULL,
		name         TEXT NOT NULL,
		position     INTEGER NOT NULL,
		permissions  TEXT NOT NULL,
		version      INTEGER NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE TABLE v1_devices (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT PRIMARY KEY,
		member_id    TEXT NOT NULL REFERENCES v1_members(id),
		name         TEXT NOT NULL,
		token_hash   TEXT NOT NULL UNIQUE,
		created_at   TEXT NOT NULL,
		last_seen_at TEXT NOT NULL DEFAULT '',
		revoked_at   TEXT NOT NULL DEFAULT ''
	);
	CREATE INDEX v1_devices_member ON v1_devices(member_id);
	CREATE TABLE v1_member_roles (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		member_id    TEXT NOT NULL REFERENCES v1_members(id),
		role_id      TEXT NOT NULL,
		PRIMARY KEY (workspace_id, member_id, role_id),
		FOREIGN KEY (workspace_id, role_id) REFERENCES v1_roles(workspace_id, id)
	);`,
	// Protocol v1: transfer codes for a member's new phone, and the audit log.
	`ALTER TABLE v1_workspaces ADD COLUMN audit_seq INTEGER NOT NULL DEFAULT 0;
	CREATE TABLE v1_transfer_codes (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		code_hash    TEXT PRIMARY KEY,
		member_id    TEXT NOT NULL REFERENCES v1_members(id),
		created_by   TEXT NOT NULL,
		created_at   TEXT NOT NULL,
		expires_at   TEXT NOT NULL,
		used_at      TEXT NOT NULL DEFAULT ''
	);
	CREATE INDEX v1_transfer_codes_member ON v1_transfer_codes(member_id);
	CREATE TABLE v1_audit (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           INTEGER NOT NULL,
		at           TEXT NOT NULL,
		by_member    TEXT NOT NULL,
		action       TEXT NOT NULL,
		target       TEXT NOT NULL,
		detail       TEXT NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);`,
	// Protocol v1: shared layers (schema and merged properties) and their per-role overrides.
	`CREATE TABLE v1_layers (
		workspace_id   TEXT NOT NULL REFERENCES v1_workspaces(id),
		id             TEXT NOT NULL,
		geometry_type  TEXT NOT NULL,
		crs            TEXT NOT NULL,
		fields         TEXT NOT NULL,
		retired        TEXT NOT NULL,
		schema_version INTEGER NOT NULL,
		props          TEXT NOT NULL,
		deleted        TEXT NOT NULL DEFAULT '',
		created_by     TEXT NOT NULL,
		seq            INTEGER NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE INDEX v1_layers_seq ON v1_layers(workspace_id, seq);
	CREATE TABLE v1_layer_overrides (
		workspace_id TEXT NOT NULL,
		layer_id     TEXT NOT NULL,
		role_id      TEXT NOT NULL,
		permissions  TEXT NOT NULL,
		PRIMARY KEY (workspace_id, layer_id, role_id),
		FOREIGN KEY (workspace_id, layer_id) REFERENCES v1_layers(workspace_id, id),
		FOREIGN KEY (workspace_id, role_id) REFERENCES v1_roles(workspace_id, id)
	);`,
	// Protocol v1: rows merged field by field, every change kept, and the conflict records.
	`CREATE TABLE v1_rows (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		layer_id     TEXT NOT NULL,
		id           TEXT NOT NULL,
		owner        TEXT NOT NULL,
		fields       TEXT NOT NULL,
		deleted      TEXT NOT NULL DEFAULT '',
		conflicted   INTEGER NOT NULL DEFAULT 0,
		seq          INTEGER NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE INDEX v1_rows_seq ON v1_rows(workspace_id, seq);
	CREATE TABLE v1_changes (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT NOT NULL,
		row_id       TEXT NOT NULL,
		seq          INTEGER NOT NULL,
		by_member    TEXT NOT NULL,
		at           TEXT NOT NULL,
		body         TEXT NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE INDEX v1_changes_row ON v1_changes(workspace_id, row_id, seq);
	CREATE TABLE v1_conflicts (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT NOT NULL,
		layer_id     TEXT NOT NULL,
		row_id       TEXT NOT NULL,
		seq          INTEGER NOT NULL,
		kind         TEXT NOT NULL,
		field        TEXT NOT NULL,
		kept         TEXT NOT NULL,
		lost         TEXT NOT NULL,
		resolved     INTEGER NOT NULL DEFAULT 0,
		update_seq   INTEGER NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE INDEX v1_conflicts_seq ON v1_conflicts(workspace_id, update_seq);
	CREATE INDEX v1_conflicts_row ON v1_conflicts(workspace_id, row_id, resolved);`,
	// Protocol v1: attachment files by hash, and uploads on their way in.
	`CREATE TABLE v1_files (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		sha256       TEXT NOT NULL,
		size         INTEGER NOT NULL,
		type         TEXT NOT NULL,
		created_at   TEXT NOT NULL,
		created_by   TEXT NOT NULL,
		PRIMARY KEY (workspace_id, sha256)
	);
	CREATE TABLE v1_uploads (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT PRIMARY KEY,
		member_id    TEXT NOT NULL,
		sha256       TEXT NOT NULL,
		size         INTEGER NOT NULL,
		type         TEXT NOT NULL,
		received     INTEGER NOT NULL,
		updated_at   TEXT NOT NULL,
		created_at   TEXT NOT NULL
	);
	CREATE UNIQUE INDEX v1_uploads_member_file ON v1_uploads(workspace_id, member_id, sha256);
	CREATE INDEX v1_uploads_updated ON v1_uploads(updated_at);`,
	// Whether members keep the workspace on their phones (protocol 5.1).
	`ALTER TABLE v1_workspaces ADD COLUMN member_storage TEXT NOT NULL DEFAULT 'local';`,
	// Workspace types replace member_storage (protocol 4.8, 4.9; ADR 0019):
	// members of an online workspace keep nothing, and phones put team-kept
	// layers away after keep_lease_days without the server.
	`ALTER TABLE v1_workspaces ADD COLUMN keep_lease_days INTEGER NOT NULL DEFAULT 3;
	UPDATE v1_roles SET permissions = json_set(permissions, '$.keep_rows', 'none'), version = version + 1
		WHERE id = 'member' AND workspace_id IN (SELECT id FROM v1_workspaces WHERE member_storage = 'online');
	UPDATE v1_members SET access_version = access_version + 1
		WHERE workspace_id IN (SELECT id FROM v1_workspaces WHERE member_storage = 'online');`,
	// Chat (protocol 11, ADR 0022): channels and direct messages, their
	// messages numbered per workspace, reactions and read positions.
	`ALTER TABLE v1_workspaces ADD COLUMN member_dms INTEGER NOT NULL DEFAULT 1;
	ALTER TABLE v1_workspaces ADD COLUMN last_message_seq INTEGER NOT NULL DEFAULT 0;
	CREATE TABLE v1_channels (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT NOT NULL,
		kind         TEXT NOT NULL,
		name         TEXT NOT NULL,
		name_key     TEXT NOT NULL,
		view_roles   TEXT,
		send_roles   TEXT,
		member_a     TEXT NOT NULL DEFAULT '',
		member_b     TEXT NOT NULL DEFAULT '',
		version      INTEGER NOT NULL,
		created_at   TEXT NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE UNIQUE INDEX v1_channels_name ON v1_channels(workspace_id, name_key) WHERE kind = 'channel';
	CREATE TABLE v1_messages (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT NOT NULL,
		channel_id   TEXT NOT NULL,
		seq          INTEGER NOT NULL,
		author       TEXT NOT NULL,
		at           TEXT NOT NULL,
		body         TEXT NOT NULL,
		edited_at    TEXT NOT NULL DEFAULT '',
		deleted      INTEGER NOT NULL DEFAULT 0,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE INDEX v1_messages_seq ON v1_messages(workspace_id, channel_id, seq);
	CREATE TABLE v1_reactions (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		message_id   TEXT NOT NULL,
		emoji        TEXT NOT NULL,
		member_id    TEXT NOT NULL,
		at           TEXT NOT NULL,
		PRIMARY KEY (workspace_id, message_id, emoji, member_id)
	);
	CREATE TABLE v1_reads (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		channel_id   TEXT NOT NULL,
		member_id    TEXT NOT NULL,
		seq          INTEGER NOT NULL,
		PRIMARY KEY (workspace_id, channel_id, member_id)
	);`,
	// The team's AI model service (protocol 13): its settings, members' own
	// quotas and each member's use a month. Conversations are not kept.
	`CREATE TABLE v1_ai (
		workspace_id   TEXT PRIMARY KEY REFERENCES v1_workspaces(id),
		enabled        INTEGER NOT NULL,
		base_url       TEXT NOT NULL,
		model          TEXT NOT NULL,
		api_key        TEXT NOT NULL,
		monthly_tokens INTEGER,
		max_tokens     INTEGER NOT NULL,
		updated_at     TEXT NOT NULL
	);
	CREATE TABLE v1_ai_quotas (
		workspace_id   TEXT NOT NULL REFERENCES v1_workspaces(id),
		member_id      TEXT NOT NULL,
		monthly_tokens INTEGER NOT NULL,
		PRIMARY KEY (workspace_id, member_id)
	);
	CREATE TABLE v1_ai_usage (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		member_id    TEXT NOT NULL,
		month        TEXT NOT NULL,
		requests     INTEGER NOT NULL,
		tokens       INTEGER NOT NULL,
		PRIMARY KEY (workspace_id, member_id, month)
	);`,
	// The leader's record of what members ask (protocol 13.3): off unless
	// the leader turns it on, kept for log_days.
	`ALTER TABLE v1_ai ADD COLUMN log_enabled INTEGER NOT NULL DEFAULT 0;
	ALTER TABLE v1_ai ADD COLUMN log_days INTEGER NOT NULL DEFAULT 7;
	ALTER TABLE v1_ai ADD COLUMN log_since TEXT;
	CREATE TABLE v1_ai_logs (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT NOT NULL,
		member_id    TEXT NOT NULL,
		at           TEXT NOT NULL,
		request      TEXT NOT NULL,
		reply        TEXT NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE INDEX v1_ai_logs_at ON v1_ai_logs (workspace_id, at);`,
	// A role's layer defaults (protocol 4.4): its override on every layer without one of its own.
	`ALTER TABLE v1_roles ADD COLUMN layer_defaults TEXT NOT NULL DEFAULT '{}';`,
	// Tasks (protocol 14), numbered per workspace. An assignee taken off a task
	// keeps their report (removed), and is told the task is gone.
	`ALTER TABLE v1_workspaces ADD COLUMN last_task_seq INTEGER NOT NULL DEFAULT 0;
	CREATE TABLE v1_tasks (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT NOT NULL,
		seq          INTEGER NOT NULL,
		version      INTEGER NOT NULL,
		by_member    TEXT NOT NULL,
		at           TEXT NOT NULL,
		edited_at    TEXT NOT NULL DEFAULT '',
		cancelled_at TEXT NOT NULL DEFAULT '',
		body         TEXT NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE INDEX v1_tasks_seq ON v1_tasks(workspace_id, seq);
	CREATE TABLE v1_task_members (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		task_id      TEXT NOT NULL,
		member_id    TEXT NOT NULL,
		position     INTEGER NOT NULL,
		state        TEXT NOT NULL,
		at           TEXT NOT NULL DEFAULT '',
		body         TEXT NOT NULL DEFAULT '{}',
		removed      INTEGER NOT NULL DEFAULT 0,
		PRIMARY KEY (workspace_id, task_id, member_id)
	);`,
	// Calls for help, roll calls and outings (protocol 11.6): what a message of
	// the lobby carries besides, and one answer per member.
	`CREATE TABLE v1_calls (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		message_id   TEXT NOT NULL,
		kind         TEXT NOT NULL,
		due          TEXT NOT NULL DEFAULT '',
		late_at      TEXT NOT NULL DEFAULT '',
		ended_at     TEXT NOT NULL DEFAULT '',
		ended_by     TEXT NOT NULL DEFAULT '',
		body         TEXT NOT NULL,
		PRIMARY KEY (workspace_id, message_id)
	);
	CREATE INDEX v1_calls_due ON v1_calls(due) WHERE due <> '' AND late_at = '' AND ended_at = '';
	CREATE TABLE v1_call_answers (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		message_id   TEXT NOT NULL,
		member_id    TEXT NOT NULL,
		state        TEXT NOT NULL,
		at           TEXT NOT NULL,
		body         TEXT NOT NULL DEFAULT '{}',
		PRIMARY KEY (workspace_id, message_id, member_id)
	);`,
	// Reviews (protocol 15), numbered per workspace: the layers under review,
	// and the rows someone reviewed. Rows without one are still to be reviewed.
	`ALTER TABLE v1_workspaces ADD COLUMN last_review_seq INTEGER NOT NULL DEFAULT 0;
	CREATE TABLE v1_review_layers (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		layer_id     TEXT NOT NULL,
		PRIMARY KEY (workspace_id, layer_id)
	);
	CREATE TABLE v1_reviews (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		row_id       TEXT NOT NULL,
		layer_id     TEXT NOT NULL,
		seq          INTEGER NOT NULL,
		state        TEXT NOT NULL,
		verdict      TEXT NOT NULL DEFAULT '',
		PRIMARY KEY (workspace_id, row_id)
	);
	CREATE INDEX v1_reviews_seq ON v1_reviews(workspace_id, seq);`,
	// When a row was collected (protocol 8.2, made_at): kept once, as its fields'
	// times move with every edit. '' on rows from before: worked out from those.
	`ALTER TABLE v1_rows ADD COLUMN made_at TEXT NOT NULL DEFAULT '';`,
	// Read-only tokens for desktop GIS (protocol 17), and the rows of one layer
	// in order without going through the others'.
	`CREATE TABLE v1_ogc_tokens (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT PRIMARY KEY,
		member_id    TEXT NOT NULL,
		name         TEXT NOT NULL,
		token_hash   TEXT NOT NULL UNIQUE,
		created_at   TEXT NOT NULL,
		last_used_at TEXT NOT NULL DEFAULT '',
		revoked_at   TEXT NOT NULL DEFAULT ''
	);
	CREATE INDEX v1_ogc_tokens_member ON v1_ogc_tokens(workspace_id, member_id);
	CREATE INDEX v1_rows_layer ON v1_rows(workspace_id, layer_id, id);
	CREATE INDEX v1_rows_layer_seq ON v1_rows(workspace_id, layer_id, seq);`,
	// AI links (protocol 18): what AI tools sign in with; and whether the leader
	// lets them write.
	`ALTER TABLE v1_workspaces ADD COLUMN ai_write INTEGER NOT NULL DEFAULT 0;
	CREATE TABLE v1_ai_links (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT NOT NULL,
		member_id    TEXT NOT NULL,
		token_hash   TEXT NOT NULL UNIQUE,
		name         TEXT NOT NULL,
		can_write    INTEGER NOT NULL DEFAULT 0,
		created_at   TEXT NOT NULL,
		expires_at   TEXT NOT NULL,
		used_at      TEXT NOT NULL DEFAULT '',
		PRIMARY KEY (workspace_id, id)
	);`,
}
