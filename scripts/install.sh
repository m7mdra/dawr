#!/bin/sh
# Installs the Dawr app, or updates it: on a Mac with Apple silicon, and on Debian and Ubuntu with an x86-64 processor.
#
#   curl -fsSL https://github.com/m7mdra/dawr/releases/latest/download/install.sh | sh
#
# Options, after `sh -s --`:
#   --version 1.1.0   this release and not the newest one
#   --from DIR        the files of a release from a folder and not from GitHub
#   --to DIR          the folder for the app on a Mac. Without it, /Applications, or ~/Applications when you may not write there
set -eu

releases="https://github.com/m7mdra/dawr/releases"

say() { printf '%s\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }

newest_version() {
  # GitHub forwards to the page of the newest release, whose address ends with the tag.
  page="$(curl -fsSLI -o /dev/null -w '%{url_effective}' "$releases/latest")" || die "GitHub did not answer. Nothing has changed."
  case "$page" in
    */releases/tag/*) tag="${page##*/}"; printf '%s\n' "${tag#v}" ;;
    *) die "there is no release of Dawr yet" ;;
  esac
}

# Puts the file $1 of the release into the work folder.
fetch() {
  case "$1" in SHA256SUMS) progress=-s ;; *) progress=-# ;; esac
  if [ -n "$from" ]; then cp "$from/$1" "$work/$1" 2> /dev/null || die "there is no $1 in $from"
  else curl "$progress" -fSL -o "$work/$1" "$releases/download/v$version/$1" || die "could not download $1 of version $version. Nothing has changed."
  fi
}

check_sum() {
  want="$(awk -v name="$1" '$2 == name || $2 == "*" name { print $1; exit }' "$work/SHA256SUMS")"
  [ -n "$want" ] || die "the release has no checksum for $1. Nothing has changed."
  if command -v sha256sum > /dev/null; then has="$(sha256sum "$work/$1")"; else has="$(shasum -a 256 "$work/$1")"; fi
  [ "$want" = "${has%% *}" ] || die "$1 does not match its checksum. Nothing has changed."
}

# Gets the file of this system, which is $1VERSION$2, and checks it.
get_app() {
  if [ -z "$version" ] && [ -n "$from" ]; then
    version="$(find "$from" -maxdepth 1 -name "$1*$2" | sed "s/.*$1\(.*\)$2\$/\1/" | sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1)"
    [ -n "$version" ] || die "there is no $1VERSION$2 in $from"
  fi
  [ -n "$version" ] || version="$(newest_version)"
  file="$1$version$2"
  say "Getting Dawr $version"
  fetch SHA256SUMS
  fetch "$file"
  check_sum "$file"
}

starts() { DAWR_HOME="$work/ledger" "$1/$cli" status > /dev/null 2>&1; }

# An app works when its guard lets `ls` pass. $1 is the app.
guard_works() {
  printf '%s' '{"session_id":"install","cwd":"/","tool_name":"Bash","tool_input":{"command":"ls"}}' | "$1/$cli" guard > /dev/null 2>&1
}

in_use() {
  state="$("$app/$cli" status --json 2>/dev/null)" || return 1 # A broken app can be replaced.
  case "$state" in *'"leases":[]'*'"queue":[]'*) return 1 ;; esac
}

is_dawr() { [ "$(plutil -extract CFBundleIdentifier raw "$1/Contents/Info.plist" 2> /dev/null)" = io.github.m7mdra.dawr ]; }

