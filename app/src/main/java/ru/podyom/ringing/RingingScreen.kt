package ru.podyom.ringing

import android.app.KeyguardManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import ru.podyom.app
import ru.podyom.core.*
import ru.podyom.missions.*
import ru.podyom.ui.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable fun RingingScreen(
    target: RingingTarget, vm: RingingViewModel, loaded: List<AlarmRun>?, unlocked: Boolean, onUnlock: () -> Unit, onClose: () -> Unit,
    now: Long, clock24: Boolean = true,
) {
    val id = target.runId
    val route = target.check
    val runs = loaded.orEmpty()
    val run = runs.firstOrNull { it.id == id }
    val confirming by vm.confirming.collectAsStateWithLifecycle()
    val feedback by vm.message.collectAsStateWithLifecycle()
    val message = feedback?.takeIf { run != null && it.belongsTo(run) }?.text.orEmpty()
    var emergency by rememberSaveable(run?.state, run?.checkIndex, run?.cycle) {mutableStateOf(false)}
    var phrase by rememberSaveable(run?.state, run?.checkIndex, run?.cycle) {mutableStateOf("")}
    var queuedConfirmation by remember { mutableStateOf<Set<RingKey>>(emptySet()) }
    val queue = remember(runs) { RingingPriority.ordered(runs) }
    val context=LocalContext.current
    val profileKey = run?.plan?.privateKey
    val private by key(profileKey, unlocked) {
        produceState<PrivateAlarm?>(null) {
            if (unlocked && profileKey != null) value = vm.profile(profileKey)
        }
    }
    val routePage = route?.let { checkPage(it, loaded, now) }
    val inlineCheck = if (route != null) routePage == CheckPage.ACTIVE
        else run?.state == RunState.WAKE_CHECK_ACTIVE && run.deadline > now
    BackHandler {onClose()} // Leaving the screen never changes the durable state.
    val cameraMission = run?.state == RunState.MISSION_RUNNING && run.mission.kind in setOf(MissionKind.PHOTO, MissionKind.QR)
    val activeVideo = private?.takeIf { it.videoUri.isNotEmpty() && !cameraMission &&
        (inlineCheck || (run?.sounding == true && route == null)) }
    AlarmPanel(
        scrollKey = run?.state,
        balanceVertically = route == null && (run?.state == RunState.RINGING || run?.state == RunState.RE_RINGING),
        video = { modifier -> activeVideo?.let { AlarmVideo(it, modifier) } },
    ) foreground@{
        AlarmScreenHeader(clock24, compact = inlineCheck)
        if (route != null) {
            when (checkNotNull(routePage)) {
                CheckPage.ACTIVE -> if (run != null) {
                    ru.podyom.wakecheck.WakeCheckPanel(run, { vm.confirm(route, it) },
                        { emergency = true }, busy = confirming == route)
                    if (message.isNotBlank()) Text(message)
                }
                CheckPage.LOADING -> Text("Загрузка проверки…")
                CheckPage.CONFIRMED -> Text(if (run != null && run.automaticChecks > 0 && route.index == 0)
                    automaticWakeText else ru.podyom.wakecheck.wakeConfirmedText(run?.cancelledBackups ?: 0), style = MaterialTheme.typography.headlineMedium)
                CheckPage.EXPIRED, CheckPage.RE_RING -> Text("Время подтверждения истекло")
                CheckPage.CANCELLED -> Text("Проверка отменена")
                CheckPage.MISSING -> Text("Проверка не найдена")
                CheckPage.CHANGED -> Text("Это уведомление больше не относится к текущей проверке")
            }
            if (!inlineCheck) {
                TextButton(onClick = onClose) { Text("Закрыть экран") }
            }
            return@foreground
        }
        Text(private?.title?:"Пора встречать утро",style=MaterialTheme.typography.headlineMedium)
        if(run==null) {Text(if (loaded == null) "Загрузка состояния…" else "Событие не найдено"); TextButton(onClick=onClose) {Text("Закрыть экран")};return@foreground}
        if (!unlocked) {
            Text("После перезагрузки разблокируйте телефон для доступа к вашей фразе, коду и мелодии.")
            Button(onClick={context.getSystemService(KeyguardManager::class.java).requestDismissKeyguard(context as ComponentActivity,object:KeyguardManager.KeyguardDismissCallback(){ override fun onDismissSucceeded(){onUnlock()} })}) {Text("Разблокировать")}
        }
        when(run.state) {
            RunState.RINGING,RunState.RE_RINGING -> {
                Text(when {
                    run.plan.quick -> "Быстрый будильник · время вышло"
                    run.state == RunState.RE_RINGING -> "Проверка осталась без ответа. Давай попробуем ещё раз."
                    else -> when (val count = run.plan.missions.size) {
                        1 -> "1 задание для бодрого старта"
                        in 2..4 -> "$count задания для бодрого старта"
                        else -> "$count заданий для бодрого старта"
                    }
                })
                if(run.plan.quick) Button(onClick={vm.dismissQuick(run)},modifier=Modifier.fillMaxWidth().heightIn(min=60.dp)) {Text("Выключить будильник")}
                else Button(onClick={vm.start(run)},modifier=Modifier.fillMaxWidth().heightIn(min=56.dp)) {Text("Начать задание")}
            }
            RunState.MISSION_RUNNING -> {
                Text("Задание ${run.missionIndex+1} из ${run.plan.missions.size} · ${run.mission.kind.title}",style=MaterialTheme.typography.titleLarge)
                LinearProgressIndicator(progress={run.progress.toFloat()/run.mission.count},modifier=Modifier.fillMaxWidth())
                Text("Выполнено ${run.progress} из ${run.mission.count}")
                VolumeHint(run, context.app.engine.currentBoot)
                if (run.mission.kind == MissionKind.PHOTO) {
                    val photoId = private?.photoId
                    val reference by key(photoId) {
                        produceState<ru.podyom.data.PhotoReference?>(null) { value = vm.photo(photoId) }
                    }
                    PhotoMission(reference, { vm.photoMatched(id, run.version, photoId) }, { vm.fallback(run) }, { vm.cameraError(id) })
                } else {
                    MissionPanel(run.mission, Missions.challengeSeed(run), private,
                        onAnswer = { vm.answer(id, run.version, it) },
                        onMovement = { vm.movement(run, it) },
                        onPartial = { vm.partial(run, private, it) },
                        fallback = { vm.fallback(run) })
                }
            }
            RunState.WAITING_WAKE_CHECK -> {
                if (run.automaticChecks > 0) Text(automaticWakeText)
                Text("Проверка впереди", style = MaterialTheme.typography.headlineSmall)
                EventCountdown(run.eventAt) { "Вернёмся через $it. Можно закрыть приложение — проверка сохранена в системном расписании." }
                OutlinedButton(onClick = onClose) { Text("Продолжить утро") }
            }
            RunState.WAKE_CHECK_ACTIVE -> {
                if (inlineCheck) ru.podyom.wakecheck.WakeCheckPanel(run,{answer->vm.confirm(run.checkKey,answer)},{emergency=true}, busy = confirming == run.checkKey)
                else Text("Время подтверждения истекло")
            }
            RunState.SNOOZED -> {
                EventCountdown(run.eventAt) { "Сигнал отложен на $it" }
                OutlinedButton(onClick = onClose) { Text("Закрыть экран") }
            }
            RunState.COMPLETED,RunState.CANCELLED -> {Text(if(run.state==RunState.COMPLETED) "Хорошего тебе дня" else "Этот звонок завершён",style=MaterialTheme.typography.headlineLarge);if (run.automaticChecks > 0) Text(automaticWakeText); if (run.cancelledBackups > 0) Text(ru.podyom.wakecheck.wakeConfirmedText(run.cancelledBackups)); Text("Следующее регулярное срабатывание остаётся в расписании.");Button(onClick=onClose){Text("Готово")}}
            RunState.MISSED -> { Text("Будильник пропущен"); Button(onClick=onClose) { Text("Закрыть экран") } }
            RunState.SCHEDULED -> Text("Будильник запланирован на ${date(run.eventAt)}")
        }
        if (run.sounding && queue.size > 1) {
            Text("Незавершённых звонков: ${queue.size}", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { queuedConfirmation = queue.map { it.ringKey }.toSet() }) {
                Text("Завершить текущие звонки")
            }
        }
        if(message.isNotBlank()) Text(message,color=MaterialTheme.colorScheme.error)
        if(run.sounding && run.snoozes<run.plan.snoozeLimit) OutlinedButton(onClick={vm.snooze(run)},modifier=Modifier.fillMaxWidth()) {Text("Отложить · ${run.plan.snoozeSeconds/60} мин (${run.plan.snoozeLimit-run.snoozes} осталось)")}
        if(!run.terminal && run.state != RunState.WAKE_CHECK_ACTIVE) TextButton(onClick={emergency=true}) {Text("Не могу выполнить · аварийное завершение")}
    }
    if (queuedConfirmation.isNotEmpty() && run?.sounding == true) AlertDialog(
        onDismissRequest = { queuedConfirmation = emptySet() },
        title = { Text("Завершить выбранные звонки?") },
        text = { Text("Незавершённые задания останутся в истории. Будущие сигналы и проверки сохранятся.") },
        confirmButton = { TextButton(onClick = {
            vm.endCurrentRings(queuedConfirmation)
            queuedConfirmation = emptySet()
        }) { Text("Завершить звонки") } },
        dismissButton = { TextButton(onClick = { queuedConfirmation = emptySet() }) { Text("Отмена") } },
    )
    if(emergency && (inlineCheck || route == null && run?.terminal == false)) AlertDialog(onDismissRequest={emergency=false},title={Text("Завершить текущий звонок и проверки?")},text={Column {Text("Если вам плохо или задание недоступно, можно остановиться. Введите «ЗАВЕРШИТЬ». Случай сохранится в истории без штрафов.");OutlinedTextField(phrase,{phrase=it},label={Text("Подтверждение")})}},confirmButton={TextButton(onClick={if (route != null) vm.cancelCheck(route) else if (run?.state == RunState.WAKE_CHECK_ACTIVE) vm.cancelCheck(run.checkKey) else run?.let(vm::cancel);emergency=false},enabled=phrase.trim()=="ЗАВЕРШИТЬ"){Text("Завершить")}},dismissButton={TextButton(onClick={emergency=false}){Text("Вернуться")}})
}
@Composable
private fun EventCountdown(eventAt: Long, label: (String) -> String) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val remaining by produceState(duration(eventAt - System.currentTimeMillis()), lifecycle, eventAt) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val millis = eventAt - System.currentTimeMillis()
                value = duration(millis)
                if (millis <= 0) break
                delay((millis - 1) % 60_000L + 1)
            }
        }
    }
    Text(label(remaining))
}

