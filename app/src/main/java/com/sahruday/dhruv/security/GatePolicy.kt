package com.sahruday.dhruv.security

import com.sahruday.dhruv.voice.VoiceMath.Verdict

/**
 * Who may do what (Phase 4 owner gate). Pure, unit-tested; the Setup screen renders [table].
 *
 * Voice is a convenience, not security: it can unlock low-risk actions, never destructive ones.
 * Every network request is additionally signed by the Keystore key, which only works after the owner
 * authenticated on this phone.
 */
object GatePolicy {
    enum class Action(val label: String) {
        LIST("List / ask what's on"),
        CREATE("Create a task"),
        UPDATE("Change a task"),
        DELETE("Delete a task"),
        SETTINGS("Server, token, home zone"),
        VOICE_ENROLL("Enroll / re-enroll / tune voice"),
    }

    enum class Input { VOICE, TYPED }

    sealed interface Gate {
        data object Allow : Gate
        data class NeedBiometric(val reason: String) : Gate
        /** Not done. [fingerprintInstead]: the owner may still go ahead with a fingerprint. */
        data class Deny(val reason: String, val fingerprintInstead: Boolean) : Gate
    }

    /**
     * @param verdict speaker-verification result for VOICE input (null for typed input).
     * @param recheck non-null when a fresh biometric is required anyway: first launch / reinstall,
     *   force-stop, or fingerprint-change; the text says why.
     * @param ownerSessionFresh a fingerprint was given within the last few minutes (also covers an unclear, but not a rejected, voice).
     */
    fun decide(action: Action, input: Input, verdict: Verdict?, recheck: String?, voiceEnrolled: Boolean, ownerSessionFresh: Boolean): Gate {
        if (action == Action.SETTINGS || action == Action.VOICE_ENROLL) return Gate.NeedBiometric("always needs your fingerprint")
        if (input == Input.VOICE) {
            // A fingerprint given in the last few minutes already proves it's the owner: don't ask twice.
            val justProved = ownerSessionFresh && recheck == null && action != Action.DELETE
            if (!voiceEnrolled) return if (justProved) Gate.Allow else Gate.NeedBiometric("voice isn't set up yet")
            when (verdict ?: Verdict.REJECT) {
                Verdict.REJECT -> return Gate.Deny("voice not recognised", fingerprintInstead = true)
                Verdict.BORDERLINE -> return if (justProved) Gate.Allow else Gate.NeedBiometric("borderline voice match")
                Verdict.ACCEPT -> Unit
            }
            if (action == Action.DELETE) return Gate.NeedBiometric("deleting always needs your fingerprint")
            if (recheck != null) return Gate.NeedBiometric(recheck)
            return Gate.Allow
        }
        if (action == Action.DELETE) return Gate.NeedBiometric("deleting always needs your fingerprint")
        if (recheck != null) return Gate.NeedBiometric(recheck)
        return if (ownerSessionFresh) Gate.Allow else Gate.NeedBiometric("typed requests need your fingerprint")
    }

    data class Row(val action: String, val byVoice: String, val typedOrInApp: String)

    /** The action → gate table (also shown in Setup). */
    val table: List<Row> = listOf(
        Row("Done / Snooze (notification, ring screen)", "No gate: alarms must be easy to stop", "No gate"),
        Row("Ask Dhruv anything, search, weather, apps", "Voice", "Fingerprint (valid 30 min)"),
        Row(Action.LIST.label, "Voice", "Fingerprint (valid 30 min)"),
        Row(Action.CREATE.label, "Voice", "Fingerprint (valid 30 min)"),
        Row("Call or SMS", "Voice + tap to confirm", "Fingerprint + tap to confirm"),
        Row("WhatsApp message or live location", "Voice + Send in WhatsApp", "Fingerprint + Send in WhatsApp"),
        Row(Action.UPDATE.label, "In the app only", "Fingerprint (valid 5 min)"),
        Row("Delete a task or a saved fact", "Voice + fingerprint, every time", "Fingerprint, every time"),
        Row(Action.SETTINGS.label, "Not by voice", "Fingerprint, every time"),
        Row(Action.VOICE_ENROLL.label, "Not by voice", "Fingerprint, every time"),
        Row("Borderline voice score", "Voice + fingerprint (unless given in the last 5 min)", "-"),
        Row("Voice not recognised", "Rejected (fingerprint can override)", "-"),
        Row("After reinstall, force-stop or new fingerprint", "Voice + fingerprint once", "Fingerprint"),
    )
}
