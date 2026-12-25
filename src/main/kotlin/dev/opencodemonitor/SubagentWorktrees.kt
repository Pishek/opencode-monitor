package dev.opencodemonitor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.nio.file.InvalidPathException
import java.nio.file.Path

private const val FINAL_LOOKUP_WINDOW_MS = 60_000L

internal fun toolPaths(json: String, session: Session): Set<Path> = decode {
    val started = session.started ?: return@decode emptySet()
    val paths = mutableSetOf<Path>()
    fun include(value: String?) {
        if (value.isNullOrBlank()) return
        try {
            paths.add(session.directory.resolve(value).normalize())
        } catch (_: InvalidPathException) {
            // A tool may report a path from another operating system.
        }
    }

    val messages = requireNotNull(Json.parseToJsonElement(json).jsonObject["data"]).jsonArray
    for (message in messages.filterIsInstance<JsonObject>()) {
        if (message.text("type") != "assistant") continue
        val content = message["content"] as? JsonArray ?: continue
        for (part in content.filterIsInstance<JsonObject>()) {
            if (part.text("type") != "tool") continue
            val created = (part["time"] as? JsonObject)?.text("created")?.toLongOrNull() ?: continue
            if (created < started || (!session.busy && session.ended != null && created > session.ended)) continue
            val state = part["state"] as? JsonObject ?: continue
            val status = state.text("status")
            val input = state["input"] as? JsonObject
            when (part.text("name")) {
                "shell" -> if (status == "running" || status == "completed") include(input?.text("workdir"))
                "edit", "write" -> if (status == "completed") include(input?.text("path"))
                "patch" -> if (status == "completed") {
                    val files = (state["metadata"] as? JsonObject)?.get("files") as? JsonArray ?: continue
                    for (file in files.filterIsInstance<JsonObject>()) include(file.text("file"))
                }
            }
        }
    }
    paths
}

internal class SubagentWorktrees {
    private class Run(var session: Session, val root: Path) {
        // Git may already have removed the checkout by the time the final tool response arrives.
        val git = mutableMapOf<Path, Worktree>()
        val observed = mutableSetOf<Path>()
        var direct: Worktree? = null
        var checkedAt = 0L
        var finished = false

        fun matches(other: Session) = session.started == other.started && session.directory == other.directory &&
            session.parentId == other.parentId

        fun needsLookup(now: Long): Boolean {
            if (direct != null || session.started == null || finished || root !in git || git.size <= 1) return false
            if (session.busy) return now - checkedAt >= 2_000
            // Reopening a project should not fetch message bodies for old history.
            val ended = session.ended ?: return false
            return now - ended <= FINAL_LOOKUP_WINDOW_MS
        }
    }

    private val runs = mutableMapOf<String, Run>()

    fun recognizes(session: Session) = runs[session.id]?.matches(session) == true

    fun track(activity: Activity, git: List<Worktree>): Activity {
        val visible = mutableSetOf<String>()
        fun visit(task: Task, root: Path) {
            val session = task.session
            visible.add(session.id)
            val previous = runs[session.id]?.takeIf { it.root == root && it.matches(session) }
            if (previous == null || previous.session.busy) {
                val run = previous ?: Run(session, root).also { runs[session.id] = it }
                run.session = session
                for (tree in git) run.git[tree.directory] = tree
                val direct = activity.worktrees.checkout(session.directory)
                if (direct != null && direct.directory != root) run.direct = direct
            }
            task.children.forEach { visit(it, root) }
        }
        for (task in activity.roots) {
            val root = activity.worktrees.checkout(task.session.directory)?.directory ?: task.session.directory
            task.children.forEach { visit(it, root) }
        }
        runs.keys.retainAll(visible)
        return attach(activity)
    }

    fun refresh(activity: Activity, now: Long = System.currentTimeMillis(), read: (Session) -> String): Activity {
        val pending = runs.values.filter { it.needsLookup(now) }.sortedBy { it.checkedAt }
        for (run in pending.take(4)) {
            run.checkedAt = now
            run.finished = !run.session.busy
            val paths = try {
                toolPaths(read(run.session), run.session)
            } catch (_: MonitorFailure) {
                continue
            }
            for (path in paths) {
                val tree = run.git.values.checkout(path) ?: continue
                if (tree.directory != run.root) run.observed.add(tree.directory)
            }
        }
        return attach(activity)
    }

    private fun attach(activity: Activity): Activity {
        val labels = mutableMapOf<String, List<Worktree>>()
        for ((id, run) in runs) {
            val places = run.direct?.let(::listOf) ?: run.observed.mapNotNull(run.git::get)
            if (places.isNotEmpty()) labels[id] = places
        }
        return activity.copy(subagentWorktrees = labels)
    }
}
