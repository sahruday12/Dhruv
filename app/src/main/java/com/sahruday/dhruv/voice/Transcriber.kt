package com.sahruday.dhruv.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume

/**
 * On-device transcription of audio Dhruv recorded itself: Android 13's RecognizerIntent.EXTRA_AUDIO_SOURCE
 * feeds our PCM to the phone's speech recognizer instead of the microphone. Not every recognizer supports
 * it, so enrollment tests it once (VoiceProfile.onDeviceStt); otherwise the caller uses the server fallback.
 */
object Transcriber {
    val supportedByAndroid: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /** Returns the best transcript, or null if unsupported / nothing recognised / timed out. */
    suspend fun onDevice(context: Context, pcm: ShortArray, timeoutMs: Long = 12_000): String? {
        if (!supportedByAndroid || !SpeechRecognizer.isRecognitionAvailable(context)) return null
        return withContext(Dispatchers.Main) {
            withTimeoutOrNull(timeoutMs) { recognize(context.applicationContext, pcm) }
        }
    }

    private suspend fun recognize(context: Context, pcm: ShortArray): String? = suspendCancellableCoroutine { cont ->
        val pipe = ParcelFileDescriptor.createPipe()
        val read = pipe[0]
        val write = pipe[1]
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        fun finish(result: String?) {
            runCatching { recognizer.destroy() }
            runCatching { read.close() }
            if (cont.isActive) cont.resume(result)
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) =
                finish(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() })
            override fun onError(error: Int) = finish(null)
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, VoiceRecorder.SAMPLE_RATE)
        cont.invokeOnCancellation { runCatching { recognizer.destroy() }; runCatching { read.close() }; runCatching { write.close() } }
        recognizer.startListening(intent)
        // Feed the recording (plus a little trailing silence so end-of-speech is detected), then close.
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                FileOutputStream(write.fileDescriptor).use { out ->
                    val bytes = ByteBuffer.allocate((pcm.size + VoiceRecorder.SAMPLE_RATE) * 2).order(ByteOrder.LITTLE_ENDIAN)
                    pcm.forEach { bytes.putShort(it) }
                    out.write(bytes.array())
                }
            }
            runCatching { write.close() }
        }
    }
}
