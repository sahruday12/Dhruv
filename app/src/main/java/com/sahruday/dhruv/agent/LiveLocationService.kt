package com.sahruday.dhruv.agent

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Opens WhatsApp's own "Share live location" screen. WhatsApp offers no intent for it, so this presses
 * Attach → Location → Share live location, and stops there: the owner picks how long and presses send.
 *
 * It only sees WhatsApp (res/xml/live_location_service.xml), does nothing unless [start] was called for a request
 * in the last [TIMEOUT_MS], and presses nothing until the open chat's title is the requested contact.
 * It never stores or sends anything it sees.
 */
class LiveLocationService : AccessibilityService() {
    private data class Job(val pkg: String, val name: String, val digits: String, val until: Long, val step: Step = Step.ATTACH)
    private enum class Step { ATTACH, LOCATION, SHARE }

    private val handler = Handler(Looper.getMainLooper())
    private var job: Job? = null
    private val tick = object : Runnable {
        override fun run() {
            val j = job ?: return
            job = if (SystemClock.elapsedRealtime() > j.until) null else runCatching { advance(j) }.getOrDefault(j)
            if (job != null) handler.postDelayed(this, POLL_MS)
        }
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        job = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        job = null
    }

    private fun begin(j: Job) {
        handler.removeCallbacks(tick)
        job = j
        handler.postDelayed(tick, POLL_MS)
    }

    /** One look at the screen. Returns the job to continue with, or null when finished. */
    private fun advance(j: Job): Job? {
        val root = rootInActiveWindow ?: return j
        if (root.packageName?.toString() != j.pkg) return j
        return when (j.step) {
            Step.ATTACH -> {
                val title = byId(root, j.pkg, "conversation_contact_name")?.text?.toString()
                if (title == null || !titleMatches(title, j.name, j.digits)) return j
                val attach = byId(root, j.pkg, "input_attach_button") ?: byLabel(root, "Attach")
                if (press(attach)) j.copy(step = Step.LOCATION) else j
            }
            Step.LOCATION -> if (press(byLabel(root, "Location"))) j.copy(step = Step.SHARE) else j
            Step.SHARE -> {
                val share = byId(root, j.pkg, "live_location_btn")
                    ?: byLabel(root, "Share live location")
                    ?: byLabel(root, "Share or request live location")
                if (press(share)) null else j
            }
        }
    }

    private fun byId(root: AccessibilityNodeInfo, pkg: String, id: String): AccessibilityNodeInfo? =
        root.findAccessibilityNodeInfosByViewId("$pkg:id/$id").firstOrNull { it.isVisibleToUser }

    /** Exact label only: the search also returns partial matches such as "Live location ended" in the chat. */
    private fun byLabel(root: AccessibilityNodeInfo, label: String): AccessibilityNodeInfo? =
        root.findAccessibilityNodeInfosByText(label).firstOrNull {
            it.isVisibleToUser && (it.text?.toString().equals(label, true) || it.contentDescription?.toString().equals(label, true))
        }

    private fun press(node: AccessibilityNodeInfo?): Boolean {
        var n = node
        while (n != null) {
            if (n.isClickable) return n.isEnabled && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            n = n.parent
        }
        return false
    }

    companion object {
        private const val POLL_MS = 350L
        private const val TIMEOUT_MS = 40_000L

        @Volatile private var instance: LiveLocationService? = null

        /** Turned on by the owner in Settings → Accessibility. */
        val isOn: Boolean get() = instance != null

        fun start(pkg: String, name: String, digits: String) {
            val s = instance ?: return
            s.handler.post { s.begin(Job(pkg, name, digits, SystemClock.elapsedRealtime() + TIMEOUT_MS)) }
        }

        /** The chat title is the saved contact name, or the phone number for someone who isn't saved. */
        internal fun titleMatches(title: String, name: String, digits: String): Boolean {
            val t = title.trim()
            if (t.isEmpty()) return false
            if (t == name.trim()) return true
            val a = Contacts.normalize(t)
            if (a.isNotEmpty() && a == Contacts.normalize(name)) return true
            val shown = t.filter { it.isDigit() }
            return shown.length >= 10 && t.none { it.isLetter() } && shown == digits
        }
    }
}
