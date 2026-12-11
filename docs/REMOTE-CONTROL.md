# Plan: remote control of Claude Code from the phone

Status: **plan only, not built.** v0.1 ships the three task repositories (Jira, Mac, phone).
This document describes the next step: moving a task forward from the phone by driving
a Claude Code session that runs on the Mac.

## Why the Mac

The Mac is the machine that holds the Claude Code login, the repositories and the
secrets. The phone app stays a pure client. Everything that executes code runs on the
Mac, behind the same `macServer` that already serves the Mac task database.

## Pieces

```
phone (androidApp)  --HTTPS/Tailscale-->  macServer (Ktor, this repo)
                                            |-- /tasks           (exists: Mac SQLite)
                                            |-- /sessions        (new: start/list/stop)
                                            |-- /sessions/{id}/events (new: SSE stream)
                                            |-- /awake           (new: keep-awake mode)
                                            '-- spawns `claude` or `claudep` in a repo dir
```

### 1. Session runner

- `POST /sessions` with `{ cli: "claude" | "claudep", repo: "<allowed repo key>", prompt, taskRef? }`.
  `taskRef` is a Jira key (`SCRUM-123`), a Mac task id or a phone task id; the server
  builds the first prompt from the task (title, description, acceptance criteria).
- The server runs the CLI headless in print/stream mode, for example
  `claude -p --output-format stream-json --verbose "<prompt>"` with the working directory set to the repo.
  `claudep` is the same CLI with an isolated config dir (`~/.claude-p`); the runner only
  changes the binary name, so both work without special cases.
- Follow-up messages reuse the session with `--resume <session_id>` (the id comes in the
  first `system/init` event of the stream).
- Each line of `stream-json` is stored (SQLite table `session_event`) and fanned out to the
  phone over SSE (`GET /sessions/{id}/events`). The phone renders assistant text, tool calls
  and the final result.
- Repos are an allowlist in `.env` (`REMOTE_REPOS=scribe=/Users/.../scribe,...`). The phone
  sends a key, never a path.
- Permissions: start with the CLI's default permission mode, so anything that needs approval
  stops the run. A later iteration can surface permission prompts on the phone and answer them.

### 2. Keep-awake mode ("caffeinate")

- `POST /awake {on: true, minutes?: N}` starts `caffeinate -dimsu -w <server pid>` (or with
  `-t <seconds>` when a duration is given) and stores the child pid.
- `POST /awake {on: false}` kills that child. `GET /awake` reports state and remaining time.
- While a session is running, the server holds its own `caffeinate -i -w <cli pid>` so
  the Mac does not sleep mid-run even if keep-awake mode is off.
- The phone shows a toggle in the Mac tab header. The mode only exists while macServer runs, so
  macServer itself should run as a LaunchAgent (`~/Library/LaunchAgents/dev.ossavemu.backlog.plist`,
  `KeepAlive=true`) so it survives reboots and logouts of the terminal.
- Lid closed: `caffeinate` does not prevent clamshell sleep on battery. Either keep power +
  external display, or use `sudo pmset -a disablesleep 1` manually (documented, never run by the app).

### 3. Network

- Today: LAN only (`http://<mac-ip>:8790`) with a bearer token, cleartext allowed in the manifest.
- Next: Tailscale on Mac and phone, macServer bound to the tailnet interface only, and
  `tailscale serve` for HTTPS. Then remove `usesCleartextTraffic` from the manifest.
- The bearer token stays mandatory even on the tailnet.

### 4. Phone UI

- Task detail gets "Trabajar con Claude" (pick `claude` / `claudep`, repo, optional extra prompt).
- A "Sesiones" tab lists running and finished sessions, with a live event view and a text box to
  send follow-ups.
- Notifications: session finished, session waiting for permission, task status changed
  (Jira polling with WorkManager, minimum interval 15 minutes).

## Order of work

1. LaunchAgent for macServer + `/awake` endpoints + toggle in the app.
2. `/sessions` runner with `stream-json` storage, SSE, and the "Sesiones" tab (read-only).
3. Follow-ups with `--resume`, start-from-task prompts.
4. Tailscale + HTTPS, remove cleartext.
5. Permission prompts on the phone.

## Done criteria per step

Every step ships with an executable check: a test against macServer (Ktor `testApplication`)
and a run on the real phone, with the evidence in the PR.
