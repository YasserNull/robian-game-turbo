package com.yassernull.robiangameturbo.core.display

import java.io.File

/**
 * Where the system runs a game's processes: their CPU group (cpuset: top-app gets every core,
 * foreground fewer on most phones) and how the system ranks them (oom_score_adj: 0 is the app in
 * front, 100 a visible one, 200 and more one in the background). A game on a separate screen is
 * not the app in front of the phone's screen, which may hold it back. Read from /proc, which the
 * screen service, as shell or root, may read for every app.
 */
internal object GamePlace {
    /** One line for the log, or null when no process of |packageName| runs. */
    fun describe(packageName: String, proc: File = File("/proc")): String? {
        val places = proc.listFiles { file -> file.name.all(Char::isDigit) }.orEmpty().mapNotNull { dir ->
            val name = runCatching { File(dir, "cmdline").readText().substringBefore('\u0000') }.getOrNull()
            if (name != packageName && name?.startsWith("$packageName:") != true) return@mapNotNull null
            val group = runCatching { cpuset(File(dir, "cgroup").readText()) }.getOrNull() ?: "?"
            val rank = runCatching { File(dir, "oom_score_adj").readText().trim() }.getOrNull() ?: "?"
            "$name (${dir.name}) in $group, ranked $rank"
        }
        return if (places.isEmpty()) null else "Game processes: " + places.joinToString("; ")
    }

    /** The cpuset group of a /proc/<pid>/cgroup text, without its leading slash; "/" is "root". */
    fun cpuset(cgroup: String): String? = cgroup.lineSequence()
        .map { it.split(':', limit = 3) }
        .firstOrNull { it.size == 3 && it[1].split(',').contains("cpuset") }
        ?.get(2)?.trim()?.removePrefix("/")?.ifEmpty { "root" }
}
