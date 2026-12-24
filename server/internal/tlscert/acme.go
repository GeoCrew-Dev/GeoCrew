package tlscert

import (
	"context"
	"crypto"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"encoding/pem"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/acme"
)

// Names of what a certificate authority gave, beside the server's own.
const (
	ACMECertFile    = "acme-cert.pem"
	ACMEAccountFile = "acme-account.pem"
)

// LetsEncrypt is the directory of Let's Encrypt, the authority used when none is named.
const LetsEncrypt = acme.LetsEncryptURL

// shortLived is the kind of certificate Let's Encrypt gives to addresses: some six days long.
const shortLived acme.ProfileName = "shortlived"

// ACMEOptions says who the server is to an authority, and how it shows it.
type ACMEOptions struct {
	// Dir holds the certificates, the server's own key among them.
	Dir string
	// Hosts are the names and addresses the certificate is for.
	Hosts []string
	// Email, if any, is where the authority may write.
	Email string
	// Directory is the authority; empty is Let's Encrypt.
	Directory string
	// HTTPAddr is where the authority's question over plain HTTP is answered,
	// listened on only while it is asked; the authority always comes to port
	// 80 of each host. Empty answers over TLS on the server's own port
	// instead, which the authority must then reach as port 443.
	HTTPAddr string
	Client   *http.Client
	Log      *slog.Logger
}

// ACME keeps a certificate from an authority for the server (ADR 0014). It is
// for the key the server made on first start, so phones that pinned that key
// go on; and until there is one, the server's own certificate stands in.
type ACME struct {
	opts ACMEOptions
	self tls.Certificate
	now  func() time.Time

	mu         sync.Mutex
	cert       *tls.Certificate // nil until there is one
	failure    Failure          // the last time it was asked for in vain; none once it has come
	challenges map[string]*tls.Certificate
}

// Failure is why an authority gave no certificate, and when it was asked;
// zero for none.
type Failure struct {
	Reason string
	At     time.Time
}

// NewACME takes up the certificate kept in the folder, if it still serves.
// Self is the server's own, from [SelfSigned].
func NewACME(self tls.Certificate, opts ACMEOptions) (*ACME, error) {
	if opts.Directory == "" {
		opts.Directory = LetsEncrypt
	}
	if opts.Log == nil {
		opts.Log = slog.New(slog.DiscardHandler)
	}
	hosts, err := Hosts(opts.Hosts, opts.Directory == LetsEncrypt)
	if err != nil {
		return nil, err
	}
	opts.Hosts = hosts
	a := &ACME{opts: opts, self: self, now: time.Now, challenges: map[string]*tls.Certificate{}}
	chain, err := os.ReadFile(filepath.Join(opts.Dir, ACMECertFile))
	switch {
	case errors.Is(err, os.ErrNotExist):
	case err != nil:
		return nil, err
	default:
		if cert, err := a.fits(chain); err != nil {
			opts.Log.Info("the kept certificate is not used, asking for another", "why", err)
		} else {
			a.cert = cert
		}
	}
	return a, nil
}

// Hosts checks the names and addresses a certificate is asked for. An
// authority the world trusts knows only public ones.
func Hosts(hosts []string, public bool) ([]string, error) {
	out := []string{}
	for _, h := range hosts {
		h = strings.ToLower(strings.Trim(strings.TrimSpace(h), "[]"))
		if h == "" {
			continue
		}
		if ip, err := netip.ParseAddr(h); err == nil {
			ip = ip.Unmap()
			if ip.Zone() != "" || public && (!ip.IsGlobalUnicast() || ip.IsPrivate() || sharedAddresses.Contains(ip)) {
				return nil, fmt.Errorf("%s is an address of a local network: no public authority gives it a certificate; use -tls self", h)
			}
			h = ip.String()
		} else if !dnsName(h) {
			return nil, fmt.Errorf("%q is neither a name such as geo.example.org nor an address: leave out https:// and the port", h)
		} else if public && !strings.Contains(h, ".") {
			return nil, fmt.Errorf("%s is a name of a local network: no public authority gives it a certificate; use -tls self", h)
		}
		if !slices.Contains(out, h) {
			out = append(out, h)
		}
	}
	if len(out) == 0 {
		return nil, errors.New("a certificate is for a name or an address: give at least one")
	}
	return out, nil
}

