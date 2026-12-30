#!/usr/bin/env python3
"""Generates the RenderLog call wrappers from the Khronos headers.

RenderLog (engine/renderlog) puts a wrapper in front of every
EGL, GLES and Vulkan entry point it can find, counts the calls per frame and
logs their arguments. Writing several hundred wrappers by hand would drift from
the headers, so this script reads the prototypes and writes them:

    generated/gles_calls.inc    GLES 2.0 to 3.2 core + a few extensions
    generated/egl_calls.inc     EGL 1.5 core + the Android extensions games use
    generated/vulkan_calls.inc  Vulkan 1.0 to 1.3 core + KHR surface/swapchain + the
                                extensions that take or give shaders

Usage (headers from KhronosGroup OpenGL-Registry, EGL-Registry and
Vulkan-Headers, laid out as GLES3/, EGL/, vulkan/):

    tools/render_log/generate.py --khronos <dir> [--out <dir>]

Why the output is committed: the engine is built by ndk-build (Bcore) and by
CMake (module); a generator step in both builds is more to break than a file
that changes only when this script does. The wrappers use only types from the
NDK's own headers, never the function names themselves as tokens, because
the Magisk build force-includes gl_runtime.h, which turns every GL name into a
macro.
"""
import argparse
import pathlib
import re
import sys

# Extensions outside the core headers. Only ones whose prototypes use plain
# types (the NDK's older gl2ext.h/eglext.h must have them too).
GLES_EXTENSIONS = [
    "glDiscardFramebufferEXT",
    "glRenderbufferStorageMultisampleEXT",
    "glFramebufferTexture2DMultisampleEXT",
    "glMapBufferOES",
    "glUnmapBufferOES",
    "glBindVertexArrayOES",
    "glGenVertexArraysOES",
    "glDeleteVertexArraysOES",
    "glDrawElementsBaseVertexEXT",
    "glDrawArraysInstancedEXT",
    "glDrawElementsInstancedEXT",
    "glEGLImageTargetTexture2DOES",
    "glGetProgramBinaryOES",
    "glProgramBinaryOES",
    "glCreateShaderProgramvEXT",
]
EGL_EXTENSIONS = [
    "eglSwapBuffersWithDamageKHR",
    "eglSwapBuffersWithDamageEXT",
    "eglPresentationTimeANDROID",
    "eglCreateImageKHR",
    "eglDestroyImageKHR",
    "eglCreateSyncKHR",
    "eglDestroySyncKHR",
    "eglClientWaitSyncKHR",
    "eglSetDamageRegionKHR",
]
VULKAN_FEATURES = {
    "VK_VERSION_1_0", "VK_VERSION_1_1", "VK_VERSION_1_2", "VK_VERSION_1_3",
    "VK_KHR_surface", "VK_KHR_swapchain",
}
# Single functions of other extensions. Types the NDK's header is too old for are in
# engine/shaderdump/vulkan_types.h.
VULKAN_EXTENSIONS = {
    "vkCreatePipelineBinariesKHR",
    "vkGetPipelineBinaryDataKHR",
    "vkCreateShadersEXT",
    "vkCreateRayTracingPipelinesKHR",
}

