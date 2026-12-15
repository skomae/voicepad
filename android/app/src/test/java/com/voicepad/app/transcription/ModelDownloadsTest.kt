package com.voicepad.app.transcription

import com.voicepad.models.DamagedModelException
import com.voicepad.models.KeepAlive
import com.voicepad.models.ModelSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ModelDownloadsTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dropped = CopyOnWriteArrayList<String>()
    private val held = AtomicInteger()
    private val starts = AtomicInteger()
    private val keepAlive = object : KeepAlive {
        override suspend fun <T> during(title: String, block: suspend (percent: (Int) -> Unit) -> T): T {
            if (held.getAndIncrement() == 0) starts.incrementAndGet()
            try { return block {} } finally { held.decrementAndGet() }
        }
    }
    private val downloads by lazy { ModelDownloads(folder.root, scope, keepAlive) { dropped += it } }

    private val good = ByteArray(200_000) { (it * 31).toByte() }
    private val model = HashedModel("llm/m.gguf", mapOf("llm/m.gguf" to sha256(good)))
    private val file get() = File(folder.root, "llm/m.gguf")
    private val marker get() = File(folder.root, "llm/m.gguf.complete")

    /** Serves [body]. With [breakOff], half of it the first time and nothing after that. */
    private val requests = AtomicInteger()
    @Volatile private var body = good
    @Volatile private var breakOff = false
    private val server = ServerSocket(0)
    private val url = "http://127.0.0.1:${server.localPort}/m.tar.bz2"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { s ->
                    val lines = s.getInputStream().bufferedReader()
                    while (!lines.readLine().isNullOrEmpty()) Unit
                    val request = requests.incrementAndGet()
                    val status = if (breakOff && request > 1) "404 Not Found" else "200 OK"
                    s.getOutputStream().apply {
                        write("HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body, 0, if (breakOff) body.size / 2 else body.size)
                        flush()
                    }
                }
            }
        }
    }

    @After fun close() {
        server.close()
        scope.cancel()
    }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun install(bytes: ByteArray) {
        file.parentFile!!.mkdirs()
        file.writeBytes(bytes)
        marker.writeText("m.gguf")
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000, block) }

    @Test
    fun `an older install loads at once and is kept when it's whole`() = test {
        install(good)
        assertEquals("loaded", downloads.load(model, { fail("not damaged") }) { "loaded" })
        while (!File(file.path + ".checked").exists()) delay(5)
        assertTrue(marker.exists())
        assertTrue(dropped.isEmpty())
    }

    @Test
    fun `a damaged install is used, then reported once and no longer counts as installed`() = test {
        install(good.copyOf().also { it[7] = 0 })
        val told = CompletableDeferred<Unit>()
        val times = AtomicInteger()
        assertEquals("loaded", downloads.load(model, { times.incrementAndGet(); told.complete(Unit) }) { "loaded" })
        told.await()
        delay(50)
        assertEquals(1, times.get())
        assertFalse(file.exists() || marker.exists())
        // Otherwise it would come straight back from there.
        assertEquals(listOf("llm/m.gguf"), dropped.toList())
    }

    @Test
    fun `a damaged install that won't load is called damaged`() = test {
        install(ByteArray(10))
        try {
            downloads.load(model, { fail("thrown instead") }) { error("won't load") }
            fail("should throw")
        } catch (_: DamagedModelException) {
        }
        assertFalse(marker.exists())
        assertEquals(listOf("llm/m.gguf"), dropped.toList())
    }

    @Test
    fun `a whole model that won't load keeps its own error and its file`() = test {
        install(good)
        try {
            downloads.load(model, { fail("not damaged") }) { error("won't load") }
            fail("should throw")
        } catch (e: IllegalStateException) {
            assertEquals("won't load", e.message)
        }
        assertTrue(file.exists() && marker.exists())
    }

    @Test
    fun `a download that arrived damaged is reported although it deleted itself`() = test {
        val source = ModelSource(url, good.size.toLong(), model.hashes.values.single())
        body = good.copyOf().also { it[7] = 0 }
        val whole = downloads.fetch(source, file, "m") {}
        marker.writeText("m.gguf")
        val told = CompletableDeferred<Unit>()
        downloads.load(model, { told.complete(Unit) }) {
            whole.await() // a load slower than the hash
            assertFalse(file.exists())
        }
        told.await()
        assertFalse(marker.exists())

        // Downloaded again, it's a good model like any other.
        body = good
        assertTrue(downloads.fetch(source, file, "m") {}.await())
        downloads.load(model, { fail("not damaged") }) {}
        delay(50)
        assertTrue(file.exists())
    }

    @Test
    fun `an archive that can't be unpacked is not continued`() = test {
        val target = folder.newFolder("models", "m")
        val source = ModelSource(url, good.size.toLong())
        try {
            downloads.fetchAndUnpack(source, target, "m", {}) { input ->
                File(target, "half").writeText("x")
                input.readNBytes(10)
                throw IOException("bad archive")
            }
            fail("should throw")
        } catch (e: IOException) {
            assertEquals("bad archive", e.message)
        }
        assertFalse(target.exists())
        assertEquals(emptyList<String>(), File(folder.root, "downloads").list().orEmpty().toList())
    }

    @Test
    fun `a full phone keeps the archive, to unpack once there's room`() = test {
        val target = folder.newFolder("models", "m")
        try {
            downloads.fetchAndUnpack(ModelSource(url, good.size.toLong()), target, "m", {}) { input ->
                input.readBytes()
                throw IOException("write failed: ENOSPC (No space left on device)")
            }
            fail("should throw")
        } catch (_: IOException) {
        }
        assertFalse(target.exists())
        val kept = File(folder.root, "downloads").listFiles()!!.filter { it.name == "m.tar.bz2" || it.name == "m.tar.bz2.part" }
        assertEquals(listOf(good.size.toLong()), kept.map { it.length() })
    }

    @Test
    fun `a broken-off archive keeps what arrived, for the next time`() = test {
        val target = folder.newFolder("models", "m")
        breakOff = true
        try {
            downloads.fetchAndUnpack(ModelSource(url, good.size.toLong()), target, "m", {}) { input ->
                File(target, "half").writeBytes(input.readBytes())
            }
            fail("should throw")
        } catch (e: IllegalStateException) {
            assertEquals("Model download failed (HTTP 404).", e.message)
        }
        assertFalse(target.exists())
        assertEquals(good.size / 2L, File(folder.root, "downloads/m.tar.bz2.part").length())
    }

    @Test
    fun `unpacking starts from an empty folder and leaves no archive`() = test {
        val target = folder.newFolder("models", "m")
        File(target, "old").writeText("x")
        downloads.fetchAndUnpack(ModelSource(url, good.size.toLong()), target, "m", {}) { input ->
            File(target, "new").writeBytes(input.readBytes())
        }
        assertEquals(listOf("new"), target.list()!!.toList())
        assertTrue(good.contentEquals(File(target, "new").readBytes()))
        assertEquals(emptyList<String>(), File(folder.root, "downloads").list().orEmpty().toList())
    }

    @Test
    fun `holds on between the files of one model, and lets go afterwards`() = test {
        downloads.together("m") { together ->
            together.clear()
            repeat(2) { downloads.fetch(ModelSource(url), File(folder.root, "f$it"), "m") {} }
        }
        while (held.get() > 0) delay(5)
        assertEquals(1, starts.get())
        assertEquals(2, requests.get())
    }

    @Test
    fun `two callers install one after the other`() = test {
        var inside = 0
        val jobs = List(4) { launch(Dispatchers.IO) { downloads.alone("a") { assertEquals(1, ++inside); delay(5); inside-- } } }
        jobs.forEach { it.join() }
    }

    @Test
    fun `closing during an unchecked load is noticed, also when the file was deleted since`() = test {
        install(good)
        assertFalse(downloads.closedUnchecked(model))
        File(file.path + ".unchecked").writeText("") // what the library leaves when the app closes
        assertTrue(downloads.closedUnchecked(model))
        file.delete()
        assertTrue(downloads.closedUnchecked(model))
        install(good)
        downloads.load(model, { fail("not damaged") }) {}
        assertFalse(downloads.closedUnchecked(model))
    }

    @Test
    fun `deleting a model deletes the start of its download`() {
        install(good)
        listOf(".part", ".part.from", ".checked", ".unchecked").forEach { File(file.path + it).writeText("x") }
        downloads.discard(file)
        assertEquals(listOf("m.gguf.complete"), file.parentFile!!.list()!!.toList())
    }
}
