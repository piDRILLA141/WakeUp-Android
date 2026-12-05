package ru.podyom.ui

import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.podyom.app
import ru.podyom.ringing.Melodies

@Composable
internal fun CommonMediaSettings(vm: MainViewModel, count: Int) {
    val defaults by vm.defaults.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf(false) }
    var sound by rememberSaveable { mutableStateOf(false) }
    var apply by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val context = LocalContext.current
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.action {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.app.engine.updateMedia(defaults.copy(soundUri = uri.toString()), true, false)
        }
    }
    val system = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        @Suppress("DEPRECATION")
        result.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)?.let { vm.media(defaults.copy(soundUri = it.toString()), true, false) }
    }
    OutlinedButton(onClick = { open = true }) { Text("Общие параметры будильников") }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text("Общие параметры будильников") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            TextButton(onClick = { sound = true }) { Text("Мелодия · " + (if (defaults.soundUri.isBlank()) Melodies.tone(defaults.melodyId)?.name ?: "Рассвет" else "Выбранный файл или системный звук")) }
            TextButton(onClick = { apply = true }, enabled = count > 0) { Text("Применить мелодию ко всем") }
            VideoChoice(defaults, false) { vm.media(it, false, false) }
            TextButton(onClick = { apply = false }, enabled = count > 0) { Text("Применить фон ко всем") }
        } }, confirmButton = { TextButton(onClick = { open = false }) { Text("Готово") } })
    if (sound) MelodyLibrary(defaults, .8f, false, { vm.media(defaults.copy(soundUri = "", melodyId = it), true, false) },
        { sound = false }, { system.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER).putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM).putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)) },
        { file.launch(arrayOf("audio/*")) })
    apply?.let { music ->
        AlertDialog(onDismissRequest = { apply = null }, title = { Text(if (music) "Применить общую мелодию?" else "Применить общий фон?") },
            text = { Text("Будильников: $count. Выбранный параметр будет наследоваться при следующих звонках.") },
            confirmButton = { TextButton(onClick = { vm.media(defaults, music, true); apply = null }) { Text("Применить") } },
            dismissButton = { TextButton(onClick = { apply = null }) { Text("Отмена") } })
    }
}
