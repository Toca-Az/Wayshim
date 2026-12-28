package com.wayshim.consumer

import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Runs one shell command as root and reports how it went, bounded in both time
 * and bytes so a wedged helper can never pin the caller.
 */
internal object SuCommand {
    /** Anything past this is a runaway process, not an answer. */
    const val MAX_OUTPUT_BYTES = 4096

    fun interface CommandRunner {
        fun run(command: String, timeoutMs: Long): CommandResult
    }

    class CommandResult(
        @JvmField val exitCode: Int,
        stdout: String?,
        stderr: String?,
        @JvmField val timedOut: Boolean,
        @JvmField val truncated: Boolean,
        /** `su` itself never produced a process to talk to. */
        @JvmField val unavailable: Boolean
    ) {
        @JvmField val stdout: String = stdout ?: ""
        @JvmField val stderr: String = stderr ?: ""

        /** Whether the call itself was clean enough for its stdout to mean anything. */
        fun isClean(): Boolean =
            !unavailable && !timedOut && !truncated && exitCode == 0 && stderr.trim().isEmpty()
    }

    @JvmStatic
    fun shellQuote(value: String): String = "'${value.replace("'", "'\\''")}'"

    /** Production runner: one `su -c` per call. */
    class SuRunner : CommandRunner {
        override fun run(command: String, timeoutMs: Long): CommandResult {
            val process = try {
                ProcessBuilder("su", "-c", command).start()
            } catch (e: IOException) {
                return CommandResult(-1, "", e.message.toString(), false, false, true)
            }

            val out = StreamDrain(process.inputStream)
            val err = StreamDrain(process.errorStream)
            val tOut = drain(out, "su-stdout")
            val tErr = drain(err, "su-stderr")

            val finished = try {
                process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
            if (!finished) {
                process.destroy()
                try {
                    process.waitFor(500, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            join(tOut)
            join(tErr)
            if (!finished) {
                return CommandResult(-1, out.text(), err.text(), true, out.truncated() || err.truncated(), false)
            }
            return CommandResult(
                process.exitValue(), out.text(), err.text(), false,
                out.truncated() || err.truncated(), false
            )
        }

        private fun drain(drain: StreamDrain, name: String): Thread =
            Thread(drain, name).apply {
                isDaemon = true
                start()
            }

        private fun join(thread: Thread) {
            try {
                thread.join(500)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    /** Reads one stream to EOF, keeping at most [MAX_OUTPUT_BYTES]. */
    private class StreamDrain(private val input: InputStream) : Runnable {
        private val text = StringBuilder()
        @Volatile
        private var over = false

        override fun run() {
            val buffer = ByteArray(512)
            try {
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    synchronized(text) {
                        val room = MAX_OUTPUT_BYTES - text.length
                        if (room <= 0) {
                            over = true
                            continue
                        }
                        val take = minOf(read, room)
                        text.append(String(buffer, 0, take, StandardCharsets.UTF_8))
                        if (take < read || text.length >= MAX_OUTPUT_BYTES) {
                            over = true
                        }
                    }
                }
            } catch (_: IOException) {
                // Closed by destroy(), or the child exited mid-read.
            }
        }

        fun text(): String = synchronized(text) { text.toString() }
        fun truncated(): Boolean = over
    }
}
