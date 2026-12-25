package dev.opencodemonitor

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.project.Project
import kotlinx.coroutines.flow.StateFlow
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CancellationException

private const val AIR_EDITOR = "com.intellij.air.thread.view.AgentThreadViewVirtualFile"
private const val DISCOVERY = "com.intellij.air.frontend.session.catalog.SessionDiscoveryState"
private const val NAVIGATION = "com.intellij.air.thread.view.AgentSessionLinkNavigationService"
private const val OPENED = "com.intellij.air.thread.view.AgentSessionOpenResult\$Opened"

// Air 263 keeps its session modules internal. Never keep their classes or services across popup updates.
internal class AirChat(private val project: Project) {
    fun availableIds(): Set<String> = targets().keys.toSet()

    suspend fun open(sessionId: String): Boolean {
        val open = targets()[sessionId] ?: return false
        return airOrNull { open() } == true
    }

    private fun targets(): Map<String, suspend () -> Boolean> {
        if (project.isDisposed) return emptyMap()
        val catalog = airOrNull { catalogChats() }.orEmpty()
        val tabs = airOrNull { openTabs() }.orEmpty()
        return catalog + tabs
    }

    private fun openTabs(): Map<String, suspend () -> Boolean> {
        val editors = FileEditorManager.getInstance(project)
        val files = editors.openFiles.filter { it.javaClass.name == AIR_EDITOR && it.isValid }
        return chatTargets(files, editor = true) { file ->
            file.isValid && editors.isFileOpen(file) &&
                editors.openFile(file, FileEditorOpenRequest.withFocus(true)).allEditors.isNotEmpty()
        }
    }

    private fun catalogChats(): Map<String, suspend () -> Boolean> {
        val action = ActionManager.getInstance().getAction("AgentThreads.OpenThreadByRef") ?: return emptyMap()
        val loader = action.javaClass.classLoader
        val app = ApplicationManager.getApplication()
        val discovery = loader.loadClass(DISCOVERY)
        val state = app.getServiceIfCreated(discovery) ?: return emptyMap()
        val sessions = discovery.getMethod("getSessions").invoke(state) as StateFlow<*>
        val snapshot = sessions.value ?: return emptyMap()
        val rows = snapshot.call("allSessions") as Sequence<*>
        val navigation = loader.loadClass(NAVIGATION)
        val open = navigation.methods.single { it.name == "openSession" && it.parameterCount == 3 }
        val service = app.getService(navigation) ?: return emptyMap()
        return chatTargets(rows.filterNotNull().toList(), editor = false) { row ->
            val result = open.invoke(service, row.call("getLocalSessionIdentity"), row.call("getWorkspaceId"), project)
            result?.javaClass?.name == OPENED
        }
    }
}

private fun Any.call(method: String): Any? = javaClass.getMethod(method).invoke(this)

internal fun <T : Any> chatTargets(
    rows: List<T>,
    editor: Boolean,
    open: suspend (T) -> Boolean,
): Map<String, suspend () -> Boolean> {
    val type = rows.firstOrNull()?.javaClass ?: return emptyMap()
    // Kotlin mangles the getter of Air's AgentId value class differently for nullable IDs.
    val agentId = type.methods.single { it.name.startsWith("getAgentId-") && it.parameterCount == 0 }
    val targets = mutableMapOf<String, suspend () -> Boolean>()
    val ambiguous = mutableSetOf<String>()
    for (row in rows) {
        val provider = agentId.invoke(row) as? String ?: continue
        // Custom ACP profiles have their own agent ID, but keep the OpenCode session ID.
        if (provider != "opencode" && !provider.startsWith("acp.")) continue
        if (!editor && row.call("getArchived") != false) continue
        // A subagent tab may also carry its parent's session ID. Never use that ID for the child.
        val child = if (editor) row.call("getSubAgentId") else null
        val id = (child ?: row.call("getAgentSessionId")?.call("getValue")) as? String ?: continue
        if (id.isBlank() || (provider != "opencode" && !id.startsWith("ses_"))) continue
        if (targets.put(id) { open(row) } != null) ambiguous.add(id)
    }
    return targets - ambiguous
}

internal inline fun <T> airOrNull(block: () -> T): T? {
    try {
        return block()
    } catch (failure: Exception) {
        val cause = if (failure is InvocationTargetException) failure.targetException else failure
        if (cause is CancellationException || cause is ControlFlowException || cause is Error && cause !is LinkageError) {
            throw cause
        }
        return null
    } catch (_: LinkageError) {
        return null
    }
}
