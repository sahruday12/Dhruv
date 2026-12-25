package com.sahruday.dhruv.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.sqrt

/** Records one utterance (16 kHz mono PCM16) and stops after a pause, like a voice assistant. */
object VoiceRecorder {
    const val SAMPLE_RATE = 16_000
    private const val FRAME = 480 // 30 ms

    class RecordingException(message: String) : Exception(message)

    fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * @param onLevel 0..1 loudness for the UI meter.
     * @return samples, or throws [RecordingException] if nothing was said.
     */
    @SuppressLint("MissingPermission") // checked by hasPermission before calling
    suspend fun record(
        maxMs: Int = 12_000,
        silenceMs: Int = 1_300,
        minSpeechMs: Int = 700,
        onLevel: (Float) -> Unit = {},
    ): ShortArray = withContext(Dispatchers.IO) {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) throw RecordingException("This phone can't record 16 kHz audio.")
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, FRAME * 2 * 8),
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw RecordingException("The microphone is busy or blocked.")
        }
        val out = ShortArrayBuilder(SAMPLE_RATE * 4)
        val frame = ShortArray(FRAME)
        val frameMs = FRAME * 1000 / SAMPLE_RATE
        var noiseFloor = -1.0
        var speechMs = 0
        var silentMs = 0
        var elapsed = 0
        try {
            rec.startRecording()
            while (elapsed < maxMs) {
                coroutineContext.ensureActive()
                val n = rec.read(frame, 0, FRAME)
                if (n <= 0) continue
                out.add(frame, n)
                elapsed += frameMs
                val rms = rms(frame, n)
                // First 300 ms calibrate the room noise; speech is anything clearly above it.
                if (elapsed <= 300) {
                    noiseFloor = if (noiseFloor < 0) rms else (noiseFloor + rms) / 2
                    continue
                }
                val threshold = maxOf(400.0, noiseFloor * 3)
                onLevel((rms / 6000.0).coerceIn(0.0, 1.0).toFloat())
                if (rms > threshold) {
                    speechMs += frameMs
                    silentMs = 0
                } else if (speechMs > 0) {
                    silentMs += frameMs
                    if (speechMs >= minSpeechMs && silentMs >= silenceMs) break
                }
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
            onLevel(0f)
        }
        if (speechMs < minSpeechMs) throw RecordingException("I didn't hear anything. Try again a little closer to the phone.")
        out.toArray()
    }

    private fun rms(buf: ShortArray, n: Int): Double {
        var sum = 0.0
        for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
        return sqrt(sum / n)
    }

    fun toFloats(pcm: ShortArray): FloatArray = FloatArray(pcm.size) { pcm[it] / 32768f }

    /** 16-bit mono WAV file bytes (for the server transcription fallback). */
    fun toWav(pcm: ShortArray, sampleRate: Int = SAMPLE_RATE): ByteArray {
        val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        pcm.forEach { data.putShort(it) }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size * 2); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(sampleRate)
            putInt(sampleRate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(pcm.size * 2)
        }
        return ByteArrayOutputStream().apply { write(header.array()); write(data.array()) }.toByteArray()
    }

    private class ShortArrayBuilder(initial: Int) {
        private var buf = ShortArray(initial)
        private var size = 0
        fun add(src: ShortArray, n: Int) {
            if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n))
            System.arraycopy(src, 0, buf, size, n)
            size += n
        }
        fun toArray(): ShortArray = buf.copyOf(size)
    }
}
