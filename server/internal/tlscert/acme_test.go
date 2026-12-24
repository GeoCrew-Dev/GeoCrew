package tlscert

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/asn1"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

// authority is a certificate authority that speaks ACME (RFC 8555), as far as
// a server that wants a certificate sees it. It checks what a real one does:
// who signed each request, that nothing is sent twice, and that the server
// answers its question where it says it is.
type authority struct {
	t       *testing.T
	srv     *httptest.Server
	key     *ecdsa.PrivateKey
	root    *x509.Certificate
	life    time.Duration // how long its certificates are
	http    string        // where it finds port 80 of every host
	https   string        // and port 443
	limited bool

	mu      sync.Mutex
	nonces  map[string]bool
	account *ecdsa.PublicKey
	made    int // accounts
	orders  []*order
}

type order struct {
	profile string
	hosts   []map[string]string
	shown   []bool
	wrong   []string // why a host was not shown to be the server's
	cert    []byte
}

func newAuthority(t *testing.T, life time.Duration) *authority {
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tmpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "Test Authority"}, NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().AddDate(1, 0, 0),
		IsCA: true, BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	root, _ := x509.ParseCertificate(der)
	ca := &authority{t: t, key: key, root: root, life: life, nonces: map[string]bool{}}
	ca.srv = httptest.NewTLSServer(ca)
	t.Cleanup(ca.srv.Close)
	return ca
}

func unb64(s string) []byte { b, _ := base64.RawURLEncoding.DecodeString(s); return b }

// signed reads a request and checks who made it: the account's key, or a new one's for newAccount.
func (ca *authority) signed(r *http.Request, claims any) error {
	var jws struct{ Protected, Payload, Signature string }
	if err := json.NewDecoder(r.Body).Decode(&jws); err != nil {
		return err
	}
	var head struct {
		Alg, Nonce, URL, Kid string
		JWK                  *struct{ X, Y string }
	}
	if err := json.Unmarshal(unb64(jws.Protected), &head); err != nil {
		return err
	}
	if !ca.nonces[head.Nonce] {
		return fmt.Errorf("badNonce")
	}
	delete(ca.nonces, head.Nonce)
	if head.URL != ca.srv.URL+r.URL.Path {
		return fmt.Errorf("signed for %s", head.URL)
	}
	key := ca.account
	if head.JWK != nil {
		key = &ecdsa.PublicKey{Curve: elliptic.P256(), X: new(big.Int).SetBytes(unb64(head.JWK.X)), Y: new(big.Int).SetBytes(unb64(head.JWK.Y))}
		if r.URL.Path == "/new-account" && (ca.account == nil || !ca.account.Equal(key)) {
			ca.account = key
			ca.made++
		}
	} else if head.Kid != ca.srv.URL+"/account" {
		return fmt.Errorf("account %q", head.Kid)
	}
	sig, sum := unb64(jws.Signature), sha256.Sum256([]byte(jws.Protected+"."+jws.Payload))
	if key == nil || len(sig) != 64 || !ecdsa.Verify(key, sum[:], new(big.Int).SetBytes(sig[:32]), new(big.Int).SetBytes(sig[32:])) {
		return fmt.Errorf("the signature is wrong")
	}
	if claims != nil && jws.Payload != "" {
		return json.Unmarshal(unb64(jws.Payload), claims)
	}
	return nil
}

