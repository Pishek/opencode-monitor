package dev.opencodemonitor

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTabbedPane
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants
import kotlin.math.roundToInt

private val labels = Labels()
private val accent = Symbol.RUNNING.tint

private fun Long.tokens() = "%,d".format(this)

internal fun scroll(view: JComponent) = JScrollPane(view).apply {
    border = null
    horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
}

private fun Rows.row(view: JComponent) {
    view.alignmentX = Component.LEFT_ALIGNMENT
    view.maximumSize = Dimension(Int.MAX_VALUE, view.preferredSize.height)
    add(view)
}

private fun pair(name: String, value: String, color: Color = foreground) = JPanel(BorderLayout(px(10), 0)).apply {
    border = padding(5, 0, 5, 0)
    add(label(name, color = color))
    add(label(value, color = color), BorderLayout.EAST)
}

private class TokenBar(private val value: Long, private val maximum: Long) : JComponent() {
    init {
        preferredSize = Dimension(px(80), px(8))
    }

    override fun paintComponent(g: Graphics) {
        val h = px(6)
        val y = (height - h) / 2
        g.color = divider
        g.fillRoundRect(0, y, width, h, h, h)
        if (maximum <= 0 || value <= 0) return
        val fill = (width * (value.toDouble() / maximum).coerceAtMost(1.0)).roundToInt()
        g.color = accent
        g.fillRoundRect(0, y, fill.coerceAtLeast(1), h, h, h)
    }
}

internal class UsageNavigation(val sessionId: String) {
    var tab = 0
    val expanded = mutableSetOf<String>()
    var timingsExpanded = false
    var callId: ToolCallId? = null
    var historyMessageId: String? = null
}

