# Dawr

Dawr (دور, "turn") lets coding agents take turns on test devices, so two agents never use the same device at once. It is a command-line tool and a small desktop app over one SQLite ledger.

Agents can claim a device, wait for one in a queue, keep it and give it back. Running commands on the device does not work yet, and the desktop app only shows where the ledger is.

## Build and test

You need any JDK from 17 up to start Gradle. It downloads Eclipse Temurin 25 for the build if that is missing.

```sh
./gradlew test
./gradlew :cli:installDist
```

The second command installs the CLI in `cli/build/install/dawr/bin`. Its launcher runs the `java` in `JAVA_HOME` or on `PATH`, which must be version 25:

```sh
cli/build/install/dawr/bin/dawr status
cli/build/install/dawr/bin/dawr status --json
```

`./gradlew :app:run` opens the desktop app.

## Commands

| Command | What it does |
| --- | --- |
| `dawr list` | Finds the devices, then lists them with their state and holder |
| `dawr status` | Shows devices, leases, the queue and the last events from the ledger |
| `dawr claim` | Takes a free device and prints its lease |
| `dawr wait --ticket TICKET` | Waits until a queue ticket has a device, then prints the lease |
| `dawr cancel TICKET` | Leaves the queue |
| `dawr renew LEASE` | Resets the idle timer |
| `dawr release LEASE` | Ends the lease and frees the device |
| `dawr add ID --kind desktop --name N` | Registers a computer, such as this one |

Each one takes `--json`.

## Leases

```sh
dawr claim --platform android --purpose "login tests"
dawr release 7-k3f9x2mq
```

The part after the dash is a secret that only `claim` or `wait` prints, once. `renew` and `release` exit 8 without it, and the ledger keeps only its hash. An agent that loses it has to wait until the lease expires.

A lease ends after 30 minutes without activity. Change that with `--idle 2h`, or with `DAWR_IDLE_SECS` for every claim.

Only `claim`, `wait` and `renew` count as activity so far. Dawr does not see a test that runs on the device, so claim with an `--idle` that is longer than the test, or run `dawr renew` during it.

`--platform`, `--kind`, `--device` and `--min-os` choose the device. `claim` exits 3 when every match is held, and 4 when there is no match that can be used. It takes only a device that answered just now.

## Queue

When every match is held, an agent can wait for its turn:

```sh
dawr claim --platform android --wait
```

This prints the lease as soon as there is one. An agent that cannot block that long takes a ticket and waits for it in the background or in short steps:

```sh
dawr claim --platform android --queue
dawr wait --ticket 4-k3f9x2mq --timeout 50s
```

`wait` exits 5 when the time is up. If it is asking the devices at that moment, it finishes first, which can take longer when one of them hangs. The ticket keeps its place for 2 minutes without a running `wait`, and is cancelled after that. A device that is not collected within 2 minutes goes to the next ticket.

A free device goes to the first ticket that it fits, before any new claim. Dawr hands it out only after it answered. A running `wait` checks that itself, so the queue moves without a background service.

## Devices

| Source | Finds | Needs |
| --- | --- | --- |
| `adb` | Android phones and emulators, and AVDs that are not running | `adb`, and `emulator` for the AVDs |
| `simctl` | iOS simulators, running or not | Xcode |
| `devicectl` | iPhones and iPads | Xcode |

Dawr looks for the tools on `PATH`, then in the Android SDK. One search runs at a time on a machine, and commands that waited for it share the result. A source that is not installed is skipped. When one fails, `dawr list` prints a line on stderr and its devices keep their last state.

Phones, emulators and simulators cannot be added by hand, so each one has a single entry. A phone goes by its hardware serial on cable and Wi-Fi alike. An online phone that does not report one is left out, with a warning.

A device that is no longer found is `offline`. An AVD has no OS until it has run once.

## Modules

| Module | Holds |
| --- | --- |
| `core` | Ledger, schema and platform interfaces. It has no UI code |
| `cli` | The `dawr` command |
| `app` | The Compose Desktop app |

## Ledger

The ledger is `~/.dawr/ledger.db`. Set `DAWR_HOME` to use another folder.

The schema is in `core/src/main/resources/dawr/migrations`. To change it, add the next numbered file and list it in `Migrations.kt`. Never edit a file that has shipped.

Exit codes are in `ExitCode.kt`. An unexpected failure exits 1 with one line on stderr.
