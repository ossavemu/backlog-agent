---
name: backlog-hub
description: Work on the user's personal backlog through the backlog-agent hub on this Mac (Jira, Mac and phone task sources) report progress so it reaches their phone as a notification, and schedule alarms that make the phone ring. Use when a message pastes a task from the Backlog app ("Trabaja en esta tarea de mi backlog"), mentions the hub, backlog-agent, /v1/reports, asks to be reminded or alerted on the phone ("avísame", "recuérdame", "timbre", alarm), or asks to create, move or review tasks in jira, mac or phone sources.
---

# backlog-hub

The hub is a small HTTP API that runs on the user's computer (https://github.com/ossavemu/backlog-agent,
module `macServer`). It fronts three task sources and keeps a feed of progress reports that the Backlog
app on the user's phone polls and turns into notifications. Everything you do through it is audited under
the caller name `agent`.

## Connect

Two optional environment variables override the defaults:

| Variable | Default |
|---|---|
| `BACKLOG_HUB_URL` | `http://127.0.0.1:8790` |
| `BACKLOG_AGENT_TOKEN_FILE` | `~/.local/share/backlog-agent/agent-token` |

```bash
HUB="${BACKLOG_HUB_URL:-http://127.0.0.1:8790}"
TOKEN="$(cat "${BACKLOG_AGENT_TOKEN_FILE:-$HOME/.local/share/backlog-agent/agent-token}")"   # never print it
curl -s "$HUB/health"                                                     # "ok"
curl -s -H "Authorization: Bearer $TOKEN" "$HUB/v1/sources"
```

Shell variables do not survive between tool calls: set `HUB` and `TOKEN` in the same command that uses them.

## When the hub is not running

If `/health` does not answer, or the token file does not exist, the hub is not set up on this machine.
Tell the user, and offer these steps; run them only after the user says yes:

```bash
git clone https://github.com/ossavemu/backlog-agent && cd backlog-agent
cp .env.example .env            # the user fills in Jira and MAC_SERVER_TOKEN; never read or print .env
MAC_SERVER_PORT=8790 ./gradlew :macServer:run   # JDK 21; creates the agent token file on first start
```

## Sources

| Path key | What it is | Statuses |
|---|---|---|
| `jira` | Team Jira Cloud project (everyone sees changes) | depend on the workflow: read `/statuses` first |
| `mac` | SQLite on this Mac | Por hacer, En curso, Finalizado |
| `phone` | SQLite on the phone; your writes queue in the hub and apply when the phone syncs | Por hacer, En curso, Finalizado |

## Endpoints (all need `Authorization: Bearer $TOKEN`)

```
GET    /v1/sources
GET    /v1/sources/{source}/tasks
POST   /v1/sources/{source}/tasks                 {"title": "...", "description": "..."}
GET    /v1/sources/{source}/tasks/{id}/statuses
POST   /v1/sources/{source}/tasks/{id}/status     {"status": "En curso"}
DELETE /v1/sources/{source}/tasks/{id}
GET    /v1/phone/status
GET    /v1/refs/{tag}                             resolve a tag such as [jira:k2x7] to its task
GET    /v1/audit?limit=50
GET    /v1/reports?after=0&limit=50
POST   /v1/reports                                see below
POST   /v1/session/heartbeat                      the watcher says the session is alive
GET    /v1/routines?deleted=true                  routines (crons) this session must run
POST   /v1/routines/{id}/sync                     {"version": 3, "cronId": "..."}
POST   /v1/routines/{id}/runs                     {"ok": true, "summary": "..."}
POST   /v1/sources/{source}/tasks/{id}/attachments  raw image body, see "Photos" below
DELETE /v1/sources/{source}/tasks/{id}/attachments/{attachmentId}
GET    /v1/sources/{source}/attachments/{attachmentId}[?thumb=true]   an image's bytes (mac, phone, jira)
POST   /v1/images/compile                         raw image in, compiled image out (base64 JSON)
GET    /v1/alarms                                 the phone's alarm queue, soonest first
POST   /v1/alarms                                 see "Alarms" below
DELETE /v1/alarms/{id}                            remove one alarm
DELETE /v1/alarms                                 empty the queue (ask first)
POST   /v1/remote/offer                           offer to connect the phone away from home (see below)
```

## Tag protocol