func (ca *authority) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	ca.mu.Lock()
	defer ca.mu.Unlock()
	nonce := fmt.Sprint("n", time.Now().UnixNano())
	ca.nonces[nonce] = true
	w.Header().Set("Replay-Nonce", nonce)
	w.Header().Set("Content-Type", "application/json")
	u := ca.srv.URL
	answer := func(status int, v any) { w.WriteHeader(status); json.NewEncoder(w).Encode(v) }
	refuse := func(status int, kind, why string) {
		w.Header().Set("Content-Type", "application/problem+json")
		answer(status, map[string]any{"type": "urn:ietf:params:acme:error:" + kind, "detail": why})
	}
	var claims struct {
		TermsOfServiceAgreed bool
		Contact              []string
		Identifiers          []map[string]string
		Profile, CSR         string
	}
	if r.Method == http.MethodPost {
		if err := ca.signed(r, &claims); err != nil {
			refuse(400, "malformed", err.Error())
			return
		}
	}
	var i, j int
	state := func(o *order) map[string]any {
		urls, status := []string{}, "ready"
		for k := range o.hosts {
			urls = append(urls, fmt.Sprintf("%s/authz/%d/%d", u, i, k))
			if !o.shown[k] {
				status = "pending"
			}
		}
		out := map[string]any{"identifiers": o.hosts, "authorizations": urls, "finalize": fmt.Sprintf("%s/finalize/%d", u, i)}
		if o.cert != nil {
			status, out["certificate"] = "valid", fmt.Sprintf("%s/cert/%d", u, i)
		}
		out["status"] = status
		return out
	}
	switch p := r.URL.Path; {
	case p == "/directory":
		answer(200, map[string]any{"newNonce": u + "/new-nonce", "newAccount": u + "/new-account", "newOrder": u + "/new-order", "revokeCert": u + "/revoke", "keyChange": u + "/key",
			"meta": map[string]any{"termsOfService": u + "/terms", "profiles": map[string]string{"classic": "long", "shortlived": "six days"}}})
	case p == "/new-nonce":
	case p == "/new-account":
		if !claims.TermsOfServiceAgreed {
			refuse(403, "userActionRequired", "the terms are not accepted")
			return
		}
		w.Header().Set("Location", u+"/account")
		answer(201, map[string]any{"status": "valid"})
	case p == "/new-order":
		if ca.limited {
			w.Header().Set("Retry-After", "7200")
			refuse(429, "rateLimited", "too many certificates already issued")
			return
		}
		for _, h := range claims.Identifiers {
			if h["type"] == "ip" && claims.Profile != "shortlived" {
				refuse(400, "rejectedIdentifier", "addresses need the shortlived profile")
				return
			}
		}
		ca.orders = append(ca.orders, &order{profile: claims.Profile, hosts: claims.Identifiers, shown: make([]bool, len(claims.Identifiers)), wrong: make([]string, len(claims.Identifiers))})
		i = len(ca.orders) - 1
		w.Header().Set("Location", fmt.Sprintf("%s/order/%d", u, i))
		answer(201, state(ca.orders[i]))
	case scan(p, "/order/%d", &i):
		answer(200, state(ca.orders[i]))
	case scan(p, "/authz/%d/%d", &i, &j), scan(p, "/challenge/http/%d/%d", &i, &j), scan(p, "/challenge/tls/%d/%d", &i, &j):
		o, token := ca.orders[i], fmt.Sprintf("token-%d-%d", i, j)
		if strings.HasPrefix(p, "/challenge/") {
			host := o.hosts[j]["value"]
			var err error
			if strings.Contains(p, "http") {
				err = ca.askHTTP(host, token)
			} else {
				err = ca.askTLS(host, token)
			}
			if o.shown[j] = err == nil; err != nil {
				o.wrong[j] = err.Error()
			}
		}
		status := "pending"
		if o.shown[j] {
			status = "valid"
		} else if o.wrong[j] != "" {
			status = "invalid"
		}
		ch := func(kind, at string) map[string]any {
			c := map[string]any{"type": kind, "url": fmt.Sprintf("%s/challenge/%s/%d/%d", u, at, i, j), "token": token, "status": status}
			if o.wrong[j] != "" {
				c["error"] = map[string]any{"type": "urn:ietf:params:acme:error:connection", "detail": o.wrong[j], "status": 400}
			}
			return c
		}
		if strings.HasPrefix(p, "/authz/") {
			answer(200, map[string]any{"status": status, "identifier": o.hosts[j], "challenges": []any{map[string]any{"type": "dns-01", "url": u + "/no", "token": token, "status": "pending"}, ch("http-01", "http"), ch("tls-alpn-01", "tls")}})
		} else {
			answer(200, ch("http-01", "http"))
		}
	case scan(p, "/finalize/%d", &i):
		o := ca.orders[i]
		if state(o)["status"] != "ready" {
			refuse(403, "orderNotReady", "not every host was shown")
			return
		}
		csr, err := x509.ParseCertificateRequest(unb64(claims.CSR))
		if err != nil || csr.CheckSignature() != nil || len(csr.DNSNames)+len(csr.IPAddresses) != len(o.hosts) {
			refuse(400, "badCSR", fmt.Sprint(err, csr))
			return
		}
		life := ca.life
		der, err := x509.CreateCertificate(rand.Reader, &x509.Certificate{SerialNumber: big.NewInt(int64(100 + i)), DNSNames: csr.DNSNames, IPAddresses: csr.IPAddresses,
			NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(life), KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}, ca.root, csr.PublicKey, ca.key)
		if err != nil {
			ca.t.Error(err)
		}
		o.cert = append(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: ca.root.Raw})...)
		// As Let's Encrypt does: not made at once, and no word of where the order is.
		busy := state(o)
		busy["status"] = "processing"
		delete(busy, "certificate")
		answer(200, busy)
	case scan(p, "/cert/%d", &i):
		w.Header().Set("Content-Type", "application/pem-certificate-chain")
		w.Write(ca.orders[i].cert)
	default:
		refuse(404, "malformed", p)
	}
}

