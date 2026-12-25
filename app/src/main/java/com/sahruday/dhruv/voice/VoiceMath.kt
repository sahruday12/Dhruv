package com.sahruday.dhruv.voice

import kotlin.math.sqrt

/**
 * Speaker-verification maths on CAM++ embeddings (pure, unit-tested).
 *
 * Score = cosine similarity between a new utterance's embedding and the centroid of the enrolled ones.
 * Same speaker on short phrases typically scores ~0.6-0.8 with this model, other people ~0.0-0.35.
 * Three bands:
 *   score >= accept           -> ACCEPT      (voice-only actions allowed)
 *   reject <= score < accept  -> BORDERLINE  (needs fingerprint too)
 *   score <  reject           -> REJECT      (nothing is done)
 */
object VoiceMath {
    enum class Verdict { ACCEPT, BORDERLINE, REJECT }

    data class Thresholds(val accept: Float, val reject: Float) {
        init {
            require(reject < accept) { "reject must be below accept" }
        }

        companion object {
            /** Used until enrollment has tuned them. */
            val DEFAULT = Thresholds(accept = 0.55f, reject = 0.40f)
            const val MIN_ACCEPT = 0.35f
            const val MAX_ACCEPT = 0.85f
            const val BORDER_WIDTH = 0.15f

            /** The Setup slider moves `accept`; the borderline band stays [BORDER_WIDTH] wide below it. */
            fun forAccept(accept: Float): Thresholds {
                val a = accept.coerceIn(MIN_ACCEPT, MAX_ACCEPT)
                return Thresholds(a, (a - BORDER_WIDTH).coerceAtLeast(0.20f))
            }
        }
    }

    fun normalize(v: FloatArray): FloatArray {
        var n = 0.0
        for (x in v) n += x * x
        val norm = sqrt(n).toFloat()
        require(norm > 0f) { "zero vector" }
        return FloatArray(v.size) { v[it] / norm }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size) { "dimension mismatch ${a.size} vs ${b.size}" }
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        if (na == 0.0 || nb == 0.0) return 0f
        return (dot / (sqrt(na) * sqrt(nb))).toFloat()
    }

    /** Normalised mean of normalised embeddings. */
    fun centroid(embeddings: List<FloatArray>): FloatArray {
        require(embeddings.isNotEmpty()) { "no embeddings" }
        val dim = embeddings[0].size
        val sum = FloatArray(dim)
        for (e in embeddings) {
            val n = normalize(e)
            for (i in 0 until dim) sum[i] += n[i]
        }
        return normalize(sum)
    }

    fun score(sample: FloatArray, enrolled: List<FloatArray>): Float = cosine(sample, centroid(enrolled))

    fun verdict(score: Float, t: Thresholds): Verdict = when {
        score >= t.accept -> Verdict.ACCEPT
        score >= t.reject -> Verdict.BORDERLINE
        else -> Verdict.REJECT
    }

    /** Leave-one-out: how well each enrolled sample matches the others (the owner's own score spread). */
    fun leaveOneOut(enrolled: List<FloatArray>): List<Float> {
        require(enrolled.size >= 2) { "need at least two samples" }
        return enrolled.indices.map { i -> score(enrolled[i], enrolled.filterIndexed { j, _ -> j != i }) }
    }

    /** Same-session enrollment samples match each other better than later requests do (measured: 0.86-0.94 vs 0.76). */
    const val SESSION_MARGIN = 0.25f
    const val TUNED_MIN_ACCEPT = 0.45f
    const val TUNED_MAX_ACCEPT = 0.65f

    /**
     * Threshold tuning from the owner's own enrollment: accept [SESSION_MARGIN] below the owner's weakest
     * leave-one-out score (so the owner passes on later days), kept within 0.45-0.65 (other speakers
     * typically score below ~0.35 with CAM++). The Setup slider can still move it within 0.35-0.85.
     */
    fun tune(enrolled: List<FloatArray>): Thresholds {
        val loo = leaveOneOut(enrolled)
        return Thresholds.forAccept((loo.min() - SESSION_MARGIN).coerceIn(TUNED_MIN_ACCEPT, TUNED_MAX_ACCEPT))
    }
}
