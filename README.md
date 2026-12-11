# backlog-agent

A small personal Android and iOS app (Kotlin Multiplatform + Compose Multiplatform) to see and create
tasks across several task repositories, plus a **hub**: a small server that runs on a computer you own
and lets the phone (and a Claude Code session on that computer) share tasks, alarms, reports and mail.

The hub is a plain JVM program. It runs on any machine with a JDK (macOS, Linux or Windows); it has been
used on macOS so far. In code and in the app it is still called "Mac" (`macServer`, the Mac tab), after
the first machine it ran on.

| Tab | Where the tasks live | How the phone reaches them |
|---|---|---|
| Jira | Jira Cloud | REST v3 directly from the phone (basic auth with an API token) |
| Mac (hub) | SQLite on the hub's computer | The hub over HTTP, bearer token |
| Celular | SQLite on the phone | Local, seeded on first run |

For each task you can see its status and move it to another status (Jira uses the issue's
workflow transitions; the local databases use Por hacer / En curso / Hecho). Finished tasks have
their own view. Tasks can be deleted from any source after an explicit confirmation (in Jira this
deletes the issue for the whole team).

Through the hub, a Claude Code session on the same computer can post progress reports, schedule
alarms that ring on the phone, and run routines. See [docs/REMOTE-CONTROL.md](docs/REMOTE-CONTROL.md).

## Connecting the phone to the hub

- **Local network (default).** The phone finds the hub on its own Wi-Fi: it probes its /24 for a
  hub that accepts its token and remembers the address. Settings only ask for the phone token.
- **Away from home (optional).** The hub can open a Cloudflare quick tunnel (`HUB_TUNNEL=on`, no
  Cloudflare account needed). It writes a pairing link (tunnel address plus a second key) to an
  owner-only file; paste it in the app under Ajustes, Fuera de casa. The phone keeps using the local
  network when it can and switches to the tunnel when it cannot. The tunnel address changes whenever
  the tunnel restarts; pair again with the new link.

## Modules

- `core`: KMP (Android, iOS, JVM). Models, `TaskSource` interface, SQLDelight schema, audit log, Jira and hub clients.
- `shared`: Compose Multiplatform UI (Android + iOS) and app wiring.
- `androidApp`: Android host.
- `iosApp`: Xcode project, iOS host (needs Xcode on macOS).
- `macServer`: JVM. The hub: serves its SQLite database and the shared features over HTTP.

Technical decisions (architecture, why Swift is only the iOS host shell, alternatives considered): see [tech.md](tech.md).

## Audit

The phone and the hub each have an append-only `audit` table. Every action is recorded: reads,
creates, status changes, failed calls, failed logins (and failed tunnel keys), and settings changes
(field names only, never values). The phone records the actions it performs on all sources, Jira
included; the hub records what it does. `GET /v1/audit` on the hub returns the latest entries. On the
phone, hold the settings (gear) icon for 5 seconds to open the local audit log; opening it is
recorded too. Audit entries cannot be deleted.

## Setup

1. `cp .env.example .env` and fill it in. `.env` is gitignored.
2. Requirements: JDK 17+ and the Android SDK (`ANDROID_HOME` or `local.properties` with `sdk.dir=`).
   Xcode for iOS.

### Run the hub

```sh
./gradlew :macServer:run
```

It listens on `0.0.0.0:$MAC_SERVER_PORT` (default 8790) and stores its data in
`~/.local/share/backlog-agent/`. `GET /health` is open; everything else needs
`Authorization: Bearer <token>`. With `HUB_TUNNEL=on` (and `cloudflared` on the `PATH`) it also
serves the tunnel on a loopback-only port (`HUB_TUNNEL_PORT`, default the next port), where every call
also needs the remote key.

To keep it running after you close the terminal, run the installed distribution
(`./gradlew :macServer:installDist`) under your system's service manager (launchd on macOS,
systemd on Linux, a scheduled task or service on Windows).

### Tests

```sh
./gradlew :core:jvmTest :macServer:test   # core logic, hub: auth, tunnel gate, CRUD, audit
./gradlew :core:jvmTest -PjiraLive        # optional, read-only check against your real Jira (.env)
```

### Build and install the app

```sh
./gradlew :androidApp:installDebug     # phone connected with USB or wireless debugging
./gradlew :androidApp:assembleRelease  # optimized build (R8); much smoother than debug
```

iOS: open `iosApp/iosApp.xcodeproj` in Xcode and run, or build for the simulator with
`xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -sdk iphonesimulator`.
iOS starts with empty settings; fill them in the app.

Android debug builds prefill Settings from `.env`. Release builds ship with empty settings; fill them in
the app (gear icon). Settings live in app-private storage on the phone.

## Security notes

- No secret is committed. Debug APKs contain the values from your `.env`: do not share them.
- On the local network the hub uses cleartext HTTP with a bearer token.
- Through the tunnel, traffic is HTTPS to Cloudflare, and the hub asks for the remote key besides the
  token; an address that keeps failing is locked out for a while. The pairing link carries that key:
  share it only with your own devices.
