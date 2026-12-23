package com.example.data.sources.usb

import java.nio.charset.StandardCharsets

enum class UsbPartitionFormat {
    APFS_ENCRYPTED,
    APFS_UNENCRYPTED,
    BITLOCKER,
    EXFAT,
    FAT32,
    NTFS,
    UNKNOWN
}

data class UsbDiskPartition(
    val index: Int,
    val name: String,
    val startByteOffset: Long,
    val sizeBytes: Long,
    val format: UsbPartitionFormat,
    val requiresPassword: Boolean,
    val apfsVolumeIndex: Int = 0,
    val details: String = ""
)

/**
 * Parses GPT (`EFI PART`) and MBR partition tables from any [BlockDevice] and inspects
 * partition headers to detect APFS (Encrypted & Unencrypted), BitLocker / BitLocker To Go,
 * exFAT, FAT32, and NTFS volumes.
 */
object UsbPartitionTable {

    // Apple APFS GPT Type GUID: 7C3457EF-0000-11AA-AA11-00306543ECAC (mixed-endian bytes)
    private val APFS_GPT_TYPE_GUID = byteArrayOf(
        0xEF.toByte(), 0x57, 0x34, 0x7C,
        0x00, 0x00,
        0xAA.toByte(), 0x11,
        0xAA.toByte(), 0x11,
        0x00, 0x30, 0x65, 0x43, 0xEC.toByte(), 0xAC.toByte()
    )

    private val EFI_SYSTEM_GPT_GUID = byteArrayOf(
        0x28, 0x73, 0x2A, 0xC1.toByte(),
        0x1F, 0xF8.toByte(),
        0xD2.toByte(), 0x11,
        0xBA.toByte(), 0x4B,
        0x00, 0xA0.toByte(), 0xC9.toByte(), 0x3E, 0xC9.toByte(), 0x3B
    )

    // Microsoft Reserved Partition (MSR): E3C9E316-0B5C-4DB8-817D-F92DF00215AE
    private val MICROSOFT_RESERVED_GPT_GUID = byteArrayOf(
        0x16, 0xE3.toByte(), 0xC9.toByte(), 0xE3.toByte(),
        0x5C, 0x0B,
        0xB8.toByte(), 0x4D,
        0x81.toByte(), 0x7D,
        0xF9.toByte(), 0x2D, 0xF0.toByte(), 0x02, 0x15, 0xAE.toByte()
    )

    fun scanPartitions(device: BlockDevice): List<UsbDiskPartition> {
        if (device.sizeBytes < 512L) return emptyList()
        val rawSlices = mutableListOf<RawPartitionSlice>()

        // 1. Check GPT (Primary & Backup) across native sector size, 512B, and 4096B (4Kn)
        parseGptPartitions(device, rawSlices)

        // 2. Fallback to MBR + Extended Partition (EBR) or Superfloppy at LBA 0
        if (rawSlices.isEmpty()) {
            parseMbrOrSuperfloppy(device, rawSlices)
        }

        // 3. Fallback to Apple Partition Map (APM) for legacy Mac disks
        if (rawSlices.isEmpty()) {
            parseApplePartitionMap(device, rawSlices)
        }

        // 4. Final fallback: treat entire disk as raw superfloppy (e.g., raw APFS / BitLocker / exFAT)
        if (rawSlices.isEmpty()) {
            rawSlices.add(RawPartitionSlice(0L, device.sizeBytes, "USB Disk", false))
        }

        // 5. Inspect each slice's filesystem / encryption signature
        val results = mutableListOf<UsbDiskPartition>()
        rawSlices.forEachIndexed { idx, slice ->
            if (slice.startOffset < 0L || slice.startOffset >= device.sizeBytes) return@forEachIndexed
            val clampedSize = minOf(slice.sizeBytes, device.sizeBytes - slice.startOffset)
            if (clampedSize < 512L) return@forEachIndexed
            val clampedSlice = slice.copy(sizeBytes = clampedSize)
            val partDevice = PartitionSliceBlockDevice(device, clampedSlice.startOffset, clampedSlice.sizeBytes)
            val inspected = inspectSlice(idx, clampedSlice, partDevice)
            results.addAll(inspected)
        }
        return results
    }

