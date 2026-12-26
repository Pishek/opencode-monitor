package dev.opencodemonitor

import java.nio.file.Path

private const val HISTORY_LIMIT = 5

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
    val updated: Long? = null,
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
    val lastFinishedAt: Long = maxOf(session.ended ?: 0L, children.maxOfOrNull { it.lastFinishedAt } ?: 0L)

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
        roots.firstOrNull()?.state == State.FAILED -> State.FAILED
        else -> State.IDLE
    }
}

internal data class SessionPage(val sessions: List<Session>, val hasMore: Boolean)

internal fun SessionPage.recoverInterrupted(ideStarted: Long, inactiveAirPrompts: () -> Map<String, Long>): SessionPage {
    val prompts by lazy(LazyThreadSafetyMode.NONE, inactiveAirPrompts)
    return copy(sessions = sessions.map { session ->
        val started = session.started ?: return@map session
        val updated = session.updated ?: return@map session
        if (!session.busy || updated !in started..<ideStarted) return@map session

        // Тот же чат могли продолжить из терминала после последнего запроса в Air.
        val prompt = prompts[session.id] ?: return@map session
        if (prompt <= (session.ended ?: 0L) || prompt > started) return@map session
        session.copy(ended = updated, lastState = State.INTERRUPTED)
    })
}

internal fun SessionPage.activity(worktrees: List<Worktree>): Activity {
    val ids = sessions.mapTo(mutableSetOf()) { it.id }
    val byParent = sessions.groupBy { it.parentId }
    val visited = mutableSetOf<String>()
    val order = compareByDescending<Task> { it.active }
        .thenByDescending { if (it.active) it.session.started else it.lastFinishedAt }
        .thenBy { it.session.id }

    fun tree(session: Session): Task? {
        if (!visited.add(session.id)) return null
        val children = byParent[session.id].orEmpty().mapNotNull(::tree).sortedWith(order)
        val running = children.sumOf { it.runningChildren + if (it.session.busy) 1 else 0 }
        if (!session.busy && session.ended == null && children.isEmpty()) return null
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
    val (active, finished) = roots.partition { it.active }
    // A subagent whose parent fell outside the page is not a separate history entry.
    val history = finished.filter { it.session.parentId == null }.take(HISTORY_LIMIT)
    return Activity(active + history, worktrees, hasMore)
}
