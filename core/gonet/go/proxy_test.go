package srnet

import (
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestProxyForwardsToLoopbackKeepingThePublicHost(t *testing.T) {
	var gotHost, gotPath string
	backend := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotHost, gotPath = r.Host, r.URL.Path
		w.Write([]byte("ok"))
	}))
	defer backend.Close()
	port := backend.Listener.Addr().(*net.TCPAddr).Port

	logs := newRing(10)
	srv := newProxyServer(port, logs, nil)
	rec := httptest.NewRecorder()
	srv.Handler.ServeHTTP(rec, httptest.NewRequest("POST", "https://box.tail1.ts.net/mcp?token=secret", nil))

	if rec.Code != http.StatusOK || rec.Body.String() != "ok" {
		t.Fatalf("status %d body %q", rec.Code, rec.Body.String())
	}
	if gotHost != "box.tail1.ts.net" || gotPath != "/mcp" {
		t.Errorf("backend saw host %q path %q", gotHost, gotPath)
	}
	if !strings.Contains(logs.String(), "srnet: POST box.tail1.ts.net /mcp") {
		t.Errorf("log line missing: %q", logs.String())
	}
	if strings.Contains(logs.String(), "secret") {
		t.Errorf("query string leaked into the log: %q", logs.String())
	}
}

func TestProxyReportsWhenMCPIsDown(t *testing.T) {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := l.Addr().(*net.TCPAddr).Port
	l.Close()

	down := make(chan struct{}, 1)
	srv := newProxyServer(port, newRing(10), func() { down <- struct{}{} })
	rec := httptest.NewRecorder()
	srv.Handler.ServeHTTP(rec, httptest.NewRequest("POST", "https://box.tail1.ts.net/mcp", strings.NewReader("{}")))
	if rec.Code != http.StatusServiceUnavailable {
		t.Errorf("status %d, want 503", rec.Code)
	}
	if rec.Header().Get("Retry-After") != "30" {
		t.Errorf("Retry-After %q", rec.Header().Get("Retry-After"))
	}
	if !strings.Contains(rec.Body.String(), `"jsonrpc":"2.0"`) || !strings.Contains(rec.Body.String(), "stopped on the phone") {
		t.Errorf("body %q", rec.Body.String())
	}
	select {
	case <-down:
	case <-time.After(2 * time.Second):
		t.Error("onDown was not called")
	}
}

type countingListener struct{ n int }

func (c *countingListener) McpDown() { c.n++ }

func TestOwnerIsToldAtMostOncePerInterval(t *testing.T) {
	n := NewNode(t.TempDir(), "box", 1)
	n.downEvery = 200 * time.Millisecond
	l := &countingListener{}
	n.SetMcpDownListener(l)
	for i := 0; i < 5; i++ {
		n.mcpDown() // a client retrying fast
	}
	if l.n != 1 {
		t.Fatalf("told %d times, want 1", l.n)
	}
	time.Sleep(250 * time.Millisecond)
	n.mcpDown()
	if l.n != 2 {
		t.Fatalf("told %d times after the interval, want 2", l.n)
	}
}
