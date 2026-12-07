package com.voicepad.app.diagnostics

import java.io.File

/**
 * How hard VoicePad is working the processor, and which of its threads are
 * doing it, read from the kernel's per-thread counters (/proc/self/task/<id>/stat)
 * between two samples. Only the app's own process: Android doesn't let an app
 * read anyone else's.
 */
class CpuSampler(
    private val task: File = File("/proc/self/task"),
    /** Kernel clock ticks per second (sysconf _SC_CLK_TCK; 100 on Android). */
    private val ticksPerSecond: Long = 100,
    private val cores: Int = Runtime.getRuntime().availableProcessors(),
) {
    /** A thread name and its share of the whole processor (all cores), 0–100. */
    data class Load(val name: String, val percent: Float)

    data class Sample(
        /** The app's share of the whole processor, 0–100. */
        val appPercent: Float,
        /** The same, in cores kept busy (e.g. 1.6 of 8). */
        val coresBusy: Float,
        val cores: Int,
        /** The busiest kinds of thread first, grouped by name. */
        val threads: List<Load>,
    )

    private var previous: Map<String, Pair<String, Long>>? = null
    private var previousAt = 0L

    /** Compares with the last call; the first call only sets the baseline and returns null. */
    fun sample(nowMillis: Long): Sample? {
        val now = read()
        val before = previous
        val elapsed = nowMillis - previousAt
        previous = now
        previousAt = nowMillis
        if (before == null || elapsed <= 0) return null
        return compare(before, now, elapsed, ticksPerSecond, cores)
    }

    private fun read(): Map<String, Pair<String, Long>> =
        task.listFiles().orEmpty().mapNotNull { dir ->
            val line = runCatching { File(dir, "stat").readText() }.getOrNull() ?: return@mapNotNull null
            parse(line)?.let { dir.name to it }
        }.toMap()

    companion object {
        /**
         * A thread's name and its CPU time in ticks (user + system) from one stat
         * line. The name is in parentheses and may itself hold spaces or ')'.
         */
        fun parse(line: String): Pair<String, Long>? {
            val open = line.indexOf('(')
            val close = line.lastIndexOf(')')
            if (open < 0 || close < open) return null
            val name = line.substring(open + 1, close)
            // Fields after the name start at field 3 (state); utime is 14, stime 15.
            val rest = line.substring(close + 1).trim().split(' ')
            val utime = rest.getOrNull(11)?.toLongOrNull() ?: return null
            val stime = rest.getOrNull(12)?.toLongOrNull() ?: return null
            return name to (utime + stime)
        }

        /** Threads named like "DefaultDispatch" or "pool-3-thread-1" are counted as one kind. */
        fun kind(name: String): String =
            name.replace(Regex("[-_ ]?\\d+$"), "").replace(Regex("-\\d+-"), "-").ifBlank { name }

        fun compare(
            before: Map<String, Pair<String, Long>>,
            now: Map<String, Pair<String, Long>>,
            elapsedMillis: Long,
            ticksPerSecond: Long,
            cores: Int,
        ): Sample {
            val capacity = elapsedMillis / 1000.0 * ticksPerSecond * cores
            val used = now.mapNotNull { (id, entry) ->
                val (name, ticks) = entry
                // A thread that started since the last sample counts from zero.
                val delta = ticks - (before[id]?.second ?: 0L)
                if (delta > 0) kind(name) to delta else null
            }
            val total = used.sumOf { it.second }
            val threads = used.groupBy({ it.first }, { it.second })
                .map { (name, deltas) -> Load(name, (deltas.sum() / capacity * 100).toFloat()) }
                .sortedByDescending { it.percent }
            val percent = (total / capacity * 100).toFloat().coerceIn(0f, 100f)
            return Sample(percent, percent / 100f * cores, cores, threads)
        }
    }
}
