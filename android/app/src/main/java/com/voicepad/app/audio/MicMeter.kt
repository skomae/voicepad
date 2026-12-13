package com.voicepad.app.audio

import com.voicepad.recorder.AudioRecorder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The maths behind the microphone panel: spectra, loudness weighting, hum
 * and pitch. Pure functions on float samples (full scale = ±1), so they're
 * testable off the device.
 */
object MicMath {
    /** The quietest level shown anywhere; below it is "silence". */
    const val FLOOR_DB = -120f

    fun db(amplitude: Float): Float = if (amplitude <= 0f) FLOOR_DB else max(FLOOR_DB, 20f * log10(amplitude))

    fun powerDb(meanSquare: Double): Float = if (meanSquare <= 0.0) FLOOR_DB else max(FLOOR_DB, (10 * log10(meanSquare)).toFloat())

    /** In-place radix-2 FFT; [re] and [im] have the same power-of-two length. */
    fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        require(n == im.size && n > 0 && n and (n - 1) == 0) { "FFT size must be a power of two" }
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val angle = -2 * PI / len
            val wr = cos(angle).toFloat()
            val wi = sin(angle).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f
                var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k
                    val b = a + len / 2
                    val xr = re[b] * cr - im[b] * ci
                    val xi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - xr
                    im[b] = im[a] - xi
                    re[a] += xr
                    im[a] += xi
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }

    /**
     * Magnitude spectrum in dBFS of the newest [size] samples of [x] (zero-padded
     * when shorter), Hann-windowed and scaled so a full-scale sine reads 0 dBFS.
     * [size] / 2 + 1 bins, bin k at k × sampleRate / size Hz.
     */
    fun spectrumDb(x: FloatArray, size: Int): FloatArray {
        val re = FloatArray(size)
        val im = FloatArray(size)
        val start = max(0, x.size - size)
        var windowSum = 0f
        for (i in 0 until size) {
            val w = (0.5 - 0.5 * cos(2 * PI * i / (size - 1))).toFloat()
            windowSum += w
            val k = start + i
            re[i] = if (k < x.size) x[k] * w else 0f
        }
        fft(re, im)
        return FloatArray(size / 2 + 1) { k ->
            val mag = sqrt(re[k] * re[k] + im[k] * im[k]) * 2f / windowSum
            db(mag)
        }
    }

    /** Lower edges of [count] log-spaced bands from [lowHz] to [highHz] (plus the top edge). */
    fun bandEdges(count: Int, lowHz: Float, highHz: Float): FloatArray =
        FloatArray(count + 1) { i -> (lowHz * (highHz / lowHz).toDouble().pow(i.toDouble() / count)).toFloat() }

    /** The loudest bin in each band between consecutive [edges]; a band narrower than a bin takes the bin under its centre. */
    fun bands(spectrumDb: FloatArray, sampleRate: Int, edges: FloatArray): FloatArray {
        val binHz = sampleRate.toFloat() / ((spectrumDb.size - 1) * 2)
        return FloatArray(edges.size - 1) { b ->
            val lo = (edges[b] / binHz).roundToInt().coerceIn(0, spectrumDb.lastIndex)
            val hi = (edges[b + 1] / binHz).roundToInt().coerceIn(lo, spectrumDb.lastIndex)
            if (hi <= lo) {
                spectrumDb[(((edges[b] + edges[b + 1]) / 2) / binHz).roundToInt().coerceIn(0, spectrumDb.lastIndex)]
            } else {
                var m = FLOOR_DB
                for (k in lo until hi) m = max(m, spectrumDb[k])
                m
            }
        }
    }

    /** The loudest frequency between [lowHz] and [highHz], refined between bins; null in silence. */
    fun dominantHz(spectrumDb: FloatArray, sampleRate: Int, lowHz: Float = 60f, highHz: Float = 4000f, minDb: Float = -70f): Float? {
        val binHz = sampleRate.toFloat() / ((spectrumDb.size - 1) * 2)
        val lo = (lowHz / binHz).toInt().coerceIn(1, spectrumDb.lastIndex - 1)
        val hi = (highHz / binHz).toInt().coerceIn(lo, spectrumDb.lastIndex - 1)
        var best = lo
        for (k in lo..hi) if (spectrumDb[k] > spectrumDb[best]) best = k
        if (spectrumDb[best] < minDb) return null
        // Parabolic interpolation over the peak and its neighbours.
        val a = spectrumDb[best - 1]
        val b = spectrumDb[best]
        val c = spectrumDb[best + 1]
        val d = a - 2 * b + c
        val shift = if (d == 0f) 0f else (0.5f * (a - c) / d).coerceIn(-0.5f, 0.5f)
        return (best + shift) * binHz
    }

    private val NOTES = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")

    /** "A3 +4¢" for 220.5 Hz: the nearest note (A4 = 440 Hz) and how far off it is. */
    fun noteName(hz: Float): String {
        val midi = 69 + 12 * ln(hz / 440.0) / ln(2.0)
        val nearest = midi.roundToInt()
        val cents = ((midi - nearest) * 100).roundToInt()
        val name = NOTES[((nearest % 12) + 12) % 12] + (nearest / 12 - 1)
        return if (cents == 0) name else "$name ${if (cents > 0) "+" else "−"}${abs(cents)}¢"
    }

    /** Mains hum: a 50 or 60 Hz line standing out of its neighbourhood. */
    data class Hum(val hz: Int, val levelDb: Float, val prominenceDb: Float, val harmonics: Int)

    fun hum(spectrumDb: FloatArray, sampleRate: Int): Hum? {
        val binHz = sampleRate.toFloat() / ((spectrumDb.size - 1) * 2)
        fun peakNear(hz: Float): Float {
            val k = (hz / binHz).roundToInt()
            var m = FLOOR_DB
            for (i in k - 1..k + 1) if (i in spectrumDb.indices) m = max(m, spectrumDb[i])
            return m
        }
        fun surroundings(hz: Float): Float {
            val k = (hz / binHz).roundToInt()
            val around = (k - 8..k + 8).filter { it in spectrumDb.indices && abs(it - k) > 2 }.map { spectrumDb[it] }.sorted()
            return if (around.isEmpty()) FLOOR_DB else around[around.size / 2]
        }
        return listOf(50, 60).mapNotNull { f ->
            val level = peakNear(f.toFloat())
            val prominence = level - surroundings(f.toFloat())
            if (prominence < 12f || level < -90f) return@mapNotNull null
            val harmonics = (2..4).count { h -> peakNear(f * h.toFloat()) - surroundings(f * h.toFloat()) >= 8f }
            Hum(f, level, prominence, harmonics)
        }.maxByOrNull { it.prominenceDb }
    }

    /** One second-order filter section, Direct Form I with its own state. */
    class Biquad(
        private val b0: Double, private val b1: Double, private val b2: Double,
        private val a1: Double, private val a2: Double,
    ) {
        private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0
        fun process(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }
    }

    /**
     * ITU-R BS.1770 K-weighting (the "pre-filter" high shelf, then the RLB high
     * pass), designed for [sampleRate] rather than the 48 kHz table.
     */
    fun kWeighting(sampleRate: Int): Pair<Biquad, Biquad> {
        val fs = sampleRate.toDouble()
        // Stage 1: +4 dB high shelf around 1.7 kHz (the head's acoustic effect).
        val shelf = run {
            val a = 10.0.pow(3.99984385397 / 40)
            val w0 = 2 * PI * 1681.9744509555319 / fs
            val alpha = sin(w0) / (2 * 0.7071752369554193)
            val c = cos(w0)
            val sa = 2 * sqrt(a) * alpha
            val a0 = (a + 1) - (a - 1) * c + sa
            Biquad(
                a * ((a + 1) + (a - 1) * c + sa) / a0,
                -2 * a * ((a - 1) + (a + 1) * c) / a0,
                a * ((a + 1) + (a - 1) * c - sa) / a0,
                2 * ((a - 1) - (a + 1) * c) / a0,
                ((a + 1) - (a - 1) * c - sa) / a0,
            )
        }
        // Stage 2: high pass at 38 Hz.
        val highPass = run {
            val w0 = 2 * PI * 38.13547087613982 / fs
            val alpha = sin(w0) / (2 * 0.5003270373253953)
            val c = cos(w0)
            val a0 = 1 + alpha
            Biquad((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0)
        }
        return shelf to highPass
    }

    /** BS.1770 loudness of a K-weighted mean square, in LUFS. */
    fun lufs(kMeanSquare: Double): Float = if (kMeanSquare <= 0.0) FLOOR_DB else max(FLOOR_DB, (-0.691 + 10 * log10(kMeanSquare)).toFloat())
}

