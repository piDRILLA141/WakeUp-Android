package ru.podyom.ringing

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.podyom.app
import ru.podyom.core.RingingPriority
import ru.podyom.data.TechnicalEvent
import ru.podyom.ui.PodyomTheme
import ru.podyom.ui.SetSystemBarAppearance
import ru.podyom.wakecheck.CheckRoute

class RingingActivity : ComponentActivity() {
    private val vm by viewModels<RingingViewModel>()
    private var request by mutableStateOf(Intent())
    private var unlocked by mutableStateOf(false)
    private var wakeRoute: CheckRoute? = null
    private var watchingUnlock = false
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { updateUnlockState() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        updateUnlockState()
        val restored = savedInstanceState?.let { BundleCompat.getParcelable(it, "ringingRequest", Intent::class.java) }
        receive(restored ?: intent, opened = savedInstanceState == null)
        wakeRoute?.let { vm.recordRoute(it, TechnicalEvent.WAKE_ACTIVITY_CREATED) }
        setContent {
            val route = CheckRoute.from(request)
            val id = request.getStringExtra("runId").orEmpty()
            val loaded = key(id) {
                val runs = remember(id) { vm.observeRuns(id) }
                runs.collectAsStateWithLifecycle(initialValue = null).value
            }
            val active = if (request.getBooleanExtra("followRinging", false))
                RingingPriority.next(loaded.orEmpty())?.id ?: id else id
            val settings = if (unlocked) app.settings.flow.collectAsStateWithLifecycle(initialValue = null).value else null
            val light = if (settings == null || settings.systemTheme) !androidx.compose.foundation.isSystemInDarkTheme() else settings.light
            SetSystemBarAppearance(window, light)
            PodyomTheme(light) {
                key(route?.key, active) {
                    RingingScreen(active, vm, loaded, unlocked, ::updateUnlockState, onClose = { finish() }, route = route, clock24 = settings?.clock24 ?: true,
                        openRing = { nextId -> receive(Intent().putExtra("runId", nextId), opened = false) })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent, opened = true)
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            wakeRoute?.let { vm.recordRoute(it, TechnicalEvent.WAKE_ACTIVITY_RESUMED) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putParcelable("ringingRequest", request)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        updateUnlockState()
        wakeRoute?.let { vm.recordRoute(it, TechnicalEvent.WAKE_ACTIVITY_RESUMED) }
    }

    override fun onStart() {
        super.onStart()
        if (!app.unlocked) {
            ContextCompat.registerReceiver(this, unlockReceiver, IntentFilter(Intent.ACTION_USER_UNLOCKED), ContextCompat.RECEIVER_NOT_EXPORTED)
            watchingUnlock = true
        }
        updateUnlockState()
    }

    override fun onStop() {
        if (watchingUnlock) {
            unregisterReceiver(unlockReceiver)
            watchingUnlock = false
        }
        super.onStop()
    }

    private fun updateUnlockState() { unlocked = app.unlocked }

    private fun receive(intent: Intent, opened: Boolean) {
        setIntent(intent)
        request = intent
        wakeRoute = CheckRoute.from(intent)
        wakeRoute?.takeIf { opened && it.source == "notification" }
            ?.let { app.journal.report(TechnicalEvent.NOTIFICATION_OPENED, it.key.runId, it.version, it.source) }
    }
}
