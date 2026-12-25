package com.sahruday.dhruv.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.tts.TextToSpeech
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sahruday.dhruv.agent.Agent
import com.sahruday.dhruv.agent.AssistantSettings
import com.sahruday.dhruv.agent.ConfirmCard
import com.sahruday.dhruv.agent.ToolContext
import com.sahruday.dhruv.agent.ToolRegistry
import com.sahruday.dhruv.data.DhruvDatabase
import com.sahruday.dhruv.data.Fact
import com.sahruday.dhruv.data.Prefs
import com.sahruday.dhruv.net.AgentApi
import com.sahruday.dhruv.net.ApiException
import com.sahruday.dhruv.net.DhruvApi
import com.sahruday.dhruv.security.GatePolicy
import com.sahruday.dhruv.security.OwnerState
import com.sahruday.dhruv.security.RequestSigning
import com.sahruday.dhruv.voice.SpeakerVerifier
import com.sahruday.dhruv.voice.Transcriber
import com.sahruday.dhruv.voice.VoiceMath
import com.sahruday.dhruv.voice.VoiceProfile
import com.sahruday.dhruv.voice.VoiceRecorder
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

/** One line in the chat. */
data class ChatLine(val id: Long, val kind: Kind, val text: String) {
    enum class Kind { OWNER, DHRUV, ACTION, ERROR }
}

sealed interface ChatPhase {
    data object Idle : ChatPhase
    data class Listening(val level: Float) : ChatPhase
    data class Working(val status: String) : ChatPhase
}

/** A pending owner decision the screen must show. */
sealed interface ChatPrompt {
    /** Tap (or fingerprint) on the action card. */
    class Approve(val card: ConfirmCard, val answer: CompletableDeferred<Boolean>) : ChatPrompt
    /** Runtime permissions for a tool. */
    class Permissions(val permissions: List<String>, val answer: CompletableDeferred<Boolean>) : ChatPrompt
    /** Someone else's voice: the "personal AI" popup. The owner can override with a fingerprint. */
    data object Intruder : ChatPrompt
    /** Borderline voice match, or the device key needs a fresh fingerprint before Dhruv can sign. */
    data class Fingerprint(val reason: String) : ChatPrompt
}

/**
 * The assistant screen's state: voice check, the agent loop, confirmations, permissions and speech.
 * Nothing is sent to the server until the voice in the recording matched the owner (or a fingerprint passed).
 */
