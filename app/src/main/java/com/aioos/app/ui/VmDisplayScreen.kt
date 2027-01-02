package com.aioos.app.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aioos.app.service.VmForegroundService
import com.aioos.app.service.VmSessionBus
import com.aioos.app.vm.DisplayScaleMode
import com.aioos.app.vm.VncKeySyms
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun VmDisplayScreen(
    onBackToSetup: () -> Unit,
    onStopVm: () -> Unit,
    keepScreenOn: Boolean,
    onKeepScreenOnChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val framebuffer by VmSessionBus.framebuffer.collectAsState()
    val vncStatus by VmSessionBus.vncStatus.collectAsState()
    val fbSize by VmSessionBus.fbSize.collectAsState()
    val isMuted by VmSessionBus.isMuted.collectAsState()
    val isPaused by VmSessionBus.isPaused.collectAsState()
    val activeConfig by VmSessionBus.activeConfig.collectAsState()
    val snapshotStatus by VmSessionBus.snapshotStatus.collectAsState()
    val serverClipboard by VmSessionBus.serverClipboard.collectAsState()
    val telemetry by VmSessionBus.telemetry.collectAsState()

    LaunchedEffect(serverClipboard) {
        val text = serverClipboard
        if (!text.isNullOrEmpty()) {
            runCatching { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)) }
        }
    }

    var trackpadMode by remember { mutableStateOf(false) }
    var scaleMode by remember { mutableStateOf(DisplayScaleMode.FIT) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var showToolbar by remember { mutableStateOf(true) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showNavBar by remember { mutableStateOf(true) }
    var showTelemetry by remember { mutableStateOf(true) }
    var showQwerty by remember { mutableStateOf(false) }
    var lastNavInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var lastDockInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var isLandscape by remember {
        mutableStateOf(
            context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        )
    }

    LaunchedEffect(showNavBar, lastNavInteraction, showMoreMenu) {
        if (showNavBar && !showMoreMenu) {
            delay(4500)
            showNavBar = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    var ctrlHeld by remember { mutableStateOf(false) }
    var altHeld by remember { mutableStateOf(false) }
    var winHeld by remember { mutableStateOf(false) }
    var shiftHeld by remember { mutableStateOf(false) }
    var capsLockOn by remember { mutableStateOf(false) }
    var showNumpad by remember { mutableStateOf(false) }

    var cursorX by remember { mutableFloatStateOf(fbSize.first / 2f) }
    var cursorY by remember { mutableFloatStateOf(fbSize.second / 2f) }
    var canvasSize by remember { mutableStateOf(IntSize(1, 1)) }

    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    var imeBuffer by remember { mutableStateOf(" ") }

    fun mapToVm(pos: Offset): Pair<Int, Int> {
        val cw = canvasSize.width.coerceAtLeast(1).toFloat()
        val ch = canvasSize.height.coerceAtLeast(1).toFloat()
        val fw = fbSize.first.coerceAtLeast(1).toFloat()
        val fh = fbSize.second.coerceAtLeast(1).toFloat()
        val drawW: Float
        val drawH: Float
        if (scaleMode == DisplayScaleMode.STRETCH) {
            drawW = cw * zoomScale
            drawH = ch * zoomScale
        } else {
            val baseScale = if (scaleMode == DisplayScaleMode.FILL) maxOf(cw / fw, ch / fh) else minOf(cw / fw, ch / fh)
            val scale = baseScale * zoomScale
            drawW = fw * scale
            drawH = fh * scale
        }
        val offX = (cw - drawW) / 2f + panOffset.x
        val offY = (ch - drawH) / 2f + panOffset.y
        val vx = (((pos.x - offX) / drawW) * fw).roundToInt().coerceIn(0, fbSize.first - 1)
        val vy = (((pos.y - offY) / drawH) * fh).roundToInt().coerceIn(0, fbSize.second - 1)
        return Pair(vx, vy)
    }

    fun sendKeyWithModifiers(keysym: Int) {
        val combo = buildList {
            if (ctrlHeld) add(VncKeySyms.CTRL_L)
            if (altHeld) add(VncKeySyms.ALT_L)
            if (winHeld) add(VncKeySyms.SUPER_L)
            if (shiftHeld) add(VncKeySyms.SHIFT_L)
            add(keysym)
        }
        if (combo.size == 1) {
            VmSessionBus.sendKeyTap(keysym)
        } else {
            VmSessionBus.sendKeyCombo(*combo.toIntArray())
            ctrlHeld = false
            altHeld = false
            winHeld = false
            shiftHeld = false
        }
    }

    DisposableEffect(activity) {
        val window = activity?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        if (window != null && controller != null) {
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
            controller.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (window != null && controller != null) {
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, true)
                controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { keyEvent ->
                val native = keyEvent.nativeKeyEvent
                val ks = VncKeySyms.fromAndroidKeyCode(native.keyCode, native.unicodeChar)
                if (ks != null) {
                    when (keyEvent.type) {
                        KeyEventType.KeyDown -> {
                            VmSessionBus.sendKeyEvent(ks, true)
                            true
                        }
                        KeyEventType.KeyUp -> {
                            VmSessionBus.sendKeyEvent(ks, false)
                            true
                        }
                        else -> false
                    }
                } else {
                    false
                }
            }
    ) {
        // Hidden single-space BasicTextField to capture Android soft keyboard input
        BasicTextField(
            value = imeBuffer,
            onValueChange = { newVal ->
                if (newVal.isEmpty()) {
                    sendKeyWithModifiers(VncKeySyms.BACKSPACE)
                } else if (newVal.length > 1) {
                    val typed = newVal.substring(1)
                    for (ch in typed) {
                        val ks = VncKeySyms.fromChar(ch)
                        if (ks != null) sendKeyWithModifiers(ks)
                    }
                }
                imeBuffer = " "
            },
            modifier = Modifier
                .size(1.dp)
                .focusRequester(focusRequester)
        )

        // Responsive Auto-Hide Top Navigation Bar (fills full width in Landscape, compact menu in Portrait)
        AnimatedVisibility(
            visible = showNavBar,
            enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut()
        ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF141518))
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            val isCompact = maxWidth < 560.dp
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onBackToSetup,
                    modifier = Modifier.height(32.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                ) {
                    Text("Home", fontSize = 11.sp, maxLines = 1, softWrap = false)
                }

                if (!isCompact) {
                    Surface(
                        color = Color(0xFF23252A),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = {
                                    isLandscape = !isLandscape
                                    activity?.requestedOrientation = if (isLandscape) {
                                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                    } else {
                                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                    }
                                },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    if (isLandscape) "Tilt (Port)" else "Tilt (Land)",
                                    color = Color(0xFFE0E0E0),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            TextButton(
                                onClick = { trackpadMode = !trackpadMode },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    if (trackpadMode) "Trackpad" else "Touch",
                                    color = if (trackpadMode) Color(0xFF80CBC4) else Color(0xFFE0E0E0),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            TextButton(
                                onClick = {
                                    focusRequester.requestFocus()
                                    keyboardController?.show()
                                },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    "Keyboard",
                                    color = Color(0xFFE0E0E0),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            TextButton(
                                onClick = {
                                    scaleMode = when (scaleMode) {
                                        DisplayScaleMode.FIT -> DisplayScaleMode.FILL
                                        DisplayScaleMode.FILL -> DisplayScaleMode.STRETCH
                                        DisplayScaleMode.STRETCH -> DisplayScaleMode.FIT
                                    }
                                },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    scaleMode.label,
                                    color = Color(0xFFE0E0E0),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            TextButton(
                                onClick = {
                                    showToolbar = !showToolbar
                                    if (showToolbar) lastDockInteraction = System.currentTimeMillis()
                                },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    if (showToolbar) "Keys ✓" else "Keys",
                                    color = if (showToolbar) Color(0xFF80CBC4) else Color(0xFFE0E0E0),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            TextButton(
                                onClick = { VmSessionBus.setMuted(!isMuted) },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    if (isMuted) "Unmute" else "Mute",
                                    color = Color(0xFFE0E0E0),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            if (activeConfig.vmId != null && !activeConfig.diskPath.isNullOrBlank()) {
                                TextButton(
                                    onClick = { VmForegroundService.saveFastSnapshot(context) },
                                    modifier = Modifier.height(30.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                ) {
                                    Text(
                                        "Fast Save",
                                        color = Color(0xFF80CBC4),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }

                            TextButton(
                                onClick = {
                                    if (isPaused) VmForegroundService.resumeVm(context)
                                    else VmForegroundService.pauseVm(context)
                                },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    if (isPaused) "Resume" else "Pause",
                                    color = if (isPaused) Color(0xFFA5D6A7) else Color(0xFFE0E0E0),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            TextButton(
                                onClick = { onKeepScreenOnChanged(!keepScreenOn) },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    if (keepScreenOn) "Awake ✓" else "Awake",
                                    color = if (keepScreenOn) Color(0xFF80CBC4) else Color(0xFFE0E0E0),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            TextButton(
                                onClick = { VmForegroundService.powerDown(context) },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    "Power",
                                    color = Color(0xFFFFCC80),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    FilledTonalButton(
                        onClick = onStopVm,
                        modifier = Modifier.height(32.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        )
                    ) {
                        Text("Stop", fontSize = 11.sp, maxLines = 1, softWrap = false)
                    }
                } else {
                    Surface(
                        color = Color(0xFF23252A),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = {
                                    isLandscape = !isLandscape
                                    activity?.requestedOrientation = if (isLandscape) {
                                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                    } else {
                                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                    }
                                },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    if (isLandscape) "Tilt (Port)" else "Tilt (Land)",
                                    color = Color(0xFFE0E0E0),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            TextButton(
                                onClick = {
                                    scaleMode = when (scaleMode) {
                                        DisplayScaleMode.FIT -> DisplayScaleMode.FILL
                                        DisplayScaleMode.FILL -> DisplayScaleMode.STRETCH
                                        DisplayScaleMode.STRETCH -> DisplayScaleMode.FIT
                                    }
                                },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    scaleMode.label,
                                    color = Color(0xFFE0E0E0),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            TextButton(
                                onClick = {
                                    showToolbar = !showToolbar
                                    if (showToolbar) lastDockInteraction = System.currentTimeMillis()
                                },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    if (showToolbar) "Keys ✓" else "Keys",
                                    color = if (showToolbar) Color(0xFF80CBC4) else Color(0xFFE0E0E0),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            Box {
                                TextButton(
                                    onClick = { showMoreMenu = true },
                                    modifier = Modifier.height(30.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                ) {
                                    Text("⋮", color = Color.White, fontSize = 14.sp, maxLines = 1)
                                }
                                DropdownMenu(
                                    expanded = showMoreMenu,
                                    onDismissRequest = { showMoreMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(if (trackpadMode) "Switch to Touch" else "Switch to Trackpad") },
                                        onClick = {
                                            trackpadMode = !trackpadMode
                                            showMoreMenu = false
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Open Keyboard") },
                                        onClick = {
                                            showMoreMenu = false
                                            focusRequester.requestFocus()
                                            keyboardController?.show()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (isMuted) "Unmute Audio" else "Mute Audio") },
                                        onClick = {
                                            VmSessionBus.setMuted(!isMuted)
                                            showMoreMenu = false
                                        }
                                    )
                                    if (activeConfig.vmId != null && !activeConfig.diskPath.isNullOrBlank()) {
                                        DropdownMenuItem(
                                            text = { Text("Fast Save (<10s Boot)") },
                                            onClick = {
                                                VmForegroundService.saveFastSnapshot(context)
                                                showMoreMenu = false
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(if (isPaused) "Resume VM" else "Pause VM (Freeze)") },
                                        onClick = {
                                            if (isPaused) VmForegroundService.resumeVm(context)
                                            else VmForegroundService.pauseVm(context)
                                            showMoreMenu = false
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (keepScreenOn) "Keep Screen On ✓" else "Keep Screen On (Off)") },
                                        onClick = {
                                            onKeepScreenOnChanged(!keepScreenOn)
                                            showMoreMenu = false
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Power Off (ACPI)") },
                                        onClick = {
                                            VmForegroundService.powerDown(context)
                                            showMoreMenu = false
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Stop VM", color = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            showMoreMenu = false
                                            onStopVm()
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        }

        if (showTelemetry) {
            val mins = telemetry.elapsedSeconds / 60L
            val secs = telemetry.elapsedSeconds % 60L
            val timeStr = "%02d:%02d".format(mins, secs)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0F172A))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "R:${"%.1f".format(telemetry.diskReadMbPerSec)} W:${"%.1f".format(telemetry.diskWriteMbPerSec)} MB/s • CPU:${telemetry.cpuLoadPercent}% • Free:${telemetry.freeRamMb}MB • $timeStr",
                    color = Color(0xFF7DD3FC),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "Hide",
                    color = Color(0xFF94A3B8),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .clickable { showTelemetry = false }
                )
            }
        }

        snapshotStatus?.let { statusText ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF263238))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = statusText,
                    color = Color(0xFF80CBC4),
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = { VmSessionBus.setSnapshotStatus(null) }) {
                    Text("OK", fontSize = 10.sp)
                }
            }
        }

        // Main VM Framebuffer Surface
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds()
                .onSizeChanged { canvasSize = it }
                .pointerInput(fbSize) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.size == 1) {
                                val ch = pressed.first()
                                val dy = ch.position.y - ch.previousPosition.y
                                if (!showNavBar && ch.position.y < 120f && dy > 5f) {
                                    showNavBar = true
                                    lastNavInteraction = System.currentTimeMillis()
                                } else if (!showToolbar && ch.position.y > canvasSize.height - 120f && dy < -5f) {
                                    showToolbar = true
                                    lastDockInteraction = System.currentTimeMillis()
                                }
                            } else if (pressed.size >= 2) {
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                if (kotlin.math.abs(zoomChange - 1f) > 0.015f) {
                                    zoomScale = (zoomScale * zoomChange).coerceIn(1f, 3f)
                                    if (zoomScale <= 1.02f) {
                                        zoomScale = 1f
                                        panOffset = Offset.Zero
                                    }
                                } else if (zoomScale > 1.05f) {
                                    val maxPanX = canvasSize.width * (zoomScale - 1f) / 2f
                                    val maxPanY = canvasSize.height * (zoomScale - 1f) / 2f
                                    panOffset = Offset(
                                        (panOffset.x + panChange.x).coerceIn(-maxPanX, maxPanX),
                                        (panOffset.y + panChange.y).coerceIn(-maxPanY, maxPanY)
                                    )
                                } else if (kotlin.math.abs(panChange.y) > 8f) {
                                    val btn = if (panChange.y > 0f) 8 else 16
                                    VmSessionBus.sendPointerClick(cursorX.roundToInt(), cursorY.roundToInt(), btn)
                                }
                                pressed.forEach { it.consume() }
                            }
                        }
                    }
                }
                .pointerInput(trackpadMode, scaleMode, fbSize) {
                    detectTapGestures(
                        onTap = { pos ->
                            val (vx, vy) = if (trackpadMode) {
                                Pair(cursorX.roundToInt(), cursorY.roundToInt())
                            } else {
                                mapToVm(pos).also {
                                    cursorX = it.first.toFloat()
                                    cursorY = it.second.toFloat()
                                }
                            }
                            VmSessionBus.sendPointerClick(vx, vy, 1)
                        },
                        onLongPress = { pos ->
                            val (vx, vy) = if (trackpadMode) {
                                Pair(cursorX.roundToInt(), cursorY.roundToInt())
                            } else {
                                mapToVm(pos).also {
                                    cursorX = it.first.toFloat()
                                    cursorY = it.second.toFloat()
                                }
                            }
                            VmSessionBus.sendPointerClick(vx, vy, 4) // Right click
                        }
                    )
                }
                .pointerInput(trackpadMode, scaleMode, fbSize) {
                    detectDragGestures(
                        onDrag = { change, dragAmount ->
                            change.consume()
                            if (trackpadMode) {
                                val cw = canvasSize.width.coerceAtLeast(1).toFloat()
                                val ch = canvasSize.height.coerceAtLeast(1).toFloat()
                                val gainX = (fbSize.first.toFloat() / cw).coerceIn(0.6f, 2.5f) * 1.25f
                                val gainY = (fbSize.second.toFloat() / ch).coerceIn(0.6f, 2.5f) * 1.25f
                                cursorX = (cursorX + dragAmount.x * gainX)
                                    .coerceIn(0f, (fbSize.first - 1).coerceAtLeast(0).toFloat())
                                cursorY = (cursorY + dragAmount.y * gainY)
                                    .coerceIn(0f, (fbSize.second - 1).coerceAtLeast(0).toFloat())
                                VmSessionBus.sendPointerEvent(
                                    cursorX.roundToInt(),
                                    cursorY.roundToInt(),
                                    0
                                )
                            } else {
                                val (vx, vy) = mapToVm(change.position)
                                cursorX = vx.toFloat()
                                cursorY = vy.toFloat()
                                VmSessionBus.sendPointerEvent(vx, vy, 1)
                            }
                        },
                        onDragEnd = {
                            if (!trackpadMode) {
                                VmSessionBus.sendPointerEvent(
                                    cursorX.roundToInt(),
                                    cursorY.roundToInt(),
                                    0
                                )
                            }
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            val bmp = framebuffer
            if (bmp != null) {
                val img = remember(bmp) { bmp.asImageBitmap() }
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val fw = img.width.toFloat().coerceAtLeast(1f)
                    val fh = img.height.toFloat().coerceAtLeast(1f)
                    val drawW: Int
                    val drawH: Int
                    if (scaleMode == DisplayScaleMode.STRETCH) {
                        drawW = (size.width * zoomScale).roundToInt()
                        drawH = (size.height * zoomScale).roundToInt()
                    } else {
                        val baseScale = if (scaleMode == DisplayScaleMode.FILL) {
                            maxOf(size.width / fw, size.height / fh)
                        } else {
                            minOf(size.width / fw, size.height / fh)
                        }
                        val scale = baseScale * zoomScale
                        drawW = (fw * scale).roundToInt()
                        drawH = (fh * scale).roundToInt()
                    }
                    val offX = ((size.width - drawW) / 2f + panOffset.x).roundToInt()
                    val offY = ((size.height - drawH) / 2f + panOffset.y).roundToInt()

                    drawImage(
                        image = img,
                        dstOffset = IntOffset(offX, offY),
                        dstSize = IntSize(drawW, drawH)
                    )

                    if (trackpadMode) {
                        val cx = offX + (cursorX / fw) * drawW
                        val cy = offY + (cursorY / fh) * drawH
                        drawCircle(Color.Green, radius = 7f, center = Offset(cx, cy))
                        drawCircle(Color.White, radius = 3f, center = Offset(cx, cy))
                    }
                }
            } else {
                Text(
                    text = "VNC: $vncStatus",
                    color = Color.LightGray,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp
                )
            }

            if (!showNavBar) {
                Surface(
                    color = Color(0x8830343B),
                    shape = RoundedCornerShape(bottomStart = 8.dp, bottomEnd = 8.dp),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .clickable {
                            showNavBar = true
                            lastNavInteraction = System.currentTimeMillis()
                        }
                ) {
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 18.dp, vertical = 5.dp)
                            .width(36.dp)
                            .height(3.dp)
                            .background(Color(0xBBFFFFFF), RoundedCornerShape(2.dp))
                    )
                }
            }

            if (!showToolbar) {
                Surface(
                    color = Color(0x8830343B),
                    shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .clickable {
                            showToolbar = true
                            lastDockInteraction = System.currentTimeMillis()
                        }
                ) {
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 18.dp, vertical = 5.dp)
                            .width(36.dp)
                            .height(3.dp)
                            .background(Color(0xBBFFFFFF), RoundedCornerShape(2.dp))
                    )
                }
            }

            if (zoomScale > 1.05f) {
                OutlinedButton(
                    onClick = {
                        zoomScale = 1f
                        panOffset = Offset.Zero
                    },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .height(30.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                ) {
                    Text("Reset ${"%.1f".format(zoomScale)}x", fontSize = 11.sp, color = Color.White)
                }
            }
        }

        // Collapsible Auto-Hide Input & Control Dock (uniform button style + Enter key)
        AnimatedVisibility(
            visible = showToolbar,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
        ) {
            Surface(color = Color(0xFF1E1E1E)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Row 1: Mouse controls + Soft Keyboard + QWERTY + Manual Dock Hide
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DockKeyButton(
                            label = "Dock ▼",
                            onClick = {
                                showToolbar = false
                                showQwerty = false
                            }
                        )
                        DockKeyButton(
                            label = "QWERTY",
                            selected = showQwerty,
                            onClick = { showQwerty = !showQwerty }
                        )
                        DockKeyButton(
                            label = "L-Click",
                            onClick = {
                                val x = cursorX.roundToInt()
                                val y = cursorY.roundToInt()
                                VmSessionBus.sendPointerClick(x, y, 1)
                            }
                        )
                        DockKeyButton(
                            label = "R-Click",
                            onClick = {
                                val x = cursorX.roundToInt()
                                val y = cursorY.roundToInt()
                                VmSessionBus.sendPointerClick(x, y, 4)
                            }
                        )
                        DockKeyButton(
                            label = "Wheel ↑",
                            onClick = {
                                val x = cursorX.roundToInt()
                                val y = cursorY.roundToInt()
                                VmSessionBus.sendPointerClick(x, y, 8)
                            }
                        )
                        DockKeyButton(
                            label = "Wheel ↓",
                            onClick = {
                                val x = cursorX.roundToInt()
                                val y = cursorY.roundToInt()
                                VmSessionBus.sendPointerClick(x, y, 16)
                            }
                        )
                        DockKeyButton(
                            label = "IME",
                            onClick = {
                                focusRequester.requestFocus()
                                keyboardController?.show()
                            }
                        )
                        DockKeyButton(
                            label = "Paste",
                            onClick = {
                                val text = clipboard.getText()?.text
                                if (!text.isNullOrEmpty()) {
                                    VmSessionBus.sendClipboardText(text)
                                    VmSessionBus.typeText(text)
                                }
                            }
                        )
                    }

                    // Row 2: Modifiers + Enter + Arrows + System keys + F1-F12
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DockKeyButton(
                            label = "Ctrl",
                            selected = ctrlHeld,
                            onClick = { ctrlHeld = !ctrlHeld }
                        )
                        DockKeyButton(
                            label = "Alt",
                            selected = altHeld,
                            onClick = { altHeld = !altHeld }
                        )
                        DockKeyButton(
                            label = "Win",
                            selected = winHeld,
                            onClick = { winHeld = !winHeld }
                        )
                        DockKeyButton(
                            label = "Shift",
                            selected = shiftHeld,
                            onClick = { shiftHeld = !shiftHeld }
                        )
                        DockKeyButton(label = "Enter", onClick = { sendKeyWithModifiers(VncKeySyms.RETURN) })
                        DockKeyButton(label = "←", onClick = { sendKeyWithModifiers(VncKeySyms.LEFT) })
                        DockKeyButton(label = "↑", onClick = { sendKeyWithModifiers(VncKeySyms.UP) })
                        DockKeyButton(label = "↓", onClick = { sendKeyWithModifiers(VncKeySyms.DOWN) })
                        DockKeyButton(label = "→", onClick = { sendKeyWithModifiers(VncKeySyms.RIGHT) })
                        DockKeyButton(label = "Esc", onClick = { sendKeyWithModifiers(VncKeySyms.ESCAPE) })
                        DockKeyButton(label = "Tab", onClick = { sendKeyWithModifiers(VncKeySyms.TAB) })
                        DockKeyButton(label = "Del", onClick = { sendKeyWithModifiers(VncKeySyms.DELETE) })
                        DockKeyButton(
                            label = "Ctrl+C",
                            onClick = { VmSessionBus.sendKeyCombo(VncKeySyms.CTRL_L, 'c'.code) }
                        )
                        DockKeyButton(
                            label = "Ctrl+V",
                            onClick = { VmSessionBus.sendKeyCombo(VncKeySyms.CTRL_L, 'v'.code) }
                        )
                        DockKeyButton(
                            label = "Ctrl+Alt+Del",
                            onClick = {
                                VmSessionBus.sendKeyCombo(
                                    VncKeySyms.CTRL_L,
                                    VncKeySyms.ALT_L,
                                    VncKeySyms.DELETE
                                )
                            }
                        )

                        val fKeys = listOf(
                            "F1" to VncKeySyms.F1, "F2" to VncKeySyms.F2, "F3" to VncKeySyms.F3,
                            "F4" to VncKeySyms.F4, "F5" to VncKeySyms.F5, "F6" to VncKeySyms.F6,
                            "F7" to VncKeySyms.F7, "F8" to VncKeySyms.F8, "F9" to VncKeySyms.F9,
                            "F10" to VncKeySyms.F10, "F11" to VncKeySyms.F11, "F12" to VncKeySyms.F12
                        )
                        fKeys.forEach { (label, ks) ->
                            DockKeyButton(label = label, onClick = { sendKeyWithModifiers(ks) })
                        }
                    }

                    // Full Laptop Keyboard + Formulas + Numpad (matches full laptop layout)
                    if (showQwerty) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            // 1-Tap Shortcut Formulas Row
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                val formulas: List<Pair<String, () -> Unit>> = listOf(
                                    "Ctrl+C" to { VmSessionBus.sendKeyCombo(VncKeySyms.CTRL_L, 'c'.code) },
                                    "Ctrl+V" to { VmSessionBus.sendKeyCombo(VncKeySyms.CTRL_L, 'v'.code) },
                                    "Ctrl+X" to { VmSessionBus.sendKeyCombo(VncKeySyms.CTRL_L, 'x'.code) },
                                    "Ctrl+A" to { VmSessionBus.sendKeyCombo(VncKeySyms.CTRL_L, 'a'.code) },
                                    "Ctrl+Z" to { VmSessionBus.sendKeyCombo(VncKeySyms.CTRL_L, 'z'.code) },
                                    "Ctrl+S" to { VmSessionBus.sendKeyCombo(VncKeySyms.CTRL_L, 's'.code) },
                                    "Alt+Tab" to { VmSessionBus.sendKeyCombo(VncKeySyms.ALT_L, VncKeySyms.TAB) },
                                    "Alt+F4" to { VmSessionBus.sendKeyCombo(VncKeySyms.ALT_L, VncKeySyms.F4) },
                                    "Win+R" to { VmSessionBus.sendKeyCombo(VncKeySyms.SUPER_L, 'r'.code) },
                                    "Win+D" to { VmSessionBus.sendKeyCombo(VncKeySyms.SUPER_L, 'd'.code) },
                                    "Ctrl+Shift+Esc" to { VmSessionBus.sendKeyCombo(VncKeySyms.CTRL_L, VncKeySyms.SHIFT_L, VncKeySyms.ESCAPE) }
                                )
                                formulas.forEach { (label, action) ->
                                    QwertyKey(
                                        label = label,
                                        modifier = Modifier.padding(horizontal = 2.dp),
                                        selected = false,
                                        onClick = action
                                    )
                                }
                            }

                            // Top Laptop Function & Navigation Row
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                val topFnKeys = listOf(
                                    "Esc" to VncKeySyms.ESCAPE,
                                    "F1" to VncKeySyms.F1, "F2" to VncKeySyms.F2, "F3" to VncKeySyms.F3,
                                    "F4" to VncKeySyms.F4, "F5" to VncKeySyms.F5, "F6" to VncKeySyms.F6,
                                    "F7" to VncKeySyms.F7, "F8" to VncKeySyms.F8, "F9" to VncKeySyms.F9,
                                    "F10" to VncKeySyms.F10, "F11" to VncKeySyms.F11, "F12" to VncKeySyms.F12,
                                    "PrtSc" to VncKeySyms.PRINT_SCREEN,
                                    "Ins" to VncKeySyms.INSERT,
                                    "Del" to VncKeySyms.DELETE,
                                    "PgUp" to VncKeySyms.PAGE_UP,
                                    "PgDn" to VncKeySyms.PAGE_DOWN,
                                    "Home" to VncKeySyms.HOME,
                                    "End" to VncKeySyms.END
                                )
                                topFnKeys.forEach { (label, ks) ->
                                    QwertyKey(label = label, modifier = Modifier.width(42.dp)) {
                                        sendKeyWithModifiers(ks)
                                    }
                                }
                            }

                            if (!showNumpad) {
                                // Number & Symbol Row: ` 1 2 3 4 5 6 7 8 9 0 - = Backspace
                                val numPairs = listOf(
                                    '`' to '~', '1' to '!', '2' to '@', '3' to '#', '4' to '$',
                                    '5' to '%', '6' to '^', '7' to '&', '8' to '*', '9' to '(',
                                    '0' to ')', '-' to '_', '=' to '+'
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    numPairs.forEach { (norm, shifted) ->
                                        val ch = if (shiftHeld) shifted else norm
                                        QwertyKey(label = ch.toString(), modifier = Modifier.weight(1f)) {
                                            VncKeySyms.fromChar(ch)?.let { sendKeyWithModifiers(it) }
                                        }
                                    }
                                    QwertyKey(label = "⌫", modifier = Modifier.weight(1.5f)) {
                                        sendKeyWithModifiers(VncKeySyms.BACKSPACE)
                                    }
                                }

                                // Row Q: Tab Q..P [ ] \
                                val qLetters = listOf('q', 'w', 'e', 'r', 't', 'y', 'u', 'i', 'o', 'p')
                                val qBrackets = listOf('[' to '{', ']' to '}', '\\' to '|')
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    QwertyKey(label = "Tab", modifier = Modifier.weight(1.3f)) {
                                        sendKeyWithModifiers(VncKeySyms.TAB)
                                    }
                                    val upper = shiftHeld xor capsLockOn
                                    qLetters.forEach { c ->
                                        val disp = if (upper) c.uppercaseChar() else c
                                        QwertyKey(label = disp.toString(), modifier = Modifier.weight(1f)) {
                                            VncKeySyms.fromChar(disp)?.let { sendKeyWithModifiers(it) }
                                        }
                                    }
                                    qBrackets.forEach { (norm, shifted) ->
                                        val ch = if (shiftHeld) shifted else norm
                                        QwertyKey(label = ch.toString(), modifier = Modifier.weight(1f)) {
                                            VncKeySyms.fromChar(ch)?.let { sendKeyWithModifiers(it) }
                                        }
                                    }
                                }

                                // Row A: Caps A..L ; ' Enter
                                val aLetters = listOf('a', 's', 'd', 'f', 'g', 'h', 'j', 'k', 'l')
                                val aPunct = listOf(';' to ':', '\'' to '"')
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    QwertyKey(
                                        label = if (capsLockOn) "Caps✓" else "Caps",
                                        selected = capsLockOn,
                                        modifier = Modifier.weight(1.5f)
                                    ) {
                                        capsLockOn = !capsLockOn
                                        VmSessionBus.sendKeyTap(VncKeySyms.CAPS_LOCK)
                                    }
                                    val upper = shiftHeld xor capsLockOn
                                    aLetters.forEach { c ->
                                        val disp = if (upper) c.uppercaseChar() else c
                                        QwertyKey(label = disp.toString(), modifier = Modifier.weight(1f)) {
                                            VncKeySyms.fromChar(disp)?.let { sendKeyWithModifiers(it) }
                                        }
                                    }
                                    aPunct.forEach { (norm, shifted) ->
                                        val ch = if (shiftHeld) shifted else norm
                                        QwertyKey(label = ch.toString(), modifier = Modifier.weight(1f)) {
                                            VncKeySyms.fromChar(ch)?.let { sendKeyWithModifiers(it) }
                                        }
                                    }
                                    QwertyKey(label = "Enter", modifier = Modifier.weight(1.7f)) {
                                        sendKeyWithModifiers(VncKeySyms.RETURN)
                                    }
                                }

                                // Row Z: Shift Z..M , . / Shift
                                val zLetters = listOf('z', 'x', 'c', 'v', 'b', 'n', 'm')
                                val zPunct = listOf(',' to '<', '.' to '>', '/' to '?')
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    QwertyKey(
                                        label = if (shiftHeld) "⇧✓" else "⇧",
                                        selected = shiftHeld,
                                        modifier = Modifier.weight(1.6f)
                                    ) {
                                        shiftHeld = !shiftHeld
                                    }
                                    val upper = shiftHeld xor capsLockOn
                                    zLetters.forEach { c ->
                                        val disp = if (upper) c.uppercaseChar() else c
                                        QwertyKey(label = disp.toString(), modifier = Modifier.weight(1f)) {
                                            VncKeySyms.fromChar(disp)?.let { sendKeyWithModifiers(it) }
                                        }
                                    }
                                    zPunct.forEach { (norm, shifted) ->
                                        val ch = if (shiftHeld) shifted else norm
                                        QwertyKey(label = ch.toString(), modifier = Modifier.weight(1f)) {
                                            VncKeySyms.fromChar(ch)?.let { sendKeyWithModifiers(it) }
                                        }
                                    }
                                    QwertyKey(
                                        label = if (shiftHeld) "⇧✓" else "⇧",
                                        selected = shiftHeld,
                                        modifier = Modifier.weight(1.6f)
                                    ) {
                                        shiftHeld = !shiftHeld
                                    }
                                }

                                // Bottom Row: Ctrl Win Alt Space Menu ← ↑ ↓ → Num
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    QwertyKey(
                                        label = if (ctrlHeld) "Ctrl✓" else "Ctrl",
                                        selected = ctrlHeld,
                                        modifier = Modifier.weight(1.3f)
                                    ) { ctrlHeld = !ctrlHeld }
                                    QwertyKey(
                                        label = if (winHeld) "Win✓" else "Win",
                                        selected = winHeld,
                                        modifier = Modifier.weight(1.1f)
                                    ) {
                                        if (ctrlHeld || altHeld || shiftHeld) {
                                            sendKeyWithModifiers(VncKeySyms.SUPER_L)
                                        } else {
                                            winHeld = !winHeld
                                        }
                                    }
                                    QwertyKey(
                                        label = if (altHeld) "Alt✓" else "Alt",
                                        selected = altHeld,
                                        modifier = Modifier.weight(1.1f)
                                    ) { altHeld = !altHeld }
                                    QwertyKey(label = "Space", modifier = Modifier.weight(3.2f)) {
                                        VncKeySyms.fromChar(' ')?.let { sendKeyWithModifiers(it) }
                                    }
                                    QwertyKey(label = "Menu", modifier = Modifier.weight(1.1f)) {
                                        sendKeyWithModifiers(VncKeySyms.MENU)
                                    }
                                    QwertyKey(label = "←", modifier = Modifier.weight(0.9f)) {
                                        sendKeyWithModifiers(VncKeySyms.LEFT)
                                    }
                                    QwertyKey(label = "↑", modifier = Modifier.weight(0.9f)) {
                                        sendKeyWithModifiers(VncKeySyms.UP)
                                    }
                                    QwertyKey(label = "↓", modifier = Modifier.weight(0.9f)) {
                                        sendKeyWithModifiers(VncKeySyms.DOWN)
                                    }
                                    QwertyKey(label = "→", modifier = Modifier.weight(0.9f)) {
                                        sendKeyWithModifiers(VncKeySyms.RIGHT)
                                    }
                                    QwertyKey(label = "Num", modifier = Modifier.weight(1.1f)) {
                                        showNumpad = true
                                    }
                                }
                            } else {
                                // Full Laptop Numpad View
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    QwertyKey(label = "NumLk", modifier = Modifier.weight(1f)) {
                                        sendKeyWithModifiers(VncKeySyms.NUM_LOCK)
                                    }
                                    QwertyKey(label = "/", modifier = Modifier.weight(1f)) {
                                        sendKeyWithModifiers(VncKeySyms.KP_DIVIDE)
                                    }
                                    QwertyKey(label = "*", modifier = Modifier.weight(1f)) {
                                        sendKeyWithModifiers(VncKeySyms.KP_MULTIPLY)
                                    }
                                    QwertyKey(label = "-", modifier = Modifier.weight(1f)) {
                                        sendKeyWithModifiers(VncKeySyms.KP_SUBTRACT)
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    QwertyKey(label = "7", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.KP_7) }
                                    QwertyKey(label = "8", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.KP_8) }
                                    QwertyKey(label = "9", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.KP_9) }
                                    QwertyKey(label = "+", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.KP_ADD) }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    QwertyKey(label = "4", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.KP_4) }
                                    QwertyKey(label = "5", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.KP_5) }
                                    QwertyKey(label = "6", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.KP_6) }
                                    QwertyKey(label = "⌫", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.BACKSPACE) }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    QwertyKey(label = "1", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.KP_1) }
                                    QwertyKey(label = "2", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.KP_2) }
                                    QwertyKey(label = "3", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.KP_3) }
                                    QwertyKey(label = "Enter", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.KP_ENTER) }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    QwertyKey(label = "0", modifier = Modifier.weight(2f)) { sendKeyWithModifiers(VncKeySyms.KP_0) }
                                    QwertyKey(label = ".", modifier = Modifier.weight(1f)) { sendKeyWithModifiers(VncKeySyms.KP_DECIMAL) }
                                    QwertyKey(label = "ABC", selected = true, modifier = Modifier.weight(1f)) {
                                        showNumpad = false
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QwertyKey(
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        color = if (selected) Color(0xFF0C4A6E) else Color(0xFF2B2F38),
        modifier = modifier.height(34.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 6.dp)
        ) {
            Text(
                text = label,
                color = if (selected) Color(0xFF38BDF8) else Color(0xFFF1F5F9),
                fontSize = 11.sp,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun DockKeyButton(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.height(34.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (selected) Color(0xFF264D47) else Color(0xFF262930),
            contentColor = if (selected) Color(0xFF80CBC4) else Color(0xFFE8EAED)
        ),
        border = androidx.compose.foundation.BorderStroke(
            width = 1.dp,
            color = if (selected) Color(0xFF80CBC4) else Color(0xFF454A54)
        )
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false
        )
    }
}
