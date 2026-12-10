package ru.podyom.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import ru.podyom.*
import ru.podyom.core.*
import ru.podyom.data.*
import ru.podyom.ringing.RingingService
import java.util.UUID

@Serializable data class BackupAlarm(val plan: AlarmPlan, val profile: PrivateAlarm)
@Serializable data class BackupGroup(val group: AlarmGroup, val name: String)
@Serializable data class Backup(val version: Int = 2, val alarms: List<BackupAlarm>,
    val settings: AppSettings = AppSettings(), val groups: List<BackupGroup> = emptyList(),
    val sleepReminder: SleepSettings? = null, val mediaDefaults: PrivateAlarm? = null)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as App
    private val dao = app.runtime.dao()
    val alarms = dao.observeAlarms().distinctUntilChanged().map { list -> list.map { it.model() } }
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val groups = app.runtime.dao().observeGroups().map { rows -> rows.map { it.model() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val rows = dao.observeLiveRuns().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val runs = rows.map { list -> list.map { it.model() } }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), emptyList())
    val history = dao.observeRuns().distinctUntilChanged().map { rows -> rows.map { it.model() } }
        .flowOn(Dispatchers.Default)

    @OptIn(ExperimentalCoroutinesApi::class)
    val profiles = combine(alarms, groups, runs) { plans, categories, active ->
        buildSet {
            plans.forEach { add(it.privateKey) }
            categories.forEach { add(it.id) }
            active.forEach { add(it.plan.privateKey) }
        }
    }.distinctUntilChanged().flatMapLatest { keys ->
        // Keep each IN clause within the SQLite parameter limit on older Android versions.
        val batches = keys.chunked(500).map { app.privateDb.dao().profiles(it).distinctUntilChanged() }
        if (batches.isEmpty()) flowOf(emptyList()) else combine(batches) { it.flatMap { rows -> rows } }
    }.map { rows -> rows.associate { it.id to codec.decodeFromString<PrivateAlarm>(it.json) } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), emptyMap())
    val defaults = app.runtime.dao().observeMediaKey().map { key -> key?.let { app.engine.profile(it) } ?: PrivateAlarm() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PrivateAlarm())
    fun media(value: PrivateAlarm, sound: Boolean, all: Boolean) = action { app.engine.updateMedia(value, sound, all) }
    val settings = app.settings.flow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings(readySeen = true, wakeSessionsSeen = true))
    val sleepReminder = app.settings.sleepFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SleepSettings())
    val sleepOpen = MutableStateFlow(0)
    fun showSleep() { sleepOpen.value++ }
    fun configureSleep(settings: SleepSettings) = action {
        app.sleepReminders.configure(settings)
        messages.emit(if (settings.enabled) "Напоминания о сне включены" else "Напоминания о сне выключены")
    }
    val sleep = app.privateDb.dao().sleep().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    fun action(block: suspend () -> Unit) { viewModelScope.launch { try { block() } catch (e: Exception) { if(e is CancellationException) throw e; messages.emit(e.message ?: "Не удалось выполнить действие") } } }
    fun deduplicate(value: Boolean) = action { app.settings.deduplicate(value) }
    fun markWakeSessionsSeen() = action { app.settings.markWakeSessionsSeen() }
    fun restoreOnce() {
        if (app.foregroundScheduleRestored.compareAndSet(false, true)) {
            action {
                try {
                    app.engine.restore()
                    app.sleepReminders.restore()
                }
                catch (e: Exception) { app.foregroundScheduleRestored.set(false); throw e }
            }
        }
    }
    fun save(plan: AlarmPlan, profile: PrivateAlarm, photoDraft: PhotoReference? = null, done: () -> Unit) = action {
        app.engine.save(plan, profile, photoDraft = photoDraft)
        val next = dao.scheduledAt(plan.id)
        messages.emit(if (next == null) "Будильник сохранён и выключен" else "Будильник прозвонит через ${duration(next - System.currentTimeMillis())}")
        done()
    }
    fun enabled(id: String, value: Boolean) = action { app.engine.enable(id, value) }
    fun delete(id: String) = action { app.engine.delete(id) }
    fun skip(id: String) = action { app.engine.skip(id) }
    val scheduleBusy = MutableStateFlow(false)
    val scheduleCompleted = MutableStateFlow(0)
    val audioEvents = dao.observeAudioEvents().distinctUntilChanged().map { it.mapNotNull(TechnicalJournal::decode) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun scheduleAction(block: suspend () -> Unit) {
        if (!scheduleBusy.compareAndSet(false, true)) return
        action {
            try { block() } finally { scheduleBusy.value = false }
        }
    }

    fun skipTomorrow(ids: Set<String>, allowOneShot: Boolean, groupId: String? = null) = scheduleAction {
        val result = app.engine.skipTomorrow(ids, allowOneShot, groupId)
        val message = buildList {
            if (result.changed > 0) add("Пропущено на завтра: ${result.changed}. Остальное расписание сохранено.")
            if (result.notScheduled > 0) add("Без звонка на завтра или выключены: ${result.notScheduled}.")
            if (result.alreadySkipped > 0) add("Уже пропущены: ${result.alreadySkipped}.")
        }.joinToString(" ")
        messages.emit(message.ifBlank { "У группы нет будильников на завтра." })
        scheduleCompleted.value++
    }

    fun undoSkip(id: String, day: Long) = scheduleAction {
        app.engine.undoSkip(id, day)
        messages.emit("Пропуск отменён. Расписание обновлено.")
    }

    fun createGroup(name: String, ids: Set<String>, done: () -> Unit) = scheduleAction {
        app.engine.createGroup(name, ids)
        done()
    }

    fun editGroup(id: String, name: String, cancelBackups: Boolean, done: () -> Unit) = scheduleAction {
        app.engine.editGroup(id, name, cancelBackups)
        done()
    }

    fun groupEnabled(id: String, enabled: Boolean) = scheduleAction { app.engine.setGroupEnabled(id, enabled) }
    fun removeGroup(id: String, deleteAlarms: Boolean) = scheduleAction { app.engine.removeGroup(id, deleteAlarms) }
    fun moveToGroup(ids: Set<String>, groupId: String?, done: () -> Unit) = scheduleAction {
        app.engine.moveAlarms(ids, groupId)
        done()
    }

    fun undoGroupSkip(id: String) = scheduleAction {
        val count = app.engine.undoGroupSkip(id)
        messages.emit(if (count == 0) "У группы нет пропуска на завтра." else "Восстановлено расписаний: $count.")
    }

    fun restoreBackup(id: String) = scheduleAction {
        app.engine.restoreBackup(id)
        messages.emit("Резервный сигнал восстановлен")
    }

    fun disableSelected(ids: Set<String>) = scheduleAction {
        val count = app.engine.disableAll(ids)
        messages.emit("Выключено расписаний: $count.")
        scheduleCompleted.value++
    }

    fun endCurrentRings(ids: Set<String>) = action {
        val count = app.engine.endCurrentRings(ids)
        messages.emit("Завершено звонков: $count.")
    }

    fun duplicate(plan: AlarmPlan, minutes: Int) = action {
        val copy=app.engine.duplicateLater(plan.id, minutes)
        messages.emit("Будильник добавлен на %02d:%02d".format(copy.hour,copy.minute))
    }
    fun quick() = action {
        val plan=app.engine.quick() ?: return@action
        messages.emit("Будильник «Через 20 минут» добавлен на " + java.time.Instant.ofEpochMilli(plan.oneShotAt!!).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")))
    }
    fun enhanced(value:Boolean)=action {app.settings.enhanced(value);app.engine.refreshPresentation()}
    val confirmingCheck = MutableStateFlow<CheckKey?>(null)
    val ringingForeground = app.ringingForeground

    fun confirmCheck(key: CheckKey, answer: String) {
        if (!confirmingCheck.compareAndSet(null, key)) return
        action {
            try {
                messages.emit(when (app.engine.confirmWake(key, answer)) {
                    CheckConfirmation.ACCEPTED, CheckConfirmation.ALREADY_CONFIRMED ->
                        ru.podyom.wakecheck.wakeConfirmedText(app.engine.cancelledBackups(key.runId))
                    CheckConfirmation.WRONG_ANSWER -> "Проверьте ответ"
                    CheckConfirmation.EXPIRED -> "Время подтверждения истекло"
                    else -> "Эта проверка уже изменилась"
                })
            } finally { confirmingCheck.value = null }
        }
    }

    fun exportDiagnostics(uri: Uri) = action {
        val report = withContext(Dispatchers.IO) {
            codec.encodeToString(app.journal.recent())
        }
        withContext(Dispatchers.IO) {
            val output = app.contentResolver.openOutputStream(uri) ?: error("Файл недоступен")
            output.bufferedWriter().use { it.write(report) }
        }
        messages.emit("Диагностика сохранена")
    }
    fun cancelCheck(key: CheckKey) = action { app.engine.cancelCheck(key) }
    fun test(fast: Boolean = false) = action {
        val p = AlarmPlan(UUID.randomUUID().toString(), missions = listOf(MissionSpec(count = 1)), wakeDelaySeconds = if (fast) 10 else 180, confirmSeconds = if(fast) 10 else 100)
        app.engine.save(p, PrivateAlarm(title = if (fast) "Тест проверки пробуждения" else "Тест будильника"), System.currentTimeMillis() + 10_000)
        messages.emit("Настоящий системный будильник установлен через 10 секунд")
    }
    fun systemTheme() = action { app.settings.systemTheme(true) }
    fun light(value: Boolean) = action { app.settings.light(value) }
    fun clock24(value: Boolean) = action { app.settings.clock24(value) }
    fun seen() = action { app.settings.seen() }
    fun toggleSleep() = action {
        val dao = app.privateDb.dao(); val current = dao.currentSleep()
        dao.putSleep(current?.copy(ended = System.currentTimeMillis()) ?: SleepRow(System.currentTimeMillis()))
    }
    fun clearHistory() = action { app.engine.clearHistory(); app.privateDb.dao().clearSleep() }
    fun export(uri: Uri) = action {
        val entries = app.runtime.dao().alarms().map { row -> val p = row.model(); BackupAlarm(p, (app.engine.profile(p.privateKey) ?: PrivateAlarm()).copy(photoId = null)) }
        val groupEntries = app.runtime.dao().observeGroups().first().map { row ->
            BackupGroup(row.model(), app.engine.profile(row.id)?.title ?: "Группа")
        }
        val backup = Backup(mediaDefaults = app.engine.mediaDefaults(), alarms = entries, settings = app.settings.flow.first(), groups = groupEntries,
            sleepReminder = app.settings.sleepRecord().settings)
        withContext(Dispatchers.IO) { app.contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { it.write(codec.encodeToString(backup)) } }
        messages.emit("Будильники экспортированы. Файл содержит ваши фразы и QR-коды")
    }
    fun import(uri: Uri) = action {
        val text = withContext(Dispatchers.IO) { app.contentResolver.openInputStream(uri)!!.use { stream ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) { val count = stream.read(buffer); if (count < 0) break; require(output.size() + count <= 1_048_576) { "Файл слишком большой" }; output.write(buffer, 0, count) }
            output.toByteArray().decodeToString()
        } }
        val backup = codec.decodeFromString<Backup>(text)
        require(backup.version in 1..2 && backup.alarms.size <= 500 && backup.groups.size <= 500) { "Неподдерживаемый формат" }
        backup.sleepReminder?.validate()
        backup.alarms.forEach { it.plan.validate(); require(it.profile.phrase.length in 1..500 && it.profile.title.length <= 100 && it.profile.qr.length <= 4096); require(it.plan.missions.none { m -> m.kind == MissionKind.QR } || it.profile.qr.isNotEmpty()) }
        require(backup.groups.all { it.name.trim().length in 1..60 } &&
            backup.groups.map { it.group.id }.distinct().size == backup.groups.size) { "Некорректные группы" }
        val imported = if (backup.version >= 2) backup.groups.associate { (group, name) ->
            group.id to app.engine.createGroup(name, enabled = group.enabled, cancelBackups = group.cancelBackups).id
        } else emptyMap()
        fun importedMedia(value: PrivateAlarm): PrivateAlarm {
            val context = getApplication<App>()
            val audio = Uri.parse(value.soundUri)
            val readableAudio = audio.scheme == "content" && (audio.authority in setOf("settings", "media") ||
                context.contentResolver.persistedUriPermissions.any { grant -> grant.uri == audio && grant.isReadPermission })
            return value.copy(photoId = null, soundUri = if (readableAudio) value.soundUri else "",
                videoUri = context.readableVideo(value.videoUri)?.toString().orEmpty())
        }
        backup.mediaDefaults?.let {
            app.engine.updateMedia(importedMedia(it), true, false)
            app.engine.updateMedia(importedMedia(it), false, false)
        }
        backup.alarms.forEach {
            app.engine.save(it.plan.copy(id = UUID.randomUUID().toString(), enabled = false,
                lastFiredEpochDay = null, groupSkipDays = it.plan.groupSkipDays.mapNotNull { (day, source) ->
                    imported[source]?.let { groupId -> day to groupId }
                }.toMap(), groupId = if (it.plan.quick) null else imported[it.plan.groupId]),
                importedMedia(it.profile))
        }
        backup.sleepReminder?.let { app.sleepReminders.configure(it) }
        app.settings.deduplicate(backup.settings.deduplicate)
        app.settings.light(backup.settings.light); app.settings.systemTheme(backup.settings.systemTheme); app.settings.clock24(backup.settings.clock24); app.settings.enhanced(backup.settings.enhancedCheck)
        messages.emit("Импортировано ${backup.alarms.size}. Включите нужные будильники. Выберите недоступные файлы видео и мелодий заново и снимите фотоэталоны")
    }
}
fun duration(millis: Long): String {
    val minutes = ((millis.coerceAtLeast(0) + 59_999) / 60_000)
    return if (minutes < 60) "$minutes мин" else "${minutes / 60} ч ${minutes % 60} мин"
}
