package ru.podyom.ringing

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import ru.podyom.App
import ru.podyom.core.*
import ru.podyom.data.model

class RingingViewModel(application: Application):AndroidViewModel(application) {
    data class Feedback(val runId: String, val text: String, val check: CheckKey? = null, val version: Int? = null) {
        fun belongsTo(run: AlarmRun): Boolean = runId == run.id && (version == null || version == run.version) &&
            (check == null || check == run.checkKey || (run.state == RunState.WAITING_WAKE_CHECK &&
                check == run.checkKey.copy(index = run.checkIndex - 1)))
    }

    private val app=application as App
    fun observeRuns(requestedId: String): Flow<List<AlarmRun>> = app.runtime.dao().observeRingingRuns(requestedId)
        .distinctUntilChanged().map { rows -> rows.map { it.model() } }.flowOn(Dispatchers.Default)
    val confirming = MutableStateFlow<CheckKey?>(null)
    fun recordRoute(route: ru.podyom.wakecheck.CheckRoute, event: ru.podyom.data.TechnicalEvent) {
        app.journal.report(event, route.key.runId, route.version, route.source)
    }
    val message = MutableStateFlow<Feedback?>(null)
    private fun action(id: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message.value = Feedback(id, e.message ?: "Ошибка действия") }
        }
    }
    suspend fun profile(key:String)=app.engine.profile(key)
    fun endCurrentRings(keys: Set<RingKey>) {
        val id = keys.firstOrNull()?.runId ?: return
        action(id) { app.engine.endCurrentRings(keys) }
    }

    private fun transition(snapshot: AlarmRun, operation: (AlarmRun, Long) -> AlarmRun) = action(snapshot.id) {
        app.engine.update(snapshot.id) { run, now ->
            if (run.version == snapshot.version) operation(run, now) else run
        }
    }

    fun dismissQuick(run: AlarmRun) = transition(run, WakeMachine::dismissQuick)
    fun start(run: AlarmRun) = transition(run, WakeMachine::startMission)
    fun fallback(snapshot: AlarmRun) = action(snapshot.id) {
        var photo = false
        app.engine.update(snapshot.id) { run, now ->
            if (run.version != snapshot.version) return@update run
            photo = run.state == RunState.MISSION_RUNNING && run.mission.kind == MissionKind.PHOTO
            WakeMachine.fallback(run, now)
        }
        if (photo) app.journal.report(ru.podyom.data.TechnicalEvent.PHOTO_FALLBACK, snapshot.id)
    }
    suspend fun photo(id: String?) = app.photoReferences.get(id)
    fun cameraError(id: String) { app.journal.report(ru.podyom.data.TechnicalEvent.PHOTO_CAMERA_ERROR, id) }
    fun photoMatched(id: String, version: Int, photoId: String?) = action(id) {
        if (photoId == null) return@action
        val before = app.runtime.dao().run(id)?.model() ?: return@action
        if (app.engine.profile(before.plan.privateKey)?.photoId != photoId) return@action
        var accepted = false
        app.engine.update(id) { run, now ->
            if (run.state != RunState.MISSION_RUNNING || run.mission.kind != MissionKind.PHOTO || run.version != version) run
            else {
                accepted = true
                WakeMachine.progress(run, version, now)
            }
        }
        if (accepted) { message.value = null; app.journal.report(ru.podyom.data.TechnicalEvent.PHOTO_MATCHED, id, version) }
    }
    fun snooze(run: AlarmRun) = transition(run, WakeMachine::snooze)
    fun cancel(run: AlarmRun) = transition(run) { current, time -> WakeMachine.cancel(current, time, emergency = true) }
    fun cancelCheck(key: CheckKey) = action(key.runId) { app.engine.cancelCheck(key) }
    fun confirm(key: CheckKey, answer: String) {
        if (!confirming.compareAndSet(null, key)) return
        action(key.runId) {
            try {
                val text = when (app.engine.confirmWake(key, answer)) {
                    CheckConfirmation.ACCEPTED, CheckConfirmation.ALREADY_CONFIRMED ->
                        ru.podyom.wakecheck.wakeConfirmedText(app.engine.cancelledBackups(key.runId))
                    CheckConfirmation.WRONG_ANSWER -> "Проверьте ответ"
                    CheckConfirmation.EXPIRED -> "Время подтверждения истекло"
                    else -> "Эта проверка уже изменилась"
                }
                message.value = Feedback(key.runId, text, check = key)
            } finally { confirming.value = null }
        }
    }
    fun partial(run: AlarmRun, profile: PrivateAlarm?, value: String) {
        if (run.hasPartialProgress && (!run.plan.duckDuringMission || !run.plan.restoreVolumeOnIdle)) return
        val length = Missions.correctPrefix(run.mission, Missions.challengeSeed(run), profile, value)
        if (length > (run.duck?.bestPrefix ?: 0)) action(run.id) { app.engine.recordPrefix(run, length) }
    }

    fun answer(id:String,token:Int,value:String)=action(id) {
        val snapshot=app.runtime.dao().run(id)?.model()?:return@action
        val private=app.engine.profile(snapshot.plan.privateKey)
        app.engine.update(id) {r,t->
            if(r.version!=token || r.state!=RunState.MISSION_RUNNING) r else {
                val valid = Missions.answerMatches(r.mission, Missions.challengeSeed(r), private, value)
                if(valid) {message.value=null;WakeMachine.progress(r,token,t)} else {
                    message.value = Feedback(id, "Не совпало. Попробуйте ещё раз", version = token)
                    r
                }
            }
        }
    }
    fun movement(origin: AlarmRun, count: Int) = action(origin.id) {
        app.engine.update(origin.id) { run, time ->
            if (count <= 0 || run.state != RunState.MISSION_RUNNING || run.missionIndex != origin.missionIndex ||
                run.mission.kind !in setOf(MissionKind.SHAKE, MissionKind.STEPS) ||
                run.ringKey != origin.ringKey || run.mission.kind != origin.mission.kind) return@update run
            var next = run
            repeat(count.coerceIn(1, 20)) {
                if (next.missionIndex == origin.missionIndex && next.state == RunState.MISSION_RUNNING) {
                    next = WakeMachine.progress(next, next.version, time)
                }
            }
            next
        }
    }
}