func scan(path, format string, into ...any) bool {
	n, err := fmt.Sscanf(path, format, into...)
	return err == nil && n == len(into)
}

// thumb is the account key's name (RFC 7638), which the answers carry.
func (ca *authority) thumb() string {
	b := func(n *big.Int) string { return base64.RawURLEncoding.EncodeToString(n.FillBytes(make([]byte, 32))) }
	sum := sha256.Sum256(fmt.Appendf(nil, `{"crv":"P-256","kty":"EC","x":"%s","y":"%s"}`, b(ca.account.X), b(ca.account.Y)))
	return base64.RawURLEncoding.EncodeToString(sum[:])
}

func (ca *authority) askHTTP(host, token string) error {
	c := &http.Client{Timeout: 2 * time.Second}
	req, _ := http.NewRequest("GET", "http://"+ca.http+"/.well-known/acme-challenge/"+token, nil)
	req.Host = host
	resp, err := c.Do(req)
	if err != nil {
		return fmt.Errorf("%s: timeout during connect (likely firewall problem)", host)
	}
	defer resp.Body.Close()
	if body, _ := io.ReadAll(resp.Body); string(body) != token+"."+ca.thumb() {
		return fmt.Errorf("%s answered %q", host, body)
	}
	return nil
}

func (ca *authority) askTLS(host, token string) error {
	name := host
	if ip := net.ParseIP(host).To4(); ip != nil {
		name = fmt.Sprintf("%d.%d.%d.%d.in-addr.arpa", ip[3], ip[2], ip[1], ip[0])
	}
	conn, err := tls.DialWithDialer(&net.Dialer{Timeout: 2 * time.Second}, "tcp", ca.https, &tls.Config{ServerName: name, NextProtos: []string{"acme-tls/1"}, InsecureSkipVerify: true})
	if err != nil {
		return err
	}
	defer conn.Close()
	st := conn.ConnectionState()
	leaf := st.PeerCertificates[0]
	if st.NegotiatedProtocol != "acme-tls/1" || leaf.VerifyHostname(host) != nil {
		return fmt.Errorf("%s: not the answer: %s %v %v", host, st.NegotiatedProtocol, leaf.DNSNames, leaf.IPAddresses)
	}
	want := sha256.Sum256([]byte(token + "." + ca.thumb()))
	for _, x := range leaf.Extensions {
		if x.Id.Equal(asn1.ObjectIdentifier{1, 3, 6, 1, 5, 5, 7, 1, 31}) {
			var got []byte
			if _, err := asn1.Unmarshal(x.Value, &got); err == nil && x.Critical && string(got) == string(want[:]) {
				return nil
			}
		}
	}
	return fmt.Errorf("%s: the answer is not in its certificate", host)
}

func freePort(t *testing.T) string {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	return l.Addr().String()
}

// serve is a server with the certificate of a, on this machine.
func serve(t *testing.T, a *ACME) string {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	srv := &http.Server{TLSConfig: a.TLSConfig(), ErrorLog: log.New(io.Discard, "", 0), Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.Write([]byte("ok")) })}
	go srv.ServeTLS(l, "", "")
	t.Cleanup(func() { srv.Close() })
	return l.Addr().String()
}

// seen connects to addr as host, trusting only ca when it is not nil, and gives the key's fingerprint.
func seen(addr, host string, ca *authority) (string, error) {
	c := &tls.Config{ServerName: host, InsecureSkipVerify: ca == nil, NextProtos: []string{"h2", "http/1.1"}}
	if ca != nil {
		c.RootCAs = x509.NewCertPool()
		c.RootCAs.AddCert(ca.root)
	}
	conn, err := tls.Dial("tcp", addr, c)
	if err != nil {
		return "", err
	}
	defer conn.Close()
	return Fingerprint(tls.Certificate{Certificate: [][]byte{conn.ConnectionState().PeerCertificates[0].Raw}})
}

func newServer(t *testing.T, ca *authority, dir string, hosts ...string) *ACME {
	t.Helper()
	self, err := SelfSigned(dir, time.Now())
	if err != nil {
		t.Fatal(err)
	}
	a, err := NewACME(self, ACMEOptions{Dir: dir, Hosts: hosts, Directory: ca.srv.URL + "/directory", HTTPAddr: ca.http, Client: ca.srv.Client()})
	if err != nil {
		t.Fatal(err)
	}
	return a
}

