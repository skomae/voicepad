package com.voicepad.app.ui

import android.app.ActivityManager
import android.os.Debug
import android.system.Os
import android.system.OsConstants
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.IconButton
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voicepad.app.RecordingController
import com.voicepad.app.diagnostics.CpuSampler
import com.voicepad.app.RecordingController.LlmStatus
import com.voicepad.app.RecordingController.EngineStatus
import com.voicepad.app.transcription.FinalPass
import com.voicepad.app.transcription.FinalPassMode
import com.voicepad.app.transcription.Qwen3AsrEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * A live look behind the curtain, like a hybrid car's energy screen: the path
 * your voice takes right now (microphone, speech model, final pass, extras),
 * lit where work is happening, plus how fast the model is going, what's
 * loaded, what's using the processor, and how much memory it all takes.
 * Only runs while it's on screen.
 */
/**
 * The Settings version: a fixed-size summary that refreshes once a second, so
 * it never shifts the settings around it or costs much to draw. Tap it for
 * [UnderTheHoodScreen], the full live view.
 */
@Composable
internal fun UnderTheHoodCard(controller: RecordingController, state: RecordingController.UiState) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var call by remember { mutableStateOf<RecordingController.ModelCall?>(null) }
    var cpu by remember { mutableStateOf<CpuSampler.Sample?>(null) }
    var memory by remember { mutableStateOf<Memory?>(null) }
    LaunchedEffect(open) {
        // Nothing to measure behind the full screen: it does its own.
        if (open) return@LaunchedEffect
        val sampler = CpuSampler(ticksPerSecond = clockTicks())
        val am = context.getSystemService(ActivityManager::class.java)
        while (true) {
            busy = controller.modelBusy
            call = controller.lastModelCall
            withContext(Dispatchers.Default) {
                sampler.sample(System.currentTimeMillis())?.let { cpu = it }
                memory = Memory.read(am)
            }
            delay(1000)
        }
    }
    val c = call
    Surface(
        onClick = { open = true },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().height(132.dp),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Under the hood", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(
                    "Tap for the full view \u203a",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tile(
                    state.activeEngine.shortName,
                    when {
                        busy -> "working"
                        state.engineStatus is EngineStatus.Loading -> "loading"
                        state.engineStatus is EngineStatus.Failed -> "failed"
                        state.engineStatus == EngineStatus.Ready -> "ready"
                        else -> "not loaded"
                    },
                    Modifier.weight(1f),
                )
                Tile(
                    "Speed",
                    if (c == null || c.millis <= 0) "\u2014" else "%.0f\u00d7 real time".format(c.audioSeconds * 1000 / c.millis),
                    Modifier.weight(1f),
                )
                Tile("Processor", cpu?.let { "%.0f%%".format(it.appPercent) } ?: "\u2014", Modifier.weight(1f))
                Tile("VoicePad memory", memory?.let { "${it.appMb} MB" } ?: "\u2014", Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            // Always drawn, even before the first reading, so the card never changes size.
            memory?.let { MemoryBar(it, 6.dp) } ?: Box(Modifier.fillMaxWidth().height(6.dp))
        }
    }
    if (open) UnderTheHoodScreen(controller, state) { open = false }
}

/** One fixed-size figure in the summary card. */
@Composable
internal fun Tile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            value,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The full live view, over everything: every stage, every busy thread, all the figures. */
@Composable
internal fun UnderTheHoodScreen(
    controller: RecordingController,
    state: RecordingController.UiState,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, end = 16.dp, top = 4.dp)) {
                    IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close") }
                    Text("Under the hood", style = MaterialTheme.typography.titleLarge)
                }
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    UnderTheHood(controller, state, threads = Int.MAX_VALUE)
                }
            }
        }
    }
}

private fun clockTicks(): Long =
    runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }.getOrDefault(100L).coerceAtLeast(1L)

