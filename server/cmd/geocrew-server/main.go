// Command geocrew-server is the self-hosted GeoCrew team server.
package main

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/admin"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/api"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/backup"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/blob"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/config"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/console"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/overview"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/push"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/realtime"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store/postgres"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store/sqldb"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store/sqlite"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/tlscert"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/update"
)

// version is set at build time with -ldflags "-X main.version=...".
var version = "dev"

func main() {
	err := run()
	var re restartError
	if errors.As(err, &re) {
		err = update.Exec(re.bin) // returns only if the new process could not start
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "geocrew-server:", err)
		os.Exit(1)
	}
}

func run() error {
	cfg, err := config.Load(os.Args[1:])
	if err != nil {
		return err
	}
	if cfg.ShowVersion {
		fmt.Println("geocrew-server", version)
		return nil
	}
	if cfg.SelfCheck != "" {
		db, err := sqlite.Open(cfg.SelfCheck)
		if err != nil {
			return err
		}
		if err := db.Close(); err != nil {
			return err
		}
		fmt.Println("selfcheck ok", version)
		return nil
	}
	if cfg.HealthcheckURL != "" {
		return healthcheck(cfg.HealthcheckURL)
	}
	log := cfg.Logger()

	if len(cfg.Args) > 0 && cfg.Args[0] != "admin" {
		return fmt.Errorf("unknown command %q (try: admin help)", cfg.Args[0])
	}
	if err := os.MkdirAll(cfg.DataDir, 0o750); err != nil {
		return err
	}
	if len(cfg.Args) > 0 {
		return adminCommand(cfg)
	}

	// After an update the first start is a trial: if the new version fails
	// before it is healthy, the old program and database go back.
	st, trial, rollbackNow, err := update.Begin(cfg.DataDir, log)
	if err != nil {
		log.Warn("update state unreadable", "err", err)
	}
	if rollbackNow {
		return rollback(cfg, st, errors.New("新版本上次启动后没有通过健康检查就退出了"), log)
	}
	if !trial {
		return serve(cfg, log, nil)
	}
	var confirmed atomic.Bool
	err = serve(cfg, log, &trialRun{State: st, confirmed: &confirmed})
	var re restartError
	switch {
	case confirmed.Load() || errors.As(err, &re):
		return err
	case err != nil:
		return rollback(cfg, st, err, log)
	default:
		// Stopped on purpose before the check finished: the next start
		// is still the first try.
		st.Starts = 0
		update.Save(cfg.DataDir, st)
		return nil
	}
}

type trialRun struct {
	update.State
	confirmed *atomic.Bool
}

func adminCommand(cfg config.Config) error {
	if len(cfg.Args) > 1 && cfg.Args[1] == "restore" {
		return restoreCommand(context.Background(), cfg, cfg.Args[2:], os.Stdout) // before a new, empty database is made there
	}
	db, err := openStore(cfg)
	if err != nil {
		return err
	}
	defer db.Close()
	if len(cfg.Args) > 1 && cfg.Args[1] == "update" {
		return updateCommand(context.Background(), cfg, db, cfg.Args[2:], os.Stdout)
	}
	files := &blob.Disk{Root: filepath.Join(cfg.DataDir, "files"), MaxSize: cfg.MaxUploadMB << 20}
	return admin.RunWith(context.Background(), db, admin.Options{Files: files, OpenDatabase: openTarget, DataDir: cfg.DataDir}, cfg.Args[1:], os.Stdout)
}

