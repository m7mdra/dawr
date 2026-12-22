# Dawr

Dawr (دور, "turn") lets coding agents take turns on test devices, so two agents never use the same device at once. It is a command-line tool and a small desktop app over one SQLite ledger.

The project is at its first milestone. `dawr status` works, and the desktop app only shows where the ledger is.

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
