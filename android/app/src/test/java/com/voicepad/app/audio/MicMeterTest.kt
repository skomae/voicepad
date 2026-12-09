package com.voicepad.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class MicMeterTest {
    private val rate = 16_000

    private fun sine(hz: Double, amplitude: Double, seconds: Double) =
        FloatArray((rate * seconds).toInt()) { (amplitude * sin(2 * PI * hz * it / rate)).toFloat() }

    @Test
    fun `a full-scale sine reads 0 dBFS in the spectrum at its frequency`() {
        val spectrum = MicMath.spectrumDb(sine(1000.0, 1.0, 0.5), 4096)
        val binHz = rate / 4096f
        val k = (1000 / binHz).toInt()
        val peak = (k - 1..k + 1).maxOf { spectrum[it] }
        assertEquals(0f, peak, 1.5f) // Hann scalloping is at most ~1.4 dB
        assertEquals(1000f, MicMath.dominantHz(spectrum, rate)!!, 3f)
    }

    @Test
    fun `peak and rms of a half-scale sine`() {
        val m = MicMeter(rate)
        m.feed(sine(440.0, 0.5, 1.0))
        val r = m.reading()
        assertEquals(-6.02f, r.peakDb, 0.1f)
        assertEquals(-9.03f, r.rmsDb, 0.1f)
        assertEquals(3.01f, r.crestDb, 0.2f)
        assertEquals(0, r.clipsRecent)
    }

    @Test
    fun `k-weighted loudness of a 1 kHz sine at -20 dBFS is about -20 LUFS`() {
        // BS.1770's reference: a 0 dBFS 1 kHz sine in one channel is −3.01 LUFS.
        val m = MicMeter(rate)
        m.feed(sine(1000.0, 0.1, 4.0))
        assertEquals(-23.0f, m.reading().shortTermLufs, 0.6f)
    }

    @Test
    fun `clipping is counted`() {
        val m = MicMeter(rate)
        m.feed(FloatArray(rate) { if (it % 100 == 0) 1f else 0.1f })
        val r = m.reading()
        assertEquals(160L, r.clipsTotal)
        assertEquals(0f, r.maxPeakDb, 0.01f)
    }

    @Test
    fun `noise floor and snr come from quiet gaps and speech`() {
        val m = MicMeter(rate)
        repeat(5) {
            m.feed(sine(300.0, 0.001, 1.0)) // −63 dBFS RMS of room
            m.feed(sine(300.0, 0.3, 1.0)) // −13.5 dBFS RMS of voice
        }
        val r = m.reading()
        assertEquals(-63f, r.noiseFloorDb!!, 1f)
        assertEquals(-13.5f, r.speechDb!!, 1f)
        assertEquals(49.5f, r.snrDb!!, 1.5f)
    }

    @Test
    fun `no floor before three seconds`() {
        val m = MicMeter(rate)
        m.feed(sine(300.0, 0.1, 1.0))
        assertNull(m.reading().noiseFloorDb)
    }

    @Test
    fun `mains hum stands out of the spectrum`() {
        val x = sine(60.0, 0.01, 1.0)
        val h = sine(120.0, 0.005, 1.0)
        val noise = java.util.Random(1)
        val mixed = FloatArray(x.size) { x[it] + h[it] + (noise.nextGaussian() * 0.0005).toFloat() }
        val hum = MicMath.hum(MicMath.spectrumDb(mixed, 8192), rate)
        assertNotNull(hum)
        assertEquals(60, hum!!.hz)
        assertTrue(hum.harmonics >= 1)
        val quiet = FloatArray(rate) { (noise.nextGaussian() * 0.0005).toFloat() }
        assertNull(MicMath.hum(MicMath.spectrumDb(quiet, 8192), rate))
    }

    @Test
    fun `note names`() {
        assertEquals("A4", MicMath.noteName(440f))
        assertEquals("A3", MicMath.noteName(220f))
        assertEquals("C4 −1¢", MicMath.noteName(261.47f))
    }
}
