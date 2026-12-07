# HANDOFF.md

Handoff notes for the next agent or model working on SecureRemote, whatever the provider. Read `AGENTS.md` first: it is the detailed map of the tree, the security rules, and CI. This file covers what was done, where things stand, and what is left. **Last updated: 2026-12-07 15:05 Z** (base `main` `96cf470`).

Timestamps are UTC. Exact ones come from GitHub (PR merge times, commit dates). "≈" marks an approximate one, and "(Dispatcher)" marks one relayed from the Dispatcher session and not checked here.

## SecureRemote

### What was done

| When (UTC) | Ref | What and why |
| --- | --- | --- |
| 2026-12-01 17:09 Z | #91 `1cf1d69` | `AGENTS.md` documents the whole tree, because the README is out of date. |
| 2026-12-04 17:33 Z | #92 `2704f00` | Battery and memory review of `main` at `1cf1d69`, items 1–3 and 5–11. Item 4 was skipped on purpose (see TODO). Details are below the table. |
| 2026-12-06 14:55 Z | `fc338ae` | Optional **Start MCP on boot** (`BootReceiver`, `McpPrefs.startOnBoot`, default off). It is independent of app-open resume (`autoStart`). See "Start on boot" in `AGENTS.md`. |
| 2026-12-07 14:48 Z | #94 `96cf470` | CI builds are named `1.0.<run>-<short sha>` (`versionName`) and Settings → About shows it, so the build on a phone can be identified. Local builds are `1.0.0-dev`. |
| 2026-12-06 21:59 Z | #93 `b12c493` | Settings polls stop with the activity (`LifecycleStartEffect`). Non-UI SSH clients (MCP pool, jobs, plugin, key scan) skip the dead-link poll (`watch = false`). The MCP idle watch sleeps until its deadline. MCP auth runs `identify` once per request. Fewer saved-host parses, SFTP progress gated to about 10 updates a second, and a cheaper audit tail. |

What #92 changed. The review behind it was sent ≈2026-12-04 16:25 Z; PR opened 2026-12-04 17:25 Z.

- **Keepalive** is a per-host setting in the host editor (5/15/30/60 s, **default 15 s**). It used to be a fixed 5 s, which kept the cellular radio awake.
- **Background**: owner sessions stop the 5 s dead-link poll when the app is in the background. After 10 min, hosts with no port forward and no transfer are closed.
- **SFTP** closes its separate SSH session after 60 s idle.
- **MCP**: a session kept for port forwards closes after 30 min with no client. App-open autostart respects the owner's Stop, the idle timeout and screen-off.
- **Tunnel status poll**: every 60 s once Up, or every 5 s while Settings is open.
- **Job worker** period is the shortest job interval.
- **Memory**: `TerminalBridge.close()` and a new `close()` in vendored termlib free native memory now instead of waiting for finalizers. `SftpController.close()` runs on host close. Partial SFTP downloads older than 7 days are pruned.

### Current state

