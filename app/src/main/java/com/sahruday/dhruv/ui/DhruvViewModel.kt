package com.sahruday.dhruv.ui

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sahruday.dhruv.alarm.AlarmEngine
import com.sahruday.dhruv.alarm.TaskDraft
import com.sahruday.dhruv.data.DhruvDatabase
import com.sahruday.dhruv.data.OccurrenceLog
import com.sahruday.dhruv.data.Prefs
import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.data.TzPolicy
import com.sahruday.dhruv.net.ApiException
import com.sahruday.dhruv.net.DhruvApi
import com.sahruday.dhruv.security.DeviceKey
import com.sahruday.dhruv.security.OwnerState
import com.sahruday.dhruv.time.TimeEngine
import com.sahruday.dhruv.voice.Challenge
import com.sahruday.dhruv.voice.SpeakerVerifier
import com.sahruday.dhruv.voice.Transcriber
import com.sahruday.dhruv.voice.VoiceMath
import com.sahruday.dhruv.voice.VoiceProfile
import com.sahruday.dhruv.voice.VoiceRecorder
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

class DhruvViewModel(app: Application) : AndroidViewModel(app) {
    private val db = DhruvDatabase.get(app)
    private val prefs = Prefs(app)

    val tasks: StateFlow<List<Task>> = db.taskDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val history: StateFlow<List<OccurrenceLog>> = db.occurrenceDao().observeRecent()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _briefingTime = MutableStateFlow(prefs.briefingTime)
    val briefingTime: StateFlow<LocalTime> = _briefingTime.asStateFlow()

    /** Non-null = a fingerprint is needed first (first launch / reinstall, force-stop, new fingerprint). */
    val recheck: StateFlow<String?> = OwnerState.recheck

    private val _voice = MutableStateFlow(VoiceProfile.load(app))
    val voice: StateFlow<VoiceProfile?> = _voice.asStateFlow()

    private val _ownerStatus = MutableStateFlow(ownerStatusText())
    val ownerStatus: StateFlow<String> = _ownerStatus.asStateFlow()

    init {
        if (OwnerState.recheck.value == null)        viewModelScope.launch { runCatching { SpeakerVerifier.warmUp(app) } }
    }

    // --- Tasks ---

