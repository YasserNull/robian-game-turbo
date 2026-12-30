# Screen recorder

The app's own recorder. Every recording has the whole phone, which the app records through
Android's screen capture (`core/recorder/ScreenRecorder.kt`) at the display's rate, with the
status bar, the floating menu, other apps and the phone's sound in it. Each game of the virtual
environment or the module that is in front while it runs, from the start or opened after, is
recorded by this folder too, as a session of its own: every frame the presenter shows, the generated
ones too, so 240 or 300 fps are all kept, above the display's rate. A patched game keeps its
profile in its own data, so only its screen is recorded.

After the recording stops the app puts the game's frames into the screen's
(`ScreenComposer`), then blends them down to the rate a video site plays (60 fps,
say), where it has as long as it needs.

## In the engine

- **One place to take frames from.** While `VIRTUAL_RECORDER` is on, game windows
  go through the frame generation presenter even with the generator off (it then
  shows each frame once: `presenterWanted()` in `screen/internal.h`). GLES and
  Vulkan games, in the virtual environment, a patched game and the module, are all
  recorded at the same point: `Session::present()` and each extra shown by the
  part loop (`framegen/output.cpp`, `framegen/show.cpp`). The window is chosen
  when the game makes its surface, so the app turns it on in every game's profile
  before the game starts.
- **Copy.** Each shown frame is blitted on the GPU into one of six
  `AHardwareBuffer`s, with a fence. The game never waits for the encoder, on
  the CPU or on the GPU: a buffer the encoder still reads is skipped (its fence
  is only polled), and with none free the frame is dropped and counted
  (`frames_dropped`).
- **Encode.** A thread with its own EGL context draws the copies into the
  `AMediaCodec` input surface with their presentation time. Above the encoder's
  limit (`VIRTUAL_RECORDER_ENCODE_LIMIT`, set by the app from the codec's
  capabilities) frames are averaged into the limit live, so nothing is lost.
- **File.** `Mp4` writes parts of about 30 s, each from a key frame
  (`video-000.mp4`, ...), so a crash loses one part at most.
- **Sound.** The game's own sound is taken where it hands it to Android: AAudio
  callbacks and writes, and OpenSL ES buffer queues (`audio.cpp`), mixed to 48 kHz
  stereo AAC in the same file. Sound a game plays through Java `AudioTrack` is not
  heard. The microphone is the app's (`MicRecorder.kt`), in a file beside it.
- **Library calls.** Media and hardware buffer functions are looked up with
  `dlsym` (`media.h`), so the engine still loads on Android versions without them.

## Pause and mute

`VIRTUAL_RECORDER_PAUSED` and `VIRTUAL_RECORDER_MUTE_GAME` are written by the app's controls (the
notification, the buttons around the floating icon). A recording's clock (`timeline.h`) leaves the
paused time out: no frame or sound is taken then, and what follows moves back by it. The pauses go
into `meta` as `pause=fromUs toUs` lines, which the app cuts from the microphone and the front
camera, recorded beside it on the phone's own clock.

## Start, stop and folders

- `VIRTUAL_RECORDER_SESSION=<epoch ms>` starts a recording, an empty value stops
  it, and no line keeps what runs. An id older than 15 s is never started, so an
  old profile cannot start one when a game opens again.
- Recordings go to `recordings/<id>/` beside the profile folder: the app's files
  in the virtual environment, and `/data/user/<u>/<package>/files/robian/recordings`
  in the module, which the app copies out as root and deletes.
- `meta` holds the start time, size, frame counts and one `part=` line per part;
  `done` appears once the files are closed. The screen's part is laid out the same
  way in `screen/` inside the recording's folder. A game's first session has the
  recording's own id and is its folder; a later one has its own id, and once
  closed it is moved (or copied from the module's game) into `game-<id>/` inside.

## In the app

`core/recorder/`: `RecorderSettings` (keys and options), `RecorderConfig` (the settings,
one set for the whole app in `files/recorder/settings.properties`, set in the app's
settings; what the engine reads is copied into every game's profile, and into a game's
again before it starts), `RecorderControl` (start, stop, pause, mute, countdown, limits,
leaving the game), `RecordingFinisher` (sound, `ScreenComposer`, `FrameBlender`,
`PictureInPicture` for the front camera, `mergeTracks`, `RecordingOutput` to the chosen
folder or Movies), run by `RecordingService`. The screen's recording is the master: its
clock is the video's, and the engine's times are put on it from the two `start_ns`
(CLOCK_MONOTONIC) and each one's pauses (`RecordingMeta.timeOn`). A game's sound is its
engine's; the screen takes the phone's sound with those games left out (the app's own uid,
which the virtual environment's games play as, and each module game once its engine
records it: Android takes that on a new capture, which goes on in the same track). A recording starts from the app's settings, the home screen's
button, the Quick Settings tile (`ScreenRecorderTileService`, always active, with the app
open or not) and stops from them or the notification. `RecordingService` keeps the
recording's notification with its controls and its time (a live update on Android 16),
and a list of recordings to save (`files/recordings-to-save`), so one whose saving was
cut off is saved the next time the app opens. For the whole screen, Android's answer
goes to the service at once, while its question is still in front: a foreground start
later, from the background, could be refused. While a recording runs there is one
floating icon on screen. In a game it is the game's own: a tap shows pause, mute and stop
on a slanted arc around it (`RecordingButtons`; the icon first moves in from an edge where
they would not fit), two quick taps open the menu. Anywhere else it is the recorder's own
(`RecorderBubble`), which only has those buttons and makes way when a game's icon comes
(`GameIcons`). A patched game's icon runs in the game's process: the app tells every
patched game installed about the recording every second, with its own pending intents for
the controls (`RecordingBroadcast`, `RemoteRecording`), and the game's icon says while it is
shown. The recording's time is one of the floating
counters (`OverlayItem.RECORDING`), off at first.

`ScreenComposer` makes a frame at each frame of either recording. Each screen frame is
held against the game's last four frames in blocks of 8 pixels: the frame the screen
shows is among them, a little earlier. A block like one of them shows the game, and the
game's newest frame is used there, at its full rate; a block like none of them has
something over the game, and the screen's frame is used there, a block more around it.
With no game frame in the last 100 ms (the game is behind another app, or closed), the
screen's frame is used as it is. A game in another shape than the screen's is looked for
fitted to its width or height, at either end or the middle, and the place most like it is
used; it is looked for again every 30 screen frames and when another game's frames come.

`FrameBlender` makes each output frame the average of the frames shown in its
shutter window, weighted by how long each was on screen, in linear light where
the GPU can render to half floats.
