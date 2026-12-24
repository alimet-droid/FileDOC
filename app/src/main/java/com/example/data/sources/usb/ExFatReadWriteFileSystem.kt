package com.example.data.sources.usb

import java.io.IOException
import java.util.Calendar
import java.util.TimeZone

/**
 * Pure-Kotlin read/write Microsoft exFAT filesystem driver operating over any [BlockDevice]
 * (including BitLocker To Go decrypted block devices and raw USB Host partitions).
 *
 * Maintains Allocation Bitmap (`0x81`), FAT cluster chains, Up-case Table (`0x82`) name hashes,
 * and 16-bit exFAT Directory Entry Set checksums per Microsoft's exFAT specification.
 */
internal class ExFatReadWriteFileSystem(
    private val device: BlockDevice,
    boot: ByteArray,
    fallbackName: String,
    override val formatLabel: String
) : VirtualUsbFileSystem {

    private val fsLock = Any()

    private val bytesPerSector = 1 shl (boot[108].toInt() and 0xFF).coerceIn(9, 12)
    private val sectorsPerCluster = 1 shl (boot[109].toInt() and 0xFF).coerceIn(0, 20)
    private val clusterSize = bytesPerSector * sectorsPerCluster
    private val fatOffsetBytes = DiskCryptoEngine.readLeUInt(boot, 80) * bytesPerSector.toLong()
    private val clusterHeapOffsetBytes = DiskCryptoEngine.readLeUInt(boot, 88) * bytesPerSector.toLong()
    private val clusterCount = DiskCryptoEngine.readLeUInt(boot, 92).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    private val rootCluster = DiskCryptoEngine.readLeInt(boot, 96)

    private var bitmapCluster: Int = 0
    private var bitmapNoFatChain: Boolean = true
    private var bitmapLength: Long = 0L
    private var upcaseMap: CharArray? = null
    private var detectedLabel: String? = null

    init {
        runCatching { scanRootSystemEntries() }
    }

    override val volumeName: String = detectedLabel?.takeIf { it.isNotBlank() } ?: fallbackName
    override val rootDirectoryId: String = "c:$rootCluster:0:0:0:0"
    override val isWritable: Boolean
        get() = device.isWritable && bitmapCluster >= 2 && bitmapLength > 0L && clusterCount > 0

    private data class DirRef(
        val startCluster: Int,
        val noFatChain: Boolean,
        val sizeHint: Long,
        val parentDirCluster: Int,
        val parentSlotIndex: Int
    )

    private data class ParsedEntrySet(
        val slotIndex: Int,
        val slotCount: Int,
        val name: String,
        val isDirectory: Boolean,
        val attrs: Int,
        val firstCluster: Int,
        val noFatChain: Boolean,
        val dataLength: Long,
        val validDataLength: Long,
        val createTs: Int,
        val modTs: Int,
        val accTs: Int
    )

    private fun parseDirRef(dirId: String): DirRef {
        val parts = dirId.split(":")
        val cl = parts.getOrNull(1)?.toIntOrNull() ?: rootCluster
        val noFat = parts.getOrNull(2) == "1"
        val size = parts.getOrNull(3)?.toLongOrNull() ?: 0L
        val parentCl = parts.getOrNull(4)?.toIntOrNull() ?: 0
        val parentSlot = parts.getOrNull(5)?.toIntOrNull() ?: 0
        return DirRef(cl, noFat, size, parentCl, parentSlot)
    }

    private fun buildEntryId(
        firstCluster: Int,
        noFatChain: Boolean,
        dataLength: Long,
        parentDirCluster: Int,
        slotIndex: Int
    ): String = "c:$firstCluster:${if (noFatChain) 1 else 0}:$dataLength:$parentDirCluster:$slotIndex"

    private fun clusterByteOffset(cluster: Int): Long {
        return clusterHeapOffsetBytes + (cluster.toLong() - 2L) * clusterSize.toLong()
    }

    private fun readFatEntry(cluster: Int): Int {
        val entry = device.readExact(fatOffsetBytes + cluster.toLong() * 4L, 4)
        return DiskCryptoEngine.readLeInt(entry, 0)
    }

    private fun writeFatEntry(cluster: Int, value: Int) {
        val buf = ByteArray(4)
        DiskCryptoEngine.writeLeInt(buf, 0, value)
        device.writeExact(fatOffsetBytes + cluster.toLong() * 4L, buf)
    }

    private fun collectClusterChain(startCluster: Int, contiguous: Boolean, maxBytes: Long): IntArray {
        if (startCluster < 2) return IntArray(0)
        val maxClusters = if (maxBytes > 0L) {
            ((maxBytes + clusterSize - 1L) / clusterSize).toInt().coerceAtLeast(1)
        } else {
            4096
        }
        if (contiguous) {
            return IntArray(maxClusters) { startCluster + it }
        }
        val list = ArrayList<Int>(minOf(maxClusters, 256))
        val visited = HashSet<Int>()
        var cur = startCluster
        while (cur >= 2 && cur < 0x7FFFFFF0 && list.size < maxClusters && visited.add(cur)) {
            list.add(cur)
            val next = readFatEntry(cur)
            if (next == -1 || next < 2 || (next and 0x7FFFFFFF) >= 0x7FFFFFF0) break
            cur = next
        }
        return list.toIntArray()
    }

    private fun readDirectoryBytes(ref: DirRef): Pair<IntArray, ByteArray> {
        val firstFat = if (ref.startCluster >= 2) readFatEntry(ref.startCluster) else 0
        val useContiguous = ref.noFatChain && firstFat == 0
        val chain = collectClusterChain(
            startCluster = ref.startCluster,
            contiguous = useContiguous,
            maxBytes = if (useContiguous) ref.sizeHint else 0L
        )
        val out = ByteArray(chain.size * clusterSize)
        chain.forEachIndexed { i, cl ->
            val chunk = device.readExact(clusterByteOffset(cl), clusterSize)
            System.arraycopy(chunk, 0, out, i * clusterSize, clusterSize)
        }
        return chain to out
    }

    private fun writeDirectorySlice(chain: IntArray, byteOffset: Int, data: ByteArray) {
        var done = 0
        var pos = byteOffset
        while (done < data.size) {
            val clIdx = pos / clusterSize
            if (clIdx !in chain.indices) throw IOException("exFAT klasör küme sınırı aşıldı.")
            val offInCl = pos % clusterSize
            val take = minOf(clusterSize - offInCl, data.size - done)
            device.writeAt(clusterByteOffset(chain[clIdx]) + offInCl.toLong(), data, done, take)
            done += take
            pos += take
        }
    }

    private fun scanRootSystemEntries() {
        val (_, raw) = readDirectoryBytes(DirRef(rootCluster, false, 0L, 0, 0))
        var pos = 0
        while (pos + 32 <= raw.size) {
            val type = raw[pos].toInt() and 0xFF
            if (type == 0x00) break
            when (type) {
                0x81 -> { // Allocation Bitmap
                    val flags = raw[pos + 1].toInt() and 0xFF
                    if ((flags and 0x01) == 0 || bitmapCluster == 0) {
                        bitmapCluster = DiskCryptoEngine.readLeInt(raw, pos + 20)
                        bitmapLength = DiskCryptoEngine.readLeLong(raw, pos + 24)
                        bitmapNoFatChain = bitmapCluster >= 2 && readFatEntry(bitmapCluster) == 0
                    }
                }
                0x82 -> { // Up-case Table
                    val upCl = DiskCryptoEngine.readLeInt(raw, pos + 20)
                    val upLen = DiskCryptoEngine.readLeLong(raw, pos + 24)
                    if (upCl >= 2 && upLen in 2L..(512L * 1024L)) {
                        runCatching { loadUpcaseTable(upCl, upLen.toInt()) }
                    }
                }
                0x83 -> { // Volume Label
                    val charCount = (raw[pos + 1].toInt() and 0xFF).coerceAtMost(11)
                    if (charCount > 0) {
                        val sb = StringBuilder(charCount)
                        for (c in 0 until charCount) {
                            val ch = DiskCryptoEngine.readLeUShort(raw, pos + 2 + c * 2)
                            if (ch != 0) sb.append(ch.toChar())
                        }
                        detectedLabel = sb.toString().trim()
                    }
                }
            }
            pos += 32
        }
    }

    private fun loadUpcaseTable(startCluster: Int, byteLen: Int) {
        // Try FAT chain first; fallback to contiguous if FAT entry is 0
        val firstFat = readFatEntry(startCluster)
        val noFat = firstFat == 0
        val chain = collectClusterChain(startCluster, noFat, byteLen.toLong())
        val raw = ByteArray(byteLen)
        var done = 0
        for (cl in chain) {
            if (done >= byteLen) break
            val take = minOf(clusterSize, byteLen - done)
            device.readAt(clusterByteOffset(cl), raw, done, take)
            done += take
        }
        val table = CharArray(65536) { it.toChar() }
        var srcPos = 0
        var dstChar = 0
        while (srcPos + 2 <= done && dstChar < 65536) {
            val code = DiskCryptoEngine.readLeUShort(raw, srcPos)
            srcPos += 2
            if (code == 0xFFFF && srcPos + 2 <= done) {
                val skip = DiskCryptoEngine.readLeUShort(raw, srcPos)
                srcPos += 2
                dstChar += skip
            } else {
                table[dstChar] = code.toChar()
                dstChar++
            }
        }
        upcaseMap = table
    }

    private fun upcaseChar(c: Char): Char {
        val map = upcaseMap
        return if (map != null) map[c.code] else c.uppercaseChar()
    }

    private fun parseAllEntries(raw: ByteArray): List<ParsedEntrySet> {
        val list = mutableListOf<ParsedEntrySet>()
        var pos = 0
        while (pos + 32 <= raw.size) {
            val entryType = raw[pos].toInt() and 0xFF
            if (entryType == 0x00) break
            if (entryType == 0x85) {
                val secondaryCount = raw[pos + 1].toInt() and 0xFF
                val attrs = DiskCryptoEngine.readLeUShort(raw, pos + 4)
                val createTs = DiskCryptoEngine.readLeInt(raw, pos + 8)
                val modTs = DiskCryptoEngine.readLeInt(raw, pos + 12)
                val accTs = DiskCryptoEngine.readLeInt(raw, pos + 16)
                val isDir = (attrs and 0x10) != 0
                val setEnd = pos + (1 + secondaryCount) * 32
                if (setEnd <= raw.size && secondaryCount >= 2) {
                    val streamOff = pos + 32
                    if ((raw[streamOff].toInt() and 0xFF) == 0xC0) {
                        val generalFlags = raw[streamOff + 1].toInt() and 0xFF
                        val noFatChain = (generalFlags and 0x02) != 0
                        val nameLen = raw[streamOff + 3].toInt() and 0xFF
                        val validDataLen = DiskCryptoEngine.readLeLong(raw, streamOff + 8)
                        val firstCluster = DiskCryptoEngine.readLeInt(raw, streamOff + 20)
                        val dataLength = DiskCryptoEngine.readLeLong(raw, streamOff + 24)

                        val nameSb = StringBuilder(nameLen)
                        var secOff = pos + 64
                        while (secOff < setEnd && nameSb.length < nameLen) {
                            if ((raw[secOff].toInt() and 0xFF) == 0xC1) {
                                for (c in 0 until 15) {
                                    if (nameSb.length >= nameLen) break
                                    val ch = DiskCryptoEngine.readLeUShort(raw, secOff + 2 + c * 2)
                                    if (ch != 0) nameSb.append(ch.toChar())
                                }
                            }
                            secOff += 32
                        }
                        val name = nameSb.toString()
                        if (name.isNotBlank()) {
                            list.add(
                                ParsedEntrySet(
                                    slotIndex = pos / 32,
                                    slotCount = 1 + secondaryCount,
                                    name = name,
                                    isDirectory = isDir,
                                    attrs = attrs,
                                    firstCluster = firstCluster,
                                    noFatChain = noFatChain,
                                    dataLength = dataLength,
                                    validDataLength = validDataLen,
                                    createTs = createTs,
                                    modTs = modTs,
                                    accTs = accTs
                                )
                            )
                        }
                    }
                }
                pos = setEnd
            } else {
                pos += 32
            }
        }
        return list
    }

    override fun listDirectory(directoryId: String): List<VirtualUsbEntry> = synchronized(fsLock) {
        val ref = parseDirRef(directoryId)
        val (_, raw) = readDirectoryBytes(ref)
        parseAllEntries(raw)
            .filter { !it.name.startsWith("._") }
            .map { e ->
                VirtualUsbEntry(
                    id = buildEntryId(e.firstCluster, e.noFatChain, e.dataLength, ref.startCluster, e.slotIndex),
                    name = e.name,
                    isDirectory = e.isDirectory,
                    sizeBytes = e.dataLength,
                    modifiedEpochMs = dosTimestampToEpochMs(e.modTs),
                    parentId = directoryId
                )
            }
    }

    override fun openFile(entryId: String): VirtualUsbFileHandle {
        val parts = entryId.split(":")
        val startCluster = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val contiguous = parts.getOrNull(2) == "1"
        val fileSize = parts.getOrNull(3)?.toLongOrNull() ?: 0L
        val chain = synchronized(fsLock) { collectClusterChain(startCluster, contiguous, fileSize) }
        return FatExfatNtfsReader.ClusterChainFileHandle(device, chain, clusterSize, fileSize) { cl ->
            clusterByteOffset(cl)
        }
    }

    override fun createFile(parentDirId: String, name: String, data: ByteArray): VirtualUsbEntry = synchronized(fsLock) {
        ensureWritable()
        val parentRef = parseDirRef(parentDirId)
        val (_, raw) = readDirectoryBytes(parentRef)
        val existing = parseAllEntries(raw)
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

        val nowTs = currentDosTimestamp()
        val firstCluster = clusters.firstOrNull() ?: 0
        val entrySet = buildEntrySetBytes(
            name = finalName,
            attrs = 0x20, // Archive
            firstCluster = firstCluster,
            noFatChain = false, // Always FAT-chained (or 0 for empty file)
            dataLength = data.size.toLong(),
            validDataLength = data.size.toLong(),
            createTs = nowTs,
            modTs = nowTs,
            accTs = nowTs
        )
        val slotIndex = insertEntrySet(parentRef, entrySet)
        device.flush()

        VirtualUsbEntry(
            id = buildEntryId(firstCluster, false, data.size.toLong(), parentRef.startCluster, slotIndex),
            name = finalName,
            isDirectory = false,
            sizeBytes = data.size.toLong(),
            modifiedEpochMs = dosTimestampToEpochMs(nowTs),
            parentId = parentDirId
        )
    }

    override fun createDirectory(parentDirId: String, name: String): VirtualUsbEntry = synchronized(fsLock) {
        ensureWritable()
        val parentRef = parseDirRef(parentDirId)
        val (_, raw) = readDirectoryBytes(parentRef)
        val existing = parseAllEntries(raw)
        val finalName = deduplicateName(sanitizeName(name), existing.map { it.name })

        val clusters = allocateClusters(1)
        val dirCluster = clusters[0]
        device.writeExact(clusterByteOffset(dirCluster), ByteArray(clusterSize)) // Zero-filled empty exFAT dir

        val nowTs = currentDosTimestamp()
        val entrySet = buildEntrySetBytes(
            name = finalName,
            attrs = 0x10, // Directory
            firstCluster = dirCluster,
            noFatChain = false,
            dataLength = clusterSize.toLong(),
            validDataLength = clusterSize.toLong(),
            createTs = nowTs,
            modTs = nowTs,
            accTs = nowTs
        )
        val slotIndex = insertEntrySet(parentRef, entrySet)
        device.flush()

        VirtualUsbEntry(
            id = buildEntryId(dirCluster, false, clusterSize.toLong(), parentRef.startCluster, slotIndex),
            name = finalName,
            isDirectory = true,
            sizeBytes = clusterSize.toLong(),
            modifiedEpochMs = dosTimestampToEpochMs(nowTs),
            parentId = parentDirId
        )
    }

    override fun deleteEntry(parentDirId: String, entryId: String, name: String) = synchronized(fsLock) {
        ensureWritable()
        deleteEntryInternal(parseDirRef(parentDirId), entryId, name)
        device.flush()
    }

    private fun deleteEntryInternal(parentRef: DirRef, entryId: String, name: String) {
        val (chain, raw) = readDirectoryBytes(parentRef)
        val target = findMatchingEntry(parseAllEntries(raw), entryId, name)
            ?: throw IOException("Silinecek öğe bulunamadı: $name")

        if (target.isDirectory && target.firstCluster >= 2) {
            val childDirRef = DirRef(
                startCluster = target.firstCluster,
                noFatChain = target.noFatChain,
                sizeHint = target.dataLength,
                parentDirCluster = parentRef.startCluster,
                parentSlotIndex = target.slotIndex
            )
            val (_, childRaw) = readDirectoryBytes(childDirRef)
            val children = parseAllEntries(childRaw)
            for (child in children) {
                val childId = buildEntryId(
                    child.firstCluster,
                    child.noFatChain,
                    child.dataLength,
                    childDirRef.startCluster,
                    child.slotIndex
                )
                deleteEntryInternal(childDirRef, childId, child.name)
            }
        }

        if (target.firstCluster >= 2) {
            freeClusters(target.firstCluster, target.noFatChain, target.dataLength)
        }
        markSlotsDeleted(chain, raw, target.slotIndex, target.slotCount)
    }

    override fun renameEntry(
        parentDirId: String,
        entryId: String,
        oldName: String,
        newName: String
    ): VirtualUsbEntry = synchronized(fsLock) {
        ensureWritable()
        val cleanNew = sanitizeName(newName)
        val parentRef = parseDirRef(parentDirId)
        val (chain, raw) = readDirectoryBytes(parentRef)
        val all = parseAllEntries(raw)
        val target = findMatchingEntry(all, entryId, oldName)
            ?: throw IOException("Yeniden adlandırılacak öğe bulunamadı: $oldName")

        if (all.any { it.slotIndex != target.slotIndex && it.name.equals(cleanNew, ignoreCase = true) }) {
            throw IOException("'$cleanNew' adında bir öğe zaten var.")
        }

        val nowTs = currentDosTimestamp()
        val newBytes = buildEntrySetBytes(
            name = cleanNew,
            attrs = target.attrs,
            firstCluster = target.firstCluster,
            noFatChain = target.noFatChain,
            dataLength = target.dataLength,
            validDataLength = target.validDataLength,
            createTs = target.createTs,
            modTs = nowTs,
            accTs = nowTs
        )
        val newSlotCount = newBytes.size / 32
        val finalSlotIndex = if (newSlotCount <= target.slotCount) {
            writeDirectorySlice(chain, target.slotIndex * 32, newBytes)
            if (newSlotCount < target.slotCount) {
                markSlotsDeleted(chain, raw, target.slotIndex + newSlotCount, target.slotCount - newSlotCount)
            }
            target.slotIndex
        } else {
            markSlotsDeleted(chain, raw, target.slotIndex, target.slotCount)
            insertEntrySet(parentRef, newBytes)
        }
        device.flush()

        VirtualUsbEntry(
            id = buildEntryId(target.firstCluster, target.noFatChain, target.dataLength, parentRef.startCluster, finalSlotIndex),
            name = cleanNew,
            isDirectory = target.isDirectory,
            sizeBytes = target.dataLength,
            modifiedEpochMs = dosTimestampToEpochMs(nowTs),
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
        val srcRef = parseDirRef(sourceParentDirId)
        val dstRef = parseDirRef(destParentDirId)
        val (srcChain, srcRaw) = readDirectoryBytes(srcRef)
        val target = findMatchingEntry(parseAllEntries(srcRaw), entryId, name)
            ?: throw IOException("Taşınacak öğe bulunamadı: $name")

        if (srcRef.startCluster == dstRef.startCluster) {
            return@synchronized VirtualUsbEntry(
                id = buildEntryId(target.firstCluster, target.noFatChain, target.dataLength, srcRef.startCluster, target.slotIndex),
                name = target.name,
                isDirectory = target.isDirectory,
                sizeBytes = target.dataLength,
                modifiedEpochMs = dosTimestampToEpochMs(target.modTs),
                parentId = destParentDirId
            )
        }

        val (_, dstRaw) = readDirectoryBytes(dstRef)
        val finalName = deduplicateName(target.name, parseAllEntries(dstRaw).map { it.name })
        val nowTs = currentDosTimestamp()
        val newBytes = buildEntrySetBytes(
            name = finalName,
            attrs = target.attrs,
            firstCluster = target.firstCluster,
            noFatChain = target.noFatChain,
            dataLength = target.dataLength,
            validDataLength = target.validDataLength,
            createTs = target.createTs,
            modTs = nowTs,
            accTs = nowTs
        )
        val dstSlotIndex = insertEntrySet(dstRef, newBytes)
        // Re-read source dir in case src/dst shared structures, then mark old entry deleted without freeing clusters
        markSlotsDeleted(srcChain, srcRaw, target.slotIndex, target.slotCount)
        device.flush()

        VirtualUsbEntry(
            id = buildEntryId(target.firstCluster, target.noFatChain, target.dataLength, dstRef.startCluster, dstSlotIndex),
            name = finalName,
            isDirectory = target.isDirectory,
            sizeBytes = target.dataLength,
            modifiedEpochMs = dosTimestampToEpochMs(nowTs),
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
        val parentRef = parseDirRef(parentDirId)
        val (chain, raw) = readDirectoryBytes(parentRef)
        val target = findMatchingEntry(parseAllEntries(raw), entryId, name)
            ?: throw IOException("Güncellenecek dosya bulunamadı: $name")
        if (target.isDirectory) throw IOException("Klasör içeriği dosya olarak yazılamaz.")

        if (target.firstCluster >= 2) {
            freeClusters(target.firstCluster, target.noFatChain, target.dataLength)
        }
        val newClusters = if (data.isNotEmpty()) {
            val needed = ((data.size.toLong() + clusterSize - 1L) / clusterSize).toInt()
            allocateClusters(needed)
        } else {
            IntArray(0)
        }
        if (newClusters.isNotEmpty()) {
            writeDataToClusters(newClusters, data)
        }

        val firstCluster = newClusters.firstOrNull() ?: 0
        val nowTs = currentDosTimestamp()
        val updatedBytes = buildEntrySetBytes(
            name = target.name,
            attrs = target.attrs,
            firstCluster = firstCluster,
            noFatChain = false,
            dataLength = data.size.toLong(),
            validDataLength = data.size.toLong(),
            createTs = target.createTs,
            modTs = nowTs,
            accTs = nowTs
        )
        writeDirectorySlice(chain, target.slotIndex * 32, updatedBytes)
        device.flush()

        VirtualUsbEntry(
            id = buildEntryId(firstCluster, false, data.size.toLong(), parentRef.startCluster, target.slotIndex),
            name = target.name,
            isDirectory = false,
            sizeBytes = data.size.toLong(),
            modifiedEpochMs = dosTimestampToEpochMs(nowTs),
            parentId = parentDirId
        )
    }

    private fun insertEntrySet(dirRef: DirRef, entrySet: ByteArray): Int {
        val neededSlots = entrySet.size / 32
        var (chain, raw) = readDirectoryBytes(dirRef)
        val totalSlots = raw.size / 32

        var runStart = -1
        var runLen = 0
        var hitEndMarker = false
        for (slot in 0 until totalSlots) {
            val b = raw[slot * 32].toInt() and 0xFF
            if (b == 0x00) {
                hitEndMarker = true
            }
            val isFree = hitEndMarker || (b and 0x80) == 0
            if (isFree) {
                if (runStart < 0) runStart = slot
                runLen++
                if (runLen >= neededSlots) {
                    writeDirectorySlice(chain, runStart * 32, entrySet)
                    return runStart
                }
            } else {
                runStart = -1
                runLen = 0
            }
        }

        // Grow directory by allocating 1 new zero-filled cluster
        val newCl = allocateClusters(1)[0]
        device.writeExact(clusterByteOffset(newCl), ByteArray(clusterSize))

        // If directory previously had NoFatChain=1, populate its FAT chain first
        if (dirRef.noFatChain && chain.isNotEmpty()) {
            for (i in 0 until chain.lastIndex) {
                writeFatEntry(chain[i], chain[i + 1])
            }
        }
        if (chain.isNotEmpty()) {
            writeFatEntry(chain.last(), newCl)
        }
        writeFatEntry(newCl, -1)

        // Update subdirectory's own DataLength/NoFatChain in its parent directory if non-root
        if (dirRef.startCluster != rootCluster && dirRef.parentDirCluster >= 2) {
            val newDirSize = (chain.size + 1).toLong() * clusterSize.toLong()
            updateSubdirectorySizeInParent(dirRef.parentDirCluster, dirRef.parentSlotIndex, newDirSize)
        }

        val updatedChain = chain + newCl
        val insertSlot = chain.size * (clusterSize / 32)
        writeDirectorySlice(updatedChain, insertSlot * 32, entrySet)
        return insertSlot
    }

    private fun updateSubdirectorySizeInParent(parentCluster: Int, slotIndex: Int, newSizeBytes: Long) {
        val (pChain, pRaw) = readDirectoryBytes(DirRef(parentCluster, false, 0L, 0, 0))
        val pos = slotIndex * 32
        if (pos + 64 > pRaw.size) return
        if ((pRaw[pos].toInt() and 0xFF) != 0x85) return
        val secCount = pRaw[pos + 1].toInt() and 0xFF
        val setLen = (1 + secCount) * 32
        if (pos + setLen > pRaw.size) return
        val copy = pRaw.copyOfRange(pos, pos + setLen)
        if ((copy[32].toInt() and 0xFF) != 0xC0) return
        // Clear NoFatChain bit (0x02), keep AllocationPossible (0x01)
        copy[33] = ((copy[33].toInt() and 0xFD) or 0x01).toByte()
        DiskCryptoEngine.writeLeLong(copy, 32 + 8, newSizeBytes)
        DiskCryptoEngine.writeLeLong(copy, 32 + 24, newSizeBytes)
        DiskCryptoEngine.writeLeUShort(copy, 2, computeEntrySetChecksum(copy))
        writeDirectorySlice(pChain, pos, copy)
    }

    private fun markSlotsDeleted(chain: IntArray, raw: ByteArray, startSlot: Int, slotCount: Int) {
        val slice = raw.copyOfRange(startSlot * 32, (startSlot + slotCount) * 32)
        for (i in 0 until slotCount) {
            slice[i * 32] = (slice[i * 32].toInt() and 0x7F).toByte()
        }
        writeDirectorySlice(chain, startSlot * 32, slice)
    }

    private fun allocateClusters(count: Int): IntArray {
        val bitmapChain = collectClusterChain(bitmapCluster, bitmapNoFatChain, bitmapLength)
        val bmByteLen = minOf(bitmapLength.toInt(), (clusterCount + 7) / 8)
        val bitmap = ByteArray(bmByteLen)
        var done = 0
        for (cl in bitmapChain) {
            if (done >= bmByteLen) break
            val take = minOf(clusterSize, bmByteLen - done)
            device.readAt(clusterByteOffset(cl), bitmap, done, take)
            done += take
        }

        val allocated = IntArray(count)
        var found = 0
        // 1. Prefer contiguous run
        var runStart = -1
        var runLen = 0
        for (idx in 0 until clusterCount) {
            val isUsed = ((bitmap[idx ushr 3].toInt() ushr (idx and 7)) and 1) != 0
            if (!isUsed) {
                if (runStart < 0) runStart = idx
                runLen++
                if (runLen == count) {
                    for (k in 0 until count) allocated[k] = runStart + k + 2
                    found = count
                    break
                }
            } else {
                runStart = -1
                runLen = 0
            }
        }

        // 2. Fallback: fragmented allocation
        if (found < count) {
            found = 0
            for (idx in 0 until clusterCount) {
                val isUsed = ((bitmap[idx ushr 3].toInt() ushr (idx and 7)) and 1) != 0
                if (!isUsed) {
                    allocated[found++] = idx + 2
                    if (found == count) break
                }
            }
        }
        if (found < count) {
            throw IOException("USB diskte yeterli boş alan yok.")
        }

        // Mark bits in Allocation Bitmap and write only touched bitmap bytes
        val dirtyBytes = HashSet<Int>()
        for (cl in allocated) {
            val bitIdx = cl - 2
            val byteIdx = bitIdx ushr 3
            bitmap[byteIdx] = (bitmap[byteIdx].toInt() or (1 shl (bitIdx and 7))).toByte()
            dirtyBytes.add(byteIdx)
        }
        flushBitmapBytes(bitmapChain, bitmap, dirtyBytes)

        // Write FAT chain
        for (i in 0 until allocated.size) {
            val next = if (i == allocated.lastIndex) -1 else allocated[i + 1]
            writeFatEntry(allocated[i], next)
        }
        return allocated
    }

    private fun freeClusters(startCluster: Int, noFatChain: Boolean, dataLength: Long) {
        val chain = collectClusterChain(startCluster, noFatChain, dataLength)
        if (chain.isEmpty()) return

        val bitmapChain = collectClusterChain(bitmapCluster, bitmapNoFatChain, bitmapLength)
        val bmByteLen = minOf(bitmapLength.toInt(), (clusterCount + 7) / 8)
        val bitmap = ByteArray(bmByteLen)
        var done = 0
        for (cl in bitmapChain) {
            if (done >= bmByteLen) break
            val take = minOf(clusterSize, bmByteLen - done)
            device.readAt(clusterByteOffset(cl), bitmap, done, take)
            done += take
        }

        val dirtyBytes = HashSet<Int>()
        for (cl in chain) {
            val bitIdx = cl - 2
            if (bitIdx in 0 until clusterCount) {
                val byteIdx = bitIdx ushr 3
                bitmap[byteIdx] = (bitmap[byteIdx].toInt() and (1 shl (bitIdx and 7)).inv()).toByte()
                dirtyBytes.add(byteIdx)
            }
            if (!noFatChain) {
                writeFatEntry(cl, 0)
            }
        }
        flushBitmapBytes(bitmapChain, bitmap, dirtyBytes)
    }

    private fun flushBitmapBytes(bitmapChain: IntArray, bitmap: ByteArray, dirtyBytes: Set<Int>) {
        if (dirtyBytes.isEmpty()) return
        val minIdx = dirtyBytes.min()
        val maxIdx = dirtyBytes.max()
        // Write contiguous range [minIdx..maxIdx] in cluster chunks
        var pos = minIdx
        val end = maxIdx + 1
        while (pos < end) {
            val clIdx = pos / clusterSize
            if (clIdx !in bitmapChain.indices) break
            val offInCl = pos % clusterSize
            val take = minOf(clusterSize - offInCl, end - pos)
            device.writeAt(clusterByteOffset(bitmapChain[clIdx]) + offInCl.toLong(), bitmap, pos, take)
            pos += take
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

    private fun buildEntrySetBytes(
        name: String,
        attrs: Int,
        firstCluster: Int,
        noFatChain: Boolean,
        dataLength: Long,
        validDataLength: Long,
        createTs: Int,
        modTs: Int,
        accTs: Int
    ): ByteArray {
        val nameEntries = (name.length + 14) / 15
        val secondaryCount = 1 + nameEntries
        val buf = ByteArray((1 + secondaryCount) * 32)

        // 0x85 File Directory Entry
        buf[0] = 0x85.toByte()
        buf[1] = secondaryCount.toByte()
        DiskCryptoEngine.writeLeUShort(buf, 4, attrs)
        DiskCryptoEngine.writeLeInt(buf, 8, createTs)
        DiskCryptoEngine.writeLeInt(buf, 12, modTs)
        DiskCryptoEngine.writeLeInt(buf, 16, accTs)

        // 0xC0 Stream Extension Directory Entry
        val sOff = 32
        buf[sOff] = 0xC0.toByte()
        val flags = if (noFatChain && firstCluster >= 2) 0x03 else 0x01
        buf[sOff + 1] = flags.toByte()
        buf[sOff + 3] = name.length.toByte()
        DiskCryptoEngine.writeLeUShort(buf, sOff + 4, computeNameHash(name))
        DiskCryptoEngine.writeLeLong(buf, sOff + 8, validDataLength)
        DiskCryptoEngine.writeLeInt(buf, sOff + 20, firstCluster)
        DiskCryptoEngine.writeLeLong(buf, sOff + 24, dataLength)

        // 0xC1 File Name Directory Entries (15 UTF-16LE chars each)
        var charIdx = 0
        for (e in 0 until nameEntries) {
            val nOff = (2 + e) * 32
            buf[nOff] = 0xC1.toByte()
            buf[nOff + 1] = 0x00
            for (c in 0 until 15) {
                val chVal = if (charIdx < name.length) name[charIdx++].code else 0
                DiskCryptoEngine.writeLeUShort(buf, nOff + 2 + c * 2, chVal)
            }
        }

        // Write exact 16-bit exFAT Entry Set Checksum at offset 2
        DiskCryptoEngine.writeLeUShort(buf, 2, computeEntrySetChecksum(buf))
        return buf
    }

    private fun computeNameHash(name: String): Int {
        var hash = 0
        for (ch in name) {
            val up = upcaseChar(ch).code
            val lo = up and 0xFF
            val hi = (up ushr 8) and 0xFF
            hash = ((((hash and 1) shl 15) or (hash ushr 1)) + lo) and 0xFFFF
            hash = ((((hash and 1) shl 15) or (hash ushr 1)) + hi) and 0xFFFF
        }
        return hash
    }

    private fun computeEntrySetChecksum(entrySet: ByteArray): Int {
        var sum = 0
        for (i in entrySet.indices) {
            if (i == 2 || i == 3) continue
            sum = ((((sum and 1) shl 15) or (sum ushr 1)) + (entrySet[i].toInt() and 0xFF)) and 0xFFFF
        }
        return sum
    }

    private fun findMatchingEntry(entries: List<ParsedEntrySet>, entryId: String, name: String): ParsedEntrySet? {
        val parts = entryId.split(":")
        val slotHint = parts.getOrNull(5)?.toIntOrNull()
        if (slotHint != null) {
            entries.firstOrNull { it.slotIndex == slotHint && it.name.equals(name, ignoreCase = true) }
                ?.let { return it }
        }
        val clusterHint = parts.getOrNull(1)?.toIntOrNull()
        if (clusterHint != null && clusterHint >= 2) {
            entries.firstOrNull { it.firstCluster == clusterHint && it.name.equals(name, ignoreCase = true) }
                ?.let { return it }
        }
        return entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }

    private fun ensureWritable() {
        if (!isWritable) {
            throw IOException("Bu exFAT disk bölümü yazılabilir değil.")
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

    private fun currentDosTimestamp(): Int {
        val cal = Calendar.getInstance(TimeZone.getDefault())
        val year = (cal.get(Calendar.YEAR) - 1980).coerceIn(0, 127)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val min = cal.get(Calendar.MINUTE)
        val sec2 = cal.get(Calendar.SECOND) / 2
        val date = (year shl 9) or (month shl 5) or day
        val time = (hour shl 11) or (min shl 5) or sec2
        return (date shl 16) or (time and 0xFFFF)
    }

    private fun dosTimestampToEpochMs(ts: Int): Long {
        if (ts == 0) return 0L
        val date = (ts ushr 16) and 0xFFFF
        val time = ts and 0xFFFF
        val year = ((date ushr 9) and 0x7F) + 1980
        val month = ((date ushr 5) and 0x0F).coerceIn(1, 12) - 1
        val day = (date and 0x1F).coerceIn(1, 31)
        val hour = (time ushr 11) and 0x1F
        val min = (time ushr 5) and 0x3F
        val sec = (time and 0x1F) * 2
        val cal = Calendar.getInstance(TimeZone.getDefault()).apply {
            set(year, month, day, hour, min, sec)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    override fun close() = Unit
}
