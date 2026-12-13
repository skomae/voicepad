package com.voicepad.app.data

import kotlinx.serialization.Serializable

/**
 * How a note was made by joining two notes, kept so the merge can be undone.
 * The two notes are saved as they were; the joined recording is split back at
 * [splitAtSample] to give each its audio again.
 */
@Serializable
data class NoteMergeRecord(
    /** The revision the merge wrote; once the note has a newer one, undo is gone. */
    val revisionId: String,
    /** The joined recording the merge wrote (null: the audio was taken over, not joined). */
    val audioFileName: String? = null,
    /** Where the second note's audio starts in [audioFileName], in samples. */
    val splitAtSample: Int? = null,
    val first: Note,
    val second: Note,
)

/**
 * Joins a note onto the one before it ("Merge with previous note"), for when
 * auto-split cut one thought in two. Pure Kotlin so the rules can be
 * unit-tested; the audio itself is joined by the caller.
 *
 * Kept free of Android and app state so it can move into voicepad-core
 * unchanged if the other apps want the same feature.
 */
object NoteMerge {
    /**
     * The note shown just above [id] in the main list: the newest earlier note
     * that isn't archived. Null when there is none.
     */
    fun previousOf(notes: List<Note>, id: String, skip: Set<String> = emptySet()): Note? {
        val note = notes.firstOrNull { it.id == id } ?: return null
        if (note.archived) return null
        val index = notes.indexOf(note)
        return notes.withIndex()
            .filter { (i, n) ->
                n.id != id && n.id !in skip && !n.archived &&
                    (n.createdAt < note.createdAt || (n.createdAt == note.createdAt && i < index))
            }
            .maxWithOrNull(compareBy({ it.value.createdAt }, { it.index }))
            ?.value
    }

    /** Why these two can't be merged right now, or null when they can. */
    fun blocker(first: Note, second: Note): String? = when {
        first.archived || second.archived -> "Archived notes can't be merged."
        listOf(first, second).any {
            it.status == TranscriptionStatus.RECORDING || it.status == TranscriptionStatus.IN_PROGRESS
        } -> "Wait until both notes have their text."
        listOf(first, second).any { it.needsTranscription } -> "Wait until both notes are transcribed (or retry the failed one)."
        else -> null
    }

    /**
     * Joins two texts the way one dictation would read: a space between words,
     * nothing between Chinese or Japanese characters.
     */
    fun joinText(first: String, second: String): String {
        val a = first.trim()
        val b = second.trim()
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        val glue = if (isCjk(a.last()) || isCjk(b.first())) "" else " "
        return a + glue + b
    }

    /**
     * The note that replaces [first] and [second]: [first]'s place, id and
     * history, with the joined text as a new revision. A translation both
     * already had is joined too, so nothing needs translating again offline.
     *
     * @param audioFileName the joined recording, or whichever note's audio is
     *   kept when only one had any.
     * @param splitAtSample where [second]'s audio starts in a joined recording.
     */
    fun merged(
        first: Note,
        second: Note,
        audioFileName: String?,
        joinedAudio: Boolean,
        splitAtSample: Int?,
        now: Long = System.currentTimeMillis(),
    ): Note {
        val text = joinText(first.currentText, second.currentText)
        val firstRev = first.revisions.lastOrNull()
        val secondRev = second.revisions.lastOrNull()
        val revision = Revision(
            text = text,
            timestamp = now,
            // A merge is the user's own change to the text: like an edit, it
            // stays current if a late transcription arrives.
            source = RevisionSource.EDIT,
            language = firstRev?.language?.takeIf { it == secondRev?.language },
        )
        return first.copy(
            durationSeconds = first.durationSeconds + second.durationSeconds,
            audioFileName = audioFileName,
            revisions = first.revisions + revision,
            status = TranscriptionStatus.DONE,
            attempts = 0,
            lastError = null,
            partialText = null,
            pinned = first.pinned || second.pinned,
            pinnedAt = first.pinnedAt ?: second.pinnedAt,
            title = first.title ?: second.title,
            collections = (first.collections + second.collections).distinct(),
            pinOrder = first.pinOrder ?: second.pinOrder,
            translation = joinedTranslation(first, second, revision.id),
            backgroundVoices = first.backgroundVoices || second.backgroundVoices,
            rewrite = null,
            extraction = null,
            merge = NoteMergeRecord(
                revisionId = revision.id,
                audioFileName = audioFileName.takeIf { joinedAudio },
                splitAtSample = splitAtSample.takeIf { joinedAudio },
                first = first,
                second = second,
            ),
        )
    }

    /**
     * True while the merge can still be undone: nothing has changed the text
     * or the joined recording since (an edit, a re-transcription, archiving
     * or compressing all end it).
     */
    fun canUndo(note: Note): Boolean {
        val m = note.merge ?: return false
        return !note.archived &&
            note.revisions.lastOrNull()?.id == m.revisionId &&
            // The joined recording is still there to split, or the audio is gone altogether.
            (m.audioFileName == null || note.audioFileName == null || note.audioFileName == m.audioFileName)
    }

    /**
     * The two notes exactly as they were before the merge. Audio file names
     * are the caller's to fill in when the recording is split back.
     */
    fun undone(note: Note): Pair<Note, Note> {
        val m = requireNotNull(note.merge)
        return m.first to m.second
    }

    private fun joinedTranslation(first: Note, second: Note, revisionId: String): NoteTranslation? {
        val a = first.currentTranslation ?: return null
        val b = second.currentTranslation ?: return null
        if (a.target != b.target) return null
        val done = setOf(TranslationStatus.DONE, TranslationStatus.NOT_NEEDED)
        if (a.status !in done || b.status !in done) return null
        if (a.status == TranslationStatus.NOT_NEEDED && b.status == TranslationStatus.NOT_NEEDED) {
            return NoteTranslation(revisionId, TranslationStatus.NOT_NEEDED, a.language ?: b.language, target = a.target)
        }
        // A part that needed no translation was already in the target language: its words are its translation.
        fun english(t: NoteTranslation, n: Note) =
            if (t.status == TranslationStatus.NOT_NEEDED) n.currentText else t.english
        val ea = english(a, first) ?: return null
        val eb = english(b, second) ?: return null
        val foreign = listOf(a, b).firstOrNull { it.status == TranslationStatus.DONE }
        return NoteTranslation(
            revisionId = revisionId,
            status = TranslationStatus.DONE,
            language = foreign?.language,
            english = joinText(ea, eb),
            romanization = listOfNotNull(a.romanization, b.romanization).joinToString(" ").ifBlank { null },
            target = a.target,
        )
    }

    private fun isCjk(c: Char): Boolean {
        val block = Character.UnicodeBlock.of(c) ?: return false
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
            block == Character.UnicodeBlock.HIRAGANA ||
            block == Character.UnicodeBlock.KATAKANA ||
            block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
    }
}
