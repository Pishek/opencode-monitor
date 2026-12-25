package dev.opencodemonitor

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Insets
import java.awt.Rectangle
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.ScrollPaneConstants
import javax.swing.Scrollable
import javax.swing.SwingUtilities
import javax.swing.plaf.basic.BasicButtonUI

private val labels = Labels()

private fun padding(top: Int, left: Int, bottom: Int, right: Int) =
    BorderFactory.createEmptyBorder(px(top), px(left), px(bottom), px(right))

private fun label(value: String = "", symbol: Symbol? = null, color: Color = foreground) = JLabel().apply {
    // Session titles are user-controlled. A Swing HTML label could fetch external images.
    putClientProperty("html.disable", true)
    text = value.replace('\n', ' ').replace('\r', ' ')
    foreground = color
    icon = symbol?.icon()
    iconTextGap = px(7)
}

private fun checkoutLabel(tree: Worktree, maxWidth: Int, unbranchedIcon: Symbol) =
    label(tree.label, if (tree.branch == null) unbranchedIcon else Symbol.BRANCH, muted).apply {
        preferredSize = Dimension(minOf(preferredSize.width, px(maxWidth)), preferredSize.height)
    }

private fun JPanel.line() {
    add(JPanel().apply {
        background = divider
        preferredSize = Dimension(1, px(1))
        maximumSize = Dimension(Int.MAX_VALUE, px(1))
    })
}

internal open class FlatButton : JButton() {
    init {
        layout = BorderLayout(px(8), 0)
        isOpaque = false
        isBorderPainted = false
        isContentAreaFilled = false
        isRolloverEnabled = true
        margin = Insets(0, 0, 0, 0)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    }

    override fun updateUI() = setUI(BasicButtonUI())

    override fun paintComponent(g: Graphics) {
        if (model.isRollover || isSelected || hasFocus()) {
            g.color = hover
            g.fillRoundRect(0, 0, width, height, px(6), px(6))
        }
    }
}

internal class MonitorButton(onClick: () -> Unit) : FlatButton() {
    private val status = label("OpenCode")
    private val counts = label()
    private val arrow = label(symbol = Symbol.DOWN, color = muted)
    var working = false
        private set
    var open: Boolean
        get() = isSelected
        set(value) {
            isSelected = value
            arrow.icon = (if (value) Symbol.UP else Symbol.DOWN).icon(12)
        }

    init {
        border = padding(0, 7, 0, 6)
        isFocusable = false
        add(status, BorderLayout.WEST)
        add(counts, BorderLayout.CENTER)
        add(arrow, BorderLayout.EAST)
        addActionListener { onClick() }
        open = false
        render(Snapshot.Loading)
    }

    fun render(snapshot: Snapshot) {
        val data = (snapshot as? Snapshot.Ready)?.activity
        working = data?.state == State.WORKING
        val state = data?.state
        val symbol = when {
            snapshot is Snapshot.Unavailable -> Symbol.FAILED
            state == null || state == State.IDLE -> Symbol.LOGO
            else -> state.symbol
        }
        status.icon = symbol.icon(14)
        status.font = status.font.deriveFont(Font.BOLD)
        counts.foreground = symbol.tint
        counts.text = when {
            snapshot is Snapshot.Unavailable -> "·  ${labels.offline}"
            data == null || data.activeRoots == 0 -> ""
            data.runningChildren == 0 -> "·  ${labels.count(data.activeRoots, false)}"
            else -> "·  ${labels.count(data.activeRoots, false)}  ·  ${labels.count(data.runningChildren, true)}"
        }
        counts.isVisible = counts.text.isNotEmpty()
        toolTipText = when (snapshot) {
            Snapshot.Loading -> labels.loading
            is Snapshot.Unavailable -> labels.problem(snapshot.problem)
            is Snapshot.Ready -> snapshot.activity.roots.firstOrNull()?.let { "OpenCode · ${labels.status(it)}" } ?: labels.empty
        }
        getAccessibleContext().accessibleName = "OpenCode ${counts.text}"
        revalidate()
        repaint()
    }
}

private class Rows : JPanel(), Scrollable {
    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
    }

    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = false
    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(rect: Rectangle, axis: Int, direction: Int) = px(24)
    override fun getScrollableBlockIncrement(rect: Rectangle, axis: Int, direction: Int) = rect.height
}

internal class MonitorPanel(projectName: String, private val resize: () -> Unit) : JPanel(BorderLayout()) {
    private val rows = Rows()
    private val scroll = JScrollPane(rows).apply {
        border = null
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }
    private val collapsed = mutableSetOf<String>()
    private val timers = mutableMapOf<JLabel, Task>()

    init {
        isFocusable = true
        val header = JPanel(BorderLayout(px(12), 0)).apply {
            border = padding(13, 16, 13, 16)
            val name = label("OpenCode", Symbol.LOGO)
            name.font = name.font.deriveFont(Font.BOLD, name.font.size2D + 2f)
            add(name, BorderLayout.WEST)
            add(label(projectName, Symbol.FOLDER, muted).apply { horizontalAlignment = JLabel.RIGHT })
        }
        add(header, BorderLayout.NORTH)
        add(scroll, BorderLayout.CENTER)
    }

    override fun getPreferredSize(): Dimension = Dimension(
        px(440),
        getComponent(0).preferredSize.height + minOf(rows.preferredSize.height, px(400)),
    )

