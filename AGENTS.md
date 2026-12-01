# AGENTS.md

Notes for people and coding agents in this tree. Update this file in the same change as any work you do here (see Conventions). Prefer the code and `git log` over the root README when they disagree: the README still calls `core:tunnel` a mock, lists an MCP Kotlin SDK this repo does not depend on, and omits `terminal`, `gonet`, and `mcp`.

## What this is

Secure Remote Manager (MCP Server Edition) is an Android app (`applicationId` `com.secrm`). It is a lightweight SSH client and an MCP server that exposes the owner's saved SSH connections to AI agents (Claude, Grok, and any client that can send a bearer token). License Apache-2.0. Default branch `main`. Gradle root name `SecureRemoteManager`.

Stack that is actually in the build files: Kotlin (JVM 17), Jetpack Compose (Material 3), JSch (`com.github.mwiede:jsch`), Ktor CIO 3.0.3, AndroidX Security-Crypto. MCP is hand-rolled in `core/server-mcp` against protocol `2024-11-05` (`initialize`, `notifications/initialized`, `ping`, `tools/list`, `tools/call`). There is no ViewModel layer; the README's "MVVM" line does not match the tree. State lives on `SecureRemoteApp`, `HostSessions`, the `app/.../data` stores, and Compose state.

App SDK: `minSdk` 30 (auth-bound Keystore), `targetSdk` 34, `compileSdk` 37, NDK `arm64-v8a` only. `versionCode` is `GITHUB_RUN_NUMBER` in CI, else 1. `versionName` is `1.0.0`.

## Layout

| Path | Role |
| --- | --- |
| `app/` | Compose UI, nav, foreground MCP service, host sessions, data stores, Tasker/MacroDroid plugin. Package `com.secrm`. |
| `app/.../ui/` | Screens: `dashboard` (hosts), `terminal`, `sftp`, `keys`, `server` (settings), `audit`, `jobs`. `Nav.kt` is the tab graph. |
| `app/.../data/` | `ConnectionRepository`, `KeyRepository`, `AgentTokens`, `JobStore`, `SnippetStore`, `McpPrefs`, `UiPrefs`, `TunnelProxy`. |
| `app/.../service/McpServerService.kt` | Foreground service. Starts the Ktor host, idle stop, screen-off stop, sticky restart. |
| `app/.../HostSessions.kt` | One SSH session, shell, and SFTP browser per connected host. |
| `app/.../plugin/` | Tasker / MacroDroid action plugin (`PluginProtocol`). Hosts are pinned by signing-cert SHA-256. |
| `core/design` | Aurora / Material 3 theme. Package is `com.secrm.design` (not `core.design`). |
| `core/security` | `EncryptedConfigStore` (EncryptedSharedPreferences). Instrumented test in `androidTest`. |
| `core/ssh` | JSch client, SFTP, host-key scan, local forwards, `rediscover` (DHCP address change). |
| `core/domain` | `ToolSpec`, `CallDispatcher`, `ActionSignature` (HMAC-SHA256 over length-prefixed fields). |
| `core/ssh-tools` | MCP SSH tool specs and handlers, `SavedConnection`, route memory, `Redact`. |
| `core/server-mcp` | `ToolSpec` → MCP JSON (`McpProtocol`). |
| `core/server-http` | Ktor host, `McpAuth`, `McpOAuth`, OAuth routes. Loopback bind; Tailscale Funnel is the public path. |
| `core/mcp` | `McpAuditLog` (`filesDir/mcp_audit.jsonl`, 1 MB rotate). |
| `core/tunnel` | Tailscale and WireGuard. `dial()` goes through the Go library. Not a mock. |
| `core/gonet` | Userspace Tailscale (`tsnet`) and WireGuard, bound with gomobile (`go/`, module `secrm/srnet`). One Go runtime per process. |
| `core/terminal` | Vendored ConnectBot termlib (`org.connectbot.terminal`, libvterm JNI) plus `com.secrm.core.terminal.TerminalBridge`. |
| `.github/workflows/build.yml` | Unit tests, signed release APK on `main`, publish to the `latest` release, instrumented emulator job. |

There is no Gradle wrapper in the repo. CI uses Gradle 9.7.1 and JDK 17 (Temurin). A full app build also needs Go (version in `core/gonet/go/go.mod`), `gomobile`/`gobind`, and the Android NDK, because `core:tunnel` depends on `core:gonet`.

## MCP surface

Tools registered in `SshTools.register` (`core/ssh-tools/.../SshTools.kt`):

- `ssh.list_connections` — only hosts with `allowMcpExec` or `allowMcpRead`.
- `ssh.exec`, `ssh.run_snippet` — need exec. Exec uses a PTY; the result includes `[exit N]`.
- `ssh.list_snippets` — names and variable names only, not the command text.
- `ssh.read_file`, `ssh.tail_log`, `ssh.list_processes`, `ssh.service_status` — need read.
- `ssh.forward_port` / `ssh.close_forward` — need read. Local bind is `127.0.0.1`. Each forward returns a token the client must send first. Cap is 8 forwards per connection.
- `ssh.download` — SFTP copy of a file or folder into `Download/SecureRemote/<folder>`. Needs read. Same-size files already there are kept (resume). Symlinks inside a folder are skipped.

