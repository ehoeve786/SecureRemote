# HANDOFF.md

Handoff notes for the next agent or model working on SecureRemote (Claude, Grok, Codex or anyone else). It should be enough to pick up cold. Read `AGENTS.md` first: it is the detailed map of the tree, the security rules, and CI. This file covers what was done, where things stand, the ordered to-do list, open decisions, and how to build and release. **Last updated: 2026-12-09 ≈21:25 Z** (base `main` `d15a597`).

**Keep this file and `AGENTS.md` current after every piece of work**, in the same change. That is a standing instruction from the owner.

Timestamps are UTC. Exact ones come from GitHub (PR merge times, commit dates). "≈" marks an approximate one, and "(Dispatcher)" marks one relayed from the Dispatcher session and not checked here.

## SecureRemote

### What was done

| When (UTC) | Ref | What and why |
| --- | --- | --- |
| 2026-11-30 17:07 Z | #89 `5b7ec5e` | Instrumented CI fixed: free-disk step and emulator `disk-size: 4G`. The AVD never booted because userdata needed about 7.4 GB and the runner had about 6.8 GB free. (Grok, Secure Remote bot) |
| 2026-11-30 17:21 Z | #88 `8b9a216` | Brought up to date with #89, reran checks, squash-merged: Grok's OAuth redirect is allowed and tokens record the client name (Claude or Grok). (Grok, Secure Remote bot) |
| 2026-12-01 17:01 Z | #90 `86e2b5b` | First `AGENTS.md`: tree, MCP auth, security rules, CI disk note, keep-current rule. (Grok, Secure Remote bot), via cloud agent |
| 2026-12-01 17:09 Z | #91 `1cf1d69` | `AGENTS.md` documents the whole tree, because the README is out of date. (Grok, Secure Remote bot), via cloud agent |
| 2026-12-04 17:33 Z | #92 `2704f00` | Battery and memory review of `main` at `1cf1d69`, items 1–3 and 5–11. Item 4 was skipped on purpose (see TODO). Details are below the table. |
| 2026-12-06 14:55 Z | `fc338ae` | Optional **Start MCP on boot** (`BootReceiver`, `McpPrefs.startOnBoot`, default off). It is independent of app-open resume (`autoStart`). See "Start on boot" in `AGENTS.md`. (Grok, Secure Remote bot), via cloud agent; pushed to `main` at the owner's request. |
| 2026-12-06 21:59 Z | #93 `b12c493` | Settings polls stop with the activity (`LifecycleStartEffect`). Non-UI SSH clients (MCP pool, jobs, plugin, key scan) skip the dead-link poll (`watch = false`). The MCP idle watch sleeps until its deadline. MCP auth runs `identify` once per request. Fewer saved-host parses, SFTP progress gated to about 10 updates a second, and a cheaper audit tail. |
| 2026-12-07 14:48 Z | #94 `96cf470` | CI builds are named `1.0.<run>-<short sha>` (`versionName`) and Settings → About shows it, so the build on a phone can be identified. `versionCode` stays the run number. Local builds are `1.0.0-dev`. |
| 2026-12-07 ≈16:15 Z | — | Installed build confirmed on the phone: `1.0.462-228e175` (versionCode 462). Same app code as #94; the commits after #94 are docs-only. |
| 2026-12-07 ≈17:35 Z | — | Read-only review of PRs, review comments, CI and this file: no open PRs, issues or review comments; CI green through run 471 (`13c8898`). Nothing changed. (Grok, Secure Remote bot) |
| 2026-12-09 00:03 Z | branch `ccr-4bd8d13b-tc9mgo` (not merged) | Cleanup review of #93/#94 (`/simplify`): the dead-link poll is off by default and only `HostSessions` turns it on (the `watch` parameter is gone); `SshTools.register` takes a client factory; `McpAuth` lost its unused `remoteToken` path, so `clientOf` is the only remote check; typed `EncryptedConfigStore.bitwardenRemoved`. No behaviour change except that a host connected while the app is in the background no longer polls. |
| 2026-12-09 ≈00:30 Z | #95 `2fe257f` | Cleanup of #93/#94: dead-link poll off by default (only `HostSessions` turns it on), `SshTools.register` takes a client factory, `McpAuth` has one remote check (`clientOf`), typed `bitwardenRemoved`. |
| 2026-12-09 00:18 Z | branch `claude/repo-simplify` (not merged) | Repo-wide cleanup (`/simplify`): shared `authFor`, `shellQuote`, `Bytes.kt` hex/hash/token helpers, `localIpv4Addresses`/`isPrivateIpv4`, `copyToClipboard`, `ensureChannel`; dropped unused SSH state, legacy `ssh.*` accessors and `Tunnel.State.Failed.details`; provider queries off the main thread on upload; the IME and SFTP selection no longer recompose per frame/progress tick; `ssh.download` scans only its own files. |
| 2026-12-09 ≈11:45 Z | #97 | Gradle wrapper pinned to 9.7.1 (`distributionSha256Sum` checked against services.gradle.org); CI calls `./gradlew` and `setup-gradle` only caches. Verified: `./gradlew clean testDebugUnitTest assembleDebug` passes on the Builds environment (JDK 17), 143 unit tests. Owner request via Dispatcher. |
| 2026-12-09 ≈11:50 Z | #98 | To-do 6, all items, at the owner's request. Unit tests pass locally (`./gradlew testDebugUnitTest assembleDebug`). |
| 2026-12-09 ≈18:20 Z | #99 | Phone checks on 1.0.489 recorded (to-do 6). Large SFTP transfers fail after a few seconds (session ends, likely on the tunnel route); #99 makes that failure name its cause (`SFTP session ended: <reason>`, tunnel read errors passed on, side-attributed cross-host copy errors). Root cause still open. |
| 2026-12-09 ≈20:40 Z | #100 | Check 7 root cause for uploads (router conntrack `be_liberal`, fixed on the router); large transfers resume after a lost connection (`SftpClient.retrying`/`streamResuming`, 5 tries); the SFTP channel is dropped after a local failure. |
| 2026-12-09 ≈21:20 Z | #101 `d15a597` | Owner request after the 1.0.503 retest: retries are progress-based (no fixed count; stop after 3 tries in a row with no new bytes; backoff 1 s after progress, 2/4/… s, max 30 s); a stopped transfer keeps its partial and the snackbar offers **Resume**; Cancel asks "Stop, keep partial" / "Delete partial" / "Keep going"; errors say "Stopped at 107.3 MB of 150.0 MB after N tries: …". Same rules for paste, phone upload/download, folder upload and folder save. 172 unit tests pass. |

