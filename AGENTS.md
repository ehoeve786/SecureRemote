# AGENTS.md

Notes for people and coding agents in this tree. Update this file in the same change as any work you do here (see Conventions). The root README is the short overview (install, features, MCP tools, modules, build) and points here; keep it in step when a module, tool or default changes. Prefer the code and `git log` over either file when they disagree.

## What this is

Secure Remote Manager (MCP Server Edition) is an Android app (`applicationId` `com.secrm`). It is a lightweight SSH client and an MCP server that exposes the owner's saved SSH connections to AI agents (Claude, Grok, Gemini, and any client that can send a bearer token). License Apache-2.0. Default branch `main`. Gradle root name `SecureRemoteManager`.

Stack that is actually in the build files: Kotlin (JVM 17), Jetpack Compose (Material 3), JSch (`com.github.mwiede:jsch`), Ktor CIO 3.0.3, AndroidX Security-Crypto. MCP is hand-rolled in `core/server-mcp` (protocol 2025-06-18, 2025-03-26 and 2024-11-05; `initialize`, `notifications/initialized`, `ping`, `tools/list`, `tools/call`). There is no ViewModel layer. State lives on `SecureRemoteApp`, `HostSessions`, the `app/.../data` stores, and Compose state.

App SDK: `minSdk` 30 (auth-bound Keystore), `targetSdk` 34, `compileSdk` 37, NDK `arm64-v8a` only. `versionCode` is `GITHUB_RUN_NUMBER` in CI, else 1. `versionName` is `1.0.<run>-<short sha>` in CI (`GITHUB_RUN_NUMBER`, first 7 of `GITHUB_SHA`), else `1.0.0-dev`. Settings → About shows the installed `versionName` from the package manager, so the commit can be read off the phone.

## Repository structure

Update this section when a path is added, moved, or removed. App unit tests live in `app/src/test` (prefs, boot start, idle watch, progress gate, `StoredList`, connect failure text, partial prune, workflow triggers); the app's emulator UI and flow tests live in `app/src/androidTest`. Build with `./gradlew` (wrapper pinned to Gradle 9.7.1 with `distributionSha256Sum`); CI uses the wrapper and JDK 17 (Temurin). A full app build also needs Go (version in `core/gonet/go/go.mod`), `gomobile`/`gobind`, and the Android NDK, because `:core:tunnel` depends on `:core:gonet`.

### Root