    private fun parseGptPartitions(device: BlockDevice, out: MutableList<RawPartitionSlice>) {
        val candidateBlockSizes = linkedSetOf(
            device.blockSize.toLong().coerceAtLeast(512L),
            512L,
            4096L
        )
        for (gptBlockSize in candidateBlockSizes) {
            if (device.sizeBytes < gptBlockSize * 4L) continue
            // Try Primary GPT at LBA 1 first, then Backup GPT at last LBA
            val headerOffsets = listOf(gptBlockSize, device.sizeBytes - gptBlockSize)
            for (headerOffset in headerOffsets) {
                if (headerOffset < 0L || headerOffset + 512L > device.sizeBytes) continue
                val gptHeader = runCatching { device.readExact(headerOffset, 512) }.getOrNull() ?: continue
                if (gptHeader.size < 92 || String(gptHeader, 0, 8, StandardCharsets.US_ASCII) != "EFI PART") {
                    continue
                }

                val entriesLba = DiskCryptoEngine.readLeLong(gptHeader, 72)
                val entryCount = DiskCryptoEngine.readLeInt(gptHeader, 80).coerceIn(0, 256)
                val entrySize = DiskCryptoEngine.readLeInt(gptHeader, 84)
                if (entryCount <= 0 || entrySize !in 128..1024) continue
                if (entriesLba <= 0L || entriesLba > device.sizeBytes / gptBlockSize) continue

                val tableOffset = entriesLba * gptBlockSize
                val tableByteLen = minOf(
                    entryCount.toLong() * entrySize.toLong(),
                    256L * 1024L,
                    (device.sizeBytes - tableOffset).coerceAtLeast(0L)
                ).toInt()
                if (tableByteLen < 128) continue

                val tableBytes = runCatching { device.readExact(tableOffset, tableByteLen) }.getOrNull()
                    ?: continue

                val parsed = mutableListOf<RawPartitionSlice>()
                for (i in 0 until entryCount) {
                    val off = i * entrySize
                    if (off + 128 > tableBytes.size) break
                    val typeGuid = tableBytes.copyOfRange(off, off + 16)
                    if (typeGuid.all { it == 0.toByte() }) continue
                    if (typeGuid.contentEquals(EFI_SYSTEM_GPT_GUID)) continue
                    if (typeGuid.contentEquals(MICROSOFT_RESERVED_GPT_GUID)) continue

                    val firstLba = DiskCryptoEngine.readLeLong(tableBytes, off + 32)
                    val lastLba = DiskCryptoEngine.readLeLong(tableBytes, off + 40)
                    if (firstLba <= 0L || lastLba < firstLba) continue
                    if (firstLba > device.sizeBytes / gptBlockSize) continue

                    val startOffset = firstLba * gptBlockSize
                    val maxSectors = (device.sizeBytes - startOffset) / gptBlockSize
                    val sectorCount = minOf(lastLba - firstLba + 1L, maxSectors)
                    if (sectorCount <= 0L) continue

                    val gptName = readUtf16LeNullTerminated(tableBytes, off + 56, 72)
                    parsed.add(
                        RawPartitionSlice(
                            startOffset = startOffset,
                            sizeBytes = sectorCount * gptBlockSize,
                            label = gptName,
                            isApfsGuid = typeGuid.contentEquals(APFS_GPT_TYPE_GUID)
                        )
                    )
                }

                if (parsed.isNotEmpty()) {
                    out.addAll(parsed)
                    return
                }
            }
        }
    }

