# AGENTS.md

## Engineering, Reasoning & Innovation Protocol

Core rule: **Verify before coding → Doubt & innovate before designing → Classify & prove before implementing → Test to certainty before shipping.**

### 1. Verification & Anti-Hallucination
- **Understand First:** Never write code before defining inputs, outputs, constraints, and the real goal.
- **Source Grounding:** Rely strictly on repo source files, official docs, and actual build/test output. Never trust unverified claims or benchmarks without their exact environment and conditions.
- **Abstain When Uncertain:** If you have not verified a symbol, API, file path, or behavior in the codebase/docs, state **"Unverified / requires check."** Never guess or fabricate APIs.
- **Classify Knowledge:** Separate **Verified** (observed in code/output), **Assumed** (needs testing), and **Unknown** (needs inspection).

### 2. Methodical Doubt & Innovation
- **Reframe the Problem:** Challenge hidden assumptions in the task first—is this the root cause or just a symptom?
- **Divergent Ideation (Invent):** For non-trivial design problems, generate 3 distinct approaches before choosing:
  1. Conventional, safe, direct.
  2. Cross-domain analogy (graphics, OS, math, etc.).
  3. Inverse approach that breaks the default constraint.
  Compare logically, then pick or synthesize the strongest one.
- **Isolate Variables:** Never generalize a test or performance result across targets (`VIRTUAL` vs `MAGISK`) or devices without stating exact conditions.

### 3. Analysis, Architecture & Proof
- **Normalize & Bound:** Identify edge cases early. Validate and normalize unexpected inputs/configs into predictable canonical forms.
- **Solid Foundation:** Keep core logic decoupled from target hosts, honor explicit interfaces (`engine.h`, `hook.h`), and **fail loudly** on errors instead of swallowing them.
- **Scratchpad:** Before complex changes, outline in brief bullets: assumptions, numbered steps, and failure risks.
- **Pre-Code Proof:** Verify mentally before editing: Does it cover both targets and all edge cases? Does it terminate? What is its runtime/memory impact?

### 4. Execution, Reasoning & Certainty
- **Triangulate:** Align **Logic** (design) + **Empirical** (build/test) + **Code/Docs** (specs). If theory conflicts with build/runtime output, trust empirical output and investigate.
- **Inductive Scaling:** Implement and verify from the base case upward: minimal → complex → realistic → extreme/concurrent cases.
- **Reject Over-Engineering:** Never force unnecessary abstractions or patterns where simpler code works; optimize for correctness and maintainability.
- **Adversarial Review:** Attack your own diff for edge cases (null/empty, race conditions, target-macro leaks, ABI differences) and verify with builds/tests until certainty.

### 5. Conciseness & Documentation
- **High Signal, Zero Fluff:** Be concise and direct.
- **Document the "Why":** Briefly record the rationale behind non-obvious architectural decisions and invariants, not just what the code does.

## Build & Run

```bash
./gradlew assembleDebug              # app (includes the virtual environment native libs), every architecture
./gradlew assembleDebug -PappAbi=arm64-v8a    # only that architecture
./gradlew buildModule                # Magisk/Zygisk module zip (release, every architecture)
./gradlew buildModule -PmoduleAbi=arm64-v8a   # only that architecture
./gradlew buildModuleDebug           # module zip, debug
./gradlew test                       # unit tests (JVM)
tests/run_all.sh                     # on the phone (Termux): all checks that need no app, before a commit (--full: all suites)
tests/device/run.sh                  # on the phone (Termux): frame generation tests on its GPU, no app
```

`buildModule` runs `module/build.py` (needs Python 3, Android SDK/NDK, cmake, ninja; SDK from
`ANDROID_HOME` or `local.properties`).

Tests that must run on the phone itself live in `tests/device/` (CMake, label `device`; Gradle task
`framegenDeviceTests`, group `device`). See `tests/device/README.md`.

A new setting needs a line in `tests/device/render/config.cpp` and, if it applies live, a phase in `live.cpp`; the
unit tests in `contract/` compare the names and values the app saves with those the engine reads.

## Architecture

- **App**: module `:app` (Compose UI). Settings are written to `files/config/<package>` as Java `Properties`.
  Packages under `com.yassernull.robiangameturbo`, laid out as in the Shappky project: `App.kt`;
  `core/` (logic: `preferences` saved settings, `managers` root, sysfs, Shizuku and locale, `graphics` AA, MSAA,
  upscaler, texture and frame blending options, `framegen` test screen settings, `virtual` virtual environment,
  `patch`, `embed`, `trace` Tracer); `data/models`; `services/` (overlay service, Shizuku user services and their
  AIDL) with `services/overlay` (floating controls, counter); `ui/activities/<screen>/` (`events`, `sections`,
  `segments`), `ui/components`, `ui/dialogs`, `ui/menu` (in-game menu), `ui/theme`.
- **Vendored trees** sit at the top of the repo, next to `app/` (no `third_party/`): `blackbox/`, `arm32-runtime/`,
  `dobby/`, `lsplant/`, each with its `UPSTREAM.md`.
- **Virtual environment**: `blackbox/Bcore` (ndk-build, `Android.mk`), defines `ENGINE_TARGET_VIRTUAL=1`.
- **Magisk module**: `module/` (CMake, Zygisk API v4), defines `ENGINE_TARGET_MAGISK=1` (`-DENGINE_TARGET=MAGISK`).
- **Shared graphics engine**: `engine/` — ONE code base for both targets
  (GPU identity, reduced resolution, FPS caps, upscaler, FPS counter, motion blur, frame generation).
  - Never copy engine files per target. Both builds read the file list from `engine/SOURCES.txt`.
  - `engine/target.h` selects the target and exposes **capability macros**
    (`ENGINE_HAS_LIVE_CONFIG_FILE`, `ENGINE_HAS_FPS_FILE`, `ENGINE_DOBBY_TYPED_HOOK`). Branch on capabilities, not on target names.
  - Control API is `robian::engine` (`engine.h`); hooks go through `hook.h` (hides the two Dobby `DobbyHook` signatures).
  - No JNI in the engine. The JNI bridge lives in `Bcore/.../Utils/VirtualEngineJni.cpp`; the module host is
    `module/native/src/engine_host.cpp` (companion process reads the profile and sends it to the app process).
