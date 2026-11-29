// Package netguard keeps the requests the server makes to addresses others
// give it off the server's own network: members' push endpoints (UnifiedPush)
// and a team's model service (protocol v1 13.4). The check is made on the
// address dialed, after the name is resolved, so a name that resolves to the
// server's own network is refused too.
package netguard

import (
	"fmt"
	"net"
	"syscall"
)

// sharedCGNAT is the carriers' shared address space, 100.64.0.0/10.
var sharedCGNAT = &net.IPNet{IP: net.IPv4(100, 64, 0, 0), Mask: net.CIDRMask(10, 32)}

// Public reports whether ip is an address on the internet: not this machine,
// a private or link-local network, a carrier's shared range, "this network"
// (0.0.0.0/8), a multicast or an unspecified address.
func Public(ip net.IP) bool {
	if ip4 := ip.To4(); ip4 != nil {
		ip = ip4
		if ip4[0] == 0 || sharedCGNAT.Contains(ip4) {
			return false
		}
	}
	return !(ip.IsLoopback() || ip.IsPrivate() || ip.IsLinkLocalUnicast() || ip.IsLinkLocalMulticast() ||
		ip.IsInterfaceLocalMulticast() || ip.IsMulticast() || ip.IsUnspecified())
}

// Control is a net.Dialer Control that refuses any address that is not
// public, unless allow; what names the kind of address in the error.
func Control(allow bool, what string) func(network, address string, c syscall.RawConn) error {
	return func(_, address string, _ syscall.RawConn) error {
		if allow {
			return nil
		}
		host, _, err := net.SplitHostPort(address)
		if err != nil {
			return err
		}
		if ip := net.ParseIP(host); ip == nil || !Public(ip) {
			return fmt.Errorf("%s address %s is not a public address", what, host)
		}
		return nil
	}
}
