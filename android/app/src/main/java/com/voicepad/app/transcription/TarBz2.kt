package com.voicepad.app.transcription

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.InputStream

/**
 * Unpacks a sherpa-onnx `.tar.bz2` release asset.
 *
 * One wrapper for all three ways an archive arrives — a download, the copy
 * bundled in the APK, and a raw file side-loaded into the user's model folder
 * — so they keep the same files and take the same paths.
 *
 * Entries are named relative to the archive's single top folder
 * (`sherpa-onnx-…/tokens.txt` -> `tokens.txt`), and only paths [keep]
 * accepts are written. Reads one file at a time: a 600 MB model never sits in
 * memory.
 */
internal object TarBz2 {
    /**
     * [flatten] writes every kept file straight into [target] by its bare name,
     * as speech models have always been kept, so loaders find `tokens.txt` there.
     */
    suspend fun unpack(input: InputStream, target: File, keep: (String) -> Boolean, flatten: Boolean = false) {
        TarArchiveInputStream(BZip2CompressorInputStream(input.buffered(1 shl 16))).use { tar ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = tar.nextEntry ?: break
                if (entry.isDirectory) continue
                val path = entry.name.substringAfter('/')
                // Only names below the top folder; never a path that climbs out of [target].
                if (path.isEmpty() || path.startsWith('/') || path.split('/').any { it == ".." }) continue
                // Flattened, [keep] judges the bare file name, as speech models always have
                // (exact names like "vocab.json" must match wherever the archive nests them).
                val name = if (flatten) path.substringAfterLast('/') else path
                if (!keep(name)) continue
                val out = File(target, name)
                out.parentFile?.mkdirs()
                out.outputStream().use { tar.copyTo(it, 1 shl 16) }
            }
        }
    }
}
