package ru.podyom.ringing

import android.app.NotificationManager
import android.app.Service
import android.content.*
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.podyom.alarm.AlarmNotifications
import ru.podyom.app
import ru.podyom.core.*
import ru.podyom.data.TechnicalEvent
import ru.podyom.data.enhancedChecks
import ru.podyom.wakecheck.WakeCheckOverlay

class RingingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var audio: AlarmAudio
    private lateinit var overlay: WakeCheckOverlay
    private var activeRing: AlarmRun? = null
    private var overlayStatus = false
    private var lastStartId = 0
    private var foregroundAttached = false
    private var expiration: Job? = null
    private var expiresAt: Long? = null
    private var observer: Job? = null
    private val commands = Mutex()
    private var inFlight = 0
    private var lock: PowerManager.WakeLock? = null
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            scope.launch {
                commands.withLock {
                    if (intent.action == Intent.ACTION_SCREEN_OFF) app.engine.leaveMissions()
                    refresh()
                }
            }
        }
    }

    private fun ensureForeground() {
        if (foregroundAttached) return
        ServiceCompat.startForeground(this, AlarmNotifications.SERVICE_ID, AlarmNotifications.ringing(this),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED else 0)
        foregroundAttached = true
    }

    override fun onCreate() {
        super.onCreate()
        ensureForeground()
        audio = AlarmAudio(this, scope) { id, signal ->
            val active = activeRing
            if (active != null && id == active.id) {
                app.engine.recordAudio(id, active.version, signal)
                signal.detail?.let { AlarmNotifications.audioFailure(this, id, it) }
                if (signal == AudioSignal.PLAYBACK_STARTED &&
                    getSystemService(android.media.AudioManager::class.java).getStreamVolume(android.media.AudioManager.STREAM_ALARM) > 0) {
                    AlarmNotifications.clearAudioFailure(this)
                }
            }
        }
        overlay = WakeCheckOverlay(this, scope)
        scope.launch {
            app.ringingVisible.drop(1).collect { visible ->
                if (!visible) commands.withLock { app.engine.leaveMissions() }
            }
        }
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "podyom:dispatch").apply {
            setReferenceCounted(false)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A new delivery can still reach this instance between stopSelf and onDestroy.
        ensureForeground()
        lastStartId = startId
        lock?.acquire(30_000)
        inFlight++
        scope.launch {
            commands.withLock {
                try {
                    try {
                        if (intent == null) {
                            app.engine.restore(recoverSound = false)
                        } else {
                            val id = intent.getStringExtra("runId")
                            if (id != null) {
                                val version = intent.getIntExtra("version", -1)
                                if (intent.getBooleanExtra("confirmWake", false)) app.engine.confirmCheck(id, expectedVersion = version)
                                else app.engine.event(id, version)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AlarmNotifications.failure(this@RingingService, e.message ?: "Ошибка обработки события")
                    } finally {
                        inFlight--
                    }
                    if (observer == null) observe()
                    refresh()
                } finally {
                    if (inFlight == 0) releaseDispatchLock()
                }
            }
        }
        return START_STICKY
    }

    private fun observe() {
        observer = scope.launch {
            combine(app.runtime.dao().observeRingingRuns("").distinctUntilChanged(), app.foreground) { _, _ -> Unit }
                .collect { commands.withLock { refresh() } }
        }
    }

    private suspend fun refresh() {
        var runs = app.engine.snapshot()
        val elapsedNow = SystemClock.elapsedRealtime()
        if (runs.any { it.sounding && elapsedNow >= app.engine.ringExpiresElapsed(it) }) {
            app.engine.expireRings()
            runs = app.engine.snapshot()
        }
        val selected = RingingPriority.next(runs)
        val check = nextActiveCheck(runs, System.currentTimeMillis())
        watchExpiration(runs)
        overlay.refresh(check, app.foreground.value)

        if (selected == null) {
            if (activeRing != null) {
                audio.stop()
                app.setAlarmAudioActive(false)
                activeRing = null
                AlarmNotifications.clearAudioFailure(this)
            }
            if (inFlight > 0) return
            // The tagged check notification and exact deadline already survive this service.
            // Only the optional system overlay needs a running foreground service.
            if (check != null && enhancedChecks(this) && android.provider.Settings.canDrawOverlays(this)) {
                if (!overlayStatus) {
                    overlayStatus = true
                    notifications.notify(AlarmNotifications.SERVICE_ID, AlarmNotifications.overlayStatus(this))
                }
            } else if (foregroundAttached) {
                overlayStatus = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                foregroundAttached = false
                stopSelf(lastStartId)
            }
            return
        }

        overlayStatus = false
        val previous = activeRing
        if (previous?.ringKey == selected.ringKey) {
            activeRing = selected
            if (previous != selected) audio.update(selected)
            return
        }

        // Release the old player before resolving the new profile. The engine keeps only independent runs and runs protected from replacement.
        app.setAlarmAudioActive(true)
        audio.stop()
        AlarmNotifications.clearAudioFailure(this)
        activeRing = selected
        val profile = try { app.engine.profile(selected.plan.privateKey) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        // Profile lookup can suspend while a dismissal or another alarm commits.
        val current = RingingPriority.next(app.engine.snapshot())
        if (current != selected) {
            activeRing = null
            app.setAlarmAudioActive(false)
            scope.launch { commands.withLock { refresh() } }
            return
        }
        app.journal.report(TechnicalEvent.RING_PRIORITY_CHANGED, selected.id, selected.version)
        val ringingAge = WakeMachine.RING_LIMIT_MILLIS - (app.engine.ringExpiresElapsed(selected) - SystemClock.elapsedRealtime())
        audio.start(selected, profile, ringingAge)
        notifications.notify(AlarmNotifications.SERVICE_ID, AlarmNotifications.ringing(
            this, selected, profile?.title ?: "Подъём · разблокируйте телефон", announce = true,
        ))
    }

    private fun watchExpiration(runs: List<AlarmRun>) {
        val next = runs.filter { it.sounding }.minOfOrNull(app.engine::ringExpiresElapsed)
        if (next == expiresAt) return
        expiresAt = next
        expiration?.cancel()
        expiration = next?.let { deadline ->
            scope.launch {
                delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
                commands.withLock {
                    expiration = null
                    expiresAt = null
                    refresh()
                }
            }
        }
    }

    override fun onDestroy() {
        unregisterReceiver(screenReceiver)
        overlay.close()
        audio.stop()
        app.setAlarmAudioActive(false)
        AlarmNotifications.clearAudioFailure(this)
        scope.cancel()
        releaseDispatchLock()
        super.onDestroy()
    }

    private fun releaseDispatchLock() {
        lock?.let { if (it.isHeld) it.release() }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
