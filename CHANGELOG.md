# Change Log

## 2.0.0

### Added

**Screen recorder**

- Record the whole phone, with the status bar, the floating menu and other apps. Start it from the home screen's record button or a Quick Settings tile, and choose how it records in the app's settings.
- In a game of the virtual environment or the module, the recording also keeps every frame the game shows or frame generation makes, even above the screen's rate. In a patched game only the screen is recorded.
- Frame blending merges those frames down to the rate you choose, such as 60 fps, once the recording stops. You can keep the original file too.
- Choose the resolution, frame rate, codec (HEVC, H.264 or AV1), quality or bitrate, and how often there is a key frame.
- Record the phone's sound (Android 10 and later), the microphone, both or neither, in one track or two, with a volume for each. The microphone can reduce noise and cancel echo.
- Put the front camera's picture in a corner of the video, show your touches (needs root), and save the video landscape or portrait.
- Pause, resume, mute and stop from the buttons around the floating icon or from the notification. The recording's time can be shown as a floating counter.
- Set a countdown, a limit of time or size, and what happens when you leave the game or the screen goes off.
- On Android 14 and later with Shizuku running, a recording starts without Android's screen sharing question.
- A new Recordings screen, opened by holding the record button: play, rename, share or delete recordings, see their details, and stop or retry a saving. A recording plays over the whole screen, with a pause button and a bar to move through it. One deleted in another app leaves the list, which you can also pull down to read again. A saving that was cut off goes on from where it stopped.

**Shader mods**

- A new Shaders section in a game's settings and the in-game menu: import a mod that changes how a game draws, turn it on and change the settings its author gave it. Mods are zip files made for one game, and the app comes with none.
- Mods can change the game's own shaders, draw effects over the whole picture, bring their own textures, use the last frame, and add a moving sun and moon with true shadows.
- To make a mod, capture a game's shaders and export them as a zip. The guide is in `docs/shader-mods.md`.
- A shaders log in a game's Logs & debug shows what each mod did, and why something did not happen.

**Frame generation without changing the game**

- Hold Play on a game and choose "Virtual screen". The game stays on your screen, runs unchanged and gets your touches directly, and the generated frames are shown over it. It needs Shizuku and Android 14 or later.
- The floating menu and counter work there too. Settings that need code inside the game are greyed out.

**Games and menu**

- Choose what Play does in the app's settings: Auto, the root module, the virtual environment or the virtual screen. Auto takes the root module if it runs, then the virtual screen if Shizuku runs, then the virtual environment.
- A crosshair in the middle of the screen, in its own section: 30 shapes, with a slider each for the shape, the color and the size.
- Add a game to the virtual environment from an APK file, without installing it on the phone.
- Choose the size of the in-game menu, and the size, transparency and picture of the floating icon. Patched games share these settings with the app.

### Changed

- The Play Store and Google Play services are ticked by themselves in the app picker when they are on the phone, as games sign in and buy through them.
- Unticking a game in the app picker and pressing Save now removes it and its data from the virtual environment. The app asks first, and the game installed on the phone stays.
- Frame generation: Force keeps all the extra frames of the multiplier when game frames are lost, where it could drop to about the screen's rate.
- Frame generation: less delay on 60 Hz screens, and fewer late frames where the screen has no free buffer.
- Patch a game again to get the new icon and menu settings, the recording's buttons and the Shaders section in it.

### Fixed

**Root module**

- The app now checks that Zygisk really runs the module, not only that it is installed. With Zygisk off, games were opened as if the module worked. Holding Play says what to turn on. It needs this version's module.

**Virtual environment: Google sign-in, Play Store and Play services**

- Google's sign-in screen opens and works. It could stay closed, crash, close itself or wait for ever.
- Signing in no longer fails with a network error. Google's servers refused to register the virtual device.
- The Play Store and Google's other apps see the account you signed in to, also after the virtual environment restarts. The Play Store asked to sign in again, and then said the account was already there.
- The Play Store no longer crashes as it opens or when you open one of its pages.
- Games that check their license reach the Play Store. It refused every game, which then asked to install or update Google Play.
- Purchase, account and Play Games sign-in screens give the game their answer, instead of counting as cancelled at once.
- Without a Google account, games reach the advertising ID, message tokens and Play Games. Purchases and license checks still need an account.
- Google Play services no longer crash on Android 13 and newer soon after a game starts, on phones with ultra-wideband (UWB) hardware, or while they register the device.

**Virtual environment: crashes and freezes**

- Games no longer freeze for good after Google Play services restart, and a game that closed opens again.
- Games no longer crash when they ask to be told of screenshots or screen recordings, such as Roblox, or ask for their game mode on Android 12 and later.
- Apps no longer crash when they offer saved logins, such as Instagram, receive a Firebase message, read the SIM card's details, ask about the phone's users, or note the use of a permission.
- Apps made for Android 13 or older that load code from a file no longer fail on Android 14 and later.
- When Android refuses a request, or no app can open a link, the app gets an error it can handle instead of crashing.

**Virtual environment: things that did nothing before**

- Alarms work, so a game can notify you later, for example when your energy is full, even when it is closed.
- Notification buttons and a game's messages to itself reach the game, and start it when it does not run. Notifications and widgets that open different screens no longer all open the same one.
- Games can download extra files with Android's download manager, and can keep the phone awake while they work.
- Services that apps bind to on Android 16 QPR1 and later are handed to them, and each service runs once instead of in several copies.
- Messages between the parts of a game arrive once. They came twice, or never.
- Apps are told when data they watch changes, such as the volume, and when there is no network.
- Apps can open, save and share files through a file provider, use content providers of other processes on Android 12 and later, and find the other apps in the virtual environment.

**Virtual environment: installing and removing apps**

- An install that fails says so and gives the reason, instead of passing for a success.
- Removing or reinstalling an app no longer leaves its old screens, services and account type behind.