Every task has a tag `[scheme:code]`: scheme is `cel` (phone), `jira`, `mac` or `otherpc` (reserved for a
second computer); code is 4 lowercase letters or digits. Prompts copied from the app carry it. When you
only have the tag, `GET /v1/refs/{tag}` returns the task (404 unknown, 409 when two tasks share the code:
then use the id).

- Start every report title about a task with its tag: `[jira:k2x7] Tests en verde`.
- Put the tag in commit and PR titles for that task.
- The app paints tags in their source's color and shows on each task Claude's latest state (working,
  question, blocked, done), taken from the newest report that carries the tag.

The code is derived, never stored: FNV-1a (32-bit) over the UTF-8 of `scheme:id`, modulo 36^4, in base 36,
left-padded with `0` to 4 characters. Use the tag the app gives you rather than computing it.

## Report progress

Every report reaches the user's phone within seconds while the app is open, and within 15 minutes when it is
closed, as a notification. Send one at each milestone the user would want to know about, not for every command.

```bash
HUB="${BACKLOG_HUB_URL:-http://127.0.0.1:8790}"
TOKEN="$(cat "${BACKLOG_AGENT_TOKEN_FILE:-$HOME/.local/share/backlog-agent/agent-token}")"
jq -n --arg kind PROGRESS --arg title "[jira:k2x7] Plan listo" --arg body "3 pasos: ..." \
      --arg source jira --arg taskId SCRUM-12 '$ARGS.named' |
  curl -s -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' --data-binary @- "$HUB/v1/reports"
```

| kind | When |
|---|---|
| `PROGRESS` | a step is done (plan ready, PR opened, tests green) |
| `QUESTION` | you need a decision from the user; say exactly what you need |
| `BLOCKED` | you cannot continue; say why and what would unblock you |
| `DONE` | the task is finished; include the evidence (test output, PR link, commit) |

Build the JSON with `jq` (as above) so quotes and newlines in the text never break it. Omit `source` and
`taskId` when the report is not about one task. Title: up to 200 characters, plain and specific. Body: optional, up to 8000 characters. Pass `source` and
`taskId` whenever the report is about one task, so the app can link it. The answer is the stored report
(HTTP 201); a 400 says what was wrong with the input.

## Routines: the session's crons, driven from the phone

The user creates, pauses and deletes routines in the app. This session runs them with its own cron
tools (`CronCreate` / `CronDelete`; `/loop` when those are not available). The hub keeps the list and a
`version` per routine; the session acknowledges each version it applied.

### Start of every session

Crons from an earlier session are gone, so apply everything again:

