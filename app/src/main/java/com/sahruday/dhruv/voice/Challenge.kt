package com.sahruday.dhruv.voice

/** Voice enrollment sentences and the check that the phone's recognizer can read Dhruv's recordings. */
object Challenge {
    /** Spoken once each during enrollment (~3-4 s each, varied sounds). */
    val ENROLL_SENTENCES = listOf(
        "Dhruv, remind me to call Mom every Sunday at nine.",
        "The quick brown fox jumps over the lazy dog near the river.",
        "Please set an alarm for six thirty tomorrow morning.",
        "My voice is my own, and nobody else can use it here.",
        "Bright yellow kites were flying high above the green hills.",
    )

    /** True if the transcript contains most words of [expected] (used to test on-device recognition). */
    fun roughlySays(transcript: String, expected: String): Boolean {
        val want = Regex("[\\p{L}]+").findAll(expected.lowercase()).map { it.value }.filter { it.length > 2 }.toList()
        val got = Regex("[\\p{L}]+").findAll(transcript.lowercase()).map { it.value }.toSet()
        if (want.isEmpty()) return false
        val hits = want.count { w -> got.any { close(it, w) } }
        return hits >= (want.size * 0.6).toInt().coerceAtLeast(1)
    }

    internal fun close(heard: String, word: String): Boolean {
        val maxEdits = if (word.length >= 7) 2 else 1
        return heard == word || (kotlin.math.abs(heard.length - word.length) <= maxEdits && editDistance(heard, word) <= maxEdits)
    }

    internal fun editDistance(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }
}