# The processes of this very app. On a Mac, the text of its path can differ, so the files are compared, and only a full path counts.
# Without UTF-8, `ps` changes some letters.
window_of_app() {
  if [ "$system" = Linux ]; then
    for process in /proc/[0-9]*; do
      if [ "$process/exe" -ef "$app/$program" ]; then echo "${process#/proc/}"; fi
    done
    return
  fi
  LC_ALL=en_US.UTF-8 ps -axwwo pid=,comm= | while read -r pid path; do
    case "$path" in /*/"$program") if [ "$path" -ef "$app/$program" ]; then echo "$pid"; fi ;; esac
  done
}

quit_app() {
  pid="$(window_of_app)"
  [ -n "$pid" ] || return 0
  was_open=yes
  kill $pid
  for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
    [ -n "$(window_of_app)" ] || return 0
    sleep 0.25
  done
  die "Dawr does not quit. Quit it yourself and run this again. Nothing has changed."
}

open_app() {
  if [ "$system" = Darwin ]; then open -g "$app"; else setsid "$app/$program" > /dev/null 2>&1 < /dev/null & fi
}

# Quits the app that is there. It stays when somebody uses a device.
make_room() {
  settings="$("$app/$cli" hook-config 2> /dev/null || true)"
  if ! in_use; then quit_app; fi
  if in_use; then
    [ -z "$was_open" ] || open_app
    die "a device is in use, or somebody waits for one. Run this again when it is free. Nothing has changed."
  fi
}

say_what_is_next() {
  say "Dawr $version is in $app."
  if [ -z "$settings" ]; then
    say "Open it, and choose \"Install the dawr command\" under Options. \`dawr hook-config\` then prints the settings that turn on the guard."
  elif [ "$settings" != "$("$app/$cli" hook-config)" ]; then
    say "The settings of the guard have changed. Replace yours with what \`dawr hook-config\` prints now."
  fi
}

# Two runs at once would mix up their apps. The lock of a run that was killed does not count.
lock_folder() {
  if ! mkdir "$lock" 2> /dev/null; then
    [ -e "$lock/pid" ] || sleep 1 # The other run may be about to write it.
    other="$(cat "$lock/pid" 2> /dev/null || true)"
    if [ -n "$other" ] && kill -0 "$other" 2> /dev/null; then die "another installation runs in $to. If that is wrong, delete $lock. Nothing has changed."; fi
    rm -rf "$lock"
    mkdir "$lock" || die "you may not write to $to"
  fi
  trap 'rm -rf "$lock" "$work" "$new"' EXIT
  trap 'exit 1' HUP INT TERM
  echo $$ > "$lock/pid"
}

# What a run left that was killed. Without an installed app, its old one comes back.
clear_up() {
  for rest in "$to"/.Dawr-old-*.app; do
    if [ ! -e "$rest" ]; then continue; fi
    if [ -e "$app" ]; then rm -rf "$rest" 2> /dev/null || true; else mv "$rest" "$app"; fi
  done
  rm -rf "$new"
}

swap() {
  # Nothing may stop this between the two renames.
  trap '' HUP INT TERM
  if [ -e "$app" ]; then mv "$app" "$old"; fi
  if ! mv "$new" "$app" || ! guard_works "$app"; then
    if [ -e "$app" ]; then mv "$app" "$new"; fi
    if [ -e "$old" ]; then mv "$old" "$app"; fi
    failed=yes
  fi
  trap 'exit 1' HUP INT TERM
}

install_on_linux() {
  [ -z "$to" ] || die "--to is for Macs. The package puts Dawr into /opt/dawr."
  command -v apt-get > /dev/null && command -v dpkg-deb > /dev/null || die "the package needs Debian or Ubuntu. On this system, build Dawr as its README says."
  [ "$(dpkg --print-architecture)" = amd64 ] || die "the package needs an x86-64 processor. On this one, build Dawr as its README says."
  sudo=sudo
  if [ "$(id -u)" = 0 ]; then
    [ -z "${SUDO_USER:-}" ] || die "run this without sudo. It has to see your devices, and asks for your password itself."
    sudo=""
  fi
  app=/opt/dawr cli=lib/runtime/cli/bin/dawr program=bin/Dawr
  work="$(mktemp -d)"
  trap 'rm -rf "$work"' EXIT
  trap 'exit 1' HUP INT TERM

  get_app dawr_ _amd64.deb
  dpkg-deb -x "$work/$file" "$work/unpacked" && [ -x "$work/unpacked/opt/dawr/$cli" ] || die "$file does not hold the app. Nothing has changed."
  starts "$work/unpacked/opt/dawr" || die "the new app does not start. Nothing has changed."

  # Somebody can claim a device while this asks for the password, so it comes before the look at the devices.
  $sudo true || die "the package needs the rights of an administrator. Nothing has changed."
  if [ -e "$app/$cli" ]; then make_room; fi
  # The user of apt has to read the file.
  chmod 755 "$work"
  $sudo apt-get install -y --reinstall --allow-downgrades "$work/$file" || failed=yes
  [ -z "$was_open" ] || open_app
  [ -z "$failed" ] || die "the package was not installed. The lines above say why."
  guard_works "$app" || die "the new app does not work in $app"
  say_what_is_next
}

install_on_mac() {
  [ "$(sysctl -n hw.optional.arm64 2>/dev/null)" = 1 ] || die "the app needs a Mac with Apple silicon. On this one, build Dawr as its README says."

  if [ -z "$to" ]; then
    to=/Applications
    [ -w "$to" ] || [ -e "$to/Dawr.app" ] || to="$HOME/Applications"
  fi
  mkdir -p "$to"
  to="$(cd "$to" && pwd -P)"
  [ -w "$to" ] || die "you may not write to $to"
  app="$to/Dawr.app" cli=Contents/runtime/Contents/Home/cli/bin/dawr program=Contents/MacOS/Dawr
  new="$to/.Dawr-new.app" old="$to/.Dawr-old-$$.app" lock="$to/.Dawr-install" work=""
  lock_folder
  clear_up
  if [ -e "$app" ] && ! is_dawr "$app"; then die "$app is another app. Move it away, or choose another folder with --to. Nothing has changed."; fi
  work="$(mktemp -d)"

  get_app Dawr- -macos-arm64.zip
  ditto -x -k "$work/$file" "$work/unpacked"
  [ -x "$work/unpacked/Dawr.app/$cli" ] && is_dawr "$work/unpacked/Dawr.app" || die "$file does not hold the app. Nothing has changed."
  # The app is not signed with a certificate, and macOS would not open it.
  xattr -dr com.apple.quarantine "$work/unpacked" 2> /dev/null || true
  ditto "$work/unpacked/Dawr.app" "$new"
  starts "$new" || die "the new app does not start. Nothing has changed."

  if [ -e "$app" ]; then make_room; fi
  swap
  [ -z "$was_open" ] || open_app
  [ -z "$failed" ] || die "the new app does not work in $to. Nothing has changed."

  if [ -e "$old" ]; then
    # A command can still run in the old app for a moment.
    sleep 1
    rm -rf "$old" 2> /dev/null || say "The old app could not be deleted. It is $old."
  fi

  say_what_is_next
}

main() {
  version="" from="" to="" was_open="" failed="" settings=""
  while [ $# -gt 0 ]; do
    case "$1" in
      --version | --from | --to) [ -n "${2:-}" ] || die "$1 needs a value" ;;
      *) die "unknown option $1. There are --version, --from and --to." ;;
    esac
    case "$1" in --version) version="${2#v}" ;; --from) from="$2" ;; --to) to="$2" ;; esac
    shift 2
  done

  system="$(uname -s)"
  case "$system" in
    Darwin) install_on_mac ;;
    Linux) install_on_linux ;;
    *) die "Dawr is for macOS and Linux" ;;
  esac
}

# A download that was cut off does not get past the bracket.
{ main "$@"; }
