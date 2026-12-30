# Every feature on every way to draw

Runs the whole engine, with its hooks, in small games that draw one known
picture, and looks at the pixels of each frame that reaches the display (an
`ImageReader` stands in for it). No app, no root, nothing shown on the screen.

```sh
tests/device/run.sh --suite=render                     # all, some minutes
tests/device/run.sh --suite=render --only=vulkan/      # one kind of game
tests/device/run.sh --suite=render --only=/generator   # one feature on all of them
tests/device/run.sh --suite=render --list
```

| Name | Draws with |
|---|---|
| `gles1`, `gles2` | OpenGL ES 1.1 (fixed functions), 2.0 (shaders) |
| `gles3.0` to `gles3.2` | off screen first, then a copy; compute shaders from 3.1 |
| `vulkan`, `vulkan-own` | the system's loader; a second copy the game opens, as for a GPU driver of its own |
| `gles3.0-window`, `vulkan-window` | a NativeActivity game that sizes itself by its window (`ANativeWindow_getWidth`) only |
| `vulkan-turned` | the same, its surface made before the display rotates; the generator may show up to four frames at the old size meanwhile |
| `vulkan-arguments` | a NativeActivity game that renders at the size in its launch arguments and maps its touches from the window itself (the GTA V port) |
| `cpu` | no graphics API: pixels written into the window |
| `hwui` | Android's own drawing: launchers, dialogs, 2D games |
| `hwui-over` | the same over a running OpenGL ES game: menus and buttons |

`<game>/live-<case>` (`live.cpp`, `--only=/live-`) changes the settings of a running game, as the menu does,
and checks the frames of each phase: the generator off and on again, also over a new surface, its mode and
options, the upscaler, the colors, the game's frame cap, and an empty profile. A setting that applies live
needs a phase there. Switching the upscaler with the generator on may show one frame of the wrong size;
the case then says so, and fails on more.

`render_config_test` (`config.cpp`) needs no game: every setting the engine reads live, its limits, and its
default once it is gone. A new setting needs a line there.

`touch/<game>/<feature>` puts real touch events in the input queue of the games
above and reads them as the game does. Each finger, divided by the size the game
was told, must be the part of the window where it was put, and the density must
keep the controls' size: whatever the engine answers a game, its answers have to
agree. A new way of telling a game its size needs a game in `kTouched`.

```sh
tests/device/run.sh --suite=render --only=touch/      # under a minute; run after any change to sizes, density or touches
```

Desktop OpenGL has no driver on Android. Games that need it bring a translator
to OpenGL ES or Vulkan, and that is what the engine then sees.

Each case is a process of its own, so a crash is one failure. It checks that
the picture is whole and the right way up, no frame is lost, generated frames
come, the size drawn and shown is right, a cap holds, blended edges, colors,
MSAA, texture level and GPU name are as set, and that the game cannot see the
engine's own framebuffer or viewport. `[ SKIP ]` means that a feature does not
exist for that kind of game; the picture is still checked. A new setting needs
a line in `features()` in `main.cpp`.

`hwui` needs Android 10 and `touch` Android 13, both a JDK and the Android SDK, as `app_process` runs them.
`record` checks that a screen recorder gets the generated frames. It needs Android 14 and adb connected to this
phone. It records a display of its own, not the screen, and works while the phone sleeps.
The `recorder` features are the app's own screen recorder: the run starts a session, stops it as the app's
Stop does, and checks that the engine ended the recording with its frames (more than drawn, with the
generator) and a video file in it.
The upscaler is told apart by its size only; how good it looks is `framegen/`'s
work. Not covered: an OpenGL ES game when the display rotates, HDR, several windows of one game,
touches that a game takes from its Java views (`JavaTouches`, `TouchSpace`): they need a real window.

Leave the phone alone meanwhile: cases that count frames (`generator-*`, `everything`) fail when
something else keeps it busy. Run those again alone with `--only=… --jobs=1` before believing them.
