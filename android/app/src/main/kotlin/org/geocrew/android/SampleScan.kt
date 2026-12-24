package org.geocrew.android

import android.Manifest
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.SampleActions

/**
 * What the QR code in a picture says; null when none is seen in it whole.
 * [luma] is how light each point is, a row of [width] after another, each
 * [rowStride] after the one before; the last may end where its points do.
 */
internal fun qrIn(luma: ByteArray, rowStride: Int, width: Int, height: Int): String? {
    val full = if (luma.size < rowStride * height) luma.copyOf(rowStride * height) else luma
    val picture = PlanarYUVLuminanceSource(full, rowStride, height, 0, 0, width, height, false)
    return try {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(picture)), mapOf(DecodeHintType.TRY_HARDER to true)).text.trim().ifEmpty { null }
    } catch (_: ReaderException) {
        null
    }
}

/** The features [output] of [SampleActions.FIND] names: a layer and a fid each. */
internal fun foundSamples(output: JsonObject?): List<Pair<String, Long>> = (output?.get("found") as? JsonArray).orEmpty().mapNotNull { f ->
    val o = f as? JsonObject
    val layer = (o?.get("layer") as? JsonPrimitive)?.contentOrNull
    val fid = (o?.get("fid") as? JsonPrimitive)?.longOrNull
    if (layer != null && fid != null) layer to fid else null
}

/**
 * Finds a sample of the open project by its label: the camera's picture over
 * the whole screen, looked at until a QR code is seen, and under it a field
 * for a number typed in, for a label that is wet, torn or not made here, and
 * for a phone that may not use its camera. The one with that number goes to
 * [onFound]; of several the user picks one; that there is none is said, and
 * the camera goes on looking.
 */
@Composable
fun SampleScan(graph: AppGraph, onFound: (layer: String, fid: Long) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var allowed by remember { mutableStateOf(mayUseCamera(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    // Once for each time it is opened: turned down, the number can still be typed.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!allowed && !asked) {
            asked = true
            ask.launch(Manifest.permission.CAMERA)
        }
    }
    var typed by rememberSaveable { mutableStateOf("") }
    // The number looked for last, and those that have it: null while none was, or while it is being looked for.
    var wanted by remember { mutableStateOf<String?>(null) }
    var found by remember { mutableStateOf<List<Pair<String, Long>>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val texts = FailureTexts(unsaved = stringResource(R.string.geo_book_unsaved), failed = failures(), start = stringResource(R.string.start_failed))

    fun find(number: String) {
        wanted = number
        found = null
        failure = null
        scope.launch {
            val done = graph.invoke(SampleActions.FIND, buildJsonObject { put("number", number) })
            // Another was looked for since.
            if (wanted != number) return@launch
            if (done !is Outcome.Done) {
                failure = texts.of(done)
                return@launch
            }
            val those = foundSamples(done.output as? JsonObject)
            found = those
            those.singleOrNull()?.let { (layer, fid) -> onFound(layer, fid) }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            // The same label stays in view for many pictures: it is looked for once.
            if (allowed) CodeCamera(Modifier.fillMaxSize()) { if (it != wanted) find(it) }
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.close), tint = Color.White)
                }
                Surface(Modifier.align(Alignment.BottomCenter).padding(12.dp).widthIn(max = 560.dp).fillMaxWidth(), shape = MaterialTheme.shapes.large) {
                    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val number = wanted
                        val those = found
                        when {
                            failure != null -> Text(failure.orEmpty(), color = MaterialTheme.colorScheme.error)
                            number != null && those?.isEmpty() == true -> Text(stringResource(R.string.geo_scan_none, number.take(60)), color = MaterialTheme.colorScheme.error)
                            number != null && those != null && those.size > 1 -> {
                                Text(stringResource(R.string.geo_scan_several, number.take(60), those.size))
                                for ((i, sample) in those.withIndex()) {
                                    Text(
                                        "${i + 1}  ${sample.first}", maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { onFound(sample.first, sample.second) }.padding(vertical = 12.dp),
                                    )
                                }
                            }
                            else -> Text(stringResource(if (allowed) R.string.geo_scan_how else R.string.geo_scan_no_camera))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedTextField(
                                typed, { typed = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.geo_scan_number)) }, singleLine = true,
                                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { if (typed.isNotBlank()) find(typed.trim()) }),
                            )
                            Button(onClick = { find(typed.trim()) }, enabled = typed.isNotBlank()) { Text(stringResource(R.string.geo_scan_find)) }
                        }
                    }
                }
            }
        }
    }
}

// The back camera's picture, zoomed with two fingers; each code seen in it goes to [onCode], and the light can be put on.
@Composable
private fun CodeCamera(modifier: Modifier, onCode: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var none by remember { mutableStateOf(false) }
    var hasLight by remember { mutableStateOf(false) }
    var light by remember { mutableStateOf(false) }
    val onSeen by rememberUpdatedState(onCode)
    val controller = remember {
        LifecycleCameraController(context).apply {
            setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            // The usual 640 × 480 loses the squares of a label's small code.
            imageAnalysisResolutionSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
            isPinchToZoomEnabled = true
        }
    }
    DisposableEffect(lifecycle) {
        val looking = Executors.newSingleThreadExecutor()
        controller.setImageAnalysisAnalyzer(looking, ImageAnalysis.Analyzer { picture -> picture.use { p -> codeIn(p)?.let { code -> context.mainExecutor.execute { onSeen(code) } } } })
        controller.bindToLifecycle(lifecycle)
        controller.initializationFuture.addListener({
            if (!controller.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                if (controller.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) controller.cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA else none = true
            }
        }, context.mainExecutor)
        val on = Observer<ZoomState> { hasLight = controller.cameraInfo?.hasFlashUnit() == true }
        controller.zoomState.observe(lifecycle, on)
        onDispose {
            controller.zoomState.removeObserver(on)
            controller.clearImageAnalysisAnalyzer()
            controller.unbind()
            looking.shutdown()
        }
    }
    Box(modifier) {
        AndroidView(
            factory = { PreviewView(it).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                this.controller = controller
            } },
            modifier = Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (none) Text(stringResource(R.string.geo_scan_no_lens), color = Color.White, modifier = Modifier.align(Alignment.TopCenter).padding(top = 72.dp, start = 24.dp, end = 24.dp))
            if (hasLight) {
                TextButton(onClick = { light = !light; controller.enableTorch(light) }, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    Text(stringResource(if (light) R.string.geo_scan_light_off else R.string.geo_scan_light_on), color = Color.White)
                }
            }
        }
    }
}

// The code in the camera's picture [p]: of its first plane, which is how light each point is.
private fun codeIn(p: ImageProxy): String? {
    val plane = p.planes.firstOrNull() ?: return null
    val buffer = plane.buffer
    buffer.rewind()
    return qrIn(ByteArray(buffer.remaining()).also(buffer::get), plane.rowStride, p.width, p.height)
}