func serve(cfg config.Config, log *slog.Logger, trial *trialRun) error {
	db, err := openStore(cfg)
	if err != nil {
		return err
	}
	defer db.Close()
	log.Info("database", "engine", db.Dialect())
	files := &blob.Disk{Root: filepath.Join(cfg.DataDir, "files"), MaxSize: cfg.MaxUploadMB << 20}

	var sender *push.Sender
	if cfg.Push {
		sender = push.New(db, push.Options{AllowPrivate: cfg.PushAllowPrivate, Log: log})
		// Deliver what is queued before the database closes.
		defer sender.Close()
	}
	srv := &api.Server{
		Name:    cfg.Name,
		Version: version,
		Store:   db,
		V1:      db.V1(),
		Files:   files,
		Hub:     realtime.NewHub(),
		Log:     log,
		Push:    sender,

		DisableCreate:  cfg.DisableCreate,
		TrustProxy:     cfg.TrustProxy,
		LANOnly:        cfg.LANOnly,
		AIAllowPrivate: cfg.AIAllowPrivate,
		JoinPerMinute:  cfg.JoinPerMinute,
		MaxFileSize:    cfg.MaxUploadMB << 20,
	}
	var metricsSrv *http.Server
	if cfg.MetricsAddr != "" {
		// Before Handler, so request counting is on from the first request.
		metricsSrv = &http.Server{Addr: cfg.MetricsAddr, Handler: srv.MetricsHandler(), ReadHeaderTimeout: 10 * time.Second}
	}
	httpSrv := &http.Server{
		Addr:              cfg.Addr,
		Handler:           srv.Handler(),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       2 * time.Minute,
	}
	// TLS on the main listener (ADR 0014); the fingerprint is what phones pin, printed for the leader to check.
	var authority *tlscert.ACME
	if cfg.TLS != config.TLSOff {
		var cert tls.Certificate
		if cfg.TLS == config.TLSFiles {
			cert, err = tlscert.Load(cfg.TLSCert, cfg.TLSKey)
		} else {
			cert, err = tlscert.SelfSigned(filepath.Join(cfg.DataDir, "tls"), time.Now())
		}
		if err != nil {
			return fmt.Errorf("tls: %w", err)
		}
		fingerprint, err := tlscert.Fingerprint(cert)
		if err != nil {
			return fmt.Errorf("tls: %w", err)
		}
		srv.Fingerprint = fingerprint
		httpSrv.TLSConfig = &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12}
		if cfg.TLS == config.TLSACME {
			// For the same key, so that nobody's phone has to be told.
			if authority, err = tlscert.NewACME(cert, tlscert.ACMEOptions{Dir: filepath.Join(cfg.DataDir, "tls"), Hosts: cfg.ACMEHosts, Email: cfg.ACMEEmail,
				Directory: cfg.ACMEDirectory, HTTPAddr: cfg.ACMEHTTP, Log: log}); err != nil {
				return fmt.Errorf("tls: %w", err)
			}
			httpSrv.TLSConfig = authority.TLSConfig()
		}
		log.Info("tls", "mode", cfg.TLS, "fingerprint", fingerprint)
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if sender != nil {
		go srv.WatchOutings(ctx, time.Minute)
	}
	if srv.V1 != nil {
		go srv.CleanUploads(ctx, time.Hour)
		go srv.PruneAILogs(ctx, time.Hour)
		go srv.WatchCalls(ctx, 10*time.Second)
	}
	if cfg.BackupDir != "" {
		if db.Dialect() != "sqlite" {
			log.Warn("scheduled backups only cover SQLite; use pg_dump for PostgreSQL", "engine", db.Dialect())
		} else {
			log.Info("scheduled backups", "dir", cfg.BackupDir, "every", cfg.BackupEvery, "keep", cfg.BackupKeep)
			go backup.Run(ctx, db, backup.Options{Dir: cfg.BackupDir, Every: cfg.BackupEvery, Keep: cfg.BackupKeep, Files: files.Root, Keys: filepath.Join(cfg.DataDir, "tls"), Log: log})
		}
	}
	errc := make(chan error, 4)
	restart := make(chan string, 1)
	checker := &update.Checker{URL: cfg.UpdateURL}
	if cfg.UpdateCheck {
		go watchReleases(ctx, checker, log)
	}
	if cfg.AdminAddr != "" {
		token, err := adminToken(cfg, log)
		if err != nil {
			return fmt.Errorf("admin token: %w", err)
		}
		self, err := program()
		if err != nil {
			return err
		}
		opts := console.Options{
			Version: version, Engine: db.Dialect(), DataDir: cfg.DataDir, Token: token,
			Checker: checker, Docker: update.InDocker(), Log: log,
			Restart: func() {
				select {
				case restart <- self:
				default:
				}
			},
		}
		if !opts.Docker {
			opts.Apply = installer(cfg, db, self)
		}
		ovo := overview.Options{Files: files, DataDir: cfg.DataDir, BackupDir: cfg.BackupDir, Teams: db.V1().Summaries}
		if db.Dialect() == "sqlite" {
			ovo.Database = filepath.Join(cfg.DataDir, "geocrew.db")
		}
		if authority != nil {
			ovo.Certificate = authority.Until
			ovo.CertificateFailure = func() (string, time.Time) { f := authority.Failed(); return f.Reason, f.At }
		}
		opts.Overview = func(ctx context.Context) (overview.Overview, error) { return overview.Build(ctx, db, ovo) }
		adminSrv := &http.Server{Addr: cfg.AdminAddr, Handler: console.Handler(opts), ReadHeaderTimeout: 10 * time.Second}
		go func() {
			log.Info("operator console listening", "addr", cfg.AdminAddr)
			if err := adminSrv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
				errc <- fmt.Errorf("admin console: %w", err)
			}
		}()
		defer adminSrv.Close()
	}
	if metricsSrv != nil {
		go func() {
			log.Info("metrics listening", "addr", cfg.MetricsAddr)
			if err := metricsSrv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
				errc <- fmt.Errorf("metrics: %w", err)
			}
		}()
		defer metricsSrv.Close()
	}
	go func() {
		log.Info("geocrew-server listening", "addr", cfg.Addr, "protocol", api.ProtocolVersion,
			"version", version, "data", cfg.DataDir)
		if httpSrv.TLSConfig != nil {
			listener, err := net.Listen("tcp", cfg.Addr)
			if err != nil {
				errc <- err
				return
			}
			if authority != nil {
				go authority.Run(ctx) // the authority may come to this very port
			}
			errc <- httpSrv.ServeTLS(listener, "", "")
		} else {
			errc <- httpSrv.ListenAndServe()
		}
	}()
	if trial != nil {
		tctx, cancel := context.WithCancel(ctx)
		defer cancel()
		go func() {
			if confirmTrial(tctx, cfg, trial.State, log, errc) {
				trial.confirmed.Store(true)
			}
		}()
	}
	var next string
	select {
	case err := <-errc:
		return err
	case next = <-restart:
		log.Info("restarting into the installed version")
	case <-ctx.Done():
	}
	log.Info("shutting down")
	sctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := httpSrv.Shutdown(sctx); err != nil && !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	if next != "" {
		return restartError{next}
	}
	return nil
}

