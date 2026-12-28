package dev.opencodemonitor

import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToolTimingsTest {
    private fun page(content: String, next: String = "null") =
        """{"data":[{"id":"msg","type":"assistant","content":[$content]}],"cursor":{"next":$next}}"""

    private val shell = """{"type":"tool","id":"a","name":"shell",
        "time":{"created":100,"ran":500,"completed":1700},
        "state":{"status":"completed","input":{"command":"go test ./..."},"content":[{"text":"private output"}]}}"""

    @Test
    fun `only timed finished calls count and skill timing identifies the loaded skill`() {
        val result = parseToolPage(page("""
            {"type":"text","text":"private message"},
            $shell,
            {"type":"tool","id":"s","name":"skill","time":{"ran":1700000000000,"completed":1700000000007},
             "state":{"status":"completed","input":{"id":"review"}}},
            {"type":"tool","id":"r","name":"read","time":{"ran":10,"completed":10},
             "state":{"status":"error","input":{"path":"missing.go"},"error":"private error"}},
            {"type":"tool","name":"custom","id":"c","time":{"ran":10,"completed":14},
             "state":{"status":"completed","input":{"token":"private input"}}},
            {"type":"tool","name":"shell","time":{"created":100,"completed":101}},
            {"type":"tool","name":"shell","time":{"ran":200}},
            {"type":"tool","name":"shell","time":{"ran":400,"completed":399}},
            {"type":"tool","name":"shell","time":{"ran":1,"completed":3},"state":{"status":"running"}}
        """))
        assertNull(result.next)
        assertEquals(listOf(
            ToolCall(ToolCallId("msg", "a"), "shell", "go test ./...", 1200, false),
            ToolCall(ToolCallId("msg", "s"), "skill", "review", 7, false),
            ToolCall(ToolCallId("msg", "r"), "read", "missing.go", 0, true),
            ToolCall(ToolCallId("msg", "c"), "custom", "c", 4, false),
        ), result.calls)
        assertFalse("private" in result.toString())
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    fun `paginates a selected session and sorts overlapping calls and tools by duration`(@TempDir dir: Path) {
        val first = page("""$shell,{"type":"tool","id":"r","name":"read","time":{"ran":500,"completed":2000},
            "state":{"status":"completed","input":{"path":"test.go"}}}""", "\"a+&/=\"")
        val second = page("""{"type":"text","text":"no calls"}""", "\"older\"")
        val last = page(shell.replace("1700", "2900"), "\"empty\"")
        val cli = stub(dir, """
            'api get /api/session/a%2Fb/message?type=assistant&order=desc&limit=25') printf '%s' '$first' ;;
            'api get /api/session/a%2Fb/message?type=assistant&cursor=a%2B%26%2F%3D&limit=25') printf '%s' '$second' ;;
            'api get /api/session/a%2Fb/message?type=assistant&cursor=older&limit=25') printf '%s' '$last' ;;
            'api get /api/session/a%2Fb/message?type=assistant&cursor=empty&limit=25') echo '{"data":[],"cursor":{}}' ;;
        """)
        val tools = cli.toolTimings("a/b")
        assertEquals(listOf("shell", "read"), tools.map { it.name })
        assertEquals(listOf(3600L, 1500L), tools.map { it.totalMillis })
        assertEquals(listOf(2400L, 1200L), tools.first().calls.map { it.millis })
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    fun `oversized page retries at the same cursor with a smaller limit`(@TempDir dir: Path) {
        val cli = stub(dir, """
            *'order=desc&limit=25') printf '%s' '${page(shell, "\"older\"")}' ;;
            *'cursor=older&limit=25') head -c 2097153 /dev/zero ;;
            *'cursor=older&limit=12') printf '%s' '${page(shell)}' ;;
        """)
        assertEquals(2400L, cli.toolTimings("id").single().totalMillis)
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    fun `never returns partial totals for a broken page or cursor cycle`(@TempDir dir: Path) {
        for (next in listOf("{}", page(shell, "\"loop\""))) {
            val cli = stub(dir, """
                *'order=desc&limit=25') printf '%s' '${page(shell, "\"loop\"")}' ;;
                *'cursor=loop&limit=25') printf '%s' '$next' ;;
            """)
            assertEquals(Problem.INVALID_RESPONSE, assertFailsWith<MonitorFailure> { cli.toolTimings("id") }.problem)
        }
    }

    private fun stub(dir: Path, responses: String): OpenCodeCli {
        val executable = dir.resolve("opencode")
        executable.writeText("#!/bin/sh\ncase \"${'$'}*\" in\n$responses\n*) exit 2 ;;\nesac\n")
        assertTrue(executable.toFile().setExecutable(true))
        return OpenCodeCli(dir, listOf(dir), Commands())
    }

    @Test
    fun `localized call counts and durations preserve short measurements`() {
        val ru = Labels(true)
        assertEquals(listOf("1 вызов", "4 вызова", "11 вызовов", "21 вызов"), listOf(1, 4, 11, 21).map(ru::calls))
        assertEquals("7 мс", ru.toolDuration(7))
        assertEquals("1,225 с", ru.toolDuration(1225))
        assertEquals("2 мин 9 с", ru.toolDuration(129341))
        assertEquals("1 call", Labels(false).calls(1))
        assertEquals("1.2 s", Labels(false).toolDuration(1200))
    }
}
