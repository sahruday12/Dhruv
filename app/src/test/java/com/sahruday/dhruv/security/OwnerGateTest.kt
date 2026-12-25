package com.sahruday.dhruv.security

import com.sahruday.dhruv.security.GatePolicy.Action
import com.sahruday.dhruv.security.GatePolicy.Gate
import com.sahruday.dhruv.security.GatePolicy.Input
import com.sahruday.dhruv.voice.Challenge
import com.sahruday.dhruv.voice.VoiceMath
import com.sahruday.dhruv.voice.VoiceMath.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class OwnerGateTest {

    // --- Gate table ---

    private fun voice(action: Action, verdict: Verdict, recheck: String? = null) =
        GatePolicy.decide(action, Input.VOICE, verdict, recheck, voiceEnrolled = true, ownerSessionFresh = false)

    @Test fun `delete always needs biometric, whatever the voice score or session`() {
        Verdict.values().filter { it != Verdict.REJECT }.forEach {
            assertTrue(voice(Action.DELETE, it) is Gate.NeedBiometric)
        }
        assertTrue(GatePolicy.decide(Action.DELETE, Input.TYPED, null, null, voiceEnrolled = true, ownerSessionFresh = true) is Gate.NeedBiometric)
        assertTrue(GatePolicy.decide(Action.DELETE, Input.VOICE, Verdict.ACCEPT, null, voiceEnrolled = false, ownerSessionFresh = true) is Gate.NeedBiometric)
    }

    @Test fun `another person's voice is denied for every action`() {
        listOf(Action.LIST, Action.CREATE, Action.UPDATE, Action.DELETE).forEach {
            assertTrue("$it", voice(it, Verdict.REJECT) is Gate.Deny)
        }
    }

    @Test fun `accepted voice allows list create update, borderline needs biometric`() {
        listOf(Action.LIST, Action.CREATE, Action.UPDATE).forEach {
            assertEquals(Gate.Allow, voice(it, Verdict.ACCEPT))
            assertTrue(voice(it, Verdict.BORDERLINE) is Gate.NeedBiometric)
        }
    }

    @Test fun `a fresh fingerprint covers an unclear voice, never a rejected one or a delete`() {
        fun fresh(a: Action, v: Verdict, recheck: String? = null) =
            GatePolicy.decide(a, Input.VOICE, v, recheck, voiceEnrolled = true, ownerSessionFresh = true)
        assertEquals(Gate.Allow, fresh(Action.CREATE, Verdict.BORDERLINE))
        assertTrue(fresh(Action.CREATE, Verdict.REJECT) is Gate.Deny)
        assertTrue(fresh(Action.DELETE, Verdict.BORDERLINE) is Gate.NeedBiometric)
        assertTrue(fresh(Action.CREATE, Verdict.BORDERLINE, "force-stopped") is Gate.NeedBiometric)
    }

    @Test fun `recheck after reinstall or force-stop needs biometric even for accepted voice`() {
        assertTrue(voice(Action.CREATE, Verdict.ACCEPT, recheck = "force-stopped") is Gate.NeedBiometric)
    }

    @Test fun `settings and enrollment never go by voice`() {
        assertTrue(voice(Action.SETTINGS, Verdict.ACCEPT) is Gate.NeedBiometric)
        assertTrue(voice(Action.VOICE_ENROLL, Verdict.ACCEPT) is Gate.NeedBiometric)
    }

    @Test fun `typed requests use the owner session`() {
        assertEquals(Gate.Allow, GatePolicy.decide(Action.CREATE, Input.TYPED, null, null, voiceEnrolled = true, ownerSessionFresh = true))
        assertTrue(GatePolicy.decide(Action.CREATE, Input.TYPED, null, null, voiceEnrolled = true, ownerSessionFresh = false) is Gate.NeedBiometric)
    }

    // --- Voice maths & threshold tuning ---

    private fun noisy(base: FloatArray, noise: Float, rnd: Random) = FloatArray(base.size) { base[it] + noise * (rnd.nextFloat() * 2 - 1) }

    @Test fun `owner scores high, a different speaker scores low, thresholds land between`() {
        val rnd = Random(7)
        val owner = FloatArray(192) { rnd.nextFloat() * 2 - 1 }
        val other = FloatArray(192) { rnd.nextFloat() * 2 - 1 }
        val enrolled = List(5) { noisy(owner, 0.6f, rnd) }
        val t = VoiceMath.tune(enrolled)
        val ownerScore = VoiceMath.score(noisy(owner, 0.6f, rnd), enrolled)
        val otherScore = VoiceMath.score(noisy(other, 0.6f, rnd), enrolled)
        assertEquals(Verdict.ACCEPT, VoiceMath.verdict(ownerScore, t))
        assertEquals(Verdict.REJECT, VoiceMath.verdict(otherScore, t))
        assertEquals(VoiceMath.Thresholds.BORDER_WIDTH, t.accept - t.reject, 1e-4f)
    }

    @Test fun `tuning never drops accept below the floor`() {
        val rnd = Random(3)
        val scattered = List(4) { FloatArray(192) { rnd.nextFloat() * 2 - 1 } } // inconsistent enrollment
        assertEquals(VoiceMath.TUNED_MIN_ACCEPT, VoiceMath.tune(scattered).accept, 1e-6f)
        assertEquals(0.85f, VoiceMath.Thresholds.forAccept(0.99f).accept, 1e-6f)
    }

    @Test fun `tuning leaves room for the owner on later days`() {
        // Measured on the phone: enrollment leave-one-out 0.86-0.94, a later sentence 0.76.
        val t = VoiceMath.Thresholds.forAccept((0.86f - VoiceMath.SESSION_MARGIN).coerceIn(VoiceMath.TUNED_MIN_ACCEPT, VoiceMath.TUNED_MAX_ACCEPT))
        assertEquals(0.61f, t.accept, 1e-4f)
        assertEquals(Verdict.ACCEPT, VoiceMath.verdict(0.76f, t))
        assertEquals(Verdict.REJECT, VoiceMath.verdict(0.35f, t))
    }

    @Test fun `cosine basics`() {
        val a = floatArrayOf(1f, 0f)
        assertEquals(1f, VoiceMath.cosine(a, floatArrayOf(3f, 0f)), 1e-6f)
        assertEquals(0f, VoiceMath.cosine(a, floatArrayOf(0f, 2f)), 1e-6f)
        assertEquals(-1f, VoiceMath.cosine(a, floatArrayOf(-1f, 0f)), 1e-6f)
    }

    // --- Enrollment helpers ---

    @Test fun `on-device recognition probe`() {
        assertTrue(Challenge.roughlySays("the quick brown fox jumps over the lazy dog near the river", Challenge.ENROLL_SENTENCES[1]))
        assertFalse(Challenge.roughlySays("", Challenge.ENROLL_SENTENCES[1]))
        assertFalse(Challenge.roughlySays("set an alarm", Challenge.ENROLL_SENTENCES[1]))
        assertTrue(Challenge.roughlySays("the quik brown fox jumps over the lazy dog", Challenge.ENROLL_SENTENCES[1]))
    }

    // --- Request signing matches the server ---

    @Test fun `canonical request string matches server devices_canonical`() {
        val c = RequestSigning.canonical("post", "/sync?x=1", 1766130000000, "abcd1234abcd1234", """{"a":1}""".toByteArray())
        // Produced by server/dhruv_server/devices.py canonical() for the same inputs.
        assertEquals(
            "POST\n/sync?x=1\n1766130000000\nabcd1234abcd1234\n015abd7f5cc57a2dd94b7590f04ad8084273905ee33ec5cebeae62276a97f862",
            String(c),
        )
        assertEquals(36, RequestSigning.newNonce().length)
    }
}
