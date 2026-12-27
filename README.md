# Dawr

Dawr (دور, "turn") lets coding agents take turns on test devices, so two agents never use the same device at once. It is a command-line tool and a small desktop app over one SQLite ledger. If you want no window, the app also runs in a terminal.

Agents can claim a device, wait for one in a queue, run commands on it and give it back. In the desktop app you see who has what, and you can step in.

## Install

```sh
curl -fsSL https://github.com/m7mdra/dawr/releases/latest/download/install.sh | sh
```

This installs the app with the `dawr` command in it, and later updates it. It works on Macs with Apple silicon, and on Debian 12, Ubuntu 22.04 and newer ones with an x86-64 processor. Then open the app and choose "Install the dawr command" under Options.

The [releases](https://github.com/m7mdra/dawr/releases) also have a disk image and a Debian package to install by hand. The app is not signed with a certificate, so macOS stops the one from the disk image at its first start. Allow it in System Settings, under Privacy & Security. The command above does not need that.

The script checks the download, and tries the new app before it touches the installed one. It changes nothing while a device is in use. On a Mac it leaves another app with the name `Dawr.app` alone, and puts the old app back when the new one does not work. On Linux it installs the package with `apt-get`, and asks for your password.

Options go after `sh -s --`: `--version 1.1.0` takes that release, and `--to DIR` another folder than `/Applications`.

## Systems

Dawr is made for macOS. On Linux only Android devices are available. Windows is not supported.

## Build and test

You need any JDK from 17 up to start Gradle. It downloads Eclipse Temurin 25 for the build if that is missing.

```sh
./gradlew test
./gradlew :cli:installDist
```

The second command installs the CLI in `cli/build/install/dawr/bin`. Its launcher runs on the JDK of the build, so your default Java can be an older one. Without that JDK it runs the `java` in `JAVA_HOME` or on `PATH`, which must be version 25:

```sh
cli/build/install/dawr/bin/dawr status
cli/build/install/dawr/bin/dawr status --json
```

`./gradlew :app:run` opens the desktop app. `./gradlew :app:createDistributable` builds one that runs without Gradle and without Java on the machine, in `app/build/compose/binaries/main/app`. It is not signed with a certificate, see [Signing for macOS](#signing-for-macos).

### Signing for macOS

macOS warns about an app that has no Developer ID certificate. With these variables the build uses yours. The repo holds none of them.

| Variable | Holds |
| --- | --- |
| `DAWR_CERTIFICATE` | The name of the certificate, such as `Developer ID Application: NAME (TEAM)` |
| `DAWR_KEYCHAIN` | The keychain file with the certificate, if it is not in your usual ones |
| `DAWR_APPLE_ID` | The Apple account that sends the app to Apple |
| `DAWR_APPLE_TEAM` | Its team |
| `DAWR_APPLE_PASSWORD` | An app-specific password of that account |

`DAWR_CERTIFICATE` alone signs what `createDistributable` builds, including the `dawr` command in the app. With all but the keychain set, this makes a disk image, waits until Apple has checked it, and attaches the result:

```sh
./gradlew :app:notarizeDmg
```

### Version of a release

The version of Dawr is in `build.gradle.kts` and nowhere else. macOS shows this number, `dawr --version` prints it, and the app compares it with the tag of the newest release. So change it before you build a release, and use it as the tag, such as `v1.1.0`. Other tags, drafts and pre-releases are ignored. The Mac app does not build with a version that starts with 0.

### Files of a release

The workflow "Release" on GitHub builds the files for macOS and Linux, installs both once, and puts them into a draft of the release. It starts by hand only. Look at the draft, write its notes and publish it. Nobody sees or gets anything before that.

The install script is one of these files. People run it from the release and not from `main`, so a change to it reaches them only with a release.

To build the files of your own system without GitHub, and to install them on a system from the list above:

```sh
./gradlew :app:releaseFiles
sh app/build/release/install.sh --from app/build/release
```

## Commands

| Command | What it does |
| --- | --- |
| `dawr list` | Finds the devices, then lists them with their state, their holder and how many wait for them |
| `dawr status` | Shows devices, leases, the queue, open requests and the last events from the ledger |
| `dawr claim` | Takes a free device and prints its lease |
| `dawr wait --ticket TICKET` | Waits until a queue ticket has a device, then prints the lease |
| `dawr cancel TICKET` | Leaves the queue |
| `dawr boot LEASE` | Starts the leased emulator or simulator and waits until it can be used |
| `dawr exec LEASE -- COMMAND` | Runs a command on the leased device |
| `dawr note LEASE "TEXT"` | Writes a line to the event log |
| `dawr renew LEASE` | Resets the idle timer |
| `dawr release LEASE` | Ends the lease and frees the device. `--now` stops a running command |
| `dawr requests LEASE` | Shows who asks for the device of the lease, and why |
| `dawr decline LEASE "MESSAGE"` | Says no to that request |
| `dawr add ID --kind desktop --name N` | Registers a computer, such as this one |
| `dawr ui` | Shows the app in a terminal. It is for people, and [agents must not run it](#in-a-terminal) |
| `dawr hook-config` | Prints the Claude Code settings that install the guard |
| `dawr guard` | Checks one command for that hook |
| `dawr --version` | Prints the version |

`--json` works on all except `exec`, `ui`, `guard` and `hook-config`.

## Leases

```sh
dawr claim --platform android --owner "test agent" --purpose "login tests"
dawr exec 7-k3f9x2mq -- ./gradlew connectedDebugAndroidTest
dawr release 7-k3f9x2mq
```

`--owner` is the name that others see. Without it, and without `DAWR_OWNER`, that is the name of the user. `dawr list` and `dawr status` mark people with `(person)`.

The part after the dash is a secret that only `claim` or `wait` prints, once. `exec`, `renew` and `release` exit 8 without it, and the ledger keeps only its hash. An agent that loses it has to wait until the lease expires.

A lease ends after 30 minutes without activity. Change that with `--idle 2h`, or with `DAWR_IDLE_SECS` for every claim. While a command runs under `dawr exec`, its lease never ends as idle, however long the command takes. The idle time starts when the command has finished. Dawr does not see a command that runs without `exec`.

When a lease is released while a command runs, the command may finish. The device goes to the next agent after that.

`--bind-pid PID` also ends the lease when that process is gone, such as the shell or the agent that claimed it.

`--platform`, `--kind`, `--device` and `--min-os` choose the device. `claim` exits 3 when every match is held, and 4 when there is no match that can be used. It takes only a device that answered just now.

## Running commands

`dawr exec` passes input, output and errors through and exits with the code of the command. `"{device}"` in an argument becomes the adb serial or the UDID. Keep the quotes: zsh swallows a bare `{device}` that stands before a `>`.

```sh
dawr exec 7-k3f9x2mq --max 3h -- flutter test integration_test -d "{device}"
```

| Variable | Value |
| --- | --- |
| `ANDROID_SERIAL` | The adb serial of an Android device |
| `DAWR_UDID` | The UDID of an iOS device |
| `DAWR_DEVICE` | The id that `dawr list` shows |
| `DAWR_LEASE` | The number of the lease, without the secret |

`exec` exits 64 and runs nothing when the command names another device that Dawr knows, or when it uses `adb -d`, `-e` or `-t`. It also refuses `simctl` with `booted` or `all`, and commands of Flutter, Patrol, React Native, Expo, Maestro and the Android CLI that do not name the leased device. A tool for Android needs the lease of an Android device, and one for iOS the lease of an iOS device:

```sh
dawr exec 7-k3f9x2mq -- flutter run -d "{device}"
dawr exec 7-k3f9x2mq -- patrol test -d "{device}"
dawr exec 7-k3f9x2mq -- maestro --device "{device}" test login.yaml
dawr exec 7-k3f9x2mq -- npx expo run:android --device "{device}"
dawr exec 7-k3f9x2mq -- npx react-native run-ios --udid "{device}"
dawr exec 7-k3f9x2mq -- npm run android -- --device "{device}"
dawr exec 7-k3f9x2mq -- android run --apks=app.apk --device="{device}"
dawr exec 7-k3f9x2mq -- android input --device="{device}" key back
dawr exec 7-k3f9x2mq -- android emulator stop "{device}"
```

It reads only the command line, so it does not see what a script does, or that a flow of Maestro runs in a browser. Use `maestro -p web test login.yaml` for such a flow. The command line also goes into the event log, which every agent can read. Dawr hides the passwords, tokens and typed text that it recognizes there, but it cannot find all of them. Keep them in a file that your script reads.

The event log keeps what happened to each device: claims, also those that found everything busy, commands with their time and exit code, requests and answers, and commands that the guard blocked. It does not keep what a command prints, and it deletes events after 30 days. `dawr status` shows the last events, and the app shows more.

| Exit code | Meaning |
| --- | --- |
| 4 | The device is not online, or does not answer |
| 6 | The lease was lost, and the command was stopped |
| 9 | The command ran longer than `--max` and was stopped. The lease stays |
| 126, 127 | The command cannot run, or there is no such command |

Dawr stops a command together with everything it started: it asks first and kills after 5 seconds. Services that detach themselves, such as the adb server and the Gradle daemon, keep running. Processes that a finished command left behind get 2 seconds. If something does not stop, the device stays held until it does.

With a terminal as input, a command shares the session of the terminal. Dawr then looks once a second for what the command started, so it can miss a process that was left behind sooner than that.

A tool that opens a new terminal for its command, such as `script`, also gives it a new session. Dawr stops the tool, and the command under it gets a SIGHUP, which it can ignore.

When `dawr exec` itself is killed, the next `dawr` command stops what it left running.

A long script is one command in the event log. To show how far it is, let it write notes. It needs the whole lease id for that:

```sh
dawr exec 7-k3f9x2mq -- ./all-suites.sh 7-k3f9x2mq
dawr note "$1" "suite 3 of 12, 2 failed"
```

The second line stands in the script. A note does not count as use of the device.

## Starting a device

`claim` prefers a device that runs, and otherwise gives out an AVD or a simulator that is shut down. Start that one first:

```sh
dawr boot 7-k3f9x2mq
```

It returns when Android or iOS has started, and exits 5 when that takes longer than `--timeout`, which is 5 minutes by default. Run it again to wait longer. The device keeps running afterwards. What an emulator prints is in `boot-NAME.log` in the folder of the ledger.

## Queue

When every match is held, `dawr claim` exits 3 and says who holds each device and how many already wait for it. An agent can pick another device, or wait for its turn:

```sh
dawr claim --platform android --wait
```

This prints the lease as soon as there is one. An agent that cannot block that long takes a ticket and waits for it in the background or in short steps:

```sh
dawr claim --platform android --queue
dawr wait --ticket 4-k3f9x2mq --timeout 50s
```

`wait` exits 5 when the time is up. If it is asking the devices at that moment, it finishes first, which can take longer when one of them hangs. The position that it prints counts only those who wait for the same device. The ticket keeps its place for 2 minutes without a running `wait`, and is cancelled after that. A device that is not collected within 2 minutes goes to the next ticket.

A free device goes to the first ticket that it fits, before any new claim. Dawr hands it out only after it answered. A running `wait` checks that itself, so the queue moves without a background service.

## Asking the holder

An agent that needs a device which somebody else holds can ask for it, with a reason:

```sh
dawr claim --device "Pixel 8" --wait --ask "one login test, about 2 minutes"
```

The holder decides. `dawr release` is a yes and needs no message. The device then goes to the one who asked, before agents that have waited longer. Only people who wait come first, and agents that a person moved to the front in the app. A holder that has not seen the request when it releases the device has not answered, so the order of the queue stays. `dawr decline LEASE "MESSAGE"` is a no. It ends the wait of the one who asked with exit 5, and prints the message and the free devices that fit the claim. The agent can leave with `dawr cancel` and take one of them. The ticket keeps its place for 2 minutes, so it can also wait on with `dawr wait`. Without an answer nothing changes: the holder keeps the device, and the one who asked keeps its place in the queue.

Only one request at a time goes to a holder. A no to it also ends the wait of the other agents that wanted to ask. After a no, the holder is not asked again as long as the lease lasts. `dawr claim --wait --ask` then ends at once.

The holder sees a request in four places:

- after its next `dawr exec`
- in `dawr requests LEASE`
- in `dawr requests LEASE --wait`, which ends when somebody asks. An agent runs it in the background to hear of a request between its commands. It also ends when the agent releases the lease, and exits 7 when the lease ends in another way
- in Claude Code with the guard installed, next to the result of its next shell command

Dawr cannot interrupt an agent, so a request can stay unread for a while. `dawr status` shows whether the holder has seen it. When several agents share one Claude Code session, the request goes only to the one that has used the key of the lease.

After a person took over a device, `dawr exec` prints how the agent can ask for it back. That request uses `--back` with the old lease, and goes before those of other agents, except for an agent that a person moved to the front. Once the person has given the device back, it is a normal request without priority. The person gets a small window in the center of the screen, above all others, with the reason and the buttons to answer, and a notification. Closing that window is a no.

## Setting up agents

### Rule

Put this in the `CLAUDE.md` or `AGENTS.md` of a project, or in your own one. It works for every agent that can run shell commands:

```text
## Devices
Never run adb, emulator, xcrun simctl, xcodebuild -destination, flutter run/test
on a device, react-native run-*, expo run:*, or gradle connected*/install*
tasks directly.
1. dawr claim --owner "<your name>" --purpose "<your task>" ...
   (add --queue if busy, then run `dawr wait --ticket N` in the background)
   A busy answer shows how many wait already. If that is too many, claim another device.
   If the device is shut down, run: dawr boot <lease>
2. Run every device command as: dawr exec <lease> -- <cmd>
   This includes fastlane, Appium, pytest and your own scripts when they use a device.
   Run long commands, such as test suites, in the background.
3. dawr release <lease> as soon as you are done, including after failures.
4. If somebody asks for your device, answer: dawr release <lease>, or
   dawr decline <lease> "<why, or when it is free>"
   To ask for a device that is held: dawr claim ... --queue --ask "<reason>"
Never run `dawr ui`. It is for people, and it can take devices away from others.
If a command is denied, you do not hold a lease. Claim one. Do not work around it.
```

### Guard for Claude Code

`dawr guard` is a `PreToolUse` hook. It blocks device commands that do not go through `dawr exec`, and tools of the MCP servers below without a lease, and tells the agent what to run. `dawr hook-config` prints the settings for `~/.claude/settings.json`, or for `.claude/settings.json` in one project. If that file has hooks already, add the entries to them.

Questions such as `adb devices` pass, and so do builds that need no device. The guard also blocks commands that name the `.dawr` folder or set `DAWR_HOME`, and those that are for people: `dawr add` and `dawr ui`.

- It reads the command, not the scripts that it starts. Run a script that uses a device with `dawr exec`. It looks behind `npx`, `mise exec`, `bundle exec`, `uv run` and similar tools, and at what `tmux`, `screen` and `expect` run or type. It does see a device command in the arguments of a script, as in `accept.sh adb install app.apk`. Of the scripts in `package.json` it knows only `android`, `ios` and `start`.
- `expo start` passes, because it only starts the dev server. The guard does not see the `a` and `i` keys in it, so do not press them there.
- It knows the tools of the Android SDK and Xcode, Gradle, Flutter, React Native, Expo, Capacitor, Ionic, Cordova, NativeScript, .NET, Cargo and Tauri. It also knows `maestro`, `patrol`, `detox`, `scrcpy`, `frida`, `objection`, `idb`, `ios-deploy`, go-ios, `pymobiledevice3`, `tidevice`, `mobilecli` and `agent-device`. Help texts, lists and plain builds pass.
- For builds and tests it knows `tuist`, `bazel mobile-install`, `buck2 install`, `shorebird preview`, `marathon` and `xcodebuildmcp`. For debugging, `ndk-gdb` and the device scripts of Perfetto and simpleperf. For simulators, phones and Genymotion, `applesimutils`, `axe`, `cfgutil`, `iproxy`, `heimdall`, `gnirehtet`, `gmtool` and `gmsaas`.
- `marathon` runs the tests on every connected Android device. With a lease of one, `dawr exec` starts it only when no other one is online. `cfgutil` has to name the leased phone with `--ecid`.
- Tools that often run without a device pass, such as `fastlane`, `appium` and `pytest`. Run them with `dawr exec` when they use one.
- `adb kill-server`, and `killall` or `pkill` of adb, an emulator, a simulator or their services, stop the work of every agent. They are blocked with a lease as well.
- `dawr hook-config` prints the path of the `dawr` that you run. `./gradlew clean` deletes the one in `cli/build`, so use the command of an installed app, or copy the `dawr` folder to a place that stays.
- When the guard cannot run, for example because `dawr` was deleted, `"onFailure": "block"` makes Claude Code block every shell command and every tool of these MCP servers until you repair it or remove the hook. This needs Claude Code 2.1.295 or later. An older version runs the commands without a check.

It also checks the tools of these MCP servers. All other MCP servers pass.

| Server | What passes without a lease |
| --- | --- |
| [mobile-mcp](https://github.com/mobile-next/mobile-mcp) | Tools that name no device |
| [MobileBuildMCP, formerly XcodeBuildMCP](https://github.com/getsentry/XcodeBuildMCP) | Lists, builds, and tools for Mac apps and Swift packages |
| [Appium MCP](https://github.com/appium/appium-mcp) | The list of devices, documentation, `generate_locators`, and ending a session |
| [Maestro MCP](https://docs.maestro.dev/get-started/maestro-mcp) | The list of devices, help, web tests in Chromium, and runs in the Maestro cloud |
| [ios-simulator-mcp](https://github.com/joshuayoes/ios-simulator-mcp) | `get_booted_sim_id` |
| Xcode (`xcrun mcpbridge`) | Everything except `DeviceInteraction*`, `RunProject`, `RunAllTests`, `RunSomeTests` and `InvokeDebuggerCommand` |
| [Dart and Flutter MCP](https://pub.dev/packages/dart_mcp_server) | Everything except `launch_app` on a phone, an emulator or a simulator |

- The guard learns who has a lease from the last command with the lease id, so run `dawr renew LEASE` once after the claim. Each call counts as use of the device. The event log keeps which tools a lease has used, without what they typed.
- A tool that names a device needs the lease of that device. A tool that could name its device has to do it, and the answer says where. It also gives the id to use, because some servers list an iPhone under another one.
- Some tools cannot name a device, because the server keeps it from an earlier call. They need a lease of a device of the right kind. The guard checks the call that sets the device. It does not see a default from a config file, a saved profile or the selection in Xcode, or an Appium session that was chosen again.
- Xcode has its own ids for real devices, so Dawr cannot tell which one a call uses. A lease of any iPhone is enough there.
- Xcode does not say whether an app runs on this computer, and an Appium session can also control it. For those, add the computer with `dawr add` and claim it.
- `hot_reload` and `flutter_driver_command` of the Dart server name an app and no device, so they pass. Do not use them on an app that another agent runs.
- The guard finds a server by its name in Claude Code, so keep the usual one, such as `XcodeBuildMCP`, `maestro` or `ios-simulator`.
- Phones that a server rents in a cloud are not in Dawr, so the guard blocks them.
- If you installed the hook before, replace its entry for MCP tools with the one that `dawr hook-config` prints now.

## The app

The window shows a card for each device, the queue and the last events. Real devices are in one section, emulators and simulators in another, and an icon on each card shows the platform. The tray icon shows how many tickets wait. Closing the window leaves the app in the tray.

Drag the gaps around the queue and the events to change their size, or hide both with the button at the top. The app keeps that until you quit it.

While the app runs, it ends idle leases and hands free devices to the queue, so nothing waits for the next `dawr` command. The CLI works the same without it.

These actions exist only in the app and in [`dawr ui`](#in-a-terminal), which agents must not run.

| Action | What it does |
| --- | --- |
| Claim | Gives a free device to you, for a fixed time or until you release it |
| Queue | Puts you in the queue for a device. You get a notification when it is yours |
| Release | Ends a lease and lets a running command finish |
| Give it back, Decline | Answers an agent that asks for your device. It reads the message of a decline |
| Revoke | Ends a lease and stops its running command. The agent sees your reason |
| Take over | Does the same and gives the device to you, before anyone who waits |
| Out of service, Restore | Hides a free device from claims, and brings it back |
| Front, Cancel | Moves a ticket to the front of the queue, or removes it |

macOS asks only once whether Dawr may show notifications, at its first start. If you missed that, turn them on in System Settings, under Notifications. The window that shows a request opens in any case.

A command that runs longer than 2 hours is marked on its card. An installed app can open at login, under Options.

At its start and then once a day, the app asks GitHub for the newest release of Dawr. `dawr ui` does the same. When there is a newer version, the window and the menu of the tray icon show it, and a click opens its page. The app installs nothing. "Do not look for updates" under Options turns this off. The app uses the internet for nothing else.

### In a terminal

`dawr ui` shows the app in a terminal, for people who want no window or who are connected over SSH. It has the same cards, queue, events, actions and options.

| Key | What it does |
| --- | --- |
| Arrows, or `h` `j` `k` `l` | Moves between the cards, the queue and the events, and scrolls on the full screen |
| Enter | Lists what you can do with the card. On the queue or the events, opens them on the full screen |
| Esc | Goes back to the normal view |
| Space, `b` | One page down or up |
| The letter in front of an action | Does it. Claim asks for how long, and Revoke, Take over and Decline ask for a message |
| Tab | Goes from the cards to the queue, to the events and back |
| `p`, `+`, `-` | Hides the queue and the events, or changes their height |
| `o`, `?`, `q` | Options, the list of keys, and quit |

The queue and the events below the cards show only the start. The full screen shows the purpose of each ticket, and there you can select one, move it to the front or cancel it. The full screen of the events has the date and the whole text, and it loads older events while you scroll, up to the last 10,000.

When an agent asks for your device, the terminal rings its bell and a box opens. `y` gives the device back and `n` declines with a message. Esc is a no without one. While you type somewhere else, the box waits.

`dawr ui` also ends idle leases and serves the queue as long as it runs. You can use it next to the app.

Agents must never run it, because it can take a device away from another agent. Put the [rule](#rule) into your instructions. The guard blocks `dawr ui` too, and it does not start without a terminal or in a shell that Claude Code, Codex, Gemini CLI, Cursor, Copilot CLI, OpenCode, Auggie or Antigravity opened. The event log shows each action as `used dawr ui`. An agent that hides itself could still get in, since it runs with your user account.

### The command in the app

The app holds its own `dawr`. "Install the dawr command" under Options links it into `/usr/local/bin` or `/opt/homebrew/bin`, and on Linux into `/usr/local/bin` or `~/.local/bin`. When you may not write to any of them, the command that does it with `sudo` goes to your clipboard. Do it again after you have moved the app, and print the settings of the guard again with `dawr hook-config`.

Move the app out of the disk image first.

## Devices

| Source | Finds | Needs |
| --- | --- | --- |
| `adb` | Android phones and emulators, and AVDs that are not running | `adb`, and `emulator` for the AVDs |
| `simctl` | iOS simulators, running or not | Xcode |
| `devicectl` | iPhones and iPads | Xcode |

Dawr looks for the tools on `PATH`, then in the Android SDK. One search runs at a time on a machine, and commands that waited for it share the result. A source that is not installed is skipped. When one fails, `dawr list` prints a line on stderr and its devices keep their last state.

Phones, emulators and simulators cannot be added by hand, so each one has a single entry. A phone goes by its hardware serial on cable and Wi-Fi alike. Each computer has its own ledger, so connect a phone on Wi-Fi to one computer only. An online phone that does not report one is left out, with a warning.

A device that is no longer found is `offline`. An AVD has no OS until it has run once.

## Modules

| Module | Holds |
| --- | --- |
| `core` | Ledger, schema and platform interfaces. It has no UI code |
| `desk` | What the app and `dawr ui` share: the state, the actions of a person, the texts and the options |
| `tui` | The terminal screen of `dawr ui`, as a library |
| `cli` | The `dawr` command |
| `app` | The Compose Desktop app |

## Ledger

The ledger is `~/.dawr/ledger.db`. Set `DAWR_HOME` to use another folder.

The schema is in `core/src/main/resources/dawr/migrations`. To change it, add the next numbered file and list it in `Migrations.kt`. Never edit a file that has shipped.

Exit codes are in `ExitCode.kt`. An unexpected failure exits 1 with one line on stderr.

## License

Dawr is under the [Apache License 2.0](LICENSE). The libraries that it brings keep their own licenses, listed in [THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt). Both files are in the packaged app too.
