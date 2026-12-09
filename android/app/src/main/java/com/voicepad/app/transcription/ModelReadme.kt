package com.voicepad.app.transcription

/**
 * The README written into the user's model folder.
 *
 * A folder picked on a phone is awkward to read on that phone, so the names of
 * the files to fetch, and where they come from, live next to the files: open
 * the folder on a computer and everything needed to install a model by hand is
 * there. Written when the folder is chosen and again from Settings. Built from
 * [EngineChoice], so it never lists a model the app doesn't install.
 */
object ModelReadme {
    const val NAME = "README.txt"
    /** The first line, which marks a README as VoicePad's own. */
    const val TITLE = "VoicePad — model folder"

    val TEXT: String get() = buildString {
        appendLine(TITLE)
        appendLine()
        appendLine("This folder holds the speech models VoicePad uses. If the app can't download")
        appendLine("them (no network, or the download site is blocked), install them by hand:")
        appendLine()
        appendLine("1. On a computer that can reach github.com, download the file(s) below.")
        appendLine("2. Copy the .tar.bz2 file(s) into the \"models\" folder inside this folder.")
        appendLine("   Do NOT unzip them.")
        appendLine("3. Open VoicePad and pick the model; it unpacks the file instead of downloading.")
        appendLine()
        appendLine("Speech models (https://github.com/k2-fsa/sherpa-onnx/releases, \"asr-models\"):")
        EngineChoice.entries.filter { it.kind != EngineChoice.Kind.AUTO }.forEach { choice ->
            appendLine()
            appendLine("  models/${choice.archive}${ModelArchivePaths.SUFFIX}")
            appendLine("    ${choice.displayName}, about ${choice.sizeMb} MB: ${choice.languages}")
            appendLine("    ${choice.downloadUrl}")
        }
        appendLine()
        appendLine("Auto models need two of the files above: Parakeet v3 and SenseVoice.")
    }
}
