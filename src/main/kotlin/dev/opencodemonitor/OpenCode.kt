package dev.opencodemonitor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.lang.management.ManagementFactory
import java.net.URLEncoder
import java.nio.file.Path

internal const val SESSION_LIMIT = 100

private val macOS = System.getProperty("os.name").startsWith("Mac")

// Git resolves macOS temporary directory aliases. Never stat paths supplied by a tool call.
private fun Path.gitPath(): Path =
    if (macOS && (startsWith("/var") || startsWith("/tmp"))) Path.of("/private$this") else this

internal data class Worktree(val directory: Path, val branch: String?) {
    val label: String get() = branch ?: directory.fileName?.toString() ?: directory.toString()
    val gitRoot = directory.gitPath()
}

internal fun parseWorktrees(output: String): List<Worktree> =
    output.split("\u0000\u0000").mapNotNull { record ->
        val fields = record.split('\u0000')
        val path = fields.first().takeIf { it.startsWith("worktree ") } ?: return@mapNotNull null
        val branch = fields.firstOrNull { it.startsWith("branch refs/heads/") }
        Worktree(Path.of(path.removePrefix("worktree ")).normalize(), branch?.removePrefix("branch refs/heads/"))
    }

internal fun Collection<Worktree>.checkout(path: Path): Worktree? {
    val candidate = path.gitPath()
    return asSequence().filter { candidate.startsWith(it.gitRoot) }.maxByOrNull { it.gitRoot.nameCount }
}

internal data class ProjectScope(
    val directory: Path,
    val projectId: String?,
    val registered: List<Worktree>,
) {
    val query: String
        get() {
            val filter = if (projectId == null) "directory=${encode(directory.toString())}" else "project=${encode(projectId)}"
            return "/api/session?$filter&archived=false&order=desc&limit=${SESSION_LIMIT + 1}"
        }

    fun matchesProject(id: String, path: Path) = if (projectId == null) path == directory else id == projectId

    fun contains(path: Path, git: List<Worktree>) =
        path.startsWith(directory) || git.checkout(path) != null || registered.checkout(path) != null

    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)
}

internal fun JsonObject.text(name: String) = get(name)?.jsonPrimitive?.contentOrNull
internal fun JsonObject.required(name: String) = requireNotNull(text(name)?.takeIf { it.isNotBlank() })

internal inline fun <T> decode(parse: () -> T): T = try {
    parse()
} catch (_: IllegalArgumentException) {
    throw MonitorFailure(Problem.INVALID_RESPONSE)
} catch (_: IllegalStateException) {
    throw MonitorFailure(Problem.INVALID_RESPONSE)
}

internal fun projectScopes(base: Path, git: List<Worktree>, json: String): List<ProjectScope> = decode {
    val roots = git.map { it.gitRoot }.toSet() + setOf(base.gitPath())
    // Adding or changing origin can leave earlier sessions under a different ID for the same checkout.
    val matches = Json.parseToJsonElement(json).jsonArray.mapNotNull { element ->
        val project = element.jsonObject
        val canonical = Path.of(project.required("canonical")).normalize()
        val sandboxes = project["sandboxes"]?.jsonArray.orEmpty().map { Path.of(it.jsonPrimitive.content).normalize() }
        if (canonical.gitPath() !in roots && sandboxes.none { it.gitPath() == base.gitPath() }) return@mapNotNull null
        val id = project.required("id")
        if (id == "global") return@mapNotNull null
        ProjectScope(base, id, (listOf(canonical) + sandboxes).map { Worktree(it, null) })
    }
    matches.distinctBy { it.projectId }.ifEmpty { listOf(ProjectScope(base, null, emptyList())) }
}

internal fun parseSessions(json: String, scope: ProjectScope): SessionPage = decode {
    val response = Json.parseToJsonElement(json).jsonObject
    // OpenCode 2.6.6 returns cursor.next even when the next page is empty.
    val rows = requireNotNull(response["data"]).jsonArray
    val sessions = rows.take(SESSION_LIMIT).mapNotNull { element ->
        val row = element.jsonObject
        val directory = Path.of(requireNotNull(row["location"]).jsonObject.required("directory")).normalize()
        if (!scope.matchesProject(row.required("projectID"), directory)) return@mapNotNull null
        val time = requireNotNull(row["time"]).jsonObject
        val id = row.required("id")
        val agent = row.text("agent")?.takeIf { it.isNotBlank() } ?: "Agent"
        Session(
            id, row.text("parentID"), row.text("title")?.takeIf { it.isNotBlank() } ?: "$agent · ${id.takeLast(6)}",
            agent, directory, time.text("busy")?.toLong(), time.text("idle")?.toLong(),
            when (row.text("outcome")) {
                "failed" -> State.FAILED
                "interrupted" -> State.INTERRUPTED
                else -> State.IDLE
            },
            time.text("updated")?.toLong(),
        )
    }
    SessionPage(sessions, rows.size > SESSION_LIMIT)
}

