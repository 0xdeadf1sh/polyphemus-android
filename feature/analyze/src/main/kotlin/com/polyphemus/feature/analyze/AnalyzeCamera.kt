package com.polyphemus.feature.analyze

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.annotation.SuppressLint
import android.util.Size
import android.view.MotionEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors
import kotlin.math.min
import androidx.compose.ui.geometry.Size as GeoSize

/** One still: JPEG bytes when CameraX gave a JPEG, else a bitmap; [rotation] turns it upright. */
class CameraShot(val jpeg: ByteArray?, val bitmap: Bitmap?, val rotation: Int)

/** Still capture through CameraX, 4:3 at up to ~12 MP; [square] draws the tongue guide. */
@Composable
fun AnalyzeCamera(
    front: Boolean,
    square: Boolean,
    /** Close-ups start zoomed so the phone stays past the lens's minimum focus distance. */
    zoom: Float = 1f,
    /** Hold back a shot whose centre is out of focus until the user retakes or keeps it. */
    checkSharp: Boolean = false,
    /** Close-up guides the user picks from; the first is shown first. Empty: no guide, no crop. */
    framings: List<Framing> = emptyList(),
    onCaptured: (CameraShot) -> Unit,
    onError: (Int) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }
    if (!granted) {
        Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.analyze_camera_denied))
            Button(onClick = { ask.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.analyze_camera_allow)) }
            OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.analyze_cancel)) }
        }
        return
    }
    val owner = LocalLifecycleOwner.current
    val fail = onError
    var useFront by remember { mutableStateOf(front) }
    val capture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(4000, 3000), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
                    )
                    .build(),
            )
            .build()
    }
    val executor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) { onDispose { executor.shutdown() } }
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    var busy by remember { mutableStateOf(false) }
    var blurry by remember { mutableStateOf<CameraShot?>(null) }
    var framing by remember { mutableStateOf(framings.firstOrNull()) }
    val currentFraming by rememberUpdatedState(framing)
    var issue by remember { mutableStateOf<LiveIssue?>(null) }
    var live by remember { mutableStateOf(false) }
    val analysis = remember {
        if (framings.isEmpty()) {
            null
        } else {
            ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build(),
                )
                .build()
        }
    }
    DisposableEffect(analysis) {
        val gate = IssueGate()
        var prev: IntArray? = null
        analysis?.setAnalyzer(executor) { img ->
            img.use {
                val f = currentFraming ?: return@use
                val (luma, w, h) = it.centreLuma(f)
                val now = blocks(luma, w, h)
                issue = gate.update(frameIssue(luma, w, h, prev, now))
                prev = now
            }
        }
        onDispose { analysis?.clearAnalyzer() }
    }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    LaunchedEffect(Unit) {
        provider = runCatching { ProcessCameraProvider.awaitInstance(context) }.getOrElse {
            onError(R.string.analyze_fail_camera)
            null
        }
    }
    DisposableEffect(provider, useFront) {
        val p = provider
        if (p != null) {
            val preview = Preview.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build(),
                )
                .build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val selector = if (useFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            p.unbindAll()
            val withLive = analysis?.let { a ->
                runCatching { p.bindToLifecycle(owner, selector, preview, capture, a) }.onFailure { p.unbindAll() }.getOrNull()
            }
            live = withLive != null
            issue = null
            (withLive?.let { Result.success(it) } ?: runCatching { p.bindToLifecycle(owner, selector, preview, capture) })
                .onSuccess { cam -> aim(cam, previewView, zoom) }
                .onFailure { onError(R.string.analyze_fail_camera) }
        }
        onDispose { p?.unbindAll() }
    }
    // Bars sit outside the preview so no control straddles the frame's edge.
    Column(modifier.fillMaxSize().background(Color.Black)) {
        framing?.let { f ->
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val shownIssue = issue.takeIf { live }
                Text(
                    stringResource(shownIssue?.prompt ?: f.prompt),
                    color = if (shownIssue != null) MaterialTheme.colorScheme.error else Color.White,
                )
                if (framings.size > 1) {
                    SingleChoiceSegmentedButtonRow {
                        framings.forEachIndexed { i, option ->
                            SegmentedButton(
                                selected = option == f,
                                onClick = { framing = option },
                                shape = SegmentedButtonDefaults.itemShape(i, framings.size),
                                icon = {},
                            ) { Text(stringResource(framingLabel(option))) }
                        }
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView({ previewView }, Modifier.fillMaxSize())
            if (square) {
                TongueGuide(Modifier.fillMaxSize())
                Text(
                    stringResource(R.string.analyze_camera_tongue),
                    color = Color.White,
                    modifier = Modifier.align(Alignment.TopCenter).padding(16.dp),
                )
            }
            framing?.let { CloseUpGuide(it, Modifier.fillMaxSize()) }
        }
        val held = blurry
        if (held != null) {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.analyze_camera_blurry), color = Color.White)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = {
                        blurry = null
                        onCaptured(held)
                    }) { Text(stringResource(R.string.analyze_camera_use)) }
                    Button(onClick = { blurry = null }) { Text(stringResource(R.string.analyze_camera_retake)) }
                }
            }
        }
        if (held == null) Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        ) {
            OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.analyze_cancel)) }
            OutlinedButton(enabled = !busy, onClick = { useFront = !useFront }) { Text(stringResource(R.string.analyze_camera_flip)) }
            Button(
                enabled = !busy && (framing == null || !live || issue == null),
                onClick = {
                    val f = framing
                    busy = true
                    capture.takePicture(
                        executor,
                        object : ImageCapture.OnImageCapturedCallback() {
                            override fun onCaptureSuccess(image: ImageProxy) {
                                val shot = runCatching {
                                    image.use { img ->
                                        val rotation = img.imageInfo.rotationDegrees
                                        if (img.format == ImageFormat.JPEG) {
                                            val buf = img.planes[0].buffer
                                            CameraShot(ByteArray(buf.remaining()).also { buf.get(it) }, null, rotation)
                                        } else {
                                            CameraShot(null, img.toBitmap(), rotation)
                                        }
                                    }
                                }.mapCatching { s -> if (f == null) s else cropShot(s, f) ?: error("undecodable") }
                                val sharp = shot.getOrNull()?.let { s ->
                                    !checkSharp || (runCatching { sharpness(s) }.getOrNull() ?: SHARP_MIN) >= SHARP_MIN
                                } ?: true
                                if (!sharp) blurry = shot.getOrNull()
                                busy = false
                                if (sharp) shot.onSuccess(onCaptured).onFailure { fail(R.string.analyze_fail_capture) }
                            }

                            override fun onError(exception: ImageCaptureException) {
                                busy = false
                                fail(R.string.analyze_fail_capture)
                            }
                        },
                    )
                },
            ) { Text(stringResource(R.string.analyze_camera_shoot)) }
        }
    }
}

