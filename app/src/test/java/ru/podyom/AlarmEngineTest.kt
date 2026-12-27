package ru.podyom

import android.app.AlarmManager
import android.os.UserManager
import android.provider.Settings
import java.time.*
import java.time.temporal.TemporalAdjusters
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import ru.podyom.ui.readableVideo
import ru.podyom.alarm.AlarmEngine
import ru.podyom.core.*
import ru.podyom.data.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = App::class)
class AlarmEngineTest {
    private lateinit var app: App
    private lateinit var engine: AlarmEngine
    private var clock = System.currentTimeMillis()
    @Before fun setup() {
        app = RuntimeEnvironment.getApplication() as App
        Shadows.shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        engine = AlarmEngine(app, clock = { clock }, elapsed = { clock })
    }
    @After fun close() { app.runtime.close(); if(app.unlocked) app.privateDb.close() }
    private suspend fun runs() = app.runtime.dao().runs().map {it.model()}
    private fun plan(id:String="a") = AlarmPlan(id, missions=listOf(MissionSpec(count=1)))
    @Test fun createEditAndDeleteReconcileSystemAlarm() = runBlocking {
        engine.save(plan(),PrivateAlarm(),clock+60_000)
        val first=runs().single(); assertNotNull(app.getSystemService(AlarmManager::class.java).nextAlarmClock)
        engine.save(plan().copy(hour=8),PrivateAlarm(title="Изменён"),clock+120_000)
        assertEquals(RunState.CANCELLED,runs().first {it.id==first.id}.state)
        assertEquals(1,runs().count {it.state==RunState.SCHEDULED})
        engine.delete("a"); assertTrue(runs().all {it.terminal})
        assertNull(app.getSystemService(AlarmManager::class.java).nextAlarmClock)
    }
    @Test fun oneShotIsConsumedAndDuplicateDeliveryDoesNotRingTwice() = runBlocking {
        engine.save(plan(),PrivateAlarm(),clock+1000);val r=runs().single();clock+=1000
        engine.event(r.id,r.version);engine.event(r.id,r.version)
        assertEquals(1,runs().size);assertEquals(RunState.RINGING,runs().single().state)
        assertFalse(app.runtime.dao().alarms().single().model().enabled)
    }
    @Test fun recurringAlarmSurvivesCurrentWakeCheck() = runBlocking {
        engine.save(plan().copy(days=(1..7).toSet()),PrivateAlarm(),clock+1000)
        val r=runs().single();clock+=1000;engine.event(r.id,0)
        assertEquals(1,runs().count {it.state==RunState.SCHEDULED})
        engine.update(r.id,WakeMachine::startMission)
        engine.update(r.id) {run,t->WakeMachine.progress(run,run.version,t)}
        val waiting=runs().first {it.id==r.id};assertEquals(RunState.WAITING_WAKE_CHECK,waiting.state)
        clock=waiting.eventAt;engine.event(r.id,waiting.version)
        val active=runs().first {it.id==r.id};clock=active.deadline;engine.event(r.id,active.version)
        assertEquals(RunState.RE_RINGING,runs().first {it.id==r.id}.state)
        assertEquals(1,runs().count {it.state==RunState.SCHEDULED})
    }
    @Test fun persistedCheckRestoredByFreshCoordinator() = runBlocking {
        engine.save(plan(),PrivateAlarm(),clock+1000);val r=runs().single();clock+=1000;engine.event(r.id,0)
        engine.update(r.id,WakeMachine::startMission);engine.update(r.id) {a,t->WakeMachine.progress(a,a.version,t)}
        val saved=runs().single()
        val reopened=RuntimeDatabase.open(app)
        assertEquals(saved,reopened.dao().run(r.id)!!.model());reopened.close()
        app.scheduler.cancel(saved)
        AlarmEngine(app, clock = {clock}, elapsed = { clock }).restore()
        assertEquals(saved.eventAt,app.getSystemService(AlarmManager::class.java).nextAlarmClock.triggerTime)
        clock=saved.eventAt;engine.event(saved.id,saved.version)
        engine.update(r.id) {a,t->WakeMachine.confirm(a,t,false)}
        assertEquals(RunState.COMPLETED,runs().single().state)
        assertNull(app.getSystemService(AlarmManager::class.java).nextAlarmClock)
    }
    @Test fun parallelAlarmsRemainIndependent() = runBlocking {
        engine.save(plan("a").copy(independent = true),PrivateAlarm(),clock+1000);engine.save(plan("b").copy(independent = true),PrivateAlarm(),clock+1000)
        val initial=runs();clock+=1000;initial.forEach {engine.event(it.id,it.version)}
        assertEquals(2,runs().count {it.sounding})
        engine.update(initial.first().id) {a,t->WakeMachine.cancel(a,t,true)}
        assertEquals(1,runs().count {it.sounding})
    }
    @Test fun skipPreservesWeeklyScheduleAndDisableCancelsPending() = runBlocking {
        engine.save(plan().copy(days=(1..7).toSet()),PrivateAlarm(),clock+1000)
        val first=runs().single();engine.skip("a")
        assertEquals(RunState.CANCELLED,runs().first {it.id==first.id}.state)
        assertEquals(1,runs().count {it.state==RunState.SCHEDULED})
        engine.enable("a",false);assertTrue(runs().all {it.terminal})
    }
    @Test fun editsCannotChangePrivateSnapshotOfActiveRun() = runBlocking {
        engine.save(plan(),PrivateAlarm(qr="original"),clock+1000);val first=runs().single();clock+=1000;engine.event(first.id,0)
        engine.save(plan(),PrivateAlarm(qr="replacement"),clock+60_000)
        assertEquals("original",engine.profile(first.plan.privateKey)!!.qr)
    }
    @Test fun directBootDoesNotReadCredentialStorage() = runBlocking {
        val video = "content://documents/video-from-owner"
        val uri = android.net.Uri.parse(video)
        app.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(uri, app.readableVideo(video))
        engine.save(plan(),PrivateAlarm(title="Private",qr="secret", videoUri=video),clock+1000)
        Shadows.shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(false)
        assertNull(engine.profile(runs().single().plan.privateKey))
        assertNull(app.readableVideo(video))
        val runtime = app.runtime.dao().runs().single().json
        assertFalse(runtime.contains("secret"))
        assertFalse(runtime.contains(video))
        engine.restore()
        Shadows.shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
    }
    @Test fun missingExactPermissionCannotPretendToSaveEnabledAlarm() = runBlocking {
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(false)
        try {engine.save(plan(),PrivateAlarm());fail("Must reject enabled alarm")} catch (_:IllegalStateException) { }
        assertTrue(runs().isEmpty())
    }
    @Test fun manualClockChangeKeepsWakeDelayMonotonic() = runBlocking {
        var monotonic=10_000L
        val timed=AlarmEngine(app, {clock}, {monotonic})
        timed.save(plan(),PrivateAlarm(),clock+1000); val r=runs().single();clock+=1000;monotonic+=1000
        timed.event(r.id,0);timed.update(r.id,WakeMachine::startMission)
        timed.update(r.id) {a,t->WakeMachine.progress(a,a.version,t)}
        monotonic+=60_000;clock-=3_600_000
        timed.restore(recalculate=true)
        val rebased=runs().first {it.id==r.id}
        assertEquals(120_000L,rebased.eventAt-clock)
    }