func healthcheck(base string) error {
	// A bare address is tried over TLS first (the default, ADR 0014), then plain HTTP. The probe is the server's own
	// health on this machine: the certificate, made by the server itself, is not checked.
	bases := []string{base}
	if !strings.HasPrefix(base, "http") {
		bases = []string{"https://" + base, "http://" + base}
	}
	c := &http.Client{Timeout: 3 * time.Second, Transport: &http.Transport{TLSClientConfig: &tls.Config{InsecureSkipVerify: true}}}
	resp, err := c.Get(strings.TrimRight(bases[0], "/") + "/healthz")
	// Plain HTTP only when the other end does not speak TLS at all: a TLS server asked over HTTP answers 400, which
	// would hide why the TLS probe failed.
	// (net/http words a plain HTTP answer to a TLS probe as an error of its own, not exported.)
	var notTLS tls.RecordHeaderError
	if err != nil && len(bases) > 1 && (errors.As(err, &notTLS) || strings.Contains(err.Error(), "HTTP response to HTTPS client")) {
		resp, err = c.Get(bases[1] + "/healthz")
	}
	if err != nil {
		return err
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("healthz returned %d", resp.StatusCode)
	}
	return nil
}

// openStore opens PostgreSQL when a database URL is set, otherwise the
// SQLite file in the data directory. Attachments stay on disk either way.
func openStore(cfg config.Config) (*sqldb.DB, error) {
	if cfg.Database != "" {
		return postgres.Open(cfg.Database)
	}
	return sqlite.Open(filepath.Join(cfg.DataDir, "geocrew.db"))
}

// openTarget opens the database named by "admin copy": a PostgreSQL URL or
// a new SQLite file.
func openTarget(target string) (*sqldb.DB, error) {
	if strings.HasPrefix(target, "postgres://") || strings.HasPrefix(target, "postgresql://") {
		return postgres.Open(target)
	}
	if _, err := os.Stat(target); err == nil {
		return nil, fmt.Errorf("%s 已存在，请换一个新文件名", target)
	}
	return sqlite.Open(target)
}
