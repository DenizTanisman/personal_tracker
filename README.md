# Tracker

A personal tracking app that works offline: a money ledger, notes with links
between them, and a daily plan. One user, one phone, no network access.

## Architecture

**The event log is the single source of truth.** Every write is appended to a
per-device JSONL file with a ULID (`files/log/events-*.jsonl`) and is never
modified. The Room/SQLCipher database is only a **projection**: deleting the
file and refolding the log reaches the same state, and when the schema changes
the answer is a rebuild, not a migration.

This has two consequences, and both show up in the code:

- **A correction is not a deletion.** A wrong entry is fixed with a reversing
  entry; history stays as it was.
- **Every handler must be idempotent.** Replaying the log on top of a populated
  database must give the same result as replaying it on an empty one.
  `ProjectorContractTest` pins this down.

Money calculations live in the **Rust core** (`core/`, exposed to Kotlin via
UniFFI): cash, commitments, horizon, spendable, daily cap, envelopes, and a
day-by-day balance forecast. The bar for a calculation to enter the core is
narrow — a wrong rounding would leave an unfixable record, and two devices
must produce the same result.

## Layout

| Directory | What |
|---|---|
| `app/` | Android app — Kotlin, Jetpack Compose, Hilt, WorkManager, Glance widgets |
| `app/src/main/java/.../data/log/` | Event log, event types and payloads |
| `app/src/main/java/.../data/fold/` | Projector: what an event means for the tables |
| `app/src/main/java/.../data/search/` | FTS5 index, Turkish case folding, query language |
| `app/src/main/java/.../ui/common/Kit.kt` | Design components shared by the screens |
| `core/` | Rust core: money equations, weekly scheduler, log folding |

## Running

```bash
./gradlew :app:assembleDebug          # build
./gradlew :app:testDebugUnitTest      # JVM tests
cd core && cargo test                 # core tests
```

`local.properties`, the signing key and the weekly plan files are not in the
repo. The list of ready-made plans is read from YAML files placed in
`app/src/main/assets/plans/`; if it is empty, the import screen only offers
loading from a file.

## Status

A working app in daily use. The UI is in Turkish. Tests: 425 on the JVM side,
135 on the Rust side.

The data format and the reasoning behind decisions are kept outside the repo,
in personal notes — this repo is the app's source code.
