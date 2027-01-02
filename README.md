# Robian Game Turbo
![Logo](docs/images/logo.png)
<p align="center">
  <img src="https://img.shields.io/github/downloads/YasserNull/robian-game-turbo/total?label=Downloads"/>
  <img src="https://img.shields.io/github/v/release/YasserNull/robian-game-turbo?include_prereleases&label=Release"/>
  <img src="https://img.shields.io/badge/License-GPLv3-blue.svg"/>
</p>

## What is Robian Game Turbo?
*Robian Game Turbo* hooks into games to give you better performance and a better gaming experience.

## What does Robian mean?
*Robian* is derived from the Arabic word رُبيان, meaning shrimp, so *Robian Game Turbo* is *Shrimp Game Turbo*.

I picked it for the quick dash a shrimp makes when you try to catch it 🦐

## How does Robian Game Turbo work?
*Robian Game Turbo* puts its own graphics engine inside the game's process, between the game and OpenGL ES or Vulkan. The same engine reaches a game in one of three ways:

1. **Virtual environment**: Play runs the game inside the app, in a BlackBox virtual environment. No root is needed. Android 7.0 or higher.
2. **Magisk module**: Play starts the normal, installed game, and a Zygisk module applies its settings. Root is needed.
3. **Patched APK**: the engine and the in-game menu are put into a copy of the game's APK, which then runs on its own. See [Patching a game's APK](#patching-a-games-apk).

## Features

- **Frame Generation**: Generates frames between the game's own, up to x16, with a cap on the total frame rate, Quality and Game first modes, and an experimental hardware motion search on Adreno 7xx GPUs. Android 8.0 or higher.
- **Frame Blending**: Merges the frames above the screen's refresh rate into the one it shows.
- **Upscaler**: Lowers the game's resolution and scales it back up with Snapdragon GSR, Snapdragon GSR with edge direction, or nearest for pixel-art games.
- **Anti-Aliasing**: FXAA or SMAA after the game draws, and a lower MSAA than the game asks for.
- **Texture Quality**: Texture filtering, anisotropic filtering and mipmap LOD bias.
- **Motion Blur**: Blur along the motion between frames.
- **Filters**: Filter profiles with Exposure, Contrast, Saturation, Vibrance, Temperature, Tint, Shadows, Highlights, Hue, Color balance and HSL for six colors.
- **Shader Mods**: Import a mod that changes a game's shaders, with settings its author made for it, or export the game's shaders to make one. See [Shader mods](docs/shader-mods.md).
- **Screen**: Resolution, refresh rate, DPI, game frame rate limit and low latency.
- **HUD**: Floating counters for FPS, generated frames, frame time, CPU and device temperature, RAM and ping, with a frame rate graph, rounded corners and a background blur.
- **Device**: The device model, CPU model, GPU name, vendor and versions the game sees.
- **CPU Tuning**: CPU governor and minimum and maximum frequency, with root.
- **Touch Sensitivity**: Faster or slower touch movement in the game.
- **In-game Menu**: A floating icon over the game opens the same settings, with live FPS, frame time and temperature.
- **ARM32 Games**: 32-bit ARM games run in the virtual environment through a translation runtime, on phones without 32-bit support.

## Screenshots

![Screenshot 1](docs/images/screenshot1.jpg)
![Screenshot 2](docs/images/screenshot2.jpg)
![Screenshot 3](docs/images/screenshot3.jpg)

## Patching a game's APK
**Patch a game** on the home screen (Android 8.0 or higher) puts the graphics engine and the in-game menu into a copy of a game's APK, saved next to the original file. The patched game needs neither this app, nor the virtual environment, nor root. On a computer, [`tools/apk_patch`](tools/apk_patch/README.md) does the same.

> [!NOTE]
> A patched APK has another signature, so a game that checks its own signature may refuse to start.

## Requirements
- **Android Version**: `6.0` or higher. The virtual environment needs `7.0`; frame generation and patching need `8.0`.
- **Shizuku or Root**: optional. Shizuku gives the virtual session log the full logcat of every process; root is used for CPU tuning and the Magisk module.

## Installation
You can download and install *Robian Game Turbo* via one of the following methods:
**GitHub Releases**: Download the latest APK from the [Releases page](https://github.com/YasserNull/robian-game-turbo/releases).

### Magisk module (optional)
Only needed to apply the settings to the normal, installed game instead of the virtual environment. It needs Magisk, Android 8.0 or higher, and the app installed.

1. Download the module's zip from the [Releases page](https://github.com/YasserNull/robian-game-turbo/releases), and install it on your root manager.
2. Open *Robian Game Turbo* and allow root.
3. Make sure Zygisk is on (KernelSU and APatch need a Zygisk module of their own, turned on), and restart the phone.
4. Press **Play** to start the game with its settings and the in-game menu. What Play does can be changed in the app's settings. Long press it to open the game in another way, or to turn on **Auto start**, which does the same wherever the game is opened from.

## Build & Test

### Build
To build the APK:

```bash
./gradlew assembleDebug
```

To build the module:

```bash
./gradlew buildModule
```

### Test
To run all the tests, on an Android phone in Termux:

```bash
tests/run_all.sh
```

To run only the tests that work on a PC:

```bash
./gradlew :app:testDebugUnitTest
python3 tests/compile_check.py
```

> [!NOTE]
> Some tests do not work on a PC: they need the phone's own GPU driver and Android's system libraries. Run them on the phone, in Termux. No root is needed.

## License
*Robian Game Turbo* is licensed under the [GNU General Public License v3.0](LICENSE).

The projects it includes keep their own licenses, in their folders:

| Folder | Project | License |
| --- | --- | --- |
| `blackbox/` | BlackBox Reborn | [Apache-2.0](blackbox/LICENSE) |
| `blackbox/Bcore/src/main/cpp/xdl/` | xDL | [MIT](blackbox/Bcore/src/main/cpp/xdl/LICENSE) |
| `dobby/` | Dobby | [Apache-2.0](dobby/LICENSE) |
| `lsplant/` | LSPlant | [LGPL-3.0](lsplant/LICENSE) |
| `arm32-runtime/` | translator | [AGPL-3.0](arm32-runtime/LICENSE), Dynarmic [0BSD](arm32-runtime/Dynarmic-LICENSE.txt) |
| `engine/effects/` | Snapdragon GSR | [BSD-3-Clause](engine/effects/SGSR-LICENSE) |
| `engine/effects/` | SMAA | [MIT](engine/effects/SMAA-LICENSE) |
| `engine/effects/` | skia-motion-blur | [GPL-3.0](engine/effects/SKIA-LICENSE) |
| `module/native/` | Zygisk API | [0BSD](module/native/zygisk-LICENSE) |

The libraries it is built with (AndroidX, Jetpack Compose, Kotlin, libsu, Shizuku, Backdrop, apksig and the NDK's libc++) are under Apache-2.0 or MIT.

## Credits and Third-party projects

*Robian Game Turbo* is built on the work of many open-source projects, among them:

- [BlackBox Reborn](https://github.com/fdavids77/BlackBoxReborn) by fdavids77, the virtual environment
- [Dobby](https://github.com/jmpews/Dobby) by jmpews, native hooks
- [LSPlant](https://github.com/LSPosed/LSPlant) by LSPosed, Java hooks
- [translator](https://github.com/Chucny/translator) by Chucny, the ARM32 translation runtime
- [AMD FidelityFX SDK](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK), the basis of frame generation

All the open-source projects, libraries, build tools and research we relied on are listed in [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md).

Special thanks to all the developers and researchers involved.

## Contributing & Issues

### Contributing
Contributions are open to everyone. Once you contribute, your name will be added to the app's Contributors section.

### Issues
Found a bug? Open an issue. It's best to turn on all the log options first and attach the log to your report.

## Donate
*Robian Game Turbo* is free, and I build it in my own time. If it made your games run better, a donation helps me keep working on it 🦐

[**Ko-fi**](https://ko-fi.com/yassernull)