# Calls RenderLog decodes beyond the plain argument list. "before" runs ahead
# of the real call, "after" gets its result too. The functions live in
# gles.cpp / egl.cpp / vulkan.cpp.
OBSERVED = {
    "gles": {
        "before": [
            "glShaderSource", "glUseProgram", "glBindFramebuffer", "glFramebufferTexture2D",
            "glFramebufferRenderbuffer", "glFramebufferTextureLayer", "glActiveTexture", "glBindTexture",
            "glBindRenderbuffer", "glTexStorage2D", "glTexImage2D", "glRenderbufferStorage",
            "glRenderbufferStorageMultisample", "glRenderbufferStorageMultisampleEXT", "glEnable", "glDisable",
            "glDepthMask", "glViewport", "glClear", "glInvalidateFramebuffer", "glDiscardFramebufferEXT",
            "glDrawArrays", "glDrawElements", "glDrawArraysInstanced", "glDrawElementsInstanced",
            "glDrawRangeElements", "glDrawArraysIndirect", "glDrawElementsIndirect", "glDrawElementsBaseVertex",
            "glDrawRangeElementsBaseVertex", "glDrawElementsInstancedBaseVertex", "glDrawElementsBaseVertexEXT",
            "glDrawArraysInstancedEXT", "glDrawElementsInstancedEXT",
            "glUniform1fv", "glUniform2fv", "glUniform3fv", "glUniform4fv", "glUniform1f", "glUniform2f",
            "glUniform3f", "glUniform4f", "glUniformMatrix2fv", "glUniformMatrix3fv", "glUniformMatrix4fv",
            "glBindBuffer", "glBindBufferBase", "glBindBufferRange", "glBufferData", "glBufferSubData",
            "glUnmapBuffer", "glUnmapBufferOES",
        ],
        "after": ["glCreateShader", "glCreateProgram", "glLinkProgram", "glMapBufferRange", "glMapBufferOES"],
    },
    "egl": {
        "before": ["eglSwapBuffers", "eglSwapBuffersWithDamageKHR", "eglSwapBuffersWithDamageEXT"],
        "after": ["eglCreateContext", "eglMakeCurrent"],
    },
    "vulkan": {
        "before": [
            "vkQueuePresentKHR", "vkCmdBeginRenderPass", "vkCmdBeginRenderPass2", "vkCmdBeginRendering",
            "vkCmdDraw", "vkCmdDrawIndexed", "vkCmdDrawIndirect",
            "vkCmdDrawIndexedIndirect", "vkCmdDrawIndirectCount", "vkCmdDrawIndexedIndirectCount",
            "vkCmdPushConstants", "vkQueueSubmit", "vkQueueSubmit2", "vkUpdateDescriptorSets",
            "vkCmdBindPipeline", "vkBeginCommandBuffer", "vkCmdExecuteCommands", "vkCmdSetViewport",
            "vkCmdDispatch", "vkCmdDispatchIndirect", "vkCmdCopyImage", "vkCmdBlitImage", "vkCmdResolveImage",
            "vkCmdPipelineBarrier", "vkCmdPipelineBarrier2",
        ],
        "after": [
            "vkCreateImage", "vkCreateRenderPass", "vkCreateRenderPass2", "vkCreateFramebuffer",
            "vkCreateShaderModule", "vkCreateGraphicsPipelines", "vkMapMemory", "vkCreateImageView",
            "vkCreateSwapchainKHR", "vkGetSwapchainImagesKHR",
        ],
    },
}

# The functions that hand a shader to the driver or a compiled one back. These are wrapped in every
# game, whether RenderLog logs or not, and ShaderDump's observers (engine/shaderdump) see their calls.
SHADERS = {
    "gles": {
        "before": ["glShaderSource", "glShaderBinary", "glProgramBinary", "glProgramBinaryOES"],
        "after": ["glCreateShader", "glCreateShaderProgramv", "glCreateShaderProgramvEXT", "glLinkProgram",
                  "glGetProgramBinary", "glGetProgramBinaryOES"],
    },
    "egl": {"before": [], "after": []},
    "vulkan": {
        "before": ["vkCreateShaderModule", "vkCreateGraphicsPipelines", "vkCreateComputePipelines",
                   "vkCreateRayTracingPipelinesKHR", "vkCreateShadersEXT", "vkCreatePipelineBinariesKHR",
                   "vkCreatePipelineCache"],
        "after": ["vkGetPipelineBinaryDataKHR", "vkGetPipelineCacheData"],
    },
}
# The calls ShaderMods (engine/shadermods) takes part in, under the same wrappers. "change" can put its own
# arguments in the place of the game's before the call; "done" puts the game's back for the observers after
# it, sees the call's answer, may change it and may call the driver again.
# "refuse" says whether the call is kept from the driver altogether.
MODS = {
    "gles": {
        "refuse": ["glProgramBinary", "glProgramBinaryOES"],
        "change": ["glShaderSource", "glCreateShaderProgramv", "glCreateShaderProgramvEXT",
                   "glUseProgram", "glClear"],
        "done": ["glCompileShader", "glLinkProgram", "glCreateShaderProgramv", "glCreateShaderProgramvEXT",
                 "glGetProgramBinary", "glGetProgramBinaryOES", "glUseProgram",
                 # the draws that cast shadows (engine/shadermods/shadows.h)
                 "glDrawArrays", "glDrawElements", "glDrawArraysInstanced", "glDrawElementsInstanced",
                 "glDrawRangeElements", "glDrawElementsBaseVertex", "glDrawRangeElementsBaseVertex", "glDrawElementsInstancedBaseVertex",
                 "glDrawElementsBaseVertexEXT", "glDrawArraysInstancedEXT", "glDrawElementsInstancedEXT"],
    },
    "egl": {"refuse": [], "change": [], "done": []},
    "vulkan": {"refuse": [], "change": ["vkCreateShaderModule"], "done": ["vkCreateShaderModule"]},
}
# Those of them that are only wrapped for a mod that uses the last frame (engine/shadermods/scene.h).
SCENE = {"glUseProgram", "glClear",
         "glDrawArrays", "glDrawElements", "glDrawArraysInstanced", "glDrawElementsInstanced", "glDrawRangeElements", "glDrawElementsBaseVertex", "glDrawRangeElementsBaseVertex", "glDrawElementsInstancedBaseVertex", "glDrawElementsBaseVertexEXT", "glDrawArraysInstancedEXT", "glDrawElementsInstancedEXT"}
