package dev.opencodemonitor

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpenCodeTest {
    private val base = Path.of("/src/main")
    private val worktree = Path.of("/tmp/work tree")
    private val git = parseWorktrees(
        "worktree /src/main\u0000HEAD abc\u0000branch refs/heads/main\u0000\u0000" +
            "worktree /tmp/work tree\u0000HEAD def\u0000branch refs/heads/feat/mr\u0000\u0000" +
            "worktree /tmp/other\u0000HEAD fed\u0000detached\u0000\u0000",
    )
    private val projects = """[{"id":"p","canonical":"/src/main","sandboxes":[]}]"""
    private val scope = projectScope(base, git, projects)

    @Test
    fun `worktree list preserves spaces slashes and detached heads`() {
        assertEquals(listOf("main", "feat/mr", "other"), git.map { it.label })
        assertEquals("p", projectScope(worktree, git, projects).projectId)
        assertTrue(scope.contains(worktree.resolve("subfolder")))
        assertFalse(scope.matchesProject("another", worktree))
        assertFalse(scope.contains(Path.of("/src/main-copy")))
    }

    @Test
    fun `project sandboxes work when Git is unavailable`() {
        val known = projectScope(worktree, emptyList(), """[{"id":"p","canonical":"/src/main","sandboxes":["/tmp/work tree"]}]""")
        assertEquals("p", known.projectId)
        assertTrue(known.contains(base))
        assertEquals("/api/session?project=p&archived=false&order=desc&limit=101", known.query)
    }

    @Test
    fun `unknown and global scopes are limited to the exact encoded directory`() {
        val unknown = projectScope(Path.of("/src/a & b"), emptyList(), "[]")
        assertTrue(unknown.query.contains("directory=%2Fsrc%2Fa+%26+b&"))
        val global = projectScope(base, emptyList(), """[{"id":"global","canonical":"/src/main"}]""")
        assertFalse(global.matchesProject("global", base.resolve("other")))
    }

    @Test
    fun `v2 response ignores unrelated rows and supports missing titles and prior results`() {
        val result = parseSessions(
            """{"data":[
                {"id":"a","projectID":"p","agent":"build","time":{"busy":7000,"idle":3000},
                 "location":{"directory":"/src/main"},"outcome":"failed","extra":42},
                {"id":"b","parentID":"a","title":"Задача","projectID":"p","time":{"busy":1000,"idle":3000},
                 "location":{"directory":"/tmp/work tree"},"outcome":"interrupted"},
                {"id":"other","projectID":"x","location":{"directory":"/src/main"}}
            ],"cursor":{"next":"next-page"}}""",
            scope,
        )
        assertFalse(result.hasMore)
        assertEquals(2, result.sessions.size)
        assertEquals("build · a", result.sessions.first().title)
        assertEquals(State.WORKING, result.activity(git, 8000).state)
        assertEquals(State.INTERRUPTED, result.sessions.last().lastState)
    }

    @Test
    fun `a next cursor can point to an empty page even at exactly 100 sessions`() {
        fun page(size: Int): SessionPage {
            val rows = (1..size).joinToString(",") {
                """{"id":"s$it","projectID":"p","time":{"busy":1},"location":{"directory":"/src/main"}}"""
            }
            return parseSessions("""{"data":[$rows],"cursor":{"previous":"prev","next":"next"}}""", scope)
        }

        assertFalse(page(5).hasMore)
        assertFalse(page(100).hasMore)
        val limited = page(101)
        assertTrue(limited.hasMore)
        assertEquals(100, limited.sessions.size)
        assertEquals("s100", limited.sessions.last().id)
    }

    @Test
    fun `malformed data cannot turn into an empty or successful run`() {
        for (invalid in listOf("not json", "[]", "{}", """{"data":[{}]}""", """{"data":"invalid"}""")) {
            assertEquals(Problem.INVALID_RESPONSE, assertFailsWith<MonitorFailure> { parseSessions(invalid, scope) }.problem)
        }
        assertEquals(Problem.NO_CLI, assertFailsWith<MonitorFailure> {
            OpenCodeCli(base, emptyList(), Commands()).snapshot()
        }.problem)
    }
}
