package dev.opencodemonitor

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.EnvironmentUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.io.File
import java.nio.file.InvalidPathException
import java.nio.file.Path
import javax.swing.Timer

private const val ID = "OpenCodeMonitor"

internal fun popupBounds(anchor: Point, buttonWidth: Int, size: Dimension): Rectangle =
    Rectangle(anchor.x + buttonWidth - size.width, anchor.y - size.height - px(6), size.width, size.height)

/** Provides one monitor for each local project status bar. */
internal class MonitorWidgetFactory : StatusBarWidgetFactory {
    override fun getId() = ID
    override fun getDisplayName() = "OpenCode Monitor"
    override fun isAvailable(project: Project) = project.basePath != null

    override fun createWidget(project: Project, scope: CoroutineScope): CustomStatusBarWidget =
        MonitorWidget(project, scope)
}

internal sealed interface Snapshot {
    data object Loading : Snapshot
    data class Ready(val activity: Activity) : Snapshot
    data class Unavailable(val problem: Problem) : Snapshot
}

private fun searchPaths(): List<Path> {
    val home = Path.of(System.getProperty("user.home"))
    val path = EnvironmentUtil.getValue("PATH").orEmpty().split(File.pathSeparatorChar)
    return path.mapNotNull {
        try {
            Path.of(it).takeIf(Path::isAbsolute)
        } catch (_: InvalidPathException) {
            null
        }
    } + listOf(home.resolve(".opencode/bin"), home.resolve(".local/bin"))
}

private class MonitorWidget(private val project: Project, private val scope: CoroutineScope) : CustomStatusBarWidget {
    private val button = MonitorButton { togglePopup() }
    private val airChat = AirChat(project)
    private val cli by lazy {
        OpenCodeCli(Path.of(requireNotNull(project.basePath)).normalize(), searchPaths(), Commands())
    }
    private var snapshot: Snapshot = Snapshot.Loading
    private val navigation = PopupNavigation()
    private var popup: JBPopup? = null
    private var panel: MonitorPanel? = null
    private var polling: Job? = null
    private var usageJob: Job? = null
    private val animation = Timer(100) {
        if (button.isShowing && button.working) button.repaint()
        panel?.repaint()
    }

    override fun ID() = ID
    override fun getComponent() = button

    override fun install(statusBar: StatusBar) {
        if (project.basePath == null) return
        polling = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val next = try {
                    if (!TrustedProjects.isProjectTrusted(project)) throw MonitorFailure(Problem.UNTRUSTED)
                    Snapshot.Ready(runInterruptible { cli.snapshot(airChat::inactivePrompts) })
                } catch (failure: MonitorFailure) {
                    Snapshot.Unavailable(failure.problem)
                }
                val interval = withContext(Dispatchers.EDT) {
                    val changed = next != snapshot
                    snapshot = next
                    if (changed) {
                        button.render(next)
                        statusBar.updateWidget(ID)
                    }
                    panel?.let { content ->
                        val ids = availableChats()
                        if (changed || ids != content.chatIds) content.render(next, chatIds = ids)
                        else content.updateTimers()
                    }
                    val active = next is Snapshot.Ready && next.activity.activeRoots > 0
                    if (active && (button.working || popup != null)) animation.start() else animation.stop()
                    when {
                        next is Snapshot.Unavailable -> 10_000L
                        active || popup != null -> 1_000L
                        else -> 3_000L
                    }
                }
                // Optional lookups only use the time left before the next status poll.
                coroutineScope {
                    val lookup = launch { updateWorktrees(next) }
                    delay(interval)
                    lookup.cancel()
                }
            }
        }
    }

    private suspend fun updateWorktrees(next: Snapshot) {
        if (next !is Snapshot.Ready) return
        val updated = runInterruptible { cli.withToolWorktrees(next.activity) }
        if (updated == next.activity) return
        withContext(Dispatchers.EDT) {
            snapshot = Snapshot.Ready(updated)
            panel?.render(snapshot)
        }
    }

    private fun availableChats(): Set<String> {
        val activity = (snapshot as? Snapshot.Ready)?.activity ?: return emptySet()
        return if (activity.roots.isEmpty()) emptySet() else airChat.availableIds()
    }

    private fun openChat(id: String) {
        val window = popup ?: return
        scope.launch(Dispatchers.EDT) {
            if (popup !== window) return@launch
            val opened = airChat.open(id)
            if (popup !== window) return@launch
            if (opened) window.cancel()
            else panel?.render(snapshot, chatIds = availableChats() - id)
        }
    }

    private fun openUsage(session: Session) {
        val content = panel ?: return
        val selection = navigation.usage?.takeIf { it.sessionId == session.id } ?: UsageNavigation(session.id)
        val view = UsagePanel(session.title, back = {
            usageJob?.cancel()
            content.showUsage(null)
        }, refresh = { loadUsage(session.id, it) }, navigation = selection)
        content.showUsage(view)
        loadUsage(session.id, view)
    }

    private fun loadUsage(id: String, view: UsagePanel) {
        usageJob?.cancel()
        usageJob = scope.launch(Dispatchers.EDT) {
            val timings = launch(start = CoroutineStart.LAZY) {
                query({ cli.toolTimings(id) }, view::timings, view::timingsError)
            }
            view.loading { timings.start() }
            launch { query({ cli.contextUsage(id) }, view::context, view::contextError) }
            launch { query({ cli.sessionTokens(id) }, view::session, view::sessionError) }
        }
    }

    private suspend fun <T> query(request: () -> T, show: (T) -> Unit, error: (Problem) -> Unit) {
        val result = try {
            runInterruptible(Dispatchers.IO) {
                if (!TrustedProjects.isProjectTrusted(project)) throw MonitorFailure(Problem.UNTRUSTED)
                request()
            }
        } catch (failure: MonitorFailure) {
            currentCoroutineContext().ensureActive()
            error(failure.problem)
            return
        }
        show(result)
    }

    private fun togglePopup() {
        popup?.let { it.cancel(); return }
        val content = MonitorPanel(project.name, ::openChat, ::openUsage, navigation) { resizePopup() }
        content.render(snapshot, chatIds = availableChats())
        val window = JBPopupFactory.getInstance().createComponentPopupBuilder(content, content)
            .setProject(project)
            .setRequestFocus(true)
            .setCancelOnClickOutside(true)
            .setCancelKeyEnabled(true)
            .createPopup()
        window.setFinalRunnable {
            content.rememberScroll()
            usageJob?.cancel()
            usageJob = null
            popup = null
            panel = null
            button.open = false
        }
        panel = content
        popup = window
        navigation.restore(snapshot)?.let(::openUsage)
        button.open = true
        val bounds = popupBounds(Point(), button.width, content.preferredSize)
        window.show(RelativePoint(button, bounds.location))
    }

    private fun resizePopup() {
        val window = popup?.takeIf { it.isVisible && button.isShowing } ?: return
        val size = panel?.preferredSize ?: return
        // JBPopup.pack limits growth to the space below the old top edge. This popup grows upward.
        window.setBounds(popupBounds(button.locationOnScreen, button.width, size))
        window.moveToFitScreen()
    }

    override fun dispose() {
        polling?.cancel()
        usageJob?.cancel()
        animation.stop()
        popup?.cancel()
    }
}
