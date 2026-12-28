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
import javax.swing.JList
import javax.swing.JScrollPane
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MonitorPanelTest {
    private fun testPanel() = MonitorPanel("project", { error("Unexpected chat: $it") }, { error("Unexpected usage") }) {}

    private fun Component.descendants(): List<Component> =
        if (this is Container) listOf(this) + components.flatMap { it.descendants() } else listOf(this)

    private fun Component.actions(symbol: Symbol) =
        descendants().filterIsInstance<SessionAction>().filter { it.symbol == symbol }

    private fun MonitorPanel.sessionRows() = descendants().filterIsInstance<FlatButton>().filterNot { it is SessionAction }

    private fun Component.valueFor(name: String): String {
        val label = descendants().filterIsInstance<JLabel>().single { it.text == name }
        return label.parent.components.filterIsInstance<JLabel>().single { it !== label }.text
    }

    private fun UsagePanel.button(name: String) = descendants().filterIsInstance<FlatButton>().single {
        it.accessibleContext.accessibleName.startsWith(name)
    }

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
    fun `session actions keep separate full size targets in compact expanded and child rows`() {
        SwingUtilities.invokeAndWait {
            val root = Session("main", null, "Long title ".repeat(10), "build", Path.of("/app"), 1, 3, State.IDLE)
            val child = root.copy(id = "agent", parentId = root.id)
            val activity = SessionPage(listOf(root, child), false).activity(listOf(Worktree(root.directory, "main")))
            val panel = testPanel()
            panel.render(Snapshot.Ready(activity), chatIds = setOf(root.id))
            fun checkActions(expected: Int) {
                panel.layoutRows()
                val actions = panel.descendants().filterIsInstance<SessionAction>()
                assertEquals(expected, actions.size)
                for (button in actions) {
                    assertEquals(px(24), button.width, button.symbol.name)
                    assertTrue(button.height >= px(20), "${button.symbol}: ${button.size}")
                    assertTrue(button.x + button.width <= button.parent.width)
                }
                val usage = panel.actions(Symbol.USAGE).first()
                val chat = panel.actions(Symbol.OPEN_CHAT).single()
                assertTrue(usage.x + usage.width <= chat.x)
            }
            checkActions(2)
            panel.sessionRows().single().doClick(0)
            checkActions(3)
        }
    }

    @Test
    fun `usage actions work for collapsed history and children without an Air chat`() {
        SwingUtilities.invokeAndWait {
            val root = Session("main", null, "Duplicate", "build", Path.of("/app"), 1, 3, State.IDLE)
            val child = root.copy(id = "agent", parentId = root.id)
            val snapshot = Snapshot.Ready(SessionPage(listOf(root, child), false).activity(emptyList()))
            val clicked = mutableListOf<String>()
            val panel = MonitorPanel("project", { error("Unexpected chat") }, { clicked.add(it.id) }) {}
            panel.render(snapshot, chatIds = setOf(root.id))
            panel.layoutRows()
            val usage = panel.actions(Symbol.USAGE).single()
            val chat = panel.actions(Symbol.OPEN_CHAT).single()
            assertTrue(usage.x + usage.width <= chat.x)
            assertFalse(usage.rowHovered)
            panel.sessionRows().single().mouse(MouseEvent.MOUSE_ENTERED)
            assertTrue(usage.rowHovered)
            assertTrue(chat.rowHovered)
            assertTrue(clicked.isEmpty())
            usage.doClick(0)
            assertEquals(1, panel.actions(Symbol.USAGE).size)
            panel.sessionRows().single().doClick(0)
            panel.actions(Symbol.USAGE).last().doClick(0)
            assertEquals(listOf("main", "agent"), clicked)
            assertEquals(1, panel.actions(Symbol.OPEN_CHAT).size)
            assertEquals(2, panel.actions(Symbol.USAGE).size)
        }
    }

    @Test
    fun `usage survives polling expands details and returns to the same tree`() {
        SwingUtilities.invokeAndWait {
            val root = Session("main", null, "<html>Title", "build", Path.of("/app"), 1, null, State.WORKING)
            val child = root.copy(id = "child", parentId = root.id)
            val snapshot = Snapshot.Ready(SessionPage(listOf(root, child), false).activity(emptyList()))
            val panel = testPanel()
            panel.render(snapshot)
            val labels = Labels()
            var refreshed = false
            val usage = UsagePanel(root.title, { panel.showUsage(null) }, { refreshed = true }, UsageNavigation(root.id))
            panel.showUsage(usage)
            usage.loading { error("Tool timings are collapsed") }
            panel.render(snapshot, chatIds = setOf(child.id))
            val tabs = panel.descendants().filterIsInstance<JTabbedPane>().single()
            assertEquals(listOf(labels.contextTab, labels.sessionTab, labels.historyTab), (0..2).map(tabs::getTitleAt))
            val steps = listOf(UsageStep(80, 80, "first"), UsageStep(63, -17, "second"))
            val skills = UsageBucket("skills", 50, listOf(UsageItem("skill-guidance", 31), UsageItem("<html>skill", 19)), 3)
            val data = ContextUsage(63, 100, 85, 1, 50, listOf(skills), steps)
            usage.context(data)
            usage.session(SessionTokens(123, 32, 24, 321, 0))
            panel.layoutRows()
            fun texts() = panel.descendants().filterIsInstance<JLabel>()
            fun button(name: String) = panel.descendants().filterIsInstance<FlatButton>().single {
                it.accessibleContext.accessibleName.startsWith(name)
            }
            assertTrue(texts().any { "63 / 100" in it.text })
            assertEquals("1", usage.valueFor(labels.compactions))
            assertEquals("85", usage.valueFor(labels.trigger))
            assertFalse(texts().any { it.text == labels.unknownLimit })
            assertTrue(texts().none { it.text == labels.catalog })
            val category = button("Skills")
            category.doClick(0)
            panel.layoutRows()
            assertTrue(texts().single { it.text == labels.catalog }.height > 0)
            assertTrue(texts().any { it.text == labels.omitted(3) })
            assertNull(texts().single { it.text == "<html>skill" }.getClientProperty("html"))
            assertNull(texts().single { it.text == root.title }.getClientProperty("html"))
            usage.context(data)
            assertTrue(texts().any { it.text == labels.catalog })
            button("Skills").doClick(0)
            tabs.selectedIndex = 2
            panel.layoutRows()
            val list = panel.descendants().filterIsInstance<JList<*>>().single()
            assertEquals(steps.last(), list.model.getElementAt(1))
            assertTrue(list.width > 0)
            assertTrue(list.fixedCellHeight >= list.getFontMetrics(list.font).height + px(8))
            val graph = panel.descendants().filterIsInstance<HistoryGraph>().single()
            graph.mouse(MouseEvent.MOUSE_PRESSED)
            assertEquals(0, list.selectedIndex)
            assertTrue(texts().any { it.text == "#1 · 80" })
            list.selectedIndex = 1
            assertTrue(texts().any { it.text == "#2 · 63" })
            panel.paintedImage()
            button(labels.refresh).doClick(0)
            assertTrue(refreshed)
            usage.contextError(Problem.TIMEOUT)
            assertEquals(2, texts().count { it.text == labels.problem(Problem.TIMEOUT) })
            tabs.selectedIndex = 1
            assertTrue(texts().any { it.text == "321" })
            button(labels.back).doClick(0)
            assertEquals(2, panel.actions(Symbol.USAGE).size)
            assertEquals(1, panel.actions(Symbol.OPEN_CHAT).size)
        }
    }

    @Test
    fun `missing model limit and empty history do not invent a percentage`() {
        SwingUtilities.invokeAndWait {
            val usage = UsagePanel("Empty", {}, {}, UsageNavigation("empty"))
            usage.sessionError(Problem.INVALID_RESPONSE)
            usage.context(ContextUsage(0, 0, null, 0, 0, emptyList(), emptyList()))
            val texts = usage.descendants().filterIsInstance<JLabel>().map { it.text }
            assertEquals("0", usage.valueFor(Labels().occupancy))
            assertEquals("0", usage.valueFor(Labels().compactions))
            assertEquals(Labels().unknownLimit, usage.valueFor(Labels().contextLimit))
            assertTrue(Labels().noSteps in texts)
            assertTrue(Labels().problem(Problem.INVALID_RESPONSE) in texts)
            assertFalse(texts.any { "%" in it })
        }
    }

    @Test
    fun `tool timings load on demand and a tool opens its own selectable list of calls`() {
        SwingUtilities.invokeAndWait {
            val labels = Labels()
            val panel = testPanel()
            val usage = UsagePanel("Coordinator", {}, {}, UsageNavigation("session"))
            panel.showUsage(usage)
            var requests = 0
            usage.loading { requests++ }
            usage.session(SessionTokens(500, 300, 100, 0, 0))
            val tabs = usage.descendants().filterIsInstance<JTabbedPane>().single()
            tabs.selectedIndex = 1
            fun button(name: String) = usage.button(name)
            fun texts() = usage.descendants().filterIsInstance<JLabel>().map { it.text }
            assertEquals(0, requests)
            button(labels.toolTimings).doClick(0)
            assertEquals(1, requests)
            assertTrue(labels.loadingTools in texts())
            val command = "<html>go test ./...\n" + "long command ".repeat(50)
            val calls = listOf(
                ToolCall(ToolCallId("msg", "a"), "shell", command, 129_000, false),
                ToolCall(ToolCallId("msg", "b"), "shell", "exit 1", 341, true),
            )
            usage.timings(listOf(ToolTiming("shell", calls)))
            panel.layoutRows()
            assertTrue(button("shell").height > 0)
            assertTrue(labels.calls(2) in texts())
            assertTrue(labels.toolDuration(129_341) in texts())
            button("shell").doClick(0)
            panel.layoutRows()
            val list = usage.descendants().filterIsInstance<JList<*>>().single()
            val detail = usage.descendants().filterIsInstance<JTextArea>().single()
            assertTrue(list.height > 0 && detail.height > 0)
            assertEquals(callBackground, detail.background)
            assertEquals(labels.toolDuration(129_000), usage.valueFor(labels.command))
            assertEquals(command, detail.text)
            assertFalse(detail.isEditable)
            panel.paintedImage()
            list.selectedIndex = 1
            assertEquals("exit 1", detail.text)
            assertEquals(labels.toolDuration(341), usage.valueFor(labels.command))
            button(labels.backToTools).doClick(0)
            assertEquals(1, tabs.selectedIndex)
            assertEquals("500", usage.valueFor(labels.input))
            repeat(2) { button(labels.toolTimings).doClick(0) }
            assertEquals(1, requests)
            usage.loading { requests++ }
            assertEquals(2, requests)
            assertFalse("shell" in texts())
            usage.session(SessionTokens(700, 300, 100, 0, 0))
            usage.timingsError(Problem.TIMEOUT)
            assertTrue(labels.problem(Problem.TIMEOUT) in texts())
            assertEquals("700", usage.valueFor(labels.input))
            button(labels.toolTimings).doClick(0)
            usage.loading { requests++ }
            assertEquals(2, requests)
            usage.sessionError(Problem.COMMAND)
            button(labels.toolTimings).doClick(0)
            usage.timings(emptyList())
            assertTrue(labels.noTimings in texts())
            assertTrue(labels.problem(Problem.COMMAND) in texts())
        }
    }

    @Test
    fun `reopening a popup restores the same child and scrolls to the call after reordering`() {
        val navigation = PopupNavigation()
        val root = Session("main", null, "Duplicate", "build", Path.of("/app"), 1, 3, State.IDLE)
        val child = root.copy(id = "child", parentId = root.id)
        val snapshot = Snapshot.Ready(SessionPage(listOf(root, child), false).activity(emptyList()))
        val labels = Labels()
        val calls = (1..100).map { ToolCall(ToolCallId("msg$it", "a"), "shell", "git status", 200L - it, false) }
        fun popup() = MonitorPanel("project", {}, {}, navigation) {}.apply { render(snapshot) }
        lateinit var panel: MonitorPanel
        lateinit var usage: UsagePanel
        SwingUtilities.invokeAndWait {
            val original = popup()
            original.sessionRows().single().doClick(0)
            val view = UsagePanel(child.title, {}, {}, UsageNavigation(child.id))
            original.showUsage(view)
            view.loading {}
            view.descendants().filterIsInstance<JTabbedPane>().single().selectedIndex = 1
            view.button(labels.toolTimings).doClick(0)
            view.timings(listOf(ToolTiming("shell", calls)))
            view.button("shell").doClick(0)
            view.descendants().filterIsInstance<JList<*>>().single().selectedIndex = 78
            assertEquals(calls[78].id, navigation.usage?.callId)
        }
        SwingUtilities.invokeAndWait {
            panel = popup()
            val session = requireNotNull(navigation.restore(snapshot))
            assertEquals(child.id, session.id)
            usage = UsagePanel(session.title, { panel.showUsage(null) }, {}, requireNotNull(navigation.usage))
            panel.showUsage(usage)
            var requests = 0
            usage.loading { requests++ }
            assertEquals(1, requests)
            val newCall = ToolCall(ToolCallId("new", "a"), "shell", "git status", 300, false)
            usage.timings(listOf(ToolTiming("shell", listOf(newCall) + calls)))
            panel.layoutRows()
        }
        SwingUtilities.invokeAndWait {
            assertEquals(1, usage.descendants().filterIsInstance<JTabbedPane>().single().selectedIndex)
            val list = usage.descendants().filterIsInstance<JList<*>>().single()
            assertEquals(79, list.selectedIndex)
            assertTrue(list.selectedIndex in list.firstVisibleIndex..list.lastVisibleIndex)
            assertEquals(labels.toolDuration(calls[78].millis), usage.valueFor(labels.command))
            usage.loading {}
            usage.timings(listOf(ToolTiming("shell", calls.take(2))))
            assertNull(navigation.usage?.callId)
            assertTrue(usage.descendants().none { it is JTextArea })
            usage.button(labels.back).doClick(0)
            assertNull(navigation.restore(snapshot))
            assertEquals(2, panel.actions(Symbol.USAGE).size)
            navigation.usage = UsageNavigation("gone")
            assertNull(navigation.restore(snapshot))
            assertNull(navigation.usage)
        }
    }

    @Test
    fun `restored history and categories do not fetch timings until the session tab is visible`() {
        SwingUtilities.invokeAndWait {
            val navigation = UsageNavigation("id")
            val data = ContextUsage(100, 200, null, 0, 100,
                listOf(UsageBucket("skills", 10, listOf(UsageItem("review", 10)), 0)),
                listOf(UsageStep(50, 50, "read", "a"), UsageStep(100, 50, "read", "b")))
            val first = UsagePanel("Test", {}, {}, navigation)
            first.context(data)
            first.button("Skills").doClick(0)
            val tabs = first.descendants().filterIsInstance<JTabbedPane>().single()
            tabs.selectedIndex = 1
            first.button(Labels().toolTimings).doClick(0)
            tabs.selectedIndex = 2
            first.descendants().filterIsInstance<JList<*>>().single().selectedIndex = 1

            val restored = UsagePanel("Test", {}, {}, navigation)
            var requests = 0
            restored.loading { requests++ }
            restored.context(data.copy(steps = data.steps.drop(1)))
            val reopenedTabs = restored.descendants().filterIsInstance<JTabbedPane>().single()
            assertEquals(2, reopenedTabs.selectedIndex)
            assertEquals(data.steps[1], restored.descendants().filterIsInstance<JList<*>>().single().selectedValue)
            assertTrue(restored.descendants().filterIsInstance<JLabel>().any { it.text == "review" })
            assertEquals(0, requests)
            reopenedTabs.selectedIndex = 1
            assertEquals(1, requests)
        }
    }

    @Test
    fun `session with unknown limit still shows measured tokens and all compactions`() {
        SwingUtilities.invokeAndWait {
            val labels = Labels()
            val usage = UsagePanel("Coordinator", {}, {}, UsageNavigation("session"))
            val data = ContextUsage(104_664, 0, null, 3, 100_000, emptyList(), listOf(UsageStep(104_664, 10, "read")))
            usage.context(data)
            assertEquals("%,d".format(data.measured), usage.valueFor(labels.occupancy))
            assertEquals(labels.unknownLimit, usage.valueFor(labels.contextLimit))
            assertEquals("3", usage.valueFor(labels.compactions))
            assertFalse(usage.descendants().filterIsInstance<JLabel>().any { it.text == labels.trigger })
            usage.context(data.copy(compactions = 4, limit = 272_000, compactionTrigger = 231_200))
            assertEquals("4", usage.valueFor(labels.compactions))
            assertTrue("%" in usage.valueFor(labels.occupancy))
            assertFalse(usage.descendants().filterIsInstance<JLabel>().any { it.text == labels.unknownLimit })
        }
    }

    @Test
    fun `chat buttons follow exact IDs and do not toggle the session`() {
        SwingUtilities.invokeAndWait {
            val root = Session("main", null, "Same title", "build", Path.of("/app"), 1000, 9000, State.IDLE)
            val child = root.copy(id = "child", parentId = root.id, directory = Path.of("/other"))
            val other = child.copy(id = "unavailable")
            val snapshot = Snapshot.Ready(SessionPage(listOf(root, child, other), false).activity(emptyList()))
            val opened = mutableListOf<String>()
            val panel = MonitorPanel("project", { opened.add(it) }, { error("Unexpected usage") }) {}
            fun buttons() = panel.actions(Symbol.OPEN_CHAT)
            fun toggle() = panel.sessionRows().single()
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
            val row = panel.sessionRows().single()
            val button = row.actions(Symbol.OPEN_CHAT).single()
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
            panel.sessionRows().single().doClick(0)
            panel.layoutRows()
            val rows = panel.descendants().filterIsInstance<JScrollPane>().single().viewport.view as Container
            fun Component.highlighted(): Boolean {
                val image = paintedImage()
                return listOf(px(5), width - px(5)).all { image.getRGB(it, height / 2) == hover.rgb }
            }
            for (row in rows.components.takeLast(2)) {
                val chat = row.actions(Symbol.OPEN_CHAT).single()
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
            fun toggle() = panel.sessionRows().single().doClick(0)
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
            panel.sessionRows().last().doClick(0)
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
            fun toggle() = panel.sessionRows().single().doClick(0)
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
            fun row() = panel.sessionRows().single()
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
            val chat = panel.actions(Symbol.OPEN_CHAT).single()
            val labels = panel.descendants().filterIsInstance<JLabel>()
            val name = labels.single { it.text == branch }
            val elapsed = labels.single { it.text == Labels().finishedAgo(now - 1_320_000, now) }
            fun left(c: Component) = SwingUtilities.convertPoint(c, 0, 0, panel).x
            assertTrue(name.icon != null && name.width > 0)
            assertTrue(left(chat) + chat.width <= left(name))
            assertTrue(left(name) + name.width < left(elapsed))
            assertTrue(left(elapsed) + elapsed.width <= panel.width)
            val row = panel.sessionRows().single()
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
                val rows = panel.sessionRows()
                val branches = rows.dropLast(1).mapIndexed { index, row ->
                    row.descendants().filterIsInstance<JLabel>().single { it.text == worktrees[index].branch }
                }
                assertEquals(1, branches.map(::left).distinct().size)
                assertEquals(branches[0].width, branches[1].width)
                val chats = rows.map { it.actions(Symbol.OPEN_CHAT).single() }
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
            fun toggle() = panel.sessionRows().single().doClick(0)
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
            assertTrue((title()?.parent?.parent as javax.swing.JPanel).toolTipText.contains("/worktrees/auth"))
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
            assertTrue((title()?.parent?.parent as javax.swing.JPanel).toolTipText.contains("/worktrees/other"))
        }
    }
}
