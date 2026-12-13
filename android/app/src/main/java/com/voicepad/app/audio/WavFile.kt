package com.voicepad.app.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16 kHz, mono, 16-bit PCM WAV helpers. No Android dependencies, so unit-testable. */
object WavFile {
    const val SAMPLE_RATE = 16_000
    const val HEADER_BYTES = 44

    fun header(dataBytes: Long): ByteArray {
        val data = dataBytes.coerceIn(0, Int.MAX_VALUE.toLong() - 36).toInt()
        return ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(SAMPLE_RATE); putInt(SAMPLE_RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data)
        }.array()
    }

    /** Rewrites the header in place, leaving the file pointer at the end. */
    fun writeHeader(file: RandomAccessFile, dataBytes: Long) {
        file.seek(0)
        file.write(header(dataBytes))
        file.seek(file.length())
    }

    /**
     * Makes a WAV readable after the app died mid-recording: sizes the header
     * from whatever audio reached the disk. Returns the duration in seconds.
     */
    fun repair(file: File): Double {
        if (!file.exists() || file.length() < HEADER_BYTES) return 0.0
        val dataBytes = (file.length() - HEADER_BYTES) / 2 * 2 // whole samples only
        RandomAccessFile(file, "rw").use {
            it.setLength(HEADER_BYTES + dataBytes)
            writeHeader(it, dataBytes)
        }
        return dataBytes / 2.0 / SAMPLE_RATE
    }

    fun durationSeconds(file: File): Double =
        if (file.length() <= HEADER_BYTES) 0.0 else (file.length() - HEADER_BYTES) / 2 / SAMPLE_RATE.toDouble()

    /** Number of samples in the file (from its size, so a torn header doesn't matter). */
    fun sampleCount(file: File): Int =
        if (file.length() <= HEADER_BYTES) 0 else ((file.length() - HEADER_BYTES) / 2).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    /**
     * Reads samples [from, to) without loading the whole file, so hour-long
     * recordings can be processed in small pieces.
     */
    fun readRange(file: File, from: Int, to: Int): FloatArray {
        val total = sampleCount(file)
        val lower = from.coerceIn(0, total)
        val upper = to.coerceIn(lower, total)
        val bytes = ByteArray((upper - lower) * 2)
        RandomAccessFile(file, "r").use {
            it.seek(HEADER_BYTES + lower * 2L)
            it.readFully(bytes)
        }
        return FloatArray(upper - lower) { i ->
            val lo = bytes[2 * i].toInt() and 0xff
            val hi = bytes[2 * i + 1].toInt()
            ((hi shl 8) or lo).toShort() / 32768f
        }
    }

    /** Reads samples as floats in -1..1, ignoring the header's size fields. */
    fun read(file: File): FloatArray {
        val bytes = file.readBytes()
        if (bytes.size <= HEADER_BYTES) return FloatArray(0)
        val n = (bytes.size - HEADER_BYTES) / 2
        return FloatArray(n) { i ->
            val lo = bytes[HEADER_BYTES + 2 * i].toInt() and 0xff
            val hi = bytes[HEADER_BYTES + 2 * i + 1].toInt()
            ((hi shl 8) or lo).toShort() / 32768f
        }
    }

    /**
     * Writes the audio of [inputs], one after another, into [out] (a new WAV).
     * Streams in blocks, so long recordings never sit in memory. Written to a
     * `.part` file first, so a crash never leaves a half-written [out].
     * Returns each input's length in samples.
     */
    fun concat(inputs: List<File>, out: File): List<Int> {
        val tmp = File(out.path + ".part")
        val counts = inputs.map { sampleCount(it) }
        val dataBytes = counts.sumOf { it.toLong() } * 2
        tmp.outputStream().use { stream ->
            stream.write(header(dataBytes))
            val buffer = ByteArray(64 * 1024)
            inputs.zip(counts).forEach { (input, count) ->
                RandomAccessFile(input, "r").use { raf ->
                    raf.seek(HEADER_BYTES.toLong())
                    var left = count * 2L
                    while (left > 0) {
                        val n = raf.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                        if (n <= 0) break
                        stream.write(buffer, 0, n)
                        left -= n
                    }
                }
            }
            stream.fd.sync()
        }
        out.delete()
        check(tmp.renameTo(out)) { "Could not save the joined recording." }
        return counts
    }

    /** Copies samples [from, to) of [source] into [out] as a WAV of their own. */
    fun copyRange(source: File, from: Int, to: Int, out: File) {
        val total = sampleCount(source)
        val lower = from.coerceIn(0, total)
        val upper = to.coerceIn(lower, total)
        val tmp = File(out.path + ".part")
        tmp.outputStream().use { stream ->
            stream.write(header((upper - lower) * 2L))
            val buffer = ByteArray(64 * 1024)
            RandomAccessFile(source, "r").use { raf ->
                raf.seek(HEADER_BYTES + lower * 2L)
                var left = (upper - lower) * 2L
                while (left > 0) {
                    val n = raf.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                    if (n <= 0) break
                    stream.write(buffer, 0, n)
                    left -= n
                }
            }
            stream.fd.sync()
        }
        out.delete()
        check(tmp.renameTo(out)) { "Could not save the recording." }
    }
}
