package com.sahruday.dhruv.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.security.BiometricGate
import com.sahruday.dhruv.security.OwnerState

sealed interface Screen {
    data object Tabs : Screen
    data class Edit(val task: Task?) : Screen
}

/**
 * Intro → fingerprint → tabs (Dhruv, Today, Calendar, Settings). The mic on Today opens the chat and listens.
 * The intro plays on every cold start; later owner rechecks (force-stop, expired key) go straight to the fingerprint.
 */
@Composable
fun DhruvRoot(activity: FragmentActivity, newTaskRequests: Int, serverAddress: String?, onServerAddressHandled: () -> Unit) {
    val context = LocalContext.current
    val vm: DhruvViewModel = viewModel()
    val homeVm: HomeViewModel = viewModel()
    val chat: ChatViewModel = hiltViewModel()
    val recheck by vm.recheck.collectAsState()
    var unlocked by rememberSaveable { mutableStateOf(false) }
    var screen by remember { mutableStateOf<Screen>(Screen.Tabs) }
    var tab by rememberSaveable { mutableStateOf(Tab.ASSISTANT) }
    var listenAfterUnlock by rememberSaveable { mutableStateOf(false) }

    fun talk() {
        screen = Screen.Tabs
        tab = Tab.ASSISTANT
        chat.listen()
    }

    // "Hey Dhruv" shortcut or the phone's assistant gesture: open the chat and start listening (after the fingerprint if locked).
    LaunchedEffect(newTaskRequests) {
        if (newTaskRequests > 0) {
            if (unlocked && recheck == null) talk() else listenAfterUnlock = true
        }
    }

    if (!unlocked || recheck != null) {
        IntroScreen(
            activity = activity,
            skipIntro = unlocked || listenAfterUnlock,
            onVerified = {
                vm.ownerConfirmed { err -> if (err != null) Toast.makeText(context, err, Toast.LENGTH_LONG).show() }
            },
            onOpen = {
                unlocked = true
                if (listenAfterUnlock) {
                    listenAfterUnlock = false
                    talk()
                }
            },
        )
        return
    }

    // A new server address sent from the PC over USB.
    LaunchedEffect(serverAddress) {
        val url = serverAddress ?: return@LaunchedEffect
        fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        BiometricGate.confirm(
            activity = activity,
            title = "Use this server address?",
            subtitle = url,
            onSuccess = {
                onServerAddressHandled()
                val error = vm.saveServerSettings(url, vm.serverToken, vm.homeZone)
                if (error != null) toast(error) else vm.testServer(::toast)
            },
            onBlocked = { onServerAddressHandled(); toast(it) },
            onCancel = onServerAddressHandled,
        )
    }

    val home by homeVm.state.collectAsState()
    var health by remember { mutableStateOf(SetupHealth.check(context)) }
    LifecycleResumeEffect(Unit) {
        health = SetupHealth.check(context)
        homeVm.tick()
        vm.refresh()
        onPauseOrDispose { }
    }
    BackHandler(enabled = screen != Screen.Tabs || tab != Tab.ASSISTANT) {
        if (screen != Screen.Tabs) screen = Screen.Tabs else tab = Tab.ASSISTANT
    }

    // The manual editor saves without asking again, so opening it needs a fresh owner session.
    fun openEditor(task: Task?) {
        if (vm.ownerSessionFresh) {
            screen = Screen.Edit(task)
        } else {
            BiometricGate.confirm(
                activity = activity,
                title = if (task == null) "New reminder" else "Edit \u201C${task.title}\u201D",
                onSuccess = {
                    OwnerState.biometricPassed(activity)
                    screen = Screen.Edit(task)
                },
                onBlocked = { Toast.makeText(activity, it, Toast.LENGTH_LONG).show() },
            )
        }
    }
    val requestDelete: (Task) -> Unit = { task ->
        BiometricGate.confirm(
            activity = activity,
            title = "Delete \"${task.title}\"?",
            onSuccess = { vm.delete(task.id) },
            onBlocked = { Toast.makeText(context, it, Toast.LENGTH_LONG).show() },
        )
    }

    when (val s = screen) {
        Screen.Tabs -> TabScaffold(tab, onSelect = { tab = it }) {
            when (tab) {
                Tab.ASSISTANT -> ChatScreen(chat, activity)
                Tab.TODAY -> HomeScreen(
                    state = home,
                    alarmsHealthy = health.allGood,
                    onFixAlarms = { tab = Tab.SETTINGS },
                    onMic = ::talk,
                    onOpenTask = { openEditor(it) },
                    onDone = { vm.markDone(it.id) },
                    onDelete = requestDelete,
                )
                Tab.CALENDAR -> CalendarScreen(home, onOpenTask = { openEditor(it) }, onDone = { vm.markDone(it.id) }, onDelete = requestDelete)
                Tab.SETTINGS -> SetupScreen(vm = vm, chat = chat, activity = activity, onNewReminder = { openEditor(null) })
            }
        }
        is Screen.Edit -> EditTaskScreen(vm = vm, existing = s.task, onClose = { screen = Screen.Tabs })
    }
}
