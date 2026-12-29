# Tests that must run on the phone

Everything here runs on the phone itself, in Termux, with no app installed:
the tests open the phone's own GPU driver and need no window. They cannot
give real results on a computer (a computer has another GPU, or none).

| Suite | What it covers |
|---|---|
| [`framegen/`](framegen/README.md) | Frame generation (`engine/framegen`): driver, picture quality, GPU ms per frame, frame drops at 60/90/120 Hz, pacing, long runs, throttling |
| `renderlog/` (`run.sh --suite=renderlog`) | RenderLog (`engine/renderlog`): every GL call of the black hole scene logged, its depth, passes and camera values |
| `scenecapture/` (`run.sh --suite=scenecapture`) | SceneCapture (`engine/scenecapture`): depth and the picture without the HUD, copied out of a Vulkan frame on the phone's driver and compared pixel by pixel; GPU cost. Needs `pkg install vulkan-headers` |
| `shaderdump/` (`run.sh --suite=shaderdump`) | ShaderDump (`engine/shaderdump`): shaders, program binaries, SPIR-V, pipeline caches and shader objects given to the phone's own drivers, each found in its file with the right hash and size, and every call's result the same as without the dump. What few phones have (pipeline binaries, ray tracing) runs on made-up driver functions. The Vulkan part needs `pkg install vulkan-headers` |
| `shadermods/` (`run.sh --suite=shadermods`) | ShaderMods (`engine/shadermods`): what a mod makes of a shader's text and SPIR-V, broken mod files, and on the phone's GLES driver the colour drawn by changed shaders: uniforms changed while drawing, macros, shaders and programs the driver refuses, separable programs, kept program binaries, two contexts, the last frame in every depth format with the game's state put back, the map of the sun. `vkCreateShaderModule` is a made-up one |
| [`render/`](render/README.md) (`run.sh --suite=render`) | The whole engine, hooks included, under games drawn with OpenGL ES 1.1 to 3.2, Vulkan, a Vulkan loader of the game's own, the CPU and Android's own UI: every feature on each, every shown frame's pixels checked |
| `injection/` (`run.sh --suite=injection`) | The engine's hooks can be found by the game: a native and a Java program compare the system libraries' code in memory with their files. A case passes when nothing is found before the engine starts and every hook after. Covers the engine's native hooks, not the module's or the virtual environment's own |

`tests/run_all.sh` runs the unit tests, the compile check of both targets and ABIs (`tests/compile_check.py`), the
injection suite, and the render suite's settings and `live-` cases; `--full` adds every suite here. Run it before committing.

## Set up Termux once

```sh
pkg install git clang cmake ninja
pkg install vulkan-headers   # optional: lets driver.vulkan_loads list the GPU
```

The EGL and GLES headers come with Termux's compiler (the NDK sysroot). If
the build says `EGL/egl.h` is missing, `pkg install ndk-sysroot`.

## Build and run

From the repository root:

```sh
tests/device/run.sh                 # build, then run every test
tests/device/run.sh --list          # list the tests
tests/device/run.sh --group=perf    # one group
tests/device/run.sh --root          # as root: adds the GPU clock and temperature
tests/device/run.sh --compare       # fail on numbers worse than the previous run
```

With Gradle on the phone the same runs as `./gradlew framegenDeviceTests`
(group `device`), arguments in `-PdeviceTestArgs="--group=perf"`.

CMake and ctest work too (`ctest -L device` runs every suite):

```sh
cmake -S tests/device -B build/device -G Ninja
cmake --build build/device --target device_tests
```

The build uses Termux's own toolchain and environment. Only the test binary
is started with `LD_LIBRARY_PATH=/system/lib64:$PREFIX/lib`; the tests open
`/system/lib64/libEGL.so` and `libGLESv3.so` by full path in any case, so
Termux's Mesa libraries are never used, and `driver.egl_loads` fails if they
were.

## Results

`run.sh` prints one line per test (`[  OK  ]`, `[ FAIL ]` with the file,
line and reason, `[ SKIP ]` with the reason) and exits non-zero when any test
fails. Each run keeps its output and its numbers (ms, drops, dB) in
`build/device/runs/`. `--compare` checks this run's numbers against the
previous run's: an increase in ms or drops over 10% (`--tolerance=N`), or a
picture score lower by more than 0.3 dB, fails `report.baseline`. Compare runs
of the same phone, plugged in or not the same way, with the phone cool.

Times count only in Termux itself or an `adb shell`. In a Linux container on the
phone (proot) a system call takes about 50 to 200 microseconds more: an `ioctl` 205
instead of 1.0, waking a thread 105 instead of 1.0 on an Adreno 750 phone. All
that waits for the GPU or for another thread is slower there than in a game. The
picture tests give the same results.

## Adding a suite

Add a directory with its own `CMakeLists.txt`, call `add_subdirectory()` in
`tests/device/CMakeLists.txt`, add its binaries to `DEVICE_TEST_TARGETS` and
give its ctest entries the label `device`.
