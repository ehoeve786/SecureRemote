#!/usr/bin/env bash
# PostToolUse hook for Edit|Write: runs the fast tests for the edited source file.
# Exit 0 = pass or skipped; exit 2 = tests failed (last 40 lines on stderr).
set -uo pipefail

root="${CLAUDE_PROJECT_DIR:-$(git rev-parse --show-toplevel 2>/dev/null || pwd)}"
file=$(jq -r '.tool_input.file_path // empty' 2>/dev/null) || exit 0
[ -n "$file" ] || exit 0
case "$file" in /*) ;; *) file="$root/$file" ;; esac
rel="${file#"$root"/}"
[ "$rel" != "$file" ] || exit 0  # outside the repo

log=$(mktemp); trap 'rm -f "$log"' EXIT
fail() { echo "Tests failed after editing $rel: $1" >&2; tail -n 40 "$log" >&2; exit 2; }

case "$rel" in
  core/gonet/go/*.go)
    command -v go >/dev/null || { echo "test-after-edit: go not found, skipped" >&2; exit 0; }
    pkg="./$(dirname "${rel#core/gonet/go/}")"
    (cd "$root/core/gonet/go" && go test "$pkg") >"$log" 2>&1 || fail "go test $pkg"
    ;;
  app/src/main/*.kt|app/src/test/*.kt|core/*/src/main/*.kt|core/*/src/main/*.java|core/*/src/test/*.kt)
    case "$rel" in app/*) mod=app ;; *) mod="core/$(echo "$rel" | cut -d/ -f2)" ;; esac
    [ -d "$root/$mod/src/test" ] || exit 0  # module has no unit tests
    if [ ! -f "$root/local.properties" ] && [ -z "${ANDROID_HOME:-}${ANDROID_SDK_ROOT:-}" ]; then
      echo "test-after-edit: no Android SDK, skipped $mod tests" >&2; exit 0
    fi
    task=":${mod//\//:}:testDebugUnitTest"
    (cd "$root" && ./gradlew -q "$task") >"$log" 2>&1 || fail "./gradlew $task"
    ;;
  *) exit 0 ;;  # docs, build files, emulator tests, native code
esac
exit 0
