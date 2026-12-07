package com.voicepad.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CpuSamplerTest {
    private fun stat(name: String, utime: Long, stime: Long) =
        "1234 ($name) S 1 2 3 4 5 6 7 8 9 10 $utime $stime 0 0 20 0 1 0 100 0 0"

    @Test
    fun `parses names with spaces and parentheses`() {
        assertEquals("Default (x) y" to 30L, CpuSampler.parse(stat("Default (x) y", 10, 20)))
        assertNull(CpuSampler.parse("garbage"))
    }

    @Test
    fun `groups numbered threads into one kind`() {
        assertEquals("DefaultDispatch", CpuSampler.kind("DefaultDispatch"))
        assertEquals("pool-thread", CpuSampler.kind("pool-3-thread-1"))
        assertEquals("onnx", CpuSampler.kind("onnx-7"))
    }

    @Test
    fun `shares are of the whole processor over the elapsed time`() {
        val before = mapOf("1" to ("main" to 100L), "2" to ("onnx-1" to 0L))
        val now = mapOf("1" to ("main" to 150L), "2" to ("onnx-1" to 200L), "3" to ("onnx-2" to 50L))
        // 1 s at 100 ticks/s on 4 cores = 400 ticks of capacity; 300 used.
        val s = CpuSampler.compare(before, now, 1000, 100, 4)
        assertEquals(75f, s.appPercent, 0.01f)
        assertEquals(3f, s.coresBusy, 0.01f)
        assertEquals("onnx", s.threads[0].name)
        assertEquals(62.5f, s.threads[0].percent, 0.01f)
        assertEquals("main", s.threads[1].name)
    }

    @Test
    fun `reads a task folder, first sample is the baseline`() {
        val dir = Files.createTempDirectory("task").toFile()
        try {
            File(dir, "10").mkdirs()
            File(dir, "10/stat").writeText(stat("main", 10, 0))
            val sampler = CpuSampler(dir, 100, 2)
            assertNull(sampler.sample(0))
            File(dir, "10/stat").writeText(stat("main", 60, 40))
            val s = sampler.sample(1000)!!
            assertEquals(45f, s.appPercent, 0.01f)
        } finally {
            dir.deleteRecursively()
        }
    }
}
