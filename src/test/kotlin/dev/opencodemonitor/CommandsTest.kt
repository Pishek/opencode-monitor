package dev.opencodemonitor

import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@DisabledOnOs(OS.WINDOWS)
class CommandsTest {
    @Test
    fun `timeout and nonzero exit do not prevent the next read`() {
        val commands = Commands(300)
        assertEquals(Problem.TIMEOUT, assertFailsWith<MonitorFailure> {
            commands.run(Path.of("/bin/sleep"), "10")
        }.problem)
        assertEquals(Problem.COMMAND, assertFailsWith<MonitorFailure> {
            commands.run(Path.of("/bin/sh"), "-c", "exit 2")
        }.problem)
        assertEquals("ok\n", commands.run(Path.of("/bin/echo"), "ok"))
    }

    @Test
    fun `a CLI stub and Git worktree metadata produce an active project snapshot`(@TempDir dir: Path) {
        val git = dir.resolve("git")
        git.writeText("#!/bin/sh\nprintf 'worktree /project\\0branch refs/heads/main\\0\\0worktree /feature\\0branch refs/heads/feat/task\\0\\0'\n")
        assertTrue(git.toFile().setExecutable(true))
        val cli = dir.resolve("opencode")
        cli.writeText(
            """
            |#!/bin/sh
            |case "${'$'}*" in
            |  'api get /api/project') echo '[{"id":"a","canonical":"/project"}]' ;;
            |  'api get /api/session?project=a&archived=false&order=desc&limit=101')
            |    echo '{"data":[{"projectID":"a","id":"s","time":{"busy":1},"location":{"directory":"/feature"}}]}' ;;
            |  *) exit 2 ;;
            |esac
            """.trimMargin(),
        )
        assertTrue(cli.toFile().setExecutable(true))
        val activity = OpenCodeCli(Path.of("/project"), listOf(dir), Commands()).snapshot()
        assertEquals(State.WORKING, activity.state)
        assertEquals("feat/task", activity.worktrees.single { it.directory == activity.roots.single().session.directory }.branch)
    }

    @Test
    fun `a lost Air turn stops at its last update after restart while a CLI turn keeps running`(@TempDir dir: Path) {
        val cli = dir.resolve("opencode")
        cli.writeText(
            """
            |#!/bin/sh
            |case "${'$'}3" in
            |  /api/project) echo '[{"id":"p","canonical":"/project"}]' ;;
            |  /api/session\?project=p*) echo '{"data":[
            |    {"id":"air","projectID":"p","location":{"directory":"/project"},"outcome":"succeeded",
            |     "time":{"busy":100000,"idle":90000,"updated":147767}},
            |    {"id":"terminal","projectID":"p","location":{"directory":"/project"},
            |     "time":{"busy":100000,"updated":147767}}
            |  ]}' ;;
            |  *) exit 2 ;;
            |esac
            """.trimMargin(),
        )
        assertTrue(cli.toFile().setExecutable(true))
        val client = OpenCodeCli(Path.of("/project"), listOf(dir), Commands())
        val activity = client.snapshot { mapOf("air" to 99_715L) }
        assertEquals(1, activity.activeRoots)
        assertEquals("terminal", activity.roots.first().session.id)
        val interrupted = activity.roots.last()
        assertEquals(State.INTERRUPTED, interrupted.state)
        assertEquals(147_767L, interrupted.lastFinishedAt)
        assertEquals(47_767L, interrupted.duration(43_300_000L))
        assertEquals(2, client.snapshot().activeRoots)
    }

