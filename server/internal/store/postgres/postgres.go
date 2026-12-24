// Package postgres opens the shared SQL store on PostgreSQL, for servers
// that already run one or want several server processes on one database.
// The queries live in package sqldb; this package supplies the schema and
// the PostgreSQL dialect (numbered placeholders, row locks, a version table
// guarded by an advisory lock so two processes never migrate at once).
//
// Times and JSON are kept as text exactly as on SQLite, so data moves between
// the two engines unchanged and the server never reinterprets a client's
// GeoJSON. PostGIS is not needed.
package postgres

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store/sqldb"

	_ "github.com/jackc/pgx/v5/stdlib" // registers the "pgx" driver
)

// DB is the shared SQL store opened on PostgreSQL.
type DB = sqldb.DB

// Open connects with a PostgreSQL URL or keyword/value string, e.g.
// postgres://geocrew:secret@localhost/geocrew, and migrates the schema.
func Open(dsn string) (*DB, error) {
	db, err := sql.Open("pgx", dsn)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(16)
	db.SetConnMaxIdleTime(5 * time.Minute)
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	if err := db.PingContext(ctx); err != nil {
		db.Close()
		return nil, fmt.Errorf("postgres: %w", err)
	}
	d, err := sqldb.New(ctx, db, dialect())
	if err != nil {
		db.Close()
		return nil, err
	}
	return d, nil
}

// lockKey is an arbitrary constant for pg_advisory_xact_lock: "GeoC" in ASCII.
const lockKey = 0x47656f43

func dialect() sqldb.Dialect {
	return sqldb.Dialect{
		Name:       "postgres",
		Numbered:   true,
		ForUpdate:  " FOR UPDATE",
		Migrations: migrations,
		Version: func(ctx context.Context, db *sql.DB) (int, error) {
			if _, err := db.ExecContext(ctx, `CREATE TABLE IF NOT EXISTS geocrew_schema (version INTEGER NOT NULL)`); err != nil {
				return 0, err
			}
			return version(ctx, db.QueryRowContext(ctx, `SELECT MAX(version) FROM geocrew_schema`))
		},
		Migrate: func(ctx context.Context, tx *sql.Tx, n int, m string) (bool, error) {
			if _, err := tx.ExecContext(ctx, `SELECT pg_advisory_xact_lock($1)`, lockKey); err != nil {
				return false, err
			}
			// Another server may have migrated while this one waited for the lock.
			v, err := version(ctx, tx.QueryRowContext(ctx, `SELECT MAX(version) FROM geocrew_schema`))
			if err != nil || v >= n {
				return false, err
			}
			if _, err := tx.ExecContext(ctx, m); err != nil {
				return false, err
			}
			_, err = tx.ExecContext(ctx, `INSERT INTO geocrew_schema (version) VALUES ($1)`, n)
			return err == nil, err
		},
	}
}

func version(_ context.Context, r *sql.Row) (int, error) {
	var v sql.NullInt64
	if err := r.Scan(&v); err != nil && !errors.Is(err, sql.ErrNoRows) {
		return 0, err
	}
	return int(v.Int64), nil
}