    private fun parseMbrOrSuperfloppy(device: BlockDevice, out: MutableList<RawPartitionSlice>) {
        val mbr = runCatching { device.readExact(0L, 512) }.getOrNull() ?: return
        if (mbr.size < 512) return

        // Check raw APFS container at offset 0 (superfloppy APFS)
        if (String(mbr, 32, 4, StandardCharsets.US_ASCII) == "NXSB") {
            out.add(RawPartitionSlice(0L, device.sizeBytes, "APFS Disk", true))
            return
        }

        val hasBootSig = (mbr[510].toInt() and 0xFF) == 0x55 && (mbr[511].toInt() and 0xFF) == 0xAA
        if (!hasBootSig) return

        val bootSig = String(mbr, 3, 8, StandardCharsets.US_ASCII)
        val fat32Sig = String(mbr, 82, 5, StandardCharsets.US_ASCII)
        val fat16Sig = String(mbr, 54, 5, StandardCharsets.US_ASCII)
        val isSuperFloppy = bootSig == "-FVE-FS-" ||
            bootSig == "EXFAT   " ||
            bootSig == "NTFS    " ||
            fat32Sig == "FAT32" ||
            fat16Sig == "FAT16" ||
            fat16Sig == "FAT12" ||
            fat16Sig == "FAT  "

        if (isSuperFloppy) {
            out.add(RawPartitionSlice(0L, device.sizeBytes, "USB Disk", false))
            return
        }

        val mbrBlockSize = device.blockSize.toLong().coerceAtLeast(512L)
        for (p in 0 until 4) {
            val off = 446 + p * 16
            val type = mbr[off + 4].toInt() and 0xFF
            if (type == 0x00 || type == 0xEE || type == 0xEF) continue
            val startLba = DiskCryptoEngine.readLeUInt(mbr, off + 8)
            val sectorCount = DiskCryptoEngine.readLeUInt(mbr, off + 12)
            if (startLba <= 0L || sectorCount <= 0L) continue

            if (type == 0x05 || type == 0x0F || type == 0x85) {
                parseExtendedMbrChain(device, mbrBlockSize, startLba, out)
            } else {
                val startOffset = startLba * mbrBlockSize
                if (startOffset < device.sizeBytes) {
                    val sizeBytes = minOf(sectorCount * mbrBlockSize, device.sizeBytes - startOffset)
                    if (sizeBytes >= 512L) {
                        out.add(
                            RawPartitionSlice(
                                startOffset = startOffset,
                                sizeBytes = sizeBytes,
                                label = "Bölüm ${out.size + 1}",
                                isApfsGuid = false
                            )
                        )
                    }
                }
            }
        }
    }

    private fun parseExtendedMbrChain(
        device: BlockDevice,
        blockSize: Long,
        extendedBaseLba: Long,
        out: MutableList<RawPartitionSlice>
    ) {
        var currentEbrLba = extendedBaseLba
        val visited = mutableSetOf<Long>()
        var count = 0
        while (count < 16 && visited.add(currentEbrLba)) {
            val ebrOffset = currentEbrLba * blockSize
            if (ebrOffset < 0L || ebrOffset + 512L > device.sizeBytes) break
            val ebr = runCatching { device.readExact(ebrOffset, 512) }.getOrNull() ?: break
            if (ebr.size < 512 ||
                (ebr[510].toInt() and 0xFF) != 0x55 ||
                (ebr[511].toInt() and 0xFF) != 0xAA
            ) {
                break
            }

            // Entry 0: logical partition relative to currentEbrLba
            val logType = ebr[446 + 4].toInt() and 0xFF
            val relStart = DiskCryptoEngine.readLeUInt(ebr, 446 + 8)
            val logSectors = DiskCryptoEngine.readLeUInt(ebr, 446 + 12)
            if (logType != 0x00 && logType != 0x05 && logType != 0x0F && logType != 0x85 &&
                relStart > 0L && logSectors > 0L
            ) {
                val startOffset = (currentEbrLba + relStart) * blockSize
                if (startOffset < device.sizeBytes) {
                    val sizeBytes = minOf(logSectors * blockSize, device.sizeBytes - startOffset)
                    if (sizeBytes >= 512L) {
                        out.add(
                            RawPartitionSlice(
                                startOffset = startOffset,
                                sizeBytes = sizeBytes,
                                label = "Bölüm ${out.size + 1}",
                                isApfsGuid = false
                            )
                        )
                        count++
                    }
                }
            }

            // Entry 1: link to next EBR relative to extendedBaseLba
            val nextType = ebr[462 + 4].toInt() and 0xFF
            val nextRel = DiskCryptoEngine.readLeUInt(ebr, 462 + 8)
            if ((nextType == 0x05 || nextType == 0x0F || nextType == 0x85) && nextRel > 0L) {
                currentEbrLba = extendedBaseLba + nextRel
            } else {
                break
            }
        }
    }