@Composable
private fun AlarmScreenHeader(clock24: Boolean, compact: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val time by produceState(LocalTime.now(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = LocalTime.now()
                delay(60_000L - Math.floorMod(System.currentTimeMillis(), 60_000L))
            }
        }
    }
    val clock = time.format(DateTimeFormatter.ofPattern(if (clock24) "HH:mm" else "hh:mm a", java.util.Locale.forLanguageTag("ru")))
    val brand = @Composable {
        Text("ПОДЪЁМ", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.testTag("ringing-brand"))
    }
    if (compact) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            brand()
            Text(clock, style = MaterialTheme.typography.titleLarge)
        }
    } else {
        brand()
        Text(clock, style = MaterialTheme.typography.displayLarge)
    }
}

@Composable internal fun MissionPanel(spec: MissionSpec, seed: Int, private: PrivateAlarm?,
    onAnswer: (String) -> Unit, onMovement: (Int) -> Unit, fallback: () -> Unit,
    onPartial: (String) -> Unit = {}) {
    var input by rememberSaveable(seed) {mutableStateOf("")}
    when(spec.kind) {
        MissionKind.MATH,MissionKind.TEXT -> {
            Text(if(spec.kind==MissionKind.MATH) Missions.math(seed,spec.difficulty).text else private?.phrase?:"Разблокируйте телефон",style=MaterialTheme.typography.headlineSmall)
            OutlinedTextField(input, {
                input = it.take(512)
                if (spec.kind == MissionKind.TEXT) onPartial(input)
            }, label={Text(if(spec.kind==MissionKind.MATH) "Ответ" else "Введите фразу")},keyboardOptions=KeyboardOptions(keyboardType=if(spec.kind==MissionKind.MATH) KeyboardType.Number else KeyboardType.Text,autoCorrectEnabled=false),modifier=Modifier.fillMaxWidth())
            Button(onClick={onAnswer(input)},enabled=spec.kind==MissionKind.MATH || private!=null,modifier=Modifier.fillMaxWidth()){Text("Проверить")}
        }
        MissionKind.MEMORY -> MemoryPanel(seed, spec, onAnswer, onPartial)
        MissionKind.QR -> {Text("Отсканируйте зарегистрированный код");if (!private?.qr.isNullOrBlank()) CodeScanner(onCode = onAnswer, modifier = Modifier.fillMaxWidth().height(240.dp))
            else Text("Код недоступен. Зарегистрируйте его в редакторе или разблокируйте телефон.")
            TextButton(onClick = fallback) { Text("Заменить математикой") }
        }
        MissionKind.SHAKE,MissionKind.STEPS -> SensorMission(spec.kind,onMovement,fallback)
        MissionKind.PHOTO -> error("Photo missions require a private reference")
    }
}
@Composable
private fun MemoryPanel(seed: Int, spec: MissionSpec, onAnswer: (String) -> Unit, onPartial: (String) -> Unit) {
    val sequence = remember(seed) { Missions.memory(seed, spec.grid, spec.length) }
    var showing by rememberSaveable(seed) { mutableStateOf(true) }
    var highlighted by remember(seed) { mutableIntStateOf(-1) }
    var entered by rememberSaveable(seed) { mutableStateOf("") }
    var firstDisplay by rememberSaveable(seed) { mutableStateOf(true) }
    // Only the initial display blocks input. Replays can be interrupted and grant no extra time.
    LaunchedEffect(seed, showing) {
        highlighted = -1
        if (!showing) return@LaunchedEffect
        delay(400)
        for (tile in sequence) {
            highlighted = tile
            delay(600)
            highlighted = -1
            delay(250)
        }
        firstDisplay = false
        showing = false
    }
    Text(if (showing) "Запомните порядок подсветки" else "Повторите последовательность")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(spec.grid) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(spec.grid) { col ->
                    val index = row * spec.grid + col
                    val color = if (index == highlighted) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant
                    Button(onClick = {
                        showing = false
                        val value = if (entered.isEmpty()) index.toString() else "$entered,$index"
                        if (value.count { it == ',' } + 1 == sequence.size) {
                            entered = ""
                            onAnswer(value)
                            if (value != sequence.joinToString(",")) showing = true
                        } else {
                            entered = value
                            onPartial(value)
                        }
                    }, enabled = !firstDisplay, modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                        contentPadding = PaddingValues(2.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = color, disabledContainerColor = color,
                            contentColor = if (index == highlighted) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant)) { Text("${index + 1}") }
                }
            }
        }
    }
    TextButton(onClick = { entered = ""; showing = true }, enabled = !showing) { Text("Показать ещё раз") }
}

@Composable
private fun VolumeHint(run: AlarmRun, boot: Int) {
    val duck = MissionVolume.valid(run, android.os.SystemClock.elapsedRealtime(), boot) ?: return
    val owner = LocalLifecycleOwner.current
    val growingAt = duck.anchor + duck.grace
    val fullAt = duck.leftAt?.plus(MissionVolume.LEAVE_MS) ?: (growingAt + MissionVolume.RESTORE_MS)
    val hint by key(duck) {
        produceState("", owner) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (duck.leftAt == null) {
                    delay((growingAt - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    value = "Громкость увеличивается"
                }
                delay((fullAt - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
                value = "Продолжите задание, чтобы приглушить звук"
            }
        }
    }
    androidx.compose.animation.AnimatedVisibility(visible = hint.isNotEmpty()) {
        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}
