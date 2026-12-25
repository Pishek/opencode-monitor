package dev.opencodemonitor

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ActivityTest {
    private val directory = Path.of("/work/main")
    private val root = Session("a", null, "Review", "build", directory, 100_000, 95_000, State.IDLE)
    private val child = root.copy(id = "b", parentId = "a", started = 102_205, ended = null)

    private fun snapshot(vararg rows: Session) = SessionPage(rows.toList(), false).activity(emptyList(), 115_000)

    @Test
    fun `Air Monitor Live transitions follow execution timestamps even with a previous outcome`() {
        val waiting = root.copy(ended = 103_527)
        val finished = child.copy(ended = 111_996)
        val resumed = waiting.copy(started = 111_999)
        val snapshots = listOf(
            snapshot(root),
            snapshot(child, root),
            snapshot(waiting, child),
            snapshot(resumed, finished),
            snapshot(resumed.copy(ended = 113_437), finished),
        )
        assertEquals(
            listOf(State.WORKING, State.WORKING, State.WAITING, State.WORKING, State.IDLE),
            snapshots.map { it.state },
        )
        assertEquals(listOf(1, 1, 1, 1, 0), snapshots.map { it.activeRoots })
        assertEquals(listOf(0, 1, 1, 0, 0), snapshots.map { it.runningChildren })
        assertEquals(8_469L, snapshots[2].roots.single().duration(111_996))
        assertEquals(9_791L, snapshots.last().roots.single().children.single().duration(115_000))
    }

    @Test
    fun `nested agents are counted exactly once and keep idle ancestors visible`() {
        val old = root.copy(started = 10, ended = 100)
        val middle = child.copy(started = 50, ended = 90)
        val leaf = child.copy(id = "c", parentId = middle.id)
        val result = snapshot(leaf, middle, old, child.copy(id = "d"))
        assertEquals(1, result.activeRoots)
        assertEquals(2, result.runningChildren)
        assertEquals(2, result.roots.single().children.size)
        assertEquals(State.WAITING, result.roots.single().children.single { it.session.id == "b" }.state)
    }

    @Test
    fun `two worktrees with identical session names stay separate`() {
        val second = root.copy(id = "other", directory = Path.of("/work/feature"))
        val secondChild = child.copy(id = "c", parentId = second.id, directory = second.directory)
        val result = snapshot(root.copy(ended = 102_900), second, child, secondChild)
        assertEquals(2, result.activeRoots)
        assertEquals(2, result.runningChildren)
        assertEquals(State.WORKING, result.state)
        assertTrue(result.roots.all { it.children.single().session.parentId == it.session.id })
        assertTrue(result.roots.all { it.children.single().session.directory == it.session.directory })
    }

    @Test
    fun `recent failures expire and the next busy period overrides their outcome`() {
        val error = root.copy(ended = 105_000, lastState = State.FAILED)
        assertEquals(State.FAILED, snapshot(error).state)
        assertEquals(State.WORKING, snapshot(error.copy(started = 106_000)).state)
        assertTrue(SessionPage(listOf(error), false).activity(emptyList(), 165_001).roots.isEmpty())
        assertEquals(State.IDLE, snapshot(root.copy(ended = 105_000), child.copy(ended = 104_000, lastState = State.FAILED)).state)
    }

    @Test
    fun `truncated page retains activity without assigning an orphan to another root`() {
        val incomplete = SessionPage(listOf(child), true).activity(emptyList(), 110_000)
        assertTrue(incomplete.limited)
        assertEquals("a", incomplete.roots.single().session.parentId)
        assertEquals(1, incomplete.activeRoots)
    }

    @Test
    fun `cycles and repeated ids are invalid snapshots`() {
        assertFailsWith<MonitorFailure> { snapshot(root.copy(parentId = child.id), child) }
        assertFailsWith<MonitorFailure> { snapshot(root, root) }
    }

    @Test
    fun `durations and counters support long runs and plural forms`() {
        assertEquals("01:03", durationText(63_500))
        assertEquals("1:01:02", durationText(3_662_000))
        assertEquals("11 сессий", Labels(true).count(11, false))
        assertEquals("21 сабагент", Labels(true).count(21, true))
        assertEquals("2 subagents", Labels(false).count(2, true))
    }
}
