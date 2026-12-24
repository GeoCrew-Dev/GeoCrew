package config

import (
	"log/slog"
	"testing"
)

func TestLoad(t *testing.T) {
	t.Setenv("GEOCREW_NAME", "env-name")
	t.Setenv("GEOCREW_MAX_UPLOAD_MB", "8")
	c, err := Load([]string{"-addr", ":9000", "-log-level", "debug"})
	if err != nil {
		t.Fatal(err)
	}
	if c.Addr != ":9000" || c.Name != "env-name" || c.MaxUploadMB != 8 || c.LogLevel != slog.LevelDebug {
		t.Fatalf("unexpected %+v", c)
	}
	t.Setenv("GEOCREW_MAX_UPLOAD_MB", "")
	if c, err := Load(nil); err != nil || c.MaxUploadMB != 1024 {
		t.Fatalf("a gigabyte when nothing is said: %+v %v", c, err)
	}
	if _, err := Load([]string{"-log-format", "xml"}); err == nil {
		t.Fatal("bad format accepted")
	}
	if c.Database != "" {
		t.Fatalf("SQLite should be the default, got %q", c.Database)
	}
	t.Setenv("GEOCREW_DATABASE_URL", "postgres://geocrew@db/geocrew")
	if c, err := Load(nil); err != nil || c.Database != "postgres://geocrew@db/geocrew" {
		t.Fatalf("database url: %v %q", err, c.Database)
	}
	if _, err := Load([]string{"-database", "mysql://x"}); err == nil {
		t.Fatal("non-postgres database accepted")
	}
}

func TestTLSOptions(t *testing.T) {
	if c, err := Load(nil); err != nil || c.TLS != TLSSelf {
		t.Fatalf("its own certificate by default: %+v %v", c, err)
	}
	t.Setenv("GEOCREW_TLS", "off")
	if c, err := Load(nil); err != nil || c.TLS != TLSOff {
		t.Fatalf("env: %+v %v", c, err)
	}
	if _, err := Load([]string{"-tls", "files", "-tls-cert", "c.pem"}); err == nil {
		t.Fatal("files without a key accepted")
	}
	if c, err := Load([]string{"-tls", "files", "-tls-cert", "c.pem", "-tls-key", "k.pem"}); err != nil || c.TLSCert != "c.pem" || c.TLSKey != "k.pem" {
		t.Fatalf("files: %+v %v", c, err)
	}
	acme := []string{"-tls", "acme", "-acme-hosts", "geo.example.org, 203.0.113.5"}
	if _, err := Load(acme); err == nil {
		t.Fatal("the authority's terms are accepted for the operator")
	}
	if c, err := Load(append(acme, "-acme-agree")); err != nil || len(c.ACMEHosts) != 2 || c.ACMEHTTP != ":80" {
		t.Fatalf("acme: %+v %v", c, err)
	}
	t.Setenv("GEOCREW_ACME_HTTP", "") // set, to nothing: over the server's own port
	if c, err := Load(append(acme, "-acme-agree")); err != nil || c.ACMEHTTP != "" {
		t.Fatalf("acme over -addr: %+v %v", c, err)
	}
	if _, err := Load([]string{"-tls", "acme", "-acme-agree", "-acme-hosts", "192.168.1.5"}); err == nil {
		t.Fatal("an address of a local network accepted")
	}
	if _, err := Load([]string{"-tls", "on"}); err == nil {
		t.Fatal("unknown mode accepted")
	}
}

func TestBackupOptions(t *testing.T) {
	c, err := Load(nil)
	if err != nil || c.BackupDir != "" || c.BackupKeep != 7 || c.BackupEvery.Hours() != 24 {
		t.Fatalf("defaults: %+v %v", c, err)
	}
	t.Setenv("GEOCREW_BACKUP_DIR", "/backups")
	t.Setenv("GEOCREW_BACKUP_EVERY", "6h")
	if c, err := Load([]string{"-backup-keep", "3"}); err != nil || c.BackupDir != "/backups" || c.BackupKeep != 3 || c.BackupEvery.Hours() != 6 {
		t.Fatalf("env and flags: %+v %v", c, err)
	}
	if _, err := Load([]string{"-backup-every", "1m"}); err == nil {
		t.Fatal("too frequent backups accepted")
	}
	if _, err := Load([]string{"-backup-keep", "0"}); err == nil {
		t.Fatal("keeping no backups accepted")
	}
}
