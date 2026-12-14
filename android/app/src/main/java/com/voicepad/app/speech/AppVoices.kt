package com.voicepad.app.speech

import android.content.Context
import com.voicepad.app.CrashGuard
import com.voicepad.speechoutput.Audio
import com.voicepad.speechoutput.LocalVoiceEngine
import com.voicepad.speechoutput.Messages
import com.voicepad.speechoutput.Voices

/**
 * VoicePad's local voices and downloads behind the shared speech-output library
 * (`com.voicepad.speechoutput`).
 */
class AppVoices(context: Context) : Voices<LocalVoice> {
    private val files = LocalVoiceFiles(context)

    override val all: List<LocalVoice> = LocalVoice.entries

    /**
     * VoicePad is voice-centered: it returns the voice for the language even when it isn't
     * installed yet, so the library starts the background download and the phone's voice speaks
     * meanwhile. Languages with no local voice stay null (the phone speaks them).
     */
    override fun forLanguage(language: String): LocalVoice? = LocalVoice.forLanguage(language)

    override fun isInstalled(voice: LocalVoice): Boolean = files.isInstalled(voice)

    override suspend fun engine(voice: LocalVoice): LocalVoiceEngine = object : LocalVoiceEngine {
        private val synth = CrashGuard.during(CrashGuard.Risky.LOCAL_VOICE) {
            LocalSynthesizer(voice, files.directory(voice))
        }

        override fun prepare(text: String): String =
            if (voice == LocalVoice.KITTEN_EN) SpeechText.spellNumbers(text) else text

        override fun unknownWords(text: String): List<String> =
            synth.knownWords?.let { SpeechText.unknownWords(text, it) }.orEmpty()

        override suspend fun synthesize(text: String): Audio? =
            CrashGuard.during(CrashGuard.Risky.LOCAL_VOICE) { synth.generate(text) }
                ?.let { Audio(it.samples, it.sampleRate) }

        override fun release() = synth.release()
    }

    override suspend fun install(voice: LocalVoice, report: (progress: Double, source: String?) -> Unit) {
        files.install(voice, progress = { report(it, null) })
    }

    // discard is left as the default no-op: VoicePad's downloader resumes a partial download,
    // so a failed install must keep what already arrived.
}

/** VoicePad's wording for the shared player. */
object AppMessages : Messages {
    /**
     * Shown when a line can't be spoken because the phone ships no text-to-speech engine.
     * [declinedVoice] is the bundled voice that was asked first, if any: it explains why an
     * app that talks perfectly well needs the phone's engine at all.
     */
    override fun noSystemVoice(language: String, declinedVoice: String?): String =
        if (declinedVoice != null) {
            "This phone has no text-to-speech engine, and $declinedVoice doesn't know a word in this line."
        } else {
            "This phone has no text-to-speech engine, and VoicePad's own voices only cover English and Mandarin — not “$language”."
        }

    /**
     * Said when the bundled voice spoke the line minus words it has no pronunciation for — on
     * a phone with no engine to hand those words to, that's the closest thing to a full
     * sentence, but the gap shouldn't pass silently.
     */
    override fun omittedWords(words: List<String>): String {
        val quoted = words.joinToString(", ") { "“$it”" }
        val pronoun = if (words.size == 1) "that word" else "those words"
        return "Kitten has no pronunciation for $quoted, so it left $pronoun out."
    }
}
