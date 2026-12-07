package com.voicepad.app.transcription

/**
 * Where a model archive lives in the user's model folder, by name.
 *
 * Every speech model and voice is installed from a sherpa-onnx `.tar.bz2`
 * release asset named after its archive (`sherpa-onnx-…-int8`). The folder
 * mirrors the app's files directory: an unpacked model is
 * `models/<archive>/` with a `.complete` marker, and a release asset copied
 * in by hand is `models/<archive>.tar.bz2` beside it. Voices work the same
 * way under `voices/`.
 *
 * Pure string work, so the mapping can be tested without Android.
 */
object ModelArchivePaths {
    const val MODELS = "models"
    const val VOICES = "voices"
    const val SUFFIX = ".tar.bz2"

    /** `models/<archive>`: the unpacked model, as the app keeps it. */
    fun directory(top: String, archive: String): String = "$top/$archive"

    /** `models/<archive>.tar.bz2`: a release asset copied into the folder by hand. */
    fun rawArchive(top: String, archive: String): String = directory(top, archive) + SUFFIX

    /** True when [name] is a bare release-asset file name (`x.tar.bz2`), not a path. */
    fun isRawArchive(name: String): Boolean =
        name.endsWith(SUFFIX) && name.length > SUFFIX.length && '/' !in name

    /** The archive name of a raw file name (`x.tar.bz2` -> `x`), or null when it isn't one. */
    fun archiveOf(fileName: String): String? =
        if (isRawArchive(fileName)) fileName.removeSuffix(SUFFIX) else null
}
