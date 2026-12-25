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
    private val scope = projectScopes(base, git, projects).single()

    @Test
    fun `worktree list preserves spaces slashes and detached heads`() {
        assertEquals(listOf("main", "feat/mr", "other"), git.map { it.label })
        assertEquals("p", projectScopes(worktree, git, projects).single().projectId)
        assertTrue(scope.contains(worktree.resolve("subfolder"), git))
        assertFalse(scope.matchesProject("another", worktree))
        assertFalse(scope.contains(Path.of("/src/main-copy"), git))
    }

    @Test
    fun `project sandboxes work when Git is unavailable`() {
        val json = """[{"id":"p","canonical":"/src/main","sandboxes":["/tmp/work tree"]}]"""
        val known = projectScopes(worktree, emptyList(), json).single()
        assertEquals("p", known.projectId)
        assertTrue(known.contains(base, emptyList()))
        assertEquals("/api/session?project=p&archived=false&order=desc&limit=101", known.query)
    }

    @Test
    fun `unknown and global scopes are limited to the exact encoded directory`() {
        val unknown = projectScopes(Path.of("/src/a & b"), emptyList(), "[]").single()
        assertTrue(unknown.query.contains("directory=%2Fsrc%2Fa+%26+b&"))
        val global = projectScopes(base, emptyList(), """[{"id":"global","canonical":"/src/main"}]""").single()
        assertFalse(global.matchesProject("global", base.resolve("other")))
    }

    @Test
    fun `only one query per matching project and sandbox paths stay scoped to their owner`() {
        val json = """[
            {"id":"global","canonical":"/src/main"},
            {"id":"new","canonical":"/src/main"},
            {"id":"old","canonical":"/src/main","sandboxes":["/previous"]},
            {"id":"new","canonical":"/src/main"},
            {"id":"other","canonical":"/src/main-copy"}
        ]"""
        val scopes = projectScopes(worktree, git, json)
        assertEquals(listOf("new", "old"), scopes.map { it.projectId })
        assertFalse(scopes.first().contains(Path.of("/previous"), git))
        assertTrue(scopes.last().contains(Path.of("/previous"), git))
        assertTrue(scopes.all { it.contains(base, git) && it.contains(worktree, git) })
    }

    @Test
    fun `merged pages keep the latest copy and reconnect a child across project IDs`() {
        val old = parseSessions(
            """{"data":[
                {"id":"root","projectID":"p","location":{"directory":"/src/main"},"time":{"busy":1,"idle":2,"updated":3}},
                {"id":"child","projectID":"p","parentID":"root","location":{"directory":"/tmp/work tree"},
                 "time":{"busy":2,"idle":3,"updated":4}}
            ]}""", scope,
        )
        val current = parseSessions(
            """{"data":[
                {"id":"child","projectID":"q","parentID":"root","location":{"directory":"/tmp/work tree"},
                 "time":{"busy":5,"updated":6}}
            ]}""", scope.copy(projectId = "q"),
        )
        val merged = mergePages(listOf(old, current))
        assertEquals(merged, mergePages(listOf(current, old)))
        assertEquals(listOf("child", "root"), merged.sessions.map { it.id })
        assertFalse(merged.hasMore)
        val task = merged.activity(git).roots.single()
        assertEquals(State.WAITING, task.state)
        assertEquals(State.WORKING, task.children.single().state)
    }

    @Test
    fun `one shared limit applies after sorting by update time and removing duplicates`() {
        val sessions = (1..100).map { index ->
            Session("s$index", null, "Task", "build", base, 1, 2, State.IDLE, index.toLong())
        }
        val older = SessionPage(sessions.take(60), false)
        val newer = SessionPage(sessions.drop(50), false)
        val exact = mergePages(listOf(older, newer))
        assertEquals(sessions.reversed(), exact.sessions)
        assertFalse(exact.hasMore)
        assertTrue(mergePages(listOf(older.copy(hasMore = true), newer)).hasMore)
        val tied = sessions.last().copy(id = "z")
        val limited = mergePages(listOf(older, newer.copy(sessions = newer.sessions + tied)))
        assertTrue(limited.hasMore)
        assertEquals(listOf(tied) + sessions.reversed().take(99), limited.sessions)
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
        assertEquals(State.WORKING, result.activity(git).state)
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
