package ru.podyom.wakecheck

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.platform.LocalContext
import ru.podyom.app
import ru.podyom.ui.AlarmVideo
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import ru.podyom.core.*

fun remainingText(deadline:Long,now:Long):String {
    val seconds=((deadline-now).coerceAtLeast(0)+999)/1000
    return "%02d:%02d".format(seconds/60,seconds%60)
}
@Composable fun WakeCheckPanel(run:AlarmRun,onConfirm:(String)->Unit,onEmergency:()->Unit,busy:Boolean=false) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now = remember(run.checkKey, run.deadline) { mutableLongStateOf(System.currentTimeMillis()) }
    val expired by remember(now, run.deadline) { derivedStateOf { now.longValue >= run.deadline } }
    var answer by rememberSaveable(run.id,run.checkIndex,run.cycle){mutableStateOf("")}
    LaunchedEffect(lifecycle, now, run.deadline) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val time = System.currentTimeMillis()
                now.longValue = time
                if (time >= run.deadline) break
                delay(minOf(250L, run.deadline - time))
            }
        }
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Text("ТЫ ТОЧНО ПРОСНУЛСЯ?",style=MaterialTheme.typography.headlineMedium)
        Text("Подтверди пробуждение, чтобы будильник не повторился")
        CheckCountdown(run, now, Modifier.align(androidx.compose.ui.Alignment.CenterHorizontally))
        if(run.plan.strictCheck) {
            Text(Missions.wakeCheckMath(run.seed + run.checkIndex + run.cycle).text,style=MaterialTheme.typography.headlineMedium)
            OutlinedTextField(answer,{answer=it},label={Text("Ответ для подтверждения")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
        }
        Button(onClick={onConfirm(answer)},enabled=!expired && !busy,modifier=Modifier.fillMaxWidth().heightIn(min=60.dp)) {Text(if (busy) "Подтверждение…" else "ДА, Я ПРОСНУЛСЯ")}
        if (expired) Text("Время подтверждения истекло")
        Text("Если не подтвердить, сигнал повторится",style=MaterialTheme.typography.bodySmall)
        TextButton(onClick=onEmergency) {Text("Аварийное завершение")}
    }
}

@Composable
private fun CheckCountdown(run: AlarmRun, now: LongState, modifier: Modifier) {
    val text by remember(run.deadline, now) { derivedStateOf { remainingText(run.deadline, now.longValue) } }
    Box(modifier.size(152.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
        CircularProgressIndicator(progress = { ((run.deadline - now.longValue) / (run.plan.confirmSeconds * 1000f)).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxSize(), strokeWidth = 7.dp)
        Text(text, style = MaterialTheme.typography.headlineLarge)
    }
}

internal fun nextSecondTick(deadline: Long, now: Long): Long = Math.floorMod(deadline - now - 1, 1000L) + 1
@Composable
fun ActiveWakeCheckHost(
    runs: List<AlarmRun>, confirm: (CheckKey, String) -> Unit, cancel: (CheckKey) -> Unit,
    confirming: CheckKey? = null,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var now by remember(runs) { mutableLongStateOf(System.currentTimeMillis()) }
    val run = nextActiveCheck(runs, maxOf(now, System.currentTimeMillis())) ?: return
    LaunchedEffect(lifecycle, run.checkKey, run.deadline) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (System.currentTimeMillis() < run.deadline) {
                delay((run.deadline - System.currentTimeMillis()).coerceAtLeast(1L))
            }
            // A foreground dialog yields at the deadline even before Room reports the next state.
            now = System.currentTimeMillis()
        }
    }
    var emergency by rememberSaveable(run.id, run.cycle, run.checkIndex){mutableStateOf(false)}
    var phrase by rememberSaveable(run.id, run.cycle, run.checkIndex){mutableStateOf("")}
    var answerError by rememberSaveable(run.id,run.checkIndex,run.cycle){mutableStateOf(false)}
    val app = LocalContext.current.app
    val profile by produceState<PrivateAlarm?>(null, run.plan.privateKey) { value = app.engine.profile(run.plan.privateKey) }
    AlertDialog(onDismissRequest={},confirmButton={},text={Box {
        profile?.let { AlarmVideo(it, Modifier.matchParentSize()) }
        Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .92f))
            .verticalScroll(rememberScrollState()).padding(8.dp)) {
        WakeCheckPanel(run,{answer->
            if(run.plan.strictCheck && answer.toIntOrNull()!=Missions.wakeCheckMath(run.seed + run.checkIndex + run.cycle).answer) answerError=true
            else {answerError=false;confirm(run.checkKey,answer)}
        },{emergency=true}, busy = confirming == run.checkKey)
        if(answerError) Text("Проверьте ответ",color=MaterialTheme.colorScheme.error)
    }}})
    if(emergency) AlertDialog(onDismissRequest={emergency=false},title={Text("Завершить эту проверку?")},text={Column {
        Text("Введите ЗАВЕРШИТЬ. Остальные будильники сохранятся.")
        OutlinedTextField(phrase,{phrase=it},label={Text("Подтверждение завершения")})
    }},confirmButton={TextButton(onClick={cancel(run.checkKey);emergency=false},enabled=phrase.trim()=="ЗАВЕРШИТЬ"){Text("Завершить")}},dismissButton={TextButton(onClick={emergency=false}){Text("Вернуться")}})
}
