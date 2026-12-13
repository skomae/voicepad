package com.voicepad.app.ui

import android.graphics.Bitmap
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.MediaRecorder
import android.media.MicrophoneInfo
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.voicepad.app.RecordingController
import com.voicepad.app.audio.MicMath
import com.voicepad.app.audio.MicMeter
import com.voicepad.recorder.AudioRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private const val RATE = AudioRecorder.SAMPLE_RATE
private const val FFT = 2048
private const val BANDS = 72
private const val BAND_LOW = 40f
private const val BAND_HIGH = 8000f
private const val WATERFALL_COLUMNS = 180
private const val SCOPE_SAMPLES = 640 // 40 ms
private const val ENVELOPE_SECONDS = 3
private const val ENVELOPE_COLUMNS = 240

/**
 * Reads the recording as it grows and keeps the meters fed. One per view;
 * a new recording (the position going backwards) starts the meters afresh.
 */
private class MicFeed(private val controller: RecordingController) {
    val meter = MicMeter()
    var channelMeters: List<MicMeter> = emptyList()
    private var last = -1

    /** Feeds what arrived since the last call; false when there's no audio at all yet. */
    fun poll(): Boolean {
        val end = controller.micSampleCount
        val channels = controller.micChannelCount
        if (last < 0 || end < last || channelMeters.size != (if (channels > 1) channels else 0)) {
            clear(channels)
            // First look at a recording (or a new one, or another channel count): start
            // with the last 10 s so the noise floor shows at once.
            last = max(0, end - RATE * 10)
        }
        if (end > last) {
            meter.feed(controller.micAudio(last, end))
            channelMeters.forEachIndexed { c, m -> m.feed(controller.micChannelAudio(c, last, end)) }
            last = end
        }
        return end > 0
    }

    /**
     * The reset button: drop every measurement and count from the current sample on, so
     * nothing recorded before the reset (max peak, clips, the held peak, the floor and
     * voice levels) comes back. The 10 s back-fill is for a first look, not a reset.
     */
    fun resetToNow() {
        clear(controller.micChannelCount)
        last = controller.micSampleCount
    }

    private fun clear(channels: Int) {
        meter.reset()
        channelMeters = if (channels > 1) List(channels) { MicMeter() } else emptyList()
    }
}

// region Summary card

/** The microphone's levels at a glance: a fixed-size card, refreshed once a second. */
@Composable
internal fun MicLevelsCard(controller: RecordingController, state: RecordingController.UiState) {
    var open by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf<MicMeter.Reading?>(null) }
    val live = state.isRecording && !state.micPaused
    LaunchedEffect(open, live) {
        // The full screen measures for itself.
        if (open || !live) return@LaunchedEffect
        val feed = MicFeed(controller)
        while (true) {
            withContext(Dispatchers.Default) { if (feed.poll()) reading = feed.meter.reading() }
            delay(1000)
        }
    }
    val r = reading.takeIf { live }
    Surface(
        onClick = { open = true },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().height(132.dp),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Microphone levels", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(
                    "Tap for the full view ›",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tile("Peak, 1 s", r?.let { dbfs(it.peakSecondDb) } ?: "—", Modifier.weight(1f))
                Tile("Loudness", r?.let { lufsText(it.shortTermLufs) } ?: "—", Modifier.weight(1f))
                Tile("Noise floor", r?.noiseFloorDb?.let(::dbfs) ?: "—", Modifier.weight(1f))
                Tile("Voice over noise", r?.snrDb?.let { "%.0f dB".format(Locale.US, it) } ?: "—", Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            // Always drawn so the card never changes size; empty while the mic is off.
            Box(Modifier.fillMaxWidth().height(10.dp)) {
                LevelBar(r, Modifier.fillMaxSize(), showScale = false)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                when {
                    !state.isRecording -> "The meters run while recording."
                    state.micPaused -> "Mic off."
                    // Silence here is the other app's doing, not the room's: say so.
                    state.micBusyReason != null -> state.micBusyReason.orEmpty()
                    r == null -> "Listening…"
                    else -> verdict(r).first
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (state.micBusyReason != null) AMBER else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (open) MicLevelsScreen(controller, state) { open = false }
}

// endregion

// region Full screen

/** Everything a sound engineer would want to see while VoicePad listens. */
private class Frame(
    val reading: MicMeter.Reading,
    val channels: List<MicMeter.Reading>,
    val correlation: Float?,
    val bands: FloatArray,
    val bandHold: FloatArray,
    val dominantHz: Float?,
    val centroidHz: Float?,
    val scope: FloatArray,
    val envelopeMin: FloatArray,
    val envelopeMax: FloatArray,
    val waterfall: IntArray,
    val hum: MicMath.Hum?,
)

@Composable
private fun MicLevelsScreen(controller: RecordingController, state: RecordingController.UiState, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF0B0D10), contentColor = Color(0xFFE6E8EB)) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, end = 16.dp, top = 4.dp)) {
                    IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close") }
                    Text("Microphone levels", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    LiveBadge(state)
                }
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    MicLevels(controller, state)
                }
            }
        }
    }
}

