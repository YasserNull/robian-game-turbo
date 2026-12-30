# ShaderMods

Changes a game's shaders as the mods the player turned on say. How a mod is made is in `docs/shader-mods.md`; this is how
the engine applies one.

    game's shader -> its hash or its text matches a mod -> the driver gets the mod's version
                                                        -> refused by the driver: the game's own again

A game never sees the difference: a changed shader that does not compile or link is replaced by its own before the call
returns, with the driver's message in the log.

## What it gets

| Host field, setting | |
|---|---|
| `VIRTUAL_SHADER_MODS` | ids of the mods, `;` between them, in the order they change a shader. Read as the game starts |
| `VIRTUAL_SHADER_VALUES` | `mod/setting value;mod/setting value`, only those that are not the default. Followed while the game runs, for uniforms |
| `Host::shaderMods` | the path of a mod's file without its id at the end |

| Game | A mod's file |
|---|---|
| virtual, or patched | `shaders/<package>/plans/<id>` beside the profile (`startFromFile`) |
| run by the module | `.robian_shader.<id>` in the game's data directory. The module's companion puts it there before the game's engine starts, and takes it away after the game |

The app writes the file when a mod is imported (`core/shaders/ShaderPlan.kt`), so nothing here reads a zip or JSON inside
a game. It is text, with sized blocks for code; every block is followed by a line end:

    robian-shader-mod 1
    id <id>
    setting <id> <toggle|float|int|choice|color|vector|flags> <default> <lowest> <highest>
    choice <setting> <option> <bytes>            the option's text; for flags its macro, or nothing
    uniform <setting> <name>
    define <setting> <bytes>                     the macro's name, with its parameters if it has any
    constant <setting> <specialization constant>
    gles <hash> <bytes>                          a whole shader
    spirv <hash> <bytes>
    patch <stage|any> <texts to contain> <replacements>
    text <bytes>                                 for each text to contain, then each pair of find and with
    file <stage|any> <bytes>                     a file of patches/, by its name; what follows is its own
    contains <bytes>, without <bytes>            words (Pattern in edit.h)
    wrap <bytes>, before-main <bytes>, start <bytes>
    replace <words> <text>                       two sizes, then the two blocks. before and after are the same
    texture <name> <width> <height> <repeat|clamp> <linear|nearest> <mipmaps 0|1> <bytes>   RGBA, the lowest row first
    pass <bytes>                                 a file of passes/, by its name; what follows is its own
    draws <world|frame> [<output>]
    size <width> <height> <format> <mipmaps 0|1>
    when <setting> [<value>...]
    code <bytes>
    end

A file that is not exactly this is left out whole, with a line in the log.

## How it works

- **In RenderLog's wrappers** (`../renderlog`), like ShaderDump: `MODS` in `tools/render_log/generate.py` lists the calls.
  `change_` puts other arguments in the place of the game's, `done_` sees the answer. ShaderDump still sees the game's own.
- **`mod.cpp` has the rules and no driver call.** The first mod with a file for a shader replaces it. Patches of every mod
  come in order, each whole or not at all. The macros of a mod go only into the shaders it changed, after `#version`.
- **`edit.cpp` looks for words, not for characters**, so the spaces and precisions games write differently do not matter.
  It is no regular expression: a search has a most of steps, and a mod cannot hang a game with one.
- **The app marks where each file's text begins** (`//robian-line <file> <line>`), after it has put the includes in. So a
  driver's message about line 212 is logged with the file and the line its author wrote.
- **A changed shader is known by its last line**, `//robian-shader-mod <hash> <stage>`. The driver tells the text of any
  shader, so no shader names are followed over contexts.
- **Uniforms are set by the type the program has**, after a link and at the end of the first frame after a change, with
  the program the game uses put back.
- **Program binaries are refused both ways while a GLES mod is on.** A game would otherwise load a program it kept from
  before the mod, or keep the changed one for after it. Games compile their shaders then, as after a driver update, so
  the first loading takes longer.
  A kept program is not given to the driver at all. Telling it a length of 0 was not enough on an Adreno phone: only
  shaders the game had not kept yet were changed there.
- **SPIR-V must have the entry points of the module it replaces**, because a pipeline that asks for one that is missing can
  crash a driver. Constants are written into the module as defaults.

## The last frame

`scene.cpp`, only when a mod's shaders name something with `robian_`. What a mod declares is in `docs/shader-mods.md`.

