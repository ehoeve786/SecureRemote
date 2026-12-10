package srnet

import (
	"crypto/tls"
	"errors"
	"fmt"
	"net/http"
	"net/http/httputil"
	"net/url"
	"syscall"
	"time"
)

// mcpStoppedBody is the 503 body while the phone's MCP server is stopped: a JSON-RPC error, so an MCP client can
// show it. The id is null because the request is not parsed.
const mcpStoppedBody = `{"jsonrpc":"2.0","id":null,"error":{"code":-32000,"message":"SecureRemote's MCP server is stopped on the phone. Start it in the app (Settings > MCP server) and retry."}}`

// mcpStoppedRetrySeconds is the Retry-After on that 503.
const mcpStoppedRetrySeconds = "30"

// newProxyServer serves HTTP already decrypted by its listener, forwarding every request to the
// MCP server's loopback-only remote port, 127.0.0.1:targetPort. Adapted from PocketPilot.
// onDown runs when a request finds the MCP server stopped (connection refused); it may be nil.
func newProxyServer(targetPort int, logs *ring, onDown func()) *http.Server {
	target := &url.URL{Scheme: "http", Host: fmt.Sprintf("127.0.0.1:%d", targetPort)}
	proxy := &httputil.ReverseProxy{
		Rewrite: func(r *httputil.ProxyRequest) {
			r.SetURL(target)
			// Keep the public host name: the MCP server checks it.
			r.Out.Host = r.In.Host
			r.SetXForwarded()
		},
		// Stream MCP's server-sent events without buffering.
		FlushInterval: -1,
		ErrorHandler: func(w http.ResponseWriter, _ *http.Request, err error) {
			if errors.Is(err, syscall.ECONNREFUSED) {
				// Stopped (idle timeout, screen-off, Stop): a temporary state, so 503 with a retry time, not 502.
				// The server is not started from here; the owner is told and decides.
				w.Header().Set("Retry-After", mcpStoppedRetrySeconds)
				w.Header().Set("Content-Type", "application/json")
				w.WriteHeader(http.StatusServiceUnavailable)
				_, _ = w.Write([]byte(mcpStoppedBody))
				if onDown != nil {
					go onDown()
				}
				return
			}
			http.Error(w, "SecureRemote's MCP server did not answer: "+err.Error(), http.StatusBadGateway)
		},
	}
	return &http.Server{
		Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			start := time.Now()
			proxy.ServeHTTP(w, r)
			// Method, path and time only: tokens and bodies are not logged.
			logs.logf("srnet: %s %s %s in %v", r.Method, r.Host, r.URL.Path, time.Since(start).Round(time.Millisecond))
		}),
		ReadHeaderTimeout: 30 * time.Second,
		// TLS is already terminated by the listener.
		TLSNextProto: map[string]func(*http.Server, *tls.Conn, http.Handler){},
	}
}
