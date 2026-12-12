package com.voicepad.app.transcription

import android.content.Context
import android.os.Build
import com.voicepad.app.CrashGuard
import com.voicepad.app.DebugLog
import com.voicepad.app.llm.LlamaEngine

/**
 * Whether this phone's NPU can run the final pass.
 *
 * Deliberately narrow: the Hexagon backend closes the app instead of falling back
 * when anything is wrong, so both the chip and its NPU generation must be ones this
 * was run on. Widen [CHIPS] only after testing on that chip, and [ARCH] only
 * together with shipping that generation's `libggml-htp-vNN.so`.
 */
object NpuGate {
    /** The NPU generation whose kernel is in assets/hexagon. */
    const val ARCH = 81

    /** Snapdragon 8 Elite Gen 5, tested on the OPPO Find N6. */
    val CHIPS = setOf("SM8850")

    /** The chip itself, from names like "SM8850" and "SM8850-AC". */
    fun allowsChip(socModel: String?): Boolean =
        socModel.orEmpty().trim().uppercase().substringBefore('-') in CHIPS

    fun allows(socModel: String?, arch: Int): Boolean = allowsChip(socModel) && arch == ARCH

    @Volatile private var supported: Boolean? = null

    fun isSupported(context: Context): Boolean = supported ?: check(context).also { supported = it }

    private fun check(context: Context): Boolean {
        val chip = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else null
        // Checked first, so no other phone even loads the NPU library.
        if (!allowsChip(chip)) return false
        val dir = context.applicationInfo.nativeLibraryDir
        val arch = runCatching {
            LlamaEngine.loadNative(dir)
            // Shouldn't be able to crash (it opens nothing on the NPU), but this runs at every
            // start: if it ever did, the app would otherwise never open again.
            CrashGuard.during(CrashGuard.Risky.NPU_ASR) { NpuAsrJni.dspArch(dir) }
        }.getOrElse { e ->
            DebugLog.w("NpuGate", "couldn't ask about the NPU", e)
            -1
        }
        return allows(chip, arch).also { DebugLog.i("NpuGate", "chip $chip, NPU v$arch: ${if (it) "supported" else "not supported"}") }
    }
}
