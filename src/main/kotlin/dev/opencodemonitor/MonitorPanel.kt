package dev.opencodemonitor

import com.intellij.util.ui.JBUI.CurrentTheme.StatusBar
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.GridLayout
import java.awt.Insets
import java.awt.Rectangle
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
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

private val Task.canExpand: Boolean get() = !active || children.isNotEmpty()

internal fun padding(top: Int, left: Int, bottom: Int, right: Int) =
    BorderFactory.createEmptyBorder(px(top), px(left), px(bottom), px(right))

internal fun label(value: String = "", symbol: Symbol? = null, color: Color = foreground) = JLabel().apply {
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

private fun JComponent.paintHover(g: Graphics, color: Color = hover) {
    g.color = color
    g.fillRoundRect(0, 0, width, height, px(6), px(6))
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
        if (model.isRollover || isSelected || hasFocus()) paintHover(g)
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
        model.addChangeListener { updateStatusStyle() }
        addActionListener { onClick() }
        open = false
        render(Snapshot.Loading)
    }

    private fun updateStatusStyle() {
        status.font = StatusBar.font()
        counts.font = status.font
        status.foreground = when {
            model.isPressed || open -> StatusBar.Widget.PRESSED_FOREGROUND
            model.isRollover -> StatusBar.Widget.HOVER_FOREGROUND
            else -> StatusBar.Widget.FOREGROUND
        }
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
        updateStatusStyle()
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

internal class SessionAction(val symbol: Symbol, tooltip: String, title: String, onClick: () -> Unit) : FlatButton() {
    var rowHovered = false
    private val normal = symbol.icon(18)
    private val highlighted = symbol.icon(18, chatArrowHover)

    init {
        preferredSize = Dimension(px(24), px(20))
        toolTipText = tooltip
        getAccessibleContext().accessibleName = "$tooltip: $title"
        addActionListener { onClick() }
    }

    override fun paintComponent(g: Graphics) {
        val image = when {
            model.isRollover || hasFocus() -> {
                paintHover(g, chatHover)
                highlighted
            }
            rowHovered -> normal
            else -> return
        }
        image.paintIcon(this, g, (width - image.iconWidth) / 2, (height - image.iconHeight) / 2)
    }
}

internal class Rows : JPanel(), Scrollable {
    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
    }

    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = false
    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(rect: Rectangle, axis: Int, direction: Int) = px(24)
    override fun getScrollableBlockIncrement(rect: Rectangle, axis: Int, direction: Int) = rect.height
}

internal class PopupNavigation {
    val collapsedActive = mutableSetOf<String>()
    val expandedHistory = mutableSetOf<String>()
    var sessionListY = 0
    var usage: UsageNavigation? = null

    fun restore(snapshot: Snapshot): Session? {
        val id = usage?.sessionId ?: return null
        if (snapshot !is Snapshot.Ready) return null
        fun find(task: Task): Session? =
            if (task.session.id == id) task.session else task.children.firstNotNullOfOrNull(::find)

        val session = snapshot.activity.roots.firstNotNullOfOrNull(::find)
        if (session == null) usage = null
        return session
    }
}

internal class MonitorPanel(
    projectName: String,
    private val openChat: (String) -> Unit,
    private val openUsage: (Session) -> Unit,
    private val navigation: PopupNavigation = PopupNavigation(),
    private val resize: () -> Unit,
) : JPanel(BorderLayout()) {
    private val header = JPanel(BorderLayout(px(12), 0))
    private var usage: UsagePanel? = null
    private val rows = Rows()
    private val scroll = JScrollPane(rows).apply {
        border = null
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }
    private val collapsedActive = navigation.collapsedActive
    private val expandedHistory = navigation.expandedHistory
    private val timers = mutableMapOf<JLabel, (Long) -> String>()
    private val historyDetails = mutableListOf<JPanel>()
    var chatIds: Set<String> = emptySet()
        private set

    init {
        isFocusable = true
        header.apply {
            border = padding(13, 16, 13, 16)
            val name = label("OpenCode", Symbol.LOGO)
            name.font = name.font.deriveFont(Font.BOLD, name.font.size2D + 2f)
            add(name, BorderLayout.WEST)
            add(label(projectName, Symbol.FOLDER, muted).apply { horizontalAlignment = JLabel.RIGHT })
        }
        add(header, BorderLayout.NORTH)
        add(scroll, BorderLayout.CENTER)
    }

    fun showUsage(view: UsagePanel?) {
        if (view != null && isShowing) rememberScroll()
        navigation.usage = view?.navigation
        usage = view
        removeAll()
        if (view == null) {
            add(header, BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
            SwingUtilities.invokeLater { scroll.verticalScrollBar.value = navigation.sessionListY }
        } else {
            add(view, BorderLayout.CENTER)
        }
        revalidate()
        repaint()
        resize()
        (view ?: this).requestFocusInWindow()
    }

    fun rememberScroll() {
        if (usage == null) navigation.sessionListY = scroll.verticalScrollBar.value
    }

    override fun getPreferredSize(): Dimension = usage?.preferredSize ?: Dimension(
        px(440),
        header.preferredSize.height + minOf(rows.preferredSize.height, px(400)),
    )

    fun render(snapshot: Snapshot, revealId: String? = null, chatIds: Set<String> = this.chatIds) {
        this.chatIds = chatIds
        val position = if (rows.componentCount == 0) navigation.sessionListY else scroll.verticalScrollBar.value
        var reveal: Pair<Component, Component>? = null
        rows.removeAll()
        timers.clear()
        historyDetails.clear()
        rows.line()
        when (snapshot) {
            Snapshot.Loading -> message(labels.loading)
            is Snapshot.Unavailable -> message(labels.problem(snapshot.problem), Symbol.FAILED)
            is Snapshot.Ready -> {
                val activity = snapshot.activity
                val (active, history) = activity.roots.partition { it.active }
                collapsedActive.retainAll(active.mapTo(mutableSetOf()) { it.session.id })
                expandedHistory.retainAll(history.mapTo(mutableSetOf()) { it.session.id })
                if (activity.roots.isEmpty()) message(labels.empty)
                activity.roots.forEachIndexed { index, root ->
                    if (index != 0) rows.line()
                    if (index == activity.activeRoots) message(labels.history)
                    val first = rows.componentCount
                    session(root, snapshot)
                    if (root.session.id == revealId) {
                        reveal = rows.getComponent(first) to rows.getComponent(rows.componentCount - 1)
                    }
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
        if (usage == null) resize()
        SwingUtilities.invokeLater {
            scroll.verticalScrollBar.value = position
            reveal?.let { (first, last) ->
                val area = first.bounds.union(last.bounds)
                area.height = minOf(area.height, scroll.viewport.extentSize.height)
                rows.scrollRectToVisible(area)
            }
        }
    }

    fun updateTimers(now: Long = System.currentTimeMillis()) {
        for ((label, format) in timers) label.text = format(now)
        alignHistoryDetails()
    }

    private fun alignHistoryDetails() {
        // Measure the contents so the column can also shrink when minutes turn into hours.
        val width = historyDetails.maxOfOrNull { it.layout.preferredLayoutSize(it).width } ?: return
        for (details in historyDetails) {
            val size = details.preferredSize
            if (size.width == width) continue
            details.preferredSize = Dimension(width, size.height)
            details.revalidate()
        }
    }

    private fun message(text: String, symbol: Symbol? = null) {
        rows.add(JPanel(BorderLayout()).apply {
            border = padding(12, 17, 12, 17)
            add(label(text, symbol, muted))
        })
    }

    private fun timer(task: Task) = label(color = muted).apply {
        font = Font(Font.MONOSPACED, Font.PLAIN, font.size - 1)
        timers[this] = { now -> durationText(task.duration(now)) }
    }

    private fun FlatButton.sessionTitle(task: Task, title: JLabel) =
        sessionTitle(task, title) { model.isRollover = it }

    private fun JComponent.sessionTitle(task: Task, title: JLabel, highlight: (Boolean) -> Unit): JComponent {
        val id = task.session.id
        val actions = buildList {
            add(SessionAction(Symbol.USAGE, labels.usage, title.text) { openUsage(task.session) })
            if (id in chatIds) add(SessionAction(Symbol.OPEN_CHAT, labels.openChat, title.text) { openChat(id) })
        }
        val listener = object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) = update(true)
            override fun mouseExited(e: MouseEvent) = update(false)

            private fun update(hovered: Boolean) {
                highlight(hovered)
                actions.forEach { it.rowHovered = hovered }
                repaint()
            }
        }
        addMouseListener(listener)
        return JPanel(BorderLayout(px(4), 0)).apply {
            isOpaque = false
            add(title)
            // BoxLayout caps custom-painted buttons at the empty JButton's maximum size.
            add(JPanel(GridLayout(1, 0)).apply {
                isOpaque = false
                actions.forEach {
                    it.addMouseListener(listener)
                    add(it)
                }
            }, BorderLayout.EAST)
        }
    }

    private fun session(root: Task, snapshot: Snapshot.Ready) {
        val session = root.session
        val id = session.id
        val checkout = snapshot.activity.worktrees.checkout(session.directory) ?: Worktree(session.directory, null)
        val expanded = if (root.active) id !in collapsedActive else id in expandedHistory
        val row = if (!root.active && !expanded) {
            compactRow(root, checkout)
        } else {
            detailedRow(root, checkout, expanded)
        }
        row.toolTipText = listOfNotNull(session.directory.toString(), checkout.branch, session.title).joinToString("  ·  ")
        if (!root.canExpand) {
            row.isFocusable = false
            row.cursor = Cursor.getDefaultCursor()
        } else {
            row.addActionListener {
                val toggled = if (root.active) collapsedActive else expandedHistory
                if (id in toggled) toggled.remove(id) else toggled.add(id)
                render(snapshot, revealId = if (expanded) null else id)
            }
        }
        rows.add(row)
        if (expanded) root.children.forEach { child(it, 1, snapshot.activity) }
    }

    private fun compactRow(root: Task, checkout: Worktree) = FlatButton().apply {
        border = padding(8, 13, 8, 17)
        add(label(symbol = Symbol.RIGHT), BorderLayout.WEST)
        add(sessionTitle(root, label(root.session.title, root.state.symbol)))
        val elapsed = label(color = muted).apply {
            horizontalAlignment = JLabel.RIGHT
            timers[this] = { now -> labels.finishedAgo(root.lastFinishedAt, now) }
        }
        add(JPanel(BorderLayout(px(12), 0)).apply {
            isOpaque = false
            if (checkout.branch != null) {
                add(checkoutLabel(checkout, 120, Symbol.FOLDER), BorderLayout.WEST)
                historyDetails.add(this)
            }
            add(elapsed)
        }, BorderLayout.EAST)
        accessibleContext.accessibleName = listOfNotNull(root.session.title, labels.status(root), checkout.branch).joinToString(", ")
    }

    private fun detailedRow(root: Task, checkout: Worktree, expanded: Boolean): FlatButton {
        val session = root.session
        return FlatButton().apply row@{
            border = padding(13, 13, 12, 17)
            val arrow = if (expanded) Symbol.DOWN else Symbol.RIGHT
            add(label(symbol = arrow.takeIf { root.canExpand }).apply {
                verticalAlignment = JLabel.TOP
                preferredSize = Dimension(px(16), px(16))
            }, BorderLayout.WEST)
            val lines = JPanel(BorderLayout(0, px(7))).apply {
                isOpaque = false
                val heading = JPanel(BorderLayout(px(12), 0)).apply {
                    isOpaque = false
                    val title = label(session.title).apply { font = font.deriveFont(Font.BOLD, font.size2D + 1f) }
                    add(this@row.sessionTitle(root, title))
                    add(checkoutLabel(checkout, 150, Symbol.FOLDER), BorderLayout.EAST)
                }
                add(heading, BorderLayout.NORTH)
                val symbol = root.state.symbol
                val status = labels.status(root) + if (session.parentId != null) " · ${labels.orphan}" else ""
                add(label(status, symbol, symbol.tint))
                add(timer(root), BorderLayout.EAST)
            }
            add(lines)
            accessibleContext.accessibleName = "${session.title}, ${labels.status(root)}, ${checkout.label}"
        }
    }

    private fun child(task: Task, depth: Int, activity: Activity) {
        val offset = px(43 + 16 * (depth - 1).coerceAtMost(7))
        val places = activity.subagentWorktrees[task.session.id].orEmpty()
        rows.add(object : JPanel(BorderLayout(px(10), 0)) {
            var hovered = false

            override fun paintComponent(g: Graphics) {
                super.paintComponent(g)
                if (hovered) paintHover(g)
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
            add(sessionTitle(task, title) { hovered = it })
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
