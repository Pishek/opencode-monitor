package dev.opencodemonitor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    val git: List<Worktree>,
    private val registered: List<Worktree>,
) {
    val worktrees = (git + registered).distinctBy { it.gitRoot }

    val query: String
        get() {
            val filter = if (projectId == null) "directory=${encode(directory.toString())}" else "project=${encode(projectId)}"
            return "/api/session?$filter&archived=false&order=desc&limit=${SESSION_LIMIT + 1}"
        }

    fun matchesProject(id: String, path: Path) = if (projectId == null) path == directory else id == projectId

    fun contains(path: Path) = path.startsWith(directory) || worktrees.checkout(path) != null

    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)
}

internal fun JsonObject.text(name: String) = get(name)?.jsonPrimitive?.contentOrNull
private fun JsonObject.required(name: String) = requireNotNull(text(name)?.takeIf { it.isNotBlank() })

internal inline fun <T> decode(parse: () -> T): T = try {
    parse()
} catch (_: IllegalArgumentException) {
    throw MonitorFailure(Problem.INVALID_RESPONSE)
} catch (_: IllegalStateException) {
    throw MonitorFailure(Problem.INVALID_RESPONSE)
}

internal fun projectScope(base: Path, git: List<Worktree>, json: String): ProjectScope = decode {
    val roots = git.map { it.gitRoot }.toSet() + setOf(base.gitPath())
    val match = Json.parseToJsonElement(json).jsonArray.map { it.jsonObject }.firstOrNull { project ->
        Path.of(project.required("canonical")).normalize().gitPath() in roots ||
            project["sandboxes"]?.jsonArray.orEmpty().any { Path.of(it.jsonPrimitive.content).gitPath() == base.gitPath() }
    }
    val id = match?.required("id")?.takeUnless { it == "global" }
    val otherRoots = if (match != null && id != null) {
        listOf(match.required("canonical")) + match["sandboxes"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
    } else emptyList()
    ProjectScope(base, id, git, otherRoots.map { Worktree(Path.of(it).normalize(), null) })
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
        )
    }
    SessionPage(sessions, rows.size > SESSION_LIMIT)
}

internal class OpenCodeCli(
    private val base: Path,
    private val paths: List<Path>,
    private val commands: Commands,
) {
    private var scope: ProjectScope? = null
    private var nextRefresh = 0L
    private var lastGitCheck = 0L
    private val tracker = SubagentWorktrees()

    fun snapshot(): Activity {
        val cli = executable("opencode", paths) ?: throw MonitorFailure(Problem.NO_CLI)
        val now = System.currentTimeMillis()
        var project = scope?.takeIf { now < nextRefresh } ?: run {
            val git = worktrees()
            lastGitCheck = now
            projectScope(base, git, commands.run(cli, "api", "get", "/api/project")).also {
                scope = it
                nextRefresh = now + 30_000
            }
        }
        val page = parseSessions(commands.run(cli, "api", "get", project.query), project)
        // A temporary checkout may be created and removed between two project refreshes.
        val refreshGit = lastGitCheck < now && page.sessions.any { session ->
            val recent = session.busy || (session.ended ?: 0) >= lastGitCheck
            recent && (session.parentId != null || !project.contains(session.directory))
        }
        if (refreshGit) {
            lastGitCheck = now
            project = project.copy(git = worktrees())
            scope = project
        }
        val local = page.sessions.filter { project.contains(it.directory) || tracker.recognizes(it) }
        val activity = page.copy(sessions = local).activity(project.worktrees, System.currentTimeMillis())
        return tracker.track(activity, project.git)
    }

    fun withToolWorktrees(activity: Activity): Activity {
        return tracker.refresh(activity) { session ->
            val cli = executable("opencode", paths) ?: throw MonitorFailure(Problem.NO_CLI)
            val id = URLEncoder.encode(session.id, Charsets.UTF_8)
            commands.run(cli, "api", "get", "/api/session/$id/message?type=assistant&order=desc&limit=5")
        }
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
