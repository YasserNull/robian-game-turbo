# Screen recorder

The app's own recorder. It takes every frame the presenter shows, the generated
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
  `AHardwareBuffer`s, with a fence; nothing waits on the CPU. A full ring drops
  the frame and counts it (`frames_dropped`).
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

## Start, stop and folders

- `VIRTUAL_RECORDER_SESSION=<epoch ms>` starts a recording, an empty value stops
  it, and no line keeps what runs. An id older than 15 s is never started, so an
  old profile cannot start one when a game opens again.
- Recordings go to `recordings/<id>/` beside the profile folder: the app's files
  in the virtual environment, the game's `files/robian/` when patched, and
  `/data/user/<u>/<package>/files/robian/recordings` in the module, which the app
  copies out as root and deletes.
- `meta` holds the start time, size, frame counts and one `part=` line per part;
  `done` appears once the files are closed.

## In the app

`core/recorder/`: `RecorderSettings` (keys and options), `RecorderControl`
(start, stop, countdown, limits), `RecordingFinisher` (sound, `FrameBlender`,
`mergeTracks`, `RecordingOutput` to the chosen folder or Movies), run by
`RecordingService` for the virtual environment and the module, and inside a
patched game. `ScreenRecorderTileService` is the Quick Settings tile.

`FrameBlender` makes each output frame the average of the frames shown in its
shutter window, weighted by how long each was on screen, in linear light where
the GPU can render to half floats.
