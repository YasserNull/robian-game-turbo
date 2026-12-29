#!/usr/bin/env bash
# Builds the on-device tests and runs them on this phone (Termux), with no app.
#
#   tests/device/run.sh                         # build, then run every framegen test
#   tests/device/run.sh --group=perf            # only the timing tests
#   tests/device/run.sh --only=quality.turn     # tests whose name contains this
#   tests/device/run.sh --root                  # run as root (reads the GPU clock and temperature)
#   tests/device/run.sh --compare               # fail on numbers worse than the previous run
#   tests/device/run.sh --list                  # list the tests
#   tests/device/run.sh --suite=renderlog       # RenderLog on the black hole scene
#   tests/device/run.sh --suite=scenecapture        # depth and scene copied out of a Vulkan frame
#   tests/device/run.sh --suite=shaderdump      # the shaders given to the drivers, saved in files
#   tests/device/run.sh --suite=shadermods      # the shaders changed by a player's mods
#   tests/device/run.sh --suite=render          # every feature on GLES 1 to 3.2, Vulkan, CPU and Android's UI
#   tests/device/run.sh --suite=injection       # the engine's hooks are found by a program that looks for them
#   tests/device/run.sh --build-only | --clean | --help
#
# Any other argument goes to the test binary (see --help there). Each run's
# numbers are saved under build/device/runs/, and its output next to them.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../.." && pwd)"
build="${DEVICE_BUILD_DIR:-$repo/build/device}"
runs="$build/runs"

root=0
suite=framegen
build_only=0
clean=0
compare=0
help=0
pass=()
for arg in "$@"; do
    case "$arg" in
        --root) root=1 ;;
        --build-only) build_only=1 ;;
        --clean) clean=1 ;;
        --compare) compare=1 ;;
        --suite=*) suite="${arg#--suite=}" ;;
        -h|--help)
            sed -n '2,18p' "$0" | sed 's/^# \{0,1\}//'
            help=1
            pass+=("--help")
            ;;
        *) pass+=("$arg") ;;
    esac
done

die() { echo "run.sh: $*" >&2; exit 1; }

if [ "$help" = 1 ]; then
    # Builds nothing: the test binary adds its own options only when it is there.
    case "$suite" in render|injection) exit 0 ;; esac
    [ -x "$build/$suite/${suite}_device_test" ] || exit 0
    echo
else
    for tool in cmake ninja; do
        command -v "$tool" >/dev/null || die "$tool not found (in Termux: pkg install clang cmake ninja)"
    done
    command -v c++ >/dev/null || command -v clang++ >/dev/null || die "no C++ compiler (in Termux: pkg install clang)"

    [ "$clean" = 1 ] && rm -rf "$build"

    # The build keeps the shell's own environment: Termux's compiler and cmake
    # need Termux's libraries.
    if [ ! -f "$build/build.ninja" ]; then
        cmake -S "$here" -B "$build" -G Ninja ${DEVICE_CMAKE_ARGS:-} >/dev/null || die "cmake configure failed"
    fi
    cmake --build "$build" || die "build failed"
    [ "$build_only" = 1 ] && exit 0
fi

case "$suite" in
    framegen) bin="$build/framegen/framegen_device_test" ;;
    renderlog) bin="$build/renderlog/renderlog_device_test" ;;
    scenecapture) bin="$build/scenecapture/scenecapture_device_test" ;;
    shaderdump) bin="$build/shaderdump/shaderdump_device_test" ;;
    shadermods) bin="$build/shadermods/shadermods_device_test" ;;
    render) exec "$here/render/run.sh" "$build" "${pass[@]+"${pass[@]}"}" ;;
    injection) exec "$here/injection/run.sh" "$build" ;;
    *) die "unknown suite $suite (framegen, renderlog, scenecapture, shaderdump, shadermods, render, injection)" ;;
esac
pacing="$build/framegen/framegen_pacing_test"
[ -x "$bin" ] || die "$bin was not built"

# Only the test binaries get this: the system's own libraries first, so the
# GPU driver (which the tests open from /system by full path anyway) loads its
# dependencies from the system, then Termux's for the C++ runtime the binary
# was linked with. Override with FGTEST_LD_LIBRARY_PATH.
system_lib=/system/lib64
[ -d "$system_lib" ] || system_lib=/system/lib
termux_lib="${PREFIX:+$PREFIX/lib}"
test_path="${FGTEST_LD_LIBRARY_PATH:-$system_lib${termux_lib:+:$termux_lib}}"

mkdir -p "$runs"
stamp="$(date +%Y%m%d-%H%M%S)"
numbers="$runs/$stamp.numbers"
log="$runs/$stamp.log"

listing=0
for arg in "${pass[@]+"${pass[@]}"}"; do
    case "$arg" in --list|--help) listing=1 ;; esac
done
extra=()
if [ "$listing" = 0 ]; then
    has_save=0
    for arg in "${pass[@]+"${pass[@]}"}"; do case "$arg" in --save=*) has_save=1 ;; esac; done
    [ "$has_save" = 0 ] && extra+=("--save=$numbers")
    if [ "$compare" = 1 ]; then
        previous="$(ls -1 "$runs"/*.numbers 2>/dev/null | grep -v "/$stamp.numbers$" | tail -n 1 || true)"
        [ -n "$previous" ] || die "--compare: no earlier run in $runs"
        echo "Comparing with $(basename "$previous")"
        extra+=("--baseline=$previous")
    fi
fi

run_tests() {
    if [ "$root" = 1 ]; then
        command -v su >/dev/null || die "--root: su not found"
        local command
        command="LD_LIBRARY_PATH=$(printf %q "$test_path") $(printf '%q ' "$@")"
        su -c "$command"
    else
        LD_LIBRARY_PATH="$test_path" "$@"
    fi
}

status=0
if [ "$suite" = renderlog ]; then
    # RenderLog's own log of the scene goes next to this run's output.
    extra=("--log=$runs/$stamp.renderlog.txt")
fi
if [ "$listing" = 0 ] && [ "$suite" = framegen ]; then
    # The engine's pacing unit test first: pure C++, no GPU.
    echo "== framegen_pacing_test"
    if run_tests "$pacing" >"$runs/$stamp.pacing.log" 2>&1; then
        echo "[  OK  ] pacing.h unit test"
    else
        cat "$runs/$stamp.pacing.log"
        echo "[ FAIL ] pacing.h unit test"
        status=1
    fi
fi
set +e
run_tests "$bin" "${pass[@]+"${pass[@]}"}" "${extra[@]+"${extra[@]}"}" 2>&1 | tee "$log"
code=${PIPESTATUS[0]}
set -e
[ "$code" = 0 ] || status=$code
if [ "$listing" = 0 ]; then
    echo "Output: $log"
    [ -f "$numbers" ] && echo "Numbers: $numbers (compare a later run with --compare)"
fi
exit "$status"
