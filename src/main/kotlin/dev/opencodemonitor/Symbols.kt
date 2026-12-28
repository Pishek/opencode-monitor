package dev.opencodemonitor

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Line2D
import javax.swing.Icon

internal fun px(value: Int): Int = JBUI.scale(value)

internal val muted = JBColor(0x606773, 0xADB3BD)
internal val divider = JBColor(0xDEDFE3, 0x42454B)
internal val callBackground = JBColor(0xF3F5F7, 0x24262A)
internal val hover = JBColor(0xE8EDF4, 0x363E4C)
internal val chatHover = JBColor(0xC5D8F3, 0x4C6385)
internal val chatArrowHover = JBColor(0x174A91, 0xF1F6FF)
internal val foreground = JBColor.foreground()

internal enum class Symbol(val tint: Color) {
    RUNNING(JBColor(0x1967BA, 0x7EBBFA)),
    WAITING(JBColor(0x7948BF, 0xC5A3FF)),
    DONE(JBColor(0x157C4E, 0x73D5A1)),
    FAILED(JBColor(0xC3333A, 0xFF8388)),
    STOPPED(muted), DOWN(muted), UP(muted), RIGHT(muted), OPEN_CHAT(muted), USAGE(muted), BACK(muted), REFRESH(muted),
    BRANCH(muted), WORKTREE(muted), FOLDER(muted), LOGO(foreground);

    fun icon(size: Int = 16, color: Color = tint): Icon = object : Icon {
        override fun getIconWidth() = px(size)
        override fun getIconHeight() = iconWidth

        override fun paintIcon(c: Component, graphics: Graphics, x: Int, y: Int) {
            val g = graphics.create() as Graphics2D
            try {
                g.translate(x, y)
                g.scale(iconWidth / 16.0, iconHeight / 16.0)
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.stroke = BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.color = color
                draw(g)
            } finally {
                g.dispose()
            }
        }
    }

    private fun draw(g: Graphics2D) {
        when (this) {
            RUNNING -> {
                g.color = Color(tint.red, tint.green, tint.blue, 80)
                g.drawOval(2, 2, 12, 12)
                g.color = tint
                g.drawArc(2, 2, 12, 12, -((System.nanoTime() / 3_000_000L) % 360).toInt(), 115)
            }
            WAITING -> {
                g.fillRoundRect(4, 3, 3, 10, 2, 2)
                g.fillRoundRect(9, 3, 3, 10, 2, 2)
            }
            DONE -> {
                g.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.drawLine(3, 8, 6, 11)
                g.drawLine(6, 11, 13, 4)
            }
            FAILED -> {
                g.drawOval(2, 2, 12, 12)
                g.drawLine(8, 5, 8, 8)
                g.draw(Line2D.Double(8.0, 10.8, 8.0, 11.0))
            }
            STOPPED -> g.fillRoundRect(4, 4, 8, 8, 2, 2)
            USAGE -> {
                g.drawLine(2, 14, 14, 14)
                g.drawLine(4, 11, 4, 8)
                g.drawLine(8, 11, 8, 3)
                g.drawLine(12, 11, 12, 6)
            }
            BACK -> {
                g.drawLine(2, 8, 14, 8)
                g.drawLine(2, 8, 7, 3)
                g.drawLine(2, 8, 7, 13)
            }
            REFRESH -> {
                g.drawArc(2, 2, 12, 12, 45, 275)
                g.drawLine(13, 1, 13, 5)
                g.drawLine(9, 5, 13, 5)
            }
            OPEN_CHAT -> {
                g.drawLine(3, 13, 13, 3)
                g.drawLine(4, 3, 13, 3)
                g.drawLine(13, 3, 13, 12)
            }
            DOWN, UP, RIGHT -> {
                if (this == UP) g.rotate(Math.PI, 8.0, 8.0)
                if (this == RIGHT) g.rotate(-Math.PI / 2, 8.0, 8.0)
                g.drawLine(4, 6, 8, 10)
                g.drawLine(8, 10, 12, 6)
            }
            BRANCH -> {
                g.stroke = BasicStroke(1.3f)
                g.drawOval(2, 1, 4, 4)
                g.drawOval(2, 11, 4, 4)
                g.drawOval(10, 1, 4, 4)
                g.drawLine(4, 5, 4, 11)
                g.drawArc(4, 2, 8, 6, 270, 90)
                g.drawLine(4, 8, 8, 8)
            }
            WORKTREE -> {
                g.stroke = BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.drawLine(2, 8, 8, 8)
                g.drawLine(8, 8, 13, 3)
                g.drawLine(10, 3, 13, 3)
                g.drawLine(13, 3, 13, 6)
                g.drawLine(8, 8, 13, 13)
                g.drawLine(10, 13, 13, 13)
                g.drawLine(13, 13, 13, 10)
            }
            FOLDER -> {
                g.stroke = BasicStroke(1.3f)
                g.drawPolygon(intArrayOf(1, 6, 8, 15, 15, 1), intArrayOf(3, 3, 5, 5, 13, 13), 6)
            }
            LOGO -> {
                g.stroke = BasicStroke(3f)
                g.drawRect(3, 2, 10, 12)
                g.color = muted
                g.fillRect(6, 5, 4, 4)
            }
        }
    }
}

internal val State.symbol: Symbol
    get() = when (this) {
        State.WORKING -> Symbol.RUNNING
        State.WAITING -> Symbol.WAITING
        State.IDLE -> Symbol.DONE
        State.INTERRUPTED -> Symbol.STOPPED
        State.FAILED -> Symbol.FAILED
    }
