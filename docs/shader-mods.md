# Shader mods

A shader mod changes how one game draws. Players make them and share them as a zip; the app has none of its own.

- **To use one**: a game's settings, or the in-game menu, then **Shaders** and **Import shader**. Turn it on and restart the
  game. Hold a mod down for everything about it.
- **To make one**: read on. You need the game's own shaders, a text editor, and `zip`.

## 1. Get the game's shaders

1. In **Shaders**, turn **Capture shaders** on and restart the game.
2. Play through what you want to change. A shader is saved when the game loads it, so visit the places that have it.
3. Press **Export shader** and choose where to save the zip. Turn Capture off again.

The zip has every shader the game loaded:

| File | |
|---|---|
| `gles/source/<hash>.<stage>.glsl` | GLSL, as the game wrote it. **Can be changed** |
| `vulkan/spirv/<hash>.spv` | SPIR-V. **Can be changed**: take it apart with `spirv-cross` or `spirv-dis`, and make it again with `glslangValidator` or `spirv-as` |
| `gles/program_binary/`, `gles/shader_binary/`, `vulkan/pipeline_binary/`, ... | compiled for your phone's GPU. For looking only: a mod cannot change them |
| `index.tsv` | when each came, its stage and size |
| `manifest.json` | the beginning of your mod's |

`<hash>` is made from the shader's bytes. It is how the app knows which shader of the game a file replaces, so **never
rename a file**.

## 2. Change them

