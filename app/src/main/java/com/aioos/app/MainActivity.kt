package com.aioos.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aioos.app.service.VmForegroundService
import com.aioos.app.service.VmSessionBus
import com.aioos.app.ui.VmDisplayScreen
import com.aioos.app.vm.AudioDevice
import com.aioos.app.vm.NicModel
import com.aioos.app.vm.QemuArch
import com.aioos.app.vm.QemuBinaryInspector
import com.aioos.app.vm.VmLaunchConfig

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AioOsRoot()
                }
            }
        }
    }
}

@Composable
fun AioOsRoot() {
    val context = LocalContext.current
    val isRunning by VmSessionBus.isRunning.collectAsState()
    var showDisplay by remember { mutableStateOf(false) }

    if (showDisplay && isRunning) {
        VmDisplayScreen(
            onBackToSetup = { showDisplay = false },
            onStopVm = {
                VmForegroundService.stop(context)
                showDisplay = false
            }
        )
    } else {
        SetupAndLogsScreen(
            onOpenDisplay = { showDisplay = true }
        )
    }
}

@Composable
fun SetupAndLogsScreen(onOpenDisplay: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val binaries = remember { QemuBinaryInspector.inspectAll(context) }
    val kvmAvailable = remember { QemuBinaryInspector.isKvmAvailable() }

    var selectedArch by remember { mutableStateOf(QemuArch.I386) }
    var selectedNic by remember { mutableStateOf(NicModel.E1000) }
    var selectedAudio by remember { mutableStateOf(AudioDevice.AC97) }

    val isRunning by VmSessionBus.isRunning.collectAsState()
    val vncStatus by VmSessionBus.vncStatus.collectAsState()
    val logs by VmSessionBus.logs.collectAsState()
    val logListState = rememberLazyListState()

    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) {
            logListState.animateScrollToItem(logs.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineMedium
        )
        Text(
            text = "Phase 2: Display, Input, Audio & Networking",
            style = MaterialTheme.typography.bodyMedium
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "nativeLibraryDir & Acceleration",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = "/dev/kvm: ${if (kvmAvailable) "Accessible" else "Unavailable (using TCG)"}",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(modifier = Modifier.height(4.dp))
                binaries.forEach { b ->
                    val state = when {
                        !b.exists -> "MISSING"
                        !b.executable -> "NOT EXECUTABLE"
                        else -> "OK (${b.sizeBytes / 1024} KB)"
                    }
                    Text(
                        text = "${b.name}: $state",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp
                    )
                }
            }
        }

        Text("Architecture", style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QemuArch.entries.forEach { arch ->
                FilterChip(
                    selected = selectedArch == arch,
                    onClick = { if (!isRunning) selectedArch = arch },
                    label = { Text(arch.name, fontSize = 12.sp) }
                )
            }
        }

        Text("User-Mode Networking (slirp)", style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            NicModel.entries.forEach { nic ->
                FilterChip(
                    selected = selectedNic == nic,
                    onClick = { if (!isRunning) selectedNic = nic },
                    label = { Text(nic.label, fontSize = 11.sp) }
                )
            }
        }

        Text("Audio Device (AudioTrack)", style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AudioDevice.entries.forEach { audio ->
                FilterChip(
                    selected = selectedAudio == audio,
                    onClick = { if (!isRunning) selectedAudio = audio },
                    label = { Text(audio.label, fontSize = 11.sp) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = {
                    val cfg = VmLaunchConfig(
                        arch = selectedArch,
                        nic = selectedNic,
                        audio = selectedAudio,
                        ramMb = 128
                    )
                    VmForegroundService.start(context, cfg)
                    onOpenDisplay()
                },
                enabled = !isRunning,
                modifier = Modifier.weight(1f)
            ) {
                Text("Start VM")
            }
            if (isRunning) {
                Button(
                    onClick = onOpenDisplay,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Open Display")
                }
            }
            Button(
                onClick = { VmForegroundService.stop(context) },
                enabled = isRunning,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.stop_vm))
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Logs (VNC: $vncStatus)",
                style = MaterialTheme.typography.titleSmall
            )
            OutlinedButton(
                onClick = { clipboard.setText(AnnotatedString(logs.joinToString("\n"))) },
                enabled = logs.isNotEmpty()
            ) {
                Text("Copy Logs", fontSize = 12.sp)
            }
        }

        LazyColumn(
            state = logListState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(0xFF121212))
                .padding(8.dp)
        ) {
            items(logs) { line ->
                Text(
                    text = line,
                    color = Color(0xFF80CBC4),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }
        }
    }
}