/**
 * Running level statistics for the microphone panel, fed the recording's
 * samples as they arrive. Works in 50 ms blocks and keeps the last 30 s.
 */
class MicMeter(private val sampleRate: Int = AudioRecorder.SAMPLE_RATE) {
    data class Reading(
        /** Sample peak over the last 100 ms, dBFS. */
        val peakDb: Float,
        /** RMS over the last 100 ms, dBFS (sine-referenced: full-scale sine RMS reads −3). */
        val rmsDb: Float,
        /** The peak held for 2 s, then falling 20 dB/s, like a hardware meter. */
        val peakHoldDb: Float,
        /** Sample peak over the last second. */
        val peakSecondDb: Float,
        /** The highest sample peak since the meter started. */
        val maxPeakDb: Float,
        /** BS.1770 momentary loudness (400 ms window). */
        val momentaryLufs: Float,
        /** BS.1770 short-term loudness (3 s window). */
        val shortTermLufs: Float,
        /** 10th percentile of block levels over the last 30 s: the room when nobody talks. */
        val noiseFloorDb: Float?,
        /** 95th percentile of block levels: the voice's level. */
        val speechDb: Float?,
        /** Speech level over the noise floor. */
        val snrDb: Float?,
        /** Peak over RMS for the last 400 ms. */
        val crestDb: Float,
        /** Mean sample value over the last second (should be ~0). */
        val dcOffset: Float,
        /** Zero crossings per second, halved: a rough "brightness" figure in Hz. */
        val zeroCrossHz: Float,
        /** Samples at or beyond full scale since the meter started, and in the last second. */
        val clipsTotal: Long,
        val clipsRecent: Int,
        /** Seconds of audio measured. */
        val seconds: Float,
    )