Both flags default off. The owner turns them on per host in the host edit sheet. `allowMcpRediscover` ("Find host if its IP changed") is a separate opt-in and only applies to MCP connects; the owner's own app and the plugin rediscover by default.

`CallDispatcher` audits every call, including unknown tool names. Audit redacts `command`, `password`, `secret`, `token`, `passphrase`, and snippet `variables` before write. `Redact` also scrubs PEM blocks, `password=`/`token=` assignments, and bearer values from tool output.

## How agents authenticate

`McpHttpServer` binds both connectors to `127.0.0.1`:

- **7823** `/mcp` — on-phone callers. Host must be `127.0.0.1`, `localhost`, or empty. Bearer must match `mcp.local` (`EncryptedConfigStore.mcpLocalToken`).
- **7824** `/mcp` — the port Tailscale Funnel forwards. Host must be this node's public Tailscale name. Bearer must be one of: a named agent token, a live OAuth access token, or the static remote bearer (`mcp.tok`).

Missing or wrong bearer is **401**, with `WWW-Authenticate` pointing at `/.well-known/oauth-protected-resource` (RFC 9728). Wrong host or origin is **403**. `GET /mcp` is 405. Body cap is 1 MB. The scheme match is case-insensitive (`Bearer` / `bearer`).

OAuth (`McpOAuth`, routes in `OAuthRoutes.kt`) exists because claude.ai and Grok cannot send a static bearer. It is authorization-code + PKCE S256, dynamic registration, rotating refresh tokens. Approval is an 8-character pairing code the phone shows (10 minutes, single use). Only these redirect URIs are accepted:

- `https://claude.ai/api/mcp/auth_callback` and `https://claude.com/api/mcp/auth_callback` → client name **Claude**
- `https://grok.com/connectors-oauth-exchange-code` and the same path with a trailing slash → client name **Grok**

Look-alike hosts are rejected. Each token stores that client name. Lines saved before the client field are treated as Claude. Replaying a rotated refresh token revokes its family (30 s grace for a lost response). Access tokens last 1 hour; refresh tokens 30 days. Hashes only are persisted under `mcp.oauth`.

**Client label** on a request (`McpServerService` `identify`, then `McpAuth.clientLabel`, stored on `Session.clientLabel` and `AuditEntry.client`):

1. `AgentTokens.match` — the agent's label (owner-chosen, max 40 chars).
2. Else `McpOAuth.clientOf` — `"Claude"` or `"Grok"`.
3. Else the static remote bearer — `"mcp"`.
4. Local port does not go through `clientOf`; the HTTP layer falls back to `"mcp"`.

`AgentTokens` (`app/.../data/AgentTokens.kt`) stores only SHA-256 of each token in the encrypted store (`mcp.agent_tokens`). The plaintext is returned once from `create`. `revoke` keeps the row. `McpPrefs` is ordinary SharedPreferences (`mcp`): idle minutes (default 30, 0 = never) and stop-on-screen-off. It does not hold tokens.

Settings copy for humans: start the server, connect Tailscale, turn on Public (Funnel), add the connector URL `https://<tailnet-name>/mcp` in Claude or Grok, then Pair AI client and enter the code.

**Integration note, not an app bug.** Anything that cannot set `Authorization` gets 401. Connectors in that shape need a local proxy that injects the header (common pattern: `mcp-remote` plus a header file). Do not weaken `McpAuth` to make that work.

## Security — do not bypass

- Credentials, connections, keys, snippets, jobs, agent-token hashes, OAuth token hashes, and both MCP tokens go through `EncryptedConfigStore` (`secrm_secure_prefs`). If `keystoreLost` is set, reads are empty and writes are dropped until the owner resets storage. Do not fall back to plain SharedPreferences.
- `UiPrefs.allowScreenshots` defaults off. `applyScreenshotPolicy` sets `FLAG_SECURE` on `MainActivity` and `LiveTerminalActivity`. Do not clear that flag except through the setting.
- Clipboard of bearer tokens, terminal text, and Tailscale logs uses `sensitiveClip` (`IS_SENSITIVE`). Keep using it for secrets.
- `Redact` and the audit redaction in `SecureRemoteApp.redacted` must stay on the path that agents and the log see. Do not log raw `command` args or PEM.
- MCP exposure is opt-in per host (`allowMcpExec`, `allowMcpRead`, `allowMcpRediscover`). Do not default any of them on.
- Host keys are pinned. A changed key raises a dialog (`HostSessions.keyChange`); trusting it is an explicit owner action.
- `rediscover` returns a new address only when exactly one host on the swept /24s presents the pinned key (`singleOrNull`, fail closed).
- Plugin results go only to Tasker or MacroDroid builds whose signing cert is in `PluginProtocol.HOST_SIGNERS`.
- `ActionSignature` is for values that leave the app and come back. Do not compare signatures with `==`.
- Funnel makes 7824 reachable on the internet. The confirmation dialog in `ServerControlScreen` is intentional.

## CI