internal fun mergePages(pages: List<SessionPage>): SessionPage {
    if (pages.size == 1) return pages.single()
    // Use OpenCode's cursor order before applying the shared limit, even if a session moved between reads.
    val newest = pages.flatMap { it.sessions }
        .sortedWith(compareByDescending<Session> { it.updated }.thenByDescending { it.id })
        .distinctBy { it.id }
    return SessionPage(newest.take(SESSION_LIMIT), newest.size > SESSION_LIMIT || pages.any { it.hasMore })
}

internal class OpenCodeCli(
    private val base: Path,
    private val paths: List<Path>,
    private val commands: Commands,
) {
    private var scopes = emptyList<ProjectScope>()
    private var git = emptyList<Worktree>()
    private var nextRefresh = 0L
    private var lastGitCheck = 0L
    private val tracker = SubagentWorktrees()
    private val ideStarted = ManagementFactory.getRuntimeMXBean().startTime

    fun snapshot(inactiveAirPrompts: () -> Map<String, Long> = { emptyMap() }): Activity {
        val cli = executable("opencode", paths) ?: throw MonitorFailure(Problem.NO_CLI)
        val now = System.currentTimeMillis()
        if (now >= nextRefresh) {
            git = worktrees()
            lastGitCheck = now
            scopes = projectScopes(base, git, commands.run(cli, "api", "get", "/api/project"))
            nextRefresh = now + 30_000
        }
        val pages = scopes.associateWith { project ->
            parseSessions(commands.run(cli, "api", "get", project.query), project)
        }
        // A temporary checkout may be created and removed between two project refreshes.
        val refreshGit = lastGitCheck < now && pages.any { (project, page) ->
            page.sessions.any { session ->
                val recent = session.busy || (session.ended ?: 0) >= lastGitCheck
                recent && (session.parentId != null || !project.contains(session.directory, git))
            }
        }
        if (refreshGit) {
            lastGitCheck = now
            git = worktrees()
        }
        val local = pages.map { (project, page) ->
            page.copy(sessions = page.sessions.filter { project.contains(it.directory, git) || tracker.recognizes(it) })
        }
        val worktrees = (git + scopes.flatMap { it.registered }).distinctBy { it.gitRoot }
        val page = mergePages(local).recoverInterrupted(ideStarted, inactiveAirPrompts)
        return tracker.track(page.activity(worktrees), git)
    }

    fun withToolWorktrees(activity: Activity): Activity = tracker.refresh(activity) { session ->
        val id = URLEncoder.encode(session.id, Charsets.UTF_8)
        get("/api/session/$id/message?type=assistant&order=desc&limit=5")
    }

    fun sessionTokens(id: String): SessionTokens =
        parseSessionTokens(get("/api/session/${URLEncoder.encode(id, Charsets.UTF_8)}"), id)

    fun contextUsage(id: String): ContextUsage {
        val encoded = URLEncoder.encode(id, Charsets.UTF_8)
        val path = "/api/experimental/session/$encoded/context/usage?topItems=50&includeText=true"
        return parseContextUsage(get(path), id)
    }

    fun toolTimings(id: String): List<ToolTiming> {
        val path = "/api/session/${URLEncoder.encode(id, Charsets.UTF_8)}/message?type=assistant"
        val cursors = mutableSetOf<String>()
        val calls = mutableListOf<ToolCall>()
        var position = "order=desc"
        var limit = 25
        while (true) {
            if (Thread.interrupted()) throw InterruptedException()
            val json = try {
                get("$path&$position&limit=$limit")
            } catch (failure: MonitorFailure) {
                // OpenCode includes tool output, so even a short page can exceed the CLI response limit.
                if (failure.problem != Problem.RESPONSE_TOO_LARGE || limit == 1) throw failure
                limit /= 2
                continue
            }
            val page = parseToolPage(json)
            calls.addAll(page.calls)
            val next = page.next ?: break
            if (!cursors.add(next)) throw MonitorFailure(Problem.INVALID_RESPONSE)
            position = "cursor=${URLEncoder.encode(next, Charsets.UTF_8)}"
        }
        return calls.groupBy { it.name }.map { (name, group) ->
            ToolTiming(name, group.sortedByDescending { it.millis })
        }.sortedByDescending { it.totalMillis }
    }

    private fun get(path: String): String {
        val cli = executable("opencode", paths) ?: throw MonitorFailure(Problem.NO_CLI)
        return commands.run(cli, "api", "get", path)
    }

    private fun worktrees(): List<Worktree> {
        val git = executable("git", paths) ?: return emptyList()
        return try {
            parseWorktrees(commands.run(git, "--no-optional-locks", "-C", base.toString(), "worktree", "list", "--porcelain", "-z"))
        } catch (_: MonitorFailure) {
            emptyList()
        }
    }
}
