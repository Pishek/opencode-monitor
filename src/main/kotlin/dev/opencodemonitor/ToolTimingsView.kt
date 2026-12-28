package dev.opencodemonitor

import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Font
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.ListSelectionModel

private val labels = Labels()

internal fun toolButton(tool: ToolTiming, symbol: Symbol, click: () -> Unit) = FlatButton().apply {
    val title = if (tool.name == "skill") labels.skillLoading else tool.name
    val count = labels.calls(tool.calls.size)
    val duration = labels.toolDuration(tool.totalMillis)
    border = padding(6, 0, 6, 0)
    add(label(title, symbol))
    add(JPanel(BorderLayout(px(10), 0)).apply {
        isOpaque = false
        add(label(count, color = muted).apply { horizontalAlignment = JLabel.RIGHT })
        add(label(duration).apply {
            horizontalAlignment = JLabel.RIGHT
            preferredSize = Dimension(maxOf(px(104), preferredSize.width), preferredSize.height)
        }, BorderLayout.EAST)
    }, BorderLayout.EAST)
    val action = if (symbol == Symbol.BACK) "${labels.backToTools} · $title" else title
    accessibleContext.accessibleName = "$action: $count, $duration"
    toolTipText = if (symbol == Symbol.BACK) labels.backToTools else "OpenCode · $title"
    addActionListener { click() }
}

internal fun toolCallsView(tool: ToolTiming, back: () -> Unit): JPanel {
    val list = JList(tool.calls.toTypedArray())
    val preview = label()
    val duration = label()
    val renderer = JPanel(BorderLayout(px(8), 0)).apply {
        border = padding(4, 6, 4, 6)
        add(preview)
        add(duration, BorderLayout.EAST)
    }
    list.selectionMode = ListSelectionModel.SINGLE_SELECTION
    list.fixedCellHeight = list.getFontMetrics(list.font).height + px(8)
    list.fixedCellWidth = px(410)
    list.setCellRenderer { _, call, _, selected, _ ->
        preview.text = call.detail.take(200).substringBefore('\n').replace('\r', ' ')
        preview.icon = if (call.failed) Symbol.FAILED.icon() else null
        val elapsed = labels.toolDuration(call.millis)
        duration.text = if (call.failed) "${labels.failedCall} · $elapsed" else elapsed
        renderer.background = if (selected) hover else list.background
        renderer
    }
    val detail = JTextArea(4, 1).apply {
        isEditable = false
        lineWrap = true
        font = Font(Font.MONOSPACED, Font.PLAIN, list.font.size)
        border = padding(6, 6, 6, 6)
    }
    list.addListSelectionListener {
        if (!it.valueIsAdjusting) {
            detail.text = list.selectedValue?.detail.orEmpty()
            detail.caretPosition = 0
        }
    }
    list.selectedIndex = 0
    return JPanel(BorderLayout(0, px(6))).apply {
        border = padding(6, 12, 12, 12)
        add(toolButton(tool, Symbol.BACK, back), BorderLayout.NORTH)
        add(scroll(list))
        add(scroll(detail), BorderLayout.SOUTH)
    }
}