# Wrappers of a function of either table: kSlots in internal.h. Any other function has two.
SHADER_SLOTS = 6

# How an argument of a type is printed: "hex" for enums and bit fields, "str"
# for C strings, anything else through the C++ type (render_log::Line::arg).
HEX_TYPES = {"GLenum", "GLbitfield", "EGLenum"}
STR_PARAMS = {("const GLchar *", "name"), ("const char *", "procname"), ("const char *", "pName")}
STR_RETURNS = {"glGetString", "glGetStringi", "eglQueryString"}


def norm(text):
    text = re.sub(r"\s+", " ", text).strip()
    return re.sub(r"\s*\*\s*", " *", text).replace(" *", " *")


def split_params(params):
    params = params.strip()
    if params in ("", "void"):
        return []
    out = []
    for raw in params.split(","):
        raw = norm(raw)
        match = re.match(r"^(.*?)([A-Za-z_][A-Za-z0-9_]*)\s*(\[[^\]]*\])?$", raw)
        if not match:
            sys.exit(f"cannot parse parameter: {raw!r}")
        ctype, name, array = match.group(1).strip(), match.group(2), match.group(3) or ""
        out.append({"type": ctype, "name": name, "array": array, "decl": raw})
    return out


def gles_protos(khronos):
    text = (khronos / "GLES3/gl32.h").read_text()
    protos = re.findall(r"GL_APICALL\s+(.*?)\s*GL_APIENTRY\s+(gl\w+)\s*\(([^)]*)\);", text)
    ext = (khronos / "GLES2/gl2ext.h").read_text()
    wanted = set(GLES_EXTENSIONS)
    seen = {name for _, name, _ in protos}
    for ret, name, params in re.findall(r"GL_APICALL\s+(.*?)\s*GL_APIENTRY\s+(gl\w+)\s*\(([^)]*)\);", ext):
        if name in wanted and name not in seen:
            protos.append((ret, name, params))
            seen.add(name)
    missing = wanted - seen
    if missing:
        sys.exit(f"GLES extensions not found in gl2ext.h: {sorted(missing)}")
    return [(norm(r), n, split_params(p)) for r, n, p in protos]


def egl_protos(khronos):
    protos = []
    seen = set()
    text = (khronos / "EGL/egl.h").read_text()
    for ret, name, params in re.findall(r"EGLAPI\s+(.*?)\s*EGLAPIENTRY\s+(egl\w+)\s*\(([^)]*)\);", text):
        protos.append((ret, name, params))
        seen.add(name)
    ext = (khronos / "EGL/eglext.h").read_text()
    wanted = set(EGL_EXTENSIONS)
    for ret, name, params in re.findall(r"EGLAPI\s+(.*?)\s*EGLAPIENTRY\s+(egl\w+)\s*\(([^)]*)\);", ext):
        if name in wanted and name not in seen:
            protos.append((ret, name, params))
            seen.add(name)
    missing = wanted - seen
    if missing:
        sys.exit(f"EGL extensions not found in eglext.h: {sorted(missing)}")
    return [(norm(r), n, split_params(p)) for r, n, p in protos]


