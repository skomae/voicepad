package com.voicepad.app.data

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class RevisionSource(val label: String) {
    TRANSCRIPTION("Transcribed"),
    EDIT("Edited"),
    RESTORE("Restored"),
    RETRANSCRIPTION("Re-transcribed"),
}

/**
 * Where a note's audio is in the transcription pipeline. Saved with the note
 * so that a crash, a failed model or a killed app never loses track of a
 * recording that still needs text.
 */
@Serializable
enum class TranscriptionStatus {
    /** Microphone is (or was, if the app died) writing this note's audio. */
    RECORDING,
    /** Audio is saved and waiting for a model. */
    PENDING,
    /** A model is working on it right now. */
    IN_PROGRESS,
    /** The current text came from a successful model run (or the user). */
    DONE,
    /** The last attempt failed; the audio is kept for a retry. */
    FAILED,
}

/** One saved version of a note's text. */
@Serializable
data class Revision(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val source: RevisionSource,
    /** Model that produced the text, when it came from a model. */
    val engine: String? = null,
    /** Spoken language the model reported (e.g. "zh"), if any. */
    val language: String? = null,
)

@Serializable
enum class TranslationStatus { PENDING, DONE, FAILED, NOT_NEEDED }

/** The on-device LLM's rewrite of one revision of a note (from "type as keyboard"). */
@Serializable
data class NoteRewrite(
    /** The revision this was made from; a newer revision makes it stale. */
    val revisionId: String,
    val text: String,
    /** Prompt that produced it, for the label (e.g. "Clean up"). */
    val prompt: String? = null,
)

/** English translation (and romanisation) of one revision of a note. */
@Serializable
data class NoteTranslation(
    /** The revision this was made from; a newer revision makes it stale. */
    val revisionId: String,
    val status: TranslationStatus,
    /** Detected language code, e.g. "zh", "fr", "es". */
    val language: String? = null,
    /** The text of the translation, in [target]. (Named for the English case it began as.) */
    val english: String? = null,
    /** Pinyin for Mandarin, Latin letters for other non-Latin scripts. */
    val romanization: String? = null,
    val attempts: Int = 0,
    val error: String? = null,
    /**
     * ISO code this was translated into. "en" for the automatic translation to
     * English; anything else only when the user picked a language by hand, which
     * also keeps automatic translation from overwriting it.
     */
    val target: String = "en",
)

/** A recording plus the full history of its transcript. */
@Serializable
data class Note(
    val id: String = UUID.randomUUID().toString(),
    val createdAt: Long = System.currentTimeMillis(),
    val durationSeconds: Double = 0.0,
    /** File name inside the recordings directory. */
    val audioFileName: String? = null,
    /** Oldest first; the last element is the current text. */
    val revisions: List<Revision> = emptyList(),
    val status: TranscriptionStatus = TranscriptionStatus.DONE,
    /** Model attempts so far; limits automatic retries of a note that keeps failing. */
    val attempts: Int = 0,
    val lastError: String? = null,
    /** Text recovered so far while recording, kept if the final pass fails. */
    val partialText: String? = null,
    val pinned: Boolean = false,
    /** When it was pinned; pinned notes are listed most recently pinned first. */
    val pinnedAt: Long? = null,
    /** Your own name for the note, shown as its title on the pinned screen. */
    val title: String? = null,
    /** Collections the note belongs to on the pinned screen ("Work", "Groceries"). */
    val collections: List<String> = emptyList(),
    /** Place in your own order of pinned notes (lower first); null until you reorder. */
    val pinOrder: Long? = null,
    val translation: NoteTranslation? = null,
    /** Recorded with room or loudspeaker tuning: its audio is normalised before transcription. */
    val backgroundVoices: Boolean = false,
    /** Moved out of the main list, with its audio compressed (see AudioArchive). */
    val archived: Boolean = false,
    val archivedAt: Long? = null,
    /** The LLM rewrite of the current text (from "type as keyboard"), when there is one. */
    val rewrite: NoteRewrite? = null,
    /** To-dos, reminders and events the on-device model found (pinned notes,
     *  or any note with the scan-all-notes setting on). */
    val extraction: NoteExtraction? = null,
    /** Set when this note was made by "Merge with previous note": the two notes it came from, for undo. */
    val merge: NoteMergeRecord? = null,
) {
    val currentText: String get() = revisions.lastOrNull()?.text ?: ""

    /** The rewrite, if it matches the current text. */
    val currentRewrite: NoteRewrite?
        get() = rewrite?.takeIf { it.revisionId == revisions.lastOrNull()?.id }

    /** The translation, if it matches the current text. */
    val currentTranslation: NoteTranslation?
        get() = translation?.takeIf { it.revisionId == revisions.lastOrNull()?.id }

    /**
     * True when the current text has no finished translation yet. Stops
     * retrying a failing translation after [maxAttempts].
     */
    fun needsTranslation(maxAttempts: Int): Boolean {
        val current = revisions.lastOrNull() ?: return false
        if (current.text.isBlank()) return false
        val t = translation
        return t == null || t.revisionId != current.id ||
            (t.status == TranslationStatus.PENDING) ||
            (t.status == TranslationStatus.FAILED && t.attempts < maxAttempts)
    }

    /** What the model found, if it was read from the current text. */
    val currentExtraction: NoteExtraction?
        get() = extraction?.takeIf { it.revisionId == revisions.lastOrNull()?.id }

    /**
     * True when this note's current text hasn't been read for tasks yet. Pinned
     * notes are read by default; with [includeUnpinned] (the "scan all notes"
     * setting), unpinned notes count too. Stops retrying a note the model keeps
     * failing on after [maxAttempts].
     */
    fun needsExtraction(maxAttempts: Int, includeUnpinned: Boolean = false): Boolean {
        if (archived || status != TranscriptionStatus.DONE) return false
        if (!pinned && !includeUnpinned) return false
        val current = revisions.lastOrNull() ?: return false
        if (current.text.isBlank()) return false
        val e = extraction
        // PENDING too: a run the app died during never finished.
        return e == null || e.revisionId != current.id || e.status == ExtractionStatus.PENDING ||
            (e.status == ExtractionStatus.FAILED && e.attempts < maxAttempts)
    }

    /** True when this note's audio still needs a successful model run. */
    val needsTranscription: Boolean
        get() = status == TranscriptionStatus.PENDING || status == TranscriptionStatus.FAILED
}
