package com.aioos.app.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aioos.app.fastwin11.EsdEdition
import com.aioos.app.fastwin11.PocketNtBus
import com.aioos.app.fastwin11.PocketNtEngine
import com.aioos.app.fastwin11.PocketNtService
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun FastWin11Screen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val isRunning by PocketNtBus.isRunning.collectAsState()
    val status by PocketNtBus.status.collectAsState()
    val framebuffer by PocketNtBus.framebuffer.collectAsState()
    val logs by PocketNtBus.logs.collectAsState()

    var hasBinaries by remember { mutableStateOf(PocketNtEngine.hasBinaries(context)) }
    val is4k = remember { PocketNtEngine.is4kPageSize() }
    var isInstalled by remember { mutableStateOf(PocketNtEngine.isInstalled(context)) }

    var editions by remember { mutableStateOf<List<EsdEdition>>(emptyList()) }
    var selectedEdition by remember { mutableStateOf<EsdEdition?>(null) }
    var selectedEsdUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var isExtracting by remember { mutableStateOf(false) }
    var extractProgress by remember { mutableFloatStateOf(0f) }
    var extractText by remember { mutableStateOf<String?>(null) }
    var setupLogs by remember { mutableStateOf<List<String>>(emptyList()) }

    val esdPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            selectedEsdUri = uri
            extractText = "Reading .esd editions..."
            scope.launch {
                PocketNtEngine.listEditions(context, uri).fold(
                    onSuccess = { list ->
                        editions = list
                        selectedEdition = list.firstOrNull { it.arch == "12" } ?: list.firstOrNull()
                        extractText = if (list.isEmpty()) "No editions found in .esd." else "Found ${list.size} edition(s)."
                    },
                    onFailure = { err ->
                        extractText = "Failed to read .esd: ${err.message}"
                    }
                )
            }
        }
    }

    if (isRunning) {
        var canvasSize by remember { mutableStateOf(IntSize(1, 1)) }
        var trackpadMode by remember { mutableStateOf(false) }
        var cursorX by remember { mutableFloatStateOf(640f) }
        var cursorY by remember { mutableFloatStateOf(360f) }

        fun mapToGuest(pos: Offset): Pair<Int, Int> {
            val bmp = framebuffer
            val fw = (bmp?.width ?: 1280).toFloat()
            val fh = (bmp?.height ?: 720).toFloat()
            val cw = canvasSize.width.coerceAtLeast(1).toFloat()
            val ch = canvasSize.height.coerceAtLeast(1).toFloat()
            val scale = minOf(cw / fw, ch / fh)
            val drawW = fw * scale
            val drawH = fh * scale
            val offX = (cw - drawW) / 2f
            val offY = (ch - drawH) / 2f
            val gx = (((pos.x - offX) / drawW) * fw).roundToInt().coerceIn(0, fw.toInt() - 1)
            val gy = (((pos.y - offY) / drawH) * fh).roundToInt().coerceIn(0, fh.toInt() - 1)
            return Pair(gx, gy)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .safeDrawingPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1A1A1A))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = onBack) {
                    Text("Home", fontSize = 11.sp, maxLines = 1)
                }
                Text(
                    text = "Fast Win11 (.ESD) | $status",
                    color = Color(0xFF80CBC4),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    maxLines = 1
                )
                Button(
                    onClick = { PocketNtService.stop(context) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Stop", fontSize = 11.sp, maxLines = 1)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(trackpadMode, framebuffer) {
                        detectTapGestures(
                            onTap = { pos ->
                                val (gx, gy) = if (trackpadMode) Pair(cursorX.roundToInt(), cursorY.roundToInt()) else mapToGuest(pos)
                                cursorX = gx.toFloat(); cursorY = gy.toFloat()
                                PocketNtBus.sendPointer(gx, gy, 0)
                                PocketNtBus.sendPointer(gx, gy, 1)
                                PocketNtBus.sendPointer(gx, gy, 0)
                            },
                            onLongPress = { pos ->
                                val (gx, gy) = if (trackpadMode) Pair(cursorX.roundToInt(), cursorY.roundToInt()) else mapToGuest(pos)
                                cursorX = gx.toFloat(); cursorY = gy.toFloat()
                                PocketNtBus.sendPointer(gx, gy, 0)
                                PocketNtBus.sendPointer(gx, gy, 2)
                                PocketNtBus.sendPointer(gx, gy, 0)
                            }
                        )
                    }
                    .pointerInput(trackpadMode, framebuffer) {
                        detectDragGestures(
                            onDrag = { change, dragAmount ->
                                change.consume()
                                if (trackpadMode) {
                                    cursorX = (cursorX + dragAmount.x).coerceIn(0f, 1279f)
                                    cursorY = (cursorY + dragAmount.y).coerceIn(0f, 719f)
                                    PocketNtBus.sendPointer(cursorX.roundToInt(), cursorY.roundToInt(), 0)
                                } else {
                                    val (gx, gy) = mapToGuest(change.position)
                                    cursorX = gx.toFloat(); cursorY = gy.toFloat()
                                    PocketNtBus.sendPointer(gx, gy, 1)
                                }
                            },
                            onDragEnd = {
                                if (!trackpadMode) {
                                    PocketNtBus.sendPointer(cursorX.roundToInt(), cursorY.roundToInt(), 0)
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
                        val scale = minOf(size.width / fw, size.height / fh)
                        val drawW = (fw * scale).roundToInt()
                        val drawH = (fh * scale).roundToInt()
                        val offX = ((size.width - drawW) / 2f).roundToInt()
                        val offY = ((size.height - drawH) / 2f).roundToInt()
                        drawImage(img, IntOffset(offX, offY), IntSize(drawW, drawH))
                    }
                } else {
                    Text(status, color = Color.LightGray, fontFamily = FontFamily.Monospace)
                }
            }

            Surface(color = Color(0xFF1E1E1E)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = trackpadMode,
                        onClick = { trackpadMode = !trackpadMode },
                        label = { Text(if (trackpadMode) "Trackpad" else "Touch", fontSize = 11.sp) }
                    )
                    OutlinedButton(onClick = { PocketNtBus.sendKey(0x5B, true); PocketNtBus.sendKey(0x5B, false) }) {
                        Text("Win", fontSize = 11.sp)
                    }
                    OutlinedButton(onClick = { PocketNtBus.sendKey(0x1B, true); PocketNtBus.sendKey(0x1B, false) }) {
                        Text("Esc", fontSize = 11.sp)
                    }
                    OutlinedButton(onClick = { PocketNtBus.sendKey(0x09, true); PocketNtBus.sendKey(0x09, false) }) {
                        Text("Tab", fontSize = 11.sp)
                    }
                    OutlinedButton(onClick = { PocketNtBus.sendKey(0x0D, true); PocketNtBus.sendKey(0x0D, false) }) {
                        Text("Enter", fontSize = 11.sp)
                    }
                }
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Fast Win11 ARM64 (.ESD)", style = MaterialTheme.typography.headlineSmall)
            OutlinedButton(onClick = onBack) { Text("Back") }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("PocketNT Native Engine (GPLv3)", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Runs Windows 11 ARM64 directly on Android's kernel + Vulkan GPU in seconds (no BIOS/QEMU).",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Binaries: ${if (hasBinaries) "OK" else "MISSING"} | Page Size: ${if (is4k) "4 KB (OK)" else "Non-4K (Unsupported)"}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }
        }

        if (isInstalled) {
            Button(
                onClick = { PocketNtService.start(context) },
                enabled = hasBinaries && is4k && !isExtracting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Launch Fast Win11 Desktop")
            }
            OutlinedButton(
                onClick = {
                    PocketNtEngine.deleteRootfs(context)
                    isInstalled = false
                },
                enabled = !isExtracting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Delete Installed Win11 Rootfs")
            }
        }

        Button(
            onClick = { esdPicker.launch(arrayOf("*/*")) },
            enabled = hasBinaries && is4k && !isExtracting,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Pick Windows 11 ARM64 .ESD File")
        }

        if (editions.isNotEmpty()) {
            Text("Select Edition:", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                editions.forEach { ed ->
                    FilterChip(
                        selected = selectedEdition?.index == ed.index,
                        onClick = { selectedEdition = ed },
                        label = { Text("${ed.name} (${ed.language})", fontSize = 11.sp) }
                    )
                }
            }
            Button(
                onClick = {
                    val uri = selectedEsdUri ?: return@Button
                    val ed = selectedEdition ?: return@Button
                    isExtracting = true
                    extractProgress = 0f
                    setupLogs = emptyList()
                    scope.launch {
                        PocketNtEngine.installEsd(
                            context, uri, ed.index,
                            onProgress = { p, txt ->
                                extractProgress = p
                                extractText = "Extracting: $txt"
                            },
                            onLog = { line ->
                                setupLogs = (setupLogs + line).takeLast(100)
                            }
                        ).fold(
                            onSuccess = {
                                isInstalled = true
                                isExtracting = false
                                extractText = "Installed! Tap 'Launch Fast Win11 Desktop' above."
                            },
                            onFailure = { err ->
                                isExtracting = false
                                extractText = "Install failed: ${err.message}"
                            }
                        )
                    }
                },
                enabled = !isExtracting && selectedEdition != null,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isExtracting) "Extracting .ESD..." else "Install Selected .ESD Edition")
            }
        }

        if (isExtracting) {
            LinearProgressIndicator(progress = { extractProgress }, modifier = Modifier.fillMaxWidth())
        }
        extractText?.let {
            Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }

        val combinedLogs = if (setupLogs.isNotEmpty()) setupLogs else logs
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(0xFF121212))
                .padding(8.dp)
        ) {
            items(combinedLogs) { line ->
                Text(line, color = Color(0xFF80CBC4), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        }
    }
}
