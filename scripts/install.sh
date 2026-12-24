#!/bin/sh
# Installs the Dawr app on a Mac with Apple silicon, or updates it.
#
#   curl -fsSL https://raw.githubusercontent.com/m7mdra/dawr/main/scripts/install.sh | sh
#
# Options, after `sh -s --`:
#   --version 0.2.0   this release and not the newest one
#   --from DIR        the files of a release from a folder and not from GitHub
#   --to DIR          the folder for the app. Without it, /Applications, or ~/Applications when you may not write there
set -eu

releases="https://github.com/m7mdra/dawr/releases"
cli="Contents/runtime/Contents/Home/cli/bin/dawr"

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
  case "$1" in *.zip) progress=-# ;; *) progress=-s ;; esac
  if [ -n "$from" ]; then cp "$from/$1" "$work/$1" 2> /dev/null || die "there is no $1 in $from"
  else curl "$progress" -fSL -o "$work/$1" "$releases/download/v$version/$1" || die "could not download $1 of version $version. Nothing has changed."
  fi
}

check_sum() {
  want="$(awk -v name="$1" '$2 == name || $2 == "*" name { print $1; exit }' "$work/SHA256SUMS")"
  [ -n "$want" ] || die "the release has no checksum for $1. Nothing has changed."
  [ "$want" = "$(shasum -a 256 "$work/$1" | cut -d' ' -f1)" ] || die "$1 does not match its checksum. Nothing has changed."
}

# An app works when its guard lets `ls` pass. $1 is the app.
guard_works() {
  printf '%s' '{"session_id":"install","cwd":"/","tool_name":"Bash","tool_input":{"command":"ls"}}' | "$1/$cli" guard > /dev/null 2>&1
}

in_use() {
  state="$("$app/$cli" status --json 2>/dev/null)" || return 1 # A broken app can be replaced.
  case "$state" in *'"leases":[]'*'"queue":[]'*) return 1 ;; esac
}

window_of_app() { pgrep -f "^$app/Contents/MacOS/Dawr" || true; }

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

swap() {
  # Nothing may stop this between the two renames.
  trap '' HUP INT TERM
  if [ -e "$app" ]; then mv "$app" "$old"; fi
  if mv "$new" "$app" && guard_works "$app"; then
    rm -rf "$old"
  else
    if [ -e "$app" ]; then mv "$app" "$new"; fi
    if [ -e "$old" ]; then mv "$old" "$app"; fi
    failed=yes
  fi
  trap 'exit 1' HUP INT TERM
}

main() {
  version="" from="" to="" was_open="" failed=""
  while [ $# -gt 0 ]; do
    case "$1" in
      --version | --from | --to) [ -n "${2:-}" ] || die "$1 needs a value" ;;
      *) die "unknown option $1. There are --version, --from and --to." ;;
    esac
    case "$1" in --version) version="${2#v}" ;; --from) from="$2" ;; --to) to="$2" ;; esac
    shift 2
  done

  [ "$(uname -s)" = Darwin ] || die "this script is for macOS. On other systems, build Dawr as its README says."
  [ "$(sysctl -n hw.optional.arm64 2>/dev/null)" = 1 ] || die "the app needs a Mac with Apple silicon. On this one, build Dawr as its README says."

  if [ -z "$to" ]; then
    to=/Applications
    [ -w "$to" ] || [ -e "$to/Dawr.app" ] || to="$HOME/Applications"
  fi
  mkdir -p "$to"
  to="$(cd "$to" && pwd)"
  [ -w "$to" ] || die "you may not write to $to"
  app="$to/Dawr.app" new="$to/.Dawr-new.app" old="$to/.Dawr-old.app"
  # An earlier run was cut off.
  if [ -e "$app" ]; then rm -rf "$old"; elif [ -e "$old" ]; then mv "$old" "$app"; fi

  work="$(mktemp -d)"
  trap 'rm -rf "$work" "$new"' EXIT
  trap 'exit 1' HUP INT TERM

  if [ -z "$version" ] && [ -n "$from" ]; then
    version="$(find "$from" -maxdepth 1 -name 'Dawr-*-macos-arm64.zip' | sed 's/.*Dawr-\(.*\)-macos-arm64\.zip/\1/' | sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1)"
    [ -n "$version" ] || die "there is no Dawr-VERSION-macos-arm64.zip in $from"
  fi
  [ -n "$version" ] || version="$(newest_version)"
  file="Dawr-$version-macos-arm64.zip"
  say "Getting Dawr $version"
  fetch SHA256SUMS
  fetch "$file"
  check_sum "$file"

  rm -rf "$new"
  ditto -x -k "$work/$file" "$work/unpacked"
  [ -x "$work/unpacked/Dawr.app/$cli" ] || die "$file does not hold the app. Nothing has changed."
  # The app is not signed with a certificate, and macOS would not open it.
  xattr -dr com.apple.quarantine "$work/unpacked" 2> /dev/null || true
  ditto "$work/unpacked/Dawr.app" "$new"
  DAWR_HOME="$work/ledger" "$new/$cli" status > /dev/null 2>&1 || die "the new app does not start. Nothing has changed."

  settings=""
  if [ -e "$app" ]; then
    settings="$("$app/$cli" hook-config 2> /dev/null || true)"
    if ! in_use; then quit_app; fi
    if in_use; then
      [ -z "$was_open" ] || open -g "$app"
      die "a device is in use, or somebody waits for one. Run this again when it is free. Nothing has changed."
    fi
  fi
  swap
  [ -z "$was_open" ] || open -g "$app"
  [ -z "$failed" ] || die "the new app does not work in $to. Nothing has changed."

  say "Dawr $version is in $to."
  if [ -z "$settings" ]; then
    say "Open it, and choose \"Install the dawr command\" under Options. \`dawr hook-config\` then prints the settings that turn on the guard."
  elif [ "$settings" != "$("$app/$cli" hook-config)" ]; then
    say "The settings of the guard have changed. Replace yours with what \`dawr hook-config\` prints now."
  fi
}

main "$@"
