package com.aioos.app.ui

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aioos.app.BuildConfig
import com.aioos.app.R
import com.aioos.app.service.VmForegroundService
import com.aioos.app.service.VmSessionBus
import com.aioos.app.vm.AppUpdateInfo
import com.aioos.app.vm.BootTarget
import com.aioos.app.vm.DeviceSpecs
import com.aioos.app.vm.DownloadsExporter
import com.aioos.app.vm.LocaleHelper
import com.aioos.app.vm.QemuBinaryInspector
import com.aioos.app.vm.QemuImgRunner
import com.aioos.app.vm.UpdateChecker
import com.aioos.app.vm.VmLaunchConfig
import com.aioos.app.vm.VmRepository
import com.aioos.app.vm.VmSpec
import com.aioos.app.vm.WindowsProfiles
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun HomeScreen(
    onNewVm: () -> Unit,
    onOpenDisplay: () -> Unit,
    onLanguageChanged: () -> Unit,
    onThemeChanged: (com.aioos.app.vm.AppThemeMode) -> Unit,
    keepScreenOn: Boolean,
    onKeepScreenOnChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var selectedTab by remember { mutableIntStateOf(0) }
    var vms by remember { mutableStateOf(VmRepository.listAll(context)) }
    val binaries = remember { QemuBinaryInspector.inspectAll(context) }
    val kvmAvailable = remember { QemuBinaryInspector.isKvmAvailable() }
    val hwInfo = remember { DeviceSpecs.inspect(context) }
    var currentLang by remember { mutableStateOf(LocaleHelper.getLanguage(context)) }
    var currentTheme by remember { mutableStateOf(com.aioos.app.vm.ThemeHelper.getTheme(context)) }

    val isRunning by VmSessionBus.isRunning.collectAsState()
    val isRemoteMirror by VmSessionBus.isRemoteMirror.collectAsState()
    val activeConfig by VmSessionBus.activeConfig.collectAsState()
    val vncStatus by VmSessionBus.vncStatus.collectAsState()
    val lastError by VmSessionBus.lastError.collectAsState()
    val logs by VmSessionBus.logs.collectAsState()
    val logListState = rememberLazyListState()

    var remotePcs by remember { mutableStateOf(com.aioos.app.vm.RemotePcRepository.listAll(context)) }
    var pcName by remember { mutableStateOf("") }
    var pcHost by remember { mutableStateOf("") }
    var pcPort by remember { mutableStateOf("5900") }
    var pcPassword by remember { mutableStateOf("") }
    var showPcPassword by remember { mutableStateOf(false) }

    var snapshotVm by remember { mutableStateOf<VmSpec?>(null) }
    var snapshotOutput by remember { mutableStateOf("") }
    var snapshotName by remember { mutableStateOf("snap1") }
    var deleteCandidate by remember { mutableStateOf<VmSpec?>(null) }
    var exportCandidate by remember { mutableStateOf<VmSpec?>(null) }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var isBackingUp by remember { mutableStateOf(false) }
    var exportStatus by remember { mutableStateOf<String?>(null) }

    val exportVmLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val vm = exportCandidate
        exportCandidate = null
        if (uri != null && vm != null) {
            isBackingUp = true
            backupStatus = "Starting export of ${vm.name}..."
            scope.launch {
                com.aioos.app.vm.VmBackupManager.exportVm(context, vm, uri) { msg ->
                    backupStatus = msg
                }.onFailure { err ->
                    backupStatus = "Export failed: ${err.message}"
                }
                isBackingUp = false
            }
        }
    }

    val importVmLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            isBackingUp = true
            backupStatus = "Importing VM backup..."
            scope.launch {
                com.aioos.app.vm.VmBackupManager.importVm(context, uri) { msg ->
                    backupStatus = msg
                }.fold(
                    onSuccess = { spec ->
                        vms = VmRepository.listAll(context)
                        backupStatus = "Imported ${spec.name} successfully!"
                    },
                    onFailure = { err ->
                        backupStatus = "Import failed: ${err.message}"
                    }
                )
                isBackingUp = false
            }
        }
    }

    var availableUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var isDownloadingUpdate by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableFloatStateOf(0f) }
    var updateStatusText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(isRunning) {
        vms = VmRepository.listAll(context)
    }

    LaunchedEffect(Unit) {
        UpdateChecker.checkForUpdate().onSuccess { info ->
            if (info != null) {
                availableUpdate = info
            }
        }
    }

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
        val batteryIntent = remember(isRunning) {
            context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        }
        val batLevel = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val batTempC = (batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val isPaused by VmSessionBus.isPaused.collectAsState()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                androidx.compose.material3.Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF0B1021),
                    modifier = Modifier.size(42.dp)
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_launcher_foreground),
                        contentDescription = stringResource(R.string.app_name),
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1
                    )
                    val batText = if (batLevel >= 0) " | ${batLevel}% (${"%.0f".format(batTempC)}°C)" else ""
                    Text(
                        text = "RAM: ${hwInfo.availableRamMb}/${hwInfo.totalRamMb} MB | ${"%.1f".format(hwInfo.freeStorageGb)} GB$batText",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1
                    )
                }
            }
            Button(
                onClick = onNewVm,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(stringResource(R.string.new_vm), maxLines = 1, softWrap = false)
            }
        }

        lastError?.let { err ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "VM Error: $err",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { VmSessionBus.setLastError(null) }) {
                        Text("Dismiss", fontSize = 11.sp)
                    }
                }
            }
        }

        if (isRunning) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isRemoteMirror) "Mirroring: ${activeConfig.vmName}" else "Running: ${activeConfig.vmName}",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = if (isPaused && !isRemoteMirror) "PAUSED" else vncStatus,
                            fontSize = 11.sp,
                            color = if (isPaused && !isRemoteMirror) Color(0xFFE65100) else Color(0xFF2E7D32),
                            maxLines = 1
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = onOpenDisplay,
                            modifier = Modifier.weight(1f).height(34.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) {
                            Text("Display", fontSize = 11.sp, maxLines = 1, softWrap = false)
                        }
                        if (!isRemoteMirror) {
                            OutlinedButton(
                                onClick = {
                                    if (isPaused) VmForegroundService.resumeVm(context)
                                    else VmForegroundService.pauseVm(context)
                                },
                                modifier = Modifier.weight(1f).height(34.dp),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(if (isPaused) "Resume" else "Pause", fontSize = 11.sp, maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = { VmForegroundService.powerDown(context) },
                                modifier = Modifier.weight(1f).height(34.dp),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text("ACPI Off", fontSize = 11.sp, maxLines = 1, softWrap = false)
                            }
                        }
                        Button(
                            onClick = { VmForegroundService.stop(context) },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.weight(if (isRemoteMirror) 1f else 0.8f).height(34.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) {
                            Text(if (isRemoteMirror) "Disconnect" else "Kill", fontSize = 11.sp, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        val visualTabIndex = when (selectedTab) {
            0 -> 0
            4 -> 1
            1 -> 2
            2 -> 3
            3 -> 4
            else -> 0
        }
        TabRow(selectedTabIndex = visualTabIndex) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("${stringResource(R.string.tab_vms)} (${vms.size})", fontSize = 11.sp, maxLines = 1, softWrap = false) })
            Tab(selected = selectedTab == 4, onClick = { selectedTab = 4 }, text = { Text("PC Cast", fontSize = 11.sp, maxLines = 1, softWrap = false) })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text(stringResource(R.string.tab_logs), fontSize = 11.sp, maxLines = 1, softWrap = false) })
            Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text(stringResource(R.string.tab_settings), fontSize = 11.sp, maxLines = 1, softWrap = false) })
            Tab(selected = selectedTab == 3, onClick = { selectedTab = 3 }, text = { Text(stringResource(R.string.tab_about), fontSize = 11.sp, maxLines = 1, softWrap = false) })
        }

        when (selectedTab) {
            0 -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { importVmLauncher.launch(arrayOf("application/zip", "*/*")) },
                        enabled = !isRunning && !isBackingUp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (isBackingUp) "Backup in progress..." else "Import VM Backup (.aioos.zip)", fontSize = 12.sp)
                    }
                }
                if (isBackingUp) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                backupStatus?.let { msg ->
                    Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                }
                if (vms.isEmpty()) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(stringResource(R.string.no_vms_title), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(R.string.no_vms_desc),
                                style = MaterialTheme.typography.bodySmall
                            )
                            OutlinedButton(
                                onClick = {
                                    VmForegroundService.start(context, VmLaunchConfig())
                                    onOpenDisplay()
                                },
                                enabled = !isRunning
                            ) {
                                Text(stringResource(R.string.quick_boot_test))
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(vms, key = { it.id }) { vm ->
                            val profile = WindowsProfiles.byId(vm.profileId)
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(vm.name, style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            profile.supportStatus.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Text(
                                        "${vm.arch.name} | ${vm.ramMb} MB RAM | ${vm.cpuCores} CPU | " +
                                            "${vm.diskSizeGb} GB (${vm.diskInterface.label}) | ${vm.firmware.name} | ${vm.nic.name}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    vm.isoName?.let {
                                        Text("ISO: $it", fontSize = 11.sp, color = MaterialTheme.colorScheme.secondary)
                                    }

                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        BootTarget.entries.forEach { target ->
                                            FilterChip(
                                                selected = vm.bootTarget == target,
                                                onClick = {
                                                    val updated = vm.copy(bootTarget = target)
                                                    VmRepository.save(context, updated)
                                                    vms = VmRepository.listAll(context)
                                                },
                                                label = { Text(target.label, fontSize = 10.sp) }
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("RAM:", fontSize = 11.sp, color = MaterialTheme.colorScheme.secondary)
                                        listOf(1024, 2048, 3072, 4096, 6144, 8192).forEach { mb ->
                                            FilterChip(
                                                selected = vm.ramMb == mb,
                                                enabled = !isRunning,
                                                onClick = {
                                                    val updated = vm.copy(ramMb = mb)
                                                    VmRepository.save(context, updated)
                                                    vms = VmRepository.listAll(context)
                                                },
                                                label = { Text("${mb / 1024}GB", fontSize = 10.sp) }
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Display:", fontSize = 11.sp, color = MaterialTheme.colorScheme.secondary)
                                        com.aioos.app.vm.DisplayResolution.entries.forEach { res ->
                                            FilterChip(
                                                selected = vm.resolution == res,
                                                enabled = !isRunning,
                                                onClick = {
                                                    val updated = vm.copy(resolution = res)
                                                    VmRepository.save(context, updated)
                                                    vms = VmRepository.listAll(context)
                                                },
                                                label = { Text(res.label, fontSize = 10.sp) }
                                            )
                                        }
                                    }

                                    if (vm.hasFastSnapshot) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Button(
                                                onClick = {
                                                    VmForegroundService.start(
                                                        context,
                                                        VmLaunchConfig.fromSpec(vm, loadSnapshot = "fastboot")
                                                    )
                                                    onOpenDisplay()
                                                },
                                                enabled = !isRunning,
                                                modifier = Modifier.weight(1.4f)
                                            ) {
                                                Text("Fast Resume (<10s)", fontSize = 12.sp, maxLines = 1)
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    VmForegroundService.start(context, VmLaunchConfig.fromSpec(vm))
                                                    onOpenDisplay()
                                                },
                                                enabled = !isRunning,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("Cold Boot", fontSize = 12.sp, maxLines = 1)
                                            }
                                        }
                                    } else {
                                        Button(
                                            onClick = {
                                                VmForegroundService.start(context, VmLaunchConfig.fromSpec(vm))
                                                onOpenDisplay()
                                            },
                                            enabled = !isRunning,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(stringResource(R.string.start_vm))
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                val nextCores = if (vm.cpuCores >= 4) 1 else vm.cpuCores + 1
                                                val updated = vm.copy(cpuCores = nextCores)
                                                VmRepository.save(context, updated)
                                                vms = VmRepository.listAll(context)
                                            },
                                            enabled = !isRunning,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("CPU+", fontSize = 11.sp, maxLines = 1)
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                val nextRam = if (vm.ramMb >= 8192) 1024 else (vm.ramMb + 1024).coerceAtMost(8192)
                                                val updated = vm.copy(ramMb = nextRam)
                                                VmRepository.save(context, updated)
                                                vms = VmRepository.listAll(context)
                                            },
                                            enabled = !isRunning,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("RAM+", fontSize = 11.sp, maxLines = 1)
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                snapshotVm = vm
                                                snapshotOutput = "Loading snapshots..."
                                                scope.launch {
                                                    snapshotOutput = QemuImgRunner.listSnapshots(
                                                        context, File(vm.diskPath)
                                                    ).output
                                                }
                                            },
                                            enabled = !isRunning,
                                            modifier = Modifier.weight(1f),
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                        ) {
                                            Text("Snap", fontSize = 11.sp, maxLines = 1, softWrap = false)
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                exportCandidate = vm
                                                val safeName = vm.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                                                exportVmLauncher.launch("$safeName.aioos.zip")
                                            },
                                            enabled = !isRunning && !isBackingUp,
                                            modifier = Modifier.weight(1f),
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                        ) {
                                            Text("Export", fontSize = 11.sp, maxLines = 1, softWrap = false)
                                        }
                                        OutlinedButton(
                                            onClick = { deleteCandidate = vm },
                                            enabled = !isRunning,
                                            modifier = Modifier.weight(1f),
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                        ) {
                                            Text("Del", fontSize = 11.sp, maxLines = 1, softWrap = false)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            1 -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("QEMU / VNC Logs", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = { clipboard.setText(AnnotatedString(logs.joinToString("\n"))) },
                            enabled = logs.isNotEmpty()
                        ) {
                            Text(stringResource(R.string.copy_logs), fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val res = DownloadsExporter.exportLogs(context, logs)
                                    exportStatus = res.fold(
                                        onSuccess = { "Saved to $it" },
                                        onFailure = { "Export failed: ${it.message}" }
                                    )
                                }
                            },
                            enabled = logs.isNotEmpty()
                        ) {
                            Text(stringResource(R.string.export_logs), fontSize = 11.sp)
                        }
                    }
                }
                exportStatus?.let {
                    Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                }
                LazyColumn(
                    state = logListState,
                    modifier = Modifier
                        .fillMaxSize()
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

            2 -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("App Theme", style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                com.aioos.app.vm.AppThemeMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = currentTheme == mode,
                                        onClick = {
                                            if (currentTheme != mode) {
                                                currentTheme = mode
                                                onThemeChanged(mode)
                                            }
                                        },
                                        label = { Text(mode.label, fontSize = 12.sp) }
                                    )
                                }
                            }
                        }
                    }

                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Keep Screen On", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Prevents phone from locking or turning off display while AIO OS is open.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            androidx.compose.material3.Switch(
                                checked = keepScreenOn,
                                onCheckedChange = onKeepScreenOnChanged
                            )
                        }
                    }

                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(stringResource(R.string.language_label), style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(
                                    "system" to stringResource(R.string.lang_system),
                                    "en" to stringResource(R.string.lang_en),
                                    "hi" to stringResource(R.string.lang_hi)
                                ).forEach { (code, label) ->
                                    FilterChip(
                                        selected = currentLang == code,
                                        onClick = {
                                            if (currentLang != code) {
                                                currentLang = code
                                                LocaleHelper.setLanguage(context, code)
                                                onLanguageChanged()
                                            }
                                        },
                                        label = { Text(label, fontSize = 12.sp) }
                                    )
                                }
                            }
                        }
                    }

                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("GPLv2 Source Code", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Save AIO_OS_src.zip (generated from build sources excluding keys/secrets) to your Downloads folder.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Button(onClick = {
                                scope.launch {
                                    exportStatus = "Exporting AIO_OS_src.zip..."
                                    val res = DownloadsExporter.exportSourceZip(context)
                                    exportStatus = res.fold(
                                        onSuccess = { "Saved to $it" },
                                        onFailure = { "Export failed: ${it.message}" }
                                    )
                                }
                            }) {
                                Text(stringResource(R.string.download_source))
                            }
                            exportStatus?.let {
                                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }

                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("App Updates (v${BuildConfig.VERSION_NAME})", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Automatically check GitHub Releases and download/install updates in-app.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Button(onClick = {
                                scope.launch {
                                    updateStatusText = "Checking for updates..."
                                    UpdateChecker.checkForUpdate().fold(
                                        onSuccess = { info ->
                                            if (info != null) {
                                                availableUpdate = info
                                                updateStatusText = "Update available: v${info.latestVersion}"
                                            } else {
                                                updateStatusText = "You are on the latest version (v${BuildConfig.VERSION_NAME})."
                                            }
                                        },
                                        onFailure = {
                                            updateStatusText = "Check failed: ${it.message}"
                                        }
                                    )
                                }
                            }) {
                                Text("Check for Updates")
                            }
                            updateStatusText?.let {
                                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }

            3 -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("Engine & Acceleration", style = MaterialTheme.typography.titleSmall)
                            Text("/dev/kvm: ${if (kvmAvailable) "Accessible" else "Unavailable (using TCG)"}")
                            Spacer(modifier = Modifier.height(4.dp))
                            binaries.forEach { b ->
                                Text(
                                    "${b.name}: ${if (b.exists && b.executable) "OK (${b.sizeBytes / 1024} KB)" else "MISSING"}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(stringResource(R.string.legal_title), style = MaterialTheme.typography.titleSmall)
                            Text(
                                stringResource(R.string.legal_body),
                                style = MaterialTheme.typography.bodySmall
                            )
                            OutlinedButton(onClick = {
                                scope.launch {
                                    val res = DownloadsExporter.exportSourceZip(context)
                                    exportStatus = res.fold(
                                        onSuccess = { "Saved to $it" },
                                        onFailure = { "Export failed: ${it.message}" }
                                    )
                                }
                            }) {
                                Text(stringResource(R.string.download_source))
                            }
                            exportStatus?.let {
                                Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }

            4 -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("PC / Laptop Mirror & Control", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Mirror and control any Windows, Linux, or macOS PC over Wi-Fi or Phone Hotspot with full touch, trackpad, keyboard, and clipboard sync.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            OutlinedTextField(
                                value = pcName,
                                onValueChange = { pcName = it },
                                label = { Text("PC Name (optional)") },
                                placeholder = { Text("My Laptop") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = pcHost,
                                    onValueChange = { pcHost = it },
                                    label = { Text("PC IP Address") },
                                    placeholder = { Text("192.168.1.100") },
                                    singleLine = true,
                                    modifier = Modifier.weight(2f)
                                )
                                OutlinedTextField(
                                    value = pcPort,
                                    onValueChange = { pcPort = it.filter { ch -> ch.isDigit() } },
                                    label = { Text("Port") },
                                    placeholder = { Text("5900") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            OutlinedTextField(
                                value = pcPassword,
                                onValueChange = { pcPassword = it },
                                label = { Text("VNC Password (optional)") },
                                singleLine = true,
                                visualTransformation = if (showPcPassword) {
                                    androidx.compose.ui.text.input.VisualTransformation.None
                                } else {
                                    androidx.compose.ui.text.input.PasswordVisualTransformation()
                                },
                                trailingIcon = {
                                    TextButton(onClick = { showPcPassword = !showPcPassword }) {
                                        Text(if (showPcPassword) "Hide" else "Show", fontSize = 11.sp)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        val host = pcHost.trim()
                                        val port = pcPort.toIntOrNull()?.coerceIn(1, 65535) ?: 5900
                                        val name = pcName.trim().ifBlank { host }
                                        if (host.isNotBlank()) {
                                            VmForegroundService.startRemote(
                                                context = context,
                                                name = name,
                                                host = host,
                                                port = port,
                                                password = pcPassword.ifBlank { null }
                                            )
                                            onOpenDisplay()
                                        }
                                    },
                                    enabled = pcHost.trim().isNotBlank() && !isRunning,
                                    modifier = Modifier.weight(1.5f)
                                ) {
                                    Text("Connect & Mirror", maxLines = 1, softWrap = false)
                                }
                                OutlinedButton(
                                    onClick = {
                                        val host = pcHost.trim()
                                        val port = pcPort.toIntOrNull()?.coerceIn(1, 65535) ?: 5900
                                        val name = pcName.trim().ifBlank { host }
                                        if (host.isNotBlank()) {
                                            remotePcs = com.aioos.app.vm.RemotePcRepository.save(
                                                context,
                                                com.aioos.app.vm.RemotePcProfile(
                                                    name = name,
                                                    host = host,
                                                    port = port,
                                                    password = pcPassword
                                                )
                                            )
                                        }
                                    },
                                    enabled = pcHost.trim().isNotBlank(),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Save PC", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }

                    if (remotePcs.isNotEmpty()) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("Saved PCs", style = MaterialTheme.typography.titleSmall)
                                remotePcs.forEach { pc ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(pc.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                            Text("${pc.host}:${pc.port}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Button(
                                            onClick = {
                                                VmForegroundService.startRemote(
                                                    context = context,
                                                    name = pc.name,
                                                    host = pc.host,
                                                    port = pc.port,
                                                    password = pc.password.ifBlank { null }
                                                )
                                                onOpenDisplay()
                                            },
                                            enabled = !isRunning,
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                        ) {
                                            Text("Mirror", fontSize = 11.sp)
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                remotePcs = com.aioos.app.vm.RemotePcRepository.delete(context, pc.id)
                                            },
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Text("Del", fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Quick Setup Guide (Any OS)", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "• Windows: Install TightVNC or TigerVNC Server, set a password, allow port 5900 in Windows Firewall, and check your Wi-Fi IP with 'ipconfig'.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "• Linux: Run 'x11vnc -display :0 -usepw' (or enable Desktop Sharing in GNOME/KDE Settings) and check IP with 'hostname -I'.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "• macOS: System Settings → General → Sharing → Turn ON 'Screen Sharing' → Computer Settings → allow VNC viewers with password.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "Tip: Connect phone & PC to the same Wi-Fi (or turn on your phone's Hotspot and connect your PC to it).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }
    }

    // Snapshot Manager Dialog
    snapshotVm?.let { vm ->
        AlertDialog(
            onDismissRequest = { snapshotVm = null },
            title = { Text("Snapshots: ${vm.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = snapshotName,
                        onValueChange = { snapshotName = it.replace(" ", "_") },
                        label = { Text("Snapshot Name") },
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            scope.launch {
                                val res = QemuImgRunner.createSnapshot(context, File(vm.diskPath), snapshotName)
                                val list = QemuImgRunner.listSnapshots(context, File(vm.diskPath))
                                snapshotOutput = "${res.output}\n${list.output}"
                            }
                        }) { Text("Create") }
                        OutlinedButton(onClick = {
                            scope.launch {
                                val res = QemuImgRunner.applySnapshot(context, File(vm.diskPath), snapshotName)
                                snapshotOutput = res.output
                            }
                        }) { Text("Restore") }
                    }
                    Text(snapshotOutput, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = { snapshotVm = null }) { Text("Close") }
            }
        )
    }

    // Delete VM Dialog
    deleteCandidate?.let { vm ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("Delete ${vm.name}?") },
            text = { Text("This permanently deletes the virtual disk (${vm.diskSizeGb} GB qcow2) and VM config.") },
            confirmButton = {
                Button(
                    onClick = {
                        VmRepository.delete(context, vm.id)
                        vms = VmRepository.listAll(context)
                        deleteCandidate = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) { Text("Cancel") }
            }
        )
    }

    // In-App Auto-Update Dialog
    availableUpdate?.let { upd ->
        AlertDialog(
            onDismissRequest = { if (!isDownloadingUpdate) availableUpdate = null },
            title = { Text("Update Available (v${upd.latestVersion})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Current: v${upd.currentVersion} → New: v${upd.latestVersion}" +
                            if (upd.apkSizeBytes > 0) " (${upd.apkSizeBytes / (1024 * 1024)} MB)" else "",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        upd.releaseNotes.take(400),
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (isDownloadingUpdate) {
                        LinearProgressIndicator(
                            progress = { updateProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            "Downloading: ${(updateProgress * 100).toInt()}%",
                            fontSize = 12.sp
                        )
                    }
                    updateStatusText?.let {
                        Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        isDownloadingUpdate = true
                        updateProgress = 0f
                        updateStatusText = null
                        scope.launch {
                            val res = UpdateChecker.downloadAndInstall(context, upd) { p ->
                                updateProgress = p
                            }
                            isDownloadingUpdate = false
                            res.fold(
                                onSuccess = {
                                    updateStatusText = "Ready to install. Follow the Android installer prompt."
                                },
                                onFailure = {
                                    updateStatusText = "Update failed: ${it.message}"
                                }
                            )
                        }
                    },
                    enabled = !isDownloadingUpdate
                ) {
                    Text(if (isDownloadingUpdate) "Downloading..." else "Update")
                }
            },
            dismissButton = {
                if (!isDownloadingUpdate) {
                    TextButton(onClick = { availableUpdate = null }) { Text("Later") }
                }
            }
        )
    }
}
