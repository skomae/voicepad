package com.voicepad.app.audio

/**
 * Hears a hummed agreement — "mm-hmm", "mmm", "uh-huh" — in 16 kHz mono PCM.
 *
 * Deliberately cheap: no FFT, no model, no network. Per 20 ms frame it computes
 * only energy and zero crossings, so the microphone can stay open while the
 * screen is black without touching the battery.
 *
 * The shape came from measurements of real recordings, not from a guess. A hum
 * is *one utterance*: 150–1500 ms of voiced sound, sometimes split by a shallow
 * dip between "mm" and "hmm" that never reaches silence. So humps closer than
 * [Config.gapMs] belong to the same event, and a single hump counts — requiring
 * two humps, as an earlier version did, meant only exaggerated hums were heard.
 *
 * What keeps ordinary sound out is not loudness but *isolation and pitch*: the
 * event must follow a quarter second of quiet, clear the tracked room level, and
 * be low-frequency — a hum sits at zero-crossing rates of 0.02–0.04, speech near
 * 0.10, noise near 0.5.
 */
class HumDetector(
    private val sampleRate: Int = 16_000,
    private val config: Config = Config(),
) {

    data class Config(
        /** Weight of each new unvoiced frame in the tracked room level. */
        val roomAlpha: Float = 0.03f,
        /** How far above the room a frame must be to count as sound at all. */
        val activeOverRoom: Float = 4.0f,
        /** A frame is voiced below this zero-crossing rate, so speech is excluded. */
        val voicedZeroCrossing: Float = 0.09f,
        /** Quiet this long before an event, or it is just noise continuing. */
        val quietBeforeMs: Int = 250,
        /** Humps closer together than this are the two halves of one hum. */
        val gapMs: Int = 300,
        val minEventMs: Int = 150,
        val maxEventMs: Int = 1_000,
        /** Mean zero crossing of the whole event: hums are low, words are not. */
        val meanZeroCrossing: Float = 0.075f,
        /** The event's peak must clear the room by this factor (+12 dB). */
        val peakOverRoom: Float = 16.0f,
    )

    private val frameMs = 20
    private val frameSize = sampleRate / 1000 * frameMs

    private var room = 1e-4f
    private var clock = 0

    private var eventStart = -1
    private var lastActive = -1
    private var peak = 0f
    private var crossings = 0.0f
    private var voicedFrames = 0

    private var quietSince = 0
    private var pending = false

    /** Feed one frame; true when a complete hum has just landed. */
    fun feed(samples: ShortArray, length: Int = samples.size): Boolean {
        if (length <= 0) return false
        var energy = 0.0
        var zeroCrossings = 0
        var previous = samples[0]
        for (index in 0 until length) {
            val value = samples[index].toDouble() / Short.MAX_VALUE
            energy += value * value
            if (index > 0 && (value >= 0) != (previous >= 0)) zeroCrossings++
            previous = samples[index]
        }
        val power = (energy / length).toFloat()
        val zcr = zeroCrossings.toFloat() / length
        val active = power > room * config.activeOverRoom && zcr < config.voicedZeroCrossing

        if (active) {
            if (eventStart < 0) {
                eventStart = clock
                peak = power
                crossings = 0f
                voicedFrames = 0
            }
            lastActive = clock
            if (power > peak) peak = power
            crossings += zcr
            voicedFrames++
        } else {
            // Only unvoiced sound sets the room, so a long hum can't raise its
            // own threshold out of reach.
            room = room * (1f - config.roomAlpha) + power * config.roomAlpha
            if (room < 1e-7f) room = 1e-7f
            if (eventStart >= 0 && clock - lastActive > config.gapMs) closeEvent()
        }

        clock += frameMs
        val fire = pending
        pending = false
        return fire
    }

    private fun closeEvent() {
        val end = lastActive + frameMs
        val duration = end - eventStart
        val meanZcr = if (voicedFrames > 0) crossings / voicedFrames else 1f
        val loudEnough = peak > room * config.peakOverRoom
        val isolated = eventStart - quietSince >= config.quietBeforeMs
        if (
            duration in config.minEventMs..config.maxEventMs &&
            meanZcr <= config.meanZeroCrossing &&
            loudEnough &&
            isolated
        ) {
            pending = true
        }
        quietSince = end
        eventStart = -1
        peak = 0f
        crossings = 0f
        voicedFrames = 0
    }

    /** Drop any half-heard hum, e.g. after acting on one. */
    fun reset() {
        eventStart = -1
        lastActive = -1
        peak = 0f
        crossings = 0f
        voicedFrames = 0
        pending = false
    }

    /** Samples per frame, so a caller can size its read buffer. */
    fun frameSamples(): Int = frameSize
}
