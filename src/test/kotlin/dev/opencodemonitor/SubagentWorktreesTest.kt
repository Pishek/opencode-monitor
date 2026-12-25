package dev.opencodemonitor

import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SubagentWorktreesTest {
    private val main = Worktree(Path.of("/repo"), "main")
    private val feature = Worktree(Path.of("/repo/.trees/auth"), "feat/auth")
    private val detached = Worktree(Path.of("/tmp/work tree/two"), null)
    private val git = listOf(main, feature, detached)
    private val parent = Session("p", null, "Parent", "build", main.directory, 1000, 1200, State.IDLE)
    private val child = parent.copy(id = "a", parentId = "p", started = 1100, ended = null)
    private val tracker = SubagentWorktrees()

    private fun track(vararg sessions: Session, trees: List<Worktree> = git): Activity {
        val activity = SessionPage(listOf(parent) + sessions, false).activity(trees)
        return tracker.track(activity, trees)
    }

    private fun messages(vararg tools: String) =
        """{"data":[{"type":"assistant","content":[${tools.joinToString(",")}]}]}"""

    private fun tool(name: String, input: String, time: Long = 1200, status: String = "completed") =
        """{"type":"tool","name":"$name","time":{"created":$time},"state":{"status":"$status","input":$input}}"""

    private val shell = tool("shell", """{"workdir":"/tmp/work tree/two/src"}""", status = "running")

    @Test
    fun `child's own checkout wins without reading messages and survives removal`() {
        val moved = child.copy(directory = feature.directory.resolve("src"))
        val direct = track(moved)
        assertEquals(listOf(feature), direct.subagentWorktrees["a"])
        tracker.refresh(direct) { error("Unexpected message request") }
        val ended = moved.copy(ended = 5000)
        assertTrue(tracker.recognizes(ended))
        assertEquals(listOf(feature), track(ended, trees = listOf(main)).subagentWorktrees["a"])
        track()
        assertFalse(tracker.recognizes(ended))
    }

    @Test
    fun `two inherited sessions can use different worktrees with the same title`() {
        val second = child.copy(id = "b")
        val activity = tracker.refresh(track(child, second)) {
            if (it.id == "a") messages(shell) else messages(tool("edit", """{"path":".trees/auth/src/service.kt"}"""))
        }
        assertEquals(mapOf("a" to listOf(detached), "b" to listOf(feature)), activity.subagentWorktrees)
        assertEquals(2, activity.runningChildren)
        assertEquals(State.WAITING, activity.state)
    }

    @Test
    fun `multi-file patches and writes only contribute other known checkouts once`() {
        val patch = """{"type":"tool","name":"patch","time":{"created":1400},"state":{"status":"completed",
            "metadata":{"files":[{"file":"src/main.kt"},{"file":".trees/auth/foo.kt"},{"file":"outside.kt"}]}}}"""
        val activity = tracker.refresh(track(child)) {
            messages(patch, tool("write", """{"path":"/tmp/work tree/two/foo"}"""), shell)
        }
        assertEquals(listOf(feature, detached), activity.subagentWorktrees["a"])
    }

    @Test
    @EnabledOnOs(OS.MAC)
    fun `macOS aliases match the canonical temporary checkout reported by Git`() {
        val other = Worktree(Path.of("/private/var/folders/test"), null)
        val trees = listOf(main, other)
        assertEquals(other, trees.checkout(Path.of("/var/folders/test/src")))
        assertEquals(detached, git.checkout(Path.of("/private/tmp/work tree/two")))
    }

    @Test
    fun `ignore reads command strings unrelated paths failed edits and calls outside the turn`() {
        val path = """{"path":"/repo/.trees/auth/readme"}"""
        val activity = tracker.refresh(track(child.copy(ended = 4000)), now = 8000) {
            messages(
                tool("read", path), tool("edit", path, status = "error"), tool("write", path, time = 1099),
                tool("edit", path, time = 4001), tool("shell", """{"command":"cd /repo/.trees/auth"}"""),
                tool("shell", """{"workdir":"/repo/.trees/auth-copy"}"""),
                tool("shell", """{"workdir":"/tmp/work tree/two/../other"}"""),
                tool("shell", """{"workdir":"\u0000"}"""),
            )
        }
        assertTrue(activity.subagentWorktrees.isEmpty())
    }

    @Test
    fun `same checkout skips messages and new checkouts are detected during a run`() {
        val first = track(child, trees = listOf(main))
        tracker.refresh(first) { error("No other worktree") }
        val second = tracker.refresh(track(child), now = 3000) { messages(shell) }
        assertEquals(listOf(detached), second.subagentWorktrees["a"])
        tracker.refresh(track(child), now = 4000) { error("Polled too soon") }
        val done = child.copy(ended = 3800)
        val final = tracker.refresh(track(done, trees = listOf(main)), now = 4000) { messages() }
        assertEquals(listOf(detached), final.subagentWorktrees["a"])
        tracker.refresh(track(done), now = 7000) { error("Already finished") }
        val resumed = done.copy(started = 6000)
        assertFalse(tracker.recognizes(resumed))
        assertTrue(tracker.refresh(track(resumed)) { messages(shell) }.subagentWorktrees.isEmpty())
    }

    @Test
    fun `old history keeps its labels without reading old messages`() {
        val old = child.copy(ended = 2000)
        val recent = child.copy(id = "b", ended = 2001)
        val direct = old.copy(id = "c", directory = feature.directory)
        val requested = mutableListOf<String>()
        val result = tracker.refresh(track(old, recent, direct), now = 62_001) {
            requested.add(it.id)
            messages(shell)
        }
        assertEquals(listOf(recent.id), requested)
        assertEquals(3, result.roots.single().children.size)
        assertEquals(listOf(feature), result.subagentWorktrees[direct.id])
        assertEquals(listOf(detached), result.subagentWorktrees[recent.id])
        val later = tracker.refresh(track(old, recent, direct), now = 200_000) { error("Old history") }
        assertEquals(result, later)
    }

    @Test
    fun `a failed lookup does not clear a label or prevent another lookup`() {
        tracker.refresh(track(child), now = 3000) { messages(shell) }
        val second = child.copy(id = "b")
        val result = tracker.refresh(track(child, second), now = 6000) {
            if (it.id == "a") throw MonitorFailure(Problem.TIMEOUT) else messages(shell)
        }
        assertEquals(2, result.subagentWorktrees.size)
        assertEquals(result, tracker.refresh(track(child, second), now = 9000) { "bad JSON" })
    }

    @Test
    fun `a completed child keeps its own branch when a checkout is reused`() {
        val done = child.copy(directory = feature.directory, ended = 2000)
        track(done)
        val updated = track(done, trees = listOf(main, feature.copy(branch = "feat/next")))
        assertEquals(listOf(feature), updated.subagentWorktrees[done.id])
    }

    @Test
    fun `a batch is bounded and remaining sessions get the next turn`() {
        val agents = Array(6) { child.copy(id = it.toString()) }
        val first = tracker.refresh(track(*agents), now = 3000) { messages(shell) }
        assertEquals(4, first.subagentWorktrees.size)
        val second = tracker.refresh(track(*agents), now = 4000) { messages(shell) }
        assertEquals(6, second.subagentWorktrees.size)
    }
}
