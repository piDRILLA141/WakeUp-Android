package ru.podyom.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.podyom.core.PrivateAlarm

internal fun Context.readableVideo(raw: String): Uri? {
    val uri = Uri.parse(raw)
    return uri.takeIf { it.scheme == "content" && contentResolver.persistedUriPermissions.any { grant -> grant.uri == it && grant.isReadPermission } }
}

@Composable
internal fun VideoChoice(profile: PrivateAlarm, allowInheritance: Boolean, change: (PrivateAlarm) -> Unit) {
    val context = LocalContext.current
    var error by remember { mutableStateOf(false) }
    var preview by remember(profile.videoUri) { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            error = runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isFailure
            if (!error) change(profile.copy(videoUri = uri.toString(), commonVideo = false))
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Фон будильника", style = MaterialTheme.typography.titleLarge)
        if (allowInheritance) ToggleRow("Общий фон", profile.commonVideo) { change(profile.copy(commonVideo = it)) }
        if (!allowInheritance || !profile.commonVideo) {
            if (profile.videoUri.isNotEmpty()) {
                val info by produceState<Pair<Long, Bitmap?>?>(null, profile.videoUri) {
                    value = null
                    value = withContext(Dispatchers.IO) {
                        runCatching {
                            val reader = MediaMetadataRetriever()
                            try {
                                reader.setDataSource(context, requireNotNull(context.readableVideo(profile.videoUri)))
                                val ms = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                                ms to reader.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 90)
                            } finally { reader.release() }
                        }.getOrNull()
                    }
                }
                info?.second?.let { Image(it.asImageBitmap(), null, Modifier.size(128.dp, 72.dp)) }
                Text(info?.let { "Длительность · %d:%02d".format(it.first / 60000, it.first / 1000 % 60) } ?: "Если файл недоступен, выберите видео заново")
                TextButton(onClick = { preview = !preview }) { Text(if (preview) "Закрыть предпросмотр" else "Предпросмотр видео") }
                if (preview) AlarmVideo(profile, Modifier.fillMaxWidth().height(160.dp))
                ToggleRow("Уместить видео целиком", profile.fitVideo) { change(profile.copy(fitVideo = it)) }
                TextButton(onClick = { change(profile.copy(videoUri = "")) }) { Text("Убрать видео") }
            }
            OutlinedButton(onClick = { picker.launch(arrayOf("video/*")) }) { Text(if (profile.videoUri.isEmpty()) "Выбрать видео" else "Заменить видео") }
            Text("Видео без звука может появиться на экране блокировки.", style = MaterialTheme.typography.bodySmall)
            if (error) Text("Не удалось сохранить доступ к видео")
        }
    }
}

@Composable
internal fun AlarmVideo(profile: PrivateAlarm, modifier: Modifier) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (!lifecycle.isAtLeast(Lifecycle.State.RESUMED) || profile.videoUri.isBlank()) return
    val context = LocalContext.current
    val uri = remember(profile.videoUri) { context.readableVideo(profile.videoUri) } ?: return
    var failed by remember(uri) { mutableStateOf(false) }
    if (failed) return
    key(uri, profile.fitVideo) {
        AndroidView(modifier = modifier, factory = { host ->
            FrameLayout(host).also { frame ->
                val video = VideoView(host)
                frame.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
                video.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
                video.setOnErrorListener { _, _, _ -> failed = true; true }
                video.setOnPreparedListener { player ->
                    player.setVolume(0f, 0f)
                    player.isLooping = true
                    fun resize() {
                        val w = player.videoWidth
                        val h = player.videoHeight
                        if (w <= 0 || h <= 0 || frame.width == 0 || frame.height == 0) return
                        val sx = frame.width.toFloat() / w
                        val sy = frame.height.toFloat() / h
                        val scale = if (profile.fitVideo) minOf(sx, sy) else maxOf(sx, sy)
                        video.layoutParams = FrameLayout.LayoutParams((w * scale).toInt(), (h * scale).toInt(), Gravity.CENTER)
                    }
                    resize()
                    frame.addOnLayoutChangeListener { _, l,t,r,b,ol,ot,or,ob ->
                        if (r-l != or-ol || b-t != ob-ot) resize()
                    }
                    video.start()
                }
                runCatching { video.setVideoURI(uri) }.onFailure { failed = true }
            }
        }, onRelease = { frame ->
            val video = frame.getChildAt(0) as VideoView
            video.setOnPreparedListener(null)
            video.stopPlayback()
        }, update = {})
    }
}