    @Test fun forwardClockJumpCannotDeliverACheckBeforeItsElapsedTime() = runBlocking {
        var monotonic = 10_000L
        val timed = AlarmEngine(app, { clock }, { monotonic })
        timed.save(plan(), PrivateAlarm(), clock + 1_000)
        val original = runs().single()
        clock += 1_000
        monotonic += 1_000
        timed.event(original.id, original.version)
        timed.update(original.id, WakeMachine::startMission)
        timed.update(original.id) { run, now -> WakeMachine.progress(run, run.version, now) }
        val waiting = runs().single()
        clock += 3_600_000L
        timed.event(waiting.id, waiting.version)
        assertEquals(waiting, runs().single())
        assertEquals(clock + 180_000L, app.scheduler.nextSystemAlarm()?.triggerTime)

        timed.restore(recalculate = true)
        val rebased = runs().single()
        assertEquals(waiting.eventElapsed, rebased.eventElapsed)
        clock += 180_000
        monotonic += 180_000
        timed.event(waiting.id, waiting.version)
        assertEquals(RunState.WAITING_WAKE_CHECK, runs().single().state)
        timed.event(rebased.id, rebased.version)
        val check = runs().single()
        assertEquals(RunState.WAKE_CHECK_ACTIVE, check.state)

        clock += 3_600_000
        assertEquals(CheckConfirmation.ACCEPTED, timed.confirmWake(check.checkKey))
        assertEquals(RunState.COMPLETED, runs().single().state)
    }

    @Test fun backwardsClockJumpDoesNotReopenAnExpiredCheck() = runBlocking {
        var monotonic = 50_000L
        val timed = AlarmEngine(app, { clock }, { monotonic })
        timed.save(plan(), PrivateAlarm(), clock + 1_000L)
        val original = runs().single()
        clock += 1_000
        monotonic += 1_000
        timed.event(original.id, original.version)
        timed.update(original.id, WakeMachine::startMission)
        timed.update(original.id) { run, now -> WakeMachine.progress(run, run.version, now) }
        val waiting = runs().single()
        clock = waiting.eventAt
        monotonic = waiting.eventElapsed
        timed.event(waiting.id, waiting.version)
        val check = runs().single()
        monotonic = check.eventElapsed + 2_000
        clock -= 3_600_000
        assertEquals(CheckConfirmation.EXPIRED, timed.confirmWake(check.checkKey))
        timed.restore(recalculate = true)
        val rebased = runs().single()
        assertEquals(clock - 2_000L, rebased.deadline)
        timed.event(rebased.id, rebased.version)
        assertEquals(RunState.RE_RINGING, runs().single().state)
    }