def vulkan_protos(khronos):
    text = (khronos / "vulkan/vulkan_core.h").read_text()
    protos = []
    feature = None
    pos = 0
    # A feature starts at "#define VK_VERSION_1_0 1" or "#define VK_KHR_surface 1";
    # other "#define X 1" lines (VK_USE_64_BIT_PTR_DEFINES) are not features.
    pattern = re.compile(r"#define (VK_VERSION_\d+_\d+|VK_[A-Z]+_[a-z0-9_]+) 1\n|VKAPI_ATTR\s+(.*?)\s+VKAPI_CALL\s+(vk\w+)\s*\(([^;]*?)\);", re.S)
    for match in pattern.finditer(text, pos):
        if match.group(1):
            feature = match.group(1)
            continue
        if feature not in VULKAN_FEATURES and match.group(3) not in VULKAN_EXTENSIONS:
            continue
        protos.append((norm(match.group(2)), match.group(3), split_params(match.group(4))))
    names = [n for _, n, _ in protos]
    if len(names) != len(set(names)):
        sys.exit("duplicate Vulkan prototypes")
    missing = VULKAN_EXTENSIONS - set(names)
    if missing:
        sys.exit(f"Vulkan extension functions not found in vulkan_core.h: {sorted(missing)}")
    return protos


def arg_expr(api, param):
    ctype, name = param["type"], param["name"]
    if param["array"]:
        return f"static_cast<const void*>({name})"
    if ctype in HEX_TYPES or (api == "vulkan" and re.fullmatch(r"Vk\w*Flags(2)?(KHR)?", ctype)):
        return f"Hex{{static_cast<unsigned long long>({name})}}"
    if (ctype, name) in STR_PARAMS:
        return f"Str{{{name}}}"
    return name


def emit(api, protos, out):
    observed = OBSERVED[api]
    before, after = set(observed["before"]), set(observed["after"])
    shader_before, shader_after = set(SHADERS[api]["before"]), set(SHADERS[api]["after"])
    refusals, changes, done = (set(MODS[api][part]) for part in ("refuse", "change", "done"))
    modded = refusals | changes | done
    shaders = shader_before | shader_after | modded
    names = {n for _, n, _ in protos}
    unknown = (before | after | shaders) - names
    if unknown:
        sys.exit(f"{api}: observed functions not in the headers: {sorted(unknown)}")
    ns = {"gles": "gles", "egl": "egl", "vulkan": "vulkan"}[api]
    lines = [
        "// Generated by tools/render_log/generate.py. Do not edit: change the script.",
        f"// {len(protos)} {api} entry points.",
        f"// Included by {api}.cpp inside namespace robian::render_log::{ns}.",
        "",
        f"constexpr int kCount = {len(protos)};",
        "",
        "// Index of each entry point, for observers that call an original (k_glGetProgramiv).",
        "enum : int {",
    ]
    lines += [f"    k_{name} = {index}," for index, (_, name, _) in enumerate(protos)]
    lines += ["};", ""]
    for index, (ret, name, params) in enumerate(protos):
        decl = ", ".join(p["decl"] for p in params) or "void"
        call = ", ".join(p["name"] for p in params)
        types = ", ".join(p["type"] + (" " + p["array"] if p["array"] else "") for p in params)
        fn_type = f"{ret} (*)({types})"
        void = ret == "void"
        lines.append(f"// {index}: {ret} {name}({decl})")
        lines.append(f"template <int S> {ret} rt_w_{name}({decl}) {{")
        lines.append(f"    Call c(kApi, {index});")
        if name in shader_before | shader_after:
            lines.append("    const bool dump = dumping();")
        if name in modded:
            lines.append("    const bool mods = modding(kApi);")
        if params:
            args = "".join(f' c.arg("{p["name"]}", {arg_expr(api, p)});' for p in params)
            lines.append(f"    if (c.logging()) {{{args} }}")
        if name in before:
            lines.append(f"    if (c.active()) before_{name}({call});")
        if name in shader_before:
            lines.append(f"    if (dump) shader_dump::before_{name}({call});")
        if name in refusals:
            lines.append(f"    if (mods && shader_mods::refuse_{name}({call})) return;")
        original = f"reinterpret_cast<{fn_type}>(original({index}, S))"
        if name in changes | done:
            lines.append(f"    shader_mods::{kept(api)} kept;")
            lines.append(f"    {ret} (*const driver)({types}) = {original};")
            original = "driver"
        if name in changes:
            lines.append(f"    if (mods) shader_mods::change_{name}(kept, {call});")
        answered = f"shader_mods::done_{name}(kept, driver, {'' if void else 'r, '}{call});"
        if void:
            lines.append(f"    {original}({call});")
            if name in done:
                lines.append(f"    if (mods) {answered}")
            if name in after:
                lines.append(f"    if (c.active()) after_{name}({call});")
            if name in shader_after:
                lines.append(f"    if (dump) shader_dump::after_{name}({call});")
        else:
            lines.append(f"    {ret} r = {original}({call});")
            if name in done:
                lines.append(f"    if (mods) {answered}")
            if name in after:
                lines.append(f"    if (c.active()) after_{name}(r{', ' if call else ''}{call});")
            if name in shader_after:
                lines.append(f"    if (dump) shader_dump::after_{name}(r{', ' if call else ''}{call});")
            if name in STR_RETURNS:
                lines.append("    if (c.logging()) c.ret(Str{reinterpret_cast<const char*>(r)});")
            else:
                lines.append("    if (c.logging()) c.ret(r);")
            lines.append("    return r;")
        lines.append("}")
    lines.append("")
    for _, name, _ in protos:
        if name in shaders:
            more = ", ".join(f"reinterpret_cast<void*>(&rt_w_{name}<{slot}>)" for slot in range(2, SHADER_SLOTS))
            lines.append(f"void* const kMore_{name}[kSlots - 2] = {{{more}}};")
    lines.append("const Entry kEntries[kCount] = {")
    for ret, name, params in protos:
        more = f", kMore_{name}{', true' if name in SCENE else ''}" if name in shaders else ""
        lines.append(f'    {{"{name}", {{reinterpret_cast<void*>(&rt_w_{name}<0>), reinterpret_cast<void*>(&rt_w_{name}<1>)}}{more}}},')
    lines.append("};")
    lines.append("")
    out.write_text("\n".join(lines) + "\n")
    write_observers(out.parent / f"{api}_observers.inc", protos, before, after,
                    f"// Observers of {api} calls, defined by hand in RenderLog.")
    if shader_before | shader_after:
        write_observers(out.parent / f"{api}_shader_observers.inc", protos, shader_before, shader_after,
                        f"// Observers of the {api} calls that carry shaders, defined by hand in ShaderDump.")
    if modded:
        write_changes(out.parent / f"{api}_mod_changes.inc", api, protos, refusals, changes, done)


