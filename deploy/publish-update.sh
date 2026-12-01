#!/usr/bin/env bash
# Publish an already-built and signed APK to the authenticated server update source.
set -euo pipefail
repo_dir="$(cd "$(dirname "$0")/.." && pwd)"
server_target="${1:-${MYSERVER_SSH_TARGET:-}}"
source_apk="${2:-}"
update_branch="${3:-main}"
: "${server_target:?Pass SSH_TARGET and APK, optionally BRANCH}"
: "${source_apk:?Pass SSH_TARGET and APK, optionally BRANCH}"
: "${ANDROID_BUILD_TOOLS:?Set ANDROID_BUILD_TOOLS to Android build tools}"
[[ "$server_target" != -* ]] || { echo 'Invalid SSH target.' >&2; exit 1; }
[[ -f "$source_apk" ]] || { echo 'APK not found.' >&2; exit 1; }
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
umask 077
publish_dir=$(mktemp -d)
trap 'rm -rf "$publish_dir"' EXIT
cp -- "$source_apk" "$publish_dir/myserver.apk"
python3 "$repo_dir/android/release.py" server-manifest --apk "$publish_dir/myserver.apk" \
  --build-tools "$ANDROID_BUILD_TOOLS" --branch "$update_branch" --output "$publish_dir/update.json"
tar -C "$publish_dir" -cf - myserver.apk update.json | ssh "$server_target" '
set -eu
umask 077
root="$HOME/.local/share/myserver"
incoming=$(mktemp -d "$root/.update-publish-XXXXXX")
trap '\''rm -rf "$incoming"'\'' EXIT
tar -xf - -C "$incoming"
python3 -S "$root/app/cli.py" updates publish "$incoming/myserver.apk" "$incoming/update.json"
'