- `main` CI is green (build, instrumented, publish). The latest APK was uploaded 2026-12-06 22:06 Z, built from #93, at `https://github.com/ehoeve786/SecureRemote/releases/download/latest/SecureRemote.apk`.
- No open PRs. Since #94, the installed build is identified in Settings → About.
- The merged branch `claude/placeholder-session-w5jc7b` (from #92) still exists on the remote (left since 2026-12-04 17:33 Z). It is safe to delete with the owner's go-ahead.
- No open issues.

### MCP contract and connection model

- The server is hand-rolled MCP `2024-11-05` (`core/server-mcp/McpProtocol.kt`): `initialize`, `notifications/initialized`, `ping`, `tools/list`, `tools/call`. Errors carry a stable `errorCode` and a `recoveryHint`, for example `unknown_connection` means call `ssh.list_connections` first, and `not_permitted` means the owner must enable MCP on that host.
- Tools: `ssh.list_connections`, `ssh.exec`, `ssh.run_snippet`, `ssh.list_snippets`, `ssh.read_file`, `ssh.tail_log`, `ssh.list_processes`, `ssh.service_status`, `ssh.forward_port`, `ssh.close_forward`, `ssh.download`. Clients show them with underscores (`ssh_exec`, ...). Exec needs `allowMcpExec`; the read-style tools need `allowMcpRead`. Both default off per host. `ssh.exec` runs in a PTY and appends `[exit N]`.
- Transport: Ktor on `127.0.0.1` only.
  - 7823 `/mcp` is for callers on the phone, with the local bearer.
  - 7824 `/mcp` is what Tailscale Funnel publishes as `https://<node>.<tailnet>.ts.net/mcp`. It accepts named agent tokens, OAuth (PKCE, dynamic registration, 8-character pairing code shown on the phone, Claude/Grok redirect URIs only) or the static remote bearer.
  - Missing or wrong bearer is 401. Wrong host is 403. `GET /mcp` is 405, which is a quick "server is up" check.
- Each MCP call runs on a pooled SSH session per saved host (`McpSessionPool`): it is reused across calls, closed after 60 s idle (30 min for sessions with forwards), and pinned to the saved host key. A changed host key is refused until the owner trusts the new one in the app.
- The server runs as a foreground service (`McpServerService`). It stops after the idle timeout (default 30 min), on screen-off if the owner chose that, or on the owner's Stop. When the server is down, clients see connection errors or 502s from the Tailscale proxy (see the bugs below).

### C3X connection notes

The comma C3X (IQ.Pilot) is reached as a saved host in this app. Items marked *(reported)* came from the Dispatcher session and were not verified from this repo's history:

- Keepalive **must be 5 s** for this host. The C3X sshd uses `ClientAliveInterval 10`, and sessions drop when its own probe fires. Since #92 the default is 15 s, so set the host to 5 s in the host editor (Keepalive row). *(Reported as set to 5 s; confirm in the app.)*
- *(reported)* Log in as user `iq`. `/proc` is mounted `hidepid`, so `ps`/`ssh.list_processes` see only `iq`'s processes. There is no sudo.
- *(reported)* Python scripts that import `cereal` need `PYTHONPATH` set to the openpilot checkout (for example `PYTHONPATH=/data/openpilot`), because a non-login exec shell does not set it.
- `dashkitd` lives at `/data/tools/dashkitd.py` on the device and is **not in git** (see the cross-project TODO).

### Known bugs and gotchas

- **502 / `CLIENT_HTTP_NOT_IMPLEMENTED` disconnects** were seen by the Dispatcher's MCP connector, reported ≈2026-12-07 14:46 Z (Dispatcher). Not yet investigated here. Likely causes, in order:
  1. The server was stopped (idle timeout, screen-off or Stop) while Funnel stayed up, so Tailscale's proxy answers 502.
  2. Android killed and recreated the service (see #87).
  3. The client used a method or transport the server does not implement. Only POST JSON-RPC on `/mcp` is supported: no SSE stream, no `GET`, no streamable-HTTP session resumption.

  Check `mcp_audit.jsonl` (Settings → Audit), whether the server notification was up at that time, and the client's request method. If the client expects streamable HTTP with `GET`/SSE, the server needs that support. Do not loosen auth to fix it.
- After #92 a saved host without its own keepalive uses 15 s. Servers with a short `ClientAliveInterval` need 5 s.
- Background close: a host left over 10 min in the background is closed unless it has a port forward or file transfer. This is expected.
- `Tunnel.start()` persists the tunnel as enabled, even when the caller is a job, plugin or MCP connect routed through it. This is the review's item 4, intentionally not fixed yet.
- The vendored termlib (`core/terminal/src/main/java/org/connectbot/terminal`) is locally modified: `TerminalEmulator.close()`, and native calls are no-ops after close. Keep that if termlib is re-vendored.
- Instrumented CI needs the free-disk step and `disk-size: 4G` (see `AGENTS.md`).
- Building in a sandbox can fail on Maven Central 429 rate limits. Then CI is the build check.

### TODO (with context)

1. *(raised ≈2026-12-07 14:46 Z)* **Investigate the connector 502s** above. Reproduce with `curl -X POST https://<node>/mcp` with and without the server running. Check whether the client needs streamable-HTTP `GET`/SSE. Key files: `core/server-http/McpHttpServer.kt`, `app/.../service/McpServerService.kt`.
2. *(done 2026-12-07 14:48 Z)* ~~Review #94~~: merged.
3. *(found ≈2026-12-04 16:25 Z; deferred ≈2026-12-04 17:10 Z)* **Item 4 from the battery review**: in `SecureRemoteApp.newClient`, `proxy = { t.start() ... }` turns the tunnel on permanently (`Tunnel.start` writes `enabled=true`). Split it into an `ensureRunning()` that does not persist, used by non-owner connects, and stop a tunnel nobody enabled once its last user is gone. The owner deferred this, so ask before doing it.
4. *(raised 2026-12-04 17:33 Z and 2026-12-06 21:59 Z)* **On-phone checks for #92 and #93** (they are not in CI):
   - The C3X stays connected at 5 s.
   - A host left in the background over 10 min is closed, but kept with a forward.
   - Files reconnects after more than 60 s idle.
   - A stopped MCP server stays stopped after reopening the app.
   - Settings tunnel state updates quickly.
   - Closing the live plugin terminal does not crash.
   - The start-on-boot steps in `AGENTS.md`.
5. *(noted 2026-12-01 17:09 Z in #91)* **README** still calls `core:tunnel` a mock and omits several modules. Rewrite it from `AGENTS.md`.
6. *(since 2026-12-04 17:33 Z)* Optional: delete the merged branch `claude/placeholder-session-w5jc7b`.

### Build and test

- Toolchain: JDK 17, Gradle 9.7.1 (no wrapper in the repo), Android SDK platform 37 and build-tools 37, NDK, Go (version in `core/gonet/go/go.mod`) and `gomobile` (because `:core:tunnel` depends on `:core:gonet`). Put `sdk.dir` in `local.properties`, which is gitignored.
- Go: `cd core/gonet/go && go vet ./... && go test ./...`
- JVM unit tests: `gradle testDebugUnitTest`. This includes the SSH/SFTP integration tests against in-process Apache SSHD, and the app tests for prefs, boot start, idle watch and the progress gate.
- Debug APK: `gradle :app:assembleDebug`. The signed release is built only by CI on `main`.
- Instrumented tests (`EncryptedConfigStoreTest`, `TerminalThroughputTest`) run in CI on an API 34 emulator.
- Working rule: pushes, PRs, merges and deletes need the owner's confirmation in the session doing the work. Relayed approvals don't count. Keep personal details out of commits.

---

## Cross-project status (Dispatcher summary, 2026-12-07)

> Relayed verbatim from the Dispatcher session. One correction from this repo is marked **[corrected]**. Timestamps in brackets were added on 2026-12-07. SecureRemote times are verified from GitHub. All others are the Dispatcher's approximations, not checked from this repo (it has no access to the other repositories). "time not given" means no source gave one.

Projects: CANLens (Android CAN tool), DashPilot (dash apps + bridge; also owns dashkit-firmware), PocketPilot (Android phone MCP), SecureRemote (SSH MCP). Hardware: DashKit (ESP32) on the C3X (comma, IQ.Pilot) by USB; dashkitd at /data/tools/dashkitd.py.

### Done
- Battery and leak review:
  - [time not given] CANLens #35–#39; PocketPilot #229 (Uber automation loop), #230.
  - [2026-12-04 17:33 Z] SecureRemote #92 **[corrected]**: per-host keepalive, default 15 s; the C3X must be set to 5 s in the host editor. [2026-12-06 21:59 Z] Also SecureRemote #93 (background polls).
  - [time not given] DashPilot #21–#26, #28 (revert of LeakCanary #27, which crashed release builds), #29–#31.
- PocketPilot device.battery_usage:
  - [≈2026-12-05 20:48 Z, Dispatcher] #231: compares the estimates with the real drain.
  - [≈2026-12-05 22:43 Z, Dispatcher] #232: flags impossible per-uid CPU.
  - [time not given] Finding: on the owner's S23 Ultra (Android 17) the per-uid CPU counters are broken: they survive full-charge resets and jump by thousands of hours. This is a platform bug, not an app bug.
- Phone configuration: Tesla app background location revoked [≈2026-12-05 02:30 Z, Dispatcher] and its Bluetooth permissions revoked [≈2026-12-06 evening, Dispatcher] (Tessie handles the phone key); always-on display off [≈2026-12-06, time of day not given, Dispatcher].
- DashKit firmware install through the comma:
  - [#41 ≈2026-12-06 23:54 Z, #42 ≈2026-12-07 00:07 Z merged, #43 ≈2026-12-07 00:17 Z opened; Dispatcher] CANLens #41–#43: TCP 62402 with token auth, the "S" handshake, progress view and foreground service.
  - [time not given] dashkitd.py is edited in place on the C3X and is NOT in git. Backups: dashkitd.py.pre-ota, dashkitd.py.ota-v3.
  - [≈2026-12-07 00:31 Z, Dispatcher] The first install failed: all chunks K-acked, no O line, came back on the old build. Likely a 3 KB lanes_task stack overflow in esp_ota_end.
  - [≈2026-12-07 01:36 Z, Dispatcher] Firmware fix on dashkit-firmware fix/usb-ota-stack-and-boot-log @ 36429f8: 8 KB update task, boot/partition G line, O-line flush, BLE-OTA owner plus 30 s timeout.
- [≈2026-12-07 02:33 Z opened, Dispatcher] Charging "Limited by" (DashPilot #34):
  - BMS_chargeCurrentLimitMode (0x472) == 6 → Cold battery.
  - Otherwise, current within max(3 A, 2%) of BMS_voltageRegCurrentTarget (0x472) → Battery.
  - Uses 0x312 heat target and min pack temperature; removes the 20 °C cut-off and the misleading "Up to 259 kW" (BMS_chgPowerAvailable).
  - Recordings (local clock times in the names): can-log-comma-2026-12-06-191317 and -192735 (Download/CANLens/comma on the phone).

### Open / to do
1. [raised: time not given] Dashboard lag (two phones on the DashKit) — awaiting owner approval:
   - Firmware: 1a per-device BLE drop counters; 1b STREAM_PKTS 3→8; 1c latest-value-per-ID; 1d 15–30 ms connection interval; 1e sticky primary plus round-robin.
   - Apps: 2a BlinkerHold 1000→500 ms, Ambient blinker on the lamp phase; 2b lightStatus in the background filter.
   - Then the drive test plan (baseline, iPhone alone, Android foreground, blinker off, wake test).
2. [raised ≈2026-12-07 00:31 Z, after the failed install; Dispatcher] DashKit OTA: done (dashkit-firmware #14 / 36429f8 merged 2026-12-07 01:38Z, flashed ≈02:04Z, running V Dec 7 01:35:00; checked over SSH ~14:55Z); remaining: verify an install through the comma on the new firmware.
   - For that install, dashkitd must hold all other writers (sport_kd etc.) during the transfer, wait ≥15 s after the restart, reopen without toggling DTR/RTS, and report the boot reset reason.
   - Optional: short sha in PROJECT_VER and the V line; a release job publishing dashkit-firmware.bin plus .sha256.
3. [raised: time not given] Put /data/tools/dashkitd.py under version control.
4. [raised ≈2026-12-07 02:33 Z, with DashPilot #34; Dispatcher] Charging limits:
   - Map the taper. userChargeCurrentLimitMode looks like 2 = cold, 0 = normal, 3 = "Battery Almost Full" (seen once, at 81%); needs a full-session recording.
   - Follow-up PR for wording that matches the car.
   - Widen the no-mode fallback margin to about 5 °C (the pack was 4.25 °C under target at release).
   - Investigate 0x27D CP_dcChargeLimits: one constant frame on all 4 buses, so the station-limit flag is suspect.
5. [raised: time not given] hephaestusd bug: Panda.can_recv() got an unexpected keyword 'timeout_ms'. Not yet routed.
6. [raised: time not given] DashPilot: residual Activity leak (2 Activities after recreation); optional upstream PRs a–d; LeakCanary option (b).
7. [raised: time not given] PocketPilot: coordinated Kotlin bump or close dependabot #226; optional folding of isolated uids in battery_usage.
8. [raised: time not given] Battery follow-up:
   - Screen-off drain ~92 mAh/h vs ~65 baseline.
   - Confirm the Tesla BLE reconnects stay at 0.
   - Optional Samsung bug report on the batterystats counters.

### Working rules
- Pushes, PRs, merges, deletes and firmware flashing need the owner's confirmation in the owning session; relayed approvals don't count.
- Never put personal details (email, location) in commits or external requests.