    private fun parseApplePartitionMap(device: BlockDevice, out: MutableList<RawPartitionSlice>) {
        val block0 = runCatching { device.readExact(0L, 512) }.getOrNull() ?: return
        val apmBlockSize = if (block0.size >= 4 && block0[0] == 0x45.toByte() && block0[1] == 0x52.toByte()) {
            val declared = readBeUShort(block0, 2).toLong()
            if (declared in setOf(512L, 1024L, 2048L, 4096L)) declared else 512L
        } else {
            device.blockSize.toLong().coerceAtLeast(512L)
        }
        if (device.sizeBytes < apmBlockSize * 2L) return

        val firstEntry = runCatching { device.readExact(apmBlockSize, 512) }.getOrNull() ?: return
        if (firstEntry.size < 80 || firstEntry[0] != 0x50.toByte() || firstEntry[1] != 0x4D.toByte()) return

        val mapCount = readBeUInt(firstEntry, 4).coerceIn(1L, 64L).toInt()
        for (i in 0 until mapCount) {
            val entryOffset = (i + 1L) * apmBlockSize
            if (entryOffset + 512L > device.sizeBytes) break
            val entry = if (i == 0) firstEntry else runCatching { device.readExact(entryOffset, 512) }.getOrNull() ?: break
            if (entry.size < 80 || entry[0] != 0x50.toByte() || entry[1] != 0x4D.toByte()) break

            val partStart = readBeUInt(entry, 8)
            val partBlocks = readBeUInt(entry, 12)
            val partName = readAsciiNullTerminated(entry, 16, 32)
            val partType = readAsciiNullTerminated(entry, 48, 32)
            if (partStart == 0L || partBlocks == 0L) continue
            if (partType.equals("Apple_partition_map", ignoreCase = true) ||
                partType.equals("Apple_Free", ignoreCase = true) ||
                partType.equals("Apple_Patches", ignoreCase = true) ||
                partType.equals("Apple_Void", ignoreCase = true) ||
                partType.startsWith("Apple_Driver", ignoreCase = true)
            ) {
                continue
            }
            val startOffset = partStart * apmBlockSize
            if (startOffset < device.sizeBytes) {
                val sizeBytes = minOf(partBlocks * apmBlockSize, device.sizeBytes - startOffset)
                if (sizeBytes >= 512L) {
                    out.add(
                        RawPartitionSlice(
                            startOffset = startOffset,
                            sizeBytes = sizeBytes,
                            label = partName.ifBlank { "Bölüm ${out.size + 1}" },
                            isApfsGuid = partType.equals("Apple_APFS", ignoreCase = true)
                        )
                    )
                }
            }
        }
    }