@HiltViewModel
class ChatViewModel @Inject constructor(
    @ApplicationContext private val app: Context,
    private val prefs: Prefs,
    private val settings: AssistantSettings,
    private val registry: ToolRegistry,
    private val db: DhruvDatabase,
) : ViewModel() {

    private val ids = AtomicLong()
    private val _lines = MutableStateFlow<List<ChatLine>>(emptyList())
    val lines: StateFlow<List<ChatLine>> = _lines.asStateFlow()

    /** The answer streaming in right now (shown under the last line). */
    private val _streaming = MutableStateFlow("")
    val streaming: StateFlow<String> = _streaming.asStateFlow()

    private val _phase = MutableStateFlow<ChatPhase>(ChatPhase.Idle)
    val phase: StateFlow<ChatPhase> = _phase.asStateFlow()

    private val _prompt = MutableStateFlow<ChatPrompt?>(null)
    val prompt: StateFlow<ChatPrompt?> = _prompt.asStateFlow()

    val assistantSettings: StateFlow<AssistantSettings.Values> =
        settings.values.stateIn(viewModelScope, SharingStarted.Eagerly, AssistantSettings.Values())

    /** Things Dhruv was asked to remember (Settings). */
    val facts: StateFlow<List<Fact>> =
        db.factDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Call only after BiometricGate succeeded. */
    fun forget(id: Long) = viewModelScope.launch { db.factDao().delete(id) }

    /** Conversation sent to the model; kept for follow-ups until "New chat". */
    private val conversation = JSONArray()
    private var job: Job? = null
    private var pendingVoice: ShortArray? = null
    private var pendingText: String? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false

    init {
        tts = TextToSpeech(app) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) tts?.language = Locale.forLanguageTag("en-IN")
        }
        viewModelScope.launch { runCatching { SpeakerVerifier.warmUp(app) } }
    }

    override fun onCleared() {
        tts?.shutdown()
        _prompt.value.let { p ->
            if (p is ChatPrompt.Approve) p.answer.complete(false)
            if (p is ChatPrompt.Permissions) p.answer.complete(false)
        }
    }

    private fun add(kind: ChatLine.Kind, text: String) {
        _lines.update { it + ChatLine(ids.incrementAndGet(), kind, text) }
    }

    fun newChat() {
        cancel()
        conversation.let { c -> while (c.length() > 0) c.remove(0) }
        _lines.value = emptyList()
    }

    fun cancel() {
        if (_phase.value != ChatPhase.Idle) add(ChatLine.Kind.ACTION, "Stopped.")
        job?.cancel()
        tts?.stop()
        _prompt.value = null
        pendingVoice = null
        pendingText = null
        _streaming.value = ""
        _phase.value = ChatPhase.Idle
    }

    fun setMode(smart: Boolean) = viewModelScope.launch {
        settings.setMode(if (smart) AssistantSettings.MODE_SMART else AssistantSettings.MODE_FAST)
    }

    fun setSpeak(on: Boolean) = viewModelScope.launch { settings.setSpeak(on) }

    fun setHomeCity(city: String) = viewModelScope.launch { if (city.isNotBlank()) settings.setHomeCity(city) }

    // --- Input ---

    fun send(text: String) {
        val t = text.trim()
        if (t.isEmpty() || _phase.value != ChatPhase.Idle) return
        tts?.stop()
        add(ChatLine.Kind.OWNER, t)
        start(t)
    }

    /** Records the command, checks the voice in that same recording, then transcribes and runs it. */
    fun listen() {
        if (_phase.value != ChatPhase.Idle) return
        tts?.stop()
        if (ContextCompat.checkSelfPermission(app, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            job = viewModelScope.launch {
                if (askPermissions(listOf(android.Manifest.permission.RECORD_AUDIO))) listen()
                else add(ChatLine.Kind.ERROR, "Dhruv needs the microphone to hear you.")
            }
            return
        }
        launchRequest {
            _phase.value = ChatPhase.Listening(0f)
            val pcm = try {
                VoiceRecorder.record(onLevel = { lvl -> if (_phase.value is ChatPhase.Listening) _phase.value = ChatPhase.Listening(lvl) })
            } catch (e: VoiceRecorder.RecordingException) {
                fail(e.message ?: "Recording failed.")
                return@launchRequest
            }
            _phase.value = ChatPhase.Working("Checking your voice…")
            val profile = VoiceProfile.load(app)
            val verdict = try {
                profile?.let { VoiceMath.verdict(it.score(SpeakerVerifier.embed(app, pcm)), it.thresholds) }
            } catch (e: SpeakerVerifier.TooShortException) {
                fail(e.message ?: "Too short.")
                return@launchRequest
            }
            val gate = GatePolicy.decide(
                action = GatePolicy.Action.CREATE,
                input = GatePolicy.Input.VOICE,
                verdict = verdict,
                recheck = OwnerState.recheck.value,
                voiceEnrolled = profile != null,
                ownerSessionFresh = OwnerState.sessionFresh,
            )
            when (gate) {
                GatePolicy.Gate.Allow -> transcribeAndRun(pcm)
                // Someone else: nothing is transcribed or sent.
                is GatePolicy.Gate.Deny -> hold(pcm, ChatPrompt.Intruder)
                is GatePolicy.Gate.NeedBiometric -> hold(pcm, ChatPrompt.Fingerprint("Confirm it's you"))
            }
        }
    }

    private fun hold(pcm: ShortArray, prompt: ChatPrompt) {
        pendingVoice = pcm
        _phase.value = ChatPhase.Idle
        _prompt.value = prompt
    }

    private suspend fun transcribeAndRun(pcm: ShortArray) {
        _phase.value = ChatPhase.Working("Listening back…")
        val text = try {
            val local = if (VoiceProfile.load(app)?.onDeviceStt != false) Transcriber.onDevice(app, pcm) else null
            local ?: DhruvApi(prefs.serverUrl, prefs.serverToken, prefs.deviceId).transcribe(VoiceRecorder.toWav(pcm))
        } catch (e: ApiException.NeedsAuth) {
            hold(pcm, ChatPrompt.Fingerprint("Confirm it's you"))
            return
        } catch (e: ApiException) {
            fail(handle(e))
            return
        }.trim()
        if (text.isEmpty()) {
            fail("I couldn't make out a request. Try again.")
            return
        }
        add(ChatLine.Kind.OWNER, text)
        run(text)
    }

    // --- Prompts ---

    /** The owner tapped Confirm/Cancel on an action card (fingerprint already checked by the screen if needed). */
    fun answerApproval(approved: Boolean) {
        (_prompt.value as? ChatPrompt.Approve)?.let {
            _prompt.value = null
            it.answer.complete(approved)
        }
    }

    fun answerPermissions(granted: Boolean) {
        (_prompt.value as? ChatPrompt.Permissions)?.let {
            _prompt.value = null
            it.answer.complete(granted)
        }
    }

    /** The intruder popup: plain OK discards the recording. */
    fun dismissIntruder() {
        pendingVoice = null
        _prompt.value = null
    }

    /** A fingerprint passed (intruder override, borderline voice, or key re-auth): continue what was waiting. */
    fun fingerprintPassed() {
        OwnerState.biometricPassed(app)
        _prompt.value = null
        val voice = pendingVoice
        val text = pendingText
        pendingVoice = null
        pendingText = null
        when {
            voice != null -> launchRequest { transcribeAndRun(voice) }
            text != null -> start(text)
        }
    }

    fun fingerprintFailed(message: String?) {
        _prompt.value = null
        pendingVoice = null
        pendingText = null
        message?.let { add(ChatLine.Kind.ERROR, it) }
    }

    private suspend fun askPermissions(permissions: List<String>): Boolean {
        val missing = permissions.filter { ContextCompat.checkSelfPermission(app, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return true
        val answer = CompletableDeferred<Boolean>()
        _prompt.value = ChatPrompt.Permissions(missing, answer)
        return answer.await()
    }

    // --- The agent loop ---

    private fun start(text: String) = launchRequest { run(text) }

    /** One request at a time: a stopped one finishes undoing its part of the conversation before the next begins. */
    private fun launchRequest(block: suspend () -> Unit) {
        val previous = job
        job = viewModelScope.launch {
            previous?.join()
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                flushStreaming()
                fail("Something went wrong (${e.javaClass.simpleName}). Try again.")
            }
        }
    }

    private suspend fun run(text: String) {
        if (!prefs.isServerConfigured) {
            fail("Set the server address and token in Settings first.")
            return
        }
        // The Keystore key only signs within 30 minutes of a fingerprint: check before anything runs.
        if (RequestSigning.headers(prefs.deviceId, "POST", "/agent", ByteArray(0)) is RequestSigning.Headers.NeedsAuth) {
            pendingText = text
            _phase.value = ChatPhase.Idle
            _prompt.value = ChatPrompt.Fingerprint("Confirm it's you")
            return
        }
        val values = settings.current()
        val api = AgentApi(prefs.serverUrl, prefs.serverToken, prefs.deviceId)
        val agent = Agent(
            step = { system, contents, functions, onText -> api.step(values.mode, system, contents, functions, onText) },
            tools = registry.tools,
        )
        val system = Agent.systemPrompt(
            now = ZonedDateTime.now(),
            locale = Locale.getDefault(),
            homeZone = prefs.homeZone,
            homeCity = values.homeCity,
            facts = db.factDao().all().map { it.text },
        )
        _phase.value = ChatPhase.Working("Thinking…")
        val toolCtx = object : ToolContext {
            override val context: Context = app
            override suspend fun requestPermissions(permissions: List<String>) = askPermissions(permissions)
            override fun startActivity(intent: Intent) {
                try {
                    app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: ActivityNotFoundException) {
                    throw IllegalStateException("No app on this phone can do that.")
                }
            }
            override suspend fun webSearch(query: String): JSONObject = api.search(query)
        }
        val listener = object : Agent.Listener {
            override fun onText(delta: String) {
                _streaming.update { it + delta }
            }
            override fun onTool(name: String, args: JSONObject) {
                flushStreaming()
                _phase.value = ChatPhase.Working(toolStatus(name))
            }
            override suspend fun approve(card: ConfirmCard): Boolean {
                val answer = CompletableDeferred<Boolean>()
                _prompt.value = ChatPrompt.Approve(card, answer)
                if (values.speak) say(card.title)
                return answer.await()
            }
            override fun onToolResult(name: String, result: JSONObject) {
                val status = result.optString("status")
                val message = result.optString("message")
                if (status == "ok" && message.isNotEmpty()) add(ChatLine.Kind.ACTION, message)
                if (status == "cancelled") add(ChatLine.Kind.ACTION, "Cancelled.")
                _phase.value = ChatPhase.Working("Thinking…")
            }
        }
        try {
            val result = agent.run(conversation, text, system, toolCtx, listener)
            _streaming.value = ""
            add(ChatLine.Kind.DHRUV, result.text)
            if (values.speak) say(result.text)
        } catch (e: ApiException) {
            flushStreaming()
            fail(handle(e))
        } finally {
            _phase.value = ChatPhase.Idle
        }
    }

    /** Reads [text] aloud, in Hindi or Telugu when it's written in that script. */
    private fun say(text: String) {
        val t = tts?.takeIf { ttsReady } ?: return
        val tag = when {
            text.any { it in '\u0900'..'\u097F' } -> "hi-IN"
            text.any { it in '\u0C00'..'\u0C7F' } -> "te-IN"
            else -> "en-IN"
        }
        t.language = Locale.forLanguageTag(tag)
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "dhruv")
    }

    private fun flushStreaming() {
        val s = _streaming.value.trim()
        _streaming.value = ""
        if (s.isNotEmpty()) add(ChatLine.Kind.DHRUV, s)
    }

    private fun handle(e: ApiException): String = when (e) {
        is ApiException.NeedsAuth -> {
            OwnerState.requireRecheck(app, "Confirm it's you to keep using Dhruv")
            "Confirm it's you with your fingerprint, then try again."
        }
        is ApiException.NeedsSetup -> {
            OwnerState.setRegisteredKey(app, null)
            OwnerState.requireRecheck(app, "Set up this phone as the owner again")
            e.message ?: "Set up this phone as the owner device first."
        }
        else -> e.message ?: "Something went wrong."
    }

    private fun fail(message: String) {
        _phase.value = ChatPhase.Idle
        add(ChatLine.Kind.ERROR, message)
    }

    private fun toolStatus(name: String): String = when (name) {
        "call_contact" -> "Finding the contact…"
        "send_sms", "send_whatsapp" -> "Preparing the message…"
        "share_live_location" -> "Opening WhatsApp…"
        "share_location" -> "Finding your location…"
        "web_search" -> "Searching the web…"
        "get_weather" -> "Checking the weather…"
        "create_reminder" -> "Saving the reminder…"
        "list_reminders", "read_calendar" -> "Checking your schedule…"
        else -> "Working…"
    }
}
