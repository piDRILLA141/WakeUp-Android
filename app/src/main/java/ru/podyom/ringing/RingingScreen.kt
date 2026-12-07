package ru.podyom.ringing

import android.app.KeyguardManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import ru.podyom.app
import ru.podyom.core.*
import ru.podyom.missions.*
import ru.podyom.ui.*
import ru.podyom.wakecheck.CheckRoute
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable fun RingingScreen(
    id: String, vm: RingingViewModel, onClose: () -> Unit,
    route: CheckRoute? = null, clock24: Boolean = true, openRing: (String) -> Unit = {},
) {
    val loaded by vm.runs.collectAsStateWithLifecycle()
    val runs = loaded.orEmpty()
    val run = runs.firstOrNull { it.id == id }
    val confirming by vm.confirming.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var now by remember {mutableLongStateOf(System.currentTimeMillis())}
    var emergency by rememberSaveable(run?.state, run?.checkIndex, run?.cycle) {mutableStateOf(false)}
    var phrase by rememberSaveable {mutableStateOf("")}
    var queuedConfirmation by rememberSaveable {mutableStateOf<List<String>>(emptyList())}
    val queue = RingingPriority.ordered(runs)
    val context=LocalContext.current
    var unlockRevision by remember {mutableIntStateOf(0)}
    var private by remember(id) {mutableStateOf<PrivateAlarm?>(null)}
    LaunchedEffect(route?.key, run?.plan?.privateKey, unlockRevision) {
        private = run?.let { vm.profile(it.plan.privateKey) }
    }
    val routePage = route?.let { checkPage(it.key, loaded, now) }
    val inlineCheck = if (route != null) routePage == CheckPage.ACTIVE
        else run?.state == RunState.WAKE_CHECK_ACTIVE && run.deadline > now
    val showEventCountdown = route == null && (run?.state == RunState.WAITING_WAKE_CHECK || run?.state == RunState.SNOOZED)
    LaunchedEffect(route?.key, run?.state, run?.deadline, run?.eventAt, showEventCountdown) {
        now = System.currentTimeMillis()
        val remaining = (run?.deadline ?: 0L) - now
        if (run?.state == RunState.WAKE_CHECK_ACTIVE && remaining > 0) {
            delay(remaining)
            now = System.currentTimeMillis()
        } else if (showEventCountdown) {
            while (now < run.eventAt) {
                delay(minOf(1000, run.eventAt - now))
                now = System.currentTimeMillis()
            }
        }
    }
    val clockTime by produceState(LocalTime.now()) {
        while (true) {
            value = LocalTime.now()
            delay(60_000L - Math.floorMod(System.currentTimeMillis(), 60_000L))
        }
    }
    BackHandler {onClose()} // Leaving the screen never changes the durable state.
    Surface(Modifier.fillMaxSize()) {
        // Video and controls share the safe viewport. The landscape belongs to the home card.
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
            val cameraMission = run?.state == RunState.MISSION_RUNNING && run.mission.kind in setOf(MissionKind.PHOTO, MissionKind.QR)
            val activeVideo = private?.takeIf { it.videoUri.isNotEmpty() && !cameraMission &&
                (inlineCheck || (run?.sounding == true && route == null)) }
            activeVideo?.let { AlarmVideo(it, Modifier.matchParentSize()) }
            Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(alpha = .92f), MaterialTheme.shapes.large)
                    .padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) foreground@{
                    AlarmScreenHeader(clockTime, clock24, compact = inlineCheck)
                    if (route != null) {
                        when (checkNotNull(routePage)) {
                            CheckPage.ACTIVE -> if (run != null) {
                                ru.podyom.wakecheck.WakeCheckPanel(run, { vm.confirm(route.key, it) },
                                    { emergency = true }, busy = confirming == route.key)
                                if (message.isNotBlank()) Text(message)
                            }
                            CheckPage.LOADING -> Text("Загрузка проверки…")
                            CheckPage.CONFIRMED -> Text(ru.podyom.wakecheck.wakeConfirmedText(run?.cancelledBackups ?: 0), style = MaterialTheme.typography.headlineMedium)
                            CheckPage.EXPIRED -> Text("Время подтверждения истекло")
                            CheckPage.RE_RING -> {
                                Text("Время проверки истекло. Будильник звонит снова.")
                                Button(onClick = { openRing(id) }) { Text("Открыть повторный звонок") }
                            }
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
                    if (private == null && !context.app.unlocked) {
                        Text("После перезагрузки разблокируйте телефон для доступа к вашей фразе, коду и мелодии.")
                        Button(onClick={context.getSystemService(KeyguardManager::class.java).requestDismissKeyguard(context as ComponentActivity,object:KeyguardManager.KeyguardDismissCallback(){ override fun onDismissSucceeded(){unlockRevision++} })}) {Text("Разблокировать")}
                    }
                    when(run.state) {
                        RunState.RINGING,RunState.RE_RINGING -> {
                            Text(if(run.plan.quick) "Быстрый будильник · время вышло" else if(run.state==RunState.RE_RINGING) "Проверка осталась без ответа. Давай попробуем ещё раз." else "${run.plan.missions.size} заданий для бодрого старта")
                            if(run.plan.quick) Button(onClick={vm.dismissQuick(id)},modifier=Modifier.fillMaxWidth().heightIn(min=60.dp)) {Text("Выключить будильник")}
                            else Button(onClick={vm.start(id)},modifier=Modifier.fillMaxWidth().heightIn(min=56.dp)) {Text("Начать задание")}
                        }
                        RunState.MISSION_RUNNING -> {
                            Text("Задание ${run.missionIndex+1} из ${run.plan.missions.size} · ${run.mission.kind.title}",style=MaterialTheme.typography.titleLarge)
                            LinearProgressIndicator(progress={run.progress.toFloat()/run.mission.count},modifier=Modifier.fillMaxWidth())
                            Text("Выполнено ${run.progress} из ${run.mission.count}")
                            if (run.mission.kind == MissionKind.PHOTO) {
                                val photoId = private?.photoId
                                val reference by produceState<ru.podyom.data.PhotoReference?>(null, photoId, unlockRevision) {
                                    value = vm.photo(photoId)
                                }
                                PhotoMission(reference, { vm.photoMatched(id, run.version, photoId) }, { vm.fallback(id) }, { vm.cameraError(id) })
                            } else {
                                MissionPanel(run.mission, Missions.challengeSeed(run), private,
                                    onAnswer = { vm.answer(id, run.version, it) },
                                    onMovement = { vm.movement(id, run.missionIndex, run.cycle, run.mission.kind, it) },
                                    fallback = { vm.fallback(id) })
                            }
                        }
                        RunState.WAITING_WAKE_CHECK -> {Text("Проверка впереди",style=MaterialTheme.typography.headlineSmall);Text("Вернёмся через ${duration(run.eventAt-now)}. Можно закрыть приложение — проверка сохранена в системном расписании.");OutlinedButton(onClick=onClose){Text("Продолжить утро")}}
                        RunState.WAKE_CHECK_ACTIVE -> {
                            ru.podyom.wakecheck.WakeCheckPanel(run,{answer->vm.confirm(run.checkKey,answer)},{emergency=true}, busy = confirming == run.checkKey)
                        }
                        RunState.SNOOZED -> {Text("Сигнал отложен на ${duration(run.eventAt-now)}");OutlinedButton(onClick=onClose){Text("Закрыть экран")}}
                        RunState.COMPLETED,RunState.CANCELLED -> {Text(if(run.state==RunState.COMPLETED) "Хорошего тебе дня" else "Этот звонок завершён",style=MaterialTheme.typography.headlineLarge);if (run.cancelledBackups > 0) Text(ru.podyom.wakecheck.wakeConfirmedText(run.cancelledBackups)); Text("Следующее регулярное срабатывание остаётся в расписании.");Button(onClick=onClose){Text("Готово")}}
                        RunState.MISSED -> { Text("Будильник пропущен"); Button(onClick=onClose) { Text("Закрыть экран") } }
                        RunState.SCHEDULED -> Text("Будильник запланирован на ${date(run.eventAt)}")
                    }
                    if (run.sounding && queue.size > 1) {
                        Text("Незавершённых звонков: ${queue.size}", style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { queuedConfirmation = queue.map { it.id } }) {
                            Text("Завершить текущие звонки")
                        }
                    }
                    if(message.isNotBlank()) Text(message,color=MaterialTheme.colorScheme.error)
                    if(run.sounding && run.snoozes<run.plan.snoozeLimit) OutlinedButton(onClick={vm.snooze(id)},modifier=Modifier.fillMaxWidth()) {Text("Отложить · ${run.plan.snoozeSeconds/60} мин (${run.plan.snoozeLimit-run.snoozes} осталось)")}
                    if(!run.terminal) TextButton(onClick={emergency=true}) {Text("Не могу выполнить · аварийное завершение")}
                }
            }
        }
    }
    // A saved check route is historical once its key stops matching. Keep hosting the current check.
    if (!inlineCheck) {
        ru.podyom.wakecheck.ActiveWakeCheckHost(runs, vm::confirm, vm::cancelCheck, confirming = confirming)
    }
    if (queuedConfirmation.isNotEmpty()) AlertDialog(
        onDismissRequest = { queuedConfirmation = emptyList() },
        title = { Text("Завершить выбранные звонки?") },
        text = { Text("Незавершённые задания останутся в истории. Будущие сигналы и проверки сохранятся.") },
        confirmButton = { TextButton(onClick = {
            vm.endCurrentRings(queuedConfirmation.toSet())
            queuedConfirmation = emptyList()
        }) { Text("Завершить звонки") } },
        dismissButton = { TextButton(onClick = { queuedConfirmation = emptyList() }) { Text("Отмена") } },
    )
    if(emergency && (inlineCheck || route == null && run?.terminal == false)) AlertDialog(onDismissRequest={emergency=false},title={Text("Завершить текущий звонок и проверки?")},text={Column {Text("Если вам плохо или задание недоступно, можно остановиться. Введите «ЗАВЕРШИТЬ». Случай сохранится в истории без штрафов.");OutlinedTextField(phrase,{phrase=it},label={Text("Подтверждение")})}},confirmButton={TextButton(onClick={if (route != null) vm.cancelCheck(route.key) else if (run?.state == RunState.WAKE_CHECK_ACTIVE) vm.cancelCheck(run.checkKey) else vm.cancel(id);emergency=false},enabled=phrase.trim()=="ЗАВЕРШИТЬ"){Text("Завершить")}},dismissButton={TextButton(onClick={emergency=false}){Text("Вернуться")}})
}
@Composable
private fun AlarmScreenHeader(time: LocalTime, clock24: Boolean, compact: Boolean) {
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
    onAnswer: (String) -> Unit, onMovement: (Int) -> Unit, fallback: () -> Unit) {
    var input by rememberSaveable(seed) {mutableStateOf("")}
    when(spec.kind) {
        MissionKind.MATH,MissionKind.TEXT -> {
            Text(if(spec.kind==MissionKind.MATH) Missions.math(seed,spec.difficulty).text else private?.phrase?:"Разблокируйте телефон",style=MaterialTheme.typography.headlineSmall)
            OutlinedTextField(input,{input=it},label={Text(if(spec.kind==MissionKind.MATH) "Ответ" else "Введите фразу")},keyboardOptions=KeyboardOptions(keyboardType=if(spec.kind==MissionKind.MATH) KeyboardType.Number else KeyboardType.Text,autoCorrectEnabled=false),modifier=Modifier.fillMaxWidth())
            Button(onClick={onAnswer(input)},enabled=spec.kind==MissionKind.MATH || private!=null,modifier=Modifier.fillMaxWidth()){Text("Проверить")}
        }
        MissionKind.MEMORY -> MemoryPanel(seed,spec,onAnswer)
        MissionKind.QR -> {Text("Отсканируйте зарегистрированный код");if (!private?.qr.isNullOrBlank()) CodeScanner(onCode = onAnswer, modifier = Modifier.fillMaxWidth().height(240.dp))
            else Text("Код недоступен. Зарегистрируйте его в редакторе или разблокируйте телефон.")}
        MissionKind.SHAKE,MissionKind.STEPS -> SensorMission(spec.kind,onMovement,fallback)
        MissionKind.PHOTO -> error("Photo missions require a private reference")
    }
}
@Composable private fun MemoryPanel(seed:Int,spec:MissionSpec,onAnswer:(String)->Unit) {
    val sequence=remember(seed){Missions.memory(seed,spec.grid,spec.length)}
    var showing by rememberSaveable(seed){mutableStateOf(true)}
    var highlighted by remember(seed){mutableIntStateOf(-1)}
    var entered by rememberSaveable(seed){mutableStateOf("")}
    var replay by rememberSaveable(seed){mutableIntStateOf(0)}
    var shownReplay by rememberSaveable(seed){mutableIntStateOf(-1)}
    LaunchedEffect(seed,replay) {if(shownReplay!=replay){showing=true;entered="";delay(400);for(tile in sequence){highlighted=tile;delay(600);highlighted=-1;delay(250)};showing=false;shownReplay=replay}}
    Text(if(showing) "Запомните порядок подсветки" else "Повторите последовательность")
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        repeat(spec.grid){ row -> Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) { repeat(spec.grid){ col -> val index=row*spec.grid+col
            Button(onClick={val list=(entered.takeIf{it.isNotEmpty()}?.split(',')?.map(String::toInt)?:emptyList())+index;entered=list.joinToString(",");if(list.size==sequence.size){onAnswer(entered);replay++}},enabled=!showing,modifier=Modifier.weight(1f).heightIn(min=56.dp),colors=ButtonDefaults.buttonColors(containerColor=if(index==highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,disabledContainerColor=if(index==highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)){Text("${index+1}")}
        } } }
    }
    TextButton(onClick={replay++}){Text("Показать ещё раз")}
}
