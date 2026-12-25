package dev.opencodemonitor

import com.intellij.util.ui.JBUI.CurrentTheme.StatusBar
import java.awt.Component
import java.awt.Container
import java.awt.Point
import java.nio.file.Path
import java.time.LocalDate
import java.time.ZoneId
import javax.swing.JLabel
import javax.swing.JScrollPane
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MonitorPanelTest {
    private fun Component.descendants(): List<Component> =
        if (this is Container) listOf(this) + components.flatMap { it.descendants() } else listOf(this)

    private fun MonitorPanel.layoutRows() {
        size = preferredSize
        descendants().filterIsInstance<Container>().forEach { it.doLayout() }
    }

    @Test
    fun `status text follows the IDE widget theme while the popup keeps its heading`() {
        SwingUtilities.invokeAndWait {
            val button = MonitorButton {}
            val status = button.descendants().filterIsInstance<JLabel>().single { it.text == "OpenCode" }
            assertEquals(StatusBar.font(), status.font)
            assertSame(StatusBar.Widget.FOREGROUND, status.foreground)
            button.model.isRollover = true
            assertSame(StatusBar.Widget.HOVER_FOREGROUND, status.foreground)
            button.open = true
            assertSame(StatusBar.Widget.PRESSED_FOREGROUND, status.foreground)
            button.model.isRollover = false
            button.open = false
            assertSame(StatusBar.Widget.FOREGROUND, status.foreground)
            val panel = MonitorPanel("project") {}
            val heading = panel.descendants().filterIsInstance<JLabel>().single { it.text == "OpenCode" }
            assertTrue(heading.font.isBold)
        }
    }

    @Test
    fun `repeated expansion grows above the same button without clipping a short list`() {
        SwingUtilities.invokeAndWait {
            val root = Session("1", null, "Greeting", "build", Path.of("/app"), 1000, 10000, State.IDLE)
            val children = listOf("one", "two").map { root.copy(id = it, parentId = root.id, title = it) }
            val panel = MonitorPanel("project") {}
            panel.render(Snapshot.Ready(SessionPage(children + root, false).activity(emptyList())))
            val anchor = Point(-360, 970)
            val width = px(120)
            fun bounds() = popupBounds(anchor, width, panel.preferredSize)
            fun toggle() = panel.descendants().filterIsInstance<FlatButton>().single().doClick(0)
            val compact = bounds()
            repeat(3) {
                toggle()
                panel.layoutRows()
                val expanded = bounds()
                assertEquals(anchor.x + width, expanded.x + expanded.width)
                assertEquals(anchor.y - px(6), expanded.y + expanded.height)
                assertTrue(expanded.y < compact.y)
                assertEquals(panel.preferredSize, expanded.size)
                assertFalse(panel.descendants().filterIsInstance<JScrollPane>().single().verticalScrollBar.isVisible)
                toggle()
                assertEquals(compact, bounds())
            }
        }
    }

    @Test
    fun `expansion at the scroll limit reveals the session and both subagents`() {
        lateinit var panel: MonitorPanel
        lateinit var scroll: JScrollPane
        SwingUtilities.invokeAndWait {
            val root = Session("past", null, "Greeting", "build", Path.of("/app"), 1000, 10000, State.IDLE)
            val children = listOf("one", "two").map { root.copy(id = it, parentId = root.id, title = it) }
            val active = (1..8).map { root.copy(id = "live$it", title = "Live $it", ended = null) }
            panel = MonitorPanel("project") {}
            panel.render(Snapshot.Ready(SessionPage(active + root + children, false).activity(emptyList())))
            panel.layoutRows()
            scroll = panel.descendants().filterIsInstance<JScrollPane>().single()
            assertTrue(scroll.verticalScrollBar.isVisible)
        }
        SwingUtilities.invokeAndWait {
            scroll.verticalScrollBar.value = scroll.verticalScrollBar.maximum
            panel.descendants().filterIsInstance<FlatButton>().last().doClick(0)
            panel.layoutRows()
        }
        SwingUtilities.invokeAndWait {
            val viewport = scroll.viewport
            val labels = panel.descendants().filterIsInstance<JLabel>()
            for (name in listOf("Greeting", "one", "two")) {
                val label = labels.single { it.text == name }
                val bounds = SwingUtilities.convertRectangle(label.parent, label.bounds, viewport.view)
                assertTrue(viewport.viewRect.contains(bounds), "$name at $bounds outside ${viewport.viewRect}")
            }
        }
    }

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
            val expected = listOf("Live", history, "Past")
            assertEquals(expected, mixed.filter { it in expected })
            assertFalse("Checks" in mixed)
            assertTrue(button.accessibleContext.accessibleName.contains(Labels().count(1, false)))
            assertTrue(history in render(done, child))
            assertEquals("OpenCode", button.accessibleContext.accessibleName.trim())
            assertFalse(history in render(live))
            assertTrue(Labels().empty in render())
        }
    }

    @Test
    fun `history uses the last child's finish and resets expansion when activity changes`() {
        SwingUtilities.invokeAndWait {
            val noon = LocalDate.of(2026, 12, 25).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val root = Session("1", null, "Build", "build", Path.of("/app"), noon - 122_000, noon - 120_000, State.IDLE)
            val child = root.copy(id = "2", title = "Checks", parentId = root.id, ended = noon)
            val panel = MonitorPanel("project") {}
            fun render(task: Session) {
                panel.render(Snapshot.Ready(SessionPage(listOf(task, child), false).activity(emptyList())))
            }
            fun texts() = panel.descendants().filterIsInstance<JLabel>().map { it.text }
            fun toggle() = panel.descendants().filterIsInstance<FlatButton>().single().doClick(0)
            val live = root.copy(started = noon + 1)
            render(live)
            assertTrue(child.title in texts())
            toggle()
            assertFalse(child.title in texts())

            render(root)
            val compactHeight = panel.preferredSize.height
            assertFalse(child.title in texts())
            panel.updateTimers(noon)
            assertTrue(Labels().finishedAgo(noon, noon) in texts())
            panel.updateTimers(noon + 720_000)
            assertTrue(Labels().finishedAgo(noon, noon + 720_000) in texts())
            toggle()
            assertTrue(panel.preferredSize.height > compactHeight)
            assertTrue(child.title in texts())
            assertTrue("00:02" in texts())
            render(root)
            assertTrue(child.title in texts())

            render(live)
            assertTrue(child.title in texts())
            render(root.copy(started = noon + 1, ended = noon + 2000))
            assertFalse(child.title in texts())
        }
    }

    @Test
    fun `a finished session without children expands to its branch and duration`() {
        SwingUtilities.invokeAndWait {
            val root = Session("1", null, "Build", "build", Path.of("/app"), 1000, 4000, State.FAILED)
            val data = SessionPage(listOf(root), false).activity(listOf(Worktree(root.directory, "main")))
            val panel = MonitorPanel("project") {}
            panel.render(Snapshot.Ready(data))
            fun row() = panel.descendants().filterIsInstance<FlatButton>().single()
            fun texts() = row().descendants().filterIsInstance<JLabel>().map { it.text }
            assertTrue(row().accessibleContext.accessibleName.contains(Labels().status(data.roots.single())))
            assertFalse("main" in texts())
            row().doClick(0)
            assertTrue("main" in texts())
            assertTrue("00:03" in texts())
            row().doClick(0)
            assertFalse("00:03" in texts())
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
            panel.layoutRows()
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
