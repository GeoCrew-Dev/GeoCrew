package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"path/filepath"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/backup"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/config"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store/sqlite"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/tlscert"
)

// restoreCommand makes the data folder that of the server a backup is of, for
// "admin restore": moving to another machine, or after losing one.
func restoreCommand(ctx context.Context, cfg config.Config, args []string, out io.Writer) error {
	if len(args) != 1 {
		return errors.New("restore 需要 1 个参数：备份目录（或者里面的一份 geocrew-年月日-时分秒.db）")
	}
	if cfg.Database != "" {
		return errors.New("PostgreSQL 的数据库用 pg_restore 恢复，附件 files/ 和密钥 tls/ 复制到数据目录，再运行 admin restored")
	}
	teams, members := 0, 0
	got, err := backup.Restore(ctx, args[0], cfg.DataDir, func(ctx context.Context, path string) error {
		db, err := sqlite.Open(path)
		if err != nil {
			return err
		}
		defer db.Close()
		old, err := db.Workspaces(ctx)
		if err != nil {
			return err
		}
		all, err := db.V1().Summaries(ctx)
		if err != nil {
			return err
		}
		teams = len(old) + len(all)
		for _, t := range all {
			members += t.Members
		}
		if err := db.SkipAhead(ctx); err != nil {
			return err
		}
		return db.Close()
	})
	if err != nil {
		return err
	}
	fmt.Fprintf(out, "已恢复到 %s：\n  数据库：%s，%d 个团队，%d 位成员\n  附件：%d 个文件\n", cfg.DataDir, filepath.Base(got.Snapshot), teams, members, got.Files)
	if got.Key {
		cert, err := tlscert.SelfSigned(filepath.Join(cfg.DataDir, "tls"), got.At)
		if err != nil {
			return fmt.Errorf("tls: %w", err)
		}
		pin, err := tlscert.Fingerprint(cert)
		if err != nil {
			return fmt.Errorf("tls: %w", err)
		}
		fmt.Fprintf(out, "  服务器密钥：和原来的一样（指纹 %s），手机不用重新核对\n", pin)
	} else {
		fmt.Fprintln(out, "  服务器密钥：备份里没有。启动后会做一把新的，每台手机都要和组长核对新的「服务器身份码」。原来的数据目录还在的话，先停下，把里面的 tls/ 复制过来再启动")
	}
	if !got.At.IsZero() {
		fmt.Fprintf(out, "  这是 %s 的样子。以后才传上来的，服务器上没有了，只在传过它、拉过它的手机上。\n  **启动之前**，先让每台手机不联网打开工程，把整个工程导出成 GeoPackage 留一份：接着同步以后，队友再改到的那几条会退回备份时的样子\n", got.At.Local().Format("2006-01-02 15:04"))
	}
	fmt.Fprintln(out, "接下来：启动服务端。地址变了的，组员在手机的团队页点「服务器」，换成新地址。")
	return nil
}
