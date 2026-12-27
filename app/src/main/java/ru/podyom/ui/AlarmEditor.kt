package ru.podyom.ui

import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Add
import kotlin.math.roundToInt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ru.podyom.app
import ru.podyom.core.*
import ru.podyom.data.PhotoReference
import ru.podyom.data.TechnicalEvent
import ru.podyom.missions.PhotoCamera
import ru.podyom.missions.PhotoThumbnail
import ru.podyom.missions.PracticeMission
import ru.podyom.ringing.Melodies
import ru.podyom.data.codec
import ru.podyom.missions.CodeScanner

private val alarmDraftSaver = Saver<AlarmPlan, String>(
    save = { codec.encodeToString(it) }, restore = { codec.decodeFromString<AlarmPlan>(it) },
)
private val profileDraftSaver = Saver<PrivateAlarm, String>(
    save = { codec.encodeToString(it) }, restore = { codec.decodeFromString<PrivateAlarm>(it) },
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable fun AlarmEditor(initial: AlarmPlan, privateInitial: PrivateAlarm, onClose: () -> Unit,
    onSave: (AlarmPlan, PrivateAlarm) -> Unit, onSavePhoto: ((AlarmPlan, PrivateAlarm, PhotoReference?) -> Unit)? = null) {
    var p by rememberSaveable(initial.id, stateSaver = alarmDraftSaver) { mutableStateOf(initial) }
    fun change(value: AlarmPlan) { p = value }
    var private by rememberSaveable(initial.id, stateSaver = profileDraftSaver) { mutableStateOf(privateInitial) }
    fun profile(value: PrivateAlarm) { private = value }
    var time by rememberSaveable { mutableStateOf("%02d:%02d".format(p.hour, p.minute)) }
    var attemptedSave by remember {mutableStateOf(false)}
    var scan by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    var photoDraft by remember(initial.id) { mutableStateOf<PhotoReference?>(null) }
    var practiceIndex by rememberSaveable(initial.id) { mutableStateOf<Int?>(null) }
    var takePhoto by remember { mutableStateOf(false) }
    var photoRemoved by rememberSaveable(initial.id) { mutableStateOf(false) }
    val storedPhoto by produceState<PhotoReference?>(null, private.photoId) {
        value = context.app.photoReferences.get(private.photoId)
    }
    val photo = photoDraft ?: storedPhoto.takeUnless { photoRemoved }
    var library by rememberSaveable(initial.id) { mutableStateOf<String?>(null) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if(uri != null) {
        try { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); profile(private.copy(commonSound = false, soundUri = uri.toString())) } catch (_: Exception) { error = "Не удалось сохранить доступ к файлу" }
    } }
    val systemPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        @Suppress("DEPRECATION") val uri = result.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        if(uri != null) profile(private.copy(commonSound = false, soundUri = uri.toString()))
    }
    fun submit() {
        attemptedSave=true
        try {
            val parsed = SmartTime.parse(time); time = SmartTime.normalize(time)
            val plan = p.copy(hour = parsed.hour, minute = parsed.minute, oneShotAt = if(parsed.hour==initial.hour && parsed.minute==initial.minute) p.oneShotAt else null); plan.validate()
            require(private.phrase.isNotBlank()) { "Введите фразу" }
            require(plan.missions.none { it.kind == MissionKind.QR } || private.qr.isNotEmpty()) { "Зарегистрируйте QR-код" }
            val usesPhoto = plan.missions.any { it.kind == MissionKind.PHOTO }
            val changedProfile = if (photoRemoved || !usesPhoto) private.copy(photoId = null) else private
            if (onSavePhoto != null) onSavePhoto(plan, changedProfile, photoDraft.takeIf { usesPhoto })
            else onSave(plan, changedProfile)
        } catch (e: Exception) { error = e.message ?: "Проверьте настройки" }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(modifier = Modifier.imePadding(), topBar = { TopAppBar(title = { Text("Редактор будильника") }, navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Закрыть редактор") } }) }, bottomBar = { Surface { Button(onClick = ::submit, modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) { Text("Сохранить будильник") } } }) { inset ->
            LazyColumn(Modifier.fillMaxSize().padding(inset).testTag("editor-content"), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                initial.skipEpochDays.sorted().forEach { day ->
                    val date = java.time.LocalDate.ofEpochDay(day)
                    if (date >= java.time.LocalDate.now() || initial.days.isEmpty()) item {
                        Text("Пропуск на ${date.format(java.time.format.DateTimeFormatter.ofPattern("d MMMM", java.util.Locale.forLanguageTag("ru")))} сохранится при редактировании. Отменить его можно в меню карточки.")
                    }
                }
                item { SmartTimeInput(time, { time = it;attemptedSave=false },showError=attemptedSave) }
                item { OutlinedTextField(private.title, { profile(private.copy(title = it.take(100))) }, label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
                if(!p.quick) item { Text("Повторение", style = MaterialTheme.typography.titleLarge); FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) { listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс").forEachIndexed { i, d -> FilterChip(p.days.contains(i+1), { change(p.copy(days = if(i+1 in p.days) p.days-(i+1) else p.days+(i+1), oneShotAt=null)) }, label = { Text(d) }) } }; Text(if(p.days.isEmpty()) "Один раз" else "Каждую выбранную неделю", style = MaterialTheme.typography.bodySmall) }
                item { HorizontalDivider(); Text("Сигнал", style = MaterialTheme.typography.titleLarge) }
                item {
                    ToggleRow("Общая мелодия", private.commonSound, "Использовать мелодию из общих параметров.") { profile(private.copy(commonSound = it)) }
                    val title = if (private.commonSound) "Общая" else if (private.soundUri.isNotBlank()) "Пользовательская мелодия"
                        else (Melodies.tone(private.melodyId) ?: Melodies.default).name
                    OutlinedButton(onClick = { library = "main" }) { Text("Мелодия · $title") }
                }
                item { VideoChoice(private, true, ::profile) }
                item {
                    Text("Уровень сигнала: ${(p.volume * 100).toInt()}% от системной громкости")
                    Slider(p.volume, { change(p.copy(volume = it)) }, valueRange = .05f..1f)
                    NumberSetting("Плавное усиление, секунд", p.rampSeconds, 0..120) { change(p.copy(rampSeconds = it)) }
                    ToggleRow("Вибрация", p.vibrate) { change(p.copy(vibrate = it)) }
                    ToggleRow("Приглушать во время задания", p.duckDuringMission,
                        "После начала задания звонок станет тише.") { change(p.copy(duckDuringMission = it)) }
                }
                if (!p.quick && p.duckDuringMission) item {
                    ToggleRow("Возвращать громкость при бездействии", p.restoreVolumeOnIdle,
                        "Если перестать выполнять задание, громкость будильника постепенно восстановится.") {
                        change(p.copy(restoreVolumeOnIdle = it))
                    }
                }
                item {
                    ToggleRow("Усилить сигнал без ответа", p.escalationSeconds != null,
                        if (p.quick) "Если не выключить звонок, включится запасная мелодия."
                        else "Если не начать задание, включится запасная мелодия.") { enabled ->
                        change(p.copy(escalationSeconds = if (enabled) 60 else null))
                    }
                    if (p.escalationSeconds != null) {
                        Text("Через")
                        FlowRow {
                            AlarmEscalation.intervals.forEach { seconds ->
                                FilterChip(p.escalationSeconds == seconds, { change(p.copy(escalationSeconds = seconds)) },
                                    label = { Text(if (seconds < 60) "$seconds с" else "${seconds / 60} мин") })
                            }
                        }
                        val title = (Melodies.tone(p.escalationSoundId) ?: Melodies.escalationDefault).name
                        OutlinedButton(onClick = { library = "backup" }) { Text("Резервная мелодия · $title") }
                    }
                }
                if (!p.quick) {
                    item {
                        ToggleRow("Независимый будильник", p.independent,
                            "Другие будильники не заменят этот звонок и не отменят его как резерв.") {
                            change(p.copy(independent = it))
                        }
                    }
                    item {
                        HorizontalDivider()
                        Text("Задания по порядку", style = MaterialTheme.typography.titleLarge)
                        Text("Пройди все задания сверху вниз, чтобы выключить звонок. Можно добавить до пяти.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                p.missions.forEachIndexed { index, m -> item(key="mission-$index") {
                    OutlinedCard { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Задание ${index+1}", style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) { MissionKind.entries.forEach { kind -> FilterChip(m.kind == kind, { val list = p.missions.toMutableList(); list[index] = m.copy(kind=kind, count=when(kind) { MissionKind.QR, MissionKind.PHOTO -> 1; MissionKind.STEPS, MissionKind.SHAKE -> 10; else -> 3 }); change(p.copy(missions=list)) }, label={Text(kind.title)}) } }
                        fun update(spec: MissionSpec) { val list = p.missions.toMutableList(); list[index]=spec; change(p.copy(missions=list)) }
                        if(m.kind !in setOf(MissionKind.QR, MissionKind.PHOTO)) NumberSetting(if(m.kind == MissionKind.MEMORY) "Раундов" else "Количество", m.count, 1..if(m.kind == MissionKind.MATH) 20 else 50) { update(m.copy(count=it)) }
                        if (m.kind == MissionKind.MATH) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                listOf("Легко", "Средне", "Сложно").forEachIndexed { index, label ->
                                    val level = index + 1
                                    FilterChip(m.difficulty == level, { update(m.copy(difficulty = level)) }, label = { Text(label) })
                                }
                            }
                            Text(when (m.difficulty) {
                                1 -> "Сложение и вычитание. Например, 7 + 4."
                                2 -> "Двузначные числа и таблица умножения. Например, 42 ÷ 7."
                                else -> "Два действия. Например, (18 − 7) × 3."
                            }, style = MaterialTheme.typography.bodySmall)
                        }
                        if(m.kind == MissionKind.MEMORY) { NumberSetting("Размер сетки", m.grid, 2..4) { update(m.copy(grid=it)) }; NumberSetting("Длина последовательности", m.length, 2..12) { update(m.copy(length=it)) } }
                        TextButton(onClick = { practiceIndex = index }) { Text("Попробовать задание") }
                        if(p.missions.size>1) TextButton(onClick={change(p.copy(missions=p.missions.filterIndexed { i,_ -> i!=index }))}) { Text("Убрать задание") }
                    } }
                } }
                if(!p.quick && p.missions.size<5) item { OutlinedButton(onClick={change(p.copy(missions=p.missions+MissionSpec()))},modifier=Modifier.fillMaxWidth()) { Text("Добавить задание") } }
                if(p.missions.any { it.kind == MissionKind.TEXT }) item { OutlinedTextField(private.phrase, {profile(private.copy(phrase=it.take(500)))},label={Text("Фраза для набора")}, modifier=Modifier.fillMaxWidth()) }
                if(p.missions.any { it.kind == MissionKind.QR }) item { Button(onClick={scan=true}) { Text(if(private.qr.isEmpty()) "Зарегистрировать код камерой" else "Заменить зарегистрированный код") }; Text(if(private.qr.isEmpty()) "Код ещё не сохранён" else "Код сохранён локально. Другие коды не подойдут.") }
                if (p.missions.any { it.kind == MissionKind.PHOTO }) item {
                    Text("Эталон фотографии", style = MaterialTheme.typography.titleLarge)
                    Text("Признаки и маленькая миниатюра сохраняются только на телефоне.")
                    if (photo == null) Text("Эталон не задан. При звонке можно будет пройти математику.")
                    PhotoThumbnail(photo)
                    FlowRow {
                        Button(onClick = { takePhoto = true }) { Text(if (photo == null) "Снять эталон" else "Заменить эталон") }
                        if (photo != null) TextButton(onClick = { photoRemoved = true; photoDraft = null }) { Text("Удалить эталон") }
                    }
                }
                if(!p.quick) item { HorizontalDivider(); Text("Повторно не засну", style=MaterialTheme.typography.titleLarge); ToggleRow("Проверить, что я проснулся", p.wakeCheck, "После задания попрошу подтвердить, что ты уже встал.") {change(p.copy(wakeCheck=it))} }
                if(p.wakeCheck) {
                    item {
                        Text("Режим проверки", style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (mode in WakeCheckMode.entries) {
                                FilterChip(selected = p.checkMode == mode, onClick = {
                                    change(p.copy(strictCheck = mode == WakeCheckMode.STRICT,
                                        smartCheck = mode == WakeCheckMode.SMART))
                                }, label = { Text(when (mode) {
                                    WakeCheckMode.NORMAL -> "Обычный"
                                    WakeCheckMode.SMART -> "Умный"
                                    WakeCheckMode.STRICT -> "Строгий"
                                }) })
                            }
                        }
                        Text(when (p.checkMode) {
                            WakeCheckMode.NORMAL -> "Когда придёт время, подтверди пробуждение кнопкой."
                            WakeCheckMode.STRICT -> "Для каждого подтверждения нужно самостоятельно решить пример."
                            WakeCheckMode.SMART -> if (p.independent)
                                "Независимый будильник всегда требует ручного подтверждения."
                            else "Экспериментальный режим. Задание следующего связанного будильника может подтвердить первую проверку. Если данных мало, появится обычная проверка."
                        }, style = MaterialTheme.typography.bodySmall)
                    }
                    item { Text("Задержка после задания"); FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) { listOf(1,3,5,10,15,20).forEach { minutes -> FilterChip(p.wakeDelaySeconds==minutes*60,{change(p.copy(wakeDelaySeconds=minutes*60))}, label={Text("$minutes мин")}) } }; NumberSetting("Своя задержка, минут",p.wakeDelaySeconds/60,1..1440) {change(p.copy(wakeDelaySeconds=it*60))} }
                    item { Text("Время на ответ"); FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) { listOf(30,60,100,120).forEach { seconds -> FilterChip(p.confirmSeconds==seconds,{change(p.copy(confirmSeconds=seconds))},label={Text("$seconds с")}) } }; NumberSetting("Контрольных проверок",p.checkCount,1..3) {change(p.copy(checkCount=it))}; if(p.checkCount>1) NumberSetting("Между проверками, минут",p.laterCheckSeconds/60,1..1440) {change(p.copy(laterCheckSeconds=it*60))}; Text("Если ответа нет, сигнал зазвонит снова. После задания цикл продолжится.",style=MaterialTheme.typography.bodySmall) }
                }
                if(p.quick) item {
                    Text("Быстрый будильник отключается обычным подтверждением, без заданий и проверки пробуждения.")
                    OutlinedButton(onClick={change(p.copy(quick=false,missions=listOf(MissionSpec()),wakeCheck=true))}) {Text("Добавить задания и проверку")}
                }
                item { HorizontalDivider(); Text("Отложить",style=MaterialTheme.typography.titleLarge); NumberSetting("Максимум откладываний · 0 = выключено",p.snoozeLimit,0..10) {change(p.copy(snoozeLimit=it))}; NumberSetting("Интервал, минут",p.snoozeSeconds/60,1..60) {change(p.copy(snoozeSeconds=it*60))} }
                error?.let { item { Text(it,color=MaterialTheme.colorScheme.error) } }
            }
        }
        library?.let { mode ->
            val backup = mode == "backup"
            MelodyLibrary(if (backup) PrivateAlarm(melodyId = p.escalationSoundId) else private, p.volume, backup,
                onChoose = { id ->
                    if (backup) change(p.copy(escalationSoundId = id)) else profile(private.copy(commonSound = false, melodyId = id, soundUri = ""))
                }, onClose = { library = null },
                onSystem = {
                    systemPicker.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false))
                }, onFile = { filePicker.launch(arrayOf("audio/*")) })
        }
        practiceIndex?.let { index ->
            p.missions.getOrNull(index)?.let { PracticeMission(it, private, photo, onClose = { practiceIndex = null }) }
        }
        if (takePhoto) PhotoCamera(null, onClose = { takePhoto = false },
            onReference = { photoDraft = it; takePhoto = false },
            onError = { context.app.journal.report(TechnicalEvent.PHOTO_CAMERA_ERROR) })
        if(scan) Dialog(onDismissRequest={scan=false},properties=DialogProperties(usePlatformDefaultWidth=false)) { Surface { Column(Modifier.fillMaxSize().systemBarsPadding().padding(20.dp)) { Text("Наведите камеру на свой код",style=MaterialTheme.typography.headlineSmall); CodeScanner(onCode={profile(private.copy(qr=it));scan=false}, modifier=Modifier.weight(1f)); TextButton(onClick={scan=false}) {Text("Отмена")} } } }
    }
}
@Composable fun NumberSetting(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            IconButton(onClick = { onChange(value - 1) }, enabled = value > range.first) {
                Icon(Icons.Outlined.Remove, "Уменьшить: $label")
            }
            Text(value.toString(), style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = { onChange(value + 1) }, enabled = value < range.last) {
                Icon(Icons.Outlined.Add, "Увеличить: $label")
            }
        }
        Slider(value.toFloat(), { onChange(it.roundToInt().coerceIn(range)) }, valueRange = range.first.toFloat()..range.last.toFloat())
    }
}
