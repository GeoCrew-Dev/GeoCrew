package backup

import (
	"context"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"time"
)

// Database is the name of the database in a server's folder.
const Database = "geocrew.db"

// Restored says what Restore put back.
type Restored struct {
	// Snapshot is the database it came from, At when that was taken; zero
	// for the folder of a server, which is as it was when it stopped.
	Snapshot string
	At       time.Time
	Files    int
	// Key says that the server's own key came along: phones know the server by it.
	Key bool
}

// ErrInUse means the folder to restore into is a server's already.
var ErrInUse = errors.New("里面已经有一台服务器的数据")

// Restore makes dataDir the folder of the server that from is a backup of:
// a folder of backups (its newest snapshot), one snapshot in it, or a copy of
// a server's whole folder. Prepare is given the database before it gets its
// name; one that fails, or a copy cut short, leaves no server that would start.
func Restore(ctx context.Context, from, dataDir string, prepare func(ctx context.Context, database string) error) (Restored, error) {
	var out Restored
	info, err := os.Stat(from)
	if err != nil {
		return out, err
	}
	dir := from
	if !info.IsDir() {
		dir, out.Snapshot = filepath.Dir(from), from
	} else if _, err := os.Stat(filepath.Join(from, Database)); err == nil {
		out.Snapshot = filepath.Join(from, Database)
	} else {
		all, err := Snapshots(from)
		if err != nil {
			return out, err
		}
		if len(all) == 0 {
			return out, fmt.Errorf("%s 里没有备份：既没有 geocrew-年月日-时分秒.db，也没有 geocrew.db", from)
		}
		out.Snapshot = all[len(all)-1]
	}
	if at, err := SnapshotTime(out.Snapshot); err == nil {
		out.At = at
	}
	if err := os.MkdirAll(dataDir, 0o750); err != nil {
		return out, err
	}
	target := filepath.Join(dataDir, Database)
	for _, taken := range []string{target, filepath.Join(dataDir, "tls")} {
		if _, err := os.Stat(taken); err == nil {
			return out, fmt.Errorf("%s %w：换一个空目录，或者先把它挪走", dataDir, ErrInUse)
		} else if !errors.Is(err, fs.ErrNotExist) {
			return out, err
		}
	}
	part := target + ".restoring"
	for _, s := range []string{"", "-wal", "-shm"} {
		if err := os.Remove(part + s); err != nil && !errors.Is(err, fs.ErrNotExist) {
			return out, err
		}
	}
	// With its journal, when the server it is from did not close it.
	for _, s := range []string{"", "-wal"} {
		if err := copyFile(out.Snapshot+s, part+s); err != nil && (s == "" || !errors.Is(err, fs.ErrNotExist)) {
			return out, err
		}
	}
	if err := prepare(ctx, part); err != nil {
		return out, fmt.Errorf("%s: %w", out.Snapshot, err)
	}
	files := filepath.Join(dataDir, "files")
	if err := Mirror(filepath.Join(dir, "files"), files); err != nil {
		return out, err
	}
	err = filepath.WalkDir(files, func(path string, d fs.DirEntry, err error) error {
		if errors.Is(err, fs.ErrNotExist) && path == files {
			return filepath.SkipAll
		}
		if err == nil && d.Type().IsRegular() {
			out.Files++
		}
		return err
	})
	if err != nil {
		return out, err
	}
	if out.Key, err = copyKeys(filepath.Join(dir, "tls"), filepath.Join(dataDir, "tls")); err != nil {
		return out, err
	}
	// Its journal, if prepare left any, is there before it is.
	if err := os.Rename(part+"-wal", target+"-wal"); err != nil && !errors.Is(err, fs.ErrNotExist) {
		return out, err
	}
	os.Remove(part + "-shm")
	return out, os.Rename(part, target)
}

// The server's own key and certificate, and what an authority knows it by.
var keyFiles = []string{"key.pem", "cert.pem", "acme-account.pem", "acme-cert.pem"}

// copyKeys copies a server's keys, readable by its user alone, and says
// whether there is one. The key goes before its certificate, as a server that
// finds only the certificate does not start.
func copyKeys(src, dst string) (bool, error) {
	any := false
	// A server that lost its key made another: the phones know the one before, which stays beside.
	now, err := os.ReadFile(filepath.Join(src, "key.pem"))
	if err == nil {
		if old, err := os.ReadFile(filepath.Join(dst, "key.pem")); err == nil && string(old) != string(now) {
			if err := os.Rename(dst, dst+"-until-"+time.Now().UTC().Format(layout)); err != nil {
				return any, err
			}
		}
	}
	for _, name := range keyFiles {
		raw, err := os.ReadFile(filepath.Join(src, name))
		if errors.Is(err, fs.ErrNotExist) {
			continue
		}
		if err != nil {
			return any, err
		}
		to := filepath.Join(dst, name)
		if old, err := os.ReadFile(to); err == nil && string(old) == string(raw) {
			any = any || name == "key.pem"
			continue
		}
		if err := os.MkdirAll(dst, 0o700); err != nil {
			return any, err
		}
		if err := os.WriteFile(to+".partial", raw, 0o600); err != nil {
			return any, err
		}
		if err := os.Rename(to+".partial", to); err != nil {
			return any, err
		}
		any = any || name == "key.pem"
	}
	return any, nil
}
