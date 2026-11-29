package netguard

import (
	"net"
	"strings"
	"testing"
)

func TestPublic(t *testing.T) {
	for addr, public := range map[string]bool{
		"8.8.8.8": true, "2606:4700::1111": true,
		"127.0.0.1": false, "10.1.2.3": false, "192.168.1.1": false, "172.20.0.1": false, "169.254.169.254": false,
		"100.64.0.1": false, "100.127.255.255": false, "100.128.0.1": true, "0.0.0.0": false, "0.1.2.3": false,
		"224.0.0.1": false, "::1": false, "fd00::1": false, "fe80::1": false, "::ffff:127.0.0.1": false, "::": false,
	} {
		if Public(net.ParseIP(addr)) != public {
			t.Errorf("%s public: want %v", addr, public)
		}
	}
}

func TestControl(t *testing.T) {
	if err := Control(false, "test")("tcp", "127.0.0.1:443", nil); err == nil || !strings.Contains(err.Error(), "not a public address") {
		t.Fatalf("loopback: %v", err)
	}
	if err := Control(false, "test")("tcp", "8.8.8.8:443", nil); err != nil {
		t.Fatalf("public: %v", err)
	}
	if err := Control(true, "test")("tcp", "127.0.0.1:443", nil); err != nil {
		t.Fatalf("allowed: %v", err)
	}
}