@Composable
private fun LiveBadge(state: RecordingController.UiState) {
    val (text, color) = when {
        state.isRecording && state.micBusyReason != null -> "MIC BUSY" to Color(0xFFFFB300)
        state.isRecording && !state.micPaused -> "● LIVE  16 kHz" to Color(0xFFFF5252)
        state.micPaused -> "MIC OFF" to Color(0xFFFFB300)
        else -> "IDLE" to Color(0xFF8A9099)
    }
    Text(text, color = color, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun MicLevels(controller: RecordingController, state: RecordingController.UiState) {
    val live = state.isRecording && !state.micPaused
    var frame by remember { mutableStateOf<Frame?>(null) }
    var details by remember { mutableStateOf<AudioRecorder.CaptureDetails?>(null) }
    val feed = remember { MicFeed(controller) }
    val bitmap = remember { Bitmap.createBitmap(WATERFALL_COLUMNS, BANDS, Bitmap.Config.ARGB_8888) }
    var resets by remember { mutableStateOf(0) }

    LaunchedEffect(live, resets) {
        val edges = MicMath.bandEdges(BANDS, BAND_LOW, BAND_HIGH)
        val hold = FloatArray(BANDS) { MicMath.FLOOR_DB }
        val pixels = IntArray(WATERFALL_COLUMNS * BANDS) { COLD }
        var hum: MicMath.Hum? = null
        var tick = 0
        while (true) {
            details = controller.micDetails()
            if (!live) {
                delay(500)
                continue
            }
            val next = withContext(Dispatchers.Default) {
                if (!feed.poll()) return@withContext null
                val end = controller.micSampleCount
                val window = controller.micAudio(max(0, end - FFT), end)
                val spectrum = MicMath.spectrumDb(window, FFT)
                val bands = MicMath.bands(spectrum, RATE, edges)
                for (b in bands.indices) hold[b] = if (bands[b] >= hold[b]) bands[b] else max(bands[b], hold[b] - 0.6f)
                // A finer look for hum once a second: 8192 points resolve 2 Hz.
                if (tick % 30 == 0) {
                    hum = MicMath.hum(MicMath.spectrumDb(controller.micAudio(max(0, end - 8192), end), 8192), RATE)
                }
                // Waterfall: shift every row left by one column and paint the newest on the right.
                for (row in 0 until BANDS) {
                    val base = row * WATERFALL_COLUMNS
                    System.arraycopy(pixels, base + 1, pixels, base, WATERFALL_COLUMNS - 1)
                    pixels[base + WATERFALL_COLUMNS - 1] = heat(bands[BANDS - 1 - row])
                }
                // Scope: trigger on a rising zero crossing so a steady tone stands still.
                val scopeSource = controller.micAudio(max(0, end - SCOPE_SAMPLES * 2), end)
                var trigger = 0
                for (i in 1 until max(1, scopeSource.size - SCOPE_SAMPLES)) {
                    if (scopeSource[i - 1] < 0f && scopeSource[i] >= 0f) { trigger = i; break }
                }
                val scope = scopeSource.copyOfRange(trigger, min(scopeSource.size, trigger + SCOPE_SAMPLES))
                val longer = controller.micAudio(max(0, end - RATE * ENVELOPE_SECONDS), end)
                val per = max(1, longer.size / ENVELOPE_COLUMNS)
                val columns = longer.size / per
                val lo = FloatArray(columns)
                val hi = FloatArray(columns)
                for (c in 0 until columns) {
                    var a = 0f; var z = 0f
                    for (i in c * per until (c + 1) * per) { a = min(a, longer[i]); z = max(z, longer[i]) }
                    lo[c] = a; hi[c] = z
                }
                val correlation = if (controller.micChannelCount >= 2) {
                    val l = controller.micChannelAudio(0, max(0, end - RATE / 10), end)
                    val r = controller.micChannelAudio(1, max(0, end - RATE / 10), end)
                    correlation(l, r)
                } else null
                tick++
                Frame(
                    reading = feed.meter.reading(),
                    channels = feed.channelMeters.map { it.reading() },
                    correlation = correlation,
                    bands = bands,
                    bandHold = hold.copyOf(),
                    dominantHz = MicMath.dominantHz(spectrum, RATE),
                    centroidHz = centroid(spectrum),
                    scope = scope,
                    envelopeMin = lo,
                    envelopeMax = hi,
                    waterfall = pixels.copyOf(),
                    hum = hum,
                )
            }
            if (next != null) {
                bitmap.setPixels(next.waterfall, 0, WATERFALL_COLUMNS, 0, 0, WATERFALL_COLUMNS, BANDS)
                frame = next
            }
            delay(33)
        }
    }

    val f = frame.takeIf { live }
    if (!state.isRecording) {
        Surface(color = PANEL, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("The microphone is closed. Everything here is measured from the recording itself.", modifier = Modifier.weight(1f), color = DIM)
                Spacer(Modifier.width(8.dp))
                Button(onClick = controller::start) { Text("Record") }
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    // ---- Readouts ----
    val r = f?.reading
    Section("Levels") {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigReadout("PEAK", r?.let { dbNum(it.peakDb) }, "dBFS", r?.let { levelColor(it.peakDb) }, Modifier.weight(1f))
            BigReadout("RMS", r?.let { dbNum(it.rmsDb) }, "dBFS", null, Modifier.weight(1f))
            BigReadout("MOMENTARY", r?.let { dbNum(it.momentaryLufs) }, "LUFS", null, Modifier.weight(1f))
            BigReadout("SHORT-TERM", r?.let { dbNum(it.shortTermLufs) }, "LUFS", null, Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))
        LevelBar(r, Modifier.fillMaxWidth().height(44.dp), showScale = true)
        f?.channels?.takeIf { it.isNotEmpty() }?.let { channels ->
            Spacer(Modifier.height(10.dp))
            channels.forEachIndexed { c, reading ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                    Mono(channelName(c, channels.size), Modifier.width(36.dp), color = DIM)
                    LevelBar(reading, Modifier.weight(1f).height(12.dp), showScale = false)
                    Mono(dbNum(reading.rmsDb), Modifier.width(56.dp).padding(start = 8.dp))
                }
            }
            f.correlation?.let {
                Mono("Phase correlation (ch 1/2, 100 ms): ${"%+.2f".format(Locale.US, it)}" +
                    when {
                        it < -0.3f -> "  ⚠ out of phase"
                        it > 0.9f -> "  (near mono)"
                        else -> ""
                    }, color = DIM, modifier = Modifier.padding(top = 4.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Peak is the loudest sample; RMS is the average energy over 100 ms (a full-scale sine reads −3). " +
                "LUFS is loudness as people hear it (ITU-R BS.1770 K-weighting, 400 ms and 3 s windows). " +
                "The white tick is the peak, held 2 s then falling 20 dB/s; the dashed lines mark the noise floor and your voice.",
            style = MaterialTheme.typography.bodySmall,
            color = DIM,
        )
    }

    // ---- Signal health ----
    Section("Signal health") {
        // Why the meters look dead: another app has the microphone (a call, a recorder).
        state.micBusyReason?.let { reason ->
            Text(reason, color = AMBER, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
        }
        val v = r?.let(::verdict)
        if (v != null) Text(v.first, color = v.second, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(6.dp))
        Grid(
            listOf(
                "Noise floor" to (r?.noiseFloorDb?.let(::dbfs) ?: "—"),
                "Voice level" to (r?.speechDb?.let(::dbfs) ?: "—"),
                "Voice over noise" to (r?.snrDb?.let { "%.1f dB".format(Locale.US, it) } ?: "—"),
                "Headroom" to (r?.let { "%.1f dB".format(Locale.US, -it.maxPeakDb) } ?: "—"),
                "Max peak" to (r?.let { dbfs(it.maxPeakDb) } ?: "—"),
                "Clipped samples" to (r?.let { "${it.clipsTotal} (${it.clipsRecent} in last 1 s)" } ?: "—"),
                "Crest factor" to (r?.let { "%.1f dB".format(Locale.US, it.crestDb) } ?: "—"),
                "DC offset" to (r?.let { "%+.5f (%s)".format(Locale.US, it.dcOffset, dbfs(MicMath.db(abs(it.dcOffset)))) } ?: "—"),
                "Zero-crossing rate" to (r?.let { "%.0f Hz".format(Locale.US, it.zeroCrossHz) } ?: "—"),
                "Mains hum" to (f?.hum?.let { "${it.hz} Hz at ${dbfs(it.levelDb)}, +%.0f dB, %d harmonic%s".format(Locale.US, it.prominenceDb, it.harmonics, if (it.harmonics == 1) "" else "s") } ?: if (f != null) "none detected" else "—"),
                "Measured" to (r?.let { "%.1f s".format(Locale.US, it.seconds) } ?: "—"),
            ) + splRow(r, details),
        )
        TextButton(onClick = { feed.resetToNow(); resets++ }) { Text("Reset max, clips and floor") }
        Text(
            "The floor is the 10th percentile and the voice the 95th of 50 ms levels over the last 30 s, so talk for a " +
                "while and pause for a while. Speech recognition is happiest with a voice around −30 to −12 dBFS RMS, " +
                "at least 20 dB over the floor, and no clipping.",
            style = MaterialTheme.typography.bodySmall,
            color = DIM,
        )
    }

    // ---- Spectrum ----
    Section("Spectrum") {
        Spectrum(f, Modifier.fillMaxWidth().height(180.dp))
        Spacer(Modifier.height(6.dp))
        Mono(
            buildString {
                append("Dominant: ")
                append(f?.dominantHz?.let { "%.1f Hz  %s".format(Locale.US, it, MicMath.noteName(it)) } ?: "—")
                append("    Centroid: ")
                append(f?.centroidHz?.let { "%.0f Hz".format(Locale.US, it) } ?: "—")
            },
            color = DIM,
        )
        Text(
            "$FFT-point FFT, Hann window (${"%.1f".format(Locale.US, RATE.toFloat() / FFT)} Hz bins, " +
                "${FFT * 1000 / RATE} ms), shown in $BANDS log-spaced bands from ${BAND_LOW.toInt()} Hz to Nyquist (8 kHz). " +
                "Bars are now, the line is a falling peak hold; the shaded strip is the telephone voice band (300–3400 Hz). " +
                "Nothing above 8 kHz exists here: VoicePad records at 16 kHz, what the speech models expect.",
            style = MaterialTheme.typography.bodySmall,
            color = DIM,
            modifier = Modifier.padding(top = 4.dp),
        )
    }

    Section("Spectrogram") {
        Waterfall(bitmap, f != null, Modifier.fillMaxWidth().height(160.dp))
        Text(
            "The last ~6 s, newest on the right, low frequencies at the bottom. Colour runs from −100 dBFS (black) to −20 dBFS (white). " +
                "Voices show as stacked harmonics; hum as a steady line at the bottom; fans and traffic as haze.",
            style = MaterialTheme.typography.bodySmall,
            color = DIM,
            modifier = Modifier.padding(top = 6.dp),
        )
    }

    Section("Oscilloscope") {
        Scope(f, Modifier.fillMaxWidth().height(120.dp))
        Spacer(Modifier.height(8.dp))
        Envelope(f, Modifier.fillMaxWidth().height(70.dp))
        Text(
            "Top: 40 ms of the raw waveform, triggered on a rising zero crossing, ±1.0 full scale. " +
                "Bottom: the last $ENVELOPE_SECONDS s as a min/max envelope.",
            style = MaterialTheme.typography.bodySmall,
            color = DIM,
            modifier = Modifier.padding(top = 6.dp),
        )
    }

    // ---- Chain ----
    Section("Signal chain") {
        Chain(details, state)
    }
}

// endregion

// region Drawing

private val PANEL = Color(0xFF151920)
private val GRID = Color(0xFF262C35)
private val DIM = Color(0xFF8A9099)
private val GREEN = Color(0xFF4CD964)
private val AMBER = Color(0xFFFFC107)
private val RED = Color(0xFFFF453A)
private val CYAN = Color(0xFF4FC3F7)
private val COLD = Color(0xFF05060A).toArgb()

private const val METER_MIN = -60f

private fun meterX(db: Float, width: Float) = ((db - METER_MIN) / -METER_MIN).coerceIn(0f, 1f) * width

private fun levelColor(db: Float) = when {
    db > -3f -> RED
    db > -12f -> AMBER
    else -> GREEN
}

/** RMS bar over a dimmer peak bar, with the held peak, floor and voice marked; dBFS scale −60…0. */
@Composable
private fun LevelBar(r: MicMeter.Reading?, modifier: Modifier, showScale: Boolean) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    Canvas(modifier) {
        val barH = if (showScale) size.height - 16.dp.toPx() else size.height
        val radius = CornerRadius(min(barH, 6.dp.toPx()) / 2)
        drawRoundRect(track.copy(alpha = 0.5f), size = Size(size.width, barH), cornerRadius = radius)
        // Zones: green to −12, amber to −3, red above, faint behind the bars.
        listOf(METER_MIN to -12f to GREEN, -12f to -3f to AMBER, -3f to 0f to RED).forEach { (range, color) ->
            val x0 = meterX(range.first, size.width)
            drawRect(color.copy(alpha = 0.10f), Offset(x0, 0f), Size(meterX(range.second, size.width) - x0, barH))
        }
        if (r != null) {
            drawGradientBar(r.peakDb, barH, 0.35f)
            drawGradientBar(r.rmsDb, barH, 1f)
            val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
            r.noiseFloorDb?.let {
                val x = meterX(it, size.width)
                drawLine(CYAN, Offset(x, 0f), Offset(x, barH), 1.5.dp.toPx(), pathEffect = dash)
            }
            r.speechDb?.let {
                val x = meterX(it, size.width)
                drawLine(Color.White.copy(alpha = 0.7f), Offset(x, 0f), Offset(x, barH), 1.5.dp.toPx(), pathEffect = dash)
            }
            val hx = meterX(r.peakHoldDb, size.width)
            drawLine(if (r.peakHoldDb > -1f) RED else Color.White, Offset(hx, 0f), Offset(hx, barH), 2.dp.toPx())
        }
        if (showScale) {
            val paint = android.graphics.Paint().apply {
                color = DIM.toArgb()
                textSize = 10.dp.toPx()
                isAntiAlias = true
                textAlign = android.graphics.Paint.Align.CENTER
                typeface = android.graphics.Typeface.MONOSPACE
            }
            listOf(-60, -48, -36, -24, -18, -12, -6, -3, 0).forEach { db ->
                val x = meterX(db.toFloat(), size.width)
                drawLine(DIM, Offset(x, barH), Offset(x, barH + 3.dp.toPx()), 1f)
                paint.textAlign = when (db) {
                    -60 -> android.graphics.Paint.Align.LEFT
                    0 -> android.graphics.Paint.Align.RIGHT
                    else -> android.graphics.Paint.Align.CENTER
                }
                drawContext.canvas.nativeCanvas.drawText("$db", x, size.height - 1.dp.toPx(), paint)
            }
        }
    }
}

private fun DrawScope.drawGradientBar(db: Float, height: Float, alpha: Float) {
    val end = meterX(db, size.width)
    if (end <= 0f) return
    // Painted in zone colours, so a hot signal turns the top of the bar amber then red.
    val stops = listOf(METER_MIN to -12f to GREEN, -12f to -3f to AMBER, -3f to 0f to RED)
    stops.forEach { (range, color) ->
        val x0 = meterX(range.first, size.width)
        val x1 = min(end, meterX(range.second, size.width))
        if (x1 > x0) drawRect(color.copy(alpha = alpha), Offset(x0, height * 0.15f), Size(x1 - x0, height * 0.7f))
    }
}

@Composable
private fun Spectrum(f: Frame?, modifier: Modifier) {
    Canvas(modifier.background()) {
        val top = -10f
        val bottom = -110f
        fun y(db: Float) = ((top - db) / (top - bottom)).coerceIn(0f, 1f) * size.height
        fun x(hz: Float) = (log10(hz / BAND_LOW) / log10(BAND_HIGH / BAND_LOW)) * size.width
        // The telephone voice band.
        drawRect(CYAN.copy(alpha = 0.06f), Offset(x(300f), 0f), Size(x(3400f) - x(300f), size.height))
        val paint = android.graphics.Paint().apply {
            color = DIM.toArgb(); textSize = 9.dp.toPx(); isAntiAlias = true; typeface = android.graphics.Typeface.MONOSPACE
        }
        for (db in -100..-20 step 20) {
            drawLine(GRID, Offset(0f, y(db.toFloat())), Offset(size.width, y(db.toFloat())), 1f)
            drawContext.canvas.nativeCanvas.drawText("$db", 2.dp.toPx(), y(db.toFloat()) - 2.dp.toPx(), paint)
        }
        listOf(50f to "50", 100f to "100", 200f to "200", 500f to "500", 1000f to "1k", 2000f to "2k", 4000f to "4k").forEach { (hz, label) ->
            drawLine(GRID, Offset(x(hz), 0f), Offset(x(hz), size.height), 1f)
            drawContext.canvas.nativeCanvas.drawText(label, x(hz) + 2.dp.toPx(), size.height - 2.dp.toPx(), paint)
        }
        if (f == null) return@Canvas
        val w = size.width / BANDS
        for (b in 0 until BANDS) {
            val v = f.bands[b]
            val t = ((v - bottom) / (top - bottom)).coerceIn(0f, 1f)
            val color = lerp(Color(0xFF2E7D32), Color(0xFFB2FF59), t)
            drawRect(color, Offset(b * w + 1f, y(v)), Size(w - 2f, size.height - y(v)))
        }
        val hold = Path()
        for (b in 0 until BANDS) {
            val px = b * w + w / 2
            if (b == 0) hold.moveTo(px, y(f.bandHold[b])) else hold.lineTo(px, y(f.bandHold[b]))
        }
        drawPath(hold, Color.White.copy(alpha = 0.8f), style = Stroke(1.2.dp.toPx()))
        f.dominantHz?.let {
            val px = x(it)
            drawLine(AMBER, Offset(px, 0f), Offset(px, size.height), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 3f)))
        }
    }
}

@Composable
private fun Waterfall(bitmap: Bitmap, live: Boolean, modifier: Modifier) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Canvas(modifier.background()) {
        if (!live) return@Canvas
        drawImage(
            image,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(WATERFALL_COLUMNS, BANDS),
            dstSize = IntSize(size.width.toInt(), size.height.toInt()),
            filterQuality = FilterQuality.Low,
        )
    }
}

@Composable
private fun Scope(f: Frame?, modifier: Modifier) {
    Canvas(modifier.background()) {
        val mid = size.height / 2
        drawLine(GRID, Offset(0f, mid), Offset(size.width, mid), 1f)
        for (q in listOf(0.25f, 0.75f)) drawLine(GRID, Offset(0f, size.height * q), Offset(size.width, size.height * q), 1f)
        for (i in 1 until 4) drawLine(GRID, Offset(size.width * i / 4, 0f), Offset(size.width * i / 4, size.height), 1f)
        val s = f?.scope ?: return@Canvas
        if (s.isEmpty()) return@Canvas
        // Auto-gain the trace so quiet speech is still visible, and say by how much.
        val peak = s.maxOf { abs(it) }.coerceAtLeast(1e-4f)
        val gain = (0.9f / peak).coerceIn(1f, 64f)
        val path = Path()
        s.forEachIndexed { i, v ->
            val px = i * size.width / (SCOPE_SAMPLES - 1)
            val py = mid - (v * gain).coerceIn(-1f, 1f) * mid
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        drawPath(path, GREEN, style = Stroke(1.5.dp.toPx()))
        val paint = android.graphics.Paint().apply {
            color = DIM.toArgb(); textSize = 10.dp.toPx(); isAntiAlias = true; typeface = android.graphics.Typeface.MONOSPACE
        }
        drawContext.canvas.nativeCanvas.drawText("×%.0f  (+%.0f dB)".format(Locale.US, gain, 20 * log10(gain)), 4.dp.toPx(), 12.dp.toPx(), paint)
        drawContext.canvas.nativeCanvas.drawText("10 ms/div", size.width - 64.dp.toPx(), 12.dp.toPx(), paint)
    }
}

@Composable
private fun Envelope(f: Frame?, modifier: Modifier) {
    Canvas(modifier.background()) {
        val mid = size.height / 2
        drawLine(GRID, Offset(0f, mid), Offset(size.width, mid), 1f)
        val lo = f?.envelopeMin ?: return@Canvas
        val hi = f.envelopeMax
        val w = size.width / max(1, lo.size)
        for (i in lo.indices) {
            val peak = max(abs(lo[i]), abs(hi[i]))
            val color = if (peak >= MicMeter.CLIP) RED else lerp(Color(0xFF1E88E5), CYAN, peak.coerceIn(0f, 1f))
            drawLine(color, Offset(i * w, mid - hi[i] * mid), Offset(i * w, mid - lo[i] * mid), max(1f, w))
        }
    }
}

private fun Modifier.background(): Modifier =
    drawBehind { drawRoundRect(PANEL, cornerRadius = CornerRadius(10.dp.toPx())) }

// endregion

// region Text parts

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(Modifier.padding(bottom = 22.dp)) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = DIM, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun BigReadout(label: String, value: String?, unit: String, color: Color?, modifier: Modifier) {
    Surface(color = PANEL, shape = RoundedCornerShape(10.dp), modifier = modifier) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = DIM, fontFamily = FontFamily.Monospace, maxLines = 1)
            Text(
                value ?: "—",
                style = MaterialTheme.typography.headlineSmall,
                fontFamily = FontFamily.Monospace,
                color = color ?: Color.Unspecified,
                maxLines = 1,
            )
            Text(unit, style = MaterialTheme.typography.labelSmall, color = DIM, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun Mono(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = color, modifier = modifier)
}

@Composable
private fun Grid(rows: List<Pair<String, String>>) {
    Column {
        rows.forEach { (k, v) ->
            Row(Modifier.padding(vertical = 2.dp)) {
                Text(k, style = MaterialTheme.typography.bodySmall, color = DIM, modifier = Modifier.width(150.dp))
                Mono(v, Modifier.weight(1f))
            }
        }
    }
}

/** Every step between the air and the model, as the phone reports it. */
@Composable
private fun Chain(d: AudioRecorder.CaptureDetails?, state: RecordingController.UiState) {
    if (d == null) {
        Text("Nothing is open right now; start recording to see the chain.", color = DIM, style = MaterialTheme.typography.bodySmall)
        return
    }
    val ms = d.bufferFrames * 1000f / d.sampleRate
    Stage("1 · Microphone", buildList {
        add("Device" to (d.device?.let { "${typeName(it.type)} · ${it.productName}" } ?: "system default"))
        d.device?.let { dev ->
            add("Device id" to "#${dev.id}" + (if (Build.VERSION.SDK_INT >= 28 && dev.address.isNotBlank()) " · ${dev.address}" else ""))
            add("Native rates" to (dev.sampleRates.takeIf { it.isNotEmpty() }?.joinToString(", ") { "${it / 1000.0} k" } ?: "any"))
            add("Native channels" to (dev.channelCounts.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "any"))
            add("Encodings" to (dev.encodings.takeIf { it.isNotEmpty() }?.joinToString(", ") { encodingName(it) } ?: "any"))
        }
        if (state.activeInputName != null) add("Routed to" to state.activeInputName)
    })
    if (Build.VERSION.SDK_INT >= 28 && d.microphones.isNotEmpty()) {
        d.microphones.forEachIndexed { i, m -> Stage("   Capsule ${i + 1}", micRows(m)) }
    }
    Stage("2 · Android's processing", listOf(
        "Audio source" to sourceName(d.source),
        "What it does" to sourceMeaning(d.source),
        "Noise suppressor" to when (d.noiseSuppressorOn) {
            null -> if (NoiseSuppressor.isAvailable()) "not attached (phone has one)" else "none on this phone"
            true -> "attached, ON"
            false -> "attached, OFF (room capture)"
        },
        "Auto gain (AGC)" to if (AutomaticGainControl.isAvailable()) "available, not requested" else "none on this phone",
        "Echo canceller" to if (AcousticEchoCanceler.isAvailable()) "available, not requested" else "none on this phone",
        "Tuning" to state.captureTuning.label,
    ))
    Stage("3 · Stream into VoicePad", listOf(
        "Format" to "32-bit float PCM, ${d.sampleRate} Hz, ${d.channels} ch",
        "AudioRecord buffer" to "${d.bufferFrames} frames (%.0f ms)".format(Locale.US, ms),
        "Read block" to "${d.readBlockFrames} frames (${d.readBlockFrames * 1000 / d.sampleRate} ms)",
        "Session" to "#${d.sessionId}",
        "Channel mix" to if (d.channels > 1) "average of ${d.channels} channels → mono" else "mono, as captured",
    ))
    Stage("4 · Out", listOf(
        "To disk" to "WAV, 16-bit PCM, mono, 16 kHz (32 kB/s, ≈115 MB/h), hard-clipped at ±1.0",
        "To the model" to "float mono 16 kHz → ${state.activeEngine.shortName}",
    ))
}

@Composable
private fun Stage(title: String, rows: List<Pair<String, String>>) {
    Text(title, style = MaterialTheme.typography.labelLarge, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
    Grid(rows)
}

private fun micRows(m: MicrophoneInfo): List<Pair<String, String>> {
    if (Build.VERSION.SDK_INT < 28) return emptyList()
    val unknown = MicrophoneInfo.SENSITIVITY_UNKNOWN
    val splUnknown = MicrophoneInfo.SPL_UNKNOWN
    return buildList {
        add("Description" to m.description.ifBlank { "—" })
        add("Location" to when (m.location) {
            MicrophoneInfo.LOCATION_MAINBODY -> "main body"
            MicrophoneInfo.LOCATION_MAINBODY_MOVABLE -> "main body, movable part"
            MicrophoneInfo.LOCATION_PERIPHERAL -> "peripheral"
            else -> "unknown"
        } + " · group ${m.group}, index ${m.indexInTheGroup}")
        add("Pattern" to when (m.directionality) {
            MicrophoneInfo.DIRECTIONALITY_OMNI -> "omnidirectional"
            MicrophoneInfo.DIRECTIONALITY_BI_DIRECTIONAL -> "figure-8"
            MicrophoneInfo.DIRECTIONALITY_CARDIOID -> "cardioid"
            MicrophoneInfo.DIRECTIONALITY_HYPER_CARDIOID -> "hypercardioid"
            MicrophoneInfo.DIRECTIONALITY_SUPER_CARDIOID -> "supercardioid"
            else -> "unknown"
        })
        add("Sensitivity" to if (m.sensitivity == unknown) "not reported" else "%.1f dBFS @ 94 dB SPL".format(Locale.US, m.sensitivity))
        add("SPL range" to listOf(m.minSpl, m.maxSpl).joinToString(" – ") { if (it == splUnknown) "?" else "%.0f".format(Locale.US, it) } + " dB SPL")
        val response = m.frequencyResponse
        if (response.isNotEmpty()) {
            add("Frequency response" to "%.0f Hz – %.0f Hz, %d points, %+.1f…%+.1f dB".format(
                Locale.US, response.first().first, response.last().first, response.size,
                response.minOf { it.second }, response.maxOf { it.second },
            ))
        }
        val p = m.position
        if (p != MicrophoneInfo.POSITION_UNKNOWN) add("Position" to "x %.3f  y %.3f  z %.3f m".format(Locale.US, p.x, p.y, p.z))
        val o = m.orientation
        if (o != MicrophoneInfo.ORIENTATION_UNKNOWN) add("Facing" to "%.2f, %.2f, %.2f".format(Locale.US, o.x, o.y, o.z))
        if (m.channelMapping.isNotEmpty()) add("Channels" to m.channelMapping.joinToString { "${it.first}→${if (it.second == MicrophoneInfo.CHANNEL_MAPPING_DIRECT) "direct" else "processed"}" })
    }
}

/** An SPL estimate when the phone says how sensitive its microphone is. */
private fun splRow(r: MicMeter.Reading?, d: AudioRecorder.CaptureDetails?): List<Pair<String, String>> {
    if (Build.VERSION.SDK_INT < 28 || r == null || d == null) return emptyList()
    val sensitivity = d.microphones.firstOrNull()?.sensitivity ?: return emptyList()
    if (sensitivity == MicrophoneInfo.SENSITIVITY_UNKNOWN) return emptyList()
    // Sensitivity is AES17 dBFS (a full-scale sine reads 0), so add 3 to our RMS.
    val spl = r.rmsDb + 3.01f - sensitivity + 94f
    return listOf("Sound pressure" to "≈ %.0f dB SPL (unweighted, before processing)".format(Locale.US, spl))
}

private fun channelName(c: Int, of: Int) = if (of == 2) listOf("L", "R")[c] else "${c + 1}"

private fun correlation(a: FloatArray, b: FloatArray): Float? {
    val n = min(a.size, b.size)
    if (n == 0) return null
    var ab = 0.0; var aa = 0.0; var bb = 0.0
    for (i in 0 until n) { ab += a[i] * b[i]; aa += a[i] * a[i]; bb += b[i] * b[i] }
    val d = sqrt(aa * bb)
    return if (d < 1e-12) null else (ab / d).toFloat()
}

/** Where the spectrum's energy balances, in Hz: low = boomy, high = bright or hissy. */
private fun centroid(spectrumDb: FloatArray): Float? {
    val binHz = RATE.toFloat() / ((spectrumDb.size - 1) * 2)
    var num = 0.0; var den = 0.0
    for (k in 1 until spectrumDb.size) {
        val p = Math.pow(10.0, spectrumDb[k] / 10.0)
        num += p * k * binHz; den += p
    }
    return if (den < 1e-12) null else (num / den).toFloat()
}

/** A one-line read on the signal, and its colour. */
private fun verdict(r: MicMeter.Reading): Pair<String, Color> = when {
    r.clipsRecent > 0 -> "Clipping: back off the mic or move it away" to RED
    r.peakHoldDb > -1f -> "Very hot: peaks within 1 dB of full scale" to AMBER
    r.speechDb != null && r.speechDb < -45f -> "Quiet: the voice is low; move closer" to AMBER
    r.snrDb != null && r.snrDb < 15f -> "Noisy: the voice is only %.0f dB over the room".format(Locale.US, r.snrDb) to AMBER
    r.snrDb != null -> "Clean: %.0f dB of voice over the room, %.0f dB headroom".format(Locale.US, r.snrDb, -r.maxPeakDb) to GREEN
    else -> "Measuring: talk for a bit, then pause" to DIM
}

private fun dbNum(db: Float) = if (db <= MicMath.FLOOR_DB) "-∞" else "%.1f".format(Locale.US, db)
private fun dbfs(db: Float) = "${dbNum(db)} dBFS"
private fun lufsText(l: Float) = "${dbNum(l)} LUFS"

/** −100 dBFS (black) … −20 dBFS (white), through violet and orange like an "inferno" map. */
private fun heat(db: Float): Int {
    val t = ((db + 100f) / 80f).coerceIn(0f, 1f)
    val stops = listOf(Color(0xFF000004), Color(0xFF320A5E), Color(0xFF8A226A), Color(0xFFDD513A), Color(0xFFFCA50A), Color(0xFFFCFFA4))
    val scaled = t * (stops.size - 1)
    val i = scaled.toInt().coerceAtMost(stops.size - 2)
    return lerp(stops[i], stops[i + 1], scaled - i).toArgb()
}

private fun typeName(type: Int) = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in mic"
    AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
    AudioDeviceInfo.TYPE_USB_DEVICE -> "USB device"
    AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
    AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB accessory"
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth (SCO, 8/16 kHz)"
    AudioDeviceInfo.TYPE_TELEPHONY -> "Telephony"
    AudioDeviceInfo.TYPE_LINE_ANALOG -> "Analog line in"
    AudioDeviceInfo.TYPE_LINE_DIGITAL -> "Digital line in"
    AudioDeviceInfo.TYPE_HDMI -> "HDMI"
    AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "Remote submix"
    AudioDeviceInfo.TYPE_FM_TUNER -> "FM tuner"
    AudioDeviceInfo.TYPE_TV_TUNER -> "TV tuner"
    else -> if (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET) "Bluetooth LE Audio" else "Type $type"
}

private fun encodingName(e: Int) = when (e) {
    AudioFormat.ENCODING_PCM_16BIT -> "PCM 16"
    AudioFormat.ENCODING_PCM_8BIT -> "PCM 8"
    AudioFormat.ENCODING_PCM_FLOAT -> "PCM float"
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM 24"
    AudioFormat.ENCODING_PCM_32BIT -> "PCM 32"
    else -> "#$e"
}

private fun sourceName(s: Int) = when (s) {
    MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
    MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED"
    MediaRecorder.AudioSource.CAMCORDER -> "CAMCORDER"
    MediaRecorder.AudioSource.MIC -> "MIC"
    MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
    MediaRecorder.AudioSource.VOICE_PERFORMANCE -> "VOICE_PERFORMANCE"
    else -> "source $s"
}

private fun sourceMeaning(s: Int) = when (s) {
    MediaRecorder.AudioSource.VOICE_RECOGNITION -> "tuned for speech recognisers: no AGC by contract, flat-ish response, the phone may still beamform or denoise"
    MediaRecorder.AudioSource.UNPROCESSED -> "raw capsule signal: no gain, no filters, no noise reduction"
    MediaRecorder.AudioSource.CAMCORDER -> "video tuning: the whole room, often with wind and limiter processing"
    MediaRecorder.AudioSource.MIC -> "default capture; the phone decides the processing"
    MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "call tuning: echo cancelling, AGC and heavy noise reduction"
    else -> "vendor-defined"
}

// endregion
