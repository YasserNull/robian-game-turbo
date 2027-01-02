# Frame generation

A rewrite of frame generation for the virtual environment. It shares no code
with the earlier implementation.

## Choice of algorithm

These open-source frame generators were compared for use on Android:

| Project | Method | Why it was or was not used |
|---|---|---|
| AMD FidelityFX SDK v1.1.4: Optical Flow + Frame Interpolation (MIT) | Hierarchical block matching on a luma pyramid, then a forward splat of the vectors and an occlusion-aware blend | **Used.** It needs no game data (no depth, no motion vectors), runs in compute shaders and works for any game (it is AMD Fluid Motion Frames). |
| RIFE / IFRNet / FILM | Neural networks | Far too slow on mobile GPUs at game resolutions, and too large to ship. |
| Lossless Scaling LSFG / lsfg-vk | Closed model weights driven through Vulkan | The weights are proprietary, it is Vulkan only and it costs too much on mobile. |
| NVIDIA Optical Flow / DLSS-FG | Hardware optical flow | NVIDIA hardware only. |
| FSR 3 FI with game motion vectors | Needs the engine's depth and motion vectors | A hooked game does not provide them. |

## Pipeline (GLES 3.1 compute)

1. **Capture.** The game's window is redirected into an `AImageReader`
   (`AIMAGE_FORMAT_PRIVATE`, GPU sampled). A presenter thread imports each frame
   zero-copy (AHardwareBuffer → EGLImage → external texture) once its acquire
   fence has signaled, and copies it while the pair before it is still on show.
   The image is released with a fence.
