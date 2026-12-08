package tlscert

import (
	"crypto/tls"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestLoadReadsFilesWithTheSameFingerprint(t *testing.T) {
	dir := t.TempDir()
	made, err := SelfSigned(dir, time.Date(2026, 12, 1, 0, 0, 0, 0, time.UTC))
	if err != nil {
		t.Fatal(err)
	}
	loaded, err := Load(filepath.Join(dir, CertFile), filepath.Join(dir, KeyFile))
	if err != nil {
		t.Fatal(err)
	}
	a, _ := Fingerprint(made)
	b, _ := Fingerprint(loaded)
	if a != b {
		t.Fatalf("same files, same pin: %s %s", a, b)
	}
	if _, err := Load(filepath.Join(dir, "none.pem"), filepath.Join(dir, KeyFile)); err == nil {
		t.Fatal("a missing certificate file must be an error")
	}
}

func TestSelfSignedNeverReplacesAKeptCertificate(t *testing.T) {
	dir := t.TempDir()
	if _, err := SelfSigned(dir, time.Now()); err != nil {
		t.Fatal(err)
	}
	// With the key gone the certificate cannot be used, but making a new
	// one would change the pin every phone holds, so it is an error.
	if err := os.Remove(filepath.Join(dir, KeyFile)); err != nil {
		t.Fatal(err)
	}
	cert, _ := os.ReadFile(filepath.Join(dir, CertFile))
	if _, err := SelfSigned(dir, time.Now()); err == nil {
		t.Fatal("a certificate without its key must be an error")
	}
	if after, _ := os.ReadFile(filepath.Join(dir, CertFile)); string(after) != string(cert) {
		t.Fatal("the kept certificate must not be overwritten")
	}
	if _, err := os.Stat(filepath.Join(dir, KeyFile)); err == nil {
		t.Fatal("no new key may be made beside the old certificate")
	}
}

func TestFingerprintNeedsACertificate(t *testing.T) {
	if _, err := Fingerprint(tls.Certificate{}); err == nil {
		t.Fatal("no certificate must be an error")
	}
	if _, err := Fingerprint(tls.Certificate{Certificate: [][]byte{[]byte("not der")}}); err == nil {
		t.Fatal("a broken certificate must be an error")
	}
}
