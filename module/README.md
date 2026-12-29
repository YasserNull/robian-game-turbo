# Robian Game Turbo (Magisk Zygisk)

A Zygisk module (Magisk built-in Zygisk, API v4) that applies the app's per-game
profile to a normal, non-virtual game process. It runs the **same graphics engine
as the virtual environment**; there is no second copy of the Vulkan/GLES code.

## One engine, two targets

```
engine/                graphics engine (single source of truth)
  screen/              EGL/Vulkan/window hooks, resolution, FPS cap, upscaler
  gpu.cpp              GPU name / vendor / version identity
  effects/             motion blur, colour correction, AA, SGSR upscaler
  framegen/            frame generation
  renderlog/ scenecapture/ render call wrappers and scene capture
  shaderdump/          every shader of the game saved in files, for the app's Export
  shadermods/          the game's shaders as the player's mods change them
  engine.h             the engine's control API (no JNI, no Zygisk)
  target.h         ENGINE_TARGET_VIRTUAL / ENGINE_TARGET_MAGISK + capabilities
  SOURCES.txt          the one list of engine sources both builds read
```

Each target only supplies a thin host that feeds the engine:

| | virtual environment | Magisk module |
|---|---|---|
| host glue | `Bcore/.../Utils/VirtualEngineJni.cpp` (JNI) | `module/native/src/engine_host.cpp` |
| build | ndk-build, `-DENGINE_TARGET_VIRTUAL` | CMake, `-DENGINE_TARGET_MAGISK` |
| profile | app file, re-read while the game runs | text sent by the root companion at start |
| FPS counter | file beside the profile | companion writes it for the app |

Shared code never tests the target names. It tests a capability from
`target.h` (`ENGINE_HAS_LIVE_CONFIG_FILE`, `ENGINE_DOBBY_TYPED_HOOK`, ...), so each
difference between the environments is named in one place.

The module keeps the host services that only make sense per environment: system
property and cpuinfo spoofing (`overrides/`, `cpu_file.cpp`) and the Java display
hooks (`screen/`, `java/`), the counterparts of the virtual environment's
`VirtualSpoof` and `VirtualScreen.java`.

## Features

Everything the virtual screen offers: Device Module, CPU model/governor/frequency,
GPU identity, Game FPS, resolution, upscaler, screen FPS, FPS counter,
DPI, screen modes, touch scaling, frame generation and Motion Blur. The settings
are the app's `VIRTUAL_*` keys, read from the profile
`/data/data/com.yassernull.robiangameturbo/files/config/<package>`.

Settings changed while the game runs apply at once, as in the virtual environment. Only those a game reads as it
starts need a restart (`START_KEYS` in `ui/menu/MenuSections.kt`): resolution, refresh rate, DPI, MSAA, texture quality,
device, GPU and RAM.

## Building

```bash
./gradlew buildModule          # Magisk module zip (release, every architecture)
./gradlew buildModule -PmoduleAbi=arm64-v8a   # only that architecture
./gradlew buildModuleDebug
```

or directly: `python3 build.py -t release build` then `python3 build.py zip`.
Needs `ANDROID_HOME` with the NDK from `project-config.json` and `glslang` is not
required any more. The virtual environment is built by the app's normal Gradle
build (`./gradlew assembleDebug`).