What #92 changed. The review behind it was sent ≈2026-12-04 16:25 Z; PR opened 2026-12-04 17:25 Z.

- **Keepalive** is a per-host setting in the host editor (5/15/30/60 s, **default 15 s**). It used to be a fixed 5 s, which kept the cellular radio awake.
- **Background**: owner sessions stop the 5 s dead-link poll when the app is in the background. After 10 min, hosts with no port forward and no transfer are closed.
- **SFTP** closes its separate SSH session after 60 s idle.
- **MCP**: a session kept for port forwards closes after 30 min with no client. App-open autostart respects the owner's Stop, the idle timeout and screen-off.
- **Tunnel status poll**: every 60 s once Up, or every 5 s while Settings is open.
- **Job worker** period is the shortest job interval.
- **Memory**: `TerminalBridge.close()` and a new `close()` in vendored termlib free native memory now instead of waiting for finalizers. `SftpController.close()` runs on host close. Partial SFTP downloads older than 7 days are pruned.

### Current state

- `main` CI is green (build, instrumented, publish) through run 489 (`c12b4cc`, #98).
- **On the phone:** `1.0.503-f082cde` (#100), used for the check 7 retest ≈2026-12-09 21:10 Z (Dispatcher). Before that `1.0.489-c12b4cc`, confirmed ≈17:30 Z (PocketPilot `app_list`). To check again: Settings → About shows `versionName`, or `adb shell cmd package list packages --show-versioncode com.secrm` gives the versionCode (= CI run number).
- **Latest APK** at `https://github.com/ehoeve786/SecureRemote/releases/download/latest/SecureRemote.apk` is from the newest `main` build. Build 489 (`c12b4cc`, #98) is the current app code; a later build that changes only `HANDOFF.md` and `AGENTS.md` changes nothing on the phone.
- **Version scheme (#94):** `versionName` = `1.0.<GITHUB_RUN_NUMBER>-<first 7 of GITHUB_SHA>`, `versionCode` = `GITHUB_RUN_NUMBER` (always increases, so a new build installs over an old one). Local builds are `1.0.0-dev` / 1. A build on the phone maps to a commit through its sha.
- No open PRs, no open issues.
- Remote branches: `main` only. `claude/handoff-update` and the unmerged `ccr-8084a41b-x8ln76` (`93e2f8e`, "Add option to log full commands in the MCP audit log", 2026-11-17) were deleted from GitHub on 2026-12-07.

### MCP contract and connection model

- The server is hand-rolled MCP `2024-11-05` (`core/server-mcp/McpProtocol.kt`): `initialize`, `notifications/initialized`, `ping`, `tools/list`, `tools/call`. Errors carry a stable `errorCode` and a `recoveryHint`, for example `unknown_connection` means call `ssh.list_connections` first, and `not_permitted` means the owner must enable MCP on that host.
- Tools: `ssh.list_connections`, `ssh.exec`, `ssh.run_snippet`, `ssh.list_snippets`, `ssh.read_file`, `ssh.tail_log`, `ssh.list_processes`, `ssh.service_status`, `ssh.forward_port`, `ssh.close_forward`, `ssh.download`. Clients show them with underscores (`ssh_exec`, ...). Exec needs `allowMcpExec`; the read-style tools need `allowMcpRead`. Both default off per host. `ssh.exec` runs in a PTY and appends `[exit N]`.
- Transport: Ktor on `127.0.0.1` only.
  - 7823 `/mcp` is for callers on the phone, with the local bearer.
  - 7824 `/mcp` is what Tailscale Funnel publishes as `https://<node>.<tailnet>.ts.net/mcp`. It accepts named agent tokens, OAuth (PKCE, dynamic registration, 8-character pairing code shown on the phone, Claude/Grok redirect URIs only) or the static remote bearer.
  - Missing or wrong bearer is 401. Wrong host is 403. `GET /mcp` is 405, which is a quick "server is up" check.
- Each MCP call runs on a pooled SSH session per saved host (`McpSessionPool`): it is reused across calls, closed after 60 s idle (30 min for sessions with forwards), and pinned to the saved host key. A changed host key is refused until the owner trusts the new one in the app.
- The server runs as a foreground service (`McpServerService`). It stops after the idle timeout (default 30 min), on screen-off if the owner chose that, or on the owner's Stop. When the server is down, clients see connection errors or 502s from the Tailscale proxy (see the bugs below).

### C3X keepalive

The C3X is a saved host whose sshd uses `ClientAliveInterval 10`, so its sessions drop unless the app probes first. Its keepalive **must be 5 s**. Since #92 the default is 15 s, so set the host to 5 s in the host editor (Keepalive row). *(Reported by the Dispatcher session as set to 5 s; confirm in the app.)*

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

### TODO (ordered, with acceptance criteria)

1. **On-device check of the MCP idle timeout (#93)** — *pending, owner action* (raised 2026-12-06 21:59 Z).
   Start the MCP server, then change Settings → MCP server → idle timeout while it runs (for example from 30 to 15 min, with no tool calls).
   *Done when:* the server stops about 15 min after the last tool call (notification gone, `GET /mcp` on 7823 refused); setting 0 keeps it running; a tool call pushes the stop back. If it does not re-arm, look at `McpServerService.startIdleWatch` (`snapshotFlow { prefs.idleMinutes }`).
2. **Other on-phone checks for #92 and #93** (not covered by CI; raised 2026-12-04 17:33 Z and 2026-12-06 21:59 Z). *Done when each holds:*
   - The C3X stays connected for 10 min with keepalive 5 s.
   - A host left in the background over 10 min is closed; one with a port forward is kept.
   - Files reconnects after more than 60 s idle.
   - A stopped MCP server stays stopped after reopening the app.
   - Settings tunnel state updates within about 5 s while Settings is open, and the 5 s poll stops when the app leaves the screen.
   - Closing the live plugin terminal does not crash.
   - The start-on-boot steps in `AGENTS.md` pass.
3. **Investigate the connector 502s** (raised ≈2026-12-07 14:46 Z, Dispatcher). Reproduce with `curl -X POST https://<node>/mcp` with and without the server running; check whether the client needs streamable-HTTP `GET`/SSE. Key files: `core/server-http/McpHttpServer.kt`, `app/.../service/McpServerService.kt`.
   *Done when:* the cause is named with evidence (audit log, logcat or curl), and either fixed in a PR with a test, or written up here as a client-side limit. Auth is not loosened.
4. **README rewrite** (noted 2026-12-01 17:09 Z in #91). It still calls `core:tunnel` a mock and omits several modules.
   *Done when:* the README matches `AGENTS.md` (modules, stack, MCP surface) and points to `AGENTS.md` for detail.
5. **Battery review item 4: tunnels turned on by non-owner connects** (found ≈2026-12-04 16:25 Z; **deferred by the owner**, do not start without asking). In `SecureRemoteApp.newClient`, `proxy = { t.start() ... }` persists the tunnel as enabled. Proposed: an `ensureRunning()` that does not persist, used by job/plugin/MCP connects, and stop a tunnel nobody enabled once its last user is gone.
   *Done when:* a job or MCP connect through a tunnel the owner left off brings it up only for that connect, and Settings still shows it off afterwards.

Done: #94 version scheme (merged 2026-12-07 14:48 Z); installed build confirmed on the phone (2026-12-07 ≈16:15 Z).

6. **Findings from the repo-wide review** (found 2026-12-09) — *done in #98 (owner asked 2026-12-09); needs a phone check after merge:*
   - Done: `scanKey` uses `SavedConnection.routes()`, the same order as `connectSaved` (test: `NetworkRoutesTest.aDirectOnlyHostIsTriedDirect`).
   - Done: every revocation (agent revoke, Disconnect, Rotate token, storage reset) goes through `SecureRemoteApp` and closes pooled MCP sessions.
   - Done: jobs and snippets write through `StoredList`, which refuses to overwrite an unreadable value; the screens toast "Not saved" (test: `StoredListTest`).
   - Done: `EncryptedConfigStore.put`/`remove` return false while the keystore is lost; `KeystoreRecoveryPrompt` reopens as "Change not saved".
   - Done: one redaction list, `SecretText` in `core:domain`; audit adds the long-run rule, tool output does not (it would hide git SHAs) (test: `SecretTextTest`).
   - Done: symlink stats capped at 32 per listing, the rest resolved on open (test: `SshIntegrationTest.listResolvesOnlySomeLinksAndIsDirResolvesTheRest`); one provider query per picked folder; jobs share a session per host; cross-host paste streams through a pipe; MCP auth hashes once and caches the agent list and static bearer.
   - *Phone checks on 1.0.489-c12b4cc* ([PP] = the Dispatcher can check over PocketPilot / the SecureRemote MCP tools; [Owner] = needs a tap). Results so far are from the Dispatcher, ≈2026-12-09 17:30 Z. **Tally (≈22:00 Z): checks 1, 2, 6, 7, 8, 9 passed; 3, 4, 5 pending.**
     1. **Passed.** Version [PP]: `app_list` shows `1.0.489-c12b4cc`.
     2. **Passed** (11:01 MST). Before: `ssh.forward_port` Proxmox 127.0.0.1:18022 → 127.0.0.1:22 accepted 3 of 3 connects (unused 18023 refused, as a control). The owner tapped Rotate token; at 11:01:08 MST 18022 refused 3 of 3, so the forward closed at once, and the Dispatcher's OAuth connector still answered `ssh.list_connections`. The optional agent-token variant (c) was not run. Steps used: The Dispatcher's claude.ai connector uses OAuth (Settings → Audit shows its entries as client "Claude"), so neither step below cuts it off.
        a. Dispatcher opens `ssh.forward_port` and confirms the 127.0.0.1 port listens.
        b. Owner: Settings → MCP server → Setup instructions → Show → Rotate token → confirm. *Expect:* the forward stops listening at once (before #98 it stayed up to 30 min); the Dispatcher's connection keeps working.
        c. Optional: Settings → MCP server → Agent tokens → name → Create, then Revoke that row. Same expectation. Revoking one agent token disables only that token; the session close ends every client's forwards because the pool is shared.
        - Do not use Disconnect Claude / Disconnect all: that revokes the OAuth grant and the connector must be paired again.
     3. Pending. Direct host key scan [Owner]: a new host with no route and no fallback shows the host-key prompt on first connect and connects.
     4. Pending. Snippets and jobs save [Owner]: add and delete one of each; they survive an app restart; no "Not saved" toast.
     5. Pending. Jobs share a session [PP]: two due jobs on one host both record results; the host's auth log shows one login per worker run.
     6. **Passed** (≈17:45 Z, Proxmox). Upload: phone `Download/sr-up-test` → `/tmp/sr-up`, 16 files, 3,000,006 bytes, 4 levels, combined sha256 identical. Save to phone: `/tmp/sr-down` → `Download/SecureRemote/sr-down`, 16 files, 3,600,003 bytes, combined sha256 identical. Folder upload is upload icon → Folder (tree picker); Files opens the multi-file picker.
        - UX finding (open, small): the folder picker for saving refuses the `Download` root ("Can't use this folder", an Android limit); the app should say to pick or create a subfolder.
        - UX finding (open, small): the selection bar's save action is labelled "Download", while the flow is "save to a phone folder"; consider "Save to phone".
     7. **Passed** (≈22:00 Z, on 1.0.503-f082cde; first run ≈17:36 Z failed, history below). Cross-host paste [Owner + PP]: `/tmp/sr-paste/big.bin` (157286400 bytes random, sha256 `ba8e98d6…d109`) copied on Proxmox (192.168.8.200) and pasted into `/tmp/sr-paste/` on NetAlertX (192.168.8.190, LXC, 2 GB RAM, tmpfs with 7.8 G free). Snackbar: `java.io.IOException: Pipe closed`; the "Paste" bar stayed; B's folder was left empty (cleanup worked). No app logcat (Samsung hides it). Test files are still in place for a retry.
        - What the message means: JSch wraps a stream error as `SftpException(e.toString())`, and "Pipe closed" is what the in-memory pipe (`PipedInputStream`) throws once the *other* end has closed. So one side of the copy stopped first and the other side's error was shown; the first failure was hidden. It does not reproduce against the in-process SSHD (20 MB, 150 MB, and a throttled destination all copy byte-exact), so the root cause is still open.
        - In #99: the copy moved to `SftpClient.stream` / `SftpClient.pipe` in `core:ssh`. It now reports the side that failed first and how far it got (`SftpStreamException`: "Copy failed writing the destination after N bytes: …" or "… reading the source …"), and names an upload that ended before the download did instead of "Pipe closed". Tests: `SftpPipeTest` (fake ends), `SshIntegrationTest.streamCopiesALargeFileBetweenTwoClients` and `streamReportsTheUploadsOwnError`.
        - Server side (Dispatcher, read-only): NetAlertX runs OpenSSH 10.0p2 with the stock `sftp-server`; logins from 192.168.8.1 (the router's NAT) at 10:35:50, 10:35:53, 10:36:12 and 10:36:27; Proxmox logins at 10:35:36 and 10:37:25. Neither host logged an error or a server-side disconnect around the failure, so the stop was probably on the phone's side.
        - Isolation (≈18:06 Z, 150 MiB random files, all on 1.0.489): (a) plain phone → NetAlertX upload failed with `java.io.IOException: inputstream is closed` after 23,264,477 bytes (≈3.5 s at ≈6.6 MB/s); (b) NetAlertX → Proxmox paste: "Pipe closed"; (c) Proxmox → Nextcloud paste: "Pipe closed". 3 MB folder transfers (check 6) work. No server logged an error; NetAlertX accepted a *new* login in the same second the upload stopped. Every login comes from 192.168.8.1 (the router), i.e. through the phone's tunnel route.
        - So the cause is not the paste pipe: the SSH session under any large SFTP transfer ends after a few seconds of sustained traffic, on the phone side, and "Pipe closed" / "inputstream is closed" are the follow-on errors. Prime suspect: the tunnel path (`TunnelProxy` over the Go WireGuard/Tailscale netstack) under sustained load. Not yet proven.
        - Diagnostics added in #99: `TunnelProxy` no longer turns a tunnel read error into a clean end of stream (it was hiding the cause); each SSH session records why JSch ended it (`SshClientManager.endReason`, from "leaving main loop due to …", or "the app closed it with the host's main session"); an SFTP call that fails because its session ended now says `SFTP session ended: <reason>`. Test: `SshIntegrationTest.aTransferCutOffBySessionLossSaysWhy`.
        - The `.part` left by (a) is the resumable upload file, by design (`SftpController.upload` keeps it so a retry resumes). It can be deleted, or a retry of the same file will resume from it.
        - Retry on 1.0.498 (≈19:16 Z): `SFTP session ended: Tunnel read failed: read tcp 100.123.47.122:44314: connection reset by peer` after 31,813,275 bytes (≈4.4 s, ≈7 MB/s; it resumed from the earlier `.part`). Route is **Tailscale**: 100.123.47.122 is the app's tsnet node; the peer is the GL.iNet MT-6000 subnet router (tailscale 1.92.5, kernel TUN, SNAT on, which is why sshd sees 192.168.8.1). No tailscaled, kernel or conntrack-table-full errors on the router at the failure times.
        - So a TCP RST reaches the phone through the tunnel. Leading hypothesis (not yet proven): the router's conntrack marks some packets of the fast upload as out-of-window (INVALID), they skip SNAT and reach the LAN host from 100.123.47.122, the host has no such connection and answers RST, and that RST matches the phone's connection. This fits "no error on any server". Test on the router during a failing upload: `cat /proc/sys/net/netfilter/nf_conntrack_tcp_be_liberal`; `conntrack -S` (invalid count before/after); `tcpdump -ni br-lan 'tcp[tcpflags] & tcp-rst != 0 and host 192.168.8.190'`. If confirmed, the usual fix is `net.netfilter.nf_conntrack_tcp_be_liberal=1` on the router (owner's decision; router change, not app). Other candidates: MSS/MTU between tsnet (1280) and the LAN path; an app-side retry that resumes the `.part`.
        - Counter test (≈19:20 Z, upload (a) failed again; it resumed the `.part` from 31.8 MB to 58,927,974 bytes): router `be_liberal=0`; `conntrack -S` invalid on cpu2 +492 in about 2 min, against a background drift of about +36/min; NetAlertX `/proc/net/snmp` OutRsts +29 and EstabResets +1 in the same window, InErrs 0. That supports the conntrack hypothesis (≈400 extra INVALID packets on the router, NetAlertX sending RSTs). There is no packet capture (no `tcpdump` on either box), so it is strong evidence, not proof. The router change (`net.netfilter.nf_conntrack_tcp_be_liberal=1`) is with the owner.
        - Note: a phone upload resumes from its `.part`, so retrying (a) makes progress each time.
        - **Confirmed** (≈19:22 Z): with `net.netfilter.nf_conntrack_tcp_be_liberal=1` set temporarily (not persisted) on the GL.iNet, upload (a) resumed the `.part` and completed: `up150.bin` 157,286,400 bytes, sha256 `4301349e…dcfa`, identical to the phone. NetAlertX OutRsts +0, EstabResets +0; router invalid still +240 but no RSTs followed. Cause: router conntrack (be_liberal=0) treats some fast-upload packets as INVALID, they skip SNAT, and the LAN host answers RST. Not an app bug. Pending: pastes (b) and (c) with the setting on; then the owner persists it in `/etc/sysctl.conf` (it is lost on reboot until then).
        - With be_liberal=1 (≈20:05 Z, 1.0.498): upload (a) **passed** again (sha256 match, 0 RSTs). Paste (b) NetAlertX → Proxmox **failed** three times, at 148.8, 113.4 and 88.8 MB of 157.3 MB; Proxmox OutRsts rose (+12, +31) and EstabResets +1 each time. Paste (c) Proxmox → Nextcloud **failed** at 142.6 MB; Nextcloud OutRsts +31, EstabResets +3. The router sent no RSTs itself (its OutRsts stayed at 406). A temporary FORWARD `-i tailscale0 ctstate INVALID DROP` rule matched 0 packets, so un-NATed packets from tailscale0 are not the path any more. The rule was removed. Conntrack invalid still rises during transfers.
        - So the router fix cured plain uploads, but pastes, which download from A and upload to B at the same time through the app's Tailscale netstack, still get reset much later (≈90–150 MB in) by an RST that the destination sends. The cause is open. Suspects: the tsnet/gVisor netstack while one leg stalls on the other, or Tailscale path changes. There is no packet capture.
        - Router fix made permanent (≈20:05 Z, owner approved): `net.netfilter.nf_conntrack_tcp_be_liberal=1` in `/etc/sysctl.d/99-conntrack-be-liberal.conf` on the GL.iNet MT-6000. It loads after `10/11-*.conf`, and the path is listed in `/etc/sysupgrade.conf` so firmware upgrades keep it. Live value is 1. This fixes check 7a, phone uploads over Tailscale. Pastes (b)/(c) are still open.
        - **Built in #100** (owner approved, ≈20:30 Z): auto-retry with resume, described below. Not yet on the phone. *Done when* paste (b)/(c) of the 150 MB file complete with matching `sha256sum`.
        - Design: auto-retry with resume. A paste checks how much the destination holds, then continues: download from that offset (`get` RESUME/skip) and upload with APPEND, up to N tries, then a final size check. Phone uploads and downloads would retry the same way from their `.part`. This makes large transfers succeed whatever the reset source. A `tcpdump` on a destination host during a paste would find the RST's trigger; it needs a package installed there (owner's call).
        - Retest on 1.0.503-f082cde (#100, ≈21:10 Z, Dispatcher): paste (b) NetAlertX → Proxmox **passed** after 3 retries (157,286,400 bytes, sha256 `ee478858…7a83` identical). Paste (c) Proxmox → Nextcloud **failed** at 107.3 of 150.0 MB on "try 5 of 5": `Copy failed writing the destination after 21730914 bytes … Tunnel read failed … connection reset by peer`, and the 107 MB partial on Nextcloud was deleted (`/tmp/sr-paste` empty), so a retry had to start over.
        - **Passed** (≈22:00 Z, Dispatcher, still on 1.0.503-f082cde, so the old 5-try logic): paste (c) Proxmox → Nextcloud completed on "try 2 of 5"; Nextcloud `big.bin` 157,286,400 bytes, sha256 `ba8e98d6…d109`, identical to the source. With (b) (`nx.bin` `ee478858…` identical) and (a), check 7 is done. Test files removed from Proxmox, NetAlertX, Nextcloud (`/tmp/sr-paste`) and the phone (`up150.bin`). Still to check on the phone once installed: the progress-based retries and Resume (#101, in 1.0.510) and the background-connect navigation crash fix (#102).
        - **Merged in #101** (owner request, ≈21:20 Z; not yet on the phone): `SftpClient.retrying` keeps going while each attempt adds bytes at the destination (`held` probe) and stops after `STALL_LIMIT` (3) dry attempts in a row with `TransferIncomplete` ("Stopped at X of Y after N tries: cause"). Backoff `SftpClient.backoffMs`: 1 s after progress, then 2, 4 … s, capped at 30 s. No total time cap (a transfer that keeps making progress always ends, since the file is finite). Partials are never deleted on failure: the paste destination file, the phone download's cache partial (and its empty target), the upload `.part`, and in folder transfers the current file's partial. Folder upload now also goes through a `.part` renamed when complete, and folder save writes each file to the picked folder only when complete, so neither leaves a truncated file under the real name. The snackbar's **Resume** restarts from the file that stopped (paste: same destination name, `streamResuming(resume = true)`; folders: files already complete are kept). Cancel asks first; only "Delete partial" removes it. `SftpStreamException` now says "after 20.7 MB of this try". `ssh.download` (MCP) is unchanged. Tests: `SftpRetryTest` (progress past any fixed count, 3-dry-attempt stop and message, stall reset, backoff cap), `SshIntegrationTest.aStreamCutOnEveryAttemptKeepsGoingWhileItMakesProgress` (12 MB cut every ≈1.5 MB, > 5 retries, byte-exact) and `aResumedStreamContinuesAPartialFromAnEarlierRun`. *Done when* paste (c) completes with matching `sha256sum` on the phone, and a Cancel → Stop, keep partial → Resume continues from the partial.
        - *Next:* with the #99 build, repeat (a) and send the snackbar text. Also run one large upload on home Wi-Fi with the host on its direct route (no tunnel): if that works and the tunnel route fails, the tunnel is the cause. *Done when* a 150 MB cross-host paste has a matching `sha256sum` and a cancel leaves no file.
     8. **Passed.** Symlinks past 32 [PP + Owner]: on the Proxmox host, `/tmp/lt` with 40 links to `/tmp/lt/t`. Files showed 32 links (`l9`–`l40`) and `t` as folders, `l1`–`l8` as links; tapping `l1` opened it as a folder (`hello.txt`), not the file sheet. Test folder removed.
     9. **Passed** (≈17:33 Z). Audit redaction [PP + Owner]: `ssh.exec` `echo passphrase=abc123` on Proxmox shows in Settings → Audit as `{"command":"[redacted 24 chars]","connection":"Proxmox"}`; every other `ssh.exec` entry is redacted the same way and `ssh.list_connections` has no args. The tool output came back as `passphrase=[REDACTED]` (`SecretText.scrub`).
     - Not checkable without wiping data: "Change not saved" when the keystore is lost. Logs for a failure: `adb logcat -s McpServerService SftpController JobWorker EncryptedConfigStore`.

7. **Emulator UI and flow tests in CI** (owner asked 2026-12-09 ≈20:19 Z, via the Dispatcher) — *built on branch `claude/emulator-ui-tests` (plan approved by the owner ≈20:40 Z); not yet run on CI, so the first CI runs are the real test.*
   - Second CI run (≈21:25 Z, `8c31225`): the app suite ran; 5 of 6 tests failed. Fixed in the next push:
     - **App bug** (would also hit the phone): closing the activity right after a navigation crashed with `State must be at least 'CREATED' to be moved to 'DESTROYED'` (NavBackStackEntry `terminal`). The Compose BOM pulls lifecycle 2.9.4, which rejects INITIALIZED → DESTROYED, and navigation-compose 2.8.1 predates that rule. Navigation upgraded to 2.9.8, and lifecycle-*-compose pinned to 2.9.4 to match.
     - Test bugs: a connect opens the Terminal tab, so `HostFlowTest` now goes back to Hosts before checking "Connected"; Settings is a `LazyColumn`, so tests reach items with `TestEnv.reveal` (scroll the list to the node); `usesCleartextTraffic="false"` also blocks `HttpURLConnection` in the test process, so MCP and toxiproxy calls use a raw-socket `TestEnv.rawHttp`.
     - Test hosts refused connections after a few tests ("closed by foreign host", "no host key"): OpenSSH 9.8+ `PerSourcePenalties` penalises the single Docker gateway address because the app's key scans disconnect before auth. `test-hosts.sh` turns it off on both hosts. On failure the job now also keeps `host-*.log` (docker logs).
   - Third CI run (≈21:43 Z, `4fc8fd5`): transfer and MCP tests **passed**; the test hosts held up (PerSourcePenalties fix worked). Still failing, fixed in the next push:
     - The navigation crash was still there with navigation 2.9.8. Real cause: a connect that finishes after the activity has stopped (test teardown; on the phone: tap Connect, press Home) calls `onOpenShell()`, which navigates with no frames running. The `terminal` entry stays INITIALIZED, and destroying the activity later crashes Navigation. `SecrmNavHost` now runs screen-callback navigation through `go()`: `lifecycle.withStarted { … }` in the host's coroutine scope, so it waits until the screen is started and is dropped when the host leaves the composition. Tab-bar taps still navigate directly.
     - Test helpers: `TestEnv.clickText` (falls back to the unmerged tree for text inside buttons), `reveal` for the jobs and snippet forms (lazy lists), and `dumpOnFailure`, which logs the semantics tree (tag `SEMANTICS`) when a test fails.
   - Fourth CI run (≈22:04 Z, `b23daa1`): no crash any more; MCP and upload/download pass. The rest were test problems, found with the semantics dumps: the store was cleared in `@Before`, after the activity had loaded the old hosts (now `TestEnv.cleanStoreRule()`, ordered before the compose rule); `recreate()` restores the Jobs screen (`openJobs` checks first); the Terminal toolbar with Snippets is hidden while the keyboard is up (`TestEnv.hideKeyboard`); and `TestEnv.waitFor` reported any exception from its condition as a timeout after a few seconds (the paste test's SFTP size probe). It now keeps polling until the deadline and reports the last error.
   - Owner request (≈21:25 Z): dependencies resolve from Google's Maven Central mirror first (`settings.gradle.kts`), with Maven Central as fallback. A #102 build had failed on HTTP 429 (Too Many Requests) from `repo.maven.apache.org`.
   - First CI run (≈21:10 Z, PR #102): the library tests ran, but `EncryptedConfigStoreTest.valuesAndKeyNamesAreNotStoredInPlaintext` failed with "prefs file should exist". The store writes with `apply()` (asynchronous) and the test read the file at once, so this was a race in the test, not a store bug. The test now waits up to 5 s for the write. The app suite never started: download-artifact drops the common path prefix, so the APKs were in `test-apks/debug/` and `test-apks/androidTest/debug/`. `emulator-tests.sh` now looks them up by name.
   - The app ships `arm64-v8a` only and CI's emulator is x86_64. First try the arm64 APK under the API 34 image's ARM translation. If the Go runtime or libvterm misbehaves there, add an x86_64 ABI only under a CI flag (`-Pemulator`); the phone APK stays arm64-only.
   - Test hosts: two OpenSSH containers on the runner (A `10.0.2.2:2222`, B `:2223` from the emulator), with `toxiproxy` in front of one so a test can cut a transfer part way and check the resume. Tailscale/WireGuard paths are not covered (they need a tailnet); see "On-device tests (PocketPilot)".
   - New `app/src/androidTest` (Compose UI tests, `testTag`s on the key controls):
     - host add/edit, host-key prompt, trust, connected; a rename persists and jobs follow it;
     - Files: list, upload/download through a test content provider (the system picker is not driven), paste A → B with a forced cut and resume, byte-exact check;
     - snippets and jobs persist across activity recreate;
     - MCP: start the server, call `127.0.0.1:7823` with the local token, `ssh.forward_port`, Rotate token closes it, revoke an agent; Audit shows the entries with commands redacted.
   - CI: `build` also assembles the debug app and test APKs and uploads them; `instrumented` `needs: build`, installs them, and runs everything on one API 34 x86_64 AVD (cached, with a snapshot). It keeps the free-disk step and `disk-size: 4G`, runs on every push and PR, and retries the whole suite once. Expect about +10–15 min.
   - Risks to check first: Go under ARM translation; whether Keystore-bound keys need a screen lock or biometric on the emulator; emulator flakiness.
   - Built: `app/src/androidTest/kotlin/com/secrm/` `TestEnv` (hosts, toxiproxy, helpers), `HostFlowTest`, `PersistenceTest`, `TransferFlowTest`, `McpFlowTest`; `.github/scripts/test-hosts.sh` (linuxserver/openssh-server ×2 with the ssh-tunnel mod, toxiproxy 2.9.0) and `.github/scripts/emulator-tests.sh`; `-Psecrm.emulator=true` adds x86_64 to the Go library, libvterm and the debug APK (the phone build stays arm64-only, checked).
   - *Done when* the suite runs green on CI for two consecutive pushes and covers the five areas above.

### On-device tests (PocketPilot)

For what the emulator cannot cover: the real Tailscale and router path, real hosts, and Samsung behaviour. Run these over the PocketPilot connector (screen snapshot/tap, app launch, `adb.query`, `adb.logs`, Termux, files) on the owner's SM-S918W. **Run only when the owner says they are free, never while driving**, because the runs take over the screen. Record each result with the date and the app version (Settings → About).

1. **Version.** `adb.query` `cmd package list packages --show-versioncode com.secrm`. *Expect* the versionCode of the latest `main` run; Settings → About shows `1.0.<run>-<sha>`.
2. **Tailscale up.** Open the app → Settings → Private network. *Expect* Tailscale "Up" with node `secureremote-sm-s918w`.
3. **Connect over Tailscale.** Hosts → tap NetAlertX. *Expect* the terminal prompt within 10 s; no host-key dialog (the key is pinned).
4. **Large upload over Tailscale** (router `be_liberal=1`). Files → NetAlertX `/tmp/sr-paste` → upload a 150 MiB file. *Expect* it completes; `sha256sum` via `ssh.exec` matches the phone file; NetAlertX `/proc/net/snmp` OutRsts unchanged.
5. **Paste with resume.** Copy `/tmp/sr-paste/big.bin` on Proxmox → paste into NetAlertX `/tmp/sr-paste`, then Proxmox → Nextcloud. *Expect* each completes (the label may show "resuming, try N of 5"); `sha256sum` matches the source.
6. **Cancel leaves nothing.** Start the same paste and tap Cancel half way. *Expect* "Transfer cancelled"; no file left on the destination.
7. **Revoke closes forwards.** The Dispatcher opens `ssh.forward_port` Proxmox → 127.0.0.1:22 and checks it listens; the owner taps Settings → MCP server → Setup instructions → Show → Rotate token. *Expect* the port refuses at once and the OAuth connector still answers `ssh.list_connections`.
8. **Audit redaction.** `ssh.exec` `echo passphrase=abc123` → Settings → Audit. *Expect* `"command":"[redacted N chars]"`; the tool output shows `passphrase=[REDACTED]`.
9. **Start on boot** (if enabled). Follow AGENTS.md "Start on boot" steps 1–3 and 7. *Expect* the MCP notification after reboot without opening the app; the local `GET /mcp` gives 405.
10. **Samsung background limits.** `adb.query` `dumpsys deviceidle whitelist | grep secrm` and Settings → Battery → Background usage limits. *Expect* the app is unrestricted and not in Sleeping apps.
11. **Logs on failure.** `adb.logs` for `McpServerService`, `SftpController`, `JobWorker`, `EncryptedConfigStore`. Samsung may hide app logs; the in-app error text (`SFTP session ended: …`) is the fallback.

### Open questions and decisions waiting on the owner

- Item 5 above: go ahead with the tunnel change, or keep deferring?
- Item 3 above: if the connector needs streamable HTTP (`GET` + SSE), should the server add it? That is a protocol change beyond `2024-11-05`.
- Should the latest-release APK keep being replaced by docs-only commits on `main`? Today every push to `main` republishes, which bumps the version without app changes. A paths filter on the workflow would stop that.

### Build and test

- Toolchain: JDK 17, Gradle 9.7.1 via `./gradlew` (wrapper, checksum-pinned; the system `gradle` on build images may be older and cannot run AGP 9.3.2), Android SDK platform 37 and build-tools 37, NDK, Go (version in `core/gonet/go/go.mod`) and `gomobile` (because `:core:tunnel` depends on `:core:gonet`). Put `sdk.dir` in `local.properties`, which is gitignored.
- Go: `cd core/gonet/go && go vet ./... && go test ./...`
- JVM unit tests: `./gradlew testDebugUnitTest`. This includes the SSH/SFTP integration tests against in-process Apache SSHD, and the app tests for prefs, boot start, idle watch and the progress gate.
- Debug APK: `./gradlew :app:assembleDebug`. The signed release is built only by CI on `main`.
- Instrumented tests (`EncryptedConfigStoreTest`, `TerminalThroughputTest`) run in CI on an API 34 emulator.
- CI (`.github/workflows/build.yml`): every push and PR runs Go vet/test, unit tests, a debug APK and the emulator tests. A push to `main` builds the signed release instead and the `publish` job uploads it as `SecureRemote.apk` to the `latest` release.
- Release flow used so far: branch, PR, wait for `build` and `instrumented` to pass, squash-merge, wait for `publish` on `main`, then send the owner the APK (or the release link). Read the APK's `versionName` before sending it, because a later push to `main` replaces the release.

### Conventions and approval rules

- Pushes to `main`, PRs, merges and branch or release deletes need the owner's confirmation in the session doing the work. Approvals relayed from another session or agent don't count; ask the owner directly.
- Commits and PR titles are short, plain and accurate (see `AGENTS.md` Conventions). Keep personal details out of commits.
- Update `AGENTS.md` and this file in the same change as the work.
- Never weaken the security rules in `AGENTS.md` (encrypted store, `FLAG_SECURE`, redaction, per-host MCP opt-in, host-key pinning) to make something work.
