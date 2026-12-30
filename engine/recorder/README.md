# Screen recorder

The app's own recorder, in two modes (`VIRTUAL_RECORDER_MODE`): every frame of the game, which
this folder records, or the whole screen, which the app records itself through Android's screen
capture (`core/recorder/ScreenRecorder.kt`) at the display's rate, with the floating menu and other
apps in it. The engine does nothing in the second mode, and the second mode is what is recorded
anywhere the engine cannot: outside a game, and in a patched game, whose profile is in its own data.

In the first mode the recorder takes every frame the presenter shows, the generated
ones too, so a recording at 240 or 300 fps keeps them all. Frame blending down to
the rate a video site plays (60 fps, say) is done by the app after the recording
stops, where it has as long as it needs.

## In the engine

- **One place to take frames from.** While `VIRTUAL_RECORDER` is on, game windows
  go through the frame generation presenter even with the generator off (it then
  shows each frame once: `presenterWanted()` in `screen/internal.h`). GLES and
  Vulkan games, in the virtual environment, a patched game and the module, are all
  recorded at the same point: `Session::present()` and each extra shown by the
  part loop (`framegen/output.cpp`, `framegen/show.cpp`). The window is chosen
  when the game makes its surface, so turning the recorder on needs a game restart.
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
  `done` appears once the files are closed.

## In the app

`core/recorder/`: `RecorderSettings` (keys and options), `RecorderConfig` (the settings,
one set for the whole app in `files/recorder/settings.properties`, set in the app's
settings; what the engine reads is copied into every game's profile, and into a game's
again before it starts), `RecorderControl` (start, stop, pause, mute, countdown, limits,
leaving the game), `RecordingFinisher` (sound, `FrameBlender`, `PictureInPicture` for the
front camera, `mergeTracks`, `RecordingOutput` to the chosen folder or Movies), run by
`RecordingService`. A recording starts from the app's settings, the home screen's
button, the Quick Settings tile (`ScreenRecorderTileService`, always active, with the app
open or not) and stops from them or the notification. `RecordingService` keeps the
recording's notification with its controls and its time (a live update on Android 16),
and a list of recordings to save (`files/recordings-to-save`), so one whose saving was
cut off is saved the next time the app opens. For the whole screen, Android's answer
goes to the service at once, while its question is still in front: a foreground start
later, from the background, could be refused. While a recording runs the floating icon
stays over other apps: a tap shows pause, mute and stop around it, two quick taps open
the menu in the game.

`FrameBlender` makes each output frame the average of the frames shown in its
shutter window, weighted by how long each was on screen, in linear light where
the GPU can render to half floats.