func TestACertificateForAnAddressAndAName(t *testing.T) {
	ca := newAuthority(t, 160*time.Hour)
	ca.http = freePort(t)
	dir := t.TempDir()
	a := newServer(t, ca, dir, "geo.example.org", "203.0.113.5")
	addr := serve(t, a)
	pin, err := seen(addr, "geo.example.org", nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := seen(addr, "geo.example.org", ca); err == nil {
		t.Fatal("before there is one, only the server's own certificate is served")
	}
	if err := a.Obtain(context.Background()); err != nil {
		t.Fatal(err)
	}
	for _, host := range []string{"geo.example.org", "203.0.113.5"} {
		got, err := seen(addr, host, ca)
		if err != nil {
			t.Fatalf("%s, checked as a browser does: %v", host, err)
		}
		if got != pin {
			t.Fatalf("phones that pinned the server's own key go on: %s, then %s", pin, got)
		}
	}
	if len(ca.orders) != 1 || ca.orders[0].profile != "shortlived" {
		t.Fatalf("an address needs the short kind: %+v", ca.orders)
	}
	if c, err := net.Dial("tcp", ca.http); err == nil {
		c.Close()
		t.Fatal("port 80 is open only while the authority asks")
	}
	for _, name := range []string{ACMEAccountFile, KeyFile} {
		if info, err := os.Stat(filepath.Join(dir, name)); err != nil || info.Mode().Perm() != 0o600 {
			t.Fatalf("%s is the server's alone: %v", name, err)
		}
	}

	// A restart keeps it: asking at each start would use up what the authority allows.
	again := newServer(t, ca, dir, "geo.example.org", "203.0.113.5")
	if again.Until() != a.Until() || !time.Now().Before(again.due()) {
		t.Fatalf("kept: %v, was %v", again.Until(), a.Until())
	}
	if got, err := seen(serve(t, again), "203.0.113.5", ca); err != nil || got != pin {
		t.Fatalf("after a restart: %s %v", got, err)
	}
	// Half its time later it is due, with days left for things to go wrong.
	again.now = func() time.Time { return time.Now().Add(81 * time.Hour) }
	if again.now().Before(again.due()) {
		t.Fatalf("not due on the fourth day of six: %v", again.due())
	}
	// Another address, and what is kept does not serve.
	if moved := newServer(t, ca, dir, "geo.example.org", "203.0.113.9"); !moved.Until().IsZero() {
		t.Fatal("a certificate for the address before the move is served")
	}
	if ca.made != 1 {
		t.Fatalf("one account: %d", ca.made)
	}
}

func TestACertificateOverTheServersOwnPort(t *testing.T) {
	ca := newAuthority(t, 90*24*time.Hour)
	a := newServer(t, ca, t.TempDir(), "geo.example.org", "203.0.113.5")
	ca.https = serve(t, a)
	if err := a.Obtain(context.Background()); err != nil {
		t.Fatal(err)
	}
	if _, err := seen(ca.https, "203.0.113.5", ca); err != nil {
		t.Fatal(err)
	}
	// Browsers still get HTTP/2, and the question's certificate is gone.
	if len(a.challenges) != 0 {
		t.Fatalf("left over: %v", a.challenges)
	}
	conn, err := tls.Dial("tcp", ca.https, &tls.Config{InsecureSkipVerify: true, NextProtos: []string{"h2"}})
	if err != nil || conn.ConnectionState().NegotiatedProtocol != "h2" {
		t.Fatalf("HTTP/2: %v", err)
	}
	conn.Close()
}

func TestANameAloneTakesTheUsualKind(t *testing.T) {
	ca := newAuthority(t, 90*24*time.Hour)
	ca.http = freePort(t)
	a := newServer(t, ca, t.TempDir(), "geo.example.org")
	if err := a.Obtain(context.Background()); err != nil {
		t.Fatal(err)
	}
	if ca.orders[0].profile != "" {
		t.Fatalf("profile: %q", ca.orders[0].profile)
	}
	if left := a.Until().Sub(a.due()); left < 29*24*time.Hour || left > 31*24*time.Hour {
		t.Fatalf("renewed with a third left: %v", left)
	}
}

func TestWhenTheAuthorityCannotReachTheServer(t *testing.T) {
	ca := newAuthority(t, 160*time.Hour)
	ca.http = freePort(t)
	dir := t.TempDir()
	self, _ := SelfSigned(dir, time.Now())
	// It answers elsewhere than the authority looks, as behind a closed firewall.
	a, err := NewACME(self, ACMEOptions{Dir: dir, Hosts: []string{"203.0.113.5"}, Directory: ca.srv.URL + "/directory", HTTPAddr: freePort(t), Client: ca.srv.Client()})
	if err != nil {
		t.Fatal(err)
	}
	addr := serve(t, a)
	err = a.Obtain(context.Background())
	if err == nil || !strings.Contains(err.Error(), "firewall") || !strings.Contains(err.Error(), "203.0.113.5") {
		t.Fatalf("the authority's own word is passed on: %v", err)
	}
	pin, _ := Fingerprint(self)
	if got, err := seen(addr, "203.0.113.5", nil); err != nil || got != pin {
		t.Fatalf("phones go on with the server's own: %s %v", got, err)
	}
	if _, err := os.Stat(filepath.Join(dir, ACMECertFile)); err == nil {
		t.Fatal("nothing may be kept")
	}

	// Port 80 taken by another program.
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	a.opts.HTTPAddr = l.Addr().String()
	if err := a.Obtain(context.Background()); err == nil || !strings.Contains(err.Error(), "port 80") {
		t.Fatalf("which port is taken: %v", err)
	}

	// A renewal that fails leaves the one there is.
	a.opts.HTTPAddr = ca.http
	if err := a.Obtain(context.Background()); err != nil {
		t.Fatal(err)
	}
	until := a.Until()
	ca.limited = true
	err = a.Obtain(context.Background())
	if err == nil || a.Until() != until {
		t.Fatalf("still the one before: %v", err)
	}
	if w := pause(0, err); w != 2*time.Hour {
		t.Fatalf("as long as the authority says: %v", w)
	}
	if w := pause(0, os.ErrNotExist); w != 15*time.Minute {
		t.Fatalf("first: %v", w)
	}
	if w := pause(60, os.ErrNotExist); w != 6*time.Hour {
		t.Fatalf("in the end: %v", w)
	}
}

func TestRunAsksOnceAndStops(t *testing.T) {
	ca := newAuthority(t, 160*time.Hour)
	ca.http = freePort(t)
	a := newServer(t, ca, t.TempDir(), "203.0.113.5")
	ctx, stop := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() { a.Run(ctx); close(done) }()
	for end := time.Now().Add(10 * time.Second); a.Until().IsZero(); time.Sleep(20 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("no certificate")
		}
	}
	stop()
	<-done
	if len(ca.orders) != 1 {
		t.Fatalf("orders: %d", len(ca.orders))
	}
}

