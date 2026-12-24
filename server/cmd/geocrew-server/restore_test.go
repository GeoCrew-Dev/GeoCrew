package main

import (
	"bytes"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
	"time"
)

// machine is a server's folder, run by the program itself, as an operator does.
type machine struct {
	t        *testing.T
	bin, dir string
	url      string
	cmd      *exec.Cmd
}

func build(t *testing.T) string {
	bin := filepath.Join(t.TempDir(), "geocrew-server")
	if runtime.GOOS == "windows" {
		bin += ".exe"
	}
	if out, err := exec.Command("go", "build", "-o", bin, ".").CombinedOutput(); err != nil {
		t.Fatalf("%v\n%s", err, out)
	}
	return bin
}

func (m *machine) start() {
	m.t.Helper()
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		m.t.Fatal(err)
	}
	addr := l.Addr().String()
	l.Close()
	m.url = "https://" + addr
	m.cmd = exec.Command(m.bin, "-addr", addr, "-data", m.dir, "-push=false", "-update-check=false", "-log-level", "warn")
	m.cmd.Stderr = os.Stderr
	if err := m.cmd.Start(); err != nil {
		m.t.Fatal(err)
	}
	m.t.Cleanup(m.stop)
	for end := time.Now().Add(20 * time.Second); healthcheck(addr) != nil; time.Sleep(50 * time.Millisecond) {
		if time.Now().After(end) {
			m.t.Fatal("the server did not start")
		}
	}
}

func (m *machine) stop() {
	if m.cmd != nil {
		m.cmd.Process.Kill() // as a machine that dies does
		m.cmd.Wait()
		m.cmd = nil
	}
}

func (m *machine) admin(args ...string) (string, error) {
	out, err := exec.Command(m.bin, append([]string{"-data", m.dir, "admin"}, args...)...).CombinedOutput()
	return string(out), err
}

// phone is a device in the team: it holds a token and the pin of the server's key, no more.
type phone struct {
	t          *testing.T
	token, pin string
}

