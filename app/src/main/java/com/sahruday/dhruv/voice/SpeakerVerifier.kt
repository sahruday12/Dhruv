package com.sahruday.dhruv.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * On-device speaker embeddings with sherpa-onnx + the CAM++ (WeSpeaker, VoxCeleb) model in assets.
 * Audio never leaves the phone for this step. The model loads once (~0.5 s) and stays in memory.
 */
object SpeakerVerifier {
    private const val MODEL = "speaker/campplus_voxceleb.onnx"
    private val lock = Mutex()
    @Volatile private var extractor: SpeakerEmbeddingExtractor? = null

    class TooShortException : Exception("That was too short to recognise your voice. Speak a full sentence.")

    private fun get(context: Context): SpeakerEmbeddingExtractor =
        extractor ?: SpeakerEmbeddingExtractor(
            context.applicationContext.assets,
            SpeakerEmbeddingExtractorConfig(model = MODEL, numThreads = 2, debug = false, provider = "cpu"),
        ).also { extractor = it }

    /** Loads the model ahead of time so the first voice request isn't slower. */
    suspend fun warmUp(context: Context) = withContext(Dispatchers.Default) { lock.withLock { get(context) } }

    suspend fun embed(context: Context, pcm: ShortArray): FloatArray = withContext(Dispatchers.Default) {
        lock.withLock {
            val ex = get(context)
            val stream = ex.createStream()
            try {
                stream.acceptWaveform(VoiceRecorder.toFloats(pcm), VoiceRecorder.SAMPLE_RATE)
                stream.inputFinished()
                if (!ex.isReady(stream)) throw TooShortException()
                VoiceMath.normalize(ex.compute(stream))
            } finally {
                stream.release()
            }
        }
    }
}
