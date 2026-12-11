# backlog-agent

A small personal Android and iOS app (Kotlin Multiplatform + Compose Multiplatform) to see and create tasks in
three task repositories:

| Tab | Where the tasks live | How the phone reaches them |
|---|---|---|
| Jira | Jira Cloud | REST v3 directly from the phone (basic auth with an API token) |
| Mac | SQLite on your Mac | `macServer` (Ktor) on the LAN, bearer token |
| Celular | SQLite on the phone | Local, seeded on first run |

For each task you can see its status and move it to another status (Jira uses the issue's
workflow transitions; the local databases use Por hacer / En curso / Hecho).
Tasks can be deleted from any source after an explicit confirmation (in Jira this deletes the
issue for the whole team).

Next step, planned: drive Claude Code on the Mac from the phone. See
[docs/REMOTE-CONTROL.md](docs/REMOTE-CONTROL.md).

## Modules

- `core`: KMP (Android, iOS, JVM). Models, `TaskSource` interface, SQLDelight schema, audit log, Jira and Mac clients.
- `shared`: Compose Multiplatform UI (Android + iOS) and app wiring.
- `androidApp`: Android host.
- `iosApp`: Xcode project, iOS host (needs Xcode).
- `macServer`: JVM. Serves the Mac SQLite database over HTTP.

## Audit

Both databases (phone and Mac) have an append-only `audit` table. Every action is recorded:
reads, creates, status changes, failed calls, failed Mac logins, and settings changes (field
names only, never values). The phone records the actions it performs on all three sources,
Jira included; the Mac records what its server does. `GET /audit` on the Mac server returns
the latest entries. On the phone, hold the settings (gear) icon for 5 seconds to open
the local audit log; opening it is recorded too. Audit entries cannot be deleted.

## Setup

1. `cp .env.example .env` and fill it in. `.env` is gitignored.
2. Requirements: JDK 17+ and the Android SDK (`ANDROID_HOME` or `local.properties` with `sdk.dir=`).

### Run the Mac server

```sh
./gradlew :macServer:run
```

It listens on `0.0.0.0:$MAC_SERVER_PORT` (default 8790) and stores tasks in
`~/.local/share/backlog-agent/mac-tasks.db`. `GET /health` is open; everything else needs
`Authorization: Bearer $MAC_SERVER_TOKEN`.

### Tests

```sh
./gradlew :macServer:test            # Mac server: auth, CRUD, audit
./gradlew :core:jvmTest -PjiraLive   # optional, read-only check against your real Jira (.env)
```

### Build and install the app

```sh
./gradlew :androidApp:installDebug   # phone connected with USB debugging
```

iOS: open `iosApp/iosApp.xcodeproj` in Xcode and run, or build for the simulator with
`xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -sdk iphonesimulator`.
iOS starts with empty settings; fill them in the app.

Android debug builds prefill Settings from `.env`. Release builds ship with empty settings; fill them in
the app (gear icon). Settings live in app-private storage on the phone.

## Security notes

- No secret is committed. Debug APKs contain the values from your `.env`: do not share them.
- The Mac server uses cleartext HTTP on the LAN for now; Tailscale + HTTPS is in the plan.