@Composable
private fun UnderTheHood(controller: RecordingController, state: RecordingController.UiState, threads: Int = 4) {
    val context = LocalContext.current
    val finalPass by controller.finalPass.state.collectAsStateWithLifecycle()
    var level by remember { mutableFloatStateOf(0f) }
    var busy by remember { mutableStateOf(false) }
    var call by remember { mutableStateOf<RecordingController.ModelCall?>(null) }
    var cpu by remember { mutableStateOf<CpuSampler.Sample?>(null) }
    var memory by remember { mutableStateOf<Memory?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }

    // The voice level and the model's state change many times a second; the rest once a second.
    LaunchedEffect(Unit) {
        while (true) {
            level = controller.level
            busy = controller.modelBusy
            call = controller.lastModelCall
            now = System.currentTimeMillis()
            delay(80)
        }
    }
    LaunchedEffect(Unit) {
        val sampler = CpuSampler(ticksPerSecond = clockTicks())
        val am = context.getSystemService(ActivityManager::class.java)
        while (true) {
            withContext(Dispatchers.Default) {
                sampler.sample(System.currentTimeMillis())?.let { cpu = it }
                memory = Memory.read(am)
            }
            delay(1000)
        }
    }

    val hot = recordingColor(state)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val engineReady = state.engineStatus == EngineStatus.Ready
    val finalOn = finalPass.mode != FinalPassMode.OFF
    val llmReady = state.llmStatus == LlmStatus.Ready

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingTitle(
                "Under the hood",
                info = "What VoicePad is doing right now, live. Your voice flows left to right: the microphone, " +
                    "the speech model that turns it into words, then the final pass and any extras. A part " +
                    "lights up while it's working.\n\nThe numbers below are this app's own: how fast the " +
                    "model turns speech into text, which models are in memory, which parts of the app are " +
                    "using the processor, and how much of the phone's memory it all takes. Everything runs " +
                    "on the phone; nothing is sent anywhere.",
                style = MaterialTheme.typography.titleSmall,
            )

            // ---- The flow ----
            Row(verticalAlignment = Alignment.CenterVertically) {
                Stage(Icons.Default.Mic, "Mic", if (state.isRecording) "listening" else "off", state.isRecording, hot, level)
                Flow(state.isRecording && level > 0.05f, hot, Modifier.weight(1f))
                Stage(
                    Icons.Default.GraphicEq,
                    state.activeEngine.shortName,
                    when {
                        busy -> "working"
                        state.engineStatus is EngineStatus.Loading -> "loading"
                        state.engineStatus is EngineStatus.Failed -> "failed"
                        engineReady -> "ready"
                        else -> "not loaded"
                    },
                    busy, hot, if (busy) 1f else 0f,
                )
                if (finalOn) {
                    Flow(finalPass.polishing.isNotEmpty(), hot, Modifier.weight(1f))
                    Stage(
                        Icons.Default.AutoAwesome, "Final pass",
                        when {
                            finalPass.polishing.isNotEmpty() -> "polishing"
                            finalPass.status is FinalPass.Status.Ready -> "ready"
                            finalPass.status is FinalPass.Status.Loading -> "loading"
                            else -> "idle"
                        },
                        finalPass.polishing.isNotEmpty(), hot, 0f,
                    )
                }
                if (state.autoTranslate || llmReady) {
                    val reading = state.taskScan.running
                    Flow(reading, hot, Modifier.weight(1f))
                    Stage(
                        if (llmReady) Icons.Default.Memory else Icons.Default.Translate,
                        if (llmReady && state.autoTranslate) "Extras" else if (llmReady) "LLM" else "Translate",
                        if (reading) "reading notes" else if (llmReady) "ready" else "on",
                        reading, hot, 0f,
                    )
                }
            }

            // ---- Speed ----
            val c = call
            if (c != null && c.millis > 0) {
                val speed = c.audioSeconds * 1000 / c.millis
                val pace = if (speed >= 1) "%.0f× faster than real time".format(speed)
                else "%.1f× slower than real time".format(1 / speed)
                val details = listOfNotNull(
                    c.engine, c.language?.uppercase(), if (c.preview) "live preview" else null,
                    "${((now - c.at) / 1000).coerceAtLeast(0)} s ago",
                ).joinToString(" · ")
                Readout("Last call", "%.1f s of speech in %.2f s: %s\n%s".format(c.audioSeconds, c.millis / 1000.0, pace, details))
            } else {
                Readout("Last call", "Nothing transcribed since the app started.")
            }
            if (state.behindSeconds > 0) {
                Text(
                    "The model is ${state.behindSeconds} s behind your voice.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // ---- Loaded ----
            val loaded = buildList {
                if (engineReady) add("${state.activeEngine.shortName} (~${state.activeEngine.sizeMb} MB)")
                if (finalOn && finalPass.status is FinalPass.Status.Ready) add("${Qwen3AsrEngine.DISPLAY_NAME} (final pass)")
                if (llmReady) add("${state.llmChoice.displayName} (LLM)")
                if (state.separateSpeakers) add("Speaker voices")
            }
            Readout("In memory", if (loaded.isEmpty()) "No models loaded" else loaded.joinToString("\n"))

            // ---- Processor ----
            cpu?.let { s ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Meter(
                        "Processor",
                        "%.0f%% · %.1f of %d cores busy".format(s.appPercent, s.coresBusy, s.cores),
                        s.appPercent / 100f, hot,
                    )
                    s.threads.take(threads).filter { it.percent >= 0.5f }.forEach { t ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                friendlyThread(t.name, context.packageName),
                                style = MaterialTheme.typography.bodySmall,
                                color = muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "%.0f%%".format(t.percent),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = muted,
                            )
                        }
                    }
                }
            } ?: Readout("Processor", "Measuring…")

            // ---- Memory ----
            memory?.let { m ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Phone memory", style = MaterialTheme.typography.labelMedium)
                    MemoryBar(m, 10.dp)
                    MemoryLegend(m)
                    Text(
                        "%.1f of %.1f GB in use".format(m.usedGb, m.totalGb) + if (m.low) " · running low" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (m.low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** One step of the flow: an icon in a ring that glows while it's working. */
@Composable
private fun Stage(icon: ImageVector, name: String, status: String, active: Boolean, hot: Color, intensity: Float) {
    val ring = if (active) hot else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(68.dp)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (active) hot.copy(alpha = 0.12f + intensity.coerceIn(0f, 1f) * 0.3f) else Color.Transparent)
                .border(2.dp, ring, RoundedCornerShape(12.dp)),
        ) {
            Icon(icon, null, tint = if (active) hot else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
        Text(name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            status,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) hot else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** The line between two steps; dots run along it while something is flowing. */
@Composable
private fun Flow(flowing: Boolean, hot: Color, modifier: Modifier = Modifier) {
    val phase by rememberInfiniteTransition(label = "flow").animateFloat(
        0f, 1f, infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Restart), label = "flow-phase",
    )
    val idle = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    Canvas(modifier.height(40.dp).padding(bottom = 30.dp).padding(horizontal = 2.dp)) {
        val y = size.height / 2
        drawLine(idle, Offset(0f, y), Offset(size.width, y), strokeWidth = 2.dp.toPx())
        if (flowing) {
            val gap = 10.dp.toPx()
            var x = (phase * gap) % gap
            while (x < size.width) {
                drawCircle(hot, radius = 2.5.dp.toPx(), center = Offset(x, y))
                x += gap
            }
        }
    }
}

@Composable
private fun Readout(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Meter(label: String, value: String, fraction: Float, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(color),
            )
        }
        Spacer(Modifier.height(1.dp))
        Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The colours of the memory bar: VoicePad's models, the rest of VoicePad, everything else. */
@Composable
private fun memoryColors() = Triple(
    MaterialTheme.colorScheme.primary,
    MaterialTheme.colorScheme.tertiary,
    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
)

/**
 * The phone's memory as one stacked bar: VoicePad's models, the rest of
 * VoicePad, then everything else running; the empty track is what's free.
 */
@Composable
private fun MemoryBar(m: Memory, height: androidx.compose.ui.unit.Dp) {
    val (models, app, others) = memoryColors()
    val track = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
    Canvas(Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(height / 2))) {
        drawRect(track)
        val total = m.totalMb.toFloat().coerceAtLeast(1f)
        val modelW = size.width * (m.nativeMb / total)
        val appW = size.width * ((m.appMb - m.nativeMb).coerceAtLeast(0) / total)
        val othersW = (size.width * m.usedFraction - modelW - appW).coerceAtLeast(0f)
        drawRect(models, topLeft = Offset(0f, 0f), size = androidx.compose.ui.geometry.Size(modelW, size.height))
        drawRect(app, topLeft = Offset(modelW, 0f), size = androidx.compose.ui.geometry.Size(appW, size.height))
        drawRect(others, topLeft = Offset(modelW + appW, 0f), size = androidx.compose.ui.geometry.Size(othersW, size.height))
    }
}

@Composable
private fun MemoryLegend(m: Memory) {
    val (models, app, others) = memoryColors()
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LegendItem(models, "Models ${m.nativeMb} MB")
        LegendItem(app, "VoicePad ${(m.appMb - m.nativeMb).coerceAtLeast(0)} MB")
        LegendItem(others, "Other apps")
    }
}

@Composable
private fun LegendItem(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(color))
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/** Plainer names for the threads people will see most. */
private fun friendlyThread(name: String, packageName: String): String = when {
    // The main thread is named after the package, cut to its first 15 characters, so
    // compare the other way round: the trimmed name is a prefix of the package.
    name == packageName || (name.isNotEmpty() && packageName.startsWith(name)) -> "The app itself"
    name == "DefaultDispatch" -> "Background work (speech model, notes)"
    name.startsWith("RenderThread") -> "Drawing the screen"
    name.startsWith("hwuiTask") -> "Drawing the screen"
    name.contains("AudioRecord", ignoreCase = true) || name.contains("audio", ignoreCase = true) -> "Microphone ($name)"
    name.contains("GC") || name.contains("HeapTask") -> "Memory clean-up"
    else -> name
}

/** The phone's memory, and how much of it VoicePad holds. */
private data class Memory(
    val totalMb: Int,
    val totalGb: Double,
    val usedGb: Double,
    val usedFraction: Float,
    val low: Boolean,
    val appMb: Int,
    /** Native memory: the speech models and the LLM live there. */
    val nativeMb: Int,
) {
    companion object {
        fun read(am: ActivityManager): Memory {
            val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            val app = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
            val gb = 1024.0 * 1024 * 1024
            val used = info.totalMem - info.availMem
            return Memory(
                totalMb = (info.totalMem / (1024 * 1024)).toInt(),
                totalGb = info.totalMem / gb,
                usedGb = used / gb,
                usedFraction = used.toFloat() / info.totalMem.coerceAtLeast(1),
                low = info.lowMemory,
                appMb = app.totalPss / 1024,
                nativeMb = app.nativePss / 1024,
            )
        }
    }
}
