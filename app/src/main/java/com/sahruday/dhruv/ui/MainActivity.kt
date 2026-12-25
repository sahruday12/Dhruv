package com.sahruday.dhruv.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.fragment.app.FragmentActivity
import com.sahruday.dhruv.ui.theme.DhruvTheme
import dagger.hilt.android.AndroidEntryPoint

/** FragmentActivity (not just ComponentActivity) because BiometricPrompt needs one. */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    /** Bumped each time the "Hey Dhruv" shortcut or the assistant gesture asks Dhruv to listen. */
    private val newTaskRequests = mutableIntStateOf(0)

    /** Server address sent from the PC over USB, waiting for the owner's fingerprint. */
    private val serverAddress = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dhruv is always dark: light status/navigation bar icons.
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        if (savedInstanceState == null && wantsToTalk(intent)) newTaskRequests.intValue++
        if (savedInstanceState == null) serverAddress.value = addressFromPc(intent)
        setContent {
            DhruvTheme {
                DhruvRoot(activity = this, newTaskRequests = newTaskRequests.intValue, serverAddress = serverAddress.value, onServerAddressHandled = { serverAddress.value = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (wantsToTalk(intent)) newTaskRequests.intValue++
        addressFromPc(intent)?.let { serverAddress.value = it }
    }

    private fun wantsToTalk(intent: Intent?): Boolean =
        intent?.action == ACTION_NEW_TASK || intent?.action == Intent.ACTION_ASSIST

    /** Only trusted through the adb-only alias (see the manifest); the extra is ignored on a normal launch. */
    private fun addressFromPc(intent: Intent?): String? =
        if (intent?.component?.className == ADDRESS_ALIAS) intent.getStringExtra("url")?.trim()?.ifEmpty { null } else null

    companion object {
        private const val ADDRESS_ALIAS = "com.sahruday.dhruv.ui.SetServerAddress"
        const val ACTION_NEW_TASK = "com.sahruday.dhruv.action.NEW_TASK"
    }
}