func (p phone) call(m *machine, method, path string, body, into any) int {
	p.t.Helper()
	var r io.Reader
	switch b := body.(type) {
	case nil:
	case []byte:
		r = bytes.NewReader(b)
	default:
		raw, _ := json.Marshal(b)
		r = bytes.NewReader(raw)
	}
	req, _ := http.NewRequest(method, m.url+"/api/v1"+path, r)
	if p.token != "" {
		req.Header.Set("Authorization", "Bearer "+p.token)
	}
	c := &http.Client{Timeout: 10 * time.Second, Transport: &http.Transport{DisableKeepAlives: true, TLSClientConfig: &tls.Config{InsecureSkipVerify: true,
		VerifyPeerCertificate: func(raw [][]byte, _ [][]*x509.Certificate) error {
			leaf, err := x509.ParseCertificate(raw[0])
			if err != nil {
				return err
			}
			if sum := sha256.Sum256(leaf.RawSubjectPublicKeyInfo); p.pin != "" && base64.RawURLEncoding.EncodeToString(sum[:]) != p.pin {
				return fmt.Errorf("the server's key is another")
			}
			return nil
		}}}}
	resp, err := c.Do(req)
	if err != nil {
		p.t.Fatalf("%s %s: %v", method, path, err)
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(resp.Body)
	if b, ok := into.(*[]byte); ok {
		*b = raw
	} else if into != nil && resp.StatusCode < 300 {
		if err := json.Unmarshal(raw, into); err != nil {
			p.t.Fatalf("%s %s: %v: %s", method, path, err, raw)
		}
	}
	return resp.StatusCode
}

type pulled struct {
	Rows []struct {
		ID     string
		Fields map[string]struct{ Value any }
	}
	Conflicts []struct {
		Row  string
		Lost struct{ Value any }
	}
	Seq int64
}

func (p pulled) name(row string) any {
	for _, r := range p.Rows {
		if r.ID == row {
			return r.Fields["f1"].Value
		}
	}
	return nil
}

// Moving to another machine, and losing one: the phones go on with the token
// and the pinned key they have, get every later change, and write over
// nothing they have not seen.
func TestRestoreOnAnotherMachine(t *testing.T) {
	bin := build(t)
	old := &machine{t: t, bin: bin, dir: filepath.Join(t.TempDir(), "old")}
	old.start()

	var raw struct {
		Token     string
		Workspace struct {
			ID          string
			InviteCode  string `json:"invite_code"`
			Fingerprint string
		}
	}
	if c := (phone{t: t}).call(old, "POST", "/workspaces", map[string]string{"name": "北山", "nickname": "组长", "device": "a"}, &raw); c != 201 && c != 200 {
		t.Fatalf("team: %d", c)
	}
	made := raw
	leader := phone{t, made.Token, made.Workspace.Fingerprint}
	if len(leader.pin) != 43 {
		t.Fatalf("pin %q", leader.pin)
	}
	if c := (phone{t: t, pin: leader.pin}).call(old, "POST", "/join", map[string]string{"invite_code": made.Workspace.InviteCode, "nickname": "小李", "device": "b"}, &raw); c != 201 && c != 200 {
		t.Fatalf("join: %d", c)
	}
	li := phone{t, raw.Token, leader.pin}
	ws := "/workspaces/" + made.Workspace.ID
	const layer, first, lost, after = "11111111-1111-4111-8111-111111111111", "22222222-2222-4222-8222-222222222222", "33333333-3333-4333-8333-333333333333", "44444444-4444-4444-8444-444444444444"
	if c := leader.call(old, "POST", ws+"/layers", map[string]any{"id": layer, "name": "地质点", "geometry_type": "Point", "crs": "EPSG:4490", "fields": []map[string]string{{"id": "f1", "name": "点名", "type": "string"}}}, nil); c != 200 {
		t.Fatalf("layer: %d", c)
	}
	n := 0
	pushTo := func(p phone, m *machine, layer, row string, base int64, values map[string]any) {
		t.Helper()
		n++
		now := time.Now().UTC().Format(time.RFC3339Nano)
		set := map[string]any{}
		for k, v := range values {
			set[k] = map[string]any{"value": v, "edited_at": now}
		}
		var res struct {
			Results []struct{ Status, Message string }
		}
		p.call(m, "POST", ws+"/rows", map[string]any{"client_now": now, "changes": []map[string]any{{"id": fmt.Sprintf("99999999-9999-4999-8999-%012d", n), "layer": layer, "row": row, "base_seq": base, "set": set}}}, &res)
		if len(res.Results) != 1 || res.Results[0].Status != "applied" {
			t.Fatalf("push %v: %+v", values, res)
		}
	}
	push := func(p phone, m *machine, row, name string, base int64) {
		t.Helper()
		pushTo(p, m, layer, row, base, map[string]any{"f1": name})
	}
	pull := func(p phone, m *machine, since int64) pulled {
		t.Helper()
		var got pulled
		if c := p.call(m, "GET", fmt.Sprintf("%s/changes?since=%d&limit=500", ws, since), nil, &got); c != 200 {
			t.Fatalf("pull: %d", c)
		}
		return got
	}
	push(leader, old, first, "D001", 0)
	photo := []byte("a photo of an outcrop")
	sum := sha256.Sum256(photo)
	sha := hex.EncodeToString(sum[:])
	pushTo(leader, old, "attachments", "55555555-5555-4555-8555-555555555555", 0, map[string]any{"target_layer": layer, "target_row": first, "file": sha, "type": "image/jpeg", "size": len(photo), "name": "D001.jpg"})
	var up struct{ Upload string }
	leader.call(old, "POST", ws+"/uploads", map[string]any{"sha256": sha, "size": len(photo), "type": "image/jpeg"}, &up)
	if c := leader.call(old, "PUT", ws+"/uploads/"+up.Upload+"?offset=0", photo, nil); c != 201 {
		t.Fatalf("upload: %d", c)
	}

	// While it runs, into a folder on another disk.
	backups := filepath.Join(t.TempDir(), "backups") + string(os.PathSeparator)
	if out, err := old.admin("backup", backups); err != nil {
		t.Fatalf("backup: %v\n%s", err, out)
	}
	if info, err := os.Stat(filepath.Join(backups, "tls", "key.pem")); err != nil || runtime.GOOS != "windows" && info.Mode().Perm() != 0o600 {
		t.Fatalf("the key in the backup is the operator's alone: %v", err)
	}
	// What comes after the backup, the leader's phone has seen.
	for i := range 5 {
		push(li, old, lost, fmt.Sprint("D002 ", i), pull(li, old, 0).Seq)
	}
	seen := pull(leader, old, 0).Seq
	old.stop()

	fresh := &machine{t: t, bin: bin, dir: filepath.Join(t.TempDir(), "new")}
	out, err := fresh.admin("restore", backups)
	if err != nil || !strings.Contains(out, "1 个团队，2 位成员") || !strings.Contains(out, "附件：1 个文件") || !strings.Contains(out, leader.pin) {
		t.Fatalf("restore: %v\n%s", err, out)
	}
	if out, err := fresh.admin("restore", backups); err == nil || !strings.Contains(out, "已经有一台服务器的数据") {
		t.Fatalf("restored over a server: %v\n%s", err, out)
	}
	fresh.start()

	// Same token, same key: nobody joins again.
	var info struct{ Name, Fingerprint string }
	for _, p := range []phone{leader, li} {
		if c := p.call(fresh, "GET", ws, nil, &info); c != 200 || info.Name != "北山" || info.Fingerprint != leader.pin {
			t.Fatalf("%d %+v", c, info)
		}
	}
	var got []byte
	if c := leader.call(fresh, "GET", ws+"/files/"+sha, nil, &got); c != 200 || !bytes.Equal(got, photo) {
		t.Fatalf("photo: %d %q", c, got)
	}
	// The leader's phone asks from where it was, further than the backup goes, and still gets what is new.
	push(li, fresh, after, "D003", pull(li, fresh, 0).Seq)
	push(li, fresh, first, "D001 改", pull(li, fresh, 0).Seq)
	news := pull(leader, fresh, seen)
	if news.name(after) != "D003" || news.name(first) != "D001 改" {
		t.Fatalf("changes after the restore are missed by a phone that was ahead of the backup: %+v", news)
	}
	// And what it writes without having seen that is a conflict, not lost.
	push(leader, fresh, first, "D001 组长", seen)
	if all := pull(leader, fresh, 0); len(all.Conflicts) != 1 || all.Conflicts[0].Row != first || all.Conflicts[0].Lost.Value != "D001 改" {
		t.Fatalf("written over unasked: %+v", all.Conflicts)
	}
}

// A copy of the whole folder of a server that was killed, its journal not yet in the database.
func TestRestoreFromAServersFolder(t *testing.T) {
	bin := build(t)
	old := &machine{t: t, bin: bin, dir: filepath.Join(t.TempDir(), "old")}
	old.start()
	if c := (phone{t: t}).call(old, "POST", "/workspaces", map[string]string{"name": "南山", "nickname": "组长", "device": "a"}, nil); c != 201 && c != 200 {
		t.Fatalf("team: %d", c)
	}
	old.stop()
	fresh := &machine{t: t, bin: bin, dir: filepath.Join(t.TempDir(), "new")}
	if out, err := fresh.admin("restore", old.dir); err != nil || !strings.Contains(out, "1 个团队，1 位成员") {
		t.Fatalf("restore: %v\n%s", err, out)
	}

	// Nothing to restore, or a backup cut short: no server is left that starts empty or broken.
	for name, make := range map[string]func(dir string){
		"empty": func(string) {},
		"broken": func(dir string) {
			os.WriteFile(filepath.Join(dir, "geocrew-20261224-010203.db"), bytes.Repeat([]byte("x"), 5000), 0o600)
		},
	} {
		from := t.TempDir()
		make(from)
		none := &machine{t: t, bin: bin, dir: filepath.Join(t.TempDir(), "none")}
		if out, err := none.admin("restore", from); err == nil {
			t.Errorf("%s: %s", name, out)
		}
		if _, err := os.Stat(filepath.Join(none.dir, "geocrew.db")); err == nil {
			t.Errorf("%s: a database is left", name)
		}
	}
	// Without the key the phones have to be told, and the operator is.
	if err := os.RemoveAll(filepath.Join(old.dir, "tls")); err != nil {
		t.Fatal(err)
	}
	bare := &machine{t: t, bin: bin, dir: filepath.Join(t.TempDir(), "bare")}
	if out, err := bare.admin("restore", old.dir); err != nil || !strings.Contains(out, "服务器身份码") {
		t.Fatalf("restore: %v\n%s", err, out)
	}
}
