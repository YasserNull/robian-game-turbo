# Engine inside a game's APK

Puts the shared graphics engine and the app's own in-game menu into any game's APK, or into
a game split into several (`.apks`, `.apkm`, `.xapk`). The
patched game needs neither the app, nor the virtual environment, nor root.

> [!WARNING]
> Only for offline games, games that do not check their own signature, open-source games and launchers.
> On an online game it can get the account banned.

```bash
tools/apk_patch/patch_apk.py game.apk               # writes game_turbo.apk beside it
tools/apk_patch/patch_apk.py game.apk other.apk --force
tools/apk_patch/patch_apk.py game.apks              # writes game_turbo.apks beside it
tools/apk_patch/patch_apk.py game_turbo.apk new.apk --replace-engine   # a patched game with this engine instead
python3 tools/apk_patch/test_patch.py               # tests, no Android tools needed
```

The app does the same on the phone (Android 8 and later): "Patch a game" on its home screen. That is a second
implementation, in Kotlin (`app/.../patch`); its unit tests compare what it writes with what this tool writes, so
change both together. `build_parts.py` makes the engine and the classes the app carries for it, in the app's build.

Needs Python 3.9, a JDK, and the Android SDK with build-tools, a platform and the
NDK (`ANDROID_HOME`, or `sdk.dir` in `local.properties`). Signs with
`~/.android/debug.keystore`; another key: `--keystore`, `--alias` and the
password in `ROBIAN_KEY_PASSWORD`. Use one key every time: Android only updates an
installed game signed with the same one, and uninstalling deletes its saves.

## Split games

The game stays split. Its base APK gets the menu and the manifest change, the
split with its libraries for each ABI gets the engine's, and every part is
signed with the one key, as Android demands. All else in the file, `.obb` data
included, is copied as it is.

Android does not open these files itself: install the result with an app for
split APKs, such as SAI, or unpack it and use `adb install-multiple`. Encrypted
`.apkm` files (the older kind) cannot be read.

## The menu

It is the app's: the same classes, icon and texts, taken from the app's APK. A
new setting in the app's menu is in the next patched game by itself. The tool uses
the app's last build in `app/build/outputs/apk`; when its sources changed since, it
first builds the app (`assembleDebug`). Another one: `--app app-release.apk`, which
is smaller, as a debug build adds about 14 MB to a game.

It runs in a process of its own (`:robian_menu`), over the game, as long as the game
is on screen. The game's `Application` is not started there (Android 9 and later).
On its first start the game asks once to draw over other apps. If that is refused,
the menu is a window of the game's activity instead.

While the app is installed and records, the icon also controls its recording, as in the
app; a game patched before that needs patching again.

Greyed out, as nothing in a patched game can do them: device and CPU identity, DPI,
touch sensitivity, and what needs root. The engine is compiled from the current
sources each run.

## What it changes

- `AndroidManifest.xml`: one provider for each process the game has activities
  in. Android creates it before the game's code, so the engine hooks the
  graphics calls before the first frame. The compiled file is edited directly.
  It also gets the menu's service, an activity without a window of its own that opens
  the phone's file picker for the menu's Shaders section, `SYSTEM_ALERT_WINDOW`, a
  component factory that hands everything to the game's own one, if it has one, and the
  app in its `<queries>`, so the menu can reach it on Android 11 and later. With
  `--replace-engine` it gets only what it lacks of these.
- A DEX file (`java/`), the library for the ABIs the game has, and the menu
  (`assets/robian/menu.gz`), which is unpacked on the first start (about 50 MB).
- Everything else stays at its byte offset. The old signature goes.

Settings are kept for each game in its private files (`files/robian/config`). The menu's
look, theme and color, the sizes of the menu and of its icon, and the icon's picture, are the same in every game: where the app is installed, the
menu reads them from it and keeps a change there (`MenuSettingsProvider`). A picture for the
icon is chosen in the app's own file picker (`IconPickerActivity`), so only there.

## Limits

- ARM only, and the engine needs Android 7. A base APK of a split game alone is
  refused: pass the file with all parts.
- A game that checks its own signature may refuse to start. This tool does not
  get around that.
- At a lower resolution, touches of games that read them from their views are
  scaled by the size the engine sees the game draw at. Not tried in a game yet.
- The menu in a process of its own has been drawn on a phone from its package, but
  not yet over a patched game.
