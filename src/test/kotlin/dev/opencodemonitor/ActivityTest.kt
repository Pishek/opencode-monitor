package dev.opencodemonitor

import java.nio.file.Path
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ActivityTest {
    private val directory = Path.of("/work/main")
    private val root = Session("a", null, "Review", "build", directory, 100_000, 95_000, State.IDLE)
    private val child = root.copy(id = "b", parentId = "a", started = 102_205, ended = null)

    private fun snapshot(vararg rows: Session) = SessionPage(rows.toList(), false).activity(emptyList())

    @Test
    fun `a lost turn with a live child waits until that child finishes`() {
        val page = SessionPage(listOf(root.copy(updated = 101_000L), child), false)
        val restored = page.recoverInterrupted(102_000L) { mapOf("a" to 99_000L) }
        val activity = restored.activity(emptyList())
        assertEquals(State.WAITING, activity.state)
        assertEquals(1, activity.runningChildren)
        assertEquals(3_000L, activity.roots.single().duration(104_000L))
        assertEquals(State.INTERRUPTED, snapshot(restored.sessions.first(), child.copy(ended = 104_000L)).roots.single().state)
    }

    @Test
    fun `a stale Air prompt cannot override a newer turn or updates since IDE startup`() {
        val old = root.copy(updated = 101_000L)
        for (prompt in listOf(94_000L, 95_000L, 100_001L)) {
            val page = SessionPage(listOf(old), false)
            assertEquals(page, page.recoverInterrupted(102_000L) { mapOf("a" to prompt) })
        }
        for (session in listOf(root, root.copy(updated = 102_000L), old.copy(ended = 101_000L), child)) {
            val page = SessionPage(listOf(session), false)
            assertEquals(page, page.recoverInterrupted(102_000L) { error("No old busy turns") })
        }
    }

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
    fun `failures remain in history without overriding a newer result or the next busy period`() {
        val error = root.copy(ended = 105_000, lastState = State.FAILED)
        assertEquals(State.FAILED, snapshot(error).state)
        assertEquals(State.WORKING, snapshot(error.copy(started = 106_000)).state)
        val success = root.copy(id = "new", ended = 110_000)
        val result = snapshot(error, success)
        assertEquals(State.IDLE, result.state)
        assertEquals(listOf(State.IDLE, State.FAILED), result.roots.map { it.state })
        assertEquals(State.IDLE, snapshot(root.copy(ended = 105_000), child.copy(ended = 104_000, lastState = State.FAILED)).state)
    }

    @Test
    fun `all active roots precede five complete trees ranked by their last finish`() {
        val done = (1..7).map { n ->
            root.copy(id = "done$n", started = 100L - n, ended = 1000L * n)
        }
        val nested = child.copy(parentId = "done1", started = 300, ended = 500)
        val leaf = child.copy(id = "leaf", parentId = nested.id, started = 400, ended = 8000, lastState = State.INTERRUPTED)
        val active = (1..6).map { root.copy(id = "live$it", started = it.toLong(), ended = null) }
        val rows = done + active + nested + leaf
        val result = snapshot(*rows.toTypedArray())
        assertEquals(6, result.activeRoots)
        assertEquals(0, result.runningChildren)
        assertEquals(State.WORKING, result.state)
        assertEquals(active.reversed(), result.roots.take(6).map { it.session })
        val history = result.roots.drop(6)
        assertEquals(listOf("done1", "done7", "done6", "done5", "done4"), history.map { it.session.id })
        assertEquals(leaf, history.first().children.single().children.single().session)
        assertEquals(result, snapshot(*rows.reversed().toTypedArray()))
    }

    @Test
    fun `waiting roots retain completed siblings and move to history only after the last child finishes`() {
        val waiting = root.copy(started = 100, ended = 500)
        val old = child.copy(id = "old", started = 200, ended = 400)
        val history = (1..5).map { root.copy(id = "h$it", ended = 105_000L + it) }
        val ongoing = snapshot(waiting, old, child, *history.toTypedArray())
        assertEquals(State.WAITING, ongoing.state)
        assertEquals(1, ongoing.activeRoots)
        assertEquals(1, ongoing.runningChildren)
        assertEquals(6, ongoing.roots.size)
        assertEquals(listOf(child, old), ongoing.roots.first().children.map { it.session })
        val finished = snapshot(waiting, old, child.copy(ended = 110_000), *history.toTypedArray())
        assertEquals(0, finished.activeRoots)
        assertEquals(0, finished.runningChildren)
        assertEquals(listOf("a", "h5", "h4", "h3", "h2"), finished.roots.map { it.session.id })
        assertEquals(2, finished.roots.first().children.size)
        val resumed = snapshot(waiting.copy(started = 112_000), old, child.copy(ended = 110_000), *history.toTypedArray())
        assertEquals(1, resumed.activeRoots)
        assertEquals(6, resumed.roots.size)
        assertEquals(1, resumed.roots.count { it.session.id == "a" })
    }

    @Test
    fun `unused sessions and completed orphans do not take a history slot`() {
        val empty = root.copy(started = null, ended = null)
        val orphan = child.copy(parentId = "outside", ended = 108_000)
        val done = root.copy(id = "done", started = 1, ended = 2)
        val result = snapshot(empty, orphan, done)
        assertEquals(listOf(done), result.roots.map { it.session })
    }

    @Test
    fun `truncated page retains activity without assigning an orphan to another root`() {
        val incomplete = SessionPage(listOf(child), true).activity(emptyList())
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
    fun `history labels switch at minute hour and local calendar boundaries`() {
        val noon = LocalDate.of(2026, 1, 1).atTime(12, 0).atZone(ZoneId.systemDefault())
        val now = noon.toInstant().toEpochMilli()
        val ru = Labels(true)
        val en = Labels(false)
        assertEquals("только что", ru.finishedAgo(now - 59_999, now))
        assertEquals("1 мин назад", ru.finishedAgo(now - 60_000, now))
        assertEquals("59m ago", en.finishedAgo(now - 3_599_999, now))
        assertEquals("1h ago", en.finishedAgo(now - 3_600_000, now))
        assertEquals("2 ч назад", ru.finishedAgo(now - 7_200_000, now))
        val yesterday = noon.minusHours(13).toInstant().toEpochMilli()
        assertEquals("вчера", ru.finishedAgo(yesterday, now))
        assertEquals("yesterday", en.finishedAgo(yesterday, now))
        val older = noon.minusDays(2).toInstant().toEpochMilli()
        assertEquals("30.12.2025", ru.finishedAgo(older, now))
        assertEquals("2025-12-30", en.finishedAgo(older, now))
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