2. **Luma pyramid.** The frame is reduced to half-resolution luma, with up to 5
   levels. From here to step 7 the CPU does the work where it can ("The search
   on the CPU" below); the passes described are the GPU's.
3. **Optical flow.** For each level and each direction (previous→current and
   current→previous) the flow is computed on 8x8 blocks:
   - One 64-thread workgroup per block, with the search window held in shared memory.
   - The top level searches ±22 (level pixels; the top level is 16 source
     pixels per level pixel, so a 20-30 degree turn per pair stays inside the
     window). Lower levels search ±3. The top radius was raised from ±8 when
     large per-pair camera turns (10 fps gameplay) fell outside the old
     window; adding a coarser pyramid level fixed reach too but regressed the
     fast-pan scene.
   - A lower level starts from the best of twelve vectors: the level above at
     this place and at nine neighbours up to two blocks away, no motion, and
     the camera of the pair before. A small or fast shape is often found
     in a neighbour only.
   - A smoothness penalty is added (λ = 4).
   - The finest level gets parabolic sub-pixel refinement.
4. **Filtering.** A 3x3 vector median is applied.
5. **Camera model.** One workgroup fits a global homography of the pair from
   the median flow: blocks whose best match costs more than 12 are skipped,
   and the fit needs at least 48 of the 256 sampled blocks. It is stored in a
   7x1 RGBA32F texture (forward rows to the current frame, backward rows to the
   previous one, and the valid/inlier ratio) and read by the next pass. A
   turning camera moves up to twice as fast at the screen edges as at the
   centre and bends rows, which no single translation/pan model describes;
   the homography seeds the flow search, fills occluded blocks near the edges,
   is a candidate for the per-block decision, and is evaluated per pixel at
   phase t in the final pass. A free 8-degree fit is close to a rotation but
   its perspective terms drift; when it explains almost as many samples as the
   free fit, its rows are orthonormalised (Gram-Schmidt) and the rotation
   family is used. For camera-decided blocks above about 3.4 degrees per frame
   the final pass then samples both real frames along the exact rotation arc
   instead of one linear pixel vector; smaller turns keep the linear path,
   which is slightly more accurate there. The rotation flag is stored in the
   camera texture beside the inlier ratio. The fit rides on the once-per-real-frame analysis
   and every in-between frame of the pair reuses it; at multiplier x1 the
   analysis (and so the fit) is skipped, like the rest of the flow.
6. **Scene statistics.** One pass detects scene cuts (most blocks fail in both
   directions) and estimates the dominant motion.
7. **Occlusion fix.** A block that fails the forward/backward consistency check
   takes the confirmed 5x5 neighbour closest to the dominant motion.
   Still tiles: 16x16 tiles whose half-resolution luma did not change are
   marked once per real frame.
8. **Per in-between frame.** The heavy search runs on a small part of the
   frame; the full-resolution pass is light:
   - Vectors are splatted to time t with `atomicMax` on (confidence, block) keys.
   - A resolve pass fills holes.
   - Every 16x16 tile is classified as still, uniform motion (both fields
     agree over it and its 8 neighbours) or complex.
   - The motion decision is made per 4x4-pixel block (1/16 of the pixels), in
     complex tiles only; other blocks take their tile's answer. It scores the
     candidates against the luma of both frames: forward, backward, the most
     different neighbour of each, zero, and the forward and backward fields
     blended over the four nearest cells (overlapped block motion
     compensation, so pans and zooms have no 16-pixel block edges).
   - Occluded blocks take the side that sees them. A block no candidate
     explains blends both frames along its best vector. Taking the nearer
     frame alone changed all those blocks at t = 0.5 at once: one jump per
     real frame.
   - Every 2x2 pixels pick a vector (`kPick`): the tile's in uniform tiles,
     in complex ones the block's decision, the most different neighbour
     block's, zero or the camera model, whichever matches best. The lumas it
     compares have half the resolution, so a pick per pixel told no more.
   - The final full-resolution pass warps with the pick: four colour reads a
     pixel, a pixel that is the same in both frames stays as it is. Picking in
     this pass took 10 to 26 reads a pixel and most of the GPU time.
   - Camera-decided blocks of a strongly turning frame sample the previous and
     current frames through the exact rotation arc, not the linear block
     vector.
   - Static pixels (HUD) are copied exactly, except where something passes over
     them between the two frames. A line, a letter or the ring of the black hole
     test that moves further than it is wide leaves both frames showing the same
     background at its in-between place, and used to vanish there. Such a pixel
     takes the passing content when both ends of the vector show the same thing,
     it differs from the pixel, and each end shows the pixel's own colour in the
     other frame. The last condition keeps a HUD in front of a moving scene.
   - Scene cuts show the nearer real frame: more than 65% of the blocks find
     no match (80 to 90% between unrelated frames of a driving game) and less
     than 35% of the sampled blocks follow the camera model.
   - So do pairs the search lost: more than 30% of the blocks find no match and
     less than 42% of the vectors are confirmed by the other direction. In a
     driving game at 7 to 14 fps the camera went from the side of the car to
     its back within one pair (21% confirmed) and the in-between frames were
     torn. Pairs that interpolate well confirm 44 to 88%. Such a turn then
     shows the game's own rate, and its copies still count as generated.
   - Blocks without a match below these limits are interpolated with the vectors
     around them. Showing the nearer real frame from 30% on turned most
     in-between frames of a game at 10 to 25 fps into copies of real ones
     (20 to 35% of its blocks find no match, up to 46% with a game frame
     skipped): many frames, no motion.
9. **Pacing.** Every refresh of the display gets a frame of its own, at a
   constant delay behind the game (`Playout` in `pacing.h`):
   - The game's frame rate comes first: it is never paced to the display and
     never waits for the presenter.
   - Frames are queued one at a time, three refreshes before their own (two
     below 100 Hz, `Playout::aheadRefreshes`), with
     `eglPresentationTimeANDROID` on the vsync grid read back with
     `EGL_ANDROID_get_frame_timestamps`. They used to go out as one burst per
     real frame: with swap interval 0 Android keeps one frame waiting and
     replaces it with the next one queued (`BufferQueueProducer::queueBuffer`),
     so the display got the first two or three and the last. In the pacing
     test a 15 fps game gets a new picture on 25% of the refreshes from
     bursts and on all of them this way.
   - A window with too few buffers for three frames ahead holds the presenter
     in its swap until the display frees one, and the frames after it come
     late. Once more than two timed swaps a second wait over half a refresh,
     frames go two refreshes ahead at most for the rest of the session (the
     log says `Frames queued 2 refreshes ahead at most`).
   - The rate is the one the display really runs at (`DisplayRate`, read from
     `EGL_COMPOSITE_INTERVAL_ANDROID`), up to the one asked for. Android may
     run a 120 Hz display at 60. On a real layer of an Adreno 750 phone, 120
     frames a second then showed 60, and at 60 Hz with three refreshes ahead
     31 of 60 were shown; two ahead showed all of them.
   - A real frame is shown a constant time after the game queued it: the 85th
     percentile of what the last 32 pairs needed for their first in-between
     frame to be on time. In-between frames follow the content's own time, so
     uneven game frames do not show as uneven motion. The log line `playout`
     tells how many frames came on their refresh, late or never.
   - The reader holds two images. A frame that finds it full waits in its
     queue, and the game's next frame replaces it. It is taken in as soon as
     the image before it goes back, not when the next frame wakes the
     presenter. In the pacing test a 29.4 fps game whose frames finish 35 ms
     after their work lost 6 of them a second before that, and none now; the
     longer pairs had also raised the delay, from 124 to 136 ms. What stays of
     the delay is mostly the game's own GPU time (`game frames drawn ... ms
     after their present` in the `playout` log line).
   - The `path ms` log line splits the time of each real frame shown, from
     its queue time (the image's timestamp) to when it was taken from the
     reader, to its present, to the display (`EGL_DISPLAY_PRESENT_TIME`). Through a
     virtual display the queue time is the system's, once it has composed the
     screen, not the game's.
   - By the log, Android shows these frames in order, one a refresh, so with
     a frame for every refresh a late one pushes all after it back for good
     (GTA at x9 and x16: 38 frames a second on their refresh, 81 one later,
     none lost). Every pair's first frame then looked late too, and the start
     rose to its maximum: as many refreshes as frames are queued ahead, and
     three quarters of one (31 ms at 120 Hz, 46 at 60). `Backlog` leaves one in-between frame out so the
     queue catches up, less often when it falls back again. In the pacing test
     a 25 to 35 fps game goes from 99% late frames or more to under 10%, with 7
     to 15 ms less delay, for a few repeated pictures a minute. A GPU too slow
     for the first frame to be on time gains nothing.
   - A pair taken in late still starts on the next free refresh, down to two
     refreshes ahead (`kLeadRefreshes`): its first frame may come late, but no
     refresh is given up in advance.
   - Without Force and with a cap up to 120 or the display's rate, no more frames are drawn than
     the display has refreshes. With a higher cap, or none, the rest of the
     multiplier is drawn too (`Extras` in `pacing.h`), up to four frames a
     refresh. Force ignores the display's rate whatever the cap: it draws as many
     a refresh as the multiplier needs, from the start, also where the game alone
     fills the display. The display shows one picture a refresh whatever is drawn: with
     frame blending on the frames of a refresh are averaged into it, over the
     part of the refresh its shutter sets; with it off only the last one is
     seen. Where the game alone fills the display, they lie in the time before
     the real frame (`Extras::mergeOffset`): laid around it, 3 of 5 were the
     real frame again. They come one more a refresh at a time, none on a pair's first
     refresh, as long as the presenter keeps up.
   - Keeping up (`KeepUp` in `pacing.h`), also with Force: a presenter behind
     the game loses game frames before it takes them in, and then interpolates
     between pictures far apart, late, while the game's own counter still shows
     its full rate (Stardew Valley and Hollow Knight at x16 without a cap:
     pairs 130 to 180 ms apart, touch 220 ms late). Game frames lost, not GPU
     timers, which miss most of the work on an Adreno 750, set the load:
     extra frames go first, then every second and third game frame while a
     pair spans 58 ms at most, then every other in-between frame down to x2,
     then real frames only. Extra frames also go when they slow the game itself
     by more than 20%. It climbs back a step at a time, after a wait that
     doubles when a step fails within 15 s. In the pacing test, where the game and the engine
     share the GPU, a 60 fps game that needs 3 ms a frame goes from 17 frames
     taken in a second to 33 and from 194 ms of delay to 62. The log says
     `Keep up:` at every change.
   - Generated cap ("Max generated frames", `VIRTUAL_FRAMEGEN_MAX_GENERATED`):
     the most generated frames a second, 120 by default, 10 to 244, or no cap
     (`max`). The game's own frames do not count (`GeneratedCap`): a game at
     30 fps under 30 gets x2, under 60 x3, and under 10 every third pair gets
     one. A pair without one skips the analysis, and its real frame keeps its
     place in the same timeline. The display's rate still limits both together.
   - The presenter asks for a high-priority GPU context
     (`EGL_IMG_context_priority`), so its short passes run ahead of a
     game's long frame on a saturated GPU. The driver may grant less; the
     log reports the granted level.
   - When the presenter is behind, frames whose refresh has passed, or that
     leave no room for the in-between frames of a longer pair, are left out;
     they are never queued as a catch-up burst.
10. **Output effects.** Motion blur and frame blending (`../MotionBlur`) run on
   every frame the presenter shows, real and generated, just before it is
   queued (`setOutputEffects`). They are timed by when each frame is due on
   the display, not by when it was drawn. They do not run on the game's
   frames while a session is active: a blurred or blended source would
   smear the images the motion is estimated from. Frame blending merges
   frames that come faster than the display into the one it shows; the
   presenter does that itself for frames it generates (9).
11. **Color correction** (`setColorCorrection`) is part of the last draw of
   each frame (`kShown`), so it costs no pass of its own and reads nothing
   back from the window. The game's frames come in uncorrected, whatever API
   it uses: a low gain or saturation would leave the motion search less to
   match. The function is the one the direct paths use
   (`../effects/color_shaders.h`).

## Changes from the reference

- Ported from HLSL/D3D12 to GLES 3.1, with mobile-sized groups and a half-resolution flow.
- A scene-cut hold replaces the cross-fade.
- An exact path for still pixels keeps HUDs sharp.
- A dominant-motion fill for occluded blocks replaces zero or garbage vectors.
- No back-pressure on the game: it never waits for the presenter.

## The search on the CPU

Steps 2 to 7 took most of what generation costs a game that fills the GPU. On
64-bit ARM the CPU does them instead (`cpu_motion.h`): the same search in NEON,
with whole numbers, and motions in steps of 1/32 of a half-resolution pixel.

- With the copy of a game frame the GPU writes the frame's half-resolution luma
  into a buffer (`kPack`). A thread of its own (`FrameGenMotion`, and one helper)
  searches the pair, and the presenter puts what it found into the textures that
  step 8 reads. The search takes 5 to 12 ms a pair beside a heavy game and up to
  36 at worst: too long to hold up the thread that shows frames. When it did, that
  thread took in little more than every second game frame.
- So the presenter copies the game's next frame as soon as it is rendered, while
  the pair before it is on show, and its search is mostly done when its turn comes.
  The generator keeps three frames for that instead of two (10 MB more at
  2376x1080). A pair with the game's depth and its picture without the HUD waits
  for the pair before it: a frame's luma depends there on the pair it is in.
- In-between frames whose motion is not there in time are left out. When more
  than 30% of the pairs come late, the GPU searches the next 300, and more each
  time that happens (`CpuSearch` in `pacing.h`).
- The GPU also searches on 32-bit ARM, with the hardware motion search, and with
  the switch for the camera model, the median or the fades off.

Over the scenes of the quality tests both score about the same: 36.00 dB from the
CPU's search and 35.96 from the GPU's, 33.3 and 32.7 around moving objects. The
log line `motion searched on the CPU` tells how many pairs came in time.

The whole presenter beside a game that fills the GPU, on a warm Adreno 750 at
2376x1080 and 120 Hz (two rounds in turn, within 0.3 fps and 3 ms of each other;
the age is that of the picture on show, read back from it):

| | GPU searches | CPU searches |
|---|---|---|
| Game alone | 29.7 fps, 92 ms old | |
| Real frames only | 28.5 fps, 102 ms | |
| x2 | 22.3 fps, 168 ms | 26.7 fps, 144 ms |
| x3 | 21.7 fps, 169 ms | 25.7 fps, 147 ms |

## Validation

`src/test/cpp/framegen_quality/` runs `interpolator.cpp` on the host
with Mesa (surfaceless EGL, llvmpipe). It uses synthetic scenes with known
in-between frames (`ONLY=<substring>` filters by name, `NOISE=<amp>` overrides
the grain of the noisy scene):

- a panning background with a moving object and a static HUD;
- a fast pan;
- two objects crossing;
- a camera pan alone;
- a camera turning 3, 6, 10, 15, 20 and 30 degrees per frame (forward flight
  inside a textured sphere: edges move up to twice the centre speed and rows
  bend, i.e. a game camera turn; the large angles are 10 fps gameplay);
- the 6 degree turn under heavy per-frame grain (almost every block fails the
  match test, so the scene-cut test would otherwise replace every in-between
  frame with the nearer real one).

It prints the PSNR at t = 0.25, 0.5 and 0.75 and the time per pass. For turning
scenes it also prints an oracle: the score of an exact rotation-only
reprojection of the pair (the static HUD is copied from the first frame). The
oracle is a conservative ceiling because it samples one real frame per output
pixel, while the engine blends both.

Before and after the tile and block split, at 960x544 (x4):

| | Before | After |
|---|---|---|
| PSNR, pan + object + HUD | 37.5 dB | 38.1 dB |
| PSNR, fast pan | 32.6 dB | 32.9 dB |
| PSNR, two objects crossing | 32.8 dB | 33.4 dB |
| PSNR, camera pan | 40.2 dB | 41.9 dB |
| Analysis, per real frame | 35 to 45 ms | the same, within run-to-run noise |
| Per in-between frame | 26.8 ms | 10 to 11 ms |

A plain blend scores 20.8 to 28.0 dB on the same scenes. llvmpipe renders on
the CPU, so the times are only relative to each other. At 1282x582 the time
per in-between frame went from 34.0 ms to 14.2 ms.

The camera model was measured the same way, against the same binary built
from the commit before it (mean over t, 960x544 x4, llvmpipe):

| | Before | Camera model |
|---|---|---|
| pan + object + HUD | 37.86 dB | 37.77 dB |
| fast pan | 32.70 dB | 33.15 dB |
| two objects crossing | 33.49 dB | 33.49 dB |
| camera pan | 41.51 dB | 41.72 dB |
| turn 3 deg/frame | 36.41 dB | 37.80 dB (+1.39) |
| turn 6 deg/frame | 28.64 dB | 30.21 dB (+1.57) |
| turn 10 deg/frame | 24.00 dB | 25.48 dB (+1.48) |
| turn 6, heavy grain (held before) | 16.07 dB (= nearest) | 19.37 dB (+3.30) |

The non-turn scenes stay within 0.45 dB (run-to-run noise on this throttled
device is about that large); the turns improve by over 1.4 dB. In the noisy
scene the old build held every in-between frame to the nearer real one (hence
exactly the nearest-frame score); the camera model keeps interpolating. The
fitted 3 degree homography matches `tan(3 deg)` to the third decimal, and the
static two-object scene fits identity with high trust, which validates the
fit itself; the temporary readback used for that was removed before commit.
The heavy analysis runs once per real frame and grew by about 2% (one extra
1x1 workgroup and a 7-texel read). The per-in-between pass on llvmpipe grew by
about 42% over the pre-camera build at first; reusing the stored per-block
camera vector instead of evaluating the homography per pixel cut that to about
23%, with no quality change beyond 0.05 dB.

Large camera turns were measured after the reach and rotation-arc change,
against the same binary from the commit before it (mean over t, x4):

| scene | 960 before | 960 final | 1282 before | 1282 final |
|---|---|---|---|---|
| pan + object + HUD | 37.77 | 37.78 | 38.79 | 38.79 |
| fast pan | 33.15 | 33.19 | 34.47 | 34.47 |
| two objects crossing | 33.49 | 33.49 | 35.04 | 35.04 |
| camera pan | 41.72 | 41.72 | 42.10 | 42.10 |
| turn 3 deg/frame | 37.80 | 37.73 | 36.96 | 36.95 |
| turn 6 deg/frame | 30.21 | 33.21 | 30.31 | 33.71 |
| turn 10 deg/frame | 25.48 | 27.46 | 24.86 | 27.76 |
| turn 15 deg/frame | 19.66 | 26.50 | 15.91 | 26.12 |
| turn 20 deg/frame | 15.74 | 24.18 | 15.67 | 24.06 |
| turn 30 deg/frame | 15.77 | 22.77 | 15.84 | 22.24 |
| turn 6, heavy grain | 19.37 | 19.42 | 19.94 | 20.11 |

The non-turn scenes stay within 0.05 dB. The 3 degree turn is 0.07 dB below
the old build (inside the 0.3 dB run-to-run allowance); 20 degrees reaches
24 dB at both resolutions and 30 degrees is far above the nearest-frame score
(15.8 dB). The oracle for these scenes is 28.2/27.7 dB at 20/30 degrees at 960
and 30.5/29.5 dB at 1282, so the remaining gap is in the per-block
decision/mixing, not in the rotation geometry. Host timing on llvmpipe is
noise-dominated; paired runs gave analysis 1849 to 1764 ms and in-between 412
to 371 ms at 960, and analysis 2309 to 2544 ms and in-between 536 to 484 ms at
1282. The larger top radius runs only on the smallest pyramid level and the
arc is evaluated only for camera-decided blocks of turning frames.

The research, hypotheses, alternative approaches and sources are in
`research-camera-turn.md`.

### What it costs the game

Measured on an Adreno 750 at 2376x1080 with frames of recorded games, one real
frame and four generated ones, every stage repeated to time it:

| | Pick in the final pass | Pick per 2x2 pixels |
|---|---|---|
| Pick and final pass | 7.1 ms | 3.1 ms |
| Everything | 10.6 ms (16.0 when hot) | 8.1 ms (11.8 when hot) |
| A 27.3 fps game that fills the GPU, x5 | 18.3 fps | 19.7 fps |

Mean over 46 recorded pairs: -0.01 dB, the worst -0.09. A game that fills the
GPU always pays for generation. The largest part left is the search on the
finest level (3.0 ms a real frame at any multiplier); a radius of 2 there saved
4%. One submission a frame instead of six changed nothing, and composing at half
the resolution gave the game back 1.4 fps. The GPU times in the `timing ms` log
line are far too low on this GPU (0.24 ms for the analysis, which takes about 5).

At 1320x600 beside a game that fills the GPU at 29.6 fps (`heavy_game` in the
contention tests; rounds within 0.5 ms of each other):

| | GPU searches | Cost a game frame | CPU searches | Cost a game frame |
|---|---|---|---|---|
| Real frames only | 28.6 fps | 1.2 ms | | |
| + analysis | 25.9 fps | 4.8 ms | 28.2 fps | 1.7 ms |
| x2 | 25.6 fps | 5.2 ms | 27.9 fps | 2.1 ms |
| x3 | 25.4 fps | 5.6 ms | 27.6 fps | 2.4 ms |
| x6 | 24.7 fps | 6.7 ms | 26.8 fps | 3.5 ms |
| x6, hardware motion search | 23.6 fps | 7.8 ms | | |
| x6, cross-fade without analysis | 27.9 fps | 2.0 ms | | |

So a lower multiplier gives such a game almost nothing back. Of the 3.6 ms the
GPU's analysis takes, the coarse search levels take 1.2, the finest 1.1, the
camera model and the scene statistics 0.6 and the rest 0.7. Scene captures are
not in it. The tables below were measured with the GPU's search.

A lower game resolution gives far more (`heavy_game_resolution`, the most it can
give: all of that game's work is per pixel; the phone slowed by 8% meanwhile):

| | Game alone | x2 | x6 |
|---|---|---|---|
| 1320x600 | 27.8 fps | 25.7 fps | 25.0 fps |
| 1100x500 | 36.5 fps | 32.7 fps | 31.9 fps |
| 880x400 | 53.1 fps | 46.7 fps | 45.2 fps |

With an upscaler on (`VIRTUAL_UPSCALER` and a lower `SCREEN_RESOLUTION`), the
game's frames come in at their own size and the presenter upscales every picture
it shows (`setOutputScale`, `Gpu::upscale`), for GLES and Vulkan games alike.
They used to be upscaled before they got here, so the generator worked at the
screen's size. The same game with SGSR to 2376x1080 (`heavy_game_upscale`):

| x6 | No upscaler | Before the generator | After it |
|---|---|---|---|
| 1320x600 | 23.4 fps | 20.8 fps | 22.4 fps |
| 1100x500 | 30.1 fps | 25.8 fps | 28.0 fps |
| 880x400 | 37.4 fps | 28.9 fps | 34.5 fps |

Generated frames against the true ones at 1100x500 (`upscale.order`, dB, whole
picture and around moving objects):

| Scene | Before | After |
|---|---|---|
| Camera turn | 25.2 / 21.7 | 26.4 / 23.6 |
| Pan | 32.3 / 25.1 | 31.5 / 24.5 |
| Many objects | 27.4 / 20.4 | 26.9 / 19.9 |

Earlier, a scene cut was checked to be held exactly.

Pacing is covered by `src/test/cpp/framegen_pacing_test.cpp`.

`tests/device/framegen/` runs these scenes, GPU timings per pass, frame drops
at 60/90/120 Hz, the pacing code against measured costs and long runs on the
phone's own GPU, in Termux with no app (`tests/device/run.sh`).

## Modes

The app's frame generation settings (and the in-game panel) have a Mode
drop-down, saved as `VIRTUAL_FRAMEGEN_MODE` and applied live like the level
and the cap (`setMode` and `Mode` in `pacing.h`). Neither mode changes the
resolution of the in-between frames. That is the Generated frame resolution
slider (`VIRTUAL_FRAMEGEN_SCALE`, 50 to 100 percent of the window's width
and height, 100 by default, `setGeneratedScale`): below 100 the in-between
frames are composed smaller and scaled up; real frames keep full size.

- **Quality** (default, the key absent, or any other value):
  every in-between frame the multiplier and the cap allow.
- **Game first**: keeps the game's own frame rate (`GameFirst` in `pacing.h`).
  Generation pauses for 30 real frames to measure the game's frame rate on
  its own, when the mode is chosen and every 1800 real frames after. Every 30
  real frames the game's rate is compared with that: more than 8% slower takes
  one in-between frame away (never below x2); within 3% for a few checks in a
  row gives one back. The load guard is not used in this mode.

In Game first the presenter adds a line to its 5 second log: the baseline
rate, the steps taken, and the real frames spent measuring per second. With the existing `timing ms` line (game frame, the
game's waits in acquire and present, the presenter's busy time, GPU ms per
stage) this tells whether generation slows the game through GPU time or by
keeping it waiting.

## Hardware motion search

A Hardware motion search switch under frame generation (in the app and the
in-game panel), saved as `VIRTUAL_FRAMEGEN_HW_MOTION` and applied live
(`setHardwareMotion`), off by default. On GPUs with
`GL_QCOM_motion_estimation` and 8x8 blocks (Adreno 7xx), the half-resolution
luma of both frames is copied into textures padded to a multiple of 8 and the
GPU's motion engine gives a vector per block in each direction. One +-3 pixel
search per block refines the best of the vectors of the block and the eight
around it, no motion, the camera model and our own coarse levels. Those are
there for small shapes that move further than their own size and for turns of 20
degrees a frame and more, which the hardware does not find. Elsewhere, or after
a GL error (logged once, for the rest of the session), our own search runs.

The hardware sees shapes that turn, where vectors change from block to block. So
the check against the other direction (`kOcclusion`) takes any of the four blocks
nearest to where a vector ends, and a vector whose block matches almost exactly
stays without it. Such a vector was replaced by the background's motion, and a
turning square was then both game frames seen through each other: at 15 degrees a
frame 3189 half-transparent pixels, now 1103
(`quality.hw_motion_turning_square`, Adreno 750).

To read the vectors, sample them in a shader: `glReadPixels` returns rubbish from
that texture on an Adreno 750.

## Force generation

A Force generation switch under frame generation (in the app and the
in-game panel), saved as `VIRTUAL_FRAMEGEN_FORCE` and applied live
(`setForceGeneration`), off by default. While it is on, the load guard and
Game first (its measuring pauses and its steps down) are skipped, so the game
can slow down for the frames of the display's refreshes; extra frames still go
when they slow it by more than 20%. `KeepUp` never goes below a frame for every
refresh. Where the game alone fills the display, as through a virtual display,
where the game gives at most one frame a refresh, and the generated cap is
above the display's rate or off, it keeps one extra frame a refresh however far
the presenter falls behind, so frame blending still has a frame to merge;
without such a cap its own frames are shown and none are generated. Above about 1.7
times the display's rate (`RealOnly`) that holds from the start, with one frame
a refresh: drawing every one took the GPU from the game (black hole scene: 1000
fps instead of 1800). With a cap above the display's rate, or
none, only every second frame of a 60 fps game is taken in (pairs up to 40 ms
apart): the analysis saved goes to more frames. In the pacing test a 60 fps
game that needs 3 ms a frame gets about 265 generated frames a second with
Force and 70 without, at 1.8 ms a frame, for 16 to 45 ms more delay. That is
only for a multiplier with more frames than the display has refreshes: x2 at 60
fps on 120 Hz has none to add, so every game frame is taken in (60 a second
instead of 30 in a simulated game of 8 ms a frame, 49 ms of delay instead of
65), and every
second one only when the GPU has no time for all. The 5 second log shows `forced` after the multiplier.

## Guessing ahead

Experimental: a Guess the next frame switch under frame generation (in the app
and the in-game panel), saved as `VIRTUAL_FRAMEGEN_AHEAD` and applied live
(`setGuessAhead`), off by default. Everything a pair shows then comes up to half
a game frame sooner (`Lead` in `pacing.h`), the real frame too: one refresh at
30 fps on 60 Hz and at 60 fps on 120 Hz, two at 30 fps on 120 Hz, none for a
game well above half the display's rate, such as 45 fps on 60 Hz. The refreshes
left until the next pair get pictures at phases above 1: every pass moves the
pair's content on along its motion, and the final pass takes the colours of the
newest frame only. The next pair starts where the guesses ended (`Slots`), so in
the pacing test the picture never steps back, also when the game's frames come
unevenly. The 5 second log shows `guessing ahead` after the multiplier.

Only while the camera moves (`CameraMotion`). Over a background that stands
still a guess moves an object in part at best: the tiles it moves into count as
still, and a small or flat one stays where it is. The real frame and the guesses
after it would show it in one place, and where a pair has one generated picture
(30 fps on 60 Hz, 60 on 120) that one would be a guess, so such objects would
move at the game's own rate as if nothing were generated. While it finds still
tiles, `kStaticTiles` therefore counts the tiles with detail and those of them
that moved by less than a pixel; flat ones, such as a sky, say nothing.
`Gpu::takeStill` reads the counts a pair later, behind a fence it never waits
for. Two pairs in a row with less than 55% of the detail standing still turn the
guesses on, 300 ms without a pair below 85% turn them off, and the next pair
makes up for the time between. So the first three pairs or so of a camera turn,
100 ms at 30 fps, come no sooner than without the switch. The dominant motion of
`kStats` cannot tell this: it is near zero for a camera that moves forward. The
5 second log says in what share of the pairs it guessed.

| 24 moving scenes, half a frame ahead (device test `quality.guess_ahead`) | PSNR |
|---|---|
| guess | 27.5 dB |
| in-between frame at phase 0.5 | 33.7 dB |
| the newest frame again | 21.2 dB |

Known limits:

- A camera that stops or turns round is shown past that point and comes back
  with the next game frame.
- Small or flat objects are often not moved ahead while the camera moves either: the
  place they move to looks the same in both frames. In the render suite's game, with
  stripes that move behind its bar, 33 to 50% of the pictures at 30 fps on 60 Hz
  showed the bar where the one before had it, without the switch 5 to 9%. Large
  objects with a texture are moved: in the three pans without grain among the quality
  scenes a guess is 4 to 8 dB nearer to the truth inside them than the newest frame;
  an in-between picture is 15 to 18 nearer.
- A still camera in front of something that moves all over the picture (water,
  leaves in the wind) counts as a moving one. An object over a flat background
  that makes up more than half of the picture's detail does too.
- A pair whose predecessor hardly moved gets no guesses but its real frame again
  (`kStats`): in a video at 30 fps inside a game at 60 every second pair moves,
  and each guess would jump back.
- When the game stops presenting, its last real frame takes the place of the
  guess after 250 ms (`Session::settle`).

## Switches (complex motion, phase 1)

Four switches in `switches.h` turn individual changes on and off in the host
quality test: the environment variables `FRAMEGEN_CAMMODEL`, `FRAMEGEN_CAMEDGE`,
`FRAMEGEN_MEDIAN` and `FRAMEGEN_ONESIDE`. Games always run with everything on: buttons
for them were removed and values saved by those are ignored. Over 37 frame
pairs from recorded games, on an Adreno 750, all on against all off was between
-0.19 and +0.28 dB, +0.01 on average.

- **cammodel**: off, the camera model (a homography fitted to the whole frame
  pair) is never used: not for the search start, the occlusion fill, the block
  decision or the final pass.
- **oneside**: off, content a vector carries off screen blends both real
  frames instead of taking one alone.
- **camedge**: at the screen edges during a turn, a block keeps a flow
  vector instead of the camera model when that vector moves at least 2 px
  unlike the camera and matches closely in both frames (an object on its own
  path). Elsewhere the camera model wins ties, as before. Letting the flow win
  ties, or keeping any flow match below the occlusion threshold, lost up to
  1.9 dB on the turn scenes in the host test.
- **median**: the 3x3 median vector replaces a block's own vector only when
  it matches about as well. A block whose own vector matches well (mean luma
  difference at most 6) and clearly better (by 1.5x plus 1.5) keeps it.

Host quality test (mean PSNR x4, 960x544, all three on vs all off; object
PSNR in brackets): square line 37.98 to 38.40 (19.59 to 19.92), random
shapes 20 27.59 to 28.53, two objects crossing 33.60 to 33.73, turn 15 +
edge object 24.56 to 24.70, fast pan 33.41 to 33.36, every other scene within
0.04 dB. At 1282x582 the gains are smaller (square line +0.42, shapes +0.44)
and no scene loses more than 0.02 dB. With all switches off the output
matches the code before them exactly.

## Fades and things that appear

A change of brightness breaks block matching, so a fade used to jump from one
real frame to the other. Switch **fades** (on by default,
`FRAMEGEN_FADES`) does two things:

- the previous frame's luma gets the current frame's brightness (one gain and
  offset for the whole picture, from the two histograms) before the search;
- a tile that changed colour where it stands, with no match in either
  direction, blends its two frames.

Host quality test, mean PSNR x4, 960x544, off to on: screen fades 21 to 26 dB
to 46 to 55 dB, an object fading in 46.2 to 57.1 dB, many fading shapes 43.3 to
52.1 dB; the straight square over a flat background is unchanged. Not yet run on
a phone.

Cost, on every real pair: the histograms read pyramid level 3 (1/16 of the half
resolution), and the previous frame's pyramid is drawn a second time, fade or
not. Not measured on a phone.

## The game's scene

When SceneCapture (`../SceneCapture/`, off by default) has a capture of both frames of
a pair, the pair is made from the game's depth and its picture without the HUD:

- The motion search and the in-between picture use the picture without the HUD,
  and the HUD of the nearer real frame is put back over it. Where a see-through
  HUD stays the same, the pair shows how much of the scene passes through it,
  and the moving scene is drawn below it.
- A vector that connects two surfaces costs more, of two that match about
  equally the nearer surface's wins, and the depths tell which frame sees a
  surface that something covers in the other.

At least 40% of a grid of pixels must have the shown frame's colours in both
captures. Otherwise (a fade, a loading screen, a wrong match, no capture) the
pair is made as without SceneCapture.

Without the depth's direction (SceneCapture saw no clear) only the picture is used.

Device test (`tests/device/run.sh --group=scene`, Adreno 750, mean PSNR of the
phases 1/4, 1/2 and 3/4 at 960x544, without to with): see-through panels over a
pan 26.63 to 36.02 dB and over a 6 degree turn 23.84 to 36.92, a turning map
24.53 to 36.78, a still car on a moving road 25.74 to 38.58, layers that pass
each other 33.70 to 35.38. Nearly all of it comes from the HUD; the depth adds
up to 0.7 dB to a picture and up to 1.6 on moving objects, and takes up to 0.4
from turns. No picture loses more than 0.03 dB; the objects of one scene lose
0.41. The scenes are synthetic and their captures exact; a game's are not
measured.

It works with the hardware motion search too, which reads the same picture without
the HUD (`scene.hw_motion_*`, Adreno 750): a pan under glass 26.68 to 36.55 dB, a
6 degree turn 33.59 to 41.13.

Cost: 0.8 ms of GPU time per real frame at 1320x600 and 2.1 to 2.3 at 2400x1080,
besides SceneCapture's own copy.

## Limits

- Android 8.0+ (AImageReader with usage flags).
- Interpolation needs GLES 3.1. On GLES 3.0 frames pass through unchanged.
- Frame generation must be enabled before the game creates its surface. After
  that, the level and on/off apply live, also on surfaces the game creates later
  while it is off (`framegen::used`).
- Without the game's depth (see above) small halos can appear at
  the edges of objects that cover each other.
