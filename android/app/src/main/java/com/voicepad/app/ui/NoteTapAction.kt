package com.voicepad.app.ui

/**
 * What a single tap on a note bubble does. Every long-press menu action is
 * available, plus [NOTHING]. An action that doesn't apply to the tapped note
 * (e.g. [TYPE] with no keyboard connected) does nothing.
 */
enum class NoteTapAction(val label: String) {
    EDIT("Edit"),
    COPY("Copy"),
    TYPE("Type on paired device"),
    COPY_TRANSLATION("Copy translation"),
    TRANSLATE("Translate to English"),
    WORD_BREAKDOWN("Word breakdown"),
    PIN("Pin / unpin"),
    HISTORY("Revision history"),
    PLAY("Play / stop recording"),
    SHARE("Share recording"),
    RETRANSCRIBE("Re-transcribe"),
    ARCHIVE("Archive / unarchive"),
    DELETE("Delete (asks first)"),
    NOTHING("Nothing"),
}

/**
 * What a swipe to the left on a note bubble does. A swipe to the right always
 * pins or unpins; this is the other direction, picked in Settings.
 */
enum class SwipeLeftAction(val label: String) {
    ARCHIVE("Archive"),
    DELETE("Delete"),
    EDIT("Edit"),
}
