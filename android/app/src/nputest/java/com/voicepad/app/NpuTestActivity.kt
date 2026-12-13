package com.voicepad.app

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.voicepad.app.audio.AudioRecorder
import com.voicepad.app.audio.WavFile
import com.voicepad.app.data.AutoSplit
import com.voicepad.app.llm.LlamaEngine
import com.voicepad.app.transcription.FinalPass
import com.voicepad.app.transcription.FinalPassMode
import com.voicepad.app.transcription.ModelManager
import com.voicepad.app.transcription.Qwen3NpuEngine
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs the app's own final pass on the recordings in files/clips (16 kHz mono .wav)
 * and logs times and text under "NPUTEST". `--es run pass|switch|pieces|live|text|all` (default all):
 *
 * - pass: each clip through [FinalPass], twice, reloading the model in between, then
 *   off/on switches in the middle of loading.
 * - switch: only those switches.
 * - pieces: each longer clip whole, then cut at quiet moments and joined, as a final
 *   pass running during dictation would do it; then with the CPU busy.
 * - text: the rewriting model on the CPU, with the first .gguf in files/llm: streamed, held to a
 *   grammar, and stopped half-way. Not part of all.
 * - live: dictates clips through the app's own recording, in place of the microphone's
 *   sound, with 3 s auto-split. FinalPass logs when each pass began and how long the note
 *   waited. `--es only "33 s"` runs the steps with that in their name: on a locked phone
 *   Android refuses new recordings after a few minutes. `--ez off true` leaves the final pass out. Deletes the notes it made and puts the settings back.
 */
class NpuTestActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android lets only an app on screen start recording, and the phone is often locked here.
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val run = intent.getStringExtra("run") ?: "all"
        scope.launch {
            try {
                // The app asks the user before using the NPU again; a bench just goes on.
                if (CrashGuard.Risky.NPU_ASR in CrashGuard.crashedDuring) {
                    log("the last run was closed while using the NPU")
                    CrashGuard.resolved(CrashGuard.Risky.NPU_ASR)
                }
                if (run == "switch") passes(rounds = 0)
                if (run == "pass" || run == "all") passes()
                if (run == "pieces" || run == "all") pieces()
                if (run == "live" || run == "all") live()
                if (run == "text") text()
                log("DONE")
            } catch (e: Throwable) {
                Log.e(TAG, "FAILED", e)
                // Whatever went wrong, don't leave the microphone open.
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    private suspend fun clips(): List<Pair<String, FloatArray>> = withContext(Dispatchers.IO) {
        File(filesDir, "clips").listFiles().orEmpty().filter { it.extension == "wav" }.sorted().map { it.name to WavFile.read(it) }
    }

    private suspend fun passes(rounds: Int = 2) {
        val pass = FinalPass(applicationContext, ModelManager(applicationContext), scope)
        suspend fun ready() = withTimeout(20 * 60_000) {
            while (pass.state.value.status !is FinalPass.Status.Ready) {
                (pass.state.value.status as? FinalPass.Status.Failed)?.let { error(it.message) }
                delay(20)
            }
        }
        val clips = clips()
        for (round in 1..rounds) {
            val started = System.nanoTime()
            pass.setMode(FinalPassMode.ALWAYS)
            ready()
            log("round $round: loaded in ${ms(started)} ms, NPU ${pass.state.value.useNpu}")
            for ((name, audio) in clips) {
                val secs = audio.size.toDouble() / AudioRecorder.SAMPLE_RATE
                val t = System.nanoTime()
                val outcome = pass.polish(name, secs, "word ".repeat((secs * 2.5).toInt().coerceAtLeast(1)), "live") { audio }
                log("$name ${"%.1f".format(secs)} s: ${ms(t)} ms $outcome")
            }
            pass.setMode(FinalPassMode.OFF)
        }
        repeat(4) {
            pass.setMode(FinalPassMode.ALWAYS)
            delay(150)
            pass.setMode(FinalPassMode.OFF)
        }
        pass.setMode(FinalPassMode.ALWAYS)
        ready()
        log("switched off and on while loading: ready")
        pass.setMode(FinalPassMode.OFF)
        delay(2000)
    }

    private suspend fun pieces() = withContext(Dispatchers.Default) {
        val engine = Qwen3NpuEngine.create(applicationContext, ModelManager(applicationContext).directory(Qwen3NpuEngine.ARCHIVE))
        try {
            for (busy in listOf(false, true)) {
                var stop = false
                val load = if (busy) List(4) { thread { var x = 1.0; while (!stop) x = Math.sin(x) + 1 } } else emptyList()
                for ((name, audio) in clips()) {
                    if (audio.size < 15 * AudioRecorder.SAMPLE_RATE) continue
                    var t = System.nanoTime()
                    val whole = engine.transcribe(audio).text
                    log("$name whole busy=$busy: ${ms(t)} ms | $whole")
                    val cuts = cuts(audio)
                    val times = mutableListOf<Long>()
                    val joined = cuts.zipWithNext { a, b ->
                        t = System.nanoTime()
                        engine.transcribe(audio.copyOfRange(a, b)).text.also { times += ms(t) }
                    }.joinToString(" | ")
                    log("$name pieces busy=$busy at ${cuts.map { it / AudioRecorder.SAMPLE_RATE }} s: $times ms | $joined")
                }
                stop = true
                load.forEach { it.join() }
            }
        } finally {
            engine.release()
        }
    }

    private suspend fun text() = withContext(Dispatchers.Default) {
        val file = File(filesDir, "llm").listFiles().orEmpty().filter { it.extension == "gguf" }.minBy { it.name }
        var t = System.nanoTime()
        val engine = LlamaEngine.create(file, applicationInfo.nativeLibraryDir)
        try {
            log("${file.name} loaded in ${ms(t)} ms")
            for (said in listOf(
                "um so I think we should uh move the meeting to Thursday because because the designers are away",
                "um the caf\u00e9 on the corner is uh closed on Mondays",
                "\u55ef\u6211\u4eec\u90a3\u4e2a\u660e\u5929\u4e0b\u5348\u4e09\u70b9\u5f00\u4f1a",
            )) {
                t = System.nanoTime()
                var chunks = 0
                val reply = engine.transformStream(said, "Remove filler words and repeated words. Change nothing else.", true) { chunks++ }
                log("streamed in ${ms(t)} ms, $chunks chunks | $reply")
                check(chunks > 0 && '\uFFFD' !in reply) { "a broken reply" }
            }
            t = System.nanoTime()
            val held = engine.complete("Answer yes or no.", "", "", "Is water wet?", 8, "root ::= \"yes\" | \"no\"", "", "")
            check(held == "yes" || held == "no") { "the grammar didn't hold: $held" }
            log("held to a grammar in ${ms(t)} ms | $held")
            var after = 0
            val job = launch { engine.transformStream("word ".repeat(200), "Repeat this.", false) { after++; if (after == 4) coroutineContext[Job]?.cancel() } }
            job.join()
            check(job.isCancelled && after < 20) { "didn't stop: $after chunks" }
            log("stopped after $after chunks")
        } finally {
            engine.release()
        }
    }

    private suspend fun live() {
        val app = (application as VoicePadApplication).controller
        val clips = clips().toMap()
        val rate = AudioRecorder.SAMPLE_RATE
        val only = intent.getStringExtra("only")
        fun quiet(seconds: Double) = FloatArray((seconds * rate).toInt())
        fun clip(name: String) = clips.getValue("$name.wav")
        val before = app.state.value
        val finalMode = app.finalPass.state.value.mode
        val old = app.store.notes.value.map { it.id }.toSet()
        val oldFiles = app.store.recordingsDir.list().orEmpty().toSet()
        fun made() = app.store.notes.value.filter { it.id !in old }.sortedBy { it.createdAt }
        check(!before.isRecording) { "already recording" }
        // Loading would download it.
        check(ModelManager(applicationContext).isInstalled(before.activeEngine)) { "install the live model first: ${before.activeEngine}" }
        app.setCopyWhenDone(false)
        app.setConfirmSendsByVoice(false)
        app.setAutoSplit(AutoSplit.SILENCE_3S)
        val on = !intent.getBooleanExtra("off", false)
        app.finalPass.setMode(if (on) FinalPassMode.ALWAYS else FinalPassMode.OFF)
        app.loadEngine() // the main screen does this in the app
        try {
            withTimeout(60_000) {
                while (!app.isEngineReady || on && app.finalPass.state.value.status !is FinalPass.Status.Ready) delay(50)
            }
            log("ready, NPU ${app.finalPass.state.value.useNpu}")
            /** Each step's sound, then Stop; a split happens wherever 3 s pass in silence. */
            suspend fun dictate(what: String, vararg sound: FloatArray) {
                if (only != null && only !in what) return
                val audio = sound.reduce { a, b -> a + b }
                var at = 0
                val seen = made().map { it.id }.toSet()
                AudioRecorder.testAudio = { buffer ->
                    for (i in buffer.indices) buffer[i] = audio.getOrElse(at + i) { 0f }
                    at += buffer.size
                }
                log("== $what, ${audio.size / rate} s")
                app.start()
                check(app.state.value.isRecording) { "didn't start: ${app.state.value.errorMessage}" }
                var behind = 0
                while (at < audio.size) {
                    behind = maxOf(behind, app.state.value.behindSeconds)
                    delay(20)
                }
                app.stop()
                val stopped = System.nanoTime()
                withTimeout(30_000) { while (app.state.value.finishingCount > 0) delay(10) }
                log("done ${ms(stopped)} ms after Stop; live text at most $behind s behind")
                made().filter { it.id !in seen }.forEach { note ->
                    log("note ${"%.1f".format(note.durationSeconds)} s: ${note.revisions.map { it.engine }}")
                    note.revisions.forEach { log("   ${it.text}") }
                }
            }
            dictate("split after 20 s", clip("en20"), quiet(5.5))
            dictate("a short note, split", clip("en05"), quiet(5.5))
            dictate("pause, more, split", clip("en10"), quiet(2.0), clip("en05"), quiet(5.5))
            dictate("English then Mandarin", clip("en10"), quiet(1.5), clip("zh08"), quiet(5.5))
            dictate("two notes in a row", clip("en20"), quiet(3.6), clip("en10"), quiet(1.6), clip("en05"), quiet(5.5))
            dictate("Stop just after talking again", clip("en20"), quiet(1.8), clip("en05").copyOf(2 * rate))
            dictate("33 s", clip("s033.0"), quiet(5.5))
            dictate("49 s, past the limit at the split", clip("l049"), quiet(5.5))
        } finally {
            AudioRecorder.testAudio = null
            if (app.state.value.isRecording) app.stop()
            withContext(kotlinx.coroutines.NonCancellable) {
                withTimeoutOrNull(30_000) { while (app.state.value.finishingCount > 0) delay(50) }
            }
            app.store.deleteMany(made().map { it.id })
            app.store.recordingsDir.listFiles().orEmpty().filter { it.name !in oldFiles }.forEach { it.delete() }
            app.setCopyWhenDone(before.copyWhenDone)
            app.setConfirmSendsByVoice(before.confirmSendsByVoice)
            app.setAutoSplit(before.autoSplit)
            app.finalPass.setMode(finalMode)
            withContext(kotlinx.coroutines.NonCancellable) { delay(2000) } // settings reach the disk a moment later
        }
    }

    /** Start, the quietest 0.3 s in each stretch 6 to 12 s after the last cut, and end. */
    private fun cuts(audio: FloatArray): List<Int> {
        val rate = AudioRecorder.SAMPLE_RATE
        val window = rate * 3 / 10
        val cuts = mutableListOf(0)
        while (audio.size - cuts.last() > 14 * rate) {
            val from = cuts.last() + 6 * rate
            cuts += (from..from + 6 * rate step rate / 20).minBy { at ->
                (at until at + window).sumOf { (audio[it] * audio[it]).toDouble() }
            } + window / 2
        }
        return cuts + audio.size
    }

    private fun ms(since: Long) = (System.nanoTime() - since) / 1_000_000
    private fun log(text: String) = text.chunked(3500).forEach { Log.i(TAG, it) }

    private companion object {
        const val TAG = "NPUTEST"
    }
}