// The addresses of carriers' own networks (RFC 6598), which many homes are behind.
var sharedAddresses = netip.MustParsePrefix("100.64.0.0/10")

func dnsName(s string) bool {
	if len(s) > 253 {
		return false
	}
	for _, label := range strings.Split(s, ".") {
		if label == "" || len(label) > 63 || label[0] == '-' || label[len(label)-1] == '-' {
			return false
		}
		for _, c := range label {
			if (c < 'a' || c > 'z') && (c < '0' || c > '9') && c != '-' {
				return false
			}
		}
	}
	return true
}

func isIP(host string) bool { return net.ParseIP(host) != nil }

// fits makes a certificate of a chain in PEM when it is for the server's key
// and all of its hosts, and not past its time.
func (a *ACME) fits(chain []byte) (*tls.Certificate, error) {
	cert := tls.Certificate{PrivateKey: a.self.PrivateKey}
	for rest := chain; ; {
		var b *pem.Block
		if b, rest = pem.Decode(rest); b == nil {
			break
		}
		if b.Type == "CERTIFICATE" {
			cert.Certificate = append(cert.Certificate, b.Bytes)
		}
	}
	if len(cert.Certificate) == 0 {
		return nil, errors.New("there is no certificate in it")
	}
	leaf, err := x509.ParseCertificate(cert.Certificate[0])
	if err != nil {
		return nil, err
	}
	type public interface{ Equal(crypto.PublicKey) bool }
	if k, ok := a.self.PrivateKey.(crypto.Signer).Public().(public); !ok || !k.Equal(leaf.PublicKey) {
		return nil, errors.New("it is for another key")
	}
	for _, h := range a.opts.Hosts {
		if err := leaf.VerifyHostname(h); err != nil {
			return nil, err
		}
	}
	if !a.now().Before(leaf.NotAfter) {
		return nil, fmt.Errorf("it ended %s", leaf.NotAfter.UTC().Format(time.RFC3339))
	}
	cert.Leaf = leaf
	return &cert, nil
}

// TLSConfig serves the certificate of the moment.
func (a *ACME) TLSConfig() *tls.Config {
	c := &tls.Config{MinVersion: tls.VersionTLS12, GetCertificate: a.certificate}
	if a.opts.HTTPAddr == "" {
		c.NextProtos = []string{"h2", "http/1.1", acme.ALPNProto}
	}
	return c
}

func (a *ACME) certificate(hello *tls.ClientHelloInfo) (*tls.Certificate, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	if slices.Equal(hello.SupportedProtos, []string{acme.ALPNProto}) {
		if c := a.challenges[strings.ToLower(hello.ServerName)]; c != nil {
			return c, nil
		}
		return nil, errors.New("no question of an authority is open for this name")
	}
	if a.cert != nil {
		return a.cert, nil
	}
	return &a.self, nil
}

// Until is when the authority's certificate ends; zero when there is none.
func (a *ACME) Until() time.Time {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.cert == nil {
		return time.Time{}
	}
	return a.cert.Leaf.NotAfter
}

// Failed is the last failure since there was a certificate: what the operator
// is to see to before the one there is ends.
func (a *ACME) Failed() Failure {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.failure
}

func (a *ACME) failed(f Failure) {
	a.mu.Lock()
	defer a.mu.Unlock()
	a.failure = f
}

// due is when to ask for the next certificate: with a third of its time left,
// or half for those of a few days.
func (a *ACME) due() time.Time {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.cert == nil {
		return time.Time{}
	}
	life := a.cert.Leaf.NotAfter.Sub(a.cert.Leaf.NotBefore)
	left := life / 3
	if life < 10*24*time.Hour {
		left = life / 2
	}
	return a.cert.Leaf.NotAfter.Add(-left)
}

// Run asks for a certificate when it is time to, until ctx ends. A failure is
// logged and tried again, later each time: authorities count failures, and
// Let's Encrypt allows five an hour.
func (a *ACME) Run(ctx context.Context) {
	fails := 0
	var again time.Time
	for {
		if now := a.now(); !now.Before(a.due()) && !now.Before(again) {
			if err := a.Obtain(ctx); err == nil {
				fails = 0
				a.failed(Failure{})
				a.opts.Log.Info("certificate from the authority", "hosts", strings.Join(a.opts.Hosts, " "), "until", a.Until().UTC().Format(time.RFC3339))
			} else if ctx.Err() == nil {
				wait := pause(fails, err)
				fails, again = fails+1, a.now().Add(wait)
				a.failed(Failure{Reason: err.Error(), At: a.now()})
				until := "none yet: the server's own certificate is served"
				if t := a.Until(); !t.IsZero() {
					until = t.UTC().Format(time.RFC3339)
				}
				a.opts.Log.Error("no certificate from the authority", "err", err, "next_try_in", wait.Round(time.Minute).String(), "current_one_until", until)
			}
		}
		// The wall clock is looked at each minute: a machine that slept must not wait on.
		select {
		case <-ctx.Done():
			return
		case <-time.After(time.Minute):
		}
	}
}

