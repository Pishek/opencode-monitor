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
import kotlin.test.assertTrue

class TokenUsageTest {
    private val session = """{"data":{"id":"a/b","tokens":{"input":10,"output":20,"reasoning":3,
        "cache":{"read":5000000000,"write":4}}}}""".trimIndent()

    private val context = """
        {"data":{"sessionID":"a/b","window":{"measured":500,"limit":1000,"compactionTrigger":850},
          "compactionCount":1,"estimatedTotal":495,
          "steps":[{"prompt":600,"delta":600,"label":"summary"},{"prompt":500,"delta":-100,"label":"read","messageID":"m2"}],
          "prompt":{"system":[{"source":"core/mcp-guidance",
            "text":"<server name=\"one\">secret</server>\n<server name=\"two\">longer\nblock</server>"}],
            "tools":[{"label":"read","tokens":12,"text":"secret"},{"label":"shell","tokens":20}]},
          "buckets":[
            {"id":"mcp","tokens":75,"count":1,"items":[
              {"label":"mcp-guidance","tokens":75,"ref":{"source":"core/mcp-guidance"}}]},
            {"id":"cm_catalog","tokens":120,"count":2,"items":[
              {"label":"Tools","tokens":32,"ref":{"kind":"tools"}},{"label":"codemode","tokens":88}]},
            {"id":"files","tokens":300,"count":4,"items":[
              {"label":"a/file","tokens":120},{"label":"b/file","tokens":90},{"label":"a/file","tokens":60}]}
          ]}}
    """.trimIndent()

    @Test
    fun `keeps measured window separate from estimates and allows negative step deltas`() {
        val result = parseContextUsage(context, "a/b")
        assertEquals(500L, result.measured)
        assertEquals(495L, result.estimated)
        assertEquals(850L, result.compactionTrigger)
        assertEquals(1L, result.compactions)
        assertEquals(UsageStep(500, -100, "read", "m2"), result.steps.last())
        val files = result.buckets.last()
        assertEquals(listOf(UsageItem("a/file", 180, 2), UsageItem("b/file", 90)), files.items)
        assertEquals(1L, files.omitted)
    }

    @Test
    fun `splits guidance and definitions without retaining prompt bodies`() {
        val result = parseContextUsage(context, "a/b")
        assertFalse("secret" in result.toString())
        val (mcp, tools) = result.buckets
        assertEquals(listOf(UsageItem("two", 40), UsageItem("one", 34)), mcp.items)
        assertEquals(listOf(UsageItem("codemode", 88), UsageItem("shell", 20), UsageItem("read", 12)), tools.items)
        assertEquals(0L, tools.omitted)
        val fallback = parseContextUsage(context.replace("<server ", "<unknown "), "a/b")
        assertEquals(listOf(UsageItem("mcp-guidance", 75)), fallback.buckets.first().items)
    }

    @Test
    fun `rejects another session malformed counters and missing fields`() {
        for (invalid in listOf(context.replace("a/b", "other"), "{}", "bad json", context.replace("500", "-1"))) {
            assertEquals(Problem.INVALID_RESPONSE, assertFailsWith<MonitorFailure> {
                parseContextUsage(invalid, "a/b")
            }.problem)
        }
        assertFailsWith<MonitorFailure> { parseSessionTokens(session, "other") }
        assertFailsWith<MonitorFailure> { parseSessionTokens(session.replace("cache", "old"), "a/b") }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    fun `both queries use the exact encoded session ID and preserve large cache counters`(@TempDir dir: Path) {
        val stub = dir.resolve("opencode")
        stub.writeText(
            """
            |#!/bin/sh
            |case "${'$'}*" in
            |  'api get /api/session/a%2Fb') printf '%s' '$session' ;;
            |  'api get /api/experimental/session/a%2Fb/context/usage?topItems=50&includeText=true') printf '%s' '$context' ;;
            |  *) exit 2 ;;
            |esac
            """.trimMargin(),
        )
        assertTrue(stub.toFile().setExecutable(true))
        val cli = OpenCodeCli(dir, listOf(dir), Commands())
        assertEquals(Problem.COMMAND, assertFailsWith<MonitorFailure> { cli.contextUsage("missing") }.problem)
        assertEquals(SessionTokens(10, 20, 3, 5_000_000_000, 4), cli.sessionTokens("a/b"))
        assertEquals(parseContextUsage(context, "a/b"), cli.contextUsage("a/b"))
    }
}
