package com.aioos.app.vm

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest

enum class IssueSeverity { ERROR, WARNING, INFO }

data class IsoIssue(
    val title: String,
    val severity: IssueSeverity,
    val whyItMatters: String,
    val howToFix: String
)

data class IsoCheckReport(
    val fileName: String,
    val fileSizeBytes: Long,
    val hasIso9660: Boolean,
    val hasUdf: Boolean,
    val volumeId: String,
    val expectedSizeBytes: Long?,
    val isTruncated: Boolean,
    val hasElToritoBoot: Boolean,
    val detectedFiles: List<String>,
    val suggestedProfileId: String?,
    val suggestedArch: QemuArch?,
    val issues: List<IsoIssue>,
    val isValidForBoot: Boolean
)

object IsoInspector {

    private const val SECTOR_SIZE = 2048L

    suspend fun inspect(context: Context, uri: Uri): IsoCheckReport = withContext(Dispatchers.IO) {
        val fileName = resolveFileName(context, uri)
        val issues = mutableListOf<IsoIssue>()
        val foundFiles = mutableListOf<String>()

        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: return@withContext IsoCheckReport(
                fileName = fileName,
                fileSizeBytes = 0L,
                hasIso9660 = false,
                hasUdf = false,
                volumeId = "",
                expectedSizeBytes = null,
                isTruncated = false,
                hasElToritoBoot = false,
                detectedFiles = emptyList(),
                suggestedProfileId = null,
                suggestedArch = null,
                issues = listOf(
                    IsoIssue(
                        title = "Cannot open ISO file",
                        severity = IssueSeverity.ERROR,
                        whyItMatters = "Android denied read access or the file no longer exists.",
                        howToFix = "Re-select the ISO file using the file picker."
                    )
                ),
                isValidForBoot = false
            )

        pfd.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { fis ->
                val ch = fis.channel
                val actualSize = ch.size()

                if (actualSize < 18L * SECTOR_SIZE) {
                    issues.add(
                        IsoIssue(
                            title = "File is too small (${actualSize / 1024} KB) to be a valid ISO",
                            severity = IssueSeverity.ERROR,
                            whyItMatters = "ISO9660/UDF headers start at sector 16 (32 KB).",
                            howToFix = "Select a complete Windows ISO image."
                        )
                    )
                    return@withContext IsoCheckReport(
                        fileName, actualSize, false, false, "", null, true, false,
                        emptyList(), null, null, issues, false
                    )
                }

                var hasIso9660 = false
                var hasUdf = false
                var volumeId = ""
                var expectedSize: Long? = null
                var hasElTorito = false
                var rootDirLba = 0L
                var rootDirSize = 0L
                var jolietRootLba = 0L
                var jolietRootSize = 0L

                // Scan Volume Descriptors starting at sector 16
                var sector = 16L
                while (sector < 64L && (sector + 1) * SECTOR_SIZE <= actualSize) {
                    val buf = readSector(ch, sector) ?: break
                    val type = buf[0].toInt() and 0xFF
                    val ident = String(buf, 1, 5, Charsets.US_ASCII)

                    if (ident == "CD001") {
                        when (type) {
                            1 -> { // Primary Volume Descriptor
                                hasIso9660 = true
                                volumeId = String(buf, 40, 32, Charsets.US_ASCII).trim()
                                val volBlocks = le32(buf, 80)
                                val blockSize = le16(buf, 128).coerceAtLeast(2048)
                                expectedSize = volBlocks * blockSize.toLong()
                                rootDirLba = le32(buf, 156 + 2)
                                rootDirSize = le32(buf, 156 + 10)
                            }
                            2 -> { // Supplementary (Joliet)
                                val esc = buf[88].toInt() and 0xFF
                                if (esc == 0x25) {
                                    jolietRootLba = le32(buf, 156 + 2)
                                    jolietRootSize = le32(buf, 156 + 10)
                                }
                            }
                            0 -> { // Boot Record Volume Descriptor
                                val bootSysId = String(buf, 7, 23, Charsets.US_ASCII)
                                if (bootSysId.startsWith("EL TORITO SPECIFICATION")) {
                                    val catalogLba = le32(buf, 71)
                                    hasElTorito = verifyElToritoCatalog(ch, catalogLba, actualSize)
                                }
                            }
                            255 -> break // Terminator
                        }
                    } else if (ident == "BEA01" || ident == "NSR02" || ident == "NSR03") {
                        hasUdf = true
                    }
                    sector++
                }

                val isTruncated = expectedSize != null && actualSize + SECTOR_SIZE < expectedSize
                if (isTruncated && expectedSize != null) {
                    issues.add(
                        IsoIssue(
                            title = "ISO file appears truncated",
                            severity = IssueSeverity.ERROR,
                            whyItMatters = "Volume descriptor expects ${formatBytes(expectedSize)}, but file is ${formatBytes(actualSize)}. Windows Setup will fail with missing file errors.",
                            howToFix = "Re-download or re-copy the complete ISO file to your phone."
                        )
                    )
                }

                if (!hasIso9660 && !hasUdf) {
                    issues.add(
                        IsoIssue(
                            title = "Not a valid ISO9660 or UDF image",
                            severity = IssueSeverity.ERROR,
                            whyItMatters = "Neither CD001 nor UDF volume descriptors were found at sector 16+.",
                            howToFix = "Ensure the file is an uncompressed .iso (not .zip, .rar, or .img)."
                        )
                    )
                }

                // Traverse ISO9660 root directory (prefer Joliet if present for long names, fallback to PVD)
                val isoEntries = mutableMapOf<String, IsoDirEntry>()
                if (rootDirLba > 0 && rootDirSize > 0) {
                    readIsoDirectory(ch, rootDirLba, rootDirSize, actualSize, isJoliet = false)
                        .forEach { isoEntries[it.name.uppercase()] = it }
                }
                if (jolietRootLba > 0 && jolietRootSize > 0) {
                    readIsoDirectory(ch, jolietRootLba, jolietRootSize, actualSize, isJoliet = true)
                        .forEach { isoEntries[it.name.uppercase()] = it }
                }

                // Inspect key directories inside ISO9660
                val rootNames = isoEntries.keys
                if (rootNames.contains("I386")) {
                    foundFiles.add("I386/")
                    val i386 = isoEntries["I386"]!!
                    val sub = readIsoDirectory(ch, i386.lba, i386.size, actualSize, false)
                        .map { it.name.uppercase() }.toSet()
                    if (sub.contains("TXTSETUP.SIF")) foundFiles.add("I386/TXTSETUP.SIF")
                    if (sub.contains("WINNT32.EXE")) foundFiles.add("I386/WINNT32.EXE")
                    if (sub.contains("NT5INF.CA_")) foundFiles.add("I386/NT5INF.CA_")
                }
                if (rootNames.contains("AMD64")) {
                    foundFiles.add("AMD64/")
                }
                if (rootNames.contains("WIN98")) {
                    foundFiles.add("WIN98/")
                    val w98 = isoEntries["WIN98"]!!
                    val sub = readIsoDirectory(ch, w98.lba, w98.size, actualSize, false)
                        .map { it.name.uppercase() }.toSet()
                    if (sub.contains("SETUP.EXE")) foundFiles.add("WIN98/SETUP.EXE")
                }
                if (rootNames.contains("WIN95")) {
                    foundFiles.add("WIN95/")
                    val w95 = isoEntries["WIN95"]!!
                    val sub = readIsoDirectory(ch, w95.lba, w95.size, actualSize, false)
                        .map { it.name.uppercase() }.toSet()
                    if (sub.contains("SETUP.EXE")) foundFiles.add("WIN95/SETUP.EXE")
                }
                if (rootNames.contains("SOURCES")) {
                    foundFiles.add("SOURCES/")
                    val src = isoEntries["SOURCES"]!!
                    val sub = readIsoDirectory(ch, src.lba, src.size, actualSize, false)
                    sub.forEach { entry ->
                        val upper = entry.name.uppercase()
                        if (upper == "INSTALL.WIM" || upper == "INSTALL.ESD" || upper == "BOOT.WIM") {
                            foundFiles.add("SOURCES/$upper (${formatBytes(entry.size)})")
                            if (upper == "INSTALL.WIM" || upper == "INSTALL.ESD") {
                                val magic = readMagic(ch, entry.lba * SECTOR_SIZE, 8)
                                if (magic != "MSWIM\u0000\u0000\u0000" && magic != "WLPWM\u0000\u0000\u0000") {
                                    issues.add(
                                        IsoIssue(
                                            title = "SOURCES/$upper header looks damaged",
                                            severity = IssueSeverity.WARNING,
                                            whyItMatters = "Expected MSWIM/WLPWM signature at start of $upper.",
                                            howToFix = "Verify ISO SHA-256 checksum."
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                if (rootNames.contains("EFI")) {
                    foundFiles.add("EFI/")
                    val efi = isoEntries["EFI"]!!
                    val efiSub = readIsoDirectory(ch, efi.lba, efi.size, actualSize, false)
                        .find { it.name.equals("BOOT", ignoreCase = true) }
                    if (efiSub != null) {
                        val bootSub = readIsoDirectory(ch, efiSub.lba, efiSub.size, actualSize, false)
                            .map { it.name.uppercase() }
                        bootSub.filter { it.endsWith(".EFI") }.forEach {
                            foundFiles.add("EFI/BOOT/$it")
                        }
                    }
                }

                // Linux Live / Installer ISO directories
                var diskInfoText = ""
                if (rootNames.contains(".DISK")) {
                    val dotDisk = isoEntries[".DISK"]!!
                    val infoEntry = readIsoDirectory(ch, dotDisk.lba, dotDisk.size, actualSize, false)
                        .find { it.name.equals("INFO", ignoreCase = true) }
                    if (infoEntry != null && infoEntry.size in 1..2048) {
                        diskInfoText = readMagic(ch, infoEntry.lba * SECTOR_SIZE, infoEntry.size.toInt()).trim()
                        if (diskInfoText.isNotEmpty()) foundFiles.add(".disk/info: $diskInfoText")
                    }
                }
                for (linuxDir in listOf("CASPER", "LIVE", "ISOLINUX", "IMAGES", "ARCH")) {
                    if (rootNames.contains(linuxDir)) {
                        foundFiles.add("$linuxDir/")
                    }
                }

                // If UDF is present and ISO9660 had no Windows/Linux directories (pure UDF Win7-11 ISO),
                // scan UDF root directory as well.
                if (hasUdf && foundFiles.isEmpty()) {
                    val udfRootNames = readUdfRootNames(ch, actualSize)
                    udfRootNames.forEach { name ->
                        val u = name.uppercase()
                        if (u in setOf("SOURCES", "BOOT", "EFI", "SUPPORT", "UPGRADE", "SETUP.EXE", "CASPER", "LIVE", "IMAGES")) {
                            foundFiles.add("UDF:$u")
                        }
                    }
                }

                // Infer OS profile & architecture from real contents
                val (suggestedProfile, suggestedArch) = inferProfile(foundFiles, volumeId, diskInfoText)

                if (!hasElTorito) {
                    val isWin95 = suggestedProfile == "win95"
                    issues.add(
                        IsoIssue(
                            title = "No El Torito boot record found",
                            severity = if (isWin95) IssueSeverity.WARNING else IssueSeverity.ERROR,
                            whyItMatters = if (isWin95) {
                                "Retail Windows 95 CDs are not bootable on their own."
                            } else {
                                "QEMU cannot boot directly from this ISO without an El Torito boot sector."
                            },
                            howToFix = if (isWin95) {
                                "Attach a Windows 95/DOS boot floppy (.img/.ima) in the wizard."
                            } else {
                                "Use an official bootable Windows or Linux ISO image."
                            }
                        )
                    )
                }

                if (foundFiles.isEmpty() && (hasIso9660 || hasUdf)) {
                    issues.add(
                        IsoIssue(
                            title = "No recognizable Windows or Linux setup files found",
                            severity = IssueSeverity.WARNING,
                            whyItMatters = "Did not find Windows (SOURCES/INSTALL.WIM, I386, WIN98) or Linux (casper, live, isolinux, images, arch) directories.",
                            howToFix = "Verify this is a bootable OS installer ISO, or manually select the OS profile below."
                        )
                    )
                }

                val hasErrors = issues.any { it.severity == IssueSeverity.ERROR }
                IsoCheckReport(
                    fileName = fileName,
                    fileSizeBytes = actualSize,
                    hasIso9660 = hasIso9660,
                    hasUdf = hasUdf,
                    volumeId = volumeId,
                    expectedSizeBytes = expectedSize,
                    isTruncated = isTruncated,
                    hasElToritoBoot = hasElTorito,
                    detectedFiles = foundFiles,
                    suggestedProfileId = suggestedProfile,
                    suggestedArch = suggestedArch,
                    issues = issues,
                    isValidForBoot = !hasErrors
                )
            }
        }
    }

    suspend fun computeSha256(
        context: Context,
        uri: Uri,
        onProgress: (Float) -> Unit
    ): String? = withContext(Dispatchers.IO) {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return@withContext null
        pfd.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { fis ->
                val ch = fis.channel
                val total = ch.size().coerceAtLeast(1L)
                val digest = MessageDigest.getInstance("SHA-256")
                val buf = ByteBuffer.allocate(1024 * 1024)
                var readTotal = 0L
                while (true) {
                    buf.clear()
                    val n = ch.read(buf)
                    if (n <= 0) break
                    buf.flip()
                    digest.update(buf)
                    readTotal += n
                    onProgress((readTotal.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f))
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
        }
    }

    private fun inferProfile(files: List<String>, volumeId: String, diskInfoText: String): Pair<String?, QemuArch?> {
        val joined = files.joinToString("|").uppercase()
        val vol = volumeId.uppercase()
        val info = diskInfoText.uppercase()
        val combined = "$vol|$info"
        val arch = if (joined.contains("BOOTAA64.EFI") || combined.contains("ARM64") || combined.contains("AARCH64")) {
            QemuArch.AARCH64
        } else {
            QemuArch.X86_64
        }

        return when {
            joined.contains("WIN95") -> Pair("win95", QemuArch.I386)
            joined.contains("WIN98") -> Pair("win98", QemuArch.I386)
            joined.contains("I386/TXTSETUP.SIF") && !joined.contains("SOURCES/") -> Pair("winxp", QemuArch.I386)
            joined.contains("EFI/BOOT/BOOTAA64.EFI") && (joined.contains("SOURCES/") || joined.contains("UDF:SOURCES")) ->
                Pair("win11", QemuArch.AARCH64)
            joined.contains("SOURCES/") || joined.contains("UDF:SOURCES") -> {
                val id = when {
                    vol.contains("WIN11") || vol.contains("226") || vol.contains("261") -> "win11"
                    vol.contains("WIN10") || vol.contains("190") || vol.contains("CCCOMA") -> "win10"
                    vol.contains("WIN8") || vol.contains("IRM") -> "win81"
                    vol.contains("WIN7") || vol.contains("GSP1RMC") -> "win7"
                    vol.contains("VISTA") -> "winvista"
                    else -> "win10"
                }
                Pair(id, QemuArch.X86_64)
            }
            combined.contains("ZORIN") -> Pair("zorinos", arch)
            combined.contains("MINT") -> Pair("linuxmint", arch)
            combined.contains("UBUNTU") -> Pair("ubuntu", arch)
            combined.contains("KALI") -> Pair("kalilinux", arch)
            combined.contains("DEBIAN") -> Pair("debian", arch)
            combined.contains("FEDORA") -> Pair("fedora", arch)
            combined.contains("RHEL") || combined.contains("RED HAT") -> Pair("redhat", arch)
            combined.contains("CENTOS") -> Pair("centos", arch)
            combined.contains("ARCH") || joined.contains("ARCH/") -> Pair("archlinux", arch)
            combined.contains("OPENSUSE") || combined.contains("SUSE") -> Pair("opensuse", arch)
            joined.contains("CASPER/") -> Pair("ubuntu", arch)
            joined.contains("LIVE/") -> Pair("debian", arch)
            joined.contains("ISOLINUX/") || joined.contains("IMAGES/") -> Pair("fedora", arch)
            else -> Pair(null, null)
        }
    }

    private fun verifyElToritoCatalog(ch: FileChannel, catalogLba: Long, fileSize: Long): Boolean {
        val cat = readSector(ch, catalogLba, fileSize) ?: return false
        val headerId = cat[0].toInt() and 0xFF
        val bootable = cat[32].toInt() and 0xFF
        return headerId == 0x01 && bootable == 0x88
    }

    private data class IsoDirEntry(val name: String, val lba: Long, val size: Long, val isDir: Boolean)

    private fun readIsoDirectory(
        ch: FileChannel,
        lba: Long,
        size: Long,
        fileSize: Long,
        isJoliet: Boolean
    ): List<IsoDirEntry> {
        val cappedSize = size.coerceAtMost(256 * 1024L).toInt()
        if (cappedSize <= 0 || lba * SECTOR_SIZE >= fileSize) return emptyList()
        val buf = ByteBuffer.allocate(cappedSize)
        ch.position(lba * SECTOR_SIZE)
        while (buf.hasRemaining()) {
            if (ch.read(buf) <= 0) break
        }
        val bytes = buf.array()
        val result = mutableListOf<IsoDirEntry>()
        var pos = 0
        while (pos < bytes.size) {
            val recLen = bytes[pos].toInt() and 0xFF
            if (recLen == 0) {
                val nextSector = ((pos / 2048) + 1) * 2048
                if (nextSector >= bytes.size) break
                pos = nextSector
                continue
            }
            if (pos + recLen > bytes.size || recLen < 34) break
            val entryLba = le32(bytes, pos + 2)
            val entrySize = le32(bytes, pos + 10)
            val flags = bytes[pos + 25].toInt() and 0xFF
            val nameLen = bytes[pos + 32].toInt() and 0xFF
            if (nameLen > 0 && pos + 33 + nameLen <= bytes.size) {
                val rawName = if (isJoliet && nameLen >= 2) {
                    String(bytes, pos + 33, nameLen, Charsets.UTF_16BE)
                } else {
                    String(bytes, pos + 33, nameLen, Charsets.US_ASCII)
                }
                val cleanName = rawName.substringBefore(';').trim('\u0000', '\u0001')
                if (cleanName.isNotEmpty() && cleanName != "." && cleanName != "..") {
                    result.add(IsoDirEntry(cleanName, entryLba, entrySize, (flags and 0x02) != 0))
                }
            }
            pos += recLen
        }
        return result
    }

    private fun readUdfRootNames(ch: FileChannel, fileSize: Long): List<String> {
        val avdp = readSector(ch, 256L, fileSize) ?: return emptyList()
        if (le16(avdp, 0) != 2) return emptyList() // TagID 2 = AVDP
        val vdsLoc = le32(avdp, 20)
        val vdsLen = le32(avdp, 16)
        val sectors = (vdsLen / SECTOR_SIZE).coerceIn(1L, 32L)
        var partStart = 0L
        var fsdLoc = 0L
        for (i in 0 until sectors) {
            val sec = readSector(ch, vdsLoc + i, fileSize) ?: break
            val tag = le16(sec, 0)
            if (tag == 5) { // Partition Descriptor
                partStart = le32(sec, 188)
            } else if (tag == 6) { // Logical Volume Descriptor
                fsdLoc = le32(sec, 248 + 4) // FSD block inside partition
            }
        }
        if (partStart == 0L) return emptyList()
        val fsd = readSector(ch, partStart + fsdLoc, fileSize) ?: return emptyList()
        if (le16(fsd, 0) != 256) return emptyList() // File Set Descriptor
        val rootIcbBlock = le32(fsd, 400 + 4)
        val rootFe = readSector(ch, partStart + rootIcbBlock, fileSize) ?: return emptyList()
        val tagId = le16(rootFe, 0)
        if (tagId != 261 && tagId != 266) return emptyList()
        val eaLen = le32(rootFe, 168).toInt().coerceAtLeast(0)
        val adLen = le32(rootFe, 172).toInt().coerceAtLeast(0)
        val baseOff = if (tagId == 266) 216 else 176
        if (baseOff + eaLen + 8 > rootFe.size) return emptyList()
        val allocBlock = le32(rootFe, baseOff + eaLen + 4)
        val allocLen = le32(rootFe, baseOff + eaLen) and 0x3FFFFFFFL
        if (allocLen <= 0 || adLen == 0) return emptyList()
        val dirSec = readSector(ch, partStart + allocBlock, fileSize) ?: return emptyList()

        val names = mutableListOf<String>()
        var pos = 0
        while (pos + 38 < dirSec.size) {
            if (le16(dirSec, pos) != 257) break // File Identifier Descriptor
            val lIu = le16(dirSec, pos + 36)
            val lFi = dirSec[pos + 19].toInt() and 0xFF
            val charOff = pos + 38 + lIu
            if (lFi > 1 && charOff + lFi <= dirSec.size) {
                val compType = dirSec[charOff].toInt() and 0xFF
                val name = when (compType) {
                    8 -> String(dirSec, charOff + 1, lFi - 1, Charsets.UTF_8)
                    16 -> String(dirSec, charOff + 1, lFi - 1, Charsets.UTF_16BE)
                    else -> ""
                }
                if (name.isNotEmpty()) names.add(name)
            }
            val totalLen = ((38 + lIu + lFi + 3) / 4) * 4
            if (totalLen <= 0) break
            pos += totalLen
        }
        return names
    }

    private fun readSector(ch: FileChannel, sector: Long, fileSize: Long = Long.MAX_VALUE): ByteArray? {
        val offset = sector * SECTOR_SIZE
        if (offset < 0 || offset + SECTOR_SIZE > fileSize) return null
        val buf = ByteBuffer.allocate(SECTOR_SIZE.toInt())
        ch.position(offset)
        while (buf.hasRemaining()) {
            if (ch.read(buf) <= 0) return null
        }
        return buf.array()
    }

    private fun readMagic(ch: FileChannel, offset: Long, len: Int): String {
        if (offset < 0 || offset + len > ch.size()) return ""
        val buf = ByteBuffer.allocate(len)
        ch.position(offset)
        while (buf.hasRemaining()) {
            if (ch.read(buf) <= 0) break
        }
        return String(buf.array(), Charsets.US_ASCII)
    }

    private fun le16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24)

    private fun resolveFileName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx) ?: "unknown.iso"
                }
            }
        return uri.lastPathSegment ?: "unknown.iso"
    }

    fun formatBytes(bytes: Long): String {
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        if (gb >= 1.0) return "%.2f GB".format(gb)
        val mb = bytes / (1024.0 * 1024.0)
        return "%.1f MB".format(mb)
    }
}