    fun render(snapshot: Snapshot) {
        val position = scroll.verticalScrollBar.value
        rows.removeAll()
        timers.clear()
        rows.line()
        when (snapshot) {
            Snapshot.Loading -> message(labels.loading)
            is Snapshot.Unavailable -> message(labels.problem(snapshot.problem), Symbol.FAILED)
            is Snapshot.Ready -> {
                val activity = snapshot.activity
                if (activity.roots.isEmpty()) message(labels.empty)
                activity.roots.forEachIndexed { index, root ->
                    if (index != 0) rows.line()
                    if (index == activity.activeRoots) message(labels.history)
                    session(root, snapshot)
                }
                if (activity.limited) message(labels.incomplete)
            }
        }
        updateTimers()
        // Buttons and panels have different X alignments, which otherwise push the timers out of the viewport.
        rows.components.filterIsInstance<JComponent>().forEach {
            it.alignmentX = LEFT_ALIGNMENT
            it.minimumSize = Dimension(0, it.preferredSize.height)
            it.maximumSize = Dimension(Int.MAX_VALUE, it.preferredSize.height)
        }
        rows.revalidate()
        rows.repaint()
        resize()
        SwingUtilities.invokeLater { scroll.verticalScrollBar.value = position }
    }

    fun updateTimers() {
        val now = System.currentTimeMillis()
        for ((label, task) in timers) label.text = durationText(task.duration(now))
    }

    private fun message(text: String, symbol: Symbol? = null) {
        rows.add(JPanel(BorderLayout()).apply {
            border = padding(12, 17, 12, 17)
            add(label(text, symbol, muted))
        })
    }

    private fun timer(task: Task) = label(color = muted).apply {
        font = Font(Font.MONOSPACED, Font.PLAIN, font.size - 1)
        timers[this] = task
    }

    private fun session(root: Task, snapshot: Snapshot.Ready) {
        val session = root.session
        val expanded = session.id !in collapsed
        val checkout = snapshot.activity.worktrees.checkout(session.directory)
            ?: Worktree(session.directory, null)
        val toggle = FlatButton().apply {
            border = padding(13, 13, 12, 17)
            val arrow = if (expanded) Symbol.DOWN else Symbol.RIGHT
            add(label(symbol = arrow.takeIf { root.children.isNotEmpty() }).apply {
                verticalAlignment = JLabel.TOP
                preferredSize = Dimension(px(16), px(16))
            }, BorderLayout.WEST)
            val lines = JPanel(BorderLayout(0, px(7))).apply {
                isOpaque = false
                val heading = JPanel(BorderLayout(px(12), 0)).apply {
                    isOpaque = false
                    add(label(session.title).apply { font = font.deriveFont(Font.BOLD, font.size2D + 1f) })
                    add(checkoutLabel(checkout, 150, Symbol.FOLDER), BorderLayout.EAST)
                }
                add(heading, BorderLayout.NORTH)
                val symbol = root.state.symbol
                val status = labels.status(root) + if (session.parentId != null) " · ${labels.orphan}" else ""
                add(label(status, symbol, symbol.tint))
                add(timer(root), BorderLayout.EAST)
            }
            add(lines)
            toolTipText = "${session.directory}  ·  ${session.title}"
            accessibleContext.accessibleName = "${session.title}, ${labels.status(root)}, ${checkout.label}"
            if (root.children.isEmpty()) {
                isFocusable = false
                cursor = Cursor.getDefaultCursor()
                isRolloverEnabled = false
            } else addActionListener {
                if (expanded) collapsed.add(session.id) else collapsed.remove(session.id)
                render(snapshot)
            }
        }
        rows.add(toggle)
        if (expanded) root.children.forEach { child(it, 1, snapshot.activity) }
    }

    private fun child(task: Task, depth: Int, activity: Activity) {
        val offset = px(43 + 16 * (depth - 1).coerceAtMost(7))
        val places = activity.subagentWorktrees[task.session.id].orEmpty()
        rows.add(object : JPanel(BorderLayout(px(10), 0)) {
            override fun paintComponent(g: Graphics) {
                super.paintComponent(g)
                g.color = divider
                g.drawLine(offset, 0, offset, height / 2)
                g.drawLine(offset, height / 2, offset + px(11), height / 2)
            }
        }.apply {
            border = BorderFactory.createEmptyBorder(px(5), offset + px(20), px(7), px(17))
            val title = label(task.session.title, task.state.symbol)
            val details = places.joinToString("  ·  ") { "${it.label} (${it.directory})" }
            val description = listOf(title.text, labels.status(task), details).filter { it.isNotBlank() }.joinToString("  ·  ")
            title.accessibleContext.accessibleName = description
            add(title)
            val info = JPanel(BorderLayout(px(12), 0)).apply {
                isOpaque = false
                if (places.size == 1) add(checkoutLabel(places.single(), 120, Symbol.WORKTREE))
                if (places.size > 1) add(label(labels.worktreeCount(places.size), Symbol.WORKTREE, muted))
                add(timer(task), BorderLayout.EAST)
            }
            add(info, BorderLayout.EAST)
            toolTipText = "OpenCode · $description"
        })
        task.children.forEach { child(it, depth + 1, activity) }
    }
}
