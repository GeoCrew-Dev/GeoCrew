package main

import (
	"bufio"
	"crypto/rand"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
)

// wsFirst opens the WebSocket at path with token in the Authorization header
// and reads the first text message the server sends, with the standard
// library alone: the upgrade over net/http, then one unmasked frame from the
// server (RFC 6455). A refused upgrade gives its status and no message.
func (c *client) wsFirst(path, token string) (int, map[string]any, error) {
	key := make([]byte, 16)
	rand.Read(key)
	req, err := http.NewRequest(http.MethodGet, c.base+path, nil)
	if err != nil {
		return 0, nil, err
	}
	req.Header.Set("Connection", "Upgrade")
	req.Header.Set("Upgrade", "websocket")
	req.Header.Set("Sec-WebSocket-Version", "13")
	req.Header.Set("Sec-WebSocket-Key", base64.StdEncoding.EncodeToString(key))
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	// Without the client's timeout: a timed body is not the upgraded connection.
	resp, err := (&http.Client{Transport: c.http.Transport}).Do(req)
	if err != nil {
		return 0, nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusSwitchingProtocols {
		return resp.StatusCode, nil, nil
	}
	conn, ok := resp.Body.(io.ReadWriteCloser)
	if !ok {
		return resp.StatusCode, nil, fmt.Errorf("the upgraded connection cannot be read")
	}
	r := bufio.NewReader(conn)
	head := make([]byte, 2)
	if _, err := io.ReadFull(r, head); err != nil {
		return resp.StatusCode, nil, err
	}
	if op := head[0] & 0x0f; op != 1 {
		return resp.StatusCode, nil, fmt.Errorf("the first frame is not text (opcode %d)", op)
	}
	if head[1]&0x80 != 0 {
		return resp.StatusCode, nil, fmt.Errorf("a frame from the server is masked")
	}
	n := uint64(head[1] & 0x7f)
	switch n {
	case 126:
		var b [2]byte
		if _, err := io.ReadFull(r, b[:]); err != nil {
			return resp.StatusCode, nil, err
		}
		n = uint64(binary.BigEndian.Uint16(b[:]))
	case 127:
		var b [8]byte
		if _, err := io.ReadFull(r, b[:]); err != nil {
			return resp.StatusCode, nil, err
		}
		n = binary.BigEndian.Uint64(b[:])
	}
	if n > 1<<20 {
		return resp.StatusCode, nil, fmt.Errorf("a first message of %d bytes", n)
	}
	payload := make([]byte, n)
	if _, err := io.ReadFull(r, payload); err != nil {
		return resp.StatusCode, nil, err
	}
	var m map[string]any
	if err := json.Unmarshal(payload, &m); err != nil {
		return resp.StatusCode, nil, fmt.Errorf("the first message is not JSON: %s", clip(payload))
	}
	return resp.StatusCode, m, nil
}