internal class UsagePanel(
    title: String,
    back: () -> Unit,
    refresh: (UsagePanel) -> Unit,
    val navigation: UsageNavigation,
) : JPanel(BorderLayout()) {
    private val context = JPanel(BorderLayout())
    private val session = JPanel(BorderLayout())
    private val history = JPanel(BorderLayout())
    private val tabs = JTabbedPane()
    private val expanded = navigation.expanded
    private val tokenSummary = JPanel(BorderLayout()).apply { alignmentX = LEFT_ALIGNMENT }
    private val timingDetails = JPanel(BorderLayout()).apply {
        alignmentX = LEFT_ALIGNMENT
        isVisible = navigation.timingsExpanded
    }
    private var loadTimings: (() -> Unit)? = null
    private val sessionOverview = scroll(Rows().apply {
        border = padding(12, 16, 12, 16)
        row(label(labels.thisSession, color = muted).apply { border = padding(0, 0, 10, 0) })
        add(tokenSummary)
        val heading = label(labels.toolTimings, if (timingDetails.isVisible) Symbol.DOWN else Symbol.RIGHT)
        row(FlatButton().apply {
            border = padding(8, 0, 8, 0)
            accessibleContext.accessibleName = labels.toolTimings
            add(heading)
            addActionListener {
                timingDetails.isVisible = !timingDetails.isVisible
                navigation.timingsExpanded = timingDetails.isVisible
                heading.icon = (if (timingDetails.isVisible) Symbol.DOWN else Symbol.RIGHT).icon()
                if (timingDetails.isVisible) requestTimings() else navigation.callId = null
            }
        })
        add(timingDetails)
    })

    init {
        isFocusable = true
        preferredSize = Dimension(px(490), px(490))
        val header = JPanel(BorderLayout(px(8), 0)).apply {
            border = padding(10, 10, 6, 10)
            add(action(Symbol.BACK, labels.back, back), BorderLayout.WEST)
            add(JPanel(BorderLayout(0, px(3))).apply {
                add(label(labels.usage, Symbol.USAGE).apply { font = font.deriveFont(Font.BOLD) }, BorderLayout.NORTH)
                add(label(title, color = muted).apply { toolTipText = "${labels.sessionTab}: $title" })
            })
            add(action(Symbol.REFRESH, labels.refresh) { refresh(this@UsagePanel) }, BorderLayout.EAST)
        }
        add(header, BorderLayout.NORTH)
        session.add(sessionOverview)
        add(tabs.apply {
            addTab(labels.contextTab, context)
            addTab(labels.sessionTab, session)
            addTab(labels.historyTab, history)
            selectedIndex = navigation.tab
            addChangeListener {
                navigation.tab = selectedIndex
                if (selectedComponent === session && timingDetails.isVisible) requestTimings()
            }
        })
    }

    private fun action(symbol: Symbol, tooltip: String, click: () -> Unit) = FlatButton().apply {
        border = padding(5, 7, 5, 7)
        toolTipText = tooltip
        accessibleContext.accessibleName = tooltip
        add(label(symbol = symbol))
        addActionListener { click() }
    }

    private fun JPanel.display(content: JComponent) {
        removeAll()
        add(content)
        revalidate()
        repaint()
    }

    private fun message(text: String) = label(text, color = muted).apply { horizontalAlignment = JLabel.CENTER }

    fun loading(loadTimings: () -> Unit) {
        for (page in listOf(context, tokenSummary, history)) page.display(message(labels.loading))
        session.display(sessionOverview)
        this.loadTimings = loadTimings
        timingDetails.removeAll()
        if (tabs.selectedComponent === session && timingDetails.isVisible) requestTimings()
    }

    private fun requestTimings() {
        val request = loadTimings ?: return
        loadTimings = null
        timingDetails.display(message(labels.loadingTools))
        request()
    }

    fun timingsError(problem: Problem) = timingDetails.display(message(labels.problem(problem)))

    fun timings(tools: List<ToolTiming>) {
        if (tools.isEmpty()) {
            navigation.callId = null
            return timingDetails.display(message(labels.noTimings))
        }
        timingDetails.display(Rows().apply {
            row(label(labels.parallelCalls, color = muted).apply { border = padding(0, 0, 5, 0) })
            for (tool in tools) {
                row(toolButton(tool, Symbol.RIGHT) { showCalls(tool, 0) })
            }
        })
        val callId = navigation.callId ?: return
        for (tool in tools) {
            val index = tool.calls.indexOfFirst { it.id == callId }
            if (index >= 0) return showCalls(tool, index)
        }
        navigation.callId = null
    }

    private fun showCalls(tool: ToolTiming, index: Int) {
        session.display(toolCallsView(tool, index, navigation) {
            navigation.callId = null
            session.display(sessionOverview)
        })
    }

    fun contextError(problem: Problem) {
        context.display(message(labels.problem(problem)))
        history.display(message(labels.problem(problem)))
    }

    fun sessionError(problem: Problem) = tokenSummary.display(message(labels.problem(problem)))

    fun session(tokens: SessionTokens) {
        tokenSummary.display(Rows().apply {
            row(pair(labels.input, tokens.input.tokens()))
            row(pair(labels.output, tokens.output.tokens()))
            row(pair("Reasoning", tokens.reasoning.tokens()))
            row(pair(labels.cacheRead, tokens.cacheRead.tokens()))
            row(pair(labels.cacheWrite, tokens.cacheWrite.tokens()))
        })
    }

    fun context(data: ContextUsage) {
        val summary = Rows().apply {
            border = padding(6, 16, 5, 16)
            if (data.limit > 0) {
                val percentage = "%.1f%%".format(100.0 * data.measured / data.limit)
                row(pair(labels.occupancy, "${data.measured.tokens()} / ${data.limit.tokens()} ($percentage)"))
                row(TokenBar(data.measured, data.limit))
            } else {
                row(pair(labels.occupancy, data.measured.tokens()))
                row(pair(labels.contextLimit, labels.unknownLimit, muted))
            }
            data.compactionTrigger?.let { row(pair(labels.trigger, it.tokens(), muted)) }
            row(pair(labels.compactions, data.compactions.tokens(), muted))
        }
        val categories = Rows().apply {
            border = padding(0, 10, 10, 10)
            row(pair(labels.estimated, data.estimated.tokens(), muted).apply { border = padding(4, 6, 6, 6) })
            val maximum = data.buckets.maxOfOrNull { it.tokens } ?: 0L
            data.buckets.forEach { bucket(it, maximum) }
        }
        context.display(JPanel(BorderLayout()).apply {
            add(summary, BorderLayout.NORTH)
            add(scroll(categories))
        })
        history.display(if (data.steps.isEmpty()) message(labels.noSteps) else historyView(data, navigation))
    }

    private fun Rows.bucket(bucket: UsageBucket, maximum: Long) {
        val name = labels.category(bucket.id)
        val arrow = label(symbol = Symbol.RIGHT)
        val details = Rows().apply {
            isVisible = bucket.id in expanded && bucket.items.isNotEmpty()
            alignmentX = LEFT_ALIGNMENT
            border = padding(0, 29, 6, 6)
            if (isVisible) {
                populate(bucket)
                arrow.icon = Symbol.DOWN.icon()
            }
        }
        val button = FlatButton().apply {
            border = padding(6, 6, 6, 6)
            val heading = JPanel(BorderLayout(px(5), 0)).apply {
                isOpaque = false
                add(arrow, BorderLayout.WEST)
                add(label(name))
                preferredSize = Dimension(px(178), preferredSize.height)
            }
            add(heading, BorderLayout.WEST)
            add(TokenBar(bucket.tokens, maximum))
            add(label(bucket.tokens.tokens()).apply {
                horizontalAlignment = JLabel.RIGHT
                preferredSize = Dimension(maxOf(px(76), preferredSize.width), preferredSize.height)
            }, BorderLayout.EAST)
            accessibleContext.accessibleName = "$name: ${bucket.tokens.tokens()}"
            if (bucket.items.isEmpty()) {
                arrow.isVisible = false
                isEnabled = false
                isFocusable = false
            } else {
                addActionListener {
                    if (details.componentCount == 0) details.populate(bucket)
                    details.isVisible = !details.isVisible
                    if (details.isVisible) expanded.add(bucket.id) else expanded.remove(bucket.id)
                    arrow.icon = (if (details.isVisible) Symbol.DOWN else Symbol.RIGHT).icon()
                    this@bucket.revalidate()
                    this@bucket.repaint()
                }
            }
        }
        row(button)
        add(details)
    }

    private fun Rows.populate(bucket: UsageBucket) {
        if (bucket.id == "mcp") row(label(labels.mcpEstimate, color = muted))
        for (item in bucket.items) {
            val name = when {
                bucket.id == "skills" && item.label == "skill-guidance" -> labels.catalog
                bucket.id == "files" -> item.label.substringAfterLast('/').substringAfterLast('\\')
                else -> item.label
            }.ifBlank { item.label }
            val count = if (item.count > 1) " ×${item.count}" else ""
            row(pair("$name$count", item.tokens.tokens(), muted).apply {
                toolTipText = "OpenCode · ${item.label}"
            })
        }
        if (bucket.omitted > 0) row(label(labels.omitted(bucket.omitted), color = muted))
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }
}

