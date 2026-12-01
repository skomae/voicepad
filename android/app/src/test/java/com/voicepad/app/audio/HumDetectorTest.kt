package com.voicepad.app.audio

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * The shapes here follow measurements from real "mm-hmm" recordings: 150–1500 ms
 * of low-frequency voiced sound, sometimes split by a shallow dip that never
 * reaches silence, always preceded by quiet.
 */
class HumDetectorTest {

    private val rate = 16_000
    private val frame = 320

    /** A voiced hum at [hz] for [ms], at [level] of full scale. */
    private fun hum(hz: Double, ms: Int, level: Double = 0.3): ShortArray {
        val count = rate * ms / 1000
        return ShortArray(count) { index ->
            (sin(2 * PI * hz * index / rate) * level * Short.MAX_VALUE).toInt().toShort()
        }
    }

    private fun silence(ms: Int, level: Double = 0.0004): ShortArray {
        val count = rate * ms / 1000
        return ShortArray(count) { index ->
            (sin(2 * PI * 90.0 * index / rate) * level * Short.MAX_VALUE).toInt().toShort()
        }
    }

    private fun noise(ms: Int, level: Double = 0.3): ShortArray {
        val random = java.util.Random(7)
        return ShortArray(rate * ms / 1000) { _ ->
            ((random.nextDouble() * 2 - 1) * level * Short.MAX_VALUE).toInt().toShort()
        }
    }

    private fun run(detector: HumDetector, samples: ShortArray): Int {
        var hits = 0
        var index = 0
        while (index + frame <= samples.size) {
            val chunk = samples.copyOfRange(index, index + frame)
            if (detector.feed(chunk)) hits++
            index += frame
        }
        return hits
    }

    @Test
    fun oneHumIsAPageTurn() {
        // Measured from a real recording: 500 ms of hum at about 180 Hz.
        val detector = HumDetector(rate)
        assertEquals(1, run(detector, silence(400) + hum(180.0, 500) + silence(500)))
    }

    @Test
    fun twoHumpsWithAShallowDipAreOneHum() {
        val detector = HumDetector(rate)
        val signal = silence(400) +
            hum(180.0, 240, 0.30) +
            hum(180.0, 80, 0.10) +
            hum(180.0, 220, 0.28) +
            silence(500)
        assertEquals(1, run(detector, signal))
    }

    @Test
    fun twoSeparateHumsAreTwoPageTurns() {
        val detector = HumDetector(rate)
        val signal = silence(400) + hum(180.0, 300) + silence(600) + hum(190.0, 300) + silence(400)
        assertEquals(2, run(detector, signal))
    }

    @Test
    fun speechLikeNoiseIsNotAHum() {
        val detector = HumDetector(rate)
        val signal = silence(300) + noise(400) + silence(200) + noise(400) + silence(400)
        assertEquals(0, run(detector, signal))
    }

    @Test
    fun aLongVoicedStretchIsNotAHum() {
        // 1.4 s at the samples' level means someone is talking, not agreeing.
        val detector = HumDetector(rate)
        assertEquals(0, run(detector, silence(300) + hum(170.0, 1_400) + silence(400)))
    }

    @Test
    fun aHardOnsetWithNoQuietBeforeItIsNotAHum() {
        // Continuous sound right up to the hum: it is part of that sound.
        val detector = HumDetector(rate)
        assertEquals(0, run(detector, hum(180.0, 300) + silence(500)))
    }

    @Test
    fun aHumBuriedInTheRoomLevelIsNotAHum() {
        val detector = HumDetector(rate)
        // Barely above the floor: quiet-room tape hiss rather than a voice.
        assertEquals(0, run(detector, silence(400) + hum(180.0, 400, 0.0008) + silence(400)))
    }

    @Test
    fun aRepeatedHumFiresOncePerHum() {
        val detector = HumDetector(rate)
        val signal = silence(400) +
            hum(180.0, 300) + silence(700) +
            hum(180.0, 300) + silence(700) +
            hum(180.0, 300) + silence(500)
        assertEquals(3, run(detector, signal))
    }
}
