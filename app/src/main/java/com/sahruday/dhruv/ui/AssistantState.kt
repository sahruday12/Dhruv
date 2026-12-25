package com.sahruday.dhruv.ui

import com.sahruday.dhruv.voice.VoiceMath

/** Speaker-verification outcome of a recording. */
data class VoiceCheck(val score: Float, val verdict: VoiceMath.Verdict, val thresholds: VoiceMath.Thresholds)