| Path | What it is |
| --- | --- |
| `settings.gradle.kts` | Root name `SecureRemoteManager`. Includes `:app` and every `:core:*` module. Repos: Google, Google's Maven Central mirror (`maven-central.storage-download.googleapis.com`, first because Maven Central rate-limits CI with HTTP 429), Maven Central as fallback, jitpack (JSch). |
| `build.gradle.kts` | Plugin versions only, `apply false`: Android Gradle Plugin 9.3.2, Compose and serialization 2.3.21. |
| `gradlew`, `gradlew.bat`, `gradle/wrapper/` | Gradle wrapper, Gradle 9.7.1 `-bin`, checksum-pinned. Change the version with `./gradlew wrapper --gradle-version <v> --gradle-distribution-sha256-sum <sum>`. |
| `gradle.properties` | JVM args, AndroidX, official Kotlin style, `compileSdk` 37 suppression. |
| `.gitignore` | Ignores `.gradle/`, `build/`, `.cxx/`, `local.properties`, IDE files, `*.keystore` / `*.jks` / `signing.jks`, and `libs/*.aar` (keeps `libs/.gitkeep`). |
| `LICENSE` | One-line Apache-2.0 pointer, not the full license text. |
| `README.md` | Overview for people: install link, features, MCP tools, connecting an AI client, security defaults, modules, build. Points to `AGENTS.md` and `HANDOFF.md`. |
| `AGENTS.md` | This file. |
| `HANDOFF.md` | Handoff for any agent (Claude, Grok, Codex): what was done (with PR refs), current state and how to read the installed version, ordered TODO with acceptance criteria, open decisions for the owner, build/CI/release steps, and approval rules. SecureRemote only. |
| `libs/.gitkeep` | Placeholder. Local AARs dropped in `libs/` are not committed. |
| `.claude/agents/` | Project subagents for Claude Code: `explorer` (Haiku; Read/Grep/Glob; read-only search, reply under 200 words with `path:line`), `fixer` (Sonnet; Read/Edit/Bash; smallest patch, never commits, pushes or touches secrets; under 150 words), `checker` (Sonnet; Read/Grep/Glob/Bash; checks a patch against its callers and runs the fast tests, never edits; under 200 words). |
| `.claude/settings.json`, `.claude/hooks/test-after-edit.sh` | PostToolUse hook on Edit/Write (timeout 300 s). Reads `tool_input.file_path` from stdin: a Go file under `core/gonet/go` runs `go test` on its package; a Kotlin/Java source or unit test under `app/` or `core/<m>/` runs that module's `testDebugUnitTest` (skipped when the module has no `src/test` or no Android SDK is set up); docs, build files, emulator tests and native code are skipped. A failure prints the last 40 lines to stderr and exits 2. |
| `.github/workflows/build.yml` | The only workflow. Jobs: `build` (Go tests, unit tests, signed release APK on `main`, plus debug and test APKs with x86_64 on every run), `publish` (upload `SecureRemote.apk` to the `latest` release), `instrumented` (emulator; `needs: build`). |
| `.github/scripts/test-hosts.sh` | Starts the CI test SSH hosts: two `linuxserver/openssh-server` containers (ssh-tunnel mod, user `tester`), host A on :2222 and host B behind toxiproxy on :22230 (toxiproxy API :8474). Images are pulled with up to 5 tries (registries rate-limit runners with `toomanyrequests`). |
| `.github/scripts/emulator-tests.sh` | Runs inside the emulator step: library instrumented tests, then installs the app and test APKs and runs `am instrument` with the host arguments. It uninstalls `com.secrm` and `com.secrm.test` first (the cached AVD can hold a copy signed with another runner's debug key, which made the install fail and the suite run stale APKs) and stops if either install fails. The app suite is retried once as a whole. Each test has a 5 min timeout (`TEST_TIMEOUT_MS`); the step has `timeout-minutes: 30`, and logs are uploaded on failure or cancel. |

### `app/`

Android application, namespace and `applicationId` `com.secrm`. Sources under `app/src/main/`. Unit tests under `app/src/test`. Emulator UI and flow tests under `app/src/androidTest/kotlin/com/secrm/`: `TestEnv` (test hosts from instrumentation args, toxiproxy cut/heal, store reset), `HostFlowTest` (add host, host-key prompt, trust, rename follows jobs; Save with a missing credential shows what is missing; a wrong password shows "Authentication failed"), `PersistenceTest` (jobs and snippets survive recreate), `TransferFlowTest` (upload/download byte-exact via MediaStore URIs; cross-host paste cut by toxiproxy resumes exactly), `FilesUiTest` ("Save to phone" label), `KeyFlowTest` (keys generated on the Keys tab sign in to host A), `LiveTerminalTest` (the plugin terminal's size, reopening and own task), `McpFlowTest` (local MCP port, `ssh.forward_port`, Rotate token and agent Revoke close it, audit redacts).

| Path | What it is |
| --- | --- |
| `app/build.gradle.kts` | SDK levels, `arm64-v8a` only, CI signing (`signing.jks`, alias `secrm`), Compose, and module dependencies. |
| `app/proguard-rules.pro` | Keeps JSch and Bouncy Castle. |
| `app/src/main/AndroidManifest.xml` | `SecureRemoteApp`, launcher `MainActivity`, MCP foreground service, boot receiver (disabled until start-on-boot is on), Tasker/MacroDroid plugin activity, receiver, and command service. `RECEIVE_BOOT_COMPLETED` and `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`. `allowBackup` false. Cleartext traffic false. |
| `app/src/main/res/values/strings.xml` | App name "Secure Remote Manager". |
| `app/src/main/res/values/live_overlay.xml` | Floating theme for the plugin live terminal. |
| `app/src/main/res/drawable/` | Launcher foreground/background/monochrome and `ic_stat_secrm` (notification icon). |
| `app/src/main/res/mipmap-anydpi/` | Adaptive launcher icons. |

`app/src/main/java/com/secrm/`:

| Path | What it is |
| --- | --- |
| `SecureRemoteApp.kt` | `Application`. Builds the encrypted store, tunnels, OAuth, repositories, `CallDispatcher`, audit sink, and `SshTools.register`. |
| `MainActivity.kt` | Launcher. Compose content, screenshot policy, starts MCP when Tailscale is enabled. `FragmentActivity` so biometric prompt can run. |
| `HostSessions.kt` | `HostSession` / `HostSessions`: one SSH client, terminal bridge, and SFTP controller per connected host. Background idle close (see Battery and memory). `connectFailure` words a failed connect for the Hosts screen ("Authentication failed for user@host…" for JSch's "Auth fail"); the screen scrolls to its error banner. Test: `app/src/test/.../ConnectFailureTest`. |
| `data/ConnectionRepository.kt` | Saved hosts in the encrypted store. Implements `SavedConnections`. |
| `data/KeyRepository.kt` | Saved private keys (PEM stored separately from the key list). |
| `data/AgentTokens.kt` | Named MCP bearer tokens; only SHA-256 is stored. |
| `data/SnippetStore.kt` | Reusable commands. Terminal inserts them; MCP can run them by name. |
| `data/JobStore.kt` | Scheduled commands (health checks). |
| `data/StoredList.kt` | JSON list under one store key, used by jobs and snippets. Lenient `list()` for display; `update` reads strictly and returns false (writes nothing) when the stored value is unreadable or the store refused the write. Test: `StoredListTest`. |
| `data/McpPrefs.kt` | Idle timeout, stop-on-screen-off, app-open resume (`autoStart`), and start-on-boot. Plain SharedPreferences (`mcp`), not secrets. |
| `data/UiPrefs.kt` | Theme, dynamic color, allow-screenshots. Plain SharedPreferences. |
| `data/TunnelProxy.kt` | JSch `Proxy` over a Go tunnel `Conn`. Its dial is `Tunnel.open` (holds the tunnel); `close` releases it once. |
| `service/McpServerService.kt` | Foreground MCP service: Ktor start/stop, idle watch (`IdleWatch`), screen-off stop, sticky restart. `startFromBoot` is the boot path. |
| `service/BootReceiver.kt` | `BOOT_COMPLETED`, Samsung/HTC `QUICKBOOT_POWERON`, and `MY_PACKAGE_REPLACED`. Not direct-boot aware. `BootStart` is the action filter and the launch check. |
| `service/JobWorker.kt` | WorkManager worker plus `JobScheduling`. Runs due jobs and notifies. |
| `service/PairingNotice.kt` | Heads-up notice when someone opens the OAuth pairing page (`McpOAuth.onPairingRequested`, called from `GET /authorize` at most once per callback a minute and 4 a minute in all, by a route `ClientRateLimits`). One notice per callback (tagged by it), alert once, private on the lock screen, gone after 10 min. It names the app and shows the callback. **Copy code** (`CopyCodeReceiver`, not exported) copies the live pairing code, or a new one (`McpOAuth.currentOrNewPairingCode`), as a sensitive clip. The code itself is never shown on the notice, because apps with notification access could read it there. |
| `service/Notifications.kt` | `Context.ensureChannel`, used by the MCP, plugin and job notifications, and `NotificationIds`: every fixed notification id, so no two share a number. |
| `plugin/PluginProtocol.kt` | Tasker/MacroDroid intent contract. Host packages pinned by signing-cert SHA-256. |
| `plugin/EditSettingActivity.kt` | Plugin editor (exported `EDIT_SETTING`). |
| `plugin/FireSettingReceiver.kt` | Exported `FIRE_SETTING` receiver. Runs only settings this app signed. |
| `plugin/RunCommandService.kt` | Foreground service that runs a plugin command and returns output variables. |
| `plugin/RunSetting.kt` | Plugin bundle fields and the HMAC that signs them (`ActionSignature`). |
| `plugin/LiveOutput.kt` | Output of a running plugin command (`LiveCommands` finds it by id). Keeps the latest 1 MB; each `reader()` replays it, so a closed terminal can be opened again. Test: `LiveOutputTest`. |
| `plugin/LiveTerminalActivity.kt` | Read-only floating terminal for that output: the top half over the macro app, in its own task (`taskAffinity=""`). Its window size is set after `setContent`, which resets a floating window's size. Applies the screenshot policy. |
| `ui/Nav.kt` | Tab graph: Hosts, Terminal, Files, Keys, Settings, plus Audit and Jobs. Navigation asked for by a screen callback (`go`) waits for the lifecycle to be STARTED (`withStarted`): navigating while the activity is stopped left an INITIALIZED entry that crashed Navigation when the activity was destroyed. |
| `ui/HostPager.kt` | Switches the terminal and files tabs across connected hosts. |
| `ui/ScreenshotPolicy.kt` | `FLAG_SECURE` unless the owner allowed screenshots. |
| `ui/SensitiveClip.kt` | `sensitiveClip` (sets `IS_SENSITIVE`) and `Context.copyToClipboard`, which every copy button uses (`sensitive = false` only for public values: URLs, public keys, paths). |
| `ui/KeystoreRecoveryPrompt.kt` | Shown when the encrypted store cannot be opened. |
| `ui/common/States.kt` | Empty / error / not-connected `StateMessage`. |
| `ui/dashboard/DashboardScreen.kt` | Host list and edit sheet (route, MCP exec/read, IP rediscover). A connect stays on Hosts (owner's choice): the connected card offers Terminal and Files; nothing navigates by itself. The sheet validates on Save (`FormField`): each problem is shown on its field and the sheet scrolls to the first; Save never fails silently. |
| `ui/terminal/TerminalScreen.kt` | Shell tab. |
| `ui/terminal/SnippetSheet.kt` | Pick or edit a snippet to insert. |
| `ui/terminal/PortForwardSheet.kt` | Local forwards on the live SSH session. |
| `ui/sftp/SftpScreen.kt` | File browser. The save action reads "Save to phone" (`SAVE_TO_PHONE`); an empty folder-picker result shows `FOLDER_PICK_HINT` (Android refuses the Download folder itself). |
| `ui/sftp/SftpController.kt` | SFTP listing, transfer, and local copies. `ProgressGate` limits progress updates. A stopped transfer keeps its partial and offers Resume (`resumeAction`, `dropPartial`). |
| `ui/keys/KeyManagementScreen.kt` | Generate (Ed25519 or RSA 4096, `KeyGen`), import, rename and delete keys. A new key, or "Public key" in a key's menu, opens a dialog with the `authorized_keys` line, its fingerprint, Copy and Share. The private key is never shown or exported. |
| `ui/server/ServerControlScreen.kt` | Settings: appearance, Tailscale, WireGuard, MCP server, tokens, pairing. |
| `ui/audit/AuditScreen.kt` | Tail of `mcp_audit.jsonl`. |
| `ui/jobs/JobsScreen.kt` | Edit scheduled jobs. |

### `core/`

Each module has its own `build.gradle.kts`. Kotlin sources use the path `src/main/kotlin/com/secrm/core/...` unless noted.

| Module | Key files |
| --- | --- |
| `core/design` | `Theme.kt` (`SecrmTheme`, `Palette`, `GlassCard`, `PillButton`), `Components.kt` (`StatusPill`, `SectionHeader`, `Tag`), `Icons.kt` (`SecrmIcons`). On-disk path is `src/main/kotlin/com/secrm/core/design/`, but the package and namespace are `com.secrm.design`. No tests. |
| `core/security` | `EncryptedConfigStore.kt` only. Instrumented test: `src/androidTest/.../EncryptedConfigStoreTest.kt` (needs Android Keystore; writes use `apply()`, so a test that reads the prefs file must wait for it). No JVM unit test. |
| `core/ssh` | `SshClientManager.kt` (connect, exec, PTY, forwards, host-key scan, `rediscover`; `execResult` waits for the channel to close before reading the exit status, and `ExecResult.exitKnown` is false when the server sent none), `SshAuth.kt` (password or PEM), `SftpClient.kt` (also `stream`/`streamResuming`/`pipe` for cross-host copies, `retrying`/`retryable`/`backoffMs` for progress-based resume after a lost connection, `SftpStreamException`, `TransferIncomplete`, `sizeText`), `KeyGen.kt` (`KeyKind`, `generate` in OpenSSH format, `fingerprint`), `Shell.kt` (`shellQuote`, the one POSIX quoting rule; SFTP copy, MCP tools, snippets and the Files → Terminal `cd` use it), `LocalNetwork.kt` (`isPrivateIpv4`, `localIpv4Addresses`). Unit tests: `src/test/.../SshIntegrationTest.kt` (in-process Apache SSHD), `SftpPipeTest.kt`, `SftpRetryTest.kt` and `KeyGenTest.kt` (generated keys sign in to SSHD; needs the test-only `eddsa` library). |
| `core/domain` | `Tool.kt` (`ToolSpec`, `ToolResult`, `CallDispatcher`, `Session`), `ActionSignature.kt`, `Bytes.kt` (`toHex`, `hexToBytes`, `sha256`, `sha256Hex`, `randomHex`, `constantTimeEquals`; use these for tokens, ids and hashes rather than inline `%02x` / `MessageDigest`), `SecretText.kt` (the one list of credential patterns: `scrub` for tool output, `scrubForAudit` adds 40+ char base64/hex runs). Tests: `CallDispatcherTest.kt`, `ActionSignatureTest.kt`, `BytesTest.kt`, `SecretTextTest.kt`. |
| `core/ssh-tools` | `SshTools.kt` (MCP tool handlers), `SavedConnections.kt` (`SavedConnection`, `authFor` — the one place a saved connection becomes `SshAuth` — `routes()`, the route order shared by `connectSaved` and `HostSessions.scanKey`, and `connectSaved`), `SavedKey.kt`, `Snippets.kt` (placeholders), `McpSessionPool.kt`, `NetworkRoutes.kt`, `Redact.kt`. Tests: `SshToolsTest`, `McpToolsTest`, `SnippetsTest`, `NetworkRoutesTest`, `RouteMemoryTest`, `RedactTest`. |
| `core/server-mcp` | `McpProtocol.kt` only. Test: `McpProtocolTest.kt`. |
| `core/server-http` | `McpHttpServer.kt`, `McpAuth.kt`, `McpOAuth.kt`, `OAuthRoutes.kt` (discovery, register, authorize, token, rate limits). Tests: `McpServerIntegrationTest`, `McpAuthTest`, `McpOAuthTest`, `RateLimitTest`, `ClientRateLimitsTest`. |
| `core/mcp` | `Audit.kt` (`AuditEntry`, `McpAuditLog`; scrubs with `SecretText.scrubForAudit`). Depends on `:core:domain`. No tests. |
| `core/tunnel` | `Tunnel.kt` (shared start/stop/status; `acquire`/`release`/`open` for connections), `TunnelUsers.kt` (connection count, stop after a grace), `TailscaleTunnel.kt` (embedded tsnet, Funnel to port 7824), `WireGuardTunnel.kt` (userspace, no `VpnService`). Depends on `:core:gonet`. Test: `TunnelUsersTest` (virtual time). |
| `core/gonet` | gomobile Android library. `go/` is module `secrm/srnet`: `node.go` (tsnet node and Funnel), `wg.go` / `wgconfig.go` (userspace WireGuard), `proxy.go` (reverse proxy onto the MCP remote port; 503 + `McpDownListener` while the server is stopped), `conn.go` (TCP `Conn` for Kotlin), `interfaces.go` (Android netlink workaround), `cert_android.go` (Tailscale LocalAPI certs on Android), `ring.go` (in-memory log buffer), `tools.go` (tools-build import of `gomobile` bind), `internal/wgnetstack/tun.go`. Go tests: `proxy_test.go`, `ring_test.go`, `wgconfig_test.go`, `tun_test.go`. Generated bindings land in the build dir as `com.secrm.gonet.gen`, not in git. |
| `core/terminal` | Two trees. `src/main/kotlin/com/secrm/core/terminal/TerminalBridge.kt` ties an `SshClientManager` to the emulator. `src/main/java/org/connectbot/terminal/` is vendored ConnectBot termlib (Compose `Terminal`, `TerminalEmulator`, `TerminalNative`, IME, selection, inline images, accessibility). Its `SensitiveClip.kt` is `copySensitive`, separate from `app/.../ui/SensitiveClip.kt`. `src/main/cpp/` is JNI (`Terminal.cpp`, `Terminal.h`, `CMakeLists.txt` project `cb_term`) plus vendored libvterm under `libvterm/` (MIT, see `libvterm/LICENSE`; its `t/` harness is not a Gradle test). `consumer-rules.pro` keeps the public terminal API and native methods. `src/main/res/values/strings.xml` is the library's strings. Unit test: `src/test/.../ImageDimensionsTest.kt`. Instrumented: `src/androidTest/.../TerminalThroughputTest.kt` and a small `AndroidManifest.xml`. NDK `arm64-v8a` only. |

`libvterm` also ships its own `LICENSE`, `CONTRIBUTING`, `Makefile`, and `bin/` utilities. Leave that tree intact; Gradle builds it through CMake, not those files.

## MCP surface

Tools registered in `SshTools.register` (`core/ssh-tools/.../SshTools.kt`):

- `ssh.list_connections` — only hosts with `allowMcpExec` or `allowMcpRead`.
- `ssh.exec`, `ssh.run_snippet` — need exec. Exec uses a PTY; the result includes `[exit N]` (`[exit unknown]` if the server sent no exit status).
- `ssh.list_snippets` — names and variable names only, not the command text.
- `ssh.read_file`, `ssh.tail_log`, `ssh.list_processes`, `ssh.service_status` — need read.
- `ssh.forward_port` / `ssh.close_forward` — need read. Local bind is `127.0.0.1`. Each forward returns a token the client must send first. Cap is 8 forwards per connection.
- `ssh.download` — SFTP copy of a file or folder into `Download/SecureRemote/<folder>`. Needs read. Same-size files already there are kept (resume). Symlinks inside a folder are skipped.

Both flags default off. The owner turns them on per host in the host edit sheet. `allowMcpRediscover` ("Find host if its IP changed") is a separate opt-in and only applies to MCP connects; the owner's own app and the plugin rediscover by default.

`CallDispatcher` audits every call, including unknown tool names. Audit redacts `command`, `password`, `secret`, `token`, `passphrase`, and snippet `variables` before write. `Redact` scrubs the connection's own secrets, then `SecretText.scrub` (PEM blocks, `password=`/`passphrase=`/`token=` assignments, bearer values), from tool output. The audit log uses the same list plus long base64/hex runs (`scrubForAudit`); tool output keeps those because agents need git SHAs and checksums.

## How agents authenticate

`McpHttpServer` binds both connectors to `127.0.0.1`:

- **7823** `/mcp` — on-phone callers. Host must be `127.0.0.1`, `localhost`, or empty. Bearer must match `mcp.local` (`EncryptedConfigStore.mcpLocalToken`).
- **7824** `/mcp` — the port Tailscale Funnel forwards. Host must be this node's public Tailscale name. Bearer must be one of: a named agent token, a live OAuth access token, or the static remote bearer (`mcp.tok`).

`initialize` echoes the client's `protocolVersion` when it is in `McpProtocol.SUPPORTED_VERSIONS` (2025-06-18, 2025-03-26, 2024-11-05), else answers 2024-11-05; the POST-only JSON transport is valid for all three. Missing or wrong bearer is **401**, with `WWW-Authenticate` pointing at `/.well-known/oauth-protected-resource` (RFC 9728). Wrong host or origin is **403**. `GET /mcp` and `DELETE /mcp` are 405. Body cap is 1 MB. The scheme match is case-insensitive (`Bearer` / `bearer`).

OAuth (`McpOAuth`, routes in `OAuthRoutes.kt`) exists because claude.ai, Grok and Gemini cannot send a static bearer. It is authorization-code + PKCE S256, dynamic registration, rotating refresh tokens. Approval is an 8-character pairing code (10 minutes, single use). Opening the pairing page posts a phone notice (`PairingNotice`) whose **Copy code** makes and copies the code; Settings → Pair AI client still works. Opening the page never makes a code, so a visitor cannot rotate the one the owner is typing. Only these redirect URIs are accepted (`McpOAuth.CALLBACKS`, host to app and whole-path regex):

- `https://claude.ai/api/mcp/auth_callback` and `https://claude.com/api/mcp/auth_callback` → client name **Claude**
- `https://grok.com/connectors-oauth-exchange-code` and the same path with a trailing slash → client name **Grok**
- `https://oauth-redirect{,-sandbox,-test}.googleusercontent.com/{r,a}/user_bound_custom-mcp-<id>` (`<id>` `[A-Za-z0-9_-]{1,128}`) → client name **Gemini** (#108). The Gemini app registers all six at once (rule from PocketPilot #287); `/register` accepts them (`McpOAuth.registrable`), but only the live `oauth-redirect` host can receive a code (`allowedRedirect`), and a registration needs at least one such callback. Gemini Enterprise's `vertexaisearch…` callback is rejected. `client_id` and any secret are ignored; the pairing code authorizes.

Look-alike hosts are rejected. Each token stores that client name. Lines saved before the client field are treated as Claude. Replaying a rotated refresh token revokes its family (30 s grace for a lost response). Access tokens last 1 hour; refresh tokens 30 days. Hashes only are persisted under `mcp.oauth`.

**Client label** on a request (`McpServerService` `identify`, called once per request by `McpAuth.check` and returned in `Decision.Allow.client`, stored on `Session.clientLabel` and `AuditEntry.client`). `identify` (`McpAuth`'s `clientOf`) is also the only remote bearer check: a bearer it names is accepted, one it does not is 401. `McpAuth` has no other remote acceptance path.

1. `AgentTokens.match` — the agent's label (owner-chosen, max 40 chars).
2. Else `McpOAuth.clientOf` — `"Claude"`, `"Grok"` or `"Gemini"`.
3. Else the static remote bearer — `"mcp"`.
4. Local port does not go through `clientOf`; the HTTP layer falls back to `"mcp"`.

`AgentTokens` (`app/.../data/AgentTokens.kt`) stores only SHA-256 of each token in the encrypted store (`mcp.agent_tokens`). The plaintext is returned once from `create`. `revoke` keeps the row. The parsed list is cached in memory and updated on each write; MCP auth hashes the presented bearer once (`matchHash`, `McpOAuth.clientOfHash`) and compares the static bearer against `SecureRemoteApp.mcpBearer` (decrypted once, cleared on rotate and reset). `McpPrefs` is ordinary SharedPreferences (`mcp`): idle minutes (default 30, 0 = never), stop-on-screen-off, `autoStart` (app-open resume, default on), and `startOnBoot` (default off). It does not hold tokens.

Settings copy for humans: start the server, connect Tailscale, turn on Public (Funnel), add the connector URL `https://<tailnet-name>/mcp` in Claude, Grok or Gemini, then Pair AI client and enter the code.

**Integration note, not an app bug.** Anything that cannot set `Authorization` gets 401. Connectors in that shape need a local proxy that injects the header (common pattern: `mcp-remote` plus a header file). Do not weaken `McpAuth` to make that work.

## Security — do not bypass

- Credentials, connections, keys, snippets, jobs, agent-token hashes, OAuth token hashes, and both MCP tokens go through `EncryptedConfigStore` (`secrm_secure_prefs`). If `keystoreLost` is set, reads are empty and writes are dropped until the owner resets storage; `put`/`remove` then return false and call `onWriteDropped`, which `SecureRemoteApp.droppedWrites` counts and `KeystoreRecoveryPrompt` turns into "Change not saved". Do not fall back to plain SharedPreferences.
- Credential revocation goes through `SecureRemoteApp` (`revokeAgent`, `disconnectAiClients`, `rotateMcpBearer`, `resetStorage`), which always ends with `mcpSessions.closeAll()`. Add any new revocation there, not in a screen.
- `UiPrefs.allowScreenshots` defaults off. `applyScreenshotPolicy` sets `FLAG_SECURE` on `MainActivity` and `LiveTerminalActivity`. Do not clear that flag except through the setting.
- Clipboard of bearer tokens, terminal text, and Tailscale logs uses `copyToClipboard` / `sensitiveClip` (`IS_SENSITIVE`). Keep it on for secrets.
- `Redact` and the audit redaction in `SecureRemoteApp.redacted` must stay on the path that agents and the log see. Do not log raw `command` args or PEM.
- MCP exposure is opt-in per host (`allowMcpExec`, `allowMcpRead`, `allowMcpRediscover`). Do not default any of them on.
- Host keys are pinned. A changed key raises a dialog (`HostSessions.keyChange`); trusting it is an explicit owner action.
- `rediscover` returns a new address only when exactly one host on the swept /24s presents the pinned key (`singleOrNull`, fail closed).
- Plugin results go only to Tasker or MacroDroid builds whose signing cert is in `PluginProtocol.HOST_SIGNERS`.
- `ActionSignature` is for values that leave the app and come back. Do not compare signatures with `==`.
- Funnel makes 7824 reachable on the internet. The confirmation dialog in `ServerControlScreen` is intentional.
- `McpPrefs.startOnBoot` defaults off. Do not start the MCP server from `BootReceiver` unless that flag is set, and do not clear it from the idle timeout, screen-off, or the owner's Stop.

## Battery and memory

Every SSH session costs radio wake-ups, so sessions are kept short-lived where nobody needs them:

- **Keepalive** is per host (`SavedConnection.keepaliveSeconds`, choices 5/15/30/60, default 15; `SshConfig.keepaliveMs`). About 45 s of missed probes end a session (`keepaliveCountMax`). Use 5 s only for servers that drop quiet clients fast (the C3X, `ClientAliveInterval 10`).
- **Background**: `MainActivity` `onStop` calls `HostSessions.onBackground()`. That stops each session's 5 s dead-link poll (`SshClientManager.setWatchdog`) and, after 10 min, closes hosts with no port forward and no file transfer, re-checking busy ones each minute. `onStart` cancels it.
- **Dead-link poll** is off by default on every `SshClientManager`. Only `HostSessions.connect` turns it on (`setWatchdog`), for the owner's on-screen hosts, and not while the app is in the background. MCP pool, job, plugin, and key-scan clients never poll. The pool checks `activeSession()` on each use and in its reaper, which also closes a dead session's forward listeners. `SshTools.register` takes a client factory (`SecureRemoteApp::newClient`) for the pool.
- **SFTP** opens its own SSH session (`openAuxSession`). `SftpClient` closes it after 60 s with no call and reopens on the next one. A listing resolves at most `SftpClient.MAX_LINK_STATS` (32) symlinks, one round trip each; an unresolved link is checked with `isDir` when opened (`SftpController.openLink`) or copied. Folder upload/download reads each picked folder in one provider query (`SftpController.childrenOf`), not one per file property. Cross-host paste streams through a 256 KB in-memory pipe (`SftpClient.stream` / `pipe` in `core:ssh`, called from `SftpController.streamCopy`); nothing is written to the phone's storage. A paste attempt with no bytes across the pipe for `SftpClient.STALLED_MS` (60 s) is broken off (`SftpClient.abort()` drops the channel and session without waiting for the request lock, which a stuck JSch call holds forever) and resumed like any other failure. Phone uploads and downloads have the same rule through `SftpClient.stallGuard` (`downloadFrom`/`uploadPart` with `stallMs = SftpClient.STALLED_MS`, set by `SftpController`): `abort()` breaks the stuck call and the failure ("no data moved for 60 s") is retried. A failure is an `SftpStreamException` naming the side that failed first and the bytes copied; never report the other side's "Pipe closed", which is only a consequence. Large transfers resume after a lost connection for as long as each attempt adds bytes at the destination (`SftpClient.retrying` with a `held` probe); after `SftpClient.STALL_LIMIT` (3) attempts in a row with no new bytes they stop with `TransferIncomplete` ("Stopped at X of Y after N tries: …"). Backoff (`SftpClient.backoffMs`) is 1 s after progress, then 2, 4 … s, capped at 30 s. A cross-host paste uses `SftpClient.streamResuming`: each retry checks how much the destination holds, downloads from that offset and appends, then checks the final size; `resume = true` also continues a partial left by an earlier run. A phone download resumes its cache partial, a phone upload or folder upload its `.secrm-*.part` (renamed when complete), and a folder save fetches each file into the cache partial and writes it to the picked folder only when complete. A cancel, a missing file or a denied permission is not retried (`SftpClient.retryable`). A stopped transfer never deletes its partial: `SftpController` shows the error with a **Resume** action (`resumeAction`, which restarts from the file that stopped and keeps files already complete), and Cancel asks first; only "Delete partial" removes it (`dropPartial`). The MCP `ssh.download` tool does not use these rules. After a local (non-server-status) failure, `SftpClient` drops the SFTP channel, because an aborted transfer leaves unread replies on it; the next call opens a fresh one. Tests: `SftpPipeTest` (including `aCopyThatStopsMovingIsBrokenOffInsteadOfHanging`), `SftpRetryTest` (including `aPhoneTransferThatStopsMovingIsBrokenOffSoItCanResume`), `SshIntegrationTest.aStreamCutOffPartWayResumesToAnExactCopy`, `aStreamCutOnEveryAttemptKeepsGoingWhileItMakesProgress`, `aResumedStreamContinuesAPartialFromAnEarlierRun`. When a transfer fails because its SSH session ended, `SftpClient` says `SFTP session ended: <reason>`, from `SshClientManager.endReason`, waiting up to 2 s for it because JSch logs it just after the channel closes (JSch's "leaving main loop due to …" for that session, or the app closing aux sessions with the main one). `TunnelProxy` passes tunnel read errors on as `IOException("Tunnel read failed: …")`; only Go's `EOF` is end of stream.
- **MCP forwards**: `McpSessionPool` closes a session kept for its forwards once no forward has had a client for 30 min (`SshClientManager.forwardsIdleMs`).
- **MCP autostart**: `McpServerService.resume` (app open, fresh start only) starts the server only if Tailscale is on and `McpPrefs.autoStart` is set. The owner's Start sets it; the owner's Stop, the idle timeout, and screen-off clear it. Start-on-boot is a different flag; see below.
- **MCP idle timeout**: `McpServerService.startIdleWatch` sleeps until the deadline (`IdleWatch.leftMs`) and does not wake at all when the timeout is 0. It re-arms when `McpPrefs.idleMinutes` changes.
- **Tunnel status poll**: an Up tunnel is polled every 60 s, or every 5 s while Settings is open and the app is on screen (`Tunnel.watchClosely`, from a `LifecycleStartEffect`). The Settings poll of connected OAuth clients (2 s) is bound to STARTED the same way. Polls on a screen should stop with the activity, not only with the composition.
- **SFTP progress** reaches the UI state about ten times a second, and always for the last byte (`ProgressGate` in `SftpController.kt`).
- **Per-call store reads**: `ConnectionRepository.readStrict` parses the saved hosts once per read. The Bitwarden cleanup in `SecureRemoteApp.onCreate` runs once (`EncryptedConfigStore.bitwardenRemoved`, key `bw.removed`). `McpAuditLog.tail` reads the rotated file only when the current one is shorter than the tail.
- **Jobs**: the worker period is the shortest job interval (minimum 15 min), with 5 min slack on "due". Due jobs on the same host share one SSH session (`JobWorker.runOnHost`).
- **Native terminal memory**: `TerminalBridge.close()` stops its threads, drops buffered output, and frees the libvterm terminal. It runs on host close/replace and when `LiveTerminalActivity` is destroyed. The vendored `TerminalEmulator` gained `close()`, and `TerminalNative` calls after close return a neutral value instead of throwing, so a late UI call cannot crash.
- **SFTP partial downloads** in `cacheDir/sftp-partial` are pruned at app start (`SftpController.prunePartials`): after 7 days, or after 30 days for a partial kept for Resume (a `.keep` marker written when a download or save stops, `markKept`). Finishing the file or Delete partial removes both (`discardPartial`). Test: `PrunePartialsTest`. `SftpController.close()` runs on host close.
- **Tunnels for connections**: an SSH connect routed through Tailscale or WireGuard holds the tunnel (`Tunnel.open` → `acquire`) from proxy connect to proxy close (`TunnelProxy.close` → `release`) and does not turn it on in Settings. A tunnel the owner left off stops `Tunnel.ON_DEMAND_GRACE_MS` (60 s) after the last such connection (`TunnelUsers`), so jobs, the plugin and MCP no longer leave it running. Only the owner's Connect/Disconnect in Settings changes `Tunnel.enabled` (observable as `Tunnel.ownerOn`). While only connections hold it, Settings shows its state, says it is up for an SSH connection, and still offers Connect (which keeps it on); Disconnect is offered only when the owner turned it on, and a connection that still needs the tunnel brings it up again for itself. Tailscale publishes Funnel only while the owner has it on (`setPublic(public && enabled)`, re-applied by `onOwnerChange`), so a job or MCP connect never exposes port 7824. `Tunnel.open` fails at once on Failed or NeedsAuth with the reason, instead of waiting out its 30 s. A network change restarts an enabled tunnel or one still running for connections (`restart`); so does a new WireGuard config (`WireGuardTunnel.configure`). The status poll drops a result that arrives after `halt()` or `restart()`.

## Start on boot

`BootReceiver` (`app/src/main/java/com/secrm/service/BootReceiver.kt`) starts the MCP foreground service after the phone boots and after an APK update. It is not direct-boot aware and does not listen for `LOCKED_BOOT_COMPLETED`: the encrypted store needs the first unlock, and `BOOT_COMPLETED` is delivered only after that. The manifest receiver is `android:enabled="false"` until the owner turns the setting on (`BootReceiver.setComponentEnabled`, also synced from `SecureRemoteApp.onCreate`). Leaving it disabled means a reboot does not start the process, and therefore does not resume Tailscale, for owners who did not opt in.

Actions: `android.intent.action.BOOT_COMPLETED`, `android.intent.action.QUICKBOOT_POWERON` (Samsung), `com.htc.intent.action.QUICKBOOT_POWERON`, and `android.intent.action.MY_PACKAGE_REPLACED` (covers an APK update, which does not come back via `START_STICKY`). `BootStart.handles` ignores anything else. The receiver is exported so the vendor quick-boot broadcasts can reach it; `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED` are protected. A quick-boot broadcast is not, but the handler still starts the server only when start-on-boot is on and Tailscale is turned on.

`McpServerService.startFromBoot` launches only when `McpPrefs.startOnBoot` is on, `Tunnel.enabled` is on for Tailscale, and the server is not already running. It does not read or write `autoStart`. The service is the same `specialUse` foreground service (`mcp_server`) as a manual start, including the Android 14 type declared on `McpServerService`. A refused `startForegroundService` (`ForegroundServiceStartNotAllowedException`, a missing notification permission) is logged in `startFromBoot` and does not escape the receiver. If the service is created and `startForeground` is then refused, `onStartCommand` logs and `stopSelf`s instead of crash-looping.

Settings (`ServerControlScreen`, "Start MCP on boot") persists `McpPrefs.startOnBoot`. Turning it on requests `POST_NOTIFICATIONS` on Android 13+ when it is missing, then `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (the battery-settings list if that dialog is missing). The row shows whether notifications are allowed and whether the app is battery-unrestricted. The manifest permissions are `RECEIVE_BOOT_COMPLETED` and `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`. `POST_NOTIFICATIONS` was already declared.

Idle timeout (default 30 min), screen-off, and the owner's Stop still clear `autoStart` and stop the server. They do not clear `startOnBoot`. A boot-started server may go idle and stop; the next boot or the next app update starts it again. Opening the app does not, until the owner taps Start, because app-open resume still follows `autoStart`.

Key files: `BootReceiver.kt`, `McpPrefs.kt`, `McpServerService.kt` (`startFromBoot`), `ServerControlScreen.kt`, `AndroidManifest.xml`. Unit tests: `app/src/test/.../McpPrefsTest.kt` (stop / idle / screen-off leave `startOnBoot`) and `BootStartTest.kt` (action filter, launch check, manifest). `IdleWatchTest.kt` and `ProgressGateTest.kt` sit beside them.

Manual check on a Samsung SM-S918W (Galaxy S23 Ultra), Tailscale already turned on in the app:

1. Install, open Settings → MCP server, turn on **Start MCP on boot**. Accept the notification prompt and the battery dialog. The row should read `Notifications: allowed` and `Battery: unrestricted`. On One UI also set Secure Remote Manager to Unrestricted under Settings → Battery → Background usage limits, and remove it from Sleeping apps if it lands there. The standard exemption does not cover that list.
2. Reboot, unlock, and do not open the app. `adb logcat -s BootReceiver McpServerService` should show `Starting MCP server from boot`. The MCP notification appears.
3. Confirm the port without opening the app: `adb forward tcp:7823 tcp:7823` then `curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:7823/mcp`. **405** means the server is up (`GET /mcp` is method-not-allowed). Connection refused means it is not.
4. Shell broadcast, after the toggle has enabled the receiver: `adb shell am broadcast -a android.intent.action.BOOT_COMPLETED -p com.secrm` and `adb shell am broadcast -a android.intent.action.BOOT_COMPLETED -n com.secrm/.service.BootReceiver`. The same `-n` form with `android.intent.action.QUICKBOOT_POWERON` and `com.htc.intent.action.QUICKBOOT_POWERON`. On Android 12+ a shell broadcast often does not get the boot exemption, so logcat may say `Boot start refused` / `Start refused` instead of bringing the server up. That is a refused start, not a crash. A real reboot is the check that matters.
5. APK update: with the toggle still on, `adb install -r` the new APK. `MY_PACKAGE_REPLACED` starts the server again without opening the app. Repeat the curl check.
6. Turn idle timeout to 15 min, or turn on stop-when-the-screen-turns-off, and let the server stop. The boot toggle stays on. Reboot, unlock, and confirm the server is back.
7. Turn **Start MCP on boot** off, reboot, unlock, and confirm the server does not start and logcat has no `Starting MCP server from boot`.

## CI

`.github/workflows/build.yml` on push, pull_request, and workflow_dispatch:

- **Triggers:** push and pull_request ignore `**/*.md` and `LICENSE` (`paths-ignore`; test `app/src/test/.../WorkflowTest`), so docs-only commits do not build or republish the APK. `workflow_dispatch` builds on demand.
- **build** — `go vet` / `go test` in `core/gonet/go`, then `./gradlew testDebugUnitTest`. `gradle/actions/setup-gradle` only caches; the Gradle version comes from the wrapper. Push to `main` with `SIGNING_KEYSTORE` and `SIGNING_PASSWORD` produces a signed release APK (`keyAlias` `secrm`) and uploads artifact `app-release`. Retention: see Conventions. Every other event builds a debug APK and does not see the signing secrets.
- **publish** (main only, `contents: write`) — downloads that artifact and `gh release upload latest SecureRemote.apk --clobber`. Public URL: `https://github.com/ehoeve786/SecureRemote/releases/download/latest/SecureRemote.apk`. The release is created as a prerelease if missing.
- **instrumented** (`needs: build`) — starts the test hosts (`test-hosts.sh`), restores or creates the cached API 34 x86_64 AVD with a boot snapshot (`actions/cache`, key `avd-34-x86_64-google_apis-4G`), then `emulator-tests.sh`: `EncryptedConfigStoreTest`, `TerminalThroughputTest`, and the app suite from the `app-test-apks` artifact. On failure it prints the failing tests and uploads `emulator-test-logs`.
- **Emulator ABI.** Phone builds are `arm64-v8a` only. `-Psecrm.emulator=true` adds `x86_64` to `core:gonet` (gomobile `android/amd64`), `core:terminal` and the app; only the CI debug/test APKs use it.

**Standing CI gotcha (PR #89, `5b7ec5e`).** The emulator's default userdata image is about 7.4 GB. A stock `ubuntu-24.04` runner has been seen with about 6.8 GB free, so the AVD exits with `Not enough space to create userdata partition` and the job then sits until the boot timeout (~600 s). The job must keep both of these:

1. **Free disk space** — delete `/usr/share/dotnet`, the NDK under `/usr/local/lib/android/sdk/ndk`, `/opt/ghc`, and `/opt/hostedtoolcache/CodeQL`. Do **not** purge "large packages"; that can remove `libX11`, which the emulator needs.
2. `disk-size: 4G` on the emulator runner.

Removing either step will fail the instrumented job again on stock runners. The phone APK ships `arm64-v8a` only; since #102 this job also installs the x86_64 debug app and test APKs (`-Psecrm.emulator=true`) and runs the app UI/flow suite (11 tests since #113).

`actions/upload-artifact` on a private repo can fail when the account's Actions storage quota is full. This repository is public, and GitHub does not bill a public repository's artifacts against that quota; retention is short anyway (see Conventions). The publish job still depends on the artifact: if upload fails, nothing reaches the `latest` release.

## Recent history (main)

Squash-merge subjects, newest first. Do not treat this as a changelog.

- Live plugin terminal (branch `claude/live-terminal-fixes`): reopens from "Tap to watch", covers the top half over the macro app, and no longer shares a notification id with the "AI client tried to connect" notice.
- **#114** `0a1c348` — the example on Scheduled jobs shows the real "Disk under 90%" command (it had a stray backslash); phone checks on 1.0.566 recorded in HANDOFF.
- **#113** `6e23d72` — keys can be generated in the app: Ed25519 or RSA 4096, with Copy and Share for the public key; key names are unique.
- **#112** `e4a4cb4` — CI artifacts kept 1–3 days, with a test for it.
- **#111** `cb3ff77` — Gemini's six callbacks are accepted at registration (live, sandbox and test relays, `/r/` and `/a/`); only the live relay gets codes. Gemini connector confirmed working on the phone (1.0.560).
- **#110** `1472b8d` — pairing notice: opening the pairing page posts a phone notice with Copy code (the code is copied, never shown).
- **#109** `1f06774` — Settings and docs name Gemini ("AI app" in labels); `McpOAuth.CALLBACKS` maps host to (app, path regex); #108 simplified.
- **#108** `bbe21f6` — Gemini may connect as an OAuth custom connector (its `oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-<id>` callback).
- **#107** `9e44d34` — connects bring a tunnel up without turning it on (HANDOFF to-do 5); Settings offers Connect for a tunnel up only for a connection; Funnel only while the owner has Tailscale on.
- `6bf8ad4` — review-before-push rule recorded (Conventions).
- `fcd85ce` — README rewritten to match the tree (to-do 4).
- **#106** `ed23735` — stall guard for phone transfers (60 s, then resume); resumable partials kept 30 days; "Save to phone" label and folder-picker hint; CI skips docs-only commits; 503 plus owner notice for a stopped MCP server; `initialize` echoes supported protocol versions; `DELETE /mcp` is 405.
- **#105** `44dc201` — HANDOFF tidied after #104 (docs).
- **#104** `ac66455` — connecting stays on Hosts (no automatic jump to Terminal); emulator tests uninstall stale APKs before installing.
- **#103** `6a702bc` — the connection form shows what is missing on Save; a refused login says "Authentication failed for user@host"; exec reads the exit status after the channel closes (jobs no longer report `exit -1`, `[exit unknown]` when none arrives); emulator per-test timeouts, logs on cancel, test-host image pulls retried.
- **#102** `d176869` — emulator UI and flow tests in CI; navigation waits for STARTED (crash on destroy after a background connect); paste stall watchdog (60 s); Google Maven Central mirror.
- **#101** `d15a597` — transfer retries are progress-based (stop after 3 attempts with no new bytes, backoff max 30 s); a stopped transfer keeps its partial and offers Resume; Cancel asks before deleting it; errors give the total copied vs the size.
- **#100** `f082cde` — large transfers resume after a lost connection (5 tries; a paste continues from what the destination holds); check 7 root cause for uploads recorded (router `nf_conntrack_tcp_be_liberal`).
- **#99** `eba36c9` — diagnostics for large SFTP transfers that fail after a few seconds (session-end reason, tunnel read errors passed on, side-attributed cross-host copy errors); 1.0.489 phone checks recorded.
- **#98** `c12b4cc` — HANDOFF to-do 6: scan uses the connect route order; one revocation path closes MCP sessions; strict jobs/snippets writes; dropped writes reported; shared redaction list; jobs share a session per host; cached token checks; capped symlink stats; one provider query per folder; streamed cross-host paste. On the phone (1.0.489-c12b4cc) the version, revoke-closes-forwards, symlink, audit-redaction, and folder upload/save checks passed; cross-host paste and a plain 150 MB upload failed: after a few seconds of sustained transfer over Tailscale (via the GL.iNet subnet router) a TCP reset ends the SSH session (`Tunnel read failed: … connection reset by peer`; cause confirmed on the GL.iNet subnet router: with `net.netfilter.nf_conntrack_tcp_be_liberal=0` it marks some fast-upload packets INVALID, they skip SNAT and the LAN host answers RST; with it set to 1 the 150 MB upload completed byte-exact. Router setting, not an app bug; see HANDOFF to-do 6, check 7); the rest of the checks are listed under HANDOFF to-do 6.
- **#97** `e26c1a7` — Gradle wrapper 9.7.1 (checksum-pinned); CI calls `./gradlew`.
- **#96** `fa4203e` — shared auth, quoting, hashing and clipboard helpers (`authFor`, `shellQuote`, `Bytes.kt`, `copyToClipboard`, `ensureChannel`); dead code dropped.
- **#95** `2fe257f` — dead-link poll off by default (only `HostSessions` turns it on); `SshTools.register` takes a client factory; `McpAuth` has one remote check (`clientOf`).
- **#94** `96cf470` — `versionName` `1.0.<run>-<sha>`, shown in Settings → About.
- **#93** `b12c493` — Settings polls stop with the activity; non-UI clients skip the dead-link poll; MCP idle watch sleeps to its deadline; fewer store parses; SFTP progress gated.
- `fc338ae` — optional Start MCP on boot.
- **#92** `2704f00` — battery and memory review: per-host keepalive (default 15 s), background close after 10 min, SFTP aux session idle close, MCP forward idle close, tunnel poll back-off, job period, native terminal memory freed, partial prune.
- **#90 / #91** — first `AGENTS.md`, then the whole tree documented.
- **#88** `8b9a216` — Grok may connect (redirect URI + trailing slash). Connected clients are named Claude or Grok from the redirect URI, including across refresh. Older stored tokens stay Claude.
- **#89** `5b7ec5e` — emulator disk-space fix above.
- **#87** `bccc909` — `McpServerService` restarts the Ktor server when Android recreates the service with a null action after a kill (`START_STICKY`). Without that, Tailscale's proxy answers agents with 502.
- `a2f610a` — `.cxx/` (native build output from `core/terminal`) is gitignored. Cherry-picked from the `ignore-cxx` branch and pushed straight to `main`; that branch is deleted.
- **#86** `9d82f04` — owner can allow MCP to rediscover a host whose IP changed, pinned to the saved host key.
- **#85** `e3e5806` — `ssh.download`.
- **#83** — Files tab opens the host that was tapped, not the last tab.
- **#82 / #79d2e12** — review fixes across SSH, SFTP, MCP, and the plugin (forwards, refresh retry, snippets).
- **#81** — terminal resize off the main thread. **#80** — client keepalive every 5 s. **#79** — zero pixel size on resize. **#78** — keep reading SSH while the terminal is busy. **#77** — host-key scan also uses the fallback route. **#76** — window-change only for real grid changes.
- **#75** `0b4155e` — Allow screenshots setting (`FLAG_SECURE` stays the default).

## Conventions

- Update `AGENTS.md` and `HANDOFF.md` in the same change set as every subsequent change, before committing (standing owner instruction, so Grok and other agents can pick up the TODO). Keep it current with the latest work, key files, features, issues, and conventions. A change that leaves this file stale is incomplete.
- Agent workflow (owner, 2026-12-17): the main session plans, hands work to the `.claude/agents` subagents (explorer → fixer → checker) when the owner says so, reads only their summaries, and signs off. Subagents never commit or push.
- Before every push that changes code, run `/simplify` and then `/code-review` on the diff, and fix what they find or note why not. Put the review results in the push summary. Docs-only pushes are exempt. The owner's OK is still needed for the push. (Owner rule, 2026-12-10, relayed by the Dispatcher.)
- Keep artifact retention short: every `actions/upload-artifact` step sets `retention-days` of 3 or less (1 for APKs read only within the same run), and debug-only uploads run only on failure or cancel (`if: failure() || cancelled()`) (owner rule, 2026-12-23; `WorkflowTest.everyArtifactUploadKeepsItsFilesAtMostThreeDays`). The repository default for artifacts and logs is also 3 days (set 2026-12-23 in Settings → Actions); GitHub's default is 90. The APK people install lives on the `latest` release, not in an artifact.
- Commits and PR titles are short, plain, and accurate, like the squash subjects above. No conventional-commit prefix.
- Kotlin official style (`gradle.properties`). New UI goes under `app/src/main/java/com/secrm/ui/<area>/`.
- New MCP tools: add a `ToolSpec` + handler in `SshTools.register`, route through `onConnection` so the exec/read flag and redaction apply, and cover them in `core/ssh-tools/src/test`.
- Unit tests: `core/*/src/test`, plus `app/src/test` for MCP prefs, the boot-start action filter, the idle deadline, the SFTP progress gate, `StoredList`, connect-failure text (`ConnectFailureTest`), the partial prune (`PrunePartialsTest`) and the workflow triggers (`WorkflowTest`). JVM tests cover OAuth, auth, the HTTP server, protocol mapping, SSH/SFTP against Apache SSHD, routes, redact, and tunnel users (`TunnelUsersTest`). `./gradlew testDebugUnitTest`.
- Instrumented tests: `core/security/src/androidTest` (`EncryptedConfigStore`, needs Android Keystore) and `core/terminal/src/androidTest` (`TerminalThroughput`). They are not part of the unit-test step. App UI/flow tests run on the emulator in CI (`app/src/androidTest`, #102). Whatever the emulator cannot reach (Tailscale, real hosts, Samsung behaviour) is in HANDOFF "On-device tests (PocketPilot)", run only when the owner says they are free.
- `core:gonet` changes need `go test` in `core/gonet/go`. Do not add a second Go runtime.
- `.cxx/` is gitignored native build output. So are `*.keystore`, `*.jks`, and `signing.jks`.

## Known issues

Large SFTP transfers over Tailscale through a Linux/OpenWrt subnet router that SNATs (GL.iNet) can be reset after a few seconds: set `net.netfilter.nf_conntrack_tcp_be_liberal=1` on the router. On the owner's GL.iNet MT-6000 this is permanent (`/etc/sysctl.d/99-conntrack-be-liberal.conf`, listed in `/etc/sysupgrade.conf`). The app shows `SFTP session ended: Tunnel read failed: … connection reset by peer` when this happens.

Even with that set, a large cross-host paste over Tailscale (two SFTP legs through the app's netstack at once) can be reset after about 90–150 MB by an RST from the destination host. The cause is open; see HANDOFF to-do 6, check 7, which passed on 1.0.503 (150 MB paste byte-exact after one resume). The app resumes such a paste from what the destination holds (`SftpClient.streamResuming`) for as long as retries make progress, and keeps the partial for Resume if it stops.

While the local MCP server is stopped (idle timeout, screen-off, Stop) and Funnel is up, `proxy.go` answers **503** with `Retry-After: 30` and a JSON-RPC error body, and calls `McpDownListener` at most once per 5 min. The app then posts "An AI client tried to connect… Tap to start it." (`McpServerService.notifyStoppedButCalled`). The tap runs the owner's Start through MainActivity (`ACTION_START_FROM_NOTICE`). The server never starts on a request (owner decision). Any other proxy error is 502. Before this, connectors saw 502 for a stopped server (HANDOFF to-do 3). `/mcp` implements only POST JSON-RPC; `GET` and `DELETE` are 405, which streamable HTTP allows. Do not loosen auth to fix connector errors.

No open GitHub issues at the time this file was written.

TODOs in the tree (both in the vendored terminal):

- `core/terminal/.../AccessibilityOverlay.kt` — Review Mode accessibility action is commented out: "Figure out how to make Review Mode work better".
- `core/terminal/.../ImeInputView.kt` — forward delete (`deleteSurroundingText` `rightLength > 0`) is not implemented. Backspace is capped so a hostile IME cannot freeze the UI thread.

`McpProtocol`'s header comment still says the audit path is shared with an in-app agent "once that exists". There is no in-app MCP client in the tree; agents talk to the HTTP server.

The instrumented job stays fragile on runner disk. Keep the free-space step and `disk-size: 4G`. It is not a required check yet: the owner wants it required after 7 days green with no flakes (earliest 2026-12-17; see HANDOFF open decisions).

Emulator app tests: the test hosts must keep `PerSourcePenalties no` (`test-hosts.sh`), or OpenSSH refuses the emulator's single source address after the app's host-key scans. Test HTTP goes through `TestEnv.rawHttp`, because the app's cleartext ban also applies to `HttpURLConnection` in the test process. Navigation-compose must stay on a release that matches the lifecycle version the Compose BOM pulls in (2.9.x with lifecycle 2.9.x); 2.8.1 with lifecycle 2.9 crashed when the activity was destroyed right after a navigation.