// pause is how long to wait after the failure that followed fails others.
func pause(fails int, err error) time.Duration {
	wait := min(15*time.Minute<<min(fails, 10), 6*time.Hour)
	var e *acme.Error
	if errors.As(err, &e) {
		if after, ok := acme.RateLimit(e); ok {
			wait = max(wait, min(after, 24*time.Hour))
		}
	}
	return wait
}

// Obtain asks the authority for a certificate now, and keeps and serves it.
func (a *ACME) Obtain(ctx context.Context) error {
	ctx, cancel := context.WithTimeout(ctx, 5*time.Minute)
	defer cancel()
	account, err := a.account()
	if err != nil {
		return err
	}
	c := &acme.Client{Key: account, DirectoryURL: a.opts.Directory, HTTPClient: a.opts.Client, UserAgent: "geocrew-server",
		// Told to come back later, Run does; only what passes by itself is tried again at once.
		RetryBackoff: func(n int, _ *http.Request, resp *http.Response) time.Duration {
			if n > 3 || resp.StatusCode == http.StatusTooManyRequests {
				return -1
			}
			return time.Duration(n) * time.Second
		}}
	dir, err := c.Discover(ctx)
	if err != nil {
		return fmt.Errorf("the authority cannot be reached: %w", err)
	}
	contact := []string{}
	if a.opts.Email != "" {
		contact = append(contact, "mailto:"+a.opts.Email)
	}
	// The terms are the operator's to accept: config asks for it.
	if _, err := c.Register(ctx, &acme.Account{Contact: contact}, acme.AcceptTOS); err != nil && !errors.Is(err, acme.ErrAccountAlreadyExists) {
		return fmt.Errorf("account: %w", err)
	}
	ids := []acme.AuthzID{}
	opts := []acme.OrderOption{}
	for _, h := range a.opts.Hosts {
		if isIP(h) {
			ids = append(ids, acme.IPIDs(h)...)
			// Asked of those that offer it: others have but one kind.
			if _, ok := dir.Profiles[shortLived]; ok && len(opts) == 0 {
				opts = append(opts, acme.WithOrderIssuanceProfile(shortLived))
			}
		} else {
			ids = append(ids, acme.DomainIDs(h)...)
		}
	}
	order, err := c.AuthorizeOrder(ctx, ids, opts...)
	if err != nil {
		return fmt.Errorf("order: %w", err)
	}
	if err := a.prove(ctx, c, order.AuthzURLs); err != nil {
		return err
	}
	ready, err := c.WaitOrder(ctx, order.URI)
	if err != nil {
		return fmt.Errorf("order: %w", err)
	}
	request := &x509.CertificateRequest{}
	for _, h := range a.opts.Hosts {
		if ip := net.ParseIP(h); ip != nil {
			request.IPAddresses = append(request.IPAddresses, ip)
		} else {
			request.DNSNames = append(request.DNSNames, h)
		}
	}
	csr, err := x509.CreateCertificateRequest(rand.Reader, request, a.self.PrivateKey)
	if err != nil {
		return err
	}
	// Neither answer need say which order it is about, so the first one goes along.
	ready.URI = order.URI
	ders, _, err := c.CreateCertFromOrder(ctx, ready, csr, true)
	if err != nil {
		return fmt.Errorf("certificate: %w", err)
	}
	var chain []byte
	for _, der := range ders {
		chain = append(chain, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})...)
	}
	cert, err := a.fits(chain)
	if err != nil {
		return fmt.Errorf("the authority gave a certificate that does not serve: %w", err)
	}
	// Served even when it cannot be kept: then the next start asks again.
	a.mu.Lock()
	a.cert = cert
	a.mu.Unlock()
	if err := write(filepath.Join(a.opts.Dir, ACMECertFile), chain, 0o644); err != nil {
		a.opts.Log.Error("the certificate could not be kept: the next start asks for another", "err", err)
	}
	return nil
}

