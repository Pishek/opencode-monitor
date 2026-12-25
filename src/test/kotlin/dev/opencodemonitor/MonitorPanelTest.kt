package dev.opencodemonitor

import com.intellij.util.ui.JBUI.CurrentTheme.StatusBar
import java.awt.Component
import java.awt.Container
import java.awt.Point
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.nio.file.Path
import java.time.LocalDate
import java.time.ZoneId
import javax.swing.JLabel
import javax.swing.JScrollPane
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MonitorPanelTest {
    private fun testPanel() = MonitorPanel("project", { error("Unexpected chat request: $it") }) {}

    private fun Component.descendants(): List<Component> =
        if (this is Container) listOf(this) + components.flatMap { it.descendants() } else listOf(this)

    private fun MonitorPanel.layoutRows() {
        size = preferredSize
        descendants().filterIsInstance<Container>().forEach { it.doLayout() }
    }

    private fun Component.paintedImage(): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        try {
            paint(graphics)
        } finally {
            graphics.dispose()
        }
        return image
    }

    private fun Component.mouse(event: Int) = dispatchEvent(MouseEvent(this, event, 0, 0, 1, 1, 0, false))

    @Test
    fun `chat buttons follow exact IDs and do not toggle the session`() {
        SwingUtilities.invokeAndWait {
            val root = Session("main", null, "Same title", "build", Path.of("/app"), 1000, 9000, State.IDLE)
            val child = root.copy(id = "child", parentId = root.id, directory = Path.of("/other"))
            val other = child.copy(id = "unavailable")
            val snapshot = Snapshot.Ready(SessionPage(listOf(root, child, other), false).activity(emptyList()))
            val opened = mutableListOf<String>()
            val panel = MonitorPanel("project", { opened.add(it) }) {}
            fun buttons() = panel.descendants().filterIsInstance<ChatButton>()
            fun toggle() = panel.descendants().filterIsInstance<FlatButton>().single { it !is ChatButton }
            panel.render(snapshot)
            assertTrue(buttons().isEmpty())
            panel.render(snapshot, chatIds = setOf(root.id, child.id))
            buttons().single().doClick(0)
            assertEquals(listOf(root.id), opened)
            assertEquals(1, buttons().size)
            toggle().doClick(0)
            panel.layoutRows()
            assertEquals(2, buttons().size)
            val height = panel.preferredSize.height
            buttons().last().doClick(0)
            assertEquals(listOf(root.id, child.id), opened)
            assertEquals(height, panel.preferredSize.height)
            panel.render(snapshot, chatIds = emptySet())
            assertTrue(buttons().isEmpty())
            assertEquals(height, panel.preferredSize.height)
        }
    }

    @Test
    fun `chat arrow appears on row hover without moving the label`() {
        SwingUtilities.invokeAndWait {
            val root = Session("id", null, "Greeting", "build", Path.of("/app"), 1000, null, State.IDLE)
            val panel = testPanel()
            panel.render(Snapshot.Ready(SessionPage(listOf(root), false).activity(emptyList())), chatIds = setOf(root.id))
            panel.layoutRows()
            val row = panel.descendants().filterIsInstance<FlatButton>().single { it !is ChatButton }
            val button = row.descendants().filterIsInstance<ChatButton>().single()
            val title = row.descendants().filterIsInstance<JLabel>().single { it.text == root.title }
            val original = title.bounds
            fun painted(): Boolean {
                val image = button.paintedImage()
                return image.getRGB(0, 0, image.width, image.height, null, 0, image.width).any { it != 0 }
            }
            assertFalse(painted())
            row.mouse(MouseEvent.MOUSE_ENTERED)
            assertTrue(painted())
            assertEquals(original, title.bounds)
            row.mouse(MouseEvent.MOUSE_EXITED)
            assertFalse(painted())
            button.model.isRollover = true
            assertTrue(painted())
        }
    }

    @Test
    fun `sessions and subagents highlight the whole row including over the chat arrow`() {
        SwingUtilities.invokeAndWait {
            val root = Session("root", null, "Greeting", "build", Path.of("/app"), 1000, 9000, State.IDLE)
            val child = root.copy(id = "child", parentId = root.id, title = "Checks")
            val panel = testPanel()
            val snapshot = Snapshot.Ready(SessionPage(listOf(root, child), false).activity(emptyList()))
            panel.render(snapshot, chatIds = setOf(root.id, child.id))
            panel.descendants().filterIsInstance<FlatButton>().single { it !is ChatButton }.doClick(0)
            panel.layoutRows()
            val rows = panel.descendants().filterIsInstance<JScrollPane>().single().viewport.view as Container
            fun Component.highlighted(): Boolean {
                val image = paintedImage()
                return listOf(px(5), width - px(5)).all { image.getRGB(it, height / 2) == hover.rgb }
            }
            for (row in rows.components.takeLast(2)) {
                val chat = row.descendants().filterIsInstance<ChatButton>().single()
                val edge = SwingUtilities.convertPoint(chat, px(3), chat.height / 2, row)
                fun chatBackground() = row.paintedImage().getRGB(edge.x, edge.y)
                assertFalse(row.highlighted())
                row.mouse(MouseEvent.MOUSE_ENTERED)
                assertTrue(row.highlighted())
                assertEquals(hover.rgb, chatBackground())
                row.mouse(MouseEvent.MOUSE_EXITED)
                chat.mouse(MouseEvent.MOUSE_ENTERED)
                assertTrue(row.highlighted())
                assertNotEquals(hover.rgb, chatBackground())
                chat.mouse(MouseEvent.MOUSE_EXITED)
                row.mouse(MouseEvent.MOUSE_ENTERED)
                assertEquals(hover.rgb, chatBackground())
                row.mouse(MouseEvent.MOUSE_EXITED)
                assertFalse(row.highlighted())
            }
            panel.render(snapshot, chatIds = emptySet())
            panel.layoutRows()
            val withoutChat = rows.components.last()
            withoutChat.mouse(MouseEvent.MOUSE_ENTERED)
            assertTrue(withoutChat.highlighted())
            withoutChat.mouse(MouseEvent.MOUSE_EXITED)
            assertFalse(withoutChat.highlighted())
        }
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
            val panel = testPanel()
            val heading = panel.descendants().filterIsInstance<JLabel>().single { it.text == "OpenCode" }
            assertTrue(heading.font.isBold)
        }
    }

    @Test
    fun `repeated expansion grows above the same button without clipping a short list`() {
        SwingUtilities.invokeAndWait {
            val root = Session("1", null, "Greeting", "build", Path.of("/app"), 1000, 10000, State.IDLE)
            val children = listOf("one", "two").map { root.copy(id = it, parentId = root.id, title = it) }
            val panel = testPanel()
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
            panel = testPanel()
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
            val panel = testPanel()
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
            val panel = testPanel()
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
    fun `a finished session keeps its branch when toggled and expands to its duration`() {
        SwingUtilities.invokeAndWait {
            val root = Session("1", null, "Build", "build", Path.of("/app"), 1000, 4000, State.FAILED)
            val data = SessionPage(listOf(root), false).activity(listOf(Worktree(root.directory, "main")))
            val panel = testPanel()
            panel.render(Snapshot.Ready(data))
            fun row() = panel.descendants().filterIsInstance<FlatButton>().single()
            fun texts() = row().descendants().filterIsInstance<JLabel>().map { it.text }
            assertTrue(row().accessibleContext.accessibleName.contains(Labels().status(data.roots.single())))
            assertTrue("main" in texts())
            assertFalse("00:03" in texts())
            row().doClick(0)
            assertTrue("main" in texts())
            assertTrue("00:03" in texts())
            row().doClick(0)
            assertFalse("00:03" in texts())
            assertTrue("main" in texts())
        }
    }

    @Test
    fun `compact history fits a long branch between chat and time and omits unnamed checkouts`() {
        SwingUtilities.invokeAndWait {
            val now = LocalDate.of(2026, 12, 25).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val root = Session("r", null, "Review ".repeat(20), "build", Path.of("/app"), 1, now - 1_320_000, State.IDLE)
            val page = SessionPage(listOf(root), false)
            val panel = testPanel()
            fun render(branch: String?) {
                val activity = page.activity(listOf(Worktree(root.directory, branch)))
                panel.render(Snapshot.Ready(activity), chatIds = setOf(root.id))
                panel.updateTimers(now)
                panel.layoutRows()
            }
            val branch = "feature/" + "search-".repeat(12)
            render(branch)
            val chat = panel.descendants().filterIsInstance<ChatButton>().single()
            val labels = panel.descendants().filterIsInstance<JLabel>()
            val name = labels.single { it.text == branch }
            val elapsed = labels.single { it.text == Labels().finishedAgo(now - 1_320_000, now) }
            fun left(c: Component) = SwingUtilities.convertPoint(c, 0, 0, panel).x
            assertTrue(name.icon != null && name.width > 0)
            assertTrue(left(chat) + chat.width <= left(name))
            assertTrue(left(name) + name.width < left(elapsed))
            assertTrue(left(elapsed) + elapsed.width <= panel.width)
            val row = panel.descendants().filterIsInstance<FlatButton>().single { it !is ChatButton }
            assertTrue(row.toolTipText.contains(branch))
            assertTrue(row.accessibleContext.accessibleName.contains(branch))
            render(null)
            assertFalse(panel.descendants().filterIsInstance<JLabel>().any { it.text == branch || it.text == "app" })
        }
    }

    @Test
    fun `compact history aligns branches and chat arrows as completion times change`() {
        SwingUtilities.invokeAndWait {
            val now = LocalDate.of(2026, 12, 25).atTime(18, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val longBranch = "feature/" + "search-".repeat(12)
            val worktrees = listOf(longBranch, longBranch, "main", "fix", null).mapIndexed { index, branch ->
                Worktree(Path.of("/tree-$index"), branch)
            }
            val sessions = listOf(7, 49, 59, 120, 780).mapIndexed { index, minutes ->
                val end = now - minutes * 60_000L
                Session("$index", null, "Task $index", "build", worktrees[index].directory, end - 5000, end, State.IDLE)
            }
            val panel = testPanel()
            val snapshot = Snapshot.Ready(SessionPage(sessions, false).activity(worktrees))
            panel.render(snapshot, chatIds = sessions.mapTo(mutableSetOf()) { it.id })
            fun left(c: Component) = SwingUtilities.convertPoint(c, 0, 0, panel).x
            for (time in listOf(now, now + 60_000, now + 86_400_000)) {
                panel.updateTimers(time)
                panel.layoutRows()
                val rows = panel.descendants().filterIsInstance<FlatButton>().filterNot { it is ChatButton }
                val branches = rows.dropLast(1).mapIndexed { index, row ->
                    row.descendants().filterIsInstance<JLabel>().single { it.text == worktrees[index].branch }
                }
                assertEquals(1, branches.map(::left).distinct().size)
                assertEquals(branches[0].width, branches[1].width)
                val chats = rows.map { it.descendants().filterIsInstance<ChatButton>().single() }
                assertEquals(1, chats.dropLast(1).map(::left).distinct().size)
                assertTrue(left(chats.last()) > left(chats.first()))
                for ((index, row) in rows.withIndex()) {
                    val text = Labels().finishedAgo(requireNotNull(sessions[index].ended), time)
                    val elapsed = row.descendants().filterIsInstance<JLabel>().single { it.text == text }
                    assertEquals(JLabel.RIGHT, elapsed.horizontalAlignment)
                    assertEquals(panel.width - px(17), left(elapsed) + elapsed.width)
                    assertTrue(elapsed.width >= elapsed.preferredSize.width)
                }
            }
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
            val panel = testPanel()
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