    private val block = sampleRate / 20
    private val history = 600

    private val blockMs = DoubleArray(history)
    private val blockKms = DoubleArray(history)
    private val blockPeak = FloatArray(history)
    private val blockSum = DoubleArray(history)
    private val blockCross = IntArray(history)
    private val blockClips = IntArray(history)
    private var blocks = 0L

    private val pending = FloatArray(block)
    private var pendingCount = 0
    private var acc = 0.0; private var kAcc = 0.0; private var peak = 0f; private var sum = 0.0
    private var crossings = 0; private var clips = 0; private var last = 0f

    private var filters = MicMath.kWeighting(sampleRate)
    private var holdDb = MicMath.FLOOR_DB
    private var holdAge = 0
    private var maxPeak = 0f
    private var clipsTotal = 0L
    private var samples = 0L

    fun reset() {
        blocks = 0; pendingCount = 0; acc = 0.0; kAcc = 0.0; peak = 0f; sum = 0.0
        crossings = 0; clips = 0; last = 0f; holdDb = MicMath.FLOOR_DB; holdAge = 0; maxPeak = 0f
        clipsTotal = 0; samples = 0; filters = MicMath.kWeighting(sampleRate)
    }

    fun feed(x: FloatArray) {
        val (shelf, highPass) = filters
        for (v in x) {
            val k = highPass.process(shelf.process(v.toDouble()))
            acc += v * v
            kAcc += k * k
            sum += v
            val a = abs(v)
            if (a > peak) peak = a
            if (a >= CLIP) clips++
            if ((v >= 0f) != (last >= 0f)) crossings++
            last = v
            if (++pendingCount == block) closeBlock()
        }
        samples += x.size
    }