// account is the key the authority knows the server by, made on first use.
func (a *ACME) account() (crypto.Signer, error) {
	path := filepath.Join(a.opts.Dir, ACMEAccountFile)
	raw, err := os.ReadFile(path)
	if err == nil {
		b, _ := pem.Decode(raw)
		if b == nil {
			return nil, fmt.Errorf("%s holds no key: remove it, and a new account is made", path)
		}
		key, err := x509.ParsePKCS8PrivateKey(b.Bytes)
		if err != nil {
			return nil, fmt.Errorf("%s: %w", path, err)
		}
		signer, ok := key.(crypto.Signer)
		if !ok {
			return nil, fmt.Errorf("%s holds a key that cannot sign", path)
		}
		return signer, nil
	}
	if !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return nil, err
	}
	der, err := x509.MarshalPKCS8PrivateKey(key)
	if err != nil {
		return nil, err
	}
	return key, write(path, pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der}), 0o600)
}

// prove answers the authority's questions, one for each host.
func (a *ACME) prove(ctx context.Context, c *acme.Client, urls []string) error {
	type question struct {
		url, host string
		challenge *acme.Challenge
	}
	kind := "http-01"
	if a.opts.HTTPAddr == "" {
		kind = "tls-alpn-01"
	}
	open := []question{}
	answers := map[string]string{} // by path
	for _, u := range urls {
		z, err := c.GetAuthorization(ctx, u)
		if err != nil {
			return fmt.Errorf("order: %w", err)
		}
		if z.Status == acme.StatusValid {
			continue // shown a short while ago
		}
		i := slices.IndexFunc(z.Challenges, func(ch *acme.Challenge) bool { return ch.Type == kind })
		if i < 0 {
			return fmt.Errorf("the authority does not offer %s for %s", kind, z.Identifier.Value)
		}
		q := question{u, z.Identifier.Value, z.Challenges[i]}
		if kind == "http-01" {
			if answers[c.HTTP01ChallengePath(q.challenge.Token)], err = c.HTTP01ChallengeResponse(q.challenge.Token); err != nil {
				return err
			}
		} else {
			cert, err := c.TLSALPN01ChallengeCert(q.challenge.Token, q.host)
			if err != nil {
				return err
			}
			name := serverName(q.host)
			a.mu.Lock()
			a.challenges[name] = &cert
			a.mu.Unlock()
			defer func() {
				a.mu.Lock()
				delete(a.challenges, name)
				a.mu.Unlock()
			}()
		}
		open = append(open, q)
	}
	if len(answers) > 0 {
		l, err := net.Listen("tcp", a.opts.HTTPAddr)
		if err != nil {
			return fmt.Errorf("the authority asks on port 80, and this server cannot listen on %s: %w", a.opts.HTTPAddr, err)
		}
		srv := &http.Server{ReadHeaderTimeout: 10 * time.Second, Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			answer, ok := answers[r.URL.Path]
			if !ok {
				http.NotFound(w, r)
				return
			}
			w.Header().Set("Content-Type", "application/octet-stream")
			w.Write([]byte(answer))
		})}
		go srv.Serve(l)
		defer srv.Close()
	}
	for _, q := range open {
		if _, err := c.Accept(ctx, q.challenge); err != nil {
			return fmt.Errorf("%s: %w", q.host, err)
		}
	}
	for _, q := range open {
		if _, err := c.WaitAuthorization(ctx, q.url); err != nil {
			return fmt.Errorf("the authority could not reach this server as %s: %w", q.host, err)
		}
	}
	return nil
}

// serverName is what the authority calls host in its TLS question: an address
// is asked for by its reverse name (RFC 8738).
func serverName(host string) string {
	ip, err := netip.ParseAddr(host)
	if err != nil {
		return host
	}
	b := ip.AsSlice()
	slices.Reverse(b)
	var s strings.Builder
	for _, x := range b {
		if ip.Is4() {
			s.WriteString(strconv.Itoa(int(x)) + ".")
		} else {
			fmt.Fprintf(&s, "%x.%x.", x&15, x>>4)
		}
	}
	if ip.Is4() {
		return s.String() + "in-addr.arpa"
	}
	return s.String() + "ip6.arpa"
}
