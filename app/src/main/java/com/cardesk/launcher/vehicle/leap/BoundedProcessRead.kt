package com.cardesk.launcher.vehicle.leap

import java.io.ByteArrayOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Shared wall budget based on monotonic elapsed time, not device clock changes. */
internal class IoDeadline(private val now: () -> Long, timeoutMs: Long, absoluteLimit: Long = Long.MAX_VALUE) {
    private val end = minOf(absoluteLimit, now() + timeoutMs.coerceAtLeast(0L))
    fun remaining(): Long = (end - now()).coerceAtLeast(0L)
}

/** A blocking read/OPEN cannot occupy the caller indefinitely. Cancellation closes its own resource. */
internal fun <T> withinIoDeadline(
    deadline: IoDeadline,
    onAbort: () -> Unit,
    operation: () -> T,
): T? {
    if (deadline.remaining() == 0L) return null
    val task = FutureTask(Callable { operation() })
    Thread(task, "bounded-io").apply { isDaemon = true }.start()
    return try {
        val result = task.get(deadline.remaining(), TimeUnit.MILLISECONDS)
        if (deadline.remaining() == 0L) {
            onAbort()
            null
        } else result
    } catch (e: InterruptedException) {
        onAbort()
        Thread.currentThread().interrupt()
        null
    } catch (_: Exception) {
        onAbort()
        null
    } finally {
        if (!task.isDone) task.cancel(true)
    }
}

internal data class ProcessOutput(val text: String, val exitCode: Int?, val complete: Boolean)

/** Only local logcat children are supplied by callers. No shell command concatenation. */
internal class BoundedProcessRead(
    private val start: (List<String>) -> Process = { ProcessBuilder(it).redirectErrorStream(true).start() },
) {
    fun read(cmd: List<String>, deadline: IoDeadline, maxLines: Int, maxBytes: Int = 4 * 1024 * 1024): ProcessOutput? {
        val active = AtomicReference<Process?>()
        fun kill(p: Process) {
            // No waitFor() or stream close on the waiting thread; a blocked reader may hold a lock.
            runCatching { p.destroyForcibly() }
        }
        return withinIoDeadline(deadline, { active.get()?.let(::kill) }) {
            if (deadline.remaining() == 0L || Thread.currentThread().isInterrupted) return@withinIoDeadline null
            val p = start(cmd)
            active.set(p)
            val output = ByteArrayOutputStream()
            var lines = 0
            var complete = false
            var exitCode: Int? = null
            try {
                val buffer = ByteArray(8 * 1024)
                while (deadline.remaining() > 0L && !Thread.currentThread().isInterrupted) {
                    val n = p.inputStream.read(buffer)
                    if (n < 0) {
                        complete = p.waitFor(deadline.remaining(), TimeUnit.MILLISECONDS)
                        if (complete) exitCode = p.exitValue()
                        break
                    }
                    if (output.size() + n > maxBytes) break
                    for (i in 0 until n) if (buffer[i] == 10.toByte()) lines++
                    if (lines > maxLines) break
                    output.write(buffer, 0, n)
                }
                ProcessOutput(output.toString(Charsets.UTF_8.name()), exitCode, complete)
            } finally {
                kill(p)
                // This executes on the worker, not the bounded caller.
                runCatching { p.inputStream.close() }
                runCatching { p.errorStream.close() }
                runCatching { p.outputStream.close() }
                active.compareAndSet(p, null)
            }
        }
    }
}
