package ru.podyom.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.view.get
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.podyom.core.PrivateAlarm

internal fun Context.readableVideo(raw: String): Uri? {
    val uri = Uri.parse(raw)
    if (uri.scheme != "content" || !getSystemService(android.os.UserManager::class.java).isUserUnlocked) return null
    return try { uri.takeIf { contentResolver.persistedUriPermissions.any { grant -> grant.uri == uri && grant.isReadPermission } } }
    catch (_: SecurityException) { null }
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
        if (allowInheritance) ToggleRow("Общий фон", profile.commonVideo, "Использовать видео из общих параметров.") { change(profile.copy(commonVideo = it)) }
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
                if (preview) Box(Modifier.fillMaxWidth().height(160.dp)) {
                    AlarmVideo(profile, Modifier.matchParentSize())
                }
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
    key(uri) {
        AlarmVideoSurface(uri, profile.fitVideo, modifier) { failed = true }
    }
}

/** Clip both the Compose layer and its native child. TextureView transforms can extend past its layout. */
@Composable
internal fun AlarmVideoSurface(uri: Uri, fit: Boolean, modifier: Modifier, unavailable: () -> Unit) {
    val onUnavailable by rememberUpdatedState(unavailable)
    AndroidView(
        modifier = modifier.clipToBounds(),
        factory = { host ->
            FrameLayout(host).apply {
                outlineProvider = ViewOutlineProvider.BOUNDS
                clipToOutline = true
                addView(MutedVideoView(host, uri, fit) { onUnavailable() },
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
        },
        update = { (it[0] as MutedVideoView).setFit(fit) },
        onRelease = { (it[0] as MutedVideoView).close() },
    )
}
