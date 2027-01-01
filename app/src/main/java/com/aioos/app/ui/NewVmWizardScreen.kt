package com.aioos.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aioos.app.vm.AudioDevice
import com.aioos.app.vm.BootTarget
import com.aioos.app.vm.DeviceSpecs
import com.aioos.app.vm.DiskInterface
import com.aioos.app.vm.IsoCheckReport
import com.aioos.app.vm.IsoInspector
import com.aioos.app.vm.IssueSeverity
import com.aioos.app.vm.NicModel
import com.aioos.app.vm.OsFamily
import com.aioos.app.vm.QemuArch
import com.aioos.app.vm.QemuImgRunner
import com.aioos.app.vm.VmRepository
import com.aioos.app.vm.VmSpec
import com.aioos.app.vm.WindowsOsProfile
import com.aioos.app.vm.WindowsProfiles
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

@Composable
fun NewVmWizardScreen(
    onCancel: () -> Unit,
    onCreated: (VmSpec) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hwInfo = remember { DeviceSpecs.inspect(context) }

    var step by remember { mutableIntStateOf(1) }
    var selectedProfile by remember { mutableStateOf(WindowsProfiles.byId("win98")) }
    var vmName by remember { mutableStateOf("Windows 98") }
    var selectedArch by remember { mutableStateOf(selectedProfile.arch) }
    var ramMb by remember { mutableIntStateOf(DeviceSpecs.safeRamForProfile(selectedProfile, hwInfo)) }
    var cpuCores by remember { mutableIntStateOf(2.coerceAtMost(hwInfo.cpuCores)) }
    var diskSizeGb by remember { mutableIntStateOf(selectedProfile.defaultDiskGb) }
    var diskInterface by remember { mutableStateOf(selectedProfile.diskInterface) }
    var selectedNic by remember { mutableStateOf(selectedProfile.nic) }
    var selectedAudio by remember { mutableStateOf(selectedProfile.audio) }
    var selectedResolution by remember { mutableStateOf(com.aioos.app.vm.DisplayResolution.AUTO) }
    var turboInstallMode by remember { mutableStateOf(false) }
    var diskFormat by remember { mutableStateOf(com.aioos.app.vm.DiskFormat.QCOW2) }
    var cacheIsoLocally by remember { mutableStateOf(true) }
    var disableNetDuringInstall by remember { mutableStateOf(true) }

    var isoUri by remember { mutableStateOf<Uri?>(null) }
    var importedDiskUri by remember { mutableStateOf<Uri?>(null) }
    var importedDiskName by remember { mutableStateOf<String?>(null) }
    var floppyUri by remember { mutableStateOf<Uri?>(null) }
    var isInspecting by remember { mutableStateOf(false) }
    var isoReport by remember { mutableStateOf<IsoCheckReport?>(null) }

    var expectedSha256 by remember { mutableStateOf("") }
    var actualSha256 by remember { mutableStateOf<String?>(null) }
    var shaProgress by remember { mutableFloatStateOf(0f) }
    var isHashing by remember { mutableStateOf(false) }

    var isCreating by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }

    fun applyProfile(profile: WindowsOsProfile) {
        selectedProfile = profile
        vmName = profile.displayName
        selectedArch = profile.arch
        ramMb = DeviceSpecs.safeRamForProfile(profile, hwInfo)
        diskSizeGb = profile.defaultDiskGb
        diskInterface = profile.diskInterface
        selectedNic = profile.nic
        selectedAudio = profile.audio
    }

    val isoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            isoUri = uri
            actualSha256 = null
            isInspecting = true
            scope.launch {
                val report = IsoInspector.inspect(context, uri)
                isoReport = report
                isInspecting = false
                report.suggestedProfileId?.let { id ->
                    if (selectedProfile.id == "win98") {
                        applyProfile(WindowsProfiles.byId(id))
                        report.suggestedArch?.let { selectedArch = it }
                    }
                }
            }
        }
    }

    val diskPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            importedDiskUri = uri
            var displayName = uri.lastPathSegment ?: "disk.qcow2"
            runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        displayName = c.getString(0) ?: displayName
                    }
                }
            }
            importedDiskName = displayName
        }
    }

    val floppyPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            floppyUri = uri
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "New VM Wizard",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1
                )
                Text(
                    text = "Step $step of 3",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            OutlinedButton(
                onClick = onCancel,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text("Cancel", maxLines = 1, softWrap = false)
            }
        }
        LinearProgressIndicator(
            progress = { step / 3f },
            modifier = Modifier.fillMaxWidth()
        )

        when (step) {
            1 -> {
                var selectedFamily by remember { mutableStateOf<OsFamily?>(null) }
                var showOsStore by remember { mutableStateOf(true) }
                Text("1. OS Store & Profiles (Windows & Linux)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Device: ${hwInfo.totalRamMb} MB RAM (${hwInfo.availableRamMb} MB free), " +
                        "${"%.1f".format(hwInfo.freeStorageGb)} GB free storage, ${hwInfo.cpuCores} cores",
                    style = MaterialTheme.typography.bodySmall
                )

                OutlinedButton(
                    onClick = { showOsStore = !showOsStore },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (showOsStore) "Hide 1-Tap OS Store Templates" else "Show 1-Tap OS Store Templates", fontSize = 12.sp)
                }

                if (showOsStore) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        com.aioos.app.vm.LinuxIsoCatalog.entries.forEach { entry ->
                            val recRam = when (entry.id) {
                                "alpine" -> 1024
                                "debian", "arch" -> 2048
                                "linux_mint", "kali" -> 3072
                                else -> 4096
                            }
                            val recCores = if (entry.id == "alpine") 2 else hwInfo.cpuCores.coerceIn(2, 4)
                            val recRes = if (entry.id == "alpine") {
                                com.aioos.app.vm.DisplayResolution.RES_1024x768
                            } else {
                                com.aioos.app.vm.DisplayResolution.RES_1280x720
                            }
                            Card(
                                onClick = {
                                    applyProfile(WindowsProfiles.byId(entry.profileId))
                                    ramMb = recRam.coerceAtMost(8192)
                                    cpuCores = recCores
                                    selectedResolution = recRes
                                    step = 2
                                },
                                modifier = Modifier.width(196.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = entry.name,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = "${recRam / 1024}GB RAM • ${recCores} CPU • ${recRes.width}x${recRes.height}",
                                        fontSize = 10.sp,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = "Tap to Auto-Setup (${entry.approxSizeLabel})",
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedFamily == null,
                        onClick = { selectedFamily = null },
                        label = { Text("All (${WindowsProfiles.all.size})", fontSize = 12.sp) }
                    )
                    OsFamily.entries.forEach { fam ->
                        val count = WindowsProfiles.all.count { it.family == fam }
                        FilterChip(
                            selected = selectedFamily == fam,
                            onClick = { selectedFamily = fam },
                            label = { Text("${fam.label} ($count)", fontSize = 12.sp) }
                        )
                    }
                }

                val filteredProfiles = remember(selectedFamily) {
                    if (selectedFamily == null) WindowsProfiles.all
                    else WindowsProfiles.all.filter { it.family == selectedFamily }
                }

                filteredProfiles.forEach { profile ->
                    val isSelected = selectedProfile.id == profile.id
                    Card(
                        onClick = { applyProfile(profile) },
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(profile.displayName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    profile.supportStatus.label,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                            Text(
                                "${profile.arch.name} | Default ${profile.defaultRamMb} MB RAM | " +
                                    "${profile.defaultDiskGb} GB ${profile.diskInterface.label} | ${profile.firmware.label}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (profile.requiresBootFloppyHint) {
                                Text(
                                    "Note: Windows 95 CDs usually require a boot floppy (.img/.ima).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                            if (profile.requiresTpm && hwInfo.totalRamMb < 6144) {
                                Text(
                                    "Warning: Device has ${hwInfo.totalRamMb} MB total RAM; Windows 11 recommends 4 GB VM RAM + UEFI + swtpm.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = { step = 2 },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Next: Pick & Check ISO")
                }
            }

            2 -> {
                var showIsoDownloader by remember { mutableStateOf(true) }
                var customIsoUrl by remember { mutableStateOf("") }
                var isDownloadingIso by remember { mutableStateOf(false) }
                var dlProgress by remember { mutableFloatStateOf(0f) }
                var dlText by remember { mutableStateOf<String?>(null) }
                var dlJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

                Text("2. Pick OS ISO & Inspect", style = MaterialTheme.typography.titleMedium)

                Button(
                    onClick = { isoPicker.launch(arrayOf("*/*")) },
                    enabled = !isDownloadingIso,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isoUri == null) "Pick OS ISO (SAF, >4 GB OK)" else "Change ISO")
                }

                OutlinedButton(
                    onClick = { diskPicker.launch(arrayOf("*/*")) },
                    enabled = !isDownloadingIso,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (importedDiskUri == null) "Or Import Pre-installed Disk (.qcow2 / .img / .vhd)"
                        else "Disk: ${importedDiskName ?: "Selected"} (Tap to change)"
                    )
                }

                OutlinedButton(
                    onClick = { showIsoDownloader = !showIsoDownloader },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (showIsoDownloader) "Hide Built-in ISO Downloader" else "Download Official Windows / Linux ISO")
                }

                if (showIsoDownloader) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Official Windows & Linux ISOs", style = MaterialTheme.typography.titleSmall)
                            com.aioos.app.vm.LinuxIsoCatalog.entries.forEach { entry ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(entry.name, style = MaterialTheme.typography.bodyMedium)
                                        Text("${entry.version} • ${entry.approxSizeLabel}", fontSize = 11.sp, color = MaterialTheme.colorScheme.secondary)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            isDownloadingIso = true
                                            dlProgress = 0f
                                            dlText = "Resolving ${entry.name}..."
                                            dlJob = scope.launch {
                                                com.aioos.app.vm.IsoDownloader.download(context, entry) { done, total ->
                                                    if (total > 0) {
                                                        dlProgress = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                                        dlText = "${entry.name}: ${done / (1024 * 1024)} / ${total / (1024 * 1024)} MB (${(dlProgress * 100).toInt()}%)"
                                                    } else {
                                                        dlText = "${entry.name}: ${done / (1024 * 1024)} MB downloaded..."
                                                    }
                                                }.fold(
                                                    onSuccess = { file ->
                                                        isDownloadingIso = false
                                                        dlText = "Downloaded: ${file.name}"
                                                        val downloadedUri = Uri.fromFile(file)
                                                        isoUri = downloadedUri
                                                        actualSha256 = null
                                                        isInspecting = true
                                                        val report = IsoInspector.inspect(context, downloadedUri)
                                                        isoReport = report
                                                        isInspecting = false
                                                        applyProfile(WindowsProfiles.byId(entry.profileId))
                                                    },
                                                    onFailure = { err ->
                                                        isDownloadingIso = false
                                                        dlText = "Download failed: ${err.message}"
                                                    }
                                                )
                                            }
                                        },
                                        enabled = !isDownloadingIso,
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                    ) {
                                        Text("Download", fontSize = 11.sp, maxLines = 1)
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = customIsoUrl,
                                onValueChange = { customIsoUrl = it.trim() },
                                label = { Text("Or Paste Direct .ISO URL (Win/Linux)") },
                                singleLine = true,
                                enabled = !isDownloadingIso,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedButton(
                                onClick = {
                                    val url = customIsoUrl
                                    val name = url.substringAfterLast('/').substringBefore('?')
                                        .ifBlank { "custom_os.iso" }
                                    isDownloadingIso = true
                                    dlProgress = 0f
                                    dlText = "Downloading $name..."
                                    dlJob = scope.launch {
                                        com.aioos.app.vm.IsoDownloader.downloadUrl(context, url, name) { done, total ->
                                            if (total > 0) {
                                                dlProgress = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                                dlText = "$name: ${done / (1024 * 1024)} / ${total / (1024 * 1024)} MB (${(dlProgress * 100).toInt()}%)"
                                            } else {
                                                dlText = "$name: ${done / (1024 * 1024)} MB downloaded..."
                                            }
                                        }.fold(
                                            onSuccess = { file ->
                                                isDownloadingIso = false
                                                dlText = "Downloaded: ${file.name}"
                                                val downloadedUri = Uri.fromFile(file)
                                                isoUri = downloadedUri
                                                actualSha256 = null
                                                isInspecting = true
                                                isoReport = IsoInspector.inspect(context, downloadedUri)
                                                isInspecting = false
                                            },
                                            onFailure = { err ->
                                                isDownloadingIso = false
                                                dlText = "Download failed: ${err.message}"
                                            }
                                        )
                                    }
                                },
                                enabled = !isDownloadingIso && customIsoUrl.startsWith("http"),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Download Custom ISO Link", fontSize = 11.sp)
                            }

                            if (isDownloadingIso) {
                                LinearProgressIndicator(progress = { dlProgress }, modifier = Modifier.fillMaxWidth())
                                OutlinedButton(onClick = {
                                    dlJob?.cancel()
                                    isDownloadingIso = false
                                    dlText = "Download canceled."
                                }) { Text("Cancel Download", fontSize = 11.sp) }
                            }
                            dlText?.let {
                                Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }

                if (selectedProfile.requiresBootFloppyHint || floppyUri != null) {
                    OutlinedButton(
                        onClick = { floppyPicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (floppyUri == null) "Attach Boot Floppy (.img/.ima) — Optional"
                            else "Boot Floppy Attached (Tap to change)"
                        )
                    }
                }

                if (isInspecting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("Inspecting ISO9660 / UDF / El Torito...", style = MaterialTheme.typography.bodySmall)
                }

                isoReport?.let { rep ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("ISO Inspection Report", style = MaterialTheme.typography.titleSmall)
                            Text("File: ${rep.fileName} (${IsoInspector.formatBytes(rep.fileSizeBytes)})", fontSize = 12.sp)
                            Text("Volume ID: ${rep.volumeId.ifEmpty { "(none)" }}", fontSize = 12.sp)
                            Text(
                                "ISO9660: ${rep.hasIso9660} | UDF: ${rep.hasUdf} | El Torito Boot: ${rep.hasElToritoBoot}",
                                fontSize = 12.sp
                            )
                            rep.expectedSizeBytes?.let { exp ->
                                Text(
                                    "Descriptor Size: ${IsoInspector.formatBytes(exp)} " +
                                        if (rep.isTruncated) "(TRUNCATED!)" else "(Complete)",
                                    fontSize = 12.sp,
                                    color = if (rep.isTruncated) MaterialTheme.colorScheme.error else Color.Unspecified
                                )
                            }
                            if (rep.detectedFiles.isNotEmpty()) {
                                Text("Detected contents:", style = MaterialTheme.typography.labelMedium)
                                Text(
                                    rep.detectedFiles.joinToString("\n"),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp
                                )
                            }
                            rep.suggestedProfileId?.let { id ->
                                Text(
                                    "Detected OS: ${WindowsProfiles.byId(id).displayName} (${rep.suggestedArch?.name ?: ""})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            if (rep.issues.isEmpty()) {
                                Text("No structural issues found.", color = Color(0xFF2E7D32), fontSize = 12.sp)
                            } else {
                                Spacer(modifier = Modifier.height(4.dp))
                                rep.issues.forEach { issue ->
                                    val color = when (issue.severity) {
                                        IssueSeverity.ERROR -> MaterialTheme.colorScheme.error
                                        IssueSeverity.WARNING -> Color(0xFFE65100)
                                        IssueSeverity.INFO -> MaterialTheme.colorScheme.primary
                                    }
                                    Text("[${issue.severity}] ${issue.title}", color = color, style = MaterialTheme.typography.labelMedium)
                                    Text("Why: ${issue.whyItMatters}", fontSize = 11.sp)
                                    Text("Fix: ${issue.howToFix}", fontSize = 11.sp)
                                }
                            }
                        }
                    }

                    // Optional SHA-256 verification
                    OutlinedTextField(
                        value = expectedSha256,
                        onValueChange = { expectedSha256 = it.trim().lowercase() },
                        label = { Text("Optional Expected SHA-256") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val u = isoUri ?: return@OutlinedButton
                                isHashing = true
                                shaProgress = 0f
                                scope.launch {
                                    actualSha256 = IsoInspector.computeSha256(context, u) { p ->
                                        shaProgress = p
                                    }
                                    isHashing = false
                                }
                            },
                            enabled = !isHashing && isoUri != null
                        ) {
                            Text("Verify SHA-256")
                        }
                    }
                    if (isHashing) {
                        LinearProgressIndicator(
                            progress = { shaProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    actualSha256?.let { hash ->
                        val matches = expectedSha256.isNotEmpty() && hash == expectedSha256
                        Text(
                            text = if (expectedSha256.isEmpty()) "SHA-256: $hash"
                            else if (matches) "SHA-256 MATCHED: $hash"
                            else "SHA-256 MISMATCH!\nActual: $hash",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = if (expectedSha256.isNotEmpty() && !matches) MaterialTheme.colorScheme.error else Color(0xFF2E7D32)
                        )
                    }
                }

                // Manual OS override
                Text("Manual OS Override", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    WindowsProfiles.all.forEach { p ->
                        FilterChip(
                            selected = selectedProfile.id == p.id,
                            onClick = { applyProfile(p) },
                            label = { Text(p.displayName, fontSize = 11.sp) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(onClick = { step = 1 }, modifier = Modifier.weight(1f)) {
                        Text("Back")
                    }
                    Button(
                        onClick = { step = 3 },
                        enabled = (isoUri != null || importedDiskUri != null) && !isInspecting,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Next: Hardware")
                    }
                }
            }

            3 -> {
                Text("3. Configure Hardware & Create Disk", style = MaterialTheme.typography.titleMedium)

                OutlinedTextField(
                    value = vmName,
                    onValueChange = { vmName = it },
                    label = { Text("VM Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Architecture", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QemuArch.entries.forEach { a ->
                        FilterChip(
                            selected = selectedArch == a,
                            onClick = { selectedArch = a },
                            label = { Text(a.name, fontSize = 11.sp) }
                        )
                    }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (turboInstallMode) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Turbo Install Mode", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "65% free RAM, cache=unsafe, 800×600 display, audio & offline NIC disabled during setup for max speed.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            androidx.compose.material3.Switch(
                                checked = turboInstallMode,
                                onCheckedChange = { enabled ->
                                    turboInstallMode = enabled
                                    if (enabled) {
                                        ramMb = DeviceSpecs.turboInstallRamMb(hwInfo)
                                        cpuCores = hwInfo.cpuCores.coerceIn(2, 6)
                                    }
                                }
                            )
                        }
                        if (turboInstallMode) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                FilterChip(
                                    selected = cacheIsoLocally,
                                    onClick = { cacheIsoLocally = !cacheIsoLocally },
                                    label = { Text("Cache ISO Internally", fontSize = 11.sp) }
                                )
                                FilterChip(
                                    selected = disableNetDuringInstall,
                                    onClick = { disableNetDuringInstall = !disableNetDuringInstall },
                                    label = { Text("Offline Setup (No NIC)", fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }

                val maxRam = 8192
                Text("RAM: $ramMb MB (${"%.1f".format(ramMb / 1024f)} GB | Device: ${hwInfo.totalRamMb} MB)", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(1024, 2048, 3072, 4096, 6144, 8192).forEach { mb ->
                        FilterChip(
                            selected = ramMb == mb,
                            onClick = { ramMb = mb },
                            label = { Text("${mb / 1024} GB", fontSize = 11.sp) }
                        )
                    }
                }
                Slider(
                    value = ramMb.toFloat().coerceIn(64f, maxRam.toFloat()),
                    onValueChange = { ramMb = (it / 64f).roundToInt() * 64 },
                    valueRange = 64f..maxRam.toFloat()
                )
                if (ramMb > hwInfo.availableRamMb) {
                    Text(
                        "Warning: Requested RAM ($ramMb MB) exceeds currently free RAM (${hwInfo.availableRamMb} MB).",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp
                    )
                }

                val maxCores = hwInfo.cpuCores.coerceIn(1, 6)
                Text("CPU Cores: $cpuCores (Perf cores: $maxCores)", style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = cpuCores.toFloat().coerceIn(1f, maxCores.toFloat()),
                    onValueChange = { cpuCores = it.roundToInt().coerceIn(1, maxCores) },
                    valueRange = 1f..maxCores.toFloat(),
                    steps = (maxCores - 2).coerceAtLeast(0)
                )

                Text("Disk Format", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.aioos.app.vm.DiskFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = diskFormat == fmt,
                            onClick = { diskFormat = fmt },
                            label = { Text(fmt.label, fontSize = 11.sp) }
                        )
                    }
                }

                Text(
                    "Virtual Disk (${diskFormat.qemuFormat}): $diskSizeGb GB (Free storage: ${"%.1f".format(hwInfo.freeStorageGb)} GB)",
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = diskSizeGb.toFloat(),
                    onValueChange = { diskSizeGb = it.roundToInt() },
                    valueRange = 2f..80f
                )
                if (hwInfo.freeStorageGb < 2.0) {
                    Text(
                        "Warning: Very low free internal storage (<2 GB).",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp
                    )
                }

                Text("Disk Interface", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DiskInterface.entries.forEach { dif ->
                        FilterChip(
                            selected = diskInterface == dif,
                            onClick = { diskInterface = dif },
                            label = { Text(dif.label, fontSize = 11.sp) }
                        )
                    }
                }

                Text("Network (slirp)", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    NicModel.entries.forEach { nic ->
                        FilterChip(
                            selected = selectedNic == nic,
                            onClick = { selectedNic = nic },
                            label = { Text(nic.label, fontSize = 11.sp) }
                        )
                    }
                }

                Text("Audio Device", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AudioDevice.entries.forEach { aud ->
                        FilterChip(
                            selected = selectedAudio == aud,
                            onClick = { selectedAudio = aud },
                            label = { Text(aud.label, fontSize = 11.sp) }
                        )
                    }
                }

                Text("Display Resolution", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    com.aioos.app.vm.DisplayResolution.entries.forEach { res ->
                        FilterChip(
                            selected = selectedResolution == res,
                            onClick = { selectedResolution = res },
                            label = { Text(res.label, fontSize = 11.sp) }
                        )
                    }
                }

                createError?.let { err ->
                    Text("Error: $err", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }

                if (isCreating) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = { step = 2 },
                        enabled = !isCreating,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Back")
                    }
                    Button(
                        onClick = {
                            isCreating = true
                            createError = null
                            scope.launch {
                                val id = VmRepository.newId()
                                val dir = VmRepository.vmDir(context, id)
                                val diskExt = if (importedDiskUri == null && diskFormat == com.aioos.app.vm.DiskFormat.RAW) "raw" else "qcow2"
                                val effectiveFormat = if (importedDiskUri != null) com.aioos.app.vm.DiskFormat.QCOW2 else diskFormat
                                val diskFile = File(dir, "disk.$diskExt")
                                val impUri = importedDiskUri
                                if (impUri != null) {
                                    val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        runCatching {
                                            val nameLower = (importedDiskName ?: "").lowercase()
                                            val isQcow2 = nameLower.endsWith(".qcow2")
                                            val target = if (isQcow2) diskFile else File(dir, "import_src.tmp")
                                            val inp = context.contentResolver.openInputStream(impUri)
                                                ?: error("Cannot open selected disk file")
                                            inp.use { stream ->
                                                java.io.FileOutputStream(target).use { fos ->
                                                    stream.copyTo(fos, 65536)
                                                }
                                            }
                                            if (!isQcow2) {
                                                val conv = QemuImgRunner.convertToQcow2(context, target, diskFile)
                                                target.delete()
                                                if (!conv.success) error(conv.output)
                                            }
                                        }
                                    }
                                    if (ok.isFailure) {
                                        createError = ok.exceptionOrNull()?.message ?: "Disk import failed"
                                        VmRepository.delete(context, id)
                                        isCreating = false
                                        return@launch
                                    }
                                } else {
                                    val res = if (effectiveFormat == com.aioos.app.vm.DiskFormat.RAW) {
                                        QemuImgRunner.createRaw(context, diskFile, diskSizeGb)
                                    } else {
                                        QemuImgRunner.createQcow2(context, diskFile, diskSizeGb)
                                    }
                                    if (!res.success) {
                                        createError = res.output
                                        VmRepository.delete(context, id)
                                        isCreating = false
                                        return@launch
                                    }
                                }
                                val spec = VmSpec(
                                    id = id,
                                    name = vmName.ifBlank { selectedProfile.displayName },
                                    profileId = selectedProfile.id,
                                    arch = selectedArch,
                                    machineType = selectedProfile.machineType,
                                    cpuModel = selectedProfile.cpuModel,
                                    cpuCores = cpuCores,
                                    ramMb = ramMb,
                                    diskSizeGb = diskSizeGb,
                                    diskInterface = diskInterface,
                                    nic = selectedNic,
                                    audio = selectedAudio,
                                    vgaDevice = selectedProfile.vgaDevice,
                                    firmware = selectedProfile.firmware,
                                    isoUri = isoUri?.toString(),
                                    isoName = isoReport?.fileName,
                                    floppyUri = floppyUri?.toString(),
                                    bootTarget = if (impUri != null) BootTarget.INSTALLED_DISK else BootTarget.INSTALLER_ISO,
                                    diskPath = diskFile.absolutePath,
                                    createdAtMs = System.currentTimeMillis(),
                                    resolution = selectedResolution,
                                    turboInstallMode = turboInstallMode,
                                    diskFormat = effectiveFormat,
                                    cacheIsoLocally = cacheIsoLocally,
                                    disableNetDuringInstall = disableNetDuringInstall
                                )
                                VmRepository.save(context, spec)
                                isCreating = false
                                onCreated(spec)
                            }
                        },
                        enabled = !isCreating,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (importedDiskUri != null) "Import & Create VM" else "Create VM & Disk")
                    }
                }
            }
        }
    }
}
