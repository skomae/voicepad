package com.voicepad.app.speech

import android.content.Context
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.voicepad.app.transcription.ModelDownloads
import com.voicepad.app.transcription.ModelFolder
import com.voicepad.app.transcription.TarBz2
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.voicepad.models.ModelSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Speech voices that run on the phone through sherpa-onnx. Each downloads
 * once. Both were checked by synthesising sentences and transcribing the
 * result back with SenseVoice, which recovered the text exactly.
 */
enum class LocalVoice(
    /** Release asset under k2-fsa/sherpa-onnx `tts-models`. */
    val archive: String,
    val displayName: String,
    val sizeLabel: String,
    /** Languages this voice is used for (the others go to the phone's voice). */
    val languages: Set<String>,
    /** The archive's exact size, and its SHA-256 where the release states one. */
    private val archiveBytes: Long,
    private val archiveSha256: String?,
) {
    /** KittenTTS nano v0.8 (int8): tiny and fast; needs its pronunciation dictionary. */
    KITTEN_EN(
        "kitten-nano-en-v0_8-int8", "Kitten (English)", "37 MB", setOf("en"),
        31_220_690, "6fa5be852612ce761094ba74ee6123b4fc4acfefa79bf64dc63acae4a83af2fd",
    ),

    /**
     * MeloTTS Chinese + English. Its smaller int8 model in the archive fails
     * to load, so the full one is kept.
     */
    MELO_ZH("vits-melo-tts-zh_en", "MeloTTS (Mandarin)", "167 MB", setOf("zh"), 167_006_755, null);

    val source get() = ModelSource("$BASE/$archive.tar.bz2", archiveBytes, archiveSha256)

    companion object {
        const val BASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models"
        /** Kitten's English pronunciation dictionary, a separate download. */
        val ENGLISH_LEXICON = ModelSource(
            "$BASE/lexicon-en-us.txt", 6_305_773, "8b67ae549a465eee78f92ecb74644ad90c3c58ce65f19c68baf85878a10ef73a",
        )

        fun forLanguage(language: String): LocalVoice? = entries.firstOrNull { language in it.languages }
    }
}

/** Downloads and unpacks local voices into app storage. */
class LocalVoiceFiles(private val context: Context) {
    private val downloads = ModelDownloads.get(context)
    private val root = File(context.filesDir, "voices").apply { mkdirs() }

    fun directory(voice: LocalVoice) = File(root, voice.archive)

    fun isInstalled(voice: LocalVoice) = File(directory(voice), ".complete").exists()

    /** Files kept from the archive (paths below its top folder). */
    private fun wanted(voice: LocalVoice, path: String): Boolean = when (voice) {
        // The espeak data in the archive is unused: the dictionary replaces it.
        LocalVoice.KITTEN_EN -> path in setOf("model.int8.onnx", "voices.bin", "tokens.txt")
        LocalVoice.MELO_ZH -> path == "model.onnx" || path == "lexicon.txt" || path == "tokens.txt" ||
            path.endsWith(".fst") || path.startsWith("dict/")
    }

    /** Downloads [voice] (and its dictionary); [progress] reports 0..1. What arrived of a broken-off download is kept. */
    suspend fun install(voice: LocalVoice, progress: (Double) -> Unit) = downloads.alone("voices/${voice.archive}") {
        withContext(Dispatchers.IO) {
            if (isInstalled(voice)) return@withContext
            val target = directory(voice)
            val folder = ModelFolder.get(context)
            if (folder.restore("voices/${voice.archive}", target)) {
                progress(1.0)
                return@withContext
            }
            downloads.together(voice.displayName) { together ->
                together.clear()
                var before = 0.0
                // The dictionary comes first and waits outside [target], which unpacking empties.
                val lexicon = downloads.staged("lexicon-en-us.txt")
                if (voice == LocalVoice.KITTEN_EN) {
                    before = 0.15
                    val whole = downloads.fetch(LocalVoice.ENGLISH_LEXICON, lexicon, voice.displayName) { p -> progress(p * before) }
                    check(whole.await()) { "The download was damaged. Try again." }
                }
                downloads.fetchAndUnpack(voice.source, target, voice.displayName, { p -> progress(before + p * (1 - before)) }) { input ->
                    TarBz2.unpack(input, target, keep = { wanted(voice, it) })
                }
                if (voice == LocalVoice.KITTEN_EN) {
                    check(lexicon.renameTo(File(target, "lexicon.txt"))) { "Couldn't save the dictionary." }
                    downloads.discard(lexicon)
                }
            }
            File(target, ".complete").writeText(voice.archive)
            folder.saveLater("voices/${voice.archive}", target)
            progress(1.0)
        }
    }
}

