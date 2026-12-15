package com.voicepad.app.llm

/**
 * Whether the chosen model may run on the phone's Hexagon NPU, and why not when it may not.
 *
 * Two separate questions, kept apart so each can be read and tested on its own: the model's
 * capability is on [LlmChoice.runsOnNpu] (measured, per model), the phone's is asked here.
 * Fail-closed like the final pass's gate: anything that is not a yes — a model nobody measured,
 * an untested chip, a probe that failed, a setting the user turned off, a slot still in use —
 * is the CPU. The NPU has never been seen to return an error instead of closing the app, so
 * there is no "try it and see" here.
 */
object LlmNpu {

    /** What the phone can do, as far as this decision is concerned. */
    data class Phone(
        /**
         * The chip gate ([com.voicepad.app.transcription.NpuGate]) passed: a tested chip with a
         * matching HTP generation. Null when the check itself couldn't be made — also a no.
         */
        val npuSupported: Boolean? = null,
        /** The user hasn't turned the NPU off after the app closed while using it. */
        val allowed: Boolean = true,
        /** [com.voicepad.app.NpuSession] looked free a moment ago. Advisory: taking it decides. */
        val free: Boolean = true,
    )

    /** Why the model is where it is. Logged as it is: a fallback with no reason is a mystery. */
    enum class Why {
        NPU,

        /** Nobody has measured this model on the HTP, or it was measured and drifts. */
        NOT_MEASURED,

        /** The user answered a crash prompt with "use the CPU instead". */
        TURNED_OFF,

        /** This phone's chip is not on the tested list, or its NPU generation isn't known. */
        UNTESTED_PHONE,

        /** Another NPU model holds the slot right now. */
        BUSY,
    }

    data class Plan(val onNpu: Boolean, val why: Why)

    /** The order is the gate's: model, then the user's answer, then the phone, then the room. */
    fun plan(choice: LlmChoice, phone: Phone): Plan = when {
        !choice.runsOnNpu -> Plan(onNpu = false, why = Why.NOT_MEASURED)
        !phone.allowed -> Plan(onNpu = false, why = Why.TURNED_OFF)
        phone.npuSupported != true -> Plan(onNpu = false, why = Why.UNTESTED_PHONE)
        !phone.free -> Plan(onNpu = false, why = Why.BUSY)
        else -> Plan(onNpu = true, why = Why.NPU)
    }

    /** What was asked and what was decided, for the log. */
    fun describe(choice: LlmChoice, phone: Phone, plan: Plan): String =
        "${choice.shortName} on ${if (plan.onNpu) "the NPU" else "the CPU"} (${plan.why}" +
            ", chip gate ${phone.npuSupported?.let { if (it) "passed" else "failed" } ?: "unknown"}" +
            ", allowed ${phone.allowed}, free ${phone.free})"
}
