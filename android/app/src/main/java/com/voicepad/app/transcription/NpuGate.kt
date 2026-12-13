package com.voicepad.app.transcription

import android.content.Context
import com.voicepad.app.CrashGuard
import com.voicepad.app.DebugLog
import com.voicepad.engine.Npu

/** Whether this phone's NPU can run the final pass; [Npu] has the rules. */
object NpuGate {
    @Volatile private var supported: Boolean? = null

    fun isSupported(context: Context): Boolean = supported ?: check(context).also { supported = it }

    private fun check(context: Context): Boolean {
        val chip = Npu.chip
        // Checked first, so no other phone even loads the NPU library.
        if (!Npu.allowsChip(chip)) return false
        // Shouldn't be able to crash, but this runs at every start: if it ever did, the
        // app would otherwise never open again.
        val arch = runCatching { CrashGuard.during(CrashGuard.Risky.NPU_ASR) { Npu.arch(context) } }.getOrElse { e ->
            DebugLog.w("NpuGate", "couldn't ask about the NPU", e)
            -1
        }
        return Npu.allows(chip, arch).also { DebugLog.i("NpuGate", "chip $chip, NPU v$arch: ${if (it) "supported" else "not supported"}") }
    }
}