/** One loaded local voice. Not thread-safe; callers serialise access. */
class LocalSynthesizer(val voice: LocalVoice, dir: File) {
    private val tts: OfflineTts
    /** Words the voice can say (English only; null = no check needed). */
    val knownWords: Set<String>?

    init {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        fun path(name: String) = File(dir, name).absolutePath
        val config = when (voice) {
            LocalVoice.KITTEN_EN -> OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kitten = OfflineTtsKittenModelConfig(
                        model = path("model.int8.onnx"),
                        voices = path("voices.bin"),
                        tokens = path("tokens.txt"),
                        lexicon = path("lexicon.txt"),
                    ),
                    numThreads = threads,
                ),
                maxNumSentences = 1,
            )
            LocalVoice.MELO_ZH -> OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = path("model.onnx"),
                        lexicon = path("lexicon.txt"),
                        tokens = path("tokens.txt"),
                        dictDir = path("dict"),
                    ),
                    numThreads = threads,
                ),
                // Reads dates, numbers and phone numbers properly.
                ruleFsts = listOf("date.fst", "number.fst", "phone.fst").map(::path).filter { File(it).exists() }.joinToString(","),
                maxNumSentences = 1,
            )
        }
        tts = OfflineTts(config = config)
        knownWords = if (voice == LocalVoice.KITTEN_EN) {
            File(dir, "lexicon.txt").bufferedReader().useLines { SpeechText.dictionaryWords(it) }
        } else {
            null
        }
    }

    /** Speech for [text] (already prepared), or null when it came out empty. */
    fun generate(text: String): GeneratedAudio? =
        tts.generate(text, sid = 0, speed = 1f).takeIf { it.samples.isNotEmpty() && it.sampleRate > 0 }

    fun release() = tts.release()
}

/**
 * Writes [this] as a 16-bit mono WAV, scaled so the loudest sample sits near
 * full scale.
 *
 * MeloTTS comes back quiet. Measured with this model, same config: a sentence
 * peaks at -18.8 dBFS, a two-character word at -25.5, a single hanzi at -32 to
 * -38 — so 没 played as a click ("blep") on the phone speaker while the same
 * clip is perfectly good speech (periodicity 0.8-0.9, low zero-crossing rate).
 * Normalising brings all of them to about -0.5 dBFS. Only ever boosts, and the
 * library's own save() does no scaling at all.
 */
fun GeneratedAudio.saveNormalized(file: File): Boolean = runCatching {
    if (samples.isEmpty() || sampleRate <= 0) return@runCatching false
    var peak = 0f
    for (sample in samples) {
        val level = kotlin.math.abs(sample)
        if (level > peak) peak = level
    }
    // A single hanzi needs about +32 dB; the cap stops a near-silent clip's dither
    // being amplified into noise.
    val gain = if (peak > 1e-4f) (0.95f / peak).coerceAtMost(64f) else 1f
    file.outputStream().buffered().use { out ->
        val dataBytes = samples.size * 2
        val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVE".toByteArray())
        header.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        header.putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
        header.put("data".toByteArray()).putInt(dataBytes)
        out.write(header.array())
        val pcm = java.nio.ByteBuffer.allocate(dataBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) {
            pcm.putShort((sample * gain * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        }
        out.write(pcm.array())
    }
    true
}.getOrDefault(false)
