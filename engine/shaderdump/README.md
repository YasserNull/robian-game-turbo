# ShaderDump

Saves a copy of every shader a game gives the driver, and of every compiled one the driver gives back, for the app to
export. It runs while `VIRTUAL_SHADER_CAPTURE` is on in the game's settings, which is read as the game starts. It only
reads: the driver gets the game's own arguments, the game gets the driver's own answers, and nothing is asked that could
leave an error for the game to find.

## The files

    <folder>/
      index.tsv
      gles/source/<hash>.<stage>.glsl
      gles/shader_binary/<hash>.<format>.bin
      gles/program_binary/<hash>.<format>.bin
      vulkan/spirv/<hash>.spv
      vulkan/shader_object/<hash>.<codetype>.bin       spirv or binary
      vulkan/pipeline_binary/<hash>.bin
      vulkan/pipeline_cache/<hash>.bin

`<format>` is the GL enum in hex. The folder is private, and the app's Export makes a zip of it:

| Game | Folder |
|---|---|
| virtual, or patched | `shaders/<package>/captured` beside the profile (`startFromFile`) |
| run by the module | `files/robian/shaders` in the game's own data: the game cannot reach the app's |

`<hash>` is `shaderHash` of the bytes (`../shader_hash.h`), the one RenderLog prints. It is FNV-1a with a start value of
its own, so other FNV-1a tools give other hashes. The same bytes are written once, over all the runs of a game.

`index.tsv` has one line per item, with a `-` for what an item does not have:

| Column | |
|---|---|
| time | when the game first brought it, UTC |
| api, kind | the two folders |
| hash, bytes | |
| stage | `vertex`, `fragment`, ... SPIR-V can have several, one per entry point |
| extra | program binary: the hashes of the shaders attached to the program, with commas. Pipeline binary: its key in hex |

To start again, use Clear captured files in the app. The folders and the first line of `index.tsv` stay, as a running game
has them open; what that game gave already is saved again only after its next start.

## The log

    su -c "logcat -s ShaderDump"

| Line | Meaning |
|---|---|
| `on: <folder>, a queue of N bytes` | started |
| `gles source <hash> N bytes <path>` | a new item; `(already saved)` when an earlier run wrote it |
| `vulkan module_identifier <id> stage <stage>: ...` | a pipeline that names a shader without its code |
| `summary: gles source 40 (31 saved, 0 known), ...` | every 10 seconds: how often each kind came, how many were written or already there, then bytes written, items dropped, write failures |
| `off: cannot write in <folder>: ...` | once, and nothing is saved in this run |

RenderLog's own tag has `hooks: N exports that carry shaders ...` as the hooks go in, and `<function> has one address too
many ...` for an address whose shaders are missed.

## How it works

- **It sits in RenderLog's wrappers** (`../renderlog`), which call the `before_` and `after_` functions of `gles.cpp` and
  `vulkan.cpp`. An address takes one hook, and RenderLog is already on every one a shader can go through: the exports,
  the proc addresses and the chain behind the MSAA hooks. The functions that carry shaders are wrapped whether RenderLog
  logs or not. Their list is `SHADERS` in `tools/render_log/generate.py`.
- **The game's thread only hashes and copies.** The copy waits in a queue of at most 64 MB for one writer thread
  (`store.cpp`). What does not fit is dropped and counted; the game may bring it again.
- **A file is renamed into place when it is whole**, so one with a shader's name is complete.
- **The engine's own shaders are left out**: calls under `render_log::Mute` and those of the frame generation presenter.
- **After a link that worked, the program's binary is read** if the driver says it has one.
  `GL_PROGRAM_BINARY_RETRIEVABLE_HINT` is not set, because that would change the game's program. None is read while a
  mod changes GLES shaders (`../shadermods`): they would not be the game's.

## What is not caught

- A shader behind a module identifier: the driver has it in its cache, and the game never hands over the code.
- `vkGetShaderBinaryDataEXT`. The binary is saved when the game loads it with `vkCreateShadersEXT`.
- Shaders of a thread the game itself named `RenderThread`: that is Android's own drawing thread.
- What is still in the queue when the game is killed.

On a phone whose GLES driver is ANGLE, the SPIR-V ANGLE makes of the game's GLSL can appear under `vulkan/` too.

## Tests

`tests/device/run.sh --suite=shaderdump` on the phone, with no app.
