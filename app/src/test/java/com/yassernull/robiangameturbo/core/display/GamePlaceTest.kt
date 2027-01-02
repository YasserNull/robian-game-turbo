package com.yassernull.robiangameturbo.core.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class GamePlaceTest {
    @Test
    fun readsTheCpusetLine() {
        assertEquals("foreground", GamePlace.cpuset("4:memory:/\n3:cpuset:/foreground\n0::/uid_10230/pid_9000\n"))
        assertEquals("top-app", GamePlace.cpuset("2:cpu,cpuset:/top-app"))
        assertEquals("root", GamePlace.cpuset("3:cpuset:/"))
        assertNull(GamePlace.cpuset("0::/uid_10230/pid_9000"))
    }

    @Test
    fun describesOnlyTheGamesProcesses() {
        val proc = Files.createTempDirectory("proc").toFile()
        fun process(pid: String, name: String, cgroup: String, rank: String) {
            val dir = proc.resolve(pid).apply { mkdirs() }
            dir.resolve("cmdline").writeText("$name\u0000--flag\u0000")
            dir.resolve("cgroup").writeText(cgroup)
            dir.resolve("oom_score_adj").writeText("$rank\n")
        }
        process("100", "com.game", "3:cpuset:/foreground\n", "100")
        process("101", "com.game:push", "3:cpuset:/background\n", "900")
        process("102", "com.gamer", "3:cpuset:/top-app\n", "0")
        proc.resolve("self").mkdirs()
        val line = GamePlace.describe("com.game", proc)!!
        assertEquals(true, line.startsWith("Game processes: "))
        assertEquals(true, line.contains("com.game (100) in foreground, ranked 100"))
        assertEquals(true, line.contains("com.game:push (101) in background, ranked 900"))
        assertEquals(false, line.contains("com.gamer"))
        assertNull(GamePlace.describe("com.other", proc))
        proc.deleteRecursively()
    }
}
