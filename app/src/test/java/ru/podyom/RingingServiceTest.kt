package ru.podyom

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.media.MediaPlayer
import android.os.Looper
import android.os.UserManager
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowMediaPlayer
import ru.podyom.alarm.AlarmNotifications
import ru.podyom.alarm.AlarmReceiver
import ru.podyom.core.*
import ru.podyom.data.*
import ru.podyom.ringing.RingingService
import ru.podyom.wakecheck.CheckRoute
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = App::class)
class RingingServiceTest {
    private val app get() = RuntimeEnvironment.getApplication() as App
    private val looper get() = shadowOf(Looper.getMainLooper())
    private val notifications get() = app.getSystemService(NotificationManager::class.java)
    private val players = mutableListOf<MediaPlayer>()
    private fun playing() = players.filter { runCatching { it.isPlaying }.getOrDefault(false) }

    @After fun close() {
        app.runtime.close()
        app.privateDb.close()
    }

    @Before fun setup() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(5_000, 0) }
        ShadowMediaPlayer.setCreateListener { player, _ -> players += player }
    }

    private fun pumpUntil(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        do {
            looper.idleFor(10, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(5)
        } while (System.nanoTime() < end)
        fail("The expected service state was not reached")
    }

    private fun <T> await(block: suspend () -> T): T = runBlocking {
        val result = async(Dispatchers.Default) { block() }
        pumpUntil { result.isCompleted }
        result.await()
    }

    private fun command(event: Intent): Intent {
        AlarmReceiver().onReceive(app, event)
        val result = requireNotNull(shadowOf(app).nextStartedService)
        assertEquals(RingingService::class.java.name, result.component?.className)
        return result
    }

    @Test fun scheduledBroadcastReplayIsSilentAfterNewerPlayerAndAfterDismissal() {
        val now = System.currentTimeMillis()
        val scheduled = await {
            for (id in listOf("first", "second")) {
                app.engine.save(AlarmPlan(id, vibrate = false, rampSeconds = 0),
                    PrivateAlarm(title = id), now - if (id == "first") 61_000 else 1_000)
            }
            app.engine.snapshot().sortedBy { it.scheduledAt }
        }
        val events = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
            .map { shadowOf(it.operation).savedIntent }.associateBy { it.getStringExtra("runId") }
        val (first, second) = scheduled
        val controller = Robolectric.buildService(RingingService::class.java).create()
        val service = controller.get()
        var start = 0
        fun deliver(run: AlarmRun) {
            service.onStartCommand(command(events.getValue(run.id)), 0, ++start)
        }
        fun currentId() = shadowOf(notifications).getNotification(AlarmNotifications.SERVICE_ID)
            ?.contentIntent?.let { shadowOf(it).savedIntent.getStringExtra("runId") }
        try {
            repeat(2) { deliver(first) }
            pumpUntil { currentId() == first.id && playing().size == 1 }
            assertEquals(1, players.size)
            val oldPlayer = players.single()
            repeat(2) { deliver(second) }
            deliver(first)
            pumpUntil { currentId() == second.id && playing().size == 1 }
            assertNotSame(oldPlayer, playing().single())
            assertEquals(2, players.size)
            await { app.engine.update(second.id) { r, t -> WakeMachine.cancel(r, t, true) } }
            deliver(second)
            pumpUntil { playing().isEmpty() && shadowOf(service).isStoppedBySelf }
            assertEquals(2, players.size)
            val history = await { app.runtime.dao().runs().map { it.model() } }
            assertEquals("superseded", history.single { it.id == first.id }.disposition)
            assertEquals(RunState.CANCELLED, history.single { it.id == second.id }.state)
            val log = await { app.journal.recent() }
            assertEquals(2, log.count { it.event == TechnicalEvent.RING_STARTED })
            assertEquals(2, log.count { it.event == TechnicalEvent.RING_PRIORITY_CHANGED })
        } finally {
            controller.destroy()
        }
        assertTrue(playing().isEmpty())
    }

    @Test fun aRestoredCheckHasOnlyOneActionableNotification() {
        val now = System.currentTimeMillis()
        val check = AlarmRun(UUID.randomUUID().toString(), AlarmPlan("check"), now - 180_000,
            state = RunState.WAKE_CHECK_ACTIVE, firedAt = now - 180_000,
            eventAt = now + 90_000, deadline = now + 90_000)
        await { app.runtime.dao().putRun(check.row()) }
        val controller = Robolectric.buildService(RingingService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(null, 0, 1)
            pumpUntil {
                shadowOf(notifications).getNotification(check.id, 43) != null &&
                    (shadowOf(service).isStoppedBySelf ||
                        shadowOf(notifications).getNotification(AlarmNotifications.SERVICE_ID)?.contentIntent != null)
            }
            val prompts = notifications.activeNotifications.mapNotNull { it.notification.contentIntent }
                .mapNotNull { CheckRoute.from(shadowOf(it).savedIntent) }.filter { it.key == check.checkKey }
            assertEquals(1, prompts.size)
            assertTrue(players.isEmpty())
        } finally {
            controller.destroy()
        }
    }
}
