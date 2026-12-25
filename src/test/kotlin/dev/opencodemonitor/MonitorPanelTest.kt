package dev.opencodemonitor

import java.awt.Component
import java.awt.Container
import java.nio.file.Path
import javax.swing.JLabel
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MonitorPanelTest {
    private fun Component.descendants(): List<Component> =
        if (this is Container) listOf(this) + components.flatMap { it.descendants() } else listOf(this)

    @Test
    fun `history follows live sessions and leaves the status bar counts clear when idle`() {
        SwingUtilities.invokeAndWait {
            val done = Session("past", null, "Past", "build", Path.of("/app"), 1000, 3000, State.IDLE)
            val child = done.copy(id = "child", parentId = done.id, title = "Checks")
            val live = done.copy(id = "live", title = "Live", ended = null)
            val button = MonitorButton {}
            val panel = MonitorPanel("project") {}
            fun render(vararg rows: Session): List<String> {
                val data = Snapshot.Ready(SessionPage(rows.toList(), false).activity(emptyList()))
                panel.render(data)
                button.render(data)
                return panel.descendants().filterIsInstance<JLabel>().map { it.text }
            }
            val history = Labels().history
            val mixed = render(done, child, live)
            val expected = listOf("Live", history, "Past", "Checks")
            assertEquals(expected, mixed.filter { it in expected })
            assertTrue(button.accessibleContext.accessibleName.contains(Labels().count(1, false)))
            assertTrue(history in render(done, child))
            assertEquals("OpenCode", button.accessibleContext.accessibleName.trim())
            assertFalse(history in render(live))
            assertTrue(Labels().empty in render())
        }
    }

    @Test
    fun `status and live popup preserve collapse and recover from disconnection`() {
        SwingUtilities.invokeAndWait {
            val now = System.currentTimeMillis()
            val root = Session("1", null, "Long title ".repeat(20), "build", Path.of("/app"), now - 5000, now - 3000, State.IDLE)
            val child = root.copy(id = "2", title = "<html>Untrusted", parentId = root.id, ended = null)
            val checkout = Worktree(Path.of("/worktrees/auth"), "feat/" + "auth".repeat(12))
            val base = SessionPage(listOf(root, child), false).activity(emptyList())
            val snapshot = Snapshot.Ready(base.copy(subagentWorktrees = mapOf(child.id to listOf(checkout))))
            val button = MonitorButton {}
            val panel = MonitorPanel("project") {}
            fun title() = panel.descendants().filterIsInstance<JLabel>().find { it.text == child.title }
            fun toggle() = panel.descendants().filterIsInstance<FlatButton>().single().doClick(0)
            button.render(snapshot)
            assertTrue(button.accessibleContext.accessibleName.contains("1"))
            assertTrue(button.preferredSize.width > 100)
            panel.render(snapshot)
            panel.size = panel.preferredSize
            panel.descendants().filterIsInstance<Container>().forEach { it.doLayout() }
            val timers = panel.descendants().filterIsInstance<JLabel>().filter { it.text.matches(Regex("\\d+:\\d+")) }
            assertEquals(2, timers.size)
            val branch = panel.descendants().filterIsInstance<JLabel>().single { it.text == checkout.branch }
            val branchRight = SwingUtilities.convertPoint(branch, branch.width, 0, panel).x
            assertTrue(branch.width > 0)
            assertTrue(branchRight < SwingUtilities.convertPoint(timers.last(), 0, 0, panel).x)
            assertTrue((title()?.parent as javax.swing.JPanel).toolTipText.contains("/worktrees/auth"))
            for (timer in timers) {
                val right = SwingUtilities.convertPoint(timer, timer.width, 0, panel).x
                assertTrue(right in panel.width * 3 / 4..panel.width)
            }
            val expanded = panel.preferredSize.height
            assertNull(requireNotNull(title()).getClientProperty("html"))
            toggle()
            assertTrue(panel.preferredSize.height < expanded)
            panel.render(snapshot)
            assertNull(title())
            toggle()
            assertEquals(child.title, title()?.text)
            val problem = Snapshot.Unavailable(Problem.TIMEOUT)
            panel.render(problem)
            button.render(problem)
            assertNull(title())
            assertFalse(button.accessibleContext.accessibleName.contains("1"))
            panel.render(snapshot)
            assertEquals(child.title, title()?.text)
            val other = Worktree(Path.of("/worktrees/other"), null)
            panel.render(Snapshot.Ready(base.copy(subagentWorktrees = mapOf(child.id to listOf(checkout, other)))))
            assertTrue(panel.descendants().filterIsInstance<JLabel>().any { it.text == Labels().worktreeCount(2) })
            assertTrue((title()?.parent as javax.swing.JPanel).toolTipText.contains("/worktrees/other"))
        }
    }
}
