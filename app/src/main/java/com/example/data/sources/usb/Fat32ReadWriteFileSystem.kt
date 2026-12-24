package com.example.data.sources.usb

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Pure-Kotlin read/write FAT32 + VFAT Long File Name (LFN) filesystem driver operating over any
 * [BlockDevice] (including BitLocker To Go decrypted block devices and raw USB Host partitions).
 *
 * Updates all FAT copies symmetrically, generates unique 8.3 short names with VFAT LFN checksums,
 * maintains `.` and `..` entries for subdirectories, and flushes writes cleanly to disk.
 */
internal class Fat32ReadWriteFileSystem(
    private val device: BlockDevice,
    boot: ByteArray,
    fallbackName: String,
    override val formatLabel: String
) : VirtualUsbFileSystem {

    private val fsLock = Any()

    private val bytesPerSector = DiskCryptoEngine.readLeUShort(boot, 11).coerceAtLeast(512)
    private val sectorsPerCluster = (boot[13].toInt() and 0xFF).coerceAtLeast(1)
    private val clusterSize = bytesPerSector * sectorsPerCluster
    private val reservedSectors = DiskCryptoEngine.readLeUShort(boot, 14)
    private val numFats = (boot[16].toInt() and 0xFF).coerceAtLeast(1)
    private val fatSizeSectors = DiskCryptoEngine.readLeUInt(boot, 36)
    private val rootCluster = DiskCryptoEngine.readLeInt(boot, 44) and 0x0FFFFFFF
    private val fsInfoSector = DiskCryptoEngine.readLeUShort(boot, 48)
    private val totalSectors = DiskCryptoEngine.readLeUShort(boot, 19).toLong()
        .takeIf { it > 0L } ?: DiskCryptoEngine.readLeUInt(boot, 32)
    private val dataStartSectors = reservedSectors.toLong() + numFats.toLong() * fatSizeSectors
    private val totalClusters = ((totalSectors - dataStartSectors).coerceAtLeast(0L) / sectorsPerCluster.toLong())
        .coerceAtMost(0x0FFFFFF0L).toInt()
    private val fatStartBytes = reservedSectors.toLong() * bytesPerSector.toLong()
    private val fatLengthBytes = fatSizeSectors * bytesPerSector.toLong()
    private val dataStartBytes = dataStartSectors * bytesPerSector.toLong()

    override val volumeName: String = String(boot, 71, 11, StandardCharsets.US_ASCII)
        .trim().takeIf { it.isNotBlank() && it != "NO NAME" } ?: fallbackName
    override val rootDirectoryId: String = "f:$rootCluster:0:0:0"
    override val isWritable: Boolean
        get() = device.isWritable && totalClusters > 0 && fatSizeSectors > 0L

    private data class ParsedFatEntry(
        val firstLfnSlot: Int,
        val shortSlot: Int,
        val name: String,
        val shortName11: ByteArray,
        val isDirectory: Boolean,
        val attr: Int,
        val startCluster: Int,
        val fileSize: Long,
        val modifiedEpochMs: Long
    )

    private fun buildEntryId(startCl: Int, fileSize: Long, parentCluster: Int, shortSlot: Int): String {
        return "f:$startCl:$fileSize:$parentCluster:$shortSlot"
    }

    private fun parseDirCluster(dirId: String): Int {
        return dirId.split(":").getOrNull(1)?.toIntOrNull()?.takeIf { it >= 2 } ?: rootCluster
    }

    private fun clusterByteOffset(cluster: Int): Long {
        return dataStartBytes + (cluster.toLong() - 2L) * clusterSize.toLong()
    }

    private fun readFatRaw(cluster: Int): Int {
        val entry = device.readExact(fatStartBytes + cluster.toLong() * 4L, 4)
        return DiskCryptoEngine.readLeInt(entry, 0)
    }

    private fun writeFatEntryAllCopies(cluster: Int, value28: Int) {
        val existingTop4 = readFatRaw(cluster) and 0xF0000000.toInt()
        val combined = existingTop4 or (value28 and 0x0FFFFFFF)
        val buf = ByteArray(4)
        DiskCryptoEngine.writeLeInt(buf, 0, combined)
        for (fatIdx in 0 until numFats) {
            val offset = fatStartBytes + fatIdx.toLong() * fatLengthBytes + cluster.toLong() * 4L
            device.writeExact(offset, buf)
        }
    }

    private fun invalidateFsInfoHint() {
        if (fsInfoSector <= 0 || fsInfoSector >= reservedSectors) return
        runCatching {
            val off = fsInfoSector.toLong() * bytesPerSector.toLong()
            val sec = device.readExact(off, 512)
            val leadSig = DiskCryptoEngine.readLeInt(sec, 0)
            val structSig = DiskCryptoEngine.readLeInt(sec, 484)
            if (leadSig == 0x41615252 && structSig == 0x61417272) {
                DiskCryptoEngine.writeLeInt(sec, 488, -1) // Free count = unknown (Windows recomputes cleanly)
                DiskCryptoEngine.writeLeInt(sec, 492, -1) // Next free hint = unknown
                device.writeExact(off, sec)
            }
        }
    }

    private fun collectChain(startCluster: Int, maxBytes: Long): IntArray {
        if (startCluster < 2) return IntArray(0)
        val limit = if (maxBytes > 0L) {
            ((maxBytes + clusterSize - 1L) / clusterSize).toInt().coerceAtLeast(1)
        } else {
            4096
        }
        val list = ArrayList<Int>(minOf(limit, 256))
        val visited = HashSet<Int>()
        var cur = startCluster and 0x0FFFFFFF
        while (cur in 2 until 0x0FFFFFF8 && list.size < limit && visited.add(cur)) {
            list.add(cur)
            cur = readFatRaw(cur) and 0x0FFFFFFF
        }
        return list.toIntArray()
    }

    private fun readDirRaw(dirCluster: Int): Pair<IntArray, ByteArray> {
        val chain = collectChain(dirCluster, 0L)
        val raw = ByteArray(chain.size * clusterSize)
        chain.forEachIndexed { idx, cl ->
            val chunk = device.readExact(clusterByteOffset(cl), clusterSize)
            System.arraycopy(chunk, 0, raw, idx * clusterSize, clusterSize)
        }
        return chain to raw
    }

    private fun writeDirSlice(chain: IntArray, byteOffset: Int, data: ByteArray) {
        var done = 0
        var pos = byteOffset
        while (done < data.size) {
            val clIdx = pos / clusterSize
            if (clIdx !in chain.indices) throw IOException("FAT32 klasör küme sınırı aşıldı.")
            val offInCl = pos % clusterSize
            val take = minOf(clusterSize - offInCl, data.size - done)
            device.writeAt(clusterByteOffset(chain[clIdx]) + offInCl.toLong(), data, done, take)
            done += take
            pos += take
        }
    }

    private fun parseDirectoryEntries(raw: ByteArray): List<ParsedFatEntry> {
        val entries = mutableListOf<ParsedFatEntry>()
        val lfnParts = mutableListOf<String>()
        var lfnStartSlot = -1
        var pos = 0
        while (pos + 32 <= raw.size) {
            val slot = pos / 32
            val first = raw[pos].toInt() and 0xFF
            if (first == 0x00) break
            if (first == 0xE5) {
                lfnParts.clear()
                lfnStartSlot = -1
                pos += 32
                continue
            }
            val attr = raw[pos + 11].toInt() and 0xFF
            if (attr == 0x0F) {
                if (lfnStartSlot < 0) lfnStartSlot = slot
                lfnParts.add(0, readFatLfnChunk(raw, pos))
            } else if ((attr and 0x08) == 0) {
                val short11 = raw.copyOfRange(pos, pos + 11)
                val name = if (lfnParts.isNotEmpty()) {
                    lfnParts.joinToString("").trimEnd('\u0000', '\uFFFF')
                } else {
                    val base = String(raw, pos, 8, StandardCharsets.US_ASCII).trim()
                    val ext = String(raw, pos + 8, 3, StandardCharsets.US_ASCII).trim()
                    if (ext.isNotEmpty()) "$base.$ext" else base
                }
                val startSlot = if (lfnStartSlot >= 0) lfnStartSlot else slot
                lfnParts.clear()
                lfnStartSlot = -1

                if (name.isNotBlank() && name != "." && name != "..") {
                    val clHigh = DiskCryptoEngine.readLeUShort(raw, pos + 20)
                    val clLow = DiskCryptoEngine.readLeUShort(raw, pos + 26)
                    val startCl = ((clHigh shl 16) or clLow) and 0x0FFFFFFF
                    val fileSize = DiskCryptoEngine.readLeUInt(raw, pos + 28)
                    val wrtTime = DiskCryptoEngine.readLeUShort(raw, pos + 22)
                    val wrtDate = DiskCryptoEngine.readLeUShort(raw, pos + 24)
                    entries.add(
                        ParsedFatEntry(
                            firstLfnSlot = startSlot,
                            shortSlot = slot,
                            name = name,
                            shortName11 = short11,
                            isDirectory = (attr and 0x10) != 0,
                            attr = attr,
                            startCluster = startCl,
                            fileSize = fileSize,
                            modifiedEpochMs = dosDateTimeToEpochMs(wrtDate, wrtTime)
                        )
                    )
                }
            } else {
                lfnParts.clear()
                lfnStartSlot = -1
            }
            pos += 32
        }
        return entries
    }

    override fun listDirectory(directoryId: String): List<VirtualUsbEntry> = synchronized(fsLock) {
        val dirCluster = parseDirCluster(directoryId)
        val (_, raw) = readDirRaw(dirCluster)
        parseDirectoryEntries(raw)
            .filter { !it.name.startsWith("._") }
            .map { e ->
                VirtualUsbEntry(
                    id = buildEntryId(e.startCluster, e.fileSize, dirCluster, e.shortSlot),
                    name = e.name,
                    isDirectory = e.isDirectory,
                    sizeBytes = e.fileSize,
                    modifiedEpochMs = e.modifiedEpochMs,
                    parentId = directoryId
                )
            }
    }

    override fun openFile(entryId: String): VirtualUsbFileHandle {
        val parts = entryId.split(":")
        val startCl = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val fileSize = parts.getOrNull(2)?.toLongOrNull() ?: 0L
        val chain = synchronized(fsLock) { collectChain(startCl, fileSize) }
        return FatExfatNtfsReader.ClusterChainFileHandle(device, chain, clusterSize, fileSize) { cl ->
            clusterByteOffset(cl)
        }
    }

    override fun createFile(parentDirId: String, name: String, data: ByteArray): VirtualUsbEntry = synchronized(fsLock) {
        ensureWritable()
        val parentCluster = parseDirCluster(parentDirId)
        val (_, raw) = readDirRaw(parentCluster)
        val existing = parseDirectoryEntries(raw)
        val finalName = deduplicateName(sanitizeName(name), existing.map { it.name })

        val clusters = if (data.isNotEmpty()) {
            val needed = ((data.size.toLong() + clusterSize - 1L) / clusterSize).toInt()
            allocateClusters(needed)
        } else {
            IntArray(0)
        }
        if (clusters.isNotEmpty()) {
            writeDataToClusters(clusters, data)
        }

        val firstCl = clusters.firstOrNull() ?: 0
        val (dosDate, dosTime) = currentDosDateTime()
        val short11 = generateUniqueShortName(finalName, existing.map { it.shortName11 })
        val entryBytes = buildLfnAndShortEntries(
            longName = finalName,
            short11 = short11,
            attr = 0x20,
            startCluster = firstCl,
            fileSize = data.size.toLong(),
            dosDate = dosDate,
            dosTime = dosTime
        )
        val shortSlot = insertDirEntries(parentCluster, entryBytes)
        invalidateFsInfoHint()
        device.flush()

        VirtualUsbEntry(
            id = buildEntryId(firstCl, data.size.toLong(), parentCluster, shortSlot),
            name = finalName,
            isDirectory = false,
            sizeBytes = data.size.toLong(),
            modifiedEpochMs = dosDateTimeToEpochMs(dosDate, dosTime),
            parentId = parentDirId
        )
    }

    override fun createDirectory(parentDirId: String, name: String): VirtualUsbEntry = synchronized(fsLock) {
        ensureWritable()
        val parentCluster = parseDirCluster(parentDirId)
        val (_, raw) = readDirRaw(parentCluster)
        val existing = parseDirectoryEntries(raw)
        val finalName = deduplicateName(sanitizeName(name), existing.map { it.name })

        val dirCluster = allocateClusters(1)[0]
        val (dosDate, dosTime) = currentDosDateTime()

        // Initialize new directory cluster with mandatory "." and ".." entries
        val dirInit = ByteArray(clusterSize)
        writeShortEntry(
            buf = dirInit,
            offset = 0,
            short11 = ".          ".toByteArray(StandardCharsets.US_ASCII),
            attr = 0x10,
            startCluster = dirCluster,
            fileSize = 0L,
            dosDate = dosDate,
            dosTime = dosTime
        )
        val parentDotDotCluster = if (parentCluster == rootCluster) 0 else parentCluster
        writeShortEntry(
            buf = dirInit,
            offset = 32,
            short11 = "..         ".toByteArray(StandardCharsets.US_ASCII),
            attr = 0x10,
            startCluster = parentDotDotCluster,
            fileSize = 0L,
            dosDate = dosDate,
            dosTime = dosTime
        )
        device.writeExact(clusterByteOffset(dirCluster), dirInit)

        val short11 = generateUniqueShortName(finalName, existing.map { it.shortName11 })
        val entryBytes = buildLfnAndShortEntries(
            longName = finalName,
            short11 = short11,
            attr = 0x10,
            startCluster = dirCluster,
            fileSize = 0L,
            dosDate = dosDate,
            dosTime = dosTime
        )
        val shortSlot = insertDirEntries(parentCluster, entryBytes)
        invalidateFsInfoHint()
        device.flush()

        VirtualUsbEntry(
            id = buildEntryId(dirCluster, 0L, parentCluster, shortSlot),
            name = finalName,
            isDirectory = true,
            sizeBytes = 0L,
            modifiedEpochMs = dosDateTimeToEpochMs(dosDate, dosTime),
            parentId = parentDirId
        )
    }

    override fun deleteEntry(parentDirId: String, entryId: String, name: String) = synchronized(fsLock) {
        ensureWritable()
        deleteEntryInternal(parseDirCluster(parentDirId), entryId, name)
        invalidateFsInfoHint()
        device.flush()
    }

    private fun deleteEntryInternal(parentCluster: Int, entryId: String, name: String) {
        val (chain, raw) = readDirRaw(parentCluster)
        val target = findMatchingEntry(parseDirectoryEntries(raw), entryId, name)
            ?: throw IOException("Silinecek öğe bulunamadı: $name")

        if (target.isDirectory && target.startCluster >= 2) {
            val (_, childRaw) = readDirRaw(target.startCluster)
            val children = parseDirectoryEntries(childRaw)
            for (child in children) {
                val childId = buildEntryId(child.startCluster, child.fileSize, target.startCluster, child.shortSlot)
                deleteEntryInternal(target.startCluster, childId, child.name)
            }
        }

        if (target.startCluster >= 2) {
            freeChain(target.startCluster)
        }
        markEntriesDeleted(chain, raw, target.firstLfnSlot, target.shortSlot)
    }

    override fun renameEntry(
        parentDirId: String,
        entryId: String,
        oldName: String,
        newName: String
    ): VirtualUsbEntry = synchronized(fsLock) {
        ensureWritable()
        val cleanNew = sanitizeName(newName)
        val parentCluster = parseDirCluster(parentDirId)
        val (chain, raw) = readDirRaw(parentCluster)
        val existing = parseDirectoryEntries(raw)
        val target = findMatchingEntry(existing, entryId, oldName)
            ?: throw IOException("Yeniden adlandırılacak öğe bulunamadı: $oldName")

        if (existing.any { it.shortSlot != target.shortSlot && it.name.equals(cleanNew, ignoreCase = true) }) {
            throw IOException("'$cleanNew' adında bir öğe zaten var.")
        }

        val (dosDate, dosTime) = currentDosDateTime()
        val otherShorts = existing.filter { it.shortSlot != target.shortSlot }.map { it.shortName11 }
        val newShort11 = generateUniqueShortName(cleanNew, otherShorts)
        val newBytes = buildLfnAndShortEntries(
            longName = cleanNew,
            short11 = newShort11,
            attr = target.attr,
            startCluster = target.startCluster,
            fileSize = target.fileSize,
            dosDate = dosDate,
            dosTime = dosTime
        )
        markEntriesDeleted(chain, raw, target.firstLfnSlot, target.shortSlot)
        val newShortSlot = insertDirEntries(parentCluster, newBytes)
        device.flush()

        VirtualUsbEntry(
            id = buildEntryId(target.startCluster, target.fileSize, parentCluster, newShortSlot),
            name = cleanNew,
            isDirectory = target.isDirectory,
            sizeBytes = target.fileSize,
            modifiedEpochMs = dosDateTimeToEpochMs(dosDate, dosTime),
            parentId = parentDirId
        )
    }

    override fun moveEntry(
        sourceParentDirId: String,
        entryId: String,
        name: String,
        destParentDirId: String
    ): VirtualUsbEntry = synchronized(fsLock) {
        ensureWritable()
        val srcCluster = parseDirCluster(sourceParentDirId)
        val dstCluster = parseDirCluster(destParentDirId)
        val (srcChain, srcRaw) = readDirRaw(srcCluster)
        val target = findMatchingEntry(parseDirectoryEntries(srcRaw), entryId, name)
            ?: throw IOException("Taşınacak öğe bulunamadı: $name")

        if (srcCluster == dstCluster) {
            return@synchronized VirtualUsbEntry(
                id = buildEntryId(target.startCluster, target.fileSize, srcCluster, target.shortSlot),
                name = target.name,
                isDirectory = target.isDirectory,
                sizeBytes = target.fileSize,
                modifiedEpochMs = target.modifiedEpochMs,
                parentId = destParentDirId
            )
        }

        val (_, dstRaw) = readDirRaw(dstCluster)
        val dstExisting = parseDirectoryEntries(dstRaw)
        val finalName = deduplicateName(target.name, dstExisting.map { it.name })
        val (dosDate, dosTime) = currentDosDateTime()
        val newShort11 = generateUniqueShortName(finalName, dstExisting.map { it.shortName11 })
        val newBytes = buildLfnAndShortEntries(
            longName = finalName,
            short11 = newShort11,
            attr = target.attr,
            startCluster = target.startCluster,
            fileSize = target.fileSize,
            dosDate = dosDate,
            dosTime = dosTime
        )
        val dstShortSlot = insertDirEntries(dstCluster, newBytes)

        // If moving a subdirectory, update its ".." entry to point to the new parent cluster
        if (target.isDirectory && target.startCluster >= 2) {
            val dotDotCluster = if (dstCluster == rootCluster) 0 else dstCluster
            val subFirstSector = device.readExact(clusterByteOffset(target.startCluster), 64)
            if (subFirstSector[32] == '.'.code.toByte() && subFirstSector[33] == '.'.code.toByte()) {
                DiskCryptoEngine.writeLeUShort(subFirstSector, 32 + 20, (dotDotCluster ushr 16) and 0xFFFF)
                DiskCryptoEngine.writeLeUShort(subFirstSector, 32 + 26, dotDotCluster and 0xFFFF)
                device.writeExact(clusterByteOffset(target.startCluster), subFirstSector)
            }
        }

        markEntriesDeleted(srcChain, srcRaw, target.firstLfnSlot, target.shortSlot)
        device.flush()

        VirtualUsbEntry(
            id = buildEntryId(target.startCluster, target.fileSize, dstCluster, dstShortSlot),
            name = finalName,
            isDirectory = target.isDirectory,
            sizeBytes = target.fileSize,
            modifiedEpochMs = dosDateTimeToEpochMs(dosDate, dosTime),
            parentId = destParentDirId
        )
    }

    override fun updateFileContent(
        parentDirId: String,
        entryId: String,
        name: String,
        data: ByteArray
    ): VirtualUsbEntry = synchronized(fsLock) {
        ensureWritable()
        val parentCluster = parseDirCluster(parentDirId)
        val (chain, raw) = readDirRaw(parentCluster)
        val target = findMatchingEntry(parseDirectoryEntries(raw), entryId, name)
            ?: throw IOException("Güncellenecek dosya bulunamadı: $name")
        if (target.isDirectory) throw IOException("Klasör içeriği dosya olarak yazılamaz.")

        if (target.startCluster >= 2) {
            freeChain(target.startCluster)
        }
        val clusters = if (data.isNotEmpty()) {
            val needed = ((data.size.toLong() + clusterSize - 1L) / clusterSize).toInt()
            allocateClusters(needed)
        } else {
            IntArray(0)
        }
        if (clusters.isNotEmpty()) {
            writeDataToClusters(clusters, data)
        }

        val firstCl = clusters.firstOrNull() ?: 0
        val (dosDate, dosTime) = currentDosDateTime()
        val shortEntry = raw.copyOfRange(target.shortSlot * 32, (target.shortSlot + 1) * 32)
        DiskCryptoEngine.writeLeUShort(shortEntry, 20, (firstCl ushr 16) and 0xFFFF)
        DiskCryptoEngine.writeLeUShort(shortEntry, 22, dosTime)
        DiskCryptoEngine.writeLeUShort(shortEntry, 24, dosDate)
        DiskCryptoEngine.writeLeUShort(shortEntry, 26, firstCl and 0xFFFF)
        DiskCryptoEngine.writeLeInt(shortEntry, 28, data.size)
        writeDirSlice(chain, target.shortSlot * 32, shortEntry)
        invalidateFsInfoHint()
        device.flush()

        VirtualUsbEntry(
            id = buildEntryId(firstCl, data.size.toLong(), parentCluster, target.shortSlot),
            name = target.name,
            isDirectory = false,
            sizeBytes = data.size.toLong(),
            modifiedEpochMs = dosDateTimeToEpochMs(dosDate, dosTime),
            parentId = parentDirId
        )
    }

    private fun allocateClusters(count: Int): IntArray {
        val allocated = IntArray(count)
        var found = 0
        val maxCluster = totalClusters + 1
        // Scan FAT #0 in 32 KiB chunks for speed
        val chunkEntries = 8192
        var cur = 2
        while (cur <= maxCluster && found < count) {
            val toScan = minOf(chunkEntries, maxCluster - cur + 1)
            val fatSlice = device.readExact(fatStartBytes + cur.toLong() * 4L, toScan * 4)
            for (i in 0 until toScan) {
                val v = DiskCryptoEngine.readLeInt(fatSlice, i * 4) and 0x0FFFFFFF
                if (v == 0) {
                    allocated[found++] = cur + i
                    if (found == count) break
                }
            }
            cur += toScan
        }
        if (found < count) {
            throw IOException("USB diskte yeterli boş alan yok.")
        }
        for (i in allocated.indices) {
            val next = if (i == allocated.lastIndex) 0x0FFFFFFF else allocated[i + 1]
            writeFatEntryAllCopies(allocated[i], next)
        }
        return allocated
    }

    private fun freeChain(startCluster: Int) {
        val chain = collectChain(startCluster, 0L)
        for (cl in chain) {
            writeFatEntryAllCopies(cl, 0)
        }
    }

    private fun writeDataToClusters(clusters: IntArray, data: ByteArray) {
        var offset = 0
        for (cl in clusters) {
            val take = minOf(clusterSize, data.size - offset)
            val clBuf = ByteArray(clusterSize)
            if (take > 0) {
                System.arraycopy(data, offset, clBuf, 0, take)
            }
            device.writeExact(clusterByteOffset(cl), clBuf)
            offset += take
        }
    }

    private fun insertDirEntries(dirCluster: Int, entryBytes: ByteArray): Int {
        val neededSlots = entryBytes.size / 32
        val (chain, raw) = readDirRaw(dirCluster)
        val totalSlots = raw.size / 32

        var runStart = -1
        var runLen = 0
        var hitEnd = false
        for (slot in 0 until totalSlots) {
            val b = raw[slot * 32].toInt() and 0xFF
            if (b == 0x00) hitEnd = true
            val isFree = hitEnd || b == 0xE5
            if (isFree) {
                if (runStart < 0) runStart = slot
                runLen++
                if (runLen >= neededSlots) {
                    writeDirSlice(chain, runStart * 32, entryBytes)
                    return runStart + neededSlots - 1
                }
            } else {
                runStart = -1
                runLen = 0
            }
        }

        // Grow directory by 1 zero-filled cluster
        val newCl = allocateClusters(1)[0]
        device.writeExact(clusterByteOffset(newCl), ByteArray(clusterSize))
        if (chain.isNotEmpty()) {
            writeFatEntryAllCopies(chain.last(), newCl)
        }
        val updatedChain = chain + newCl
        val insertSlot = chain.size * (clusterSize / 32)
        writeDirSlice(updatedChain, insertSlot * 32, entryBytes)
        return insertSlot + neededSlots - 1
    }

    private fun markEntriesDeleted(chain: IntArray, raw: ByteArray, firstSlot: Int, lastSlot: Int) {
        val count = lastSlot - firstSlot + 1
        val slice = raw.copyOfRange(firstSlot * 32, (lastSlot + 1) * 32)
        for (i in 0 until count) {
            slice[i * 32] = 0xE5.toByte()
        }
        writeDirSlice(chain, firstSlot * 32, slice)
    }

    private fun buildLfnAndShortEntries(
        longName: String,
        short11: ByteArray,
        attr: Int,
        startCluster: Int,
        fileSize: Long,
        dosDate: Int,
        dosTime: Int
    ): ByteArray {
        val checksum = computeShortNameChecksum(short11)
        val lfnCount = (longName.length + 12) / 13
        val out = ByteArray((lfnCount + 1) * 32)
        val charOffsets = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)

        for (seq in lfnCount downTo 1) {
            val slotIdx = lfnCount - seq
            val off = slotIdx * 32
            val seqByte = if (seq == lfnCount) (seq or 0x40) else seq
            out[off] = seqByte.toByte()
            out[off + 11] = 0x0F.toByte()
            out[off + 12] = 0x00
            out[off + 13] = checksum.toByte()
            DiskCryptoEngine.writeLeUShort(out, off + 26, 0)

            val startChar = (seq - 1) * 13
            for (c in 0 until 13) {
                val idx = startChar + c
                val code = when {
                    idx < longName.length -> longName[idx].code
                    idx == longName.length -> 0x0000
                    else -> 0xFFFF
                }
                DiskCryptoEngine.writeLeUShort(out, off + charOffsets[c], code)
            }
        }

        writeShortEntry(
            buf = out,
            offset = lfnCount * 32,
            short11 = short11,
            attr = attr,
            startCluster = startCluster,
            fileSize = fileSize,
            dosDate = dosDate,
            dosTime = dosTime
        )
        return out
    }

    private fun writeShortEntry(
        buf: ByteArray,
        offset: Int,
        short11: ByteArray,
        attr: Int,
        startCluster: Int,
        fileSize: Long,
        dosDate: Int,
        dosTime: Int
    ) {
        System.arraycopy(short11, 0, buf, offset, 11)
        buf[offset + 11] = attr.toByte()
        buf[offset + 12] = 0
        buf[offset + 13] = 0
        DiskCryptoEngine.writeLeUShort(buf, offset + 14, dosTime)
        DiskCryptoEngine.writeLeUShort(buf, offset + 16, dosDate)
        DiskCryptoEngine.writeLeUShort(buf, offset + 18, dosDate)
        DiskCryptoEngine.writeLeUShort(buf, offset + 20, (startCluster ushr 16) and 0xFFFF)
        DiskCryptoEngine.writeLeUShort(buf, offset + 22, dosTime)
        DiskCryptoEngine.writeLeUShort(buf, offset + 24, dosDate)
        DiskCryptoEngine.writeLeUShort(buf, offset + 26, startCluster and 0xFFFF)
        DiskCryptoEngine.writeLeInt(buf, offset + 28, fileSize.toInt())
    }

    private fun generateUniqueShortName(longName: String, existingShorts: List<ByteArray>): ByteArray {
        val existingStrings = existingShorts.map { String(it, StandardCharsets.US_ASCII) }.toSet()
        val dot = longName.lastIndexOf('.')
        val hasExt = dot > 0 && dot < longName.lastIndex
        val rawBase = (if (hasExt) longName.substring(0, dot) else longName)
            .uppercase(Locale.US)
            .filter { it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }
            .ifEmpty { "FILE" }
        val rawExt = (if (hasExt) longName.substring(dot + 1) else "")
            .uppercase(Locale.US)
            .filter { it in 'A'..'Z' || it in '0'..'9' }
            .take(3)
            .padEnd(3, ' ')

        for (num in 1..99999) {
            val suffix = "~$num"
            val basePart = rawBase.take((8 - suffix.length).coerceAtLeast(1)) + suffix
            val candidate = basePart.padEnd(8, ' ') + rawExt
            if (candidate !in existingStrings) {
                return candidate.toByteArray(StandardCharsets.US_ASCII)
            }
        }
        return ("F${System.currentTimeMillis() % 1000000}".padEnd(8, ' ') + rawExt)
            .toByteArray(StandardCharsets.US_ASCII)
    }

    private fun computeShortNameChecksum(short11: ByteArray): Int {
        var sum = 0
        for (i in 0 until 11) {
            sum = ((((sum and 1) shl 7) or (sum ushr 1)) + (short11[i].toInt() and 0xFF)) and 0xFF
        }
        return sum
    }

    private fun readFatLfnChunk(raw: ByteArray, off: Int): String {
        val offsets = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
        val sb = StringBuilder(13)
        for (o in offsets) {
            val ch = DiskCryptoEngine.readLeUShort(raw, off + o)
            if (ch == 0 || ch == 0xFFFF) break
            sb.append(ch.toChar())
        }
        return sb.toString()
    }

    private fun findMatchingEntry(entries: List<ParsedFatEntry>, entryId: String, name: String): ParsedFatEntry? {
        val parts = entryId.split(":")
        val slotHint = parts.getOrNull(4)?.toIntOrNull()
        if (slotHint != null) {
            entries.firstOrNull { it.shortSlot == slotHint && it.name.equals(name, ignoreCase = true) }
                ?.let { return it }
        }
        val clusterHint = parts.getOrNull(1)?.toIntOrNull()
        if (clusterHint != null && clusterHint >= 2) {
            entries.firstOrNull { it.startCluster == clusterHint && it.name.equals(name, ignoreCase = true) }
                ?.let { return it }
        }
        return entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }

    private fun ensureWritable() {
        if (!isWritable) {
            throw IOException("Bu FAT32 disk bölümü yazılabilir değil.")
        }
    }

    private fun sanitizeName(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (cleaned.isBlank() || cleaned == "." || cleaned == "..") {
            throw IOException("Geçersiz dosya veya klasör adı.")
        }
        return cleaned.take(255)
    }

    private fun deduplicateName(desired: String, existingNames: List<String>): String {
        val existingSet = existingNames.map { it.lowercase() }.toSet()
        if (desired.lowercase() !in existingSet) return desired
        val dot = desired.lastIndexOf('.')
        val hasExt = dot > 0 && dot < desired.lastIndex
        val base = if (hasExt) desired.substring(0, dot) else desired
        val ext = if (hasExt) desired.substring(dot) else ""
        var counter = 1
        while (counter < 10_000) {
            val candidate = "$base ($counter)$ext"
            if (candidate.lowercase() !in existingSet) return candidate
            counter++
        }
        return "${base}_${System.currentTimeMillis()}$ext"
    }

    private fun currentDosDateTime(): Pair<Int, Int> {
        val cal = Calendar.getInstance(TimeZone.getDefault())
        val year = (cal.get(Calendar.YEAR) - 1980).coerceIn(0, 127)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val min = cal.get(Calendar.MINUTE)
        val sec2 = cal.get(Calendar.SECOND) / 2
        val dosDate = (year shl 9) or (month shl 5) or day
        val dosTime = (hour shl 11) or (min shl 5) or sec2
        return dosDate to dosTime
    }

    private fun dosDateTimeToEpochMs(dosDate: Int, dosTime: Int): Long {
        if (dosDate == 0 && dosTime == 0) return 0L
        val year = ((dosDate ushr 9) and 0x7F) + 1980
        val month = ((dosDate ushr 5) and 0x0F).coerceIn(1, 12) - 1
        val day = (dosDate and 0x1F).coerceIn(1, 31)
        val hour = (dosTime ushr 11) and 0x1F
        val min = (dosTime ushr 5) and 0x3F
        val sec = (dosTime and 0x1F) * 2
        val cal = Calendar.getInstance(TimeZone.getDefault()).apply {
            set(year, month, day, hour, min, sec)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    override fun close() = Unit
}