    fun save(draft: TaskDraft, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val error = AlarmEngine.upsert(getApplication(), draft)
            onResult(error)
        }
    }

    fun markDone(taskId: Long) {
        viewModelScope.launch {
            AlarmEngine.markDone(getApplication(), taskId)
        }
    }

    /** Call only after BiometricGate succeeded. */
    fun delete(taskId: Long) {
        viewModelScope.launch {
            AlarmEngine.delete(getApplication(), taskId)
        }
    }

    fun refresh() {
        viewModelScope.launch { AlarmEngine.reconcile(getApplication()) }
    }

    fun sendBriefingNow() {
        viewModelScope.launch { AlarmEngine.briefingNow(getApplication()) }
    }

    private val _briefingSpeak = MutableStateFlow(prefs.briefingSpeak)
    val briefingSpeak: StateFlow<Boolean> = _briefingSpeak.asStateFlow()

    fun setBriefingSpeak(on: Boolean) {
        prefs.briefingSpeak = on
        _briefingSpeak.value = on
    }

    fun setBriefingTime(time: LocalTime) {
        prefs.briefingTime = time
        _briefingTime.value = time
        refresh()
    }

    /** Rings in one minute: lock the phone and wait, to prove it rings with the screen off. */
    fun testAlarm(onResult: (String?) -> Unit) {
        val zone = ZoneId.systemDefault()
        val at = ZonedDateTime.now(zone).plusMinutes(1).truncatedTo(ChronoUnit.SECONDS)
        save(
            TaskDraft(
                id = null,
                title = "Test alarm",
                localTime = at.toLocalDateTime(),
                tzPolicy = TzPolicy.FOLLOW_USER,
                anchorTz = zone.id,
                rrule = null,
                escalationMinutes = 2,
            ),
            onResult,
        )
    }

    // --- Owner gate (Phase 4) ---

    /** Typed requests and in-app edits are allowed without a new prompt for a few minutes after a fingerprint. */
    val ownerSessionFresh: Boolean get() = OwnerState.sessionFresh && OwnerState.recheck.value == null

    /**
     * Call after a successful BiometricPrompt. First launch / reinstall: creates the Keystore key and
     * registers it with the server. Otherwise just clears the recheck.
     */
    fun ownerConfirmed(onResult: (String?) -> Unit = {}) {
        val app = getApplication<Application>()
        OwnerState.biometricPassed(app)
        viewModelScope.launch {
            val error = try {
                if (!DeviceKey.exists()) {
                    DeviceKey.create()
                    OwnerState.setRegisteredKey(app, null)
                }
                ensureRegistered()
                null
            } catch (e: ApiException) {
                e.message
            } catch (e: Exception) {
                "Couldn't create the owner key: ${e.message ?: e.javaClass.simpleName}"
            }
            _ownerStatus.value = ownerStatusText()
            onResult(error)
        }
    }

    /** Registers this phone's public key with the server if it hasn't seen this key yet. */
    private suspend fun ensureRegistered() {
        if (!prefs.isServerConfigured) return
        val app = getApplication<Application>()
        val key = DeviceKey.publicKeyBase64() ?: throw ApiException.NeedsSetup()
        if (OwnerState.registeredKey(app) == key) return
        DhruvApi(prefs.serverUrl, prefs.serverToken).register(prefs.deviceId, key, "${Build.MANUFACTURER} ${Build.MODEL}")
        OwnerState.setRegisteredKey(app, key)
    }

    private fun ownerStatusText(): String {
        val app = getApplication<Application>()
        val key = DeviceKey.publicKeyBase64()
        return when {
            key == null -> "No owner key yet."
            !prefs.isServerConfigured -> "Owner key ready (Keystore). Server not set up."
            OwnerState.registeredKey(app) == key -> "Owner key registered with the server. Requests are signed."
            else -> "Owner key ready, not yet registered with the server."
        }
    }

    // --- Server settings ---

    val serverUrl: String get() = prefs.serverUrl
    val serverToken: String get() = prefs.serverToken
    val homeZone: String get() = prefs.homeZone

    /** Call only after BiometricGate succeeded (settings always need a fingerprint). Returns an error or null. */
    fun saveServerSettings(url: String, token: String, homeZone: String): String? {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return "Server address must start with http:// or https://"
        if (TimeEngine.zoneOrNull(homeZone) == null) return "Unknown home zone \"$homeZone\". Use an IANA ID like Asia/Kolkata."
        // A new address alone (USB vs. the public tunnel) is the same server, which already knows this phone's key;
        // registering through the tunnel is refused anyway. A new token means another server: register again.
        // If the server doesn't know the key after all, a signed request fails with NeedsSetup and asks to set up again.
        val otherServer = token.trim() != prefs.serverToken
        prefs.serverUrl = url
        prefs.serverToken = token
        prefs.homeZone = homeZone
        if (otherServer) OwnerState.setRegisteredKey(getApplication(), null)
        return null
    }

    fun testServer(onResult: (String) -> Unit) {
        viewModelScope.launch {
            onResult(
                try {
                    val h = DhruvApi(prefs.serverUrl, prefs.serverToken).health()
                    if (DeviceKey.exists()) ensureRegistered()
                    _ownerStatus.value = ownerStatusText()
                    if (h.optBoolean("llm_ready")) "Connected. Gemini is ready."
                    else "Connected, but the server's Gemini key isn't set (server/.env)."
                } catch (e: ApiException) {
                    e.message ?: "Can't reach the server"
                },
            )
        }
    }

    // --- Voice enrollment & tuning ---

    sealed interface EnrollState {
        data object Off : EnrollState
        data class Step(val index: Int, val recording: Boolean, val level: Float, val error: String?) : EnrollState
        data class Finishing(val message: String) : EnrollState
        data class Done(val profile: VoiceProfile) : EnrollState
    }

    private val _enroll = MutableStateFlow<EnrollState>(EnrollState.Off)
    val enroll: StateFlow<EnrollState> = _enroll.asStateFlow()
    private val enrollEmbeddings = ArrayList<FloatArray>()
    private val enrollAudio = ArrayList<ShortArray>()

    /** Call only after BiometricGate succeeded. */
    fun startEnroll() {
        enrollEmbeddings.clear()
        enrollAudio.clear()
        _enroll.value = EnrollState.Step(0, recording = false, level = 0f, error = null)
    }

    fun cancelEnroll() {
        recordJob?.cancel()
        _enroll.value = EnrollState.Off
    }

    fun recordEnrollSample() {
        val step = _enroll.value as? EnrollState.Step ?: return
        val app = getApplication<Application>()
        recordJob = viewModelScope.launch {
            _enroll.value = step.copy(recording = true, error = null)
            try {
                val pcm = VoiceRecorder.record(maxMs = 8_000, onLevel = { lvl ->
                    (_enroll.value as? EnrollState.Step)?.let { _enroll.value = it.copy(level = lvl) }
                })
                enrollEmbeddings += SpeakerVerifier.embed(app, pcm)
                enrollAudio += pcm
                val next = step.index + 1
                if (next < Challenge.ENROLL_SENTENCES.size) {
                    _enroll.value = EnrollState.Step(next, recording = false, level = 0f, error = null)
                } else {
                    finishEnroll()
                }
            } catch (e: VoiceRecorder.RecordingException) {
                _enroll.value = step.copy(recording = false, error = e.message)
            } catch (e: SpeakerVerifier.TooShortException) {
                _enroll.value = step.copy(recording = false, error = e.message)
            }
        }
    }

    private suspend fun finishEnroll() {
        val app = getApplication<Application>()
        _enroll.value = EnrollState.Finishing("Tuning your thresholds…")
        val scores = VoiceMath.leaveOneOut(enrollEmbeddings)
        val thresholds = VoiceMath.tune(enrollEmbeddings)
        _enroll.value = EnrollState.Finishing("Checking whether this phone can transcribe Dhruv's recordings on-device…")
        // Probe on-device transcription with a sentence whose text we know.
        val onDevice = Transcriber.onDevice(app, enrollAudio[1])?.let { Challenge.roughlySays(it, Challenge.ENROLL_SENTENCES[1]) } == true
        val profile = VoiceProfile(enrollEmbeddings.toList(), thresholds, scores, onDevice, System.currentTimeMillis())
        VoiceProfile.save(app, profile)
        _voice.value = profile
        enrollAudio.clear()
        _enroll.value = EnrollState.Done(profile)
    }

    /** Call only after BiometricGate succeeded. */
    fun setAcceptThreshold(accept: Float) {
        val p = _voice.value ?: return
        val updated = p.copy(thresholds = VoiceMath.Thresholds.forAccept(accept))
        VoiceProfile.save(getApplication(), updated)
        _voice.value = updated
    }

    /** Call only after BiometricGate succeeded. */
    fun deleteVoice() {
        VoiceProfile.delete(getApplication())
        _voice.value = null
    }

    sealed interface VoiceTest {
        data object Idle : VoiceTest
        data class Recording(val level: Float) : VoiceTest
        data class Result(val check: VoiceCheck) : VoiceTest
        data class Error(val message: String) : VoiceTest
    }

    private val _voiceTest = MutableStateFlow<VoiceTest>(VoiceTest.Idle)
    val voiceTest: StateFlow<VoiceTest> = _voiceTest.asStateFlow()

    /** "Test a voice": anyone speaks; shows the score against the owner's profile. Changes nothing. */
    fun testVoice() {
        val p = _voice.value ?: return
        recordJob = viewModelScope.launch {
            _voiceTest.value = VoiceTest.Recording(0f)
            _voiceTest.value = try {
                val pcm = VoiceRecorder.record(maxMs = 8_000, onLevel = { _voiceTest.value = VoiceTest.Recording(it) })
                val score = p.score(SpeakerVerifier.embed(getApplication(), pcm))
                VoiceTest.Result(VoiceCheck(score, VoiceMath.verdict(score, p.thresholds), p.thresholds))
            } catch (e: VoiceRecorder.RecordingException) {
                VoiceTest.Error(e.message ?: "Recording failed")
            } catch (e: SpeakerVerifier.TooShortException) {
                VoiceTest.Error(e.message ?: "Too short")
            }
        }
    }

    private var recordJob: Job? = null
}
