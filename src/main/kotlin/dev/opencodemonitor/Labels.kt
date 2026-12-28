package dev.opencodemonitor

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val russianDate = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT)

internal class Labels(private val russian: Boolean = Locale.getDefault().language == "ru") {
    val loading = if (russian) "Подключение к OpenCode…" else "Connecting to OpenCode…"
    val empty = if (russian) "Нет запусков для отображения" else "No runs to show"
    val history = if (russian) "Завершённые сессии" else "Completed sessions"
    val openChat = if (russian) "Открыть чат в Air" else "Open chat in Air"
    val usage = if (russian) "Расход токенов" else "Token usage"
    val back = if (russian) "К списку сессий" else "Back to sessions"
    val refresh = if (russian) "Обновить" else "Refresh"
    val contextTab = if (russian) "Контекст" else "Context"
    val sessionTab = if (russian) "Сессия" else "Session"
    val historyTab = if (russian) "История" else "History"
    val occupancy = if (russian) "Заполнение" else "Context used"
    val contextLimit = if (russian) "Лимит контекста" else "Context limit"
    val unknownLimit = if (russian) "Неизвестен" else "Unknown"
    val compactions = if (russian) "Количество сжатий" else "Compactions"
    val estimated = if (russian) "Оценка по категориям" else "Estimated by category"
    val trigger = if (russian) "Порог сжатия" else "Compaction threshold"
    val mcpEstimate = if (russian) "Оценка по длине инструкций" else "Estimated by instruction length"
    val catalog = if (russian) "Каталог навыков" else "Skill catalog"
    val noSteps = if (russian) "Нет измеренных шагов" else "No measured steps"
    val afterCompaction = if (russian) "После последнего сжатия" else "Since last compaction"
    val allSteps = if (russian) "С начала сессии" else "Since session start"
    val step = if (russian) "Шаг · основное действие" else "Step · main action"
    val change = if (russian) "Изменение" else "Change"
    val thisSession = if (russian) "За всю сессию, без сабагентов" else "Full session, excluding subagents"
    val input = if (russian) "Входные" else "Input"
    val output = if (russian) "Выходные" else "Output"
    val cacheRead = if (russian) "Чтение из кеша" else "Cache read"
    val cacheWrite = if (russian) "Запись в кеш" else "Cache write"
    val toolTimings = if (russian) "Время работы инструментов" else "Tool execution time"
    val loadingTools = if (russian) "Загружаю вызовы…" else "Loading tool calls…"
    val noTimings = if (russian) "Нет завершённых вызовов с замером времени" else "No completed calls with timing data"
    val parallelCalls = if (russian) "Время параллельных вызовов суммируется" else "Parallel calls are timed separately and added up"
    val skillLoading = if (russian) "skill · загрузка инструкций" else "skill · loading instructions"
    val backToTools = if (russian) "К списку инструментов" else "Back to tools"
    val command = if (russian) "Команда" else "Command"
    val callDetails = if (russian) "Детали вызова" else "Call details"
    val failedCall = if (russian) "Ошибка" else "Failed"
    fun omitted(n: Long) = if (russian) "Ещё $n записей за пределами выборки" else "$n more entries outside the sample"

    fun calls(n: Int): String {
        if (!russian) return if (n == 1) "1 call" else "$n calls"
        return when {
            n % 100 in 11..14 -> "$n вызовов"
            n % 10 == 1 -> "$n вызов"
            n % 10 in 2..4 -> "$n вызова"
            else -> "$n вызовов"
        }
    }

    fun toolDuration(millis: Long): String {
        if (millis < 1_000) return if (russian) "$millis мс" else "$millis ms"
        if (millis < 60_000) {
            val seconds = BigDecimal.valueOf(millis, 3).stripTrailingZeros().toPlainString()
            return if (russian) "${seconds.replace('.', ',')} с" else "$seconds s"
        }
        val minutes = millis / 60_000
        val seconds = millis / 1_000 % 60
        return if (russian) "$minutes мин $seconds с" else "${minutes}m ${seconds}s"
    }

    fun category(id: String) = when (id) {
        "codemode" -> "Code Mode"
        "files" -> if (russian) "Файлы" else "Files"
        "shell" -> "Shell"
        "agents" -> if (russian) "Сабагенты" else "Subagents"
        "media" -> if (russian) "Медиа" else "Media"
        "compaction" -> if (russian) "Сжатие" else "Compaction"
        "notices" -> if (russian) "Уведомления" else "Notices"
        "skills" -> "Skills"
        "agents_global" -> if (russian) "Общие инструкции" else "Global instructions"
        "agents_local" -> if (russian) "Инструкции проекта" else "Project instructions"
        "mcp" -> "MCP"
        "cm_catalog" -> if (russian) "Инструменты" else "Tool catalog"
        "baseline" -> if (russian) "Системный промпт" else "System prompt"
        "reasoning" -> "Reasoning"
        "chat" -> if (russian) "Переписка" else "Chat"
        else -> id
    }
    val offline = if (russian) "Нет данных" else "Unavailable"
    val incomplete = if (russian) "Выборка: $SESSION_LIMIT последних сессий" else "Showing the $SESSION_LIMIT most recent sessions"
    val orphan = if (russian) "Родитель вне выборки" else "Parent outside snapshot"

    fun worktreeCount(count: Int) = if (russian) "$count worktree" else "$count worktrees"

    fun finishedAgo(finishedAt: Long, now: Long): String {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
        val date = LocalDate.ofInstant(Instant.ofEpochMilli(finishedAt), zone)
        val minutes = (now - finishedAt) / 60_000
        return when {
            date == today.minusDays(1) -> if (russian) "вчера" else "yesterday"
            date < today -> if (russian) date.format(russianDate) else date.toString()
            minutes < 1 -> if (russian) "только что" else "just now"
            minutes < 60 -> if (russian) "$minutes мин назад" else "${minutes}m ago"
            else -> if (russian) "${minutes / 60} ч назад" else "${minutes / 60}h ago"
        }
    }

    fun problem(value: Problem) = when (value) {
        Problem.NO_CLI -> if (russian) "OpenCode CLI не найден в PATH" else "OpenCode CLI not found in PATH"
        Problem.COMMAND -> if (russian) "Не удалось выполнить opencode api get" else "Could not run opencode api get"
        Problem.TIMEOUT -> if (russian) "OpenCode не ответил за 5 секунд" else "OpenCode did not respond within 5 seconds"
        Problem.INVALID_RESPONSE -> if (russian) "Не удалось прочитать ответ OpenCode" else "Could not read the OpenCode response"
        Problem.RESPONSE_TOO_LARGE -> if (russian) "Ответ OpenCode превышает 2 МиБ" else "OpenCode response exceeds 2 MiB"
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