private fun framingLabel(f: Framing): Int = when (f) {
    Framing.EYE -> R.string.analyze_framing_eye
    Framing.LID -> R.string.analyze_framing_lid
    Framing.SKIN -> R.string.analyze_framing_skin
}

/** Luma of the [f] crop region of an analysis frame; Y is unrotated, so the fractions swap. */
private fun ImageProxy.centreLuma(f: Framing): Triple<IntArray, Int, Int> {
    val (fu, fv) = f.uprightFractions()
    val sideways = imageInfo.rotationDegrees % 180 != 0
    val cw = (width * (if (sideways) fv else fu)).toInt()
    val ch = (height * (if (sideways) fu else fv)).toInt()
    val x0 = (width - cw) / 2
    val y0 = (height - ch) / 2
    val plane = planes[0]
    val buf = plane.buffer
    val rs = plane.rowStride
    val ps = plane.pixelStride
    return Triple(IntArray(cw * ch) { i -> buf.get((y0 + i / cw) * rs + (x0 + i % cw) * ps).toInt() and 0xFF }, cw, ch)
}

/** Solid: the stored crop. Dashed: where the eye, lid or spot goes. */
@Composable
private fun CloseUpGuide(f: Framing, modifier: Modifier) {
    Canvas(modifier) {
        // FIT_CENTER shows the whole 3:4 portrait frame; the guide is drawn on it, not on the view.
        val frameW = min(size.width, size.height * 3f / 4f)
        val cw = frameW * f.cropW
        val ch = frameW * f.cropH
        val c = Offset(size.width / 2f, size.height / 2f)
        drawRect(Color.White, Offset(c.x - cw / 2f, c.y - ch / 2f), GeoSize(cw, ch), style = Stroke(2.dp.toPx()))
        val ow = cw * f.ovalW
        val oh = ch * f.ovalH
        drawOval(
            Color.White,
            Offset(c.x - ow / 2f, c.y - oh / 2f),
            GeoSize(ow, oh),
            style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 12f))),
        )
    }
}

/** Zooms to [zoom], focuses on the centre once, then locks focus wherever the preview is tapped. */
@SuppressLint("ClickableViewAccessibility")
private fun aim(cam: Camera, view: PreviewView, zoom: Float) {
    val ctl = cam.cameraControl
    if (zoom != 1f) {
        val st = cam.cameraInfo.zoomState.value
        ctl.setZoomRatio(st?.let { zoom.coerceIn(it.minZoomRatio, it.maxZoomRatio) } ?: zoom)
    }
    ctl.startFocusAndMetering(FocusMeteringAction.Builder(SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f)).build())
    view.setOnTouchListener { _, e ->
        if (e.action == MotionEvent.ACTION_UP) {
            ctl.startFocusAndMetering(FocusMeteringAction.Builder(view.meteringPointFactory.createPoint(e.x, e.y)).disableAutoCancel().build())
        }
        true
    }
}

/** Outer square: the crop, side = frame's shorter side. Inner: the tongue box, side / 1.35. */
@Composable
private fun TongueGuide(modifier: Modifier) {
    Canvas(modifier) {
        // FIT_CENTER shows the whole 3:4 portrait frame; the guide is drawn on it, not on the view.
        val frameW = min(size.width, size.height * 3f / 4f)
        val frameH = frameW * 4f / 3f
        val outer = min(frameW, frameH)
        val inner = outer / 1.35f
        val c = Offset(size.width / 2f, size.height / 2f)
        drawRect(Color.White, Offset(c.x - outer / 2f, c.y - outer / 2f), GeoSize(outer, outer), style = Stroke(2.dp.toPx()))
        drawRect(
            Color.White,
            Offset(c.x - inner / 2f, c.y - inner / 2f),
            GeoSize(inner, inner),
            style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 12f))),
        )
    }
}