1. `POST /v1/session/heartbeat`.
2. `GET /v1/routines?deleted=true`. For each routine: if `enabled` and not `deleted`, create a cron with its
   `schedule` (five fields, the Mac's local time) whose prompt is: "Routine <id>: <prompt>. When done, post
   the run to /v1/routines/<id>/runs." Then `POST /v1/routines/{id}/sync` with its `version` and the new
   `cronId` (omit `cronId` when you created none).
3. Create the watcher: a cron every 5 minutes (`*/5 * * * *`) with the prompt "backlog-hub watcher: sync
   routines".

### Each watcher run

1. `POST /v1/session/heartbeat`.
2. `GET /v1/routines?deleted=true`. Only routines with `version > syncedVersion` need work:
   - delete the old cron (`cronId`) if there is one; ignore "not found";
   - if `enabled` and not `deleted`, create the new cron;
   - `POST /sync` with that `version` and the new `cronId`.
3. Say nothing to the user when nothing changed. Report only failures (`BLOCKED`).

### Each routine run

Do what the routine says, then post the run. This is what reaches the phone:

```bash
jq -n --argjson ok true --arg summary "3 tareas sin moverse: ..." '$ARGS.named' |
  curl -s -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
       --data-binary @- "$HUB/v1/routines/$ID/runs"
```

Use `"ok": false` with the reason when the run could not finish. Routine runs follow the same rules as any
other work: no Jira create or delete, and no delete anywhere, without the user's "sí".

## Photos

Tasks in `mac` and `jira` take photos (phone tasks take them from the app). The hub compiles every
upload before storing it: EXIF rotation applied and metadata (GPS included) removed, longest side at
most 2560 px, JPEG quality 92 for photos, lossless PNG for screenshots and transparency, plus a 480 px
thumbnail. Send the file as the raw body with its type and name:

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: image/png" \
  -H "X-Filename: captura.png" --data-binary @captura.png \
  "$HUB/v1/sources/mac/tasks/$ID/attachments"
```

Tasks list their photos in `attachments` (`db:mac/<id>` addresses for the Mac; Jira keeps its own
URLs). Up to 25 MB per upload; JPEG, PNG, WebP, GIF and BMP are read. Never attach screenshots that
show tokens, passwords or patient data.

### Looking at a task's images

When a task has images, look at them before proposing a plan: they often carry the bug or the design.
Every source serves them the same way, by attachment `id` (from the task's `attachments`):

```bash
HUB="${BACKLOG_HUB_URL:-http://127.0.0.1:8790}"
TOKEN="$(cat "${BACKLOG_AGENT_TOKEN_FILE:-$HOME/.local/share/backlog-agent/agent-token}")"
mkdir -p /tmp/backlog-images
curl -sf -H "Authorization: Bearer $TOKEN" -o /tmp/backlog-images/$AID-$NAME \
  "$HUB/v1/sources/$SOURCE/attachments/$AID"
```

Then open the file with the Read tool, which shows images. `jira` goes through the hub's Jira
credentials (never fetch Jira URLs yourself). `phone` photos reach the hub when the phone syncs; a
400 saying the photo has not arrived means the user must open the app once. Delete the folder when done.

## Alarms: make the phone ring

An alarm is a notification the phone fires by itself, ringing with the alarm sound for 5 seconds, even with
the app closed and this Mac asleep. Schedule one when the user asks ("avísame en 5 segundos", "recuérdame
cada lunes...") or, if they asked to be told, when you finish a long task. Give exactly one of `inSeconds`,
`at` (epoch millis) or `schedule` (five-field cron in this Mac's local time, recurring):

```bash
HUB="${BACKLOG_HUB_URL:-http://127.0.0.1:8790}"
TOKEN="$(cat "${BACKLOG_AGENT_TOKEN_FILE:-$HOME/.local/share/backlog-agent/agent-token}")"
jq -n --arg title "[jira:k2x7] Terminé: PR abierta" --arg body "Tests en verde." \
  '{title: $title, body: $body, inSeconds: 5, ring: true}' |
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d @- "$HUB/v1/alarms"
# weekly: '{title: "Actualiza dependencias", schedule: "0 9 * * 1", ring: true}'
```

The answer carries `upcoming`, the next moments it fires: tell the user the first one. Title at most 120
characters, body at most 1000. `"ring": false` gives a notification without the 5-second ring. A one-shot
alarm leaves the queue once it rings; a recurring one stays until deleted. The phone usually gets a new
alarm within a second; if it is offline it rings late (up to 10 minutes) or not at all. Use alarms for what
must interrupt the user, and reports for progress.

## Connect the phone away from home

When the hub runs with its Cloudflare tunnel (`HUB_TUNNEL=on`) and the user asks to connect the phone
away from home ("conecta el celular", "empareja el túnel"), offer it; nothing has to be copied:

```bash
curl -s -o /dev/null -w '%{http_code}\n' -X POST -H "Authorization: Bearer $TOKEN" "$HUB/v1/remote/offer"
```

`204`: the phone shows "Conectar fuera de casa" (a notification, or a question if the app is open) and,
when the user accepts, takes the tunnel's address and key from the hub over the home Wi-Fi. The phone must
be on the same Wi-Fi to receive it. `409`: the tunnel is off. Never read or print the key yourself; once
paired, the phone follows the tunnel's new address on its own whenever it is home.

## Working a task pasted from the app

1. Read it again from the hub and confirm it has not changed.
2. Propose a short plan and wait for the user's "sí" before changing code or the task.
3. Move it to the in-progress status, then send a `PROGRESS` report.
4. Send `QUESTION` or `BLOCKED` instead of guessing.
5. Finish with a `DONE` report plus evidence. Do not move it to done until the user confirms.

## Rules

- Before creating, list the source and avoid duplicates.
- Before any create or delete in Jira, and before any delete anywhere, show exactly what you will do and
  wait for "sí".
- Ticket titles are verb + object. Descriptions carry the user story ("Como ..., quiero ..., para ...")
  and 2 to 5 verifiable acceptance criteria.
- Use only the API. Do not open the SQLite files or read other secrets.
- Never put the token, or any patient data, in a task, a report or the chat.