    private fun inspectSlice(
        index: Int,
        slice: RawPartitionSlice,
        partDevice: BlockDevice
    ): List<UsbDiskPartition> {
        val readLen = minOf(4096L, partDevice.sizeBytes).toInt()
        if (readLen <= 0) return emptyList()
        val header = runCatching { partDevice.readExact(0L, readLen) }
            .getOrNull() ?: return emptyList()

        // Check APFS Container Superblock ("NXSB" at offset 32)
        val isApfsMagic = header.size >= 40 && String(header, 32, 4, StandardCharsets.US_ASCII) == "NXSB"
        if (slice.isApfsGuid || isApfsMagic) {
            val apfsVolumes = runCatching { ApfsEncryptedVolume.inspectContainer(partDevice) }
                .getOrNull()
            if (!apfsVolumes.isNullOrEmpty()) {
                return apfsVolumes.mapIndexed { volIdx, vol ->
                    UsbDiskPartition(
                        index = index * 16 + volIdx,
                        name = vol.volumeName.ifBlank { slice.label.ifBlank { "APFS Disk" } },
                        startByteOffset = slice.startOffset,
                        sizeBytes = slice.sizeBytes,
                        format = if (vol.isEncrypted) UsbPartitionFormat.APFS_ENCRYPTED else UsbPartitionFormat.APFS_UNENCRYPTED,
                        requiresPassword = vol.isEncrypted,
                        apfsVolumeIndex = volIdx,
                        details = if (vol.isEncrypted) "APFS (Şifreli • AES-XTS)" else "APFS (Şifresiz)"
                    )
                }
            }
            return listOf(
                UsbDiskPartition(
                    index = index,
                    name = slice.label.ifBlank { "APFS Disk" },
                    startByteOffset = slice.startOffset,
                    sizeBytes = slice.sizeBytes,
                    format = UsbPartitionFormat.APFS_ENCRYPTED,
                    requiresPassword = true,
                    details = "APFS Container"
                )
            )
        }

        // Check BitLocker / BitLocker To Go ("-FVE-FS-" at offset 3)
        if (header.size >= 512 && String(header, 3, 8, StandardCharsets.US_ASCII) == "-FVE-FS-") {
            val info = runCatching { BitLockerVolume.inspectHeader(partDevice) }.getOrNull()
            val desc = info?.description?.ifBlank { null } ?: slice.label.ifBlank { "BitLocker Disk" }
            val cipherLabel = info?.cipherName ?: "BitLocker Şifreli"
            return listOf(
                UsbDiskPartition(
                    index = index,
                    name = desc,
                    startByteOffset = slice.startOffset,
                    sizeBytes = slice.sizeBytes,
                    format = UsbPartitionFormat.BITLOCKER,
                    requiresPassword = true,
                    details = cipherLabel
                )
            )
        }

        // Check exFAT ("EXFAT   " at offset 3)
        if (header.size >= 512 && String(header, 3, 8, StandardCharsets.US_ASCII) == "EXFAT   ") {
            return listOf(
                UsbDiskPartition(
                    index = index,
                    name = slice.label.ifBlank { "exFAT Disk" },
                    startByteOffset = slice.startOffset,
                    sizeBytes = slice.sizeBytes,
                    format = UsbPartitionFormat.EXFAT,
                    requiresPassword = false,
                    details = "exFAT"
                )
            )
        }

        // Check NTFS ("NTFS    " at offset 3)
        if (header.size >= 512 && String(header, 3, 8, StandardCharsets.US_ASCII) == "NTFS    ") {
            return listOf(
                UsbDiskPartition(
                    index = index,
                    name = slice.label.ifBlank { "NTFS Disk" },
                    startByteOffset = slice.startOffset,
                    sizeBytes = slice.sizeBytes,
                    format = UsbPartitionFormat.NTFS,
                    requiresPassword = false,
                    details = "NTFS"
                )
            )
        }

        // Check FAT32 ("FAT32" at offset 82)
        if (header.size >= 512 && String(header, 82, 5, StandardCharsets.US_ASCII) == "FAT32") {
            val volLabel = String(header, 71, 11, StandardCharsets.US_ASCII).trim()
                .takeIf { it.isNotBlank() && it != "NO NAME" }
            return listOf(
                UsbDiskPartition(
                    index = index,
                    name = volLabel ?: slice.label.ifBlank { "FAT32 Disk" },
                    startByteOffset = slice.startOffset,
                    sizeBytes = slice.sizeBytes,
                    format = UsbPartitionFormat.FAT32,
                    requiresPassword = false,
                    details = "FAT32"
                )
            )
        }

        return listOf(
            UsbDiskPartition(
                index = index,
                name = slice.label.ifBlank { "Bilinmeyen Bölüm" },
                startByteOffset = slice.startOffset,
                sizeBytes = slice.sizeBytes,
                format = UsbPartitionFormat.UNKNOWN,
                requiresPassword = false,
                details = "Desteklenmeyen dosya sistemi"
            )
        )
    }

    private fun readUtf16LeNullTerminated(data: ByteArray, offset: Int, maxBytes: Int): String {
        var len = 0
        while (len + 1 < maxBytes) {
            if (data[offset + len] == 0.toByte() && data[offset + len + 1] == 0.toByte()) break
            len += 2
        }
        if (len == 0) return ""
        return String(data, offset, len, Charsets.UTF_16LE).trim()
    }

    private fun readAsciiNullTerminated(data: ByteArray, offset: Int, maxBytes: Int): String {
        var len = 0
        while (len < maxBytes && offset + len < data.size) {
            if (data[offset + len] == 0.toByte()) break
            len++
        }
        if (len == 0) return ""
        return String(data, offset, len, StandardCharsets.US_ASCII).trim()
    }

    private fun readBeUShort(buf: ByteArray, off: Int): Int {
        return ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)
    }

    private fun readBeUInt(buf: ByteArray, off: Int): Long {
        return ((buf[off].toLong() and 0xFF) shl 24) or
            ((buf[off + 1].toLong() and 0xFF) shl 16) or
            ((buf[off + 2].toLong() and 0xFF) shl 8) or
            (buf[off + 3].toLong() and 0xFF)
    }

    private data class RawPartitionSlice(
        val startOffset: Long,
        val sizeBytes: Long,
        val label: String,
        val isApfsGuid: Boolean
    )
}
