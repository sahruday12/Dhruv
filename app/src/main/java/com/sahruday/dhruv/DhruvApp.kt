package com.sahruday.dhruv

import android.app.Application
import com.sahruday.dhruv.alarm.AlarmEngine
import com.sahruday.dhruv.notify.Notifier
import com.sahruday.dhruv.security.OwnerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@dagger.hilt.android.HiltAndroidApp
class DhruvApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        // Phase 4: decide whether a fresh fingerprint is needed (reinstall, force-stop, new fingerprint).
        OwnerState.onProcessStart(this)
        // Any process start re-arms alarms, which covers OEM kills that cleared them.
        appScope.launch { AlarmEngine.reconcile(this@DhruvApp) }
    }
}