// migrations mirror package sqlite's schema with PostgreSQL types: BIGINT
// for counters and flags, DOUBLE PRECISION for coordinates. The first one is
// the whole schema as of SQLite migration 8; later changes are appended to
// both lists. Never edit an applied migration.
var migrations = []string{
	`CREATE TABLE workspaces (
		id               TEXT PRIMARY KEY,
		name             TEXT NOT NULL,
		invite_code      TEXT NOT NULL UNIQUE,
		created_at       TEXT NOT NULL,
		last_seq         BIGINT NOT NULL DEFAULT 0,
		settings         TEXT NOT NULL DEFAULT '{}',
		settings_version BIGINT NOT NULL DEFAULT 0,
		comment_seq      BIGINT NOT NULL DEFAULT 0
	);
	CREATE TABLE members (
		id           TEXT PRIMARY KEY,
		workspace_id TEXT NOT NULL REFERENCES workspaces(id),
		nickname     TEXT NOT NULL,
		role         TEXT NOT NULL,
		token_hash   TEXT NOT NULL UNIQUE,
		joined_at    TEXT NOT NULL,
		revoked      BIGINT NOT NULL DEFAULT 0,
		last_seen    TEXT NOT NULL DEFAULT ''
	);
	CREATE INDEX members_ws ON members(workspace_id);
	CREATE TABLE features (
		workspace_id TEXT NOT NULL REFERENCES workspaces(id),
		id           TEXT NOT NULL,
		seq          BIGINT NOT NULL,
		version      BIGINT NOT NULL,
		updated_at   TEXT NOT NULL,
		updated_by   TEXT NOT NULL,
		deleted      BIGINT NOT NULL,
		geometry     TEXT NOT NULL,
		properties   TEXT NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE UNIQUE INDEX features_seq ON features(workspace_id, seq);
	CREATE TABLE feature_history (
		workspace_id TEXT NOT NULL,
		id           TEXT NOT NULL,
		seq          BIGINT NOT NULL,
		version      BIGINT NOT NULL,
		updated_at   TEXT NOT NULL,
		updated_by   TEXT NOT NULL,
		deleted      BIGINT NOT NULL,
		geometry     TEXT NOT NULL,
		properties   TEXT NOT NULL,
		replaced_at  TEXT NOT NULL
	);
	CREATE INDEX feature_history_id ON feature_history(workspace_id, id);
	CREATE TABLE files (
		workspace_id TEXT NOT NULL REFERENCES workspaces(id),
		sha256       TEXT NOT NULL,
		size         BIGINT NOT NULL,
		content_type TEXT NOT NULL,
		created_at   TEXT NOT NULL,
		created_by   TEXT NOT NULL,
		PRIMARY KEY (workspace_id, sha256)
	);
	CREATE TABLE comments (
		workspace_id TEXT NOT NULL REFERENCES workspaces(id),
		id           TEXT NOT NULL,
		seq          BIGINT NOT NULL,
		feature_id   TEXT NOT NULL,
		body         TEXT NOT NULL,
		at_lng       DOUBLE PRECISION,
		at_lat       DOUBLE PRECISION,
		author_id    TEXT NOT NULL,
		created_at   TEXT NOT NULL,
		deleted      BIGINT NOT NULL DEFAULT 0,
		urgent       BIGINT NOT NULL DEFAULT 0,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE UNIQUE INDEX comments_seq ON comments(workspace_id, seq);
	CREATE TABLE push_targets (
		workspace_id TEXT NOT NULL REFERENCES workspaces(id),
		member_id    TEXT NOT NULL REFERENCES members(id),
		endpoint     TEXT NOT NULL,
		events       TEXT NOT NULL,
		updated_at   TEXT NOT NULL,
		p256dh       TEXT NOT NULL DEFAULT '',
		auth         TEXT NOT NULL DEFAULT '',
		PRIMARY KEY (workspace_id, member_id)
	);
	CREATE TABLE view_links (
		token_hash   TEXT PRIMARY KEY,
		workspace_id TEXT NOT NULL REFERENCES workspaces(id),
		member_id    TEXT NOT NULL REFERENCES members(id),
		created_at   TEXT NOT NULL,
		expires_unix BIGINT NOT NULL
	);
	CREATE INDEX view_links_member ON view_links(member_id, expires_unix);`,
	`ALTER TABLE comments ADD COLUMN roll_call BIGINT NOT NULL DEFAULT 0;
	ALTER TABLE comments ADD COLUMN answer_to TEXT NOT NULL DEFAULT '';`,
	`ALTER TABLE comments ADD COLUMN back_by_unix BIGINT NOT NULL DEFAULT 0;
	ALTER TABLE comments ADD COLUMN back_from TEXT NOT NULL DEFAULT '';
	ALTER TABLE comments ADD COLUMN overdue_sent BIGINT NOT NULL DEFAULT 0;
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
		last_seq    BIGINT NOT NULL DEFAULT 0
	);
	CREATE TABLE v1_members (
		workspace_id   TEXT NOT NULL REFERENCES v1_workspaces(id),
		id             TEXT PRIMARY KEY,
		nickname       TEXT NOT NULL,
		joined_at      TEXT NOT NULL,
		removed_at     TEXT NOT NULL DEFAULT '',
		access_version BIGINT NOT NULL DEFAULT 1
	);
	CREATE INDEX v1_members_ws ON v1_members(workspace_id, joined_at);
	CREATE TABLE v1_roles (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT NOT NULL,
		name         TEXT NOT NULL,
		position     BIGINT NOT NULL,
		permissions  TEXT NOT NULL,
		version      BIGINT NOT NULL,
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
	`ALTER TABLE v1_workspaces ADD COLUMN audit_seq BIGINT NOT NULL DEFAULT 0;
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
		id           BIGINT NOT NULL,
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
		schema_version BIGINT NOT NULL,
		props          TEXT NOT NULL,
		deleted        TEXT NOT NULL DEFAULT '',
		created_by     TEXT NOT NULL,
		seq            BIGINT NOT NULL,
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
		conflicted   BIGINT NOT NULL DEFAULT 0,
		seq          BIGINT NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE INDEX v1_rows_seq ON v1_rows(workspace_id, seq);
	CREATE TABLE v1_changes (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT NOT NULL,
		row_id       TEXT NOT NULL,
		seq          BIGINT NOT NULL,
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
		seq          BIGINT NOT NULL,
		kind         TEXT NOT NULL,
		field        TEXT NOT NULL,
		kept         TEXT NOT NULL,
		lost         TEXT NOT NULL,
		resolved     BIGINT NOT NULL DEFAULT 0,
		update_seq   BIGINT NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE INDEX v1_conflicts_seq ON v1_conflicts(workspace_id, update_seq);
	CREATE INDEX v1_conflicts_row ON v1_conflicts(workspace_id, row_id, resolved);`,
	// Protocol v1: attachment files by hash, and uploads on their way in.
	`CREATE TABLE v1_files (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		sha256       TEXT NOT NULL,
		size         BIGINT NOT NULL,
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
		size         BIGINT NOT NULL,
		type         TEXT NOT NULL,
		received     BIGINT NOT NULL,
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
	UPDATE v1_roles SET permissions = jsonb_set(permissions::jsonb, '{keep_rows}', '"none"')::text, version = version + 1
		WHERE id = 'member' AND workspace_id IN (SELECT id FROM v1_workspaces WHERE member_storage = 'online');
	UPDATE v1_members SET access_version = access_version + 1
		WHERE workspace_id IN (SELECT id FROM v1_workspaces WHERE member_storage = 'online');`,
	// Chat (protocol 11, ADR 0022): channels and direct messages, their
	// messages numbered per workspace, reactions and read positions.
	`ALTER TABLE v1_workspaces ADD COLUMN member_dms BIGINT NOT NULL DEFAULT 1;
	ALTER TABLE v1_workspaces ADD COLUMN last_message_seq BIGINT NOT NULL DEFAULT 0;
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
		version      BIGINT NOT NULL,
		created_at   TEXT NOT NULL,
		PRIMARY KEY (workspace_id, id)
	);
	CREATE UNIQUE INDEX v1_channels_name ON v1_channels(workspace_id, name_key) WHERE kind = 'channel';
	CREATE TABLE v1_messages (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT NOT NULL,
		channel_id   TEXT NOT NULL,
		seq          BIGINT NOT NULL,
		author       TEXT NOT NULL,
		at           TEXT NOT NULL,
		body         TEXT NOT NULL,
		edited_at    TEXT NOT NULL DEFAULT '',
		deleted      BIGINT NOT NULL DEFAULT 0,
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
		seq          BIGINT NOT NULL,
		PRIMARY KEY (workspace_id, channel_id, member_id)
	);`,
	// The team's AI model service (protocol 13): its settings, members' own
	// quotas and each member's use a month. Conversations are not kept.
	`CREATE TABLE v1_ai (
		workspace_id   TEXT PRIMARY KEY REFERENCES v1_workspaces(id),
		enabled        BIGINT NOT NULL,
		base_url       TEXT NOT NULL,
		model          TEXT NOT NULL,
		api_key        TEXT NOT NULL,
		monthly_tokens BIGINT,
		max_tokens     BIGINT NOT NULL,
		updated_at     TEXT NOT NULL
	);
	CREATE TABLE v1_ai_quotas (
		workspace_id   TEXT NOT NULL REFERENCES v1_workspaces(id),
		member_id      TEXT NOT NULL,
		monthly_tokens BIGINT NOT NULL,
		PRIMARY KEY (workspace_id, member_id)
	);
	CREATE TABLE v1_ai_usage (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		member_id    TEXT NOT NULL,
		month        TEXT NOT NULL,
		requests     BIGINT NOT NULL,
		tokens       BIGINT NOT NULL,
		PRIMARY KEY (workspace_id, member_id, month)
	);`,
	// The leader's record of what members ask (protocol 13.3): off unless
	// the leader turns it on, kept for log_days.
	`ALTER TABLE v1_ai ADD COLUMN log_enabled BIGINT NOT NULL DEFAULT 0;
	ALTER TABLE v1_ai ADD COLUMN log_days BIGINT NOT NULL DEFAULT 7;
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
	`ALTER TABLE v1_workspaces ADD COLUMN last_task_seq BIGINT NOT NULL DEFAULT 0;
	CREATE TABLE v1_tasks (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		id           TEXT NOT NULL,
		seq          BIGINT NOT NULL,
		version      BIGINT NOT NULL,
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
	`ALTER TABLE v1_workspaces ADD COLUMN last_review_seq BIGINT NOT NULL DEFAULT 0;
	CREATE TABLE v1_review_layers (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		layer_id     TEXT NOT NULL,
		PRIMARY KEY (workspace_id, layer_id)
	);
	CREATE TABLE v1_reviews (
		workspace_id TEXT NOT NULL REFERENCES v1_workspaces(id),
		row_id       TEXT NOT NULL,
		layer_id     TEXT NOT NULL,
		seq          BIGINT NOT NULL,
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