`.github/workflows/build.yml` on push, pull_request, and workflow_dispatch:

- **build** — `go vet` / `go test` in `core/gonet/go`, then `gradle testDebugUnitTest`. Push to `main` with `SIGNING_KEYSTORE` and `SIGNING_PASSWORD` produces a signed release APK (`keyAlias` `secrm`) and uploads artifact `app-release`. Every other event builds a debug APK and does not see the signing secrets.
- **publish** (main only, `contents: write`) — downloads that artifact and `gh release upload latest SecureRemote.apk --clobber`. Public URL: `https://github.com/ehoeve786/SecureRemote/releases/download/latest/SecureRemote.apk`. The release is created as a prerelease if missing.
- **instrumented** — `EncryptedConfigStoreTest` and `TerminalThroughputTest` on an API 34 x86_64 emulator (`reactivecircus/android-emulator-runner@v2`).

**Standing CI gotcha (PR #89, `5b7ec5e`).** The emulator's default userdata image is about 7.4 GB. A stock `ubuntu-24.04` runner has been seen with about 6.8 GB free, so the AVD exits with `Not enough space to create userdata partition` and the job then sits until the boot timeout (~600 s). The job must keep both of these:

1. **Free disk space** — delete `/usr/share/dotnet`, the NDK under `/usr/local/lib/android/sdk/ndk`, `/opt/ghc`, and `/opt/hostedtoolcache/CodeQL`. Do **not** purge "large packages"; that can remove `libX11`, which the emulator needs.
2. `disk-size: 4G` on the emulator runner.

Removing either step will fail the instrumented job again on stock runners. The app and `core:terminal` ship `arm64-v8a` only; this job tests the library modules, not an install of the app APK.

`actions/upload-artifact` on a private repo can fail when the account's Actions storage quota is full. This repository is public, so that quota is no longer the usual failure mode. The publish job still depends on the artifact: if upload fails, nothing reaches the `latest` release.

## Recent history (main)

Squash-merge subjects, newest first. Do not treat this as a changelog.

- **#88** `8b9a216` — Grok may connect (redirect URI + trailing slash). Connected clients are named Claude or Grok from the redirect URI, including across refresh. Older stored tokens stay Claude.
- **#89** `5b7ec5e` — emulator disk-space fix above.
- **#87** `bccc909` — `McpServerService` restarts the Ktor server when Android recreates the service with a null action after a kill (`START_STICKY`). Without that, Tailscale's proxy answers agents with 502.
- **#86** `9d82f04` — owner can allow MCP to rediscover a host whose IP changed, pinned to the saved host key.
- **#85** `e3e5806` — `ssh.download`.
- **#83** — Files tab opens the host that was tapped, not the last tab.
- **#82 / #79d2e12** — review fixes across SSH, SFTP, MCP, and the plugin (forwards, refresh retry, snippets).
- **#81** — terminal resize off the main thread. **#80** — client keepalive every 5 s. **#79** — zero pixel size on resize. **#78** — keep reading SSH while the terminal is busy. **#77** — host-key scan also uses the fallback route. **#76** — window-change only for real grid changes.
- **#75** `0b4155e` — Allow screenshots setting (`FLAG_SECURE` stays the default).

## Conventions

- Update `AGENTS.md` in the same change set as every subsequent change, before committing. Keep it current with the latest work, key files, features, issues, and conventions. A change that leaves this file stale is incomplete.
- Commits and PR titles are short, plain, and accurate, like the squash subjects above. No conventional-commit prefix.
- Kotlin official style (`gradle.properties`). New UI goes under `app/src/main/java/com/secrm/ui/<area>/`.
- New MCP tools: add a `ToolSpec` + handler in `SshTools.register`, route through `onConnection` so the exec/read flag and redaction apply, and cover them in `core/ssh-tools/src/test`.
- Unit tests: `core/*/src/test`. JVM tests cover OAuth, auth, the HTTP server, protocol mapping, SSH/SFTP against Apache SSHD, routes, and redact. `gradle testDebugUnitTest`.
- Instrumented tests: `core/security/src/androidTest` (`EncryptedConfigStore`, needs Android Keystore) and `core/terminal/src/androidTest` (`TerminalThroughput`). They are not part of the unit-test step.
- `core:gonet` changes need `go test` in `core/gonet/go`. Do not add a second Go runtime.
- `.cxx/` is gitignored native build output. So are `*.keystore`, `*.jks`, and `signing.jks`.

## Known issues

No open GitHub issues at the time this file was written.

TODOs in the tree (both in the vendored terminal):

- `core/terminal/.../AccessibilityOverlay.kt` — Review Mode accessibility action is commented out: "Figure out how to make Review Mode work better".
- `core/terminal/.../ImeInputView.kt` — forward delete (`deleteSurroundingText` `rightLength > 0`) is not implemented. Backspace is capped so a hostile IME cannot freeze the UI thread.

`McpProtocol`'s header comment still says the audit path is shared with an in-app agent "once that exists". There is no in-app MCP client in the tree; agents talk to the HTTP server.

The instrumented job stays fragile on runner disk. Keep the free-space step and `disk-size: 4G`.
