package dev.opencodemonitor

import java.nio.file.Path

internal enum class State { WORKING, WAITING, IDLE, FAILED, INTERRUPTED }

internal data class Session(
    val id: String,
    val parentId: String?,
    val title: String,
    val agent: String,
    val directory: Path,
    val started: Long?,
    val ended: Long?,
    val lastState: State,
) {
    val busy: Boolean get() = started != null && (ended == null || started > ended)
}

internal data class Task(
    val session: Session,
    val children: List<Task>,
    val runningChildren: Int,
    val state: State,
) {
    val active: Boolean get() = state == State.WORKING || state == State.WAITING

    fun duration(now: Long): Long {
        val start = session.started ?: return 0L
        val elapsed = when (state) {
            State.WORKING -> now - start
            State.WAITING -> now - (session.ended ?: start)
            else -> (session.ended ?: start) - start
        }
        return elapsed.coerceAtLeast(0)
    }
}

internal data class Activity(
    val roots: List<Task>,
    val worktrees: List<Worktree>,
    val limited: Boolean,
    val subagentWorktrees: Map<String, List<Worktree>> = emptyMap(),
) {
    val activeRoots = roots.count { it.active }
    val runningChildren = roots.sumOf { it.runningChildren }
    val state = when {
        roots.any { it.state == State.WORKING } -> State.WORKING
        activeRoots > 0 -> State.WAITING
        roots.any { it.state == State.FAILED } -> State.FAILED
        else -> State.IDLE
    }
}

internal data class SessionPage(val sessions: List<Session>, val hasMore: Boolean)

internal fun SessionPage.activity(worktrees: List<Worktree>, now: Long): Activity {
    val ids = sessions.mapTo(mutableSetOf()) { it.id }
    val byParent = sessions.groupBy { it.parentId }
    val visited = mutableSetOf<String>()
    val recent = now - 60_000
    val order = compareByDescending<Task> { it.active }
        .thenByDescending { it.session.started }
        .thenBy { it.session.id }

    fun tree(session: Session): Task? {
        if (!visited.add(session.id)) return null
        val children = byParent[session.id].orEmpty().mapNotNull(::tree).sortedWith(order)
        val running = children.sumOf { it.runningChildren + if (it.session.busy) 1 else 0 }
        if (!session.busy && children.isEmpty() && (session.ended == null || session.ended < recent)) return null
        val state = when {
            session.busy -> State.WORKING
            running > 0 -> State.WAITING
            else -> session.lastState
        }
        return Task(session, children, running, state)
    }

    val roots = sessions.filter { it.parentId !in ids }.mapNotNull(::tree).sortedWith(order)
    // A cycle has no root; never report an incomplete snapshot as an empty project.
    if (visited.size != sessions.size) throw MonitorFailure(Problem.INVALID_RESPONSE)
    return Activity(roots, worktrees, hasMore)
}