- **When the picture is taken.** After the last draw that uses it and before the framebuffer is lost: at the first shader
  marked `//robian-scene-end`, a clear of the depth, another framebuffer, its invalidation or the swap. The first is what
  keeps the game's buttons out of it. `glUseProgram` and `glClear` are wrapped for this; the framebuffer calls belong to
  the engine's raster hooks, which go in with such a mod even at the game's own resolution.
- **By blits, not by reading the game's textures.** The game may draw straight to the window, whose depth has no name. A
  depth can only go to its own format, so the first copy tries them, and later ones never ask for errors.
- **The texture units are the last four.** Games count from the first, and the binding stays from frame to frame.
- **Uniforms go in as the game uses a program**, once a frame each, because the program is in use then.
- **A smaller camera** (mirror, map) takes no picture while a larger one does.
- **One picture a frame is the world's.** Things of the interface drawn with the world's shaders come after it with a
  camera of their own. A picture with a flat camera, or with far fewer uses of the mods' shaders than the last one, is
  left out.
- **The map of the sun is made of points of the depth**, every other frame, not by drawing the game's objects again. That
  needs nothing of how a game draws, costs the same in every scene, and keeps what left the picture, which a second pass
  over the frame's own draws would not have: the game does not draw what the camera cannot see. It starts over when the
  camera jumps 60 metres.
- **A mod's day** is a clock here, because the map needs the sun on the CPU and every shader the same one. Its colours
  and how the game is lit by it are the mod's.
- **What is kept are heights, not what the sun sees**, so they are right for every sun and a day can pass. The shade is
  worked out from them in nine small passes over three frames, each looking twice as far towards the sun. A shader then
  needs a single place of the map, whatever the height of the sun. The price: what stands under a bridge is in its shade
  from all sides.

## Shadows

`shadows.cpp`: the true shadows of `robian_ShadowMap`.

- **The game's draws again.** While a program marked `//robian-caster` is in use, each of its draws is followed by the
  same one into a depth map, with the sun's matrix in the place of the camera's, which is then put back. No shader is
  rewritten, and alpha cut-outs keep their shape, because the game's fragment shader still runs.
- **In the same frame**, so moving things have no lag. The price: the map is whole only when the world is drawn, so it is
  read in passes, and it is laid out around the camera of the picture before.
- **Only while something reads it**, so a pass that is off costs no second draws.
- **Only what the game draws** is in it. The map of the sun keeps the heights of what left the picture.

## Passes

`passes.cpp`, over what `drawing.cpp` has of the driver.

- **Two moments.** Those of the world run where the last frame's picture is taken (`take` in `scene.cpp`), with that copy as
  their picture. Those of the frame run in the swap (`finish`), before the engine's own upscaling and effects, for a game's
  window only: Android draws its own with GLES too.
- **One copy, however many passes.** Those that change the picture hand it on through two textures, and only the last one
  draws in the game's framebuffer. If all of them are off nothing is copied.
- **The game's alpha stays**, because a window that is not opaque would be seen through. Of a framebuffer with several
  textures only the first is drawn in.
- **What is kept from the last frame** has a second texture, made only when something of the mod names it. It is emptied
  when the pass has not run for some frames.
- **The app decodes the pictures**, so there is no image decoder inside a game. They are uploaded at their first use.
- **In the game's shaders** they are on fixed units below those of the scene, bound anew each frame. Passes use the same
  units for a moment.

## What cannot be changed

- Shaders a game brings compiled for one GPU (`glShaderBinary`).
- Vulkan code not given through `vkCreateShaderModule`: `VK_EXT_shader_object`, and modules inside a pipeline's `pNext`.
- Settings of SPIR-V while the game runs.

## The log

    su -c "logcat -s ShaderMods"

With `VIRTUAL_SHADER_LOG` (**Shaders log** in a game's Logs & debug), journal.h writes all of it to
`shaders/<package>/shaders.log` as well, which logcat's limits do not reach, and says more: every shader of the game
and whether it was changed, how near each patch came to fitting, what each changed program reads and casts, the hooks,
and every 5 seconds what was drawn and why the rest was not (the map of the shadows, the passes, the picture of the
world). The counting is per draw and costs one atomic load while the log is off. A module game's file is
`files/robian/shaders.log` among its own files.

## Tests

`tests/device/run.sh --suite=shadermods` on the phone, with no app.