    @Test fun newBootUsesTheStoredWallDeadlineBeforeUnlock() = runBlocking {
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
        val original = AlarmEngine(app, { clock }, { 500_000L })
        original.save(plan(), PrivateAlarm(), clock + 1_000L)
        val scheduled = runs().single()
        clock += 1_000
        original.event(scheduled.id, scheduled.version)
        original.update(scheduled.id, WakeMachine::startMission)
        original.update(scheduled.id) { run, now -> WakeMachine.progress(run, run.version, now) }
        val waiting = runs().single()
        app.scheduler.cancel(waiting)

        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 8)
        Shadows.shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(false)
        try {
            clock = waiting.eventAt + 120_000L
            val recovered = AlarmEngine(app, { clock }, { 10_000L })
            recovered.restore()
            assertNotNull(app.scheduler.nextSystemAlarm())
            recovered.event(waiting.id, waiting.version)
            assertEquals(RunState.RE_RINGING, runs().single().state)
            assertNull(recovered.profile(waiting.plan.privateKey))
        } finally {
            Shadows.shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        }
    }

    @Test fun cancelledScreenCommandStillRegistersItsDurableWakeCheck() = runBlocking {
        engine.save(plan(), PrivateAlarm(), clock + 1_000L)
        val scheduled = runs().single()
        clock += 1_000
        engine.event(scheduled.id, scheduled.version)
        engine.update(scheduled.id, WakeMachine::startMission)
        val command = launch(start = CoroutineStart.UNDISPATCHED) {
            engine.update(scheduled.id) { run, now ->
                coroutineContext.cancel()
                WakeMachine.progress(run, run.version, now)
            }
        }
        command.join()
        val waiting = runs().single()
        assertTrue(command.isCancelled)
        assertEquals(RunState.WAITING_WAKE_CHECK, waiting.state)
        assertEquals(waiting.eventAt, app.scheduler.nextSystemAlarm()?.triggerTime)
    }

    @Test fun duplicateRegistersNewActiveOccurrenceAndPreservesPrivateData() = runBlocking {
        engine.save(plan().copy(hour=6,minute=30),PrivateAlarm(title="Школа",qr="own",phrase="Моя фраза"))
        val original=app.runtime.dao().alarms().single().model()
        val copy=engine.duplicateLater("a")
        assertEquals(6,copy.hour);assertEquals(40,copy.minute);assertTrue(copy.enabled);assertNotEquals(original.id,copy.id)
        assertEquals(original,app.runtime.dao().alarms().first {it.id=="a"}.model())
        assertEquals(engine.profile(original.privateKey),engine.profile(app.runtime.dao().alarms().first {it.id==copy.id}.model().privateKey))
        assertEquals(2,runs().count {it.state==RunState.SCHEDULED})
        assertEquals(runs().filter {it.needsEvent}.minOf {it.eventAt},app.scheduler.nextSystemAlarm()!!.triggerTime)
    }
    @Test fun copyKeepsPrivateMediaAndSurvivesDeletingOriginal() = runBlocking {
        val private = PrivateAlarm("Мой сигнал", "content://music/9", "pulse", "Моя фраза", "мой QR",
            videoUri = "content://video/8", fitVideo = true)
        val plan = plan().copy(enabled = false, days = setOf(1), hour = 0, minute = 5, strictCheck = true,
            vibrate = false, volume = .4f, snoozeLimit = 5, skipEpochDays = setOf(123))
        engine.save(plan, private)
        val copy = engine.duplicateLater(plan.id, -10)
        assertEquals(plan.copy(id = copy.id, privateKey = copy.privateKey, hour = 23, minute = 55,
            days = setOf(7), skipEpochDays = emptySet()), copy)
        engine.delete(plan.id)
        assertEquals(private, engine.profile(copy.privateKey))
        assertTrue(runs().none { it.plan.id == copy.id })
    }

    @Test fun commonMediaUpdatesFutureRunsIndependentlyAndLeavesRingingSnapshot() = runBlocking {
        val old = PrivateAlarm(melodyId = "bell", videoUri = "content://fixture/old")
        engine.save(plan("first"), old, clock + 1000)
        val first = runs().single()
        clock += 1000
        engine.event(first.id, first.version)
        engine.save(plan("next"), old.copy(commonSound = true), clock + 60_000)
        engine.updateMedia(old.copy(melodyId = "pulse"), true, false)
        val next = runs().single { it.plan.id == "next" }
        assertEquals("pulse", engine.profile(next.plan.privateKey)?.melodyId)
        engine.updateMedia(old.copy(videoUri = "content://fixture/new"), false, false)
        assertEquals(old.videoUri, engine.profile(next.plan.privateKey)?.videoUri)
        // Applying from a dialog uses the current default even if the dialog held an older snapshot.
        engine.updateMedia(old, false, true)
        val updated = runs().first { it.id == next.id }
        assertEquals(next.eventAt, updated.eventAt)
        assertEquals(next.version, updated.version)
        assertEquals("pulse", engine.profile(updated.plan.privateKey)?.melodyId)
        assertEquals("content://fixture/new", engine.profile(updated.plan.privateKey)?.videoUri)
        assertEquals(old, engine.profile(runs().first { it.id == first.id }.plan.privateKey))
    }

    @Test fun quickIsDebouncedSurvivesRestartAndDoesNotRepeat() = runBlocking {
        val created=engine.quick()!!
        assertNull(engine.quick());assertEquals(clock+1_200_000,created.oneShotAt)
        assertEquals(1,runs().size)
        val initial=runs().single();app.scheduler.cancel(initial)
        AlarmEngine(app,clock={clock}, elapsed = { clock }).restore()
        assertEquals(created.oneShotAt,app.scheduler.nextSystemAlarm()!!.triggerTime)
        clock=created.oneShotAt!!;engine.event(initial.id,initial.version)
        engine.update(initial.id,WakeMachine::dismissQuick)
        assertEquals(RunState.COMPLETED,runs().single().state)
        engine.restore();assertEquals(1,runs().size);assertNull(app.scheduler.nextSystemAlarm())
    }
    @Test fun quickTimerRebasesWallClockWithoutChangingElapsedDelay() = runBlocking {
        var monotonic=10_000L
        val timed=AlarmEngine(app,{clock},{monotonic})
        timed.quick();monotonic+=60_000;clock-=3_600_000
        timed.restore(recalculate=true)
        val stored=runs().single()
        assertEquals(1_140_000L,stored.eventAt-clock)
        assertEquals(stored.eventAt,app.runtime.dao().alarms().single().model().oneShotAt)
    }
    @Test fun systemShowIntentPointsToOurScheduleAndDeletingOneKeepsOther() = runBlocking {
        engine.save(plan("a"),PrivateAlarm(),clock+60_000)
        engine.save(plan("b"),PrivateAlarm(),clock+120_000)
        val show=app.scheduler.nextSystemAlarm()!!.showIntent
        val intent=Shadows.shadowOf(show).savedIntent
        assertEquals(android.provider.AlarmClock.ACTION_SHOW_ALARMS,intent.action)
        assertEquals("ru.podyom.ui.MainActivity",intent.component!!.className)
        engine.delete("a")
        assertEquals(clock+120_000,app.scheduler.nextSystemAlarm()!!.triggerTime)
    }
    @Test fun oldJsonRowsRestoreWithoutSchemaChangeOrDataLoss() = runBlocking {
        app.runtime.dao().putAlarm(AlarmRow("legacy","""{"id":"legacy","hour":6,"minute":40}"""))
        app.privateDb.dao().putProfile(ProfileRow("legacy",codec.encodeToString(PrivateAlarm(title="Старый будильник"))))
        engine.restore()
        assertEquals("legacy",runs().single().plan.id);assertEquals(6,runs().single().plan.hour)
        assertEquals("Старый будильник",engine.profile("legacy")!!.title)
        val settings=codec.decodeFromString<AppSettings>("""{"light":true,"clock24":false,"readySeen":true}""")
        assertTrue(settings.light);assertFalse(settings.clock24);assertFalse(settings.enhancedCheck)
    }

    private val testZone = ZoneId.of("Europe/Moscow")

    private fun monday(hour: Int): LocalDate {
        val date = Instant.ofEpochMilli(clock).atZone(testZone).toLocalDate()
            .with(TemporalAdjusters.next(DayOfWeek.MONDAY))
        clock = date.atTime(hour, 0).atZone(testZone).toInstant().toEpochMilli()
        return date
    }

    private fun instant(day: LocalDate, hour: Int, minute: Int = 0, zone: ZoneId = testZone) =
        day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun daily(id: String, minute: Int = 0) =
        plan(id).copy(hour = 6, minute = minute, days = (1..7).toSet())

    @Test fun bulkSkipRestoresAfterBootAndUndoRegistersTomorrowAgain() = runBlocking {
        val date = monday(7)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        val ids = (0..3).map { "alarm-$it" }.toSet()
        ids.forEachIndexed { index, id ->
            coordinator.save(daily(id, index * 10), PrivateAlarm(title = "Исходный"))
        }
        val prior = runs()
        val result = coordinator.skipTomorrow(ids, allowOneShot = false)
        assertEquals(4, result.changed)
        assertTrue(runs().all { it.state == RunState.SCHEDULED &&
            Instant.ofEpochMilli(it.eventAt).atZone(testZone).toLocalDate() == date.plusDays(2) })
        assertTrue(prior.none { old -> runs().any { it.id == old.id } })
        runs().forEach(app.scheduler::cancel)
        AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone }).restore()
        assertEquals(instant(date.plusDays(2), 6), app.scheduler.nextSystemAlarm()!!.triggerTime)
        coordinator.undoSkip("alarm-0")
        assertEquals(instant(date.plusDays(1), 6), app.scheduler.nextSystemAlarm()!!.triggerTime)
        val persisted = app.runtime.dao().alarms().map { it.model() }
        assertTrue(persisted.all { it.enabled })
        assertEquals("Исходный", coordinator.profile(persisted.first().privateKey)!!.title)
        assertEquals(3, persisted.count { date.plusDays(1).toEpochDay() in it.skipEpochDays })
    }

    @Test fun skipPreservesTodayAndReportsNonMatchingAlarms() = runBlocking {
        val date = monday(5)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        coordinator.save(daily("two").copy(days = setOf(1, 2)), PrivateAlarm())
        coordinator.save(daily("weekend").copy(days = setOf(6, 7)), PrivateAlarm())
        val today = runs().first { it.plan.id == "two" }
        val result = coordinator.skipTomorrow(setOf("two", "weekend"), allowOneShot = false)
        assertEquals(1, result.changed)
        assertEquals(1, result.notScheduled)
        assertEquals(today.id, runs().first { it.plan.id == "two" }.id)
        clock = instant(date, 6)
        coordinator.event(today.id, today.version)
        assertEquals(instant(date.plusWeeks(1), 6), runs().single {
            it.plan.id == "two" && it.state == RunState.SCHEDULED
        }.eventAt)
    }

    @Test fun fridayWeekdaysAreUnaffectedAndOneShotRequiresConfirmation() = runBlocking {
        val friday = monday(7).plusDays(4)
        clock = instant(friday, 7)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        coordinator.save(daily("weekdays").copy(days = (1..5).toSet()), PrivateAlarm())
        coordinator.save(plan("single").copy(hour = 6), PrivateAlarm())
        val old = runs()
        assertTrue(runCatching { coordinator.skipTomorrow(setOf("weekdays", "single"), false) }.isFailure)
        assertEquals(old.toSet(), runs().toSet())
        val result = coordinator.skipTomorrow(setOf("weekdays", "single"), true)
        assertEquals(1, result.changed)
        assertEquals(1, result.notScheduled)
        assertEquals(instant(friday.plusDays(3), 6), app.scheduler.nextSystemAlarm()!!.triggerTime)
        coordinator.undoSkip("single")
        assertEquals(instant(friday.plusDays(1), 6), app.scheduler.nextSystemAlarm()!!.triggerTime)
    }

    @Test fun failedRegistrationRollsBackEntireSelectionAndCancelsStagedIntent() = runBlocking {
        val date = monday(7)
        val initial = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        initial.save(daily("a"), PrivateAlarm())
        initial.save(daily("b", 10), PrivateAlarm())
        val old = runs().toSet()
        var registrations = 0
        val failing = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone }, registerReplacement = {
            app.scheduler.schedule(it)
            if (++registrations == 2) error("simulated scheduler exception")
        })
        assertTrue(runCatching { failing.skipTomorrow(setOf("a", "b"), false) }.isFailure)
        assertEquals(2, registrations)
        assertEquals(old, runs().toSet())
        assertTrue(app.runtime.dao().alarms().all { it.model().skipEpochDays.isEmpty() })
        val system = Shadows.shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
        assertEquals(2, system.size)
        assertEquals(instant(date.plusDays(1), 6), app.scheduler.nextSystemAlarm()!!.triggerTime)
    }

    @Test fun editAndTimeZoneChangeKeepLocalSkipWithoutDuplicateOfTodaysRun() = runBlocking {
        val day = monday(5)
        var zone = testZone
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { 10_000L }, zoneId = { zone })
        coordinator.save(daily("a"), PrivateAlarm())
        coordinator.skipTomorrow(setOf("a"), false)
        val current = runs().single()
        clock = current.eventAt
        coordinator.event(current.id, current.version)
        val alarm = app.runtime.dao().alarms().single().model()
        zone = ZoneId.of("Europe/Berlin")
        clock = instant(day, 5, zone = zone)
        coordinator.save(alarm.copy(hour = 7), PrivateAlarm())
        coordinator.restore(recalculate = true)
        assertEquals(instant(day.plusDays(2), 7, zone = zone),
            runs().single { it.state == RunState.SCHEDULED }.eventAt)
        assertEquals(1, runs().count { it.sounding })
    }

    @Test fun ringingLimitUsesMonotonicTimeAcrossClockChangeAndRestore() = runBlocking {
        val day = monday(5)
        var elapsedNow = 100_000L
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { elapsedNow }, zoneId = { testZone })
        coordinator.save(daily("a"), PrivateAlarm())
        val current = runs().single()
        clock = current.eventAt
        coordinator.event(current.id, current.version)
        clock += 2 * WakeMachine.RING_LIMIT_MILLIS
        coordinator.restore(recalculate = true)
        assertEquals(RunState.RINGING, runs().first { it.id == current.id }.state)
        elapsedNow += WakeMachine.RING_LIMIT_MILLIS
        coordinator.expireRings()
        assertEquals(RunState.MISSED, runs().first { it.id == current.id }.state)
        assertEquals(1, runs().count { it.state == RunState.SCHEDULED })
    }

    @Test fun defaultSessionRetiresOldMissionsAndOnlyLatestCanScheduleCheck() = runBlocking {
        val day = monday(5)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        repeat(3) { i -> coordinator.save(daily("wake$i", i * 10).copy(missions = listOf(MissionSpec(count = 1))), PrivateAlarm()) }
        val scheduled = runs().sortedBy { it.scheduledAt }
        scheduled.forEach { run ->
            clock = run.eventAt
            coordinator.event(run.id, run.version)
            coordinator.update(run.id, WakeMachine::startMission)
        }

        val current = scheduled.last()
        coordinator.event(scheduled.first().id, scheduled.first().version)
        scheduled.dropLast(1).forEach { old ->
            coordinator.update(old.id) { run, now -> WakeMachine.progress(run, run.version, now) }
            assertEquals(RunState.MISSED, runs().first { it.id == old.id }.state)
        }
        coordinator.update(current.id) { run, now -> WakeMachine.progress(run, run.version, now) }
        assertEquals(listOf(current.id), runs().filter { it.state == RunState.WAITING_WAKE_CHECK }.map { it.id })
        assertEquals(3, runs().count { it.state == RunState.SCHEDULED })
    }

    @Test fun lateEarlierSignalDoesNotReplaceTheNewerMission() = runBlocking {
        val day = monday(5)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        coordinator.save(daily("early"), PrivateAlarm())
        coordinator.save(daily("later", 10), PrivateAlarm())
        val (early, later) = runs().sortedBy { it.scheduledAt }
        clock = instant(day, 6, 10)
        coordinator.event(later.id, later.version)
        coordinator.event(early.id, early.version)
        assertEquals(listOf(later.id), runs().filter { it.sounding }.map { it.id })
        assertEquals(RunState.MISSED, runs().first { it.id == early.id }.state)
    }

    @Test fun groupSwitchPreservesTheIndividualSwitchesAndRemovingGroupKeepsPlans() = runBlocking {
        monday(5)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        val group = coordinator.createGroup("Школа")
        coordinator.save(daily("on").copy(groupId = group.id), PrivateAlarm())
        coordinator.save(daily("off").copy(groupId = group.id, enabled = false), PrivateAlarm())
        coordinator.setGroupEnabled(group.id, false)
        assertTrue(runs().none { it.state == RunState.SCHEDULED })
        coordinator.restore()
        assertTrue(runs().none { it.state == RunState.SCHEDULED })
        coordinator.setGroupEnabled(group.id, true)
        assertEquals(listOf("on"), runs().filter { it.state == RunState.SCHEDULED }.map { it.plan.id })
        coordinator.removeGroup(group.id, deleteAlarms = false)
        assertTrue(app.runtime.dao().alarms().all { it.model().groupId == null })
        assertEquals(2, app.runtime.dao().alarms().size)
        assertEquals(1, runs().count { it.state == RunState.SCHEDULED })
    }

    @Test fun backupsAreCancelledOnlyAfterLastCheckAndCanBeRestored() = runBlocking {
        val day = monday(5)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        val group = coordinator.createGroup("Школа", cancelBackups = true)
        val otherGroup = coordinator.createGroup("Другой")
        coordinator.save(daily("primary").copy(groupId = group.id, checkCount = 2, laterCheckSeconds = 10,
            wakeDelaySeconds = 10, missions = listOf(MissionSpec(count = 1))), PrivateAlarm())
        coordinator.save(daily("backup", 20).copy(groupId = group.id), PrivateAlarm())
        coordinator.save(daily("independent", 25).copy(groupId = group.id, independent = true), PrivateAlarm())
        coordinator.save(daily("other", 30).copy(groupId = otherGroup.id), PrivateAlarm())
        coordinator.save(daily("evening").copy(groupId = group.id, hour = 20), PrivateAlarm())
        val primary = runs().first { it.plan.id == "primary" }
        val backup = runs().first { it.plan.id == "backup" }
        clock = primary.eventAt
        coordinator.event(primary.id, primary.version)
        coordinator.update(primary.id, WakeMachine::startMission)
        coordinator.update(primary.id) { run, now -> WakeMachine.progress(run, run.version, now) }
        assertEquals(RunState.SCHEDULED, runs().first { it.id == backup.id }.state)
        repeat(2) { index ->
            val scheduled = runs().first { it.id == primary.id }
            clock = scheduled.eventAt
            coordinator.event(scheduled.id, scheduled.version)
            val active = runs().first { it.id == primary.id }
            assertEquals(CheckConfirmation.ACCEPTED, coordinator.confirmWake(active.checkKey))
            if (index == 0) assertEquals(RunState.SCHEDULED, runs().first { it.id == backup.id }.state)
        }
        assertEquals(1, coordinator.cancelledBackups(primary.id))
        assertEquals("backup", runs().first { it.id == backup.id }.disposition)
        coordinator.restore(recalculate = true, recoverSound = false)
        assertEquals(instant(day.plusDays(1), 6, 20), runs().single { it.plan.id == "backup" && it.state == RunState.SCHEDULED }.eventAt)
        for (id in listOf("other", "independent", "evening")) {
            val time = runs().single { it.plan.id == id && it.state == RunState.SCHEDULED }.eventAt
            assertEquals(day, Instant.ofEpochMilli(time).atZone(testZone).toLocalDate())
        }
        coordinator.restoreBackup("backup")
        assertEquals(backup.eventAt, runs().single { it.plan.id == "backup" && it.state == RunState.SCHEDULED }.eventAt)
    }

    @Test fun groupSubstitutesItsOwnCheckButKeepsSnoozeAndOtherGroups() = runBlocking {
        monday(5)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        val group = coordinator.createGroup("Утро")
        val other = coordinator.createGroup("Другой график")
        val at = clock + 10_000
        val base = daily("new").copy(groupId = group.id)
        val checking = AlarmRun("checking", base.copy(id = "check"), at - 1_800_000, state = RunState.WAKE_CHECK_ACTIVE,
            deadline = at + 120_000, eventAt = at + 120_000, firedAt = at - 1_800_000)
        val snoozed = checking.copy(id = "snoozed", plan = base.copy(id = "snooze"), state = RunState.SNOOZED, snoozes = 1)
        val unrelated = checking.copy(id = "other", plan = base.copy(id = "other", groupId = other.id))
        listOf(checking, snoozed, unrelated).forEach { app.runtime.dao().putRun(it.row()); app.scheduler.schedule(it) }
        coordinator.save(base, PrivateAlarm(), at)
        val next = runs().single { it.state == RunState.SCHEDULED }
        clock = at
        coordinator.event(next.id, next.version)
        assertEquals(CheckConfirmation.EXPIRED, coordinator.confirmWake(checking.checkKey))
        assertEquals(RunState.SNOOZED, runs().first { it.id == snoozed.id }.state)
        assertEquals(RunState.WAKE_CHECK_ACTIVE, runs().first { it.id == unrelated.id }.state)
        assertEquals(RunState.RINGING, runs().first { it.id == next.id }.state)
        val following = runs().single { it.state == RunState.SCHEDULED }
        assertEquals("new", following.plan.id)
    }

    @Test fun successfulMissionWithoutWakeCheckCancelsBackupsOnlyForAnOptedInGroup() = runBlocking {
        val day = monday(5)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        for (cancelBackups in listOf(false, true)) {
            val group = coordinator.createGroup("Группа $cancelBackups", cancelBackups = cancelBackups)
            val id = "primary-$cancelBackups"
            val backupId = "backup-$cancelBackups"
            clock = instant(day, 5)
            coordinator.save(daily(id).copy(groupId = group.id, wakeCheck = false,
                missions = listOf(MissionSpec(count = 1))), PrivateAlarm())
            coordinator.save(daily(backupId, 20).copy(groupId = group.id), PrivateAlarm())
            val first = runs().single { it.plan.id == id }
            val backup = runs().single { it.plan.id == backupId }
            clock = first.eventAt
            coordinator.event(first.id, first.version)
            coordinator.update(first.id, WakeMachine::startMission)
            coordinator.update(first.id) { run, now -> WakeMachine.progress(run, run.version, now) }
            assertEquals(RunState.COMPLETED, runs().first { it.id == first.id }.state)
            assertEquals(if (cancelBackups) RunState.MISSED else RunState.SCHEDULED,
                runs().first { it.id == backup.id }.state)
        }
    }

    @Test fun expiryAndEmergencyDoNotCancelBackups() = runBlocking {
        monday(5)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        val group = coordinator.createGroup("Утро", cancelBackups = true)
        coordinator.save(daily("a").copy(groupId = group.id, wakeDelaySeconds = 5,
            confirmSeconds = 5, missions = listOf(MissionSpec(count = 1))), PrivateAlarm())
        coordinator.save(daily("b", 20).copy(groupId = group.id), PrivateAlarm())
        val first = runs().first { it.plan.id == "a" }
        val backup = runs().first { it.plan.id == "b" }
        clock = first.eventAt
        coordinator.event(first.id, first.version)
        coordinator.update(first.id, WakeMachine::startMission)
        coordinator.update(first.id) { run, now -> WakeMachine.progress(run, run.version, now) }
        repeat(2) {
            val check = runs().first { it.id == first.id }
            clock = check.eventAt
            coordinator.event(check.id, check.version)
        }
        assertEquals(RunState.RE_RINGING, runs().first { it.id == first.id }.state)
        coordinator.update(first.id) { run, now -> WakeMachine.cancel(run, now, emergency = true) }
        assertEquals(RunState.SCHEDULED, runs().first { it.id == backup.id }.state)
    }

    @Test fun tomorrowGroupSkipCanBeUndoneInOneOperation() = runBlocking {
        val day = monday(8)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        val group = coordinator.createGroup("Утро")
        coordinator.save(daily("daily").copy(groupId = group.id), PrivateAlarm())
        coordinator.save(daily("weekly").copy(groupId = group.id, days = setOf(day.dayOfWeek.value)), PrivateAlarm())
        coordinator.save(daily("manual").copy(groupId = group.id), PrivateAlarm())
        coordinator.skipTomorrow(setOf("manual"), allowOneShot = false)
        val weekly = runs().first { it.plan.id == "weekly" }
        val result = coordinator.skipTomorrow(emptySet(), allowOneShot = false, groupId = group.id)
        assertEquals(1, result.changed)
        assertEquals(1, result.notScheduled)
        assertEquals(1, result.alreadySkipped)
        assertEquals(instant(day.plusDays(2), 6), runs().single { it.plan.id == "daily" }.eventAt)
        assertEquals(weekly.id, runs().single { it.plan.id == "weekly" }.id)
        assertEquals(1, coordinator.undoGroupSkip(group.id))
        assertEquals(instant(day.plusDays(1), 6), runs().single { it.plan.id == "daily" }.eventAt)
        assertEquals(instant(day.plusDays(2), 6), runs().single { it.plan.id == "manual" }.eventAt)
    }

    @Test fun laterRingsPreemptAndEndingQueueLeavesFutureAlarmsAndWakeChecks() = runBlocking {
        val day = monday(5)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        for (i in 0..3) coordinator.save(daily("a$i", i * 10).copy(independent = true), PrivateAlarm())
        for (i in 0..3) {
            val next = runs().single { it.plan.id == "a$i" && it.state == RunState.SCHEDULED }
            clock = instant(day, 6, i * 10)
            coordinator.event(next.id, next.version)
            coordinator.event(next.id, next.version)
            assertEquals(next.id, RingingPriority.next(runs())!!.id)
        }
        val active = RingingPriority.ordered(runs())
        assertEquals(4, active.size)
        coordinator.update(active.last().id, WakeMachine::startMission)
        coordinator.update(active.last().id) { run, time -> WakeMachine.progress(run, run.version, time) }
        assertEquals(3, coordinator.endCurrentRings(active.map { it.ringKey }.toSet()))
        assertEquals(4, runs().count { it.state == RunState.SCHEDULED })
        assertEquals(1, runs().count { it.state == RunState.WAITING_WAKE_CHECK })
        assertEquals(3, runs().count { it.state == RunState.CANCELLED && it.firedAt > 0 })
    }

    @Test fun secondSkipDoesNotBringBackPreviouslySkippedToday() = runBlocking {
        val date = monday(7)
        val coordinator = AlarmEngine(app, clock = { clock }, elapsed = { clock }, zoneId = { testZone })
        coordinator.save(daily("a"), PrivateAlarm())
        coordinator.skipTomorrow(setOf("a"), false)
        clock = instant(date.plusDays(1), 5)
        coordinator.skipTomorrow(setOf("a"), false)
        assertEquals(instant(date.plusDays(3), 6), app.scheduler.nextSystemAlarm()!!.triggerTime)
        assertEquals(2, app.runtime.dao().alarms().single().model().skipEpochDays.size)
    }

}