internal fun JList<*>.restoreSelection(index: Int) {
    selectedIndex = index
    // The list is created before its viewport has a size.
    addComponentListener(object : ComponentAdapter() {
        override fun componentResized(e: ComponentEvent) {
            if (visibleRect.isEmpty) return
            removeComponentListener(this)
            ensureIndexIsVisible(selectedIndex)
        }
    })
}

private fun historyView(data: ContextUsage, navigation: UsageNavigation): JComponent {
    val steps = data.steps
    val list = object : JList<UsageStep>(steps.toTypedArray()) {
        override fun getToolTipText(event: MouseEvent): String? {
            val index = locationToIndex(event.point)
            return steps.getOrNull(index)?.let { "#${index + 1} · ${it.label}" }
        }
    }
    val action = label()
    val delta = label().apply { horizontalAlignment = JLabel.RIGHT }
    val prompt = label().apply { horizontalAlignment = JLabel.RIGHT }
    fun stepRow(title: JLabel, change: JLabel, total: JLabel) = JPanel(BorderLayout(px(6), 0)).apply {
        border = padding(4, 8, 4, 8)
        add(title)
        add(JPanel(BorderLayout(px(6), 0)).apply {
            isOpaque = false
            // The list renderer has no text yet when Swing measures its fixed row height.
            val lineHeight = change.getFontMetrics(change.font).height
            change.preferredSize = Dimension(px(93), lineHeight)
            total.preferredSize = Dimension(px(82), lineHeight)
            add(change)
            add(total, BorderLayout.EAST)
        }, BorderLayout.EAST)
    }
    val renderer = stepRow(action, delta, prompt)
    list.selectionMode = ListSelectionModel.SINGLE_SELECTION
    list.toolTipText = ""
    list.fixedCellHeight = renderer.preferredSize.height
    list.fixedCellWidth = px(410)
    list.setCellRenderer { _, step, index, selected, _ ->
        action.text = "#${index + 1}  ${step.label}"
        delta.text = (if (step.delta > 0) "+" else "") + step.delta.tokens()
        delta.foreground = if (step.delta < 0) Symbol.DONE.tint else muted
        prompt.text = step.prompt.tokens()
        renderer.background = if (selected) hover else list.background
        renderer
    }
    val graph = HistoryGraph(steps, list)
    val selectedStep = label(color = muted)
    fun highlight() {
        val index = list.selectedIndex.takeIf { it >= 0 } ?: steps.lastIndex
        selectedStep.text = "#${index + 1} · ${steps[index].prompt.tokens()}"
        graph.repaint()
    }
    list.addListSelectionListener {
        navigation.historyMessageId = list.selectedValue?.messageId
        highlight()
    }
    navigation.historyMessageId?.let { id ->
        val index = steps.indexOfFirst { it.messageId == id }
        if (index >= 0) list.restoreSelection(index) else navigation.historyMessageId = null
    }
    highlight()
    val heading = JPanel(BorderLayout(0, px(8))).apply {
        val period = if (data.compactions > 0) labels.afterCompaction else labels.allSteps
        add(JPanel(BorderLayout()).apply {
            add(label(period, color = muted))
            add(selectedStep, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        add(graph)
    }
    val columns = stepRow(
        label(labels.step, color = muted),
        label(labels.change, color = muted).apply { horizontalAlignment = JLabel.RIGHT },
        label(labels.contextTab, color = muted).apply { horizontalAlignment = JLabel.RIGHT },
    )
    return JPanel(BorderLayout()).apply {
        border = padding(12, 12, 8, 12)
        add(heading, BorderLayout.NORTH)
        add(scroll(list).apply { setColumnHeaderView(columns) })
    }
}

internal class HistoryGraph(private val steps: List<UsageStep>, private val list: JList<UsageStep>) : JComponent() {
    private val peak = steps.maxOf { it.prompt }.coerceAtLeast(1)

    init {
        preferredSize = Dimension(px(400), px(94))
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                val ratio = (e.x - px(4)).toDouble() / (width - px(8)).coerceAtLeast(1)
                val index = (ratio.coerceIn(0.0, 1.0) * steps.lastIndex).roundToInt()
                list.selectedIndex = index
                list.ensureIndexIsVisible(index)
            }
        })
    }

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val pad = px(4)
            val bottom = height - pad
            fun x(i: Int) = pad + ((width - 2 * pad).toDouble() * i / steps.lastIndex.coerceAtLeast(1)).roundToInt()
            fun y(i: Int) = bottom - ((bottom - pad) * (steps[i].prompt.toDouble() / peak)).roundToInt()
            g.color = divider
            for (line in listOf(pad, height / 2, bottom)) g.drawLine(pad, line, width - pad, line)
            g.color = accent
            g.stroke = java.awt.BasicStroke(px(2).toFloat())
            for (i in 1..steps.lastIndex) g.drawLine(x(i - 1), y(i - 1), x(i), y(i))
            val i = list.selectedIndex.takeIf { it >= 0 } ?: steps.lastIndex
            g.fillOval(x(i) - pad, y(i) - pad, 2 * pad, 2 * pad)
        } finally {
            g.dispose()
        }
    }
}