def kept(api):
    """What a wrapper keeps for ShaderMods while its call runs (gles_kept.h, vulkan_kept.h)."""
    return f"{api.capitalize()}Kept"


def write_changes(out, api, protos, refusals, changes, done):
    """Prototypes of what ShaderMods does in a call: its arguments, each by reference."""
    lines = []
    for ret, name, params in protos:
        if name in refusals:
            if ret != "void":
                sys.exit(f"{name}: a refused call has nothing to return")
            lines.append(f"bool refuse_{name}({', '.join(p['decl'] for p in params)});")
        if name not in changes | done:
            continue
        if any(p["array"] for p in params):
            sys.exit(f"{name}: an array cannot be changed by reference")
        arguments = "".join(f", {p['type']} &{p['name']}" for p in params)
        types = ", ".join(p["type"] for p in params)
        if name in changes:
            lines.append(f"void change_{name}({kept(api)} &kept{arguments});")
        if name in done:
            result = "" if ret == "void" else f", {ret} &result"
            lines.append(f"void done_{name}({kept(api)} &kept, {ret} (*driver)({types}){result}{arguments});")
    out.write_text("// Generated by tools/render_log/generate.py. Do not edit: change the script.\n"
                   f"// The {api} calls ShaderMods takes part in, defined by hand there.\n" + "\n".join(lines) + "\n")


def write_observers(out, protos, before, after, title):
    """Prototypes of the observers, so a missing one fails the build by name."""
    obs = []
    for ret, name, params in protos:
        decl = ", ".join(p["decl"] for p in params)
        if name in before:
            obs.append(f"void before_{name}({decl or 'void'});")
        if name in after and ret == "void":
            obs.append(f"void after_{name}({decl or 'void'});")
        elif name in after:
            obs.append(f"void after_{name}({ret} result{', ' if decl else ''}{decl});")
    out.write_text("// Generated by tools/render_log/generate.py. Do not edit: change the script.\n"
                   f"{title}\n" + "\n".join(obs) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--khronos", required=True, type=pathlib.Path)
    root = pathlib.Path(__file__).resolve().parents[2]
    parser.add_argument("--out", type=pathlib.Path, default=root / "engine/renderlog/generated")
    options = parser.parse_args()
    options.out.mkdir(parents=True, exist_ok=True)
    emit("gles", gles_protos(options.khronos), options.out / "gles_calls.inc")
    emit("egl", egl_protos(options.khronos), options.out / "egl_calls.inc")
    emit("vulkan", vulkan_protos(options.khronos), options.out / "vulkan_calls.inc")


if __name__ == "__main__":
    main()
