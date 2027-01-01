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
    val activeConfig by VmSessionBus.activeConfig.collectAsState()
    val vncStatus by VmSessionBus.vncStatus.collectAsState()
    val lastError by VmSessionBus.lastError.collectAsState()
    val logs by VmSessionBus.logs.collectAsState()
    val logListState = rememberLazyListState()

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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            maxLines = 1
                        )
                        androidx.compose.material3.Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "v${BuildConfig.VERSION_NAME}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    val batText = if (batLevel >= 0) " • ${batLevel}% (${"%.0f".format(batTempC)}°C)" else ""
                    Text(
                        text = "RAM ${hwInfo.availableRamMb}/${hwInfo.totalRamMb} MB • ${"%.1f".format(hwInfo.freeStorageGb)} GB free$batText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
            Button(
                onClick = onNewVm,
                shape = RoundedCornerShape(12.dp),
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
                            text = "Running: ${activeConfig.vmName}",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = if (isPaused) "PAUSED" else vncStatus,
                            fontSize = 11.sp,
                            color = if (isPaused) Color(0xFFE65100) else Color(0xFF2E7D32),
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
                        Button(
                            onClick = { VmForegroundService.stop(context) },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.weight(0.8f).height(34.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) {
                            Text("Kill", fontSize = 11.sp, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        TabRow(selectedTabIndex = selectedTab) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("${stringResource(R.string.tab_vms)} (${vms.size})", fontSize = 12.sp, maxLines = 1, softWrap = false) })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text(stringResource(R.string.tab_logs), fontSize = 12.sp, maxLines = 1, softWrap = false) })
            Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text(stringResource(R.string.tab_settings), fontSize = 12.sp, maxLines = 1, softWrap = false) })
            Tab(selected = selectedTab == 3, onClick = { selectedTab = 3 }, text = { Text("About", fontSize = 12.sp, maxLines = 1, softWrap = false) })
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
                            var showHardwareConfig by remember(vm.id) { mutableStateOf(false) }
                            val isWindows = profile.family == com.aioos.app.vm.OsFamily.WINDOWS
                            androidx.compose.material3.ElevatedCard(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            androidx.compose.material3.Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = if (isWindows) Color(0xFF0284C7) else Color(0xFFEA580C)
                                            ) {
                                                Text(
                                                    text = if (isWindows) "WIN" else "LINUX",
                                                    fontSize = 10.sp,
                                                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                                    color = Color.White,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                            Text(
                                                text = vm.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                                maxLines = 1
                                            )
                                        }
                                        androidx.compose.material3.Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.secondaryContainer
                                        ) {
                                            Text(
                                                text = profile.supportStatus.label,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        "${vm.arch.name} • ${vm.ramMb / 1024} GB RAM • ${vm.cpuCores} CPU • " +
                                            "${vm.diskSizeGb} GB (${vm.diskInterface.label}) • ${vm.resolution.label}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    vm.isoName?.let {
                                        Text(
                                            "ISO: $it",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            BootTarget.entries.forEach { target ->
                                                FilterChip(
                                                    selected = vm.bootTarget == target,
                                                    onClick = {
                                                        val updated = vm.copy(bootTarget = target)
                                                        VmRepository.save(context, updated)
                                                        vms = VmRepository.listAll(context)
                                                    },
                                                    label = { Text(target.label, fontSize = 10.sp, maxLines = 1, softWrap = false) }
                                                )
                                            }
                                        }
                                        TextButton(
                                            onClick = { showHardwareConfig = !showHardwareConfig },
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Text(
                                                if (showHardwareConfig) "Hide ▲" else "Config ▼",
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }

                                    if (showHardwareConfig) {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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

                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                FilterChip(
                                                    selected = vm.turboInstallMode,
                                                    enabled = !isRunning,
                                                    onClick = {
                                                        val updated = vm.copy(turboInstallMode = !vm.turboInstallMode)
                                                        VmRepository.save(context, updated)
                                                        vms = VmRepository.listAll(context)
                                                    },
                                                    label = { Text("Turbo Install Mode", fontSize = 10.sp) }
                                                )
                                                FilterChip(
                                                    selected = vm.cacheIsoLocally,
                                                    enabled = !isRunning,
                                                    onClick = {
                                                        val updated = vm.copy(cacheIsoLocally = !vm.cacheIsoLocally)
                                                        VmRepository.save(context, updated)
                                                        vms = VmRepository.listAll(context)
                                                    },
                                                    label = { Text("Cache ISO", fontSize = 10.sp) }
                                                )
                                            }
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
                                                shape = RoundedCornerShape(10.dp),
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
                                                shape = RoundedCornerShape(10.dp),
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
                                            shape = RoundedCornerShape(10.dp),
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
                                                val maxC = hwInfo.cpuCores.coerceIn(1, 6)
                                                val nextCores = if (vm.cpuCores >= maxC) 1 else vm.cpuCores + 1
                                                val updated = vm.copy(cpuCores = nextCores)
                                                VmRepository.save(context, updated)
                                                vms = VmRepository.listAll(context)
                                            },
                                            enabled = !isRunning,
                                            modifier = Modifier.weight(1f),
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                        ) {
                                            Text("CPU: ${vm.cpuCores}", fontSize = 11.sp, maxLines = 1, softWrap = false)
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
                                            Text("Del", fontSize = 11.sp, maxLines = 1, softWrap = false, color = MaterialTheme.colorScheme.error)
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
                var tcgTbSize by remember { mutableIntStateOf(com.aioos.app.vm.ThemeHelper.getTcgTbSizeMb(context)) }
                var isoCacheMb by remember { mutableStateOf(com.aioos.app.vm.IsoCacheManager.cacheSizeMb(context)) }
                val pm = remember { context.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager }
                var ignoringBattery by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(context.packageName)) }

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
                            Text("QEMU TCG JIT Cache (tb-size)", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Larger JIT block cache speeds up Windows/Linux CPU emulation (use 512 MB+ if free RAM allows).",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(256, 512, 1024).forEach { mb ->
                                    FilterChip(
                                        selected = tcgTbSize == mb,
                                        onClick = {
                                            tcgTbSize = mb
                                            com.aioos.app.vm.ThemeHelper.setTcgTbSizeMb(context, mb)
                                        },
                                        label = { Text("$mb MB", fontSize = 12.sp) }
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
                            Text("Background & Thermal Protection", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (ignoringBattery) "Battery optimization is disabled for AIO OS (Full background speed)."
                                else "Allow unrestricted background execution so Android/HyperOS does not throttle CPU during long installs.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (!ignoringBattery) {
                                Button(onClick = {
                                    runCatching {
                                        val intent = android.content.Intent(
                                            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                            android.net.Uri.parse("package:${context.packageName}")
                                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                        context.startActivity(intent)
                                    }
                                    ignoringBattery = pm.isIgnoringBatteryOptimizations(context.packageName)
                                }) {
                                    Text("Disable Battery Throttling")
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
                                Text("Internal ISO Cache", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Cached: $isoCacheMb MB (avoids slow Android SAF/FUSE I/O during setup).",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    com.aioos.app.vm.IsoCacheManager.clearCache(context)
                                    isoCacheMb = com.aioos.app.vm.IsoCacheManager.cacheSizeMb(context)
                                },
                                enabled = isoCacheMb > 0 && !isRunning
                            ) {
                                Text("Clear", fontSize = 11.sp)
                            }
                        }
                    }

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
