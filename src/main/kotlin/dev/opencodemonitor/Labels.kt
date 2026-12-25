package dev.opencodemonitor

import java.util.Locale

internal class Labels(private val russian: Boolean = Locale.getDefault().language == "ru") {
    val loading = if (russian) "Подключение к OpenCode…" else "Connecting to OpenCode…"
    val empty = if (russian) "Нет запусков для отображения" else "No runs to show"
    val history = if (russian) "Завершённые сессии" else "Completed sessions"
    val offline = if (russian) "Нет данных" else "Unavailable"
    val incomplete = if (russian) "Выборка: $SESSION_LIMIT последних сессий" else "Showing the $SESSION_LIMIT most recent sessions"
    val orphan = if (russian) "Родитель вне выборки" else "Parent outside snapshot"

    fun worktreeCount(count: Int) = if (russian) "$count worktree" else "$count worktrees"

    fun problem(value: Problem) = when (value) {
        Problem.NO_CLI -> if (russian) "OpenCode CLI не найден в PATH" else "OpenCode CLI not found in PATH"
        Problem.COMMAND -> if (russian) "Не удалось выполнить opencode api get" else "Could not run opencode api get"
        Problem.TIMEOUT -> if (russian) "OpenCode не ответил за 5 секунд" else "OpenCode did not respond within 5 seconds"
        Problem.INVALID_RESPONSE -> if (russian) "Не удалось прочитать ответ OpenCode" else "Could not read the OpenCode response"
        Problem.UNTRUSTED -> if (russian) "Мониторинг отключён в безопасном режиме" else "Monitoring is disabled in Safe Mode"
    }

    fun count(n: Int, agents: Boolean): String {
        if (!russian) return "$n ${if (agents) "subagent" else "session"}${if (n == 1) "" else "s"}"
        val noun = when {
            n % 100 in 11..14 -> if (agents) "сабагентов" else "сессий"
            n % 10 == 1 -> if (agents) "сабагент" else "сессия"
            n % 10 in 2..4 -> if (agents) "сабагента" else "сессии"
            else -> if (agents) "сабагентов" else "сессий"
        }
        return "$n $noun"
    }

    fun status(task: Task): String {
        val agent = task.session.agent.replaceFirstChar { it.uppercase() }
        val children = task.runningChildren
        val group = count(children, agents = true)
        return when (task.state) {
            State.WORKING -> when {
                children == 0 -> if (russian) "$agent работает" else "$agent is working"
                russian -> "$agent и $group работают"
                else -> "$agent and $group working"
            }
            State.WAITING -> if (russian) {
                val noun = if (children % 10 == 1 && children % 100 != 11) "сабагента" else "сабагентов"
                "$agent ждёт $children $noun"
            } else "$agent waiting for $group"
            State.IDLE -> if (russian) "Ход завершён" else "Turn complete"
            State.FAILED -> if (russian) "Ошибка" else "Failed"
            State.INTERRUPTED -> if (russian) "Прервано" else "Interrupted"
        }
    }
}

internal fun durationText(millis: Long): String {
    val seconds = millis / 1000
    val minutes = seconds / 60
    val clock = "%02d:%02d".format(Locale.ROOT, minutes % 60, seconds % 60)
    return if (minutes < 60) clock else "${minutes / 60}:$clock"
}
