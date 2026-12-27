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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import ru.podyom.app
import ru.podyom.core.RingingTarget
import ru.podyom.core.RunState
import ru.podyom.core.ringKey
import ru.podyom.data.TechnicalEvent
import ru.podyom.ui.PodyomTheme
import ru.podyom.ui.SetSystemBarAppearance
import ru.podyom.wakecheck.CheckRoute

class RingingActivity : ComponentActivity() {
    companion object {
        fun open(context: Context, runId: String): Intent = Intent(context, RingingActivity::class.java)
            .putExtra("runId", runId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }

    private val vm by viewModels<RingingViewModel> { ViewModelProvider.AndroidViewModelFactory(application) }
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
            val id = request.getStringExtra("runId").orEmpty()
            val requested = RingingTarget(id, CheckRoute.from(request)?.key)
            // Keep the live snapshot through new intents. A stale notification must not
            // unmount an in-progress mission while Room switches the history row.
            val query = remember(id) { vm.observeRuns(id).map { id to it } }
            val snapshot by query.collectAsStateWithLifecycle(initialValue = null)
            val loaded = snapshot?.second
            val runs = loaded.orEmpty()
            var now by remember(loaded) { mutableLongStateOf(System.currentTimeMillis()) }
            val presentationTime = maxOf(now, System.currentTimeMillis())
            val target = requested.resolve(runs, presentationTime)
            val current = runs.firstOrNull { it.id == target.runId }
            val deadline = current?.takeIf { it.state == RunState.WAKE_CHECK_ACTIVE }?.deadline
            LaunchedEffect(loaded, deadline) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    now = System.currentTimeMillis()
                    while (deadline != null && now < deadline) {
                        delay(deadline - now)
                        now = System.currentTimeMillis()
                    }
                }
            }
            // Follow the selected occurrence through its own waiting/result states and
            // recreation, even if Android never launched a second full-screen intent.
            if (target != requested && snapshot?.first == id && current != null) {
                SideEffect {
                    val next = target.check?.let { CheckRoute(it, current.version, "active").intent(this) }
                        ?: open(this, target.runId)
                    receive(next, opened = false)
                }
            }
            val settings = if (unlocked) app.settings.flow.collectAsStateWithLifecycle(initialValue = null).value else null
            val light = if (settings == null || settings.systemTheme) !androidx.compose.foundation.isSystemInDarkTheme() else settings.light
            SetSystemBarAppearance(window, light)
            PodyomTheme(light) {
                val missions = rememberSaveableStateHolder()
                val episode = current?.takeIf { it.state == RunState.MISSION_RUNNING }?.ringKey
                val screen = @Composable {
                    key(target, current?.ringKey) {
                        RingingScreen(target, vm, loaded, unlocked, ::updateUnlockState, onClose = { finish() },
                            now = presentationTime, clock24 = settings?.clock24 ?: true)
                    }
                }
                if (episode == null) screen()
                else missions.SaveableStateProvider(episode.toString(), screen)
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
        // Keep the launch intent's identity stable for Android and lifecycle observers.
        // The current route is separate and is restored from ringingRequest.
        request = intent
        wakeRoute = CheckRoute.from(intent)
        wakeRoute?.takeIf { opened && it.source == "notification" }
            ?.let { app.journal.report(TechnicalEvent.NOTIFICATION_OPENED, it.key.runId, it.version, it.source) }
    }
}
