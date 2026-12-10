package ru.podyom.missions

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import java.nio.ByteBuffer
import java.util.concurrent.Executors

internal fun copyScannerLuma(source: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int, target: ByteArray) {
    val origin = source.position()
    if (pixelStride == 1) {
        val rows = source.duplicate()
        for (y in 0 until height) {
            rows.position(origin + y * rowStride)
            rows.get(target, y * width, width)
        }
    } else {
        for (y in 0 until height) for (x in 0 until width) {
            target[y * width + x] = source.get(origin + y * rowStride + x * pixelStride)
        }
    }
}

@Composable fun CodeScanner(onCode: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current; val lifecycle = LocalLifecycleOwner.current
    var permitted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED) }
    var error by remember { mutableStateOf<String?>(null) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permitted=it }
    val callback by rememberUpdatedState(onCode)
    val preview = if (permitted) remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } } else null
    Column(modifier, verticalArrangement=Arrangement.spacedBy(12.dp)) {
        if(!permitted) { Text("Камера нужна только для локального сканирования кода."); Button(onClick={request.launch(Manifest.permission.CAMERA)}) {Text("Разрешить камеру")} }
        else if (preview != null) AndroidView(factory={preview},modifier=Modifier.fillMaxWidth().weight(1f))
        error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
    }
    DisposableEffect(preview, lifecycle) {
        if (preview == null) onDispose {} else {
            val executor = Executors.newSingleThreadExecutor()
            val main = ContextCompat.getMainExecutor(context)
            val future = ProcessCameraProvider.getInstance(context)
            var disposed = false
            var provider: ProcessCameraProvider? = null
            var previewUse: Preview? = null
            var analysisUse: ImageAnalysis? = null
            future.addListener({
                if(!disposed) try {
                    provider = future.get()
                    previewUse = Preview.Builder().build().also { it.surfaceProvider=preview.surfaceProvider }
                    val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE,BarcodeFormat.EAN_13,BarcodeFormat.EAN_8,BarcodeFormat.CODE_128,BarcodeFormat.CODE_39,BarcodeFormat.UPC_A,BarcodeFormat.ITF,BarcodeFormat.DATA_MATRIX))) }
                    var lastValue = ""; var lastAt = 0L
                    var luminance = ByteArray(0)
                    analysisUse = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build().also { analysis ->
                        analysis.setAnalyzer(executor) { image ->
                            try {
                                val plane = image.planes[0]
                                val size = image.width * image.height
                                if (luminance.size != size) luminance = ByteArray(size)
                                copyScannerLuma(plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride, luminance)
                                val source = PlanarYUVLuminanceSource(luminance, image.width, image.height, 0, 0, image.width, image.height, false)
                                val decoded = try { reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text }
                                catch (_: NotFoundException) { null } finally { reader.reset() }
                                decoded?.let { value -> if(value.length<=4096 && (value!=lastValue || System.currentTimeMillis()-lastAt>1500)) {
                                    lastValue=value;lastAt=System.currentTimeMillis();main.execute {if(!disposed) callback(value)}
                                } }
                            } catch (_: Exception) { /* Unreadable frame is not a match. */ } finally { image.close() }
                        }
                    }
                    provider!!.bindToLifecycle(lifecycle,CameraSelector.DEFAULT_BACK_CAMERA,previewUse,analysisUse)
                } catch (_: Exception) { error="Камера недоступна. Проверьте разрешение или выберите другое задание." }
            },main)
            onDispose {
                disposed = true
                analysisUse?.clearAnalyzer()
                try { provider?.unbind(*listOfNotNull(previewUse, analysisUse).toTypedArray()) }
                finally { executor.shutdown() }
            }
        }
    }
}