func TestAFailedRenewalIsKeptToBeSeenUntilThereIsACertificate(t *testing.T) {
	ca := newAuthority(t, 160*time.Hour)
	ca.http = freePort(t)
	a := newServer(t, ca, t.TempDir(), "203.0.113.5")
	ca.limited = true
	run := func(until func() bool) {
		ctx, stop := context.WithCancel(context.Background())
		done := make(chan struct{})
		go func() { a.Run(ctx); close(done) }()
		for end := time.Now().Add(10 * time.Second); !until(); time.Sleep(20 * time.Millisecond) {
			if time.Now().After(end) {
				t.Fatal("nothing came of it")
			}
		}
		stop()
		<-done
	}
	run(func() bool { return a.Failed().Reason != "" })
	if f := a.Failed(); f.At.IsZero() || time.Since(f.At) > time.Minute {
		t.Fatalf("when it was asked: %+v", f)
	}
	ca.limited = false
	run(func() bool { return !a.Until().IsZero() && a.Failed().Reason == "" })
}

func TestHosts(t *testing.T) {
	got, err := Hosts([]string{" Geo.Example.org", "", "[2001:DB8::1]", "203.0.113.5", "geo.example.org"}, true)
	if err != nil || strings.Join(got, " ") != "geo.example.org 2001:db8::1 203.0.113.5" {
		t.Fatalf("%v %v", got, err)
	}
	for _, bad := range []string{"192.168.1.5", "10.0.0.1", "100.70.1.1", "127.0.0.1", "169.254.1.1", "fe80::1", "fd00::1", "nas", "https://geo.example.org", "geo.example.org:8080", "geo_1.example.org", "-a.org", "", "北山.cn"} {
		if got, err := Hosts([]string{bad}, true); err == nil {
			t.Errorf("%q taken as %v", bad, got)
		}
	}
	// A company's own authority may know them.
	if got, err := Hosts([]string{"192.168.1.5", "nas"}, false); err != nil || len(got) != 2 {
		t.Fatalf("%v %v", got, err)
	}
	if got := serverName("2001:db8::1"); got != "1.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.8.b.d.0.1.0.0.2.ip6.arpa" {
		t.Fatal(got)
	}
}