    @Test
    fun `a fresh client restores completed sessions and their children from the project list`(@TempDir dir: Path) {
        val cli = dir.resolve("opencode")
        cli.writeText(
            """
            |#!/bin/sh
            |case "${'$'}3" in
            |  /api/project) echo '[{"id":"p","canonical":"/project"}]' ;;
            |  /api/session\?project=p*) echo '{"data":[
            |    {"id":"child","parentID":"root","projectID":"p","location":{"directory":"/project"},
            |     "time":{"busy":2000,"idle":7000}},
            |    {"id":"root","projectID":"p","location":{"directory":"/project"},
            |     "time":{"busy":1000,"idle":8000}}
            |  ]}' ;;
            |  *) exit 2 ;;
            |esac
            """.trimMargin(),
        )
        assertTrue(cli.toFile().setExecutable(true))
        fun reopen() = OpenCodeCli(Path.of("/project"), listOf(dir), Commands()).snapshot()
        val history = reopen()
        val session = history.roots.single()
        assertEquals("root", session.session.id)
        assertEquals(5000L, session.children.single().duration(System.currentTimeMillis()))
        assertEquals(0, history.activeRoots)
        assertEquals(history, reopen())
    }

    @Test
    fun `an empty project after adding origin does not hide the previous history`(@TempDir dir: Path) {
        val cli = dir.resolve("opencode")
        cli.writeText(
            """
            |#!/bin/sh
            |case "${'$'}3" in
            |  /api/project) echo '[
            |    {"id":"remote","canonical":"/project"},
            |    {"id":"initial","canonical":"/project"},
            |    {"id":"foreign","canonical":"/other"}
            |  ]' ;;
            |  /api/session\?project=remote*) echo '{"data":[]}' ;;
            |  /api/session\?project=initial*) echo '{"data":[
            |    {"id":"root","projectID":"initial","location":{"directory":"/project"},
            |     "time":{"busy":1,"idle":4,"updated":4}},
            |    {"id":"child","parentID":"root","projectID":"initial","location":{"directory":"/project"},
            |     "time":{"busy":2,"idle":3,"updated":3}}
            |  ]}' ;;
            |  *) exit 2 ;;
            |esac
            """.trimMargin(),
        )
        assertTrue(cli.toFile().setExecutable(true))
        val client = OpenCodeCli(Path.of("/project"), listOf(dir), Commands())
        val history = client.snapshot()
        val session = history.roots.single()
        assertEquals("root", session.session.id)
        assertEquals("child", session.children.single().session.id)
        assertEquals(history, client.snapshot())
    }

    @Test
    fun `only local children get assistant lookups and missing history leaves the tree usable`(@TempDir dir: Path) {
        val git = dir.resolve("git")
        git.writeText("#!/bin/sh\nprintf 'worktree /project\\0branch refs/heads/main\\0\\0worktree /one\\0detached\\0\\0'\n")
        assertTrue(git.toFile().setExecutable(true))
        val cli = dir.resolve("opencode")
        cli.writeText(
            """
            |#!/bin/sh
            |case "${'$'}3" in
            |  /api/project) echo '[{"id":"p","canonical":"/project"}]' ;;
            |  /api/session\?project=*) echo '{"data":[
            |    {"projectID":"p","id":"root","time":{"busy":1,"idle":2},"location":{"directory":"/project"}},
            |    {"projectID":"p","id":"a","parentID":"root","time":{"busy":2},"location":{"directory":"/project"}},
            |    {"projectID":"p","id":"b","parentID":"root","time":{"busy":2},"location":{"directory":"/project"}},
            |    {"projectID":"p","id":"c","parentID":"root","time":{"busy":2},"location":{"directory":"/other-clone"}}
            |  ]}' ;;
            |  '/api/session/a/message?type=assistant&order=desc&limit=5') echo '{"data":[{"type":"assistant",
            |    "content":[{"type":"tool","name":"shell","time":{"created":3},
            |    "state":{"status":"completed","input":{"workdir":"/one"}}}]}]}' ;;
            |  *) exit 2 ;;
            |esac
            """.trimMargin(),
        )
        assertTrue(cli.toFile().setExecutable(true))
        val client = OpenCodeCli(Path.of("/project"), listOf(dir), Commands())
        val base = client.snapshot()
        assertEquals(2, base.runningChildren)
        assertEquals(State.WAITING, base.state)
        val enriched = client.withToolWorktrees(base)
        assertEquals(setOf("a"), enriched.subagentWorktrees.keys)
        assertEquals("one", enriched.subagentWorktrees.getValue("a").single().label)
        assertEquals(enriched, client.snapshot())
    }
}