    private fun closeBlock() {
        val i = (blocks % history).toInt()
        blockMs[i] = acc / block
        blockKms[i] = kAcc / block
        blockPeak[i] = peak
        blockSum[i] = sum
        blockCross[i] = crossings
        blockClips[i] = clips
        blocks++
        if (peak > maxPeak) maxPeak = peak
        clipsTotal += clips
        val peakDb = MicMath.db(peak)
        if (peakDb >= holdDb) {
            holdDb = peakDb
            holdAge = 0
        } else if (++holdAge > HOLD_BLOCKS) {
            holdDb = max(peakDb, holdDb - FALL_DB_PER_BLOCK)
        }
        acc = 0.0; kAcc = 0.0; peak = 0f; sum = 0.0; crossings = 0; clips = 0; pendingCount = 0
    }

    /** Over the newest [n] closed blocks (fewer if there aren't that many yet). */
    private inline fun recent(n: Int, each: (Int) -> Unit) {
        val count = minOf(n.toLong(), blocks, history.toLong()).toInt()
        for (j in 1..count) each(((blocks - j) % history).toInt())
    }

    fun reading(): Reading {
        fun meanSquare(arr: DoubleArray, n: Int): Double {
            var s = 0.0; var c = 0
            recent(n) { s += arr[it]; c++ }
            return if (c == 0) 0.0 else s / c
        }
        fun peakOver(n: Int): Float {
            var m = 0f
            recent(n) { m = max(m, blockPeak[it]) }
            return m
        }
        val rms = MicMath.powerDb(meanSquare(blockMs, 2))
        var dc = 0.0; var dcCount = 0
        recent(20) { dc += blockSum[it]; dcCount += block }
        var cross = 0; var crossBlocks = 0
        recent(2) { cross += blockCross[it]; crossBlocks++ }
        var recentClips = 0
        recent(20) { recentClips += blockClips[it] }

        // Percentiles of the 50 ms block levels: quiet gaps give the floor, speech the top.
        val levels = ArrayList<Float>()
        recent(history) { levels.add(MicMath.powerDb(blockMs[it])) }
        levels.sort()
        val enough = levels.size >= MIN_BLOCKS_FOR_FLOOR
        val floor = if (enough) levels[(levels.size * 0.10).toInt()] else null
        val speech = if (enough) levels[(levels.size * 0.95).toInt().coerceAtMost(levels.lastIndex)] else null

        val crestPeak = MicMath.db(peakOver(8))
        val crestRms = MicMath.powerDb(meanSquare(blockMs, 8))
        return Reading(
            peakDb = MicMath.db(peakOver(2)),
            rmsDb = rms,
            peakHoldDb = holdDb,
            peakSecondDb = MicMath.db(peakOver(20)),
            maxPeakDb = MicMath.db(maxPeak),
            momentaryLufs = MicMath.lufs(meanSquare(blockKms, 8)),
            shortTermLufs = MicMath.lufs(meanSquare(blockKms, 60)),
            noiseFloorDb = floor,
            speechDb = speech,
            snrDb = if (floor != null && speech != null) speech - floor else null,
            crestDb = if (crestRms <= MicMath.FLOOR_DB) 0f else crestPeak - crestRms,
            dcOffset = if (dcCount == 0) 0f else (dc / dcCount).toFloat(),
            zeroCrossHz = if (crossBlocks == 0) 0f else cross / (crossBlocks * block.toFloat() / sampleRate) / 2f,
            clipsTotal = clipsTotal,
            clipsRecent = recentClips,
            seconds = samples.toFloat() / sampleRate,
        )
    }

    companion object {
        /** A sample this close to full scale has almost certainly been clipped. */
        const val CLIP = 0.999f
        private const val HOLD_BLOCKS = 40
        private const val FALL_DB_PER_BLOCK = 1f
        /** 3 s of blocks before the floor and speech percentiles mean anything. */
        private const val MIN_BLOCKS_FOR_FLOOR = 60
    }
}
