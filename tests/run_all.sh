#!/usr/bin/env bash
# Every test that needs no app, on the phone (Termux), before a change is committed. Builds no app and installs nothing.
#
#   tests/run_all.sh           # unit tests, both targets' compile check, injection, settings, and settings changed in a running game
#   tests/run_all.sh --help    # this text
#   tests/run_all.sh --full    # and every feature on every graphics API, picture quality, speed: many minutes
#
# Each part's output is kept in build/tests/. Exits non-zero when any part fails.
set -uo pipefail
cd "$(dirname "$0")/.."

full=0
case "${1:-}" in
    --full) full=1 ;;
    "") ;;
    *)
        sed -n '2,8p' "$0" | sed 's/^# \{0,1\}//'
        case "$1" in -h|--help) exit 0 ;; esac
        exit 2
        ;;
esac
logs=build/tests
mkdir -p "$logs"
rm -f "$logs"/*.status
if [ -z "${JAVA_HOME:-}" ]; then
    jdk="$(ls -d "${PREFIX:-/data/data/com.termux/files/usr}"/lib/jvm/java-*-openjdk 2>/dev/null | sort -V | tail -n 1 || true)"
    [ -z "$jdk" ] || export JAVA_HOME="$jdk"
fi

part() {  # name, command
    local name="$1" began=$SECONDS code=0
    shift
    "$@" >"$logs/$name.log" 2>&1 </dev/null || code=$?
    echo "$code" >"$logs/$name.status"
    if [ "$code" = 0 ]; then
        echo "[  OK  ] $name ($((SECONDS - began)) s)"
        # A case left out is no pass: say so.
        grep -F "too slow now" "$logs/$name.log" | sed 's/^/         /'
    else
        echo "[ FAIL ] $name ($((SECONDS - began)) s): $logs/$name.log"
        grep -E "\[ FAIL \]|FAILED|^e: |error:" "$logs/$name.log" | head -n 12 | sed 's/^/         /'
    fi
}
settings() {
    local lib=/system/lib64
    [ -d "$lib" ] || lib=/system/lib
    LD_LIBRARY_PATH="$lib:$PWD/build/device/render${PREFIX:+:$PREFIX/lib}" build/device/render/render_config_test
}

# These use only the processor. The formatter stays out: tests change no source file.
part unit ./gradlew :app:testDebugUnitTest -x spotlessApply -q --console=plain &
part compile python3 tests/compile_check.py &
wait
part build tests/device/run.sh --build-only
if [ "$(cat "$logs/build.status")" = 0 ]; then
    part settings settings
    part injection tests/device/injection/run.sh build/device
    # One game at a time: beside others the generator rightly draws less.
    part live tests/device/render/run.sh build/device --only=/live- --jobs=1
    if [ "$full" = 1 ]; then
        part render tests/device/render/run.sh build/device
        part framegen tests/device/run.sh --suite=framegen
        part renderlog tests/device/run.sh --suite=renderlog
        part scenecapture tests/device/run.sh --suite=scenecapture
        part shaderdump tests/device/run.sh --suite=shaderdump
    fi
fi
[ "$full" = 1 ] || echo "[ SKIP ] every feature on every graphics API, picture quality and speed: --full"
echo "[ SKIP ] the app's own screens and other Android versions: ./gradlew connectedAndroidTest on each"
grep -qvx 0 "$logs"/*.status && exit 1
exit 0
