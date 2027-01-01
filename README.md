# Secure Remote Manager — MCP Server Edition

An Android app (`com.secrm`) that is two things:

- a lightweight SSH client: terminal, SFTP file browser, keys, port forwards, snippets and scheduled jobs;
- an MCP server that lets AI agents (Claude, Grok, Gemini, or any client that can send a bearer token) use the SSH connections the owner has saved, one host at a time and only where the owner allows it.

For the detailed map of the tree, the security rules and CI, read [`AGENTS.md`](AGENTS.md). For current work, open items and release steps, read [`HANDOFF.md`](HANDOFF.md).

## Install

CI builds and signs every push to `main`. The newest APK is always at:

https://github.com/ehoeve786/SecureRemote/releases/download/latest/SecureRemote.apk

Android 11 (API 30) or later, `arm64-v8a` only. Settings → About shows the installed version as `1.0.<run>-<commit>`.

## What it does

**SSH client**
- Keys: generate Ed25519 or RSA 4096 in the app and copy or share the public key, or import an existing one.
- Saved hosts (password or private key), pinned host keys, and a per-host keepalive. Routes can go direct, through Tailscale or through WireGuard. An optional rediscover finds a host whose IP changed, but only if exactly one host on the local subnets presents the pinned key.
- Terminal: libvterm through JNI (vendored ConnectBot termlib), with snippets and local port forwards.
- Files over SFTP: upload and save to phone, folder upload and save, and copy between hosts. Large transfers resume after a lost connection or a 60 s stall, and a stopped transfer keeps its partial file for Resume.
- Scheduled jobs (health-check commands), and a Tasker/MacroDroid plugin.

**MCP server**
- Hand-rolled JSON-RPC over HTTP POST at `/mcp`: `initialize`, `ping`, `tools/list`, `tools/call`. Protocol versions 2025-06-18, 2025-03-26 and 2024-11-05.
- Port 7823 for callers on the phone itself. Port 7824 is reached from the internet through Tailscale Funnel.
- Remote auth takes a named agent token, an OAuth token (authorization code + PKCE with a pairing code shown on the phone; Claude, Grok and Gemini redirect URIs only), or the static bearer. The app stores only hashes.
- While the server is stopped and Funnel is up, agents get **503** and the phone shows a "tap to start" notice. The server never starts by itself on a request.

### MCP tools

Each host is off by default. The owner turns on **exec** and/or **read** per host.

| Tool | Needs |
| --- | --- |
| `ssh.list_connections` | lists only hosts with exec or read on |
| `ssh.exec`, `ssh.run_snippet` | exec |
| `ssh.list_snippets` | names and variables only |
| `ssh.read_file`, `ssh.tail_log`, `ssh.list_processes`, `ssh.service_status` | read |
| `ssh.forward_port`, `ssh.close_forward` | read (bound to `127.0.0.1`, token-gated, at most 8 per host) |
| `ssh.download` | read (into `Download/SecureRemote/`) |

Every call is written to an audit log (Settings → Audit) with secrets redacted, and tool output is scrubbed of credentials.

### Connecting an AI client

1. Settings → start the MCP server and connect Tailscale.
2. Turn on Public (Funnel). The app asks you to confirm, because this makes port 7824 reachable from the internet.
3. In Claude, Grok or Gemini, add the connector URL `https://<tailnet-name>/mcp` as a custom connector.
4. Tap Pair AI client on the phone and enter the code shown.

Clients that cannot send an `Authorization` header need a local proxy that adds it (for example `mcp-remote`).

## Security defaults

- Hosts, keys, tokens, snippets and jobs are kept only in `EncryptedConfigStore`, which is backed by the Android Keystore.
- Screenshots are blocked (`FLAG_SECURE`) unless the owner allows them. Secrets are copied as sensitive clipboard items.
- MCP access is opt-in per host. Changed host keys need explicit trust. Revoking a token or client closes live MCP sessions.

## Stack

Kotlin (JVM 17), Jetpack Compose (Material 3), JSch (`com.github.mwiede:jsch`), Ktor CIO, AndroidX Security-Crypto. Tailscale (tsnet) and userspace WireGuard are embedded through a gomobile Go library. There is no ViewModel layer: state lives in the application object, the host sessions, the data stores and Compose state.

## Modules

| Module | Role |
| --- | --- |
| `app` | Compose UI and navigation, MCP foreground service, boot receiver, job worker, Tasker/MacroDroid plugin |
| `core:design` | Theme and shared components (package `com.secrm.design`) |
| `core:security` | `EncryptedConfigStore` |
| `core:ssh` | JSch client, SFTP with resume and stall handling, host-key scan, rediscover |
| `core:terminal` | Terminal bridge, vendored termlib and libvterm (JNI) |
| `core:domain` | `ToolSpec`, `CallDispatcher`, hashing helpers, secret scrubbing |
| `core:ssh-tools` | MCP tool handlers, saved connections, route order, MCP session pool |
| `core:server-mcp` | MCP JSON-RPC protocol |
| `core:server-http` | Ktor server, bearer auth, OAuth routes and rate limits |
| `core:mcp` | Audit log |
| `core:tunnel` | Tailscale (with Funnel) and WireGuard tunnels |
| `core:gonet` | gomobile Go library: tsnet node, Funnel reverse proxy, userspace WireGuard |

## Build

```sh
./gradlew testDebugUnitTest assembleDebug
```

You need JDK 17, the Android SDK and NDK, Go (version in `core/gonet/go/go.mod`), and `gomobile`/`gobind`. The Gradle wrapper is pinned to 9.7.1. CI (`.github/workflows/build.yml`) runs the Go tests, unit tests and emulator UI tests, then publishes the signed APK from `main`. Commits that change only docs are not built.

## License

Apache-2.0