There are two ways, and a mod can use both: whole files, and patches. To change the finished picture and not the objects in
it, as bloom, a colour grade or anti-aliasing do, you need neither: see [passes](#6-draw-over-the-whole-picture).

**A whole file.** Edit `gles/source/<hash>.<stage>.glsl` or `vulkan/spirv/<hash>.spv` and keep its name. Files you did not
change are left out by themselves, so you can zip the whole export again; deleting them keeps the mod small.

**A patch file.** Many games put something of the phone or of the graphics settings into the text of their shaders. The hash is
then another one on another phone, and a whole file does not fit there. A patch finds shaders by what they say and works on
all of them. It is for GLSL only. Each is a file of its own in the folder `patches/`, plain GLSL with lines that begin with
`//!` and say where it goes:

`patches/10-grain.glsl`

```glsl
// Film grain on everything that has fog
//! stage fragment
//! contains uniform $precision vec4 unity_FogColor;
//! without _GlassTransparency

//! wrap main
#include "lib/noise.glsl"
uniform highp float u_grain;
void main() {
    game_main();
    SV_Target0.rgb += (noise(gl_FragCoord.xy) - 0.5) * u_grain;
}
```

`lib/noise.glsl`

```glsl
highp float noise(highp vec2 at) {
    return fract(sin(dot(at, vec2(12.9898, 78.233))) * 43758.5453);
}
```

First, which shaders it is for. All of it must be true; without any of these lines the patch is tried on every shader:

| | |
|---|---|
| `//! stage fragment` | `vertex`, `fragment`, `compute`, `geometry`, `tess_control`, `tess_evaluation` or `any` |
| `//! contains WORDS` | the shader has them. As many such lines as you like |
| `//! without WORDS` | the shader does not have them |

Then one or more changes. The lines below each, up to the next `//!`, are its code:

| | |
|---|---|
| `//! wrap main` | your `main` takes the place of the game's, which you call as `game_main()`. For nearly everything this is all you need |
| `//! replace WORDS` | every place that has them becomes the code. For words of several lines write `//! replace`, the words, `//! with`, the code |
| `//! insert before WORDS`, `//! insert after WORDS` | the code goes to the first place that has them |
| `//! insert before main` | between the game's own variables and its `main`: for a `#define` that changes one of them |
| `//! insert start` | right after `#version`: for an `#extension` |

- **Words, not characters.** Spaces and line ends do not count, and `_Color` does not fit `_ColorA`. `$name` stands for any one
  word or the end of one (`vs_TEXCOORD$n`), `$$name` for any text up to what follows it in the same statement. The code can
  use both: `//! replace texture($map, $$at)` with `texture($map, $$at, -1.0)`.
- **All of a file or nothing.** If the words of one change are missing, the shader stays as it was.
- **Files work in the order of their names**, each on what the ones before it made. With two wraps the later one is
  outside. Begin the names with numbers.
- **`#include "lib/..."`** puts in a file of the folder `lib/`, by its path in the zip. A file gets into a shader once,
  however many patches include it.
- **Another mod or patch may use your names.** Begin your own functions and uniforms with letters of your own.

**The same in `manifest.json`.** Mods could only do it like this at first, and it still works. Its texts must match exactly,
spaces too, and it comes before the files:

```json
"patches": [
  {
    "stage": "fragment",
    "contains": ["uniform sampler2D diffuse;"],
    "replace": [
      { "find": "gl_FragColor = color;", "with": "gl_FragColor = vec4(color.rgb * vec3(1.2, 1.0, 0.8), color.a);" }
    ]
  }
]
```

| | |
|---|---|
| `stage` | `vertex`, `fragment`, `compute`, `geometry`, `tess_control`, `tess_evaluation`, or `any` (the default) |
| `contains` | texts a shader must all have. Without it the patch is tried on every shader |
| `replace` | each `find` must be in the shader, and every place it is in becomes `with`. If one is missing, nothing of this patch is done |

A text can also be a list of its lines: `"with": ["uniform float u_warmth;", "void main() {"]`.

## 3. manifest.json

```json
{
  "format": 1,
  "id": "warm-light",
  "name": "Warm light",
  "author": "Example",
  "version": "1.2",
  "description": "Warmer colours, with a slider for how much.",
  "license": "MIT",
  "source": "https://github.com/example/warm-light",
  "package": "com.example.game",
  "patches": []
}
```

| | |
|---|---|
| `format` | 1 |
| `id` | the mod's name for the app: small letters, digits, `.`, `_` and `-`, up to 64. A mod with the same id replaces the old one and keeps its settings, so **never change it in an update** |
| `name`, `author`, `version` | needed. Up to 64, 64 and 32 characters |
| `description` | the list shows its first two lines, the details all of it |
| `license` | such as `MIT` |
| `source` | a page on `https://github.com/` or `https://gitlab.com/`. No other site is accepted |
| `package` | the one game the mod is for |

`description`, `license`, `source` and `patches` can be left out.

## 4. config.json

It makes the page behind **Config**. Leave the file out if the mod has no settings.

```json
{
  "settings": [
    { "type": "heading", "title": "Light" },
    { "type": "slider", "id": "warmth", "title": "Warmth", "min": 0, "max": 1, "step": 0.05, "default": 0.5, "uniform": "u_warmth" },
    { "type": "color", "id": "fog", "title": "Fog colour", "default": "#C0D0FF", "uniform": "u_fog" },
    { "type": "toggle", "id": "shadows", "title": "Shadows", "description": "Slower on old phones", "default": true, "define": "SHADOWS" },
    {
      "type": "dropdown", "id": "tone", "title": "Tone", "default": "soft", "define": "TONE(c)",
      "options": [
        { "id": "soft", "title": "Soft", "value": "((c) / ((c) + 0.6) * 1.6)" },
        { "id": "none", "title": "None", "value": "(c)" }
      ]
    },
    { "type": "button", "title": "Night", "set": { "warmth": 0.1, "fog": "#101830", "shadows": false } }
  ]
}
```

Settings, each with an `id` and a `default`:

| `type` | Looks like | Besides `id`, `title` and `default` |
|---|---|---|
| `toggle` | a switch | `default` is `true` or `false` |
| `slider` | a slider | `min`, `max`, and if you like `step`, `unit` (shown after the number) and `"whole": true` for whole numbers only |
| `number` | a number to type | the same |
| `range` | a slider with two ends | `min`, `max`, `step`; `default` is `[low, high]` |
| `point` | a square with a dot to move | the same; `default` is `[x, y]`, y up |
| `dropdown` | a menu | `options`; `default` is the `id` of one. An option without a `value` has its `id` as the value |
| `segments` | buttons side by side, up to 5 | the same |
| `radio` | a list to choose one from | the same |
| `checklist` | a list to choose any number from | `options`, up to 24, each with a `define` of its own if you like; `default` is a list such as `["rain"]` |
| `color` | a colour wheel | `default` is `#RRGGBB`, or `#RRGGBBAA` with `"alpha": true` |

What else can stand on the page:

| `type` | |
|---|---|
| `heading`, `divider` | a `title`, a line |
| `text` | a paragraph, in `text` |
| `image` | `"image": "images/before.png"` out of your zip: png, jpg or webp, up to 2 MB, with a `title` below it if you like |
| `button` | `set`: the settings it changes, and to what |
| `presets` | a menu of such buttons, `options` with a `title` and a `set` each. It shows which one the settings are at |
| `group` | `settings`, rows that fold away under the `title`. `"open": true` to begin with. A group cannot be in a group |

Every row can have:

- `description`, a small line under the title (settings, buttons, presets and groups).
- `showIf`, what must be set for the row to show: `"showIf": { "shadows": true, "tone": ["soft", "warm"] }`. All of them must be
  true; of a list, one is enough. For a checklist name the options, one of which must be on. A hidden setting keeps its value.

```jsonc
{ "type": "group", "title": "Weather", "settings": [
  { "type": "checklist", "id": "falls", "title": "What falls", "default": ["rain"],
    "options": [{ "id": "rain", "title": "Rain", "define": "RAIN" }, { "id": "snow", "title": "Snow", "define": "SNOW" }] },
  { "type": "range", "id": "haze", "title": "Haze", "min": 0, "max": 500, "default": [20, 300], "uniform": "u_haze",
    "showIf": { "falls": ["rain", "snow"] } }
] }
```

### Tie a setting to the shaders

Each setting goes to at least one of these (a checklist can have the macros of its options
instead, and one that a pass has in its `//! when` needs nothing else), with the name you use in your code:

| | In the shader | Changes |
|---|---|---|
| `"uniform": "u_warmth"` | `uniform float u_warmth;` | **while the game runs**. GLES only |
| `"define": "SHADOWS"` | `#ifdef SHADOWS` | when the game starts again. GLES only |
| `"constant": 3` | `layout(constant_id = 3) const int SAMPLES = 4;` | when the game starts again. Vulkan only |

| | As a uniform | As a macro |
|---|---|---|
| `toggle` | `bool`, `int` or `float`, 0 or 1 | `1` when on, not defined when off |
| `slider`, `number` | `float`, or `int` | `0.5`, or `4` with `whole` |
| `range`, `point` | `vec2` | `vec2(20.0, 300.0)`. It cannot be a constant |
| `color` | `vec3`, 0 to 1. `vec4` with `alpha` | `vec3(0.75, 0.81, 1.0)`. It cannot be a constant |
| `dropdown`, `segments`, `radio` | its `value`: one to four numbers, `"0.2, 0.4, 1"` for a `vec3` | its `value`, any text of one line |
| `checklist` | `int`: 1 for the first option, 2 for the second, 4 for the third, added up | the same number. The `define` of each option that is on is `1` |

- **You declare a uniform yourself**, in the shader or in a patch's `with`. Give it a name the game does not have, such as
  one with your mod's name in front.
- **Macros are there by themselves**, right after `#version`, in every shader the mod changes. They can have parameters, as
  `TONE(c)` above, so an option can bring a formula of its own.

## 5. Use the last frame

A shader sees only its own object. For reflections of other things, contact shadows and shadows of buildings, GLES
shaders of a mod can declare any of these, and the engine fills them in. OpenGL ES 3.0 and up.

| Declare | What it is |
|---|---|
| `uniform highp sampler2D robian_SceneColor;` | the last frame's picture, with mipmaps for blurred reflections |
| `uniform highp sampler2D robian_SceneDepth;` | its depth, 0 to 1 in `.r`. 0 means that there is none |
| `uniform highp vec4 robian_SceneSize;` | `xy` its size in pixels, `z` 1 when there is a last frame and otherwise 0, `w` counts frames, 0 to 63 |
| `uniform highp vec4 robian_last_NAME[4];` | what the game's uniform `NAME` was in that frame, of the same type. Give it the game's camera matrix to find a point of the world in the last picture |
| `uniform highp sampler2D robian_SunMap;` | for each place, seen from above, the height up to which it is in the shade, as depth |
| `uniform highp mat4 robian_SunMatrix;` | from the world to that map: `xy` in the texture, `z` its depth. One metre higher is 1/16384 less, and what is deeper than the map says is in the shade. `[3][3]` is 0 while there is none |
| `uniform highp sampler2DShadow robian_ShadowMap;` | the [true shadows](#true-shadows) of this frame, seen from the sun. Read it in a pass, where it is whole |
| `uniform highp mat4 robian_ShadowMatrix;` | from the world to that map: `xy` in the texture, `z` the depth to compare with. `[3][3]` is 0 while there is none |
| `uniform highp mat4 robian_Camera;` | the matrix of the camera, from the world to the picture. `robian_CameraInverse` goes back, and `robian_LastCamera` is that of the frame before. They need `//robian-camera` or `//robian-sun-map`, below |
| `uniform highp vec4 robian_CameraPlace;` | `xyz` where the camera is, `w` 1 when that is known |
| `uniform highp vec3 robian_Time;` | `x` seconds since the start, from 0 again after an hour, `y` seconds the last frame took, `z` counts frames |
| `uniform highp sampler2D robian_Texture_NAME;` | a [texture of your own](#7-your-own-textures) |
| `uniform highp sampler2D robian_Pass_NAME;` | what a [pass](#6-draw-over-the-whole-picture) drew. In one shader of the game at most 8 of these two |
| `uniform highp vec4 robian_Sun;` | `xyz` the way to the sun of the mod's own day, `w` the hour, 0 to 24 |
| `uniform highp vec4 robian_Light;` | the same for what shines now, the sun or the moon across from it. `w` is 1 for the sun |

**Look at `robian_SceneSize.z` and `robian_SunMatrix[3][3]` first.** Both are 0 in the first frame, after menus and where
the phone's driver cannot copy the frame.

Put all of it between `#ifdef ROBIAN_SCENE` and `#endif`. An app older than this does not define the macro, and a sampler
nobody sets can keep the object from being drawn.

Comments tell the engine about the game. They are read in the shaders the mod changes:

- `//robian-scene-end` in the shaders of the game's buttons and text: the picture is taken before the first of them draws.
  Without it the picture is taken when the game clears the depth, changes its framebuffer or ends the frame, and may show
  the buttons too.
- `//robian-sun-map CAMERA SUN HEIGHT` in a shader that uses the map: the names of its uniforms for the matrix of the
  camera (a `mat4` or `vec4[4]`) and for the way to the sun, and how many metres above the camera things begin to count.
  The map is filled from what the camera has seen and kept while the player moves on, 160 metres around. Moving things
  would leave a trail, so choose a height above the cars. The world must be in metres with y up.
- `//robian-camera NAME`: the name of the game's uniform for the matrix of the camera, a `mat4` or `vec4[4]`. In Unity games
  it is mostly `hlslcc_mtx4x4unity_MatrixVP`.
- `//robian-world` in a shader that draws the world and declares nothing of the table. A pass before the interface needs to
  know when the world is drawn.
- `//robian-day HOUR MINUTES` for a game without a sun that moves: the uniforms of two of the mod's settings, the hour and
  how many minutes a whole day takes. 0 minutes stops the clock, and a new hour sets it. `robian_Sun` and `robian_Light`
  follow. To light the game with them, put `#define _WorldSpaceLightPos0 robian_Light` between the game's uniforms and
  its `main`, and name `robian_Light` as the `SUN` of the map. Both are 0 in an app older than this.

### True shadows

Shadows of the things' own shapes, lying away from the sun, as shader packs of Minecraft have them: the game's draws are
made a second time, seen from the sun.

- Put `//robian-caster CAMERA METRES` in the shaders of what should cast, mostly their vertex shaders. `CAMERA` is the
  uniform of the matrix of the camera (a `mat4` or `vec4[4]`), by which the shader must place its points in the picture.
  `METRES`, 1 to 500, is how far around shadows are wanted: the map is 2048 texels a side, so a smaller number gives
  sharper ones. Leave skies out.
- Only draws that write depth, with a camera in perspective, cast. What the game does not draw casts nothing, so a
  building behind the camera has no shadow here: the map of the sun above keeps those.
- The way to the sun is `robian_Light` of a mod's day, or else the `SUN` of `//robian-sun-map`.
- Read it in a pass `//! at world`: find the point of the world from `robian_SceneDepth` and `robian_CameraInverse`, then

```glsl
vec3 at = (robian_ShadowMatrix * vec4(point + normal * 0.1, 1.0)).xyz;
float lit = texture(robian_ShadowMap, at);   // 1 in the sun, 0 in the shade
```

Move the point off its surface, as above, or surfaces shade themselves in stripes. The second draws cost time. They stop
while no shader that reads the map draws, for example when a setting turns its pass off.

## 6. Draw over the whole picture

A file of the folder `passes/` is a fragment shader of your own that runs over the whole picture: bloom, anti-aliasing, a
colour grade, depth of field, drops on the lens. It needs OpenGL ES 3.0 and nothing of the game's shaders, so a pass at the
end of the frame works in every such game.

`passes/50-warm.glsl`

```glsl
//! when warm
uniform sampler2D robian_Picture;
uniform float u_warmth;
void main() {
    vec3 color = texture(robian_Picture, robian_At).rgb;
    robian_Color = vec4(color * mix(vec3(1.0), vec3(1.1, 1.0, 0.85), u_warmth), 1.0);
}
```

`robian_At` is the place in the picture, 0 to 1 from the bottom left, and `robian_Color` is what you draw. `#version`, the
precisions and these two are there already, and so are the macros of your settings. `#include "lib/..."` works as in patches.

| | |
|---|---|
| `//! at frame` | at the end of the frame, over the game's buttons too. This is the default |
| `//! at world` | over the world, before the buttons. The mod must also have `//robian-scene-end` in the shaders of the interface, and something of [the last frame](#5-use-the-last-frame), or `//robian-world`, in those of the world |
| `//! output NAME` | it draws in a texture of its own, for the passes after it. Without this line it changes the picture |
| `//! size 0.5` | how large that texture is: up to 4 it is a part of the picture's size, above that pixels. Two numbers are width and height |
| `//! format rgba16f` | `rgba8` (the default), `rgb10a2`, `r8`, `rg8`, `rgba16f`, `rg16f`, `r16f`, `r11g11b10f`. A phone that cannot draw in it uses `rgba8` |
| `//! mipmaps` | makes mipmaps of it, for `textureLod`. The smallest is the average of the picture |
| `//! when SETTING` | it only draws while this setting is on, and costs nothing otherwise. `//! when quality high ultra` is for those options. Followed while the game runs |

A pass can declare everything of the table of the last frame, which in a pass at the world is **this** frame, and:

| Declare | What it is |
|---|---|
| `uniform sampler2D robian_Picture;` | the picture, with what the passes before it changed |
| `uniform sampler2D robian_Pass_NAME;` | what the pass with this output drew |
| `uniform sampler2D robian_Last_NAME;` | what it drew in the frame before. In the first frame, and after a menu, all of it is 0 |
| `uniform vec4 robian_Size;` | `xy` the size of what it draws in, in pixels, `zw` one pixel of it in `robian_At` |

They draw in the order of their names, those of the world first. Bloom is three: `10-bright.glsl` with `//! output bright` and
`//! size 0.25`, `20-blur.glsl` with `//! output blur`, and `30-add.glsl`, which adds `robian_Pass_blur` to `robian_Picture`.

**Memory between frames.** A pass that reads its own `robian_Last_NAME` can mix it with what is new, to smooth noisy shadows
or reflections over some frames. Where the camera moves, find the place a point had before:

```glsl
//! at world
//! output smooth
//! format rgba16f
uniform sampler2D robian_SceneColor, robian_SceneDepth, robian_Last_smooth;
uniform mat4 robian_CameraInverse, robian_LastCamera;
void main() {
    vec4 now = vec4(texture(robian_SceneColor, robian_At).rgb, 1.0);
    vec4 world = robian_CameraInverse * vec4(vec3(robian_At, texture(robian_SceneDepth, robian_At).r) * 2.0 - 1.0, 1.0);
    vec4 before = robian_LastCamera * (world / world.w);
    vec2 at = before.xy / before.w * 0.5 + 0.5;
    vec4 last = texture(robian_Last_smooth, at);
    bool seen = last.a > 0.0 && at == clamp(at, 0.0, 1.0);
    robian_Color = seen ? mix(last, now, 0.1) : now;
}
```

**What it costs.** A phone's GPU pays for every pixel of every pass, and for a copy of the picture. Blur in a quarter of the
size, put what you can in one pass, and give each effect a switch with `//! when`. At most 8 samplers in a pass, without
those of the scene.

## 7. Your own textures

Put noise, a colour table or a picture of rain drops in the folder `textures/`, as png, jpg or webp of up to 2048 pixels a
side. `textures/noise.png` is `uniform sampler2D robian_Texture_noise;` in every shader the mod changes, and in passes. The
bottom of the picture is at y 0. It repeats and is smooth between its pixels, unless `manifest.json` says something else:

```json
"textures": { "noise": { "wrap": "clamp", "filter": "nearest", "mipmaps": true } }
```

All of them together may have 32 MB of pixels, 4 bytes each: they stay in the game's memory.

## 8. Zip it

`manifest.json` stands at the top of the zip, or in one folder that holds everything, so the zip GitHub or GitLab makes of a
repository can be imported as it is. A readme and a license may be in it, and are not kept.

    zip -r my-mod.zip manifest.json config.json patches passes lib textures images gles vulkan

Everything else is refused: native libraries, dex files, scripts, and compiled shaders that are not the game's own. The
import says which file, line or field is wrong.

## If it does not work

A shader the driver refuses never breaks the game: it gets its own again. The log says what happened, with the driver's
message. From a computer, or on a phone with root:

    adb logcat -s ShaderMods
    su -c "logcat -s ShaderMods"

A phone drops log lines of a busy game, so better: in the game's **Logs & debug**, turn on **Shaders log**, start the
game again, play until what is wrong has happened, and use **Share the shaders log**. It needs no computer, and says
more than the logcat:

| Line | Meaning |
|---|---|
| `shader gles <hash> fragment, 2150 bytes: left alone` | no mod changed this shader of the game's |
| `my-mod/patches/10-grain.glsl: fits none of 40 shaders of its stage; the nearest has 2 of the 3 texts it asks for: not ...` | the patch never fits this game on this phone, and what is missing |
| `program 4, changed by mods: reads robian_SceneDepth, casts shadows` | what the changed program takes part in |
| `draws: 900 of the game's, 600 of programs that cast shadows, 600 drawn into the map of the shadows` | in the last seconds. When the last number is 0, the line after it says why |
| `my-mod: passes/10-bright.glsl drawn: 300` | how often a pass drew. A pass that is off or refused has a line of its own |

| Line | Meaning |
|---|---|
| `my-mod: 3 GLES shaders, 0 Vulkan shaders, 1 patches, 2 passes, 1 textures, 2 settings` | it was read. No such line: it is off, or the game was not restarted |
| `my-mod: replaced gles <hash> fragment` | your file is in use |
| `my-mod: patches/10-grain.glsl in gles <hash> fragment` | your patch is in use. Those of the manifest have a number: `patch 1` |
| `my-mod: patches/10-grain.glsl fits gles <hash> fragment, which has no "..."` | the words of a change are not in that shader |
| `my-mod: passes/50-warm.glsl draws on the frame` | your pass is in use. If the driver refuses it, the next lines say why, and only this pass is left out |
| `... the driver refuses the changed shader; the game gets its own:` | a mistake in the code. The driver's message comes next, then each line it means with its place in your files: `line 212, lib/noise.glsl:2: ...` |
| `uniform ... a setting cannot be a uniform of type ...` | use one of the types above |

- **Nothing at all is replaced**: the hash is another one on this phone. Use a patch.
- **Two mods for one shader**: patches of both are used, in the order the mods were turned on. Of two whole files the first
  one is.
- **The first loading takes longer** with a mod on, because the game must compile its shaders again.

## What a mod cannot change

- Shaders the game brings compiled for one GPU (`shader_binary`).
- Vulkan shaders given as `VK_EXT_shader_object`.
- Vulkan settings while the game runs.
- What the camera has not seen: neither the last frame nor the map of the sun has it.

How the engine does it is in its [README](../engine/shadermods/README.md).