- Target-specific host services stay in their target (module: property/cpuinfo spoof, Java display hooks via lsplant;
  virtual: BlackBox hooks).
- No LSFG / NullFG anywhere; do not reintroduce them.

## Key Config

| Setting | Value |
|---|---|
| Gradle | 9.4.1 |
| AGP | 9.2.1 |
| Kotlin | 2.2.10 |
| minSdk | 23 |
| targetSdk / compileSdk | 36 |
| Java | 17 |

## Dependencies

Version catalog at `gradle/libs.versions.toml` — always add new deps there.

## Notes

- What Play does is an app setting (`LaunchMode.forPlay`); Auto takes the root module when `RootModule.isRunning` (the module itself
  says so in the app's process: installed is not enough), then the virtual screen (`OverGameService`, Shizuku), then the virtual
  environment. A long press asks (`LaunchDialog`). The module joins only a game the app opened (`RootLaunch`, `launch_gate.h`) or one with
  `AUTO_START`, and then always applies its settings.
- Every screen is full width: lay it out with `appScreen` (back arrow, title, scrolling content) or, for a custom
  layout, `screenPadding()` from `ui/components/Screen.kt`. Never pad with `safeDrawing` or a cutout inset.
- Settings apply live in the module too: its companion watches the profile and passes changes to the running game
  (`watchLiveProfile` in `module/native/src/settings.cpp`). Only those in `START_KEYS` need a game restart.
- In-game menu: `ui/menu/` (sections, looks), shown by `FloatingControls` in a window of its own, where dialogs
  and other windows cannot open: use `MenuDialog`. A setting that needs a restart goes in `START_KEYS`.
- The menu's Blur and Glass background is a still picture of the game, taken as the icon is touched
  (`GamePicture` in `engine/java`, asked through files beside the profile; the module's companion relays them).
  It never changes while the menu is open: do not bring back a live window blur.
- `FloatingControls` serves two hosts: `VirtualOverlayService`, and `core/embed/EmbeddedMenu` in games patched by
  `tools/apk_patch`, which loads the app's APK. What a patched game cannot do is greyed out with `GameMenuHost.patched`.
- `core/patch/` is the same tool in the app ("Patch a game" on the home screen). A change to what a patched game gets goes into
  both it and `tools/apk_patch`; `GamePatcherTest` compares their output.
- The floating counter and the menu read `files/config/<pkg>.fps.<pid>`, published only while `VIRTUAL_FPS_OVERLAY` or
  `VIRTUAL_FPS_REPORT` (set while the menu is open) is on.
- The crosshair (`services/overlay/Crosshair.kt`, its window in `CrosshairWindow.kt`) is drawn by the app, not the engine: over every
  game `FloatingControls` serves. Its window takes no touches and keeps within Android's opacity limit over another app's game.
- The log and injection switches, the trace rules included, are each game's own (`HookSwitch`, `files/config/switches/<package>/`),
  in its settings and the in-game menu only: never in the app settings.
- `engine/shaderdump` saves every shader a game gives the driver in a private folder while `VIRTUAL_SHADER_CAPTURE` is on;
  the app exports it as a zip. It is called from RenderLog's wrappers; a new function that carries shaders goes into
  `SHADERS` in `tools/render_log/generate.py`.
- `engine/shadermods` changes a game's shaders as the player's mods say, in the same wrappers (`MODS` there). The app
  makes one file of each mod for it (`core/shaders/ShaderPlan.kt`); the two must agree on the format, which the tests of
  both check on `tests/device/shadermods/example`.
- A mod's own full-screen passes and textures are `engine/shadermods/passes.cpp`, called from `take` in `scene.cpp` (before the
  interface) and from the swap in `engine/screen/egl.cpp`.
- The Shaders section (`ui/components/ShaderModsSettings.kt`) is one for a game's settings and the in-game menu, behind
  `ShaderModsHost`. A mod is data from strangers: `ShaderPackage` takes only what it knows and refuses native and compiled
  code, sources outside GitHub and GitLab, and mods of other games. What an author may write is in `docs/shader-mods.md`.
- Only an activity gets a file from the phone's picker, and the menu has none: `PickFileActivity`, one in the app and one in
  `tools/apk_patch/java` for a patched game. The work itself is in `ShaderJobs`, which goes on when the menu closes.
- `CpuTuning` changes the CPU with root while a game runs and puts the phone's own settings back after it.
- Screen recorder: `engine/recorder/` (see its README) and `core/recorder/`. The app always records the whole screen
  through Android's screen capture; in a game of the virtual environment or the module the engine records what the
  presenter shows too (`VIRTUAL_RECORDER` routes every game's windows through it from its start, and
  `VIRTUAL_RECORDER_SESSION` starts and stops a recording), and the app puts the two together after the recording. Its settings are the app's (`RecorderConfig`, in the app settings, never in a
  game's settings or the in-game menu), copied into the game profiles for the engine. Settings only the app reads are
  `appOnly` in `SettingsContractTest`.

## Git

- Work on `dev`. Do not create new branches unless asked.
- Commit messages must be generic: describe the change, never name a branch (no "Merge branch 'x' into dev" style titles).
