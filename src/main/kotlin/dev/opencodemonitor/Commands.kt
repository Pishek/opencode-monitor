package dev.opencodemonitor

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal enum class Problem { NO_CLI, COMMAND, TIMEOUT, INVALID_RESPONSE, RESPONSE_TOO_LARGE, UNTRUSTED }

internal class MonitorFailure(val problem: Problem) : Exception(problem.name)

internal fun executable(name: String, paths: List<Path>): Path? {
    val filename = if (System.getProperty("os.name").startsWith("Windows")) "$name.exe" else name
    return paths.asSequence().filter { it.isAbsolute }.map { it.resolve(filename) }
        .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
}

internal class Commands(private val timeoutMillis: Long = 5_000) {
    fun run(executable: Path, vararg args: String): String {
        val process = try {
            ProcessBuilder(executable.toString(), *args)
                .directory(Path.of(System.getProperty("user.home")).toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (_: IOException) {
            throw MonitorFailure(Problem.COMMAND)
        }
        val limit = 2 * 1024 * 1024
        val output = FutureTask { process.inputStream.use { it.readNBytes(limit + 1) } }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        try {
            process.outputStream.close()
            Thread.startVirtualThread(output)
            val bytes = output.get(timeoutMillis, TimeUnit.MILLISECONDS)
            if (bytes.size > limit) throw MonitorFailure(Problem.RESPONSE_TOO_LARGE)
            if (!process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                throw MonitorFailure(Problem.TIMEOUT)
            }
            if (process.exitValue() != 0) throw MonitorFailure(Problem.COMMAND)
            return bytes.toString(Charsets.UTF_8)
        } catch (_: TimeoutException) {
            throw MonitorFailure(Problem.TIMEOUT)
        } catch (_: ExecutionException) {
            throw MonitorFailure(Problem.COMMAND)
        } catch (_: IOException) {
            throw MonitorFailure(Problem.COMMAND)
        } finally {
            if (process.isAlive) process.destroyForcibly()
            output.cancel(true)
        }
    }
}
