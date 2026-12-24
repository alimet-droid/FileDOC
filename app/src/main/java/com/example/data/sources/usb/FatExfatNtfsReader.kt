package com.example.data.sources.usb

import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin read-only exFAT, FAT32, and NTFS filesystem readers operating over any [BlockDevice]
 * (including decrypted BitLocker To Go partitions and raw USB Host Mass Storage partitions).
 */
object FatExfatNtfsReader {

    @Throws(IOException::class)
    fun open(
        device: BlockDevice,
        fallbackName: String,
        formatPrefix: String = ""
    ): VirtualUsbFileSystem {
        val boot = device.readExact(0L, 512)
        val oem = String(boot, 3, 8, StandardCharsets.US_ASCII)
        return when {
            oem == "EXFAT   " -> ExFatReadWriteFileSystem(device, boot, fallbackName, "${formatPrefix}exFAT")
            oem == "NTFS    " -> NtfsFileSystem(device, boot, fallbackName, "${formatPrefix}NTFS")
            String(boot, 82, 5, StandardCharsets.US_ASCII) == "FAT32" -> {
                Fat32ReadWriteFileSystem(device, boot, fallbackName, "${formatPrefix}FAT32")
            }
            else -> throw IOException("Çözülen diskte desteklenen bir dosya sistemi (exFAT / FAT32 / NTFS) bulunamadı.")
        }
    }

    // -------------------------------------------------------------------------
    // NTFS Read-Only Filesystem (MFT + Index Root/Allocation + Non-Resident Data Runs)
    // -------------------------------------------------------------------------
    private class NtfsFileSystem(
        private val device: BlockDevice,
        boot: ByteArray,
        fallbackName: String,
        override val formatLabel: String
    ) : VirtualUsbFileSystem {
        private val bytesPerSector = DiskCryptoEngine.readLeUShort(boot, 11).coerceAtLeast(512)
        private val sectorsPerCluster = (boot[13].toInt() and 0xFF).coerceAtLeast(1)
        private val clusterSize = bytesPerSector * sectorsPerCluster
        private val mftStartCluster = DiskCryptoEngine.readLeLong(boot, 48)
        private val rawRecordSize = boot[64].toInt()
        private val mftRecordSize = if (rawRecordSize > 0) rawRecordSize * clusterSize else (1 shl (-rawRecordSize))
        private val mftBaseOffset = mftStartCluster * clusterSize.toLong()

        override val volumeName: String = fallbackName
        override val rootDirectoryId: String = "5" // NTFS root directory MFT record is always 5

        private data class DataRun(val lcn: Long, val clusterCount: Long)

        private fun readMftRecord(recordNumber: Long): ByteArray {
            val rec = device.readExact(mftBaseOffset + recordNumber * mftRecordSize.toLong(), mftRecordSize)
            if (String(rec, 0, 4, StandardCharsets.US_ASCII) != "FILE") {
                throw IOException("Geçersiz NTFS MFT kaydı (#$recordNumber)")
            }
            applyUpdateSequenceFixup(rec, bytesPerSector)
            return rec
        }

        private fun applyUpdateSequenceFixup(buf: ByteArray, sectorSize: Int) {
            val usaOffset = DiskCryptoEngine.readLeUShort(buf, 4)
            val usaCount = DiskCryptoEngine.readLeUShort(buf, 6)
            if (usaOffset <= 0 || usaCount <= 1 || usaOffset + usaCount * 2 > buf.size) return
            for (i in 1 until usaCount) {
                val secEnd = i * sectorSize - 2
                if (secEnd + 2 <= buf.size) {
                    buf[secEnd] = buf[usaOffset + i * 2]
                    buf[secEnd + 1] = buf[usaOffset + i * 2 + 1]
                }
            }
        }

        override fun listDirectory(directoryId: String): List<VirtualUsbEntry> {
            val dirMft = directoryId.toLongOrNull() ?: 5L
            val rec = readMftRecord(dirMft)
            val childMap = LinkedHashMap<Long, VirtualUsbEntry>()

            // Parse $INDEX_ROOT (0x90) and $INDEX_ALLOCATION (0xA0)
            iterateAttributes(rec) { type, nonResident, attrOff, attrLen ->
                when (type) {
                    0x90 -> if (!nonResident) {
                        val contentOff = attrOff + DiskCryptoEngine.readLeUShort(rec, attrOff + 20)
                        val entriesStart = contentOff + 16 + DiskCryptoEngine.readLeInt(rec, contentOff + 16)
                        val entriesEnd = contentOff + 16 + DiskCryptoEngine.readLeInt(rec, contentOff + 20)
                        parseIndexEntries(rec, entriesStart, entriesEnd.coerceAtMost(attrOff + attrLen), directoryId, childMap)
                    }
                    0xA0 -> if (nonResident) {
                        val runsOff = attrOff + DiskCryptoEngine.readLeUShort(rec, attrOff + 32)
                        val runs = decodeDataRuns(rec, runsOff, attrOff + attrLen)
                        val blockSize = 4096
                        for (run in runs) {
                            if (run.lcn <= 0L) continue
                            val runByteLen = (run.clusterCount * clusterSize.toLong())
                                .coerceIn(0L, 8L * 1024L * 1024L).toInt()
                            if (runByteLen < blockSize) continue
                            val runBytes = device.readExact(run.lcn * clusterSize.toLong(), runByteLen)
                            var blkPos = 0
                            while (blkPos + blockSize <= runBytes.size) {
                                val blk = runBytes.copyOfRange(blkPos, blkPos + blockSize)
                                if (String(blk, 0, 4, StandardCharsets.US_ASCII) == "INDX") {
                                    applyUpdateSequenceFixup(blk, bytesPerSector)
                                    val entriesStart = 24 + DiskCryptoEngine.readLeInt(blk, 24)
                                    val entriesEnd = 24 + DiskCryptoEngine.readLeInt(blk, 28)
                                    parseIndexEntries(blk, entriesStart, entriesEnd.coerceAtMost(blk.size), directoryId, childMap)
                                }
                                blkPos += blockSize
                            }
                        }
                    }
                }
            }
            return childMap.values.toList()
        }

        private fun parseIndexEntries(
            buf: ByteArray,
            start: Int,
            end: Int,
            parentDirId: String,
            out: MutableMap<Long, VirtualUsbEntry>
        ) {
            var pos = start
            while (pos + 16 <= end) {
                val mftRef = DiskCryptoEngine.readLeLong(buf, pos) and 0x0000FFFFFFFFFFFFL
                val entryLen = DiskCryptoEngine.readLeUShort(buf, pos + 8)
                val keyLen = DiskCryptoEngine.readLeUShort(buf, pos + 10)
                val flags = DiskCryptoEngine.readLeInt(buf, pos + 12)
                if (entryLen < 16 || pos + entryLen > end) break
                if ((flags and 0x02) != 0) break // Last entry marker

                if (keyLen >= 66 && mftRef >= 16L) {
                    val fnOff = pos + 16
                    val fileSize = DiskCryptoEngine.readLeLong(buf, fnOff + 48)
                    val fileAttrs = DiskCryptoEngine.readLeInt(buf, fnOff + 56)
                    val nameLen = buf[fnOff + 64].toInt() and 0xFF
                    val nameSpace = buf[fnOff + 65].toInt() and 0xFF
                    if (fnOff + 66 + nameLen * 2 <= pos + entryLen) {
                        val name = String(buf, fnOff + 66, nameLen * 2, Charsets.UTF_16LE)
                        if (!name.startsWith("$") && !name.startsWith("._") && name != "." && name != "..") {
                            val isDir = (fileAttrs and 0x10000000) != 0
                            // Prefer Win32/POSIX long names over DOS 8.3 names (namespace == 2)
                            if (nameSpace != 2 || !out.containsKey(mftRef)) {
                                out[mftRef] = VirtualUsbEntry(
                                    id = mftRef.toString(),
                                    name = name,
                                    isDirectory = isDir,
                                    sizeBytes = fileSize,
                                    modifiedEpochMs = 0L,
                                    parentId = parentDirId
                                )
                            }
                        }
                    }
                }
                pos += entryLen
            }
        }

        override fun openFile(entryId: String): VirtualUsbFileHandle {
            val mftNum = entryId.toLongOrNull() ?: throw IOException("Geçersiz NTFS MFT kaydı.")
            val rec = readMftRecord(mftNum)

            var residentBytes: ByteArray? = null
            var nonResidentSize = 0L
            var dataRuns: List<DataRun> = emptyList()

            iterateAttributes(rec) { type, nonResident, attrOff, attrLen ->
                val nameLen = rec[attrOff + 9].toInt() and 0xFF
                if (type == 0x80 && nameLen == 0) { // Unnamed $DATA attribute
                    if (!nonResident) {
                        val valLen = DiskCryptoEngine.readLeInt(rec, attrOff + 16)
                        val valOff = attrOff + DiskCryptoEngine.readLeUShort(rec, attrOff + 20)
                        if (valOff + valLen <= rec.size) {
                            residentBytes = rec.copyOfRange(valOff, valOff + valLen)
                        }
                    } else {
                        nonResidentSize = DiskCryptoEngine.readLeLong(rec, attrOff + 48)
                        val runsOff = attrOff + DiskCryptoEngine.readLeUShort(rec, attrOff + 32)
                        dataRuns = decodeDataRuns(rec, runsOff, attrOff + attrLen)
                    }
                }
            }

            residentBytes?.let { bytes ->
                return object : VirtualUsbFileHandle {
                    override val sizeBytes: Long = bytes.size.toLong()
                    override fun readAt(offset: Long, dst: ByteArray, dstOffset: Int, length: Int): Int {
                        if (offset < 0L || offset >= sizeBytes || length <= 0) return -1
                        val take = minOf(length.toLong(), sizeBytes - offset).toInt()
                        System.arraycopy(bytes, offset.toInt(), dst, dstOffset, take)
                        return take
                    }
                    override fun close() = Unit
                }
            }

            return object : VirtualUsbFileHandle {
                override val sizeBytes: Long = nonResidentSize
                override fun readAt(offset: Long, dst: ByteArray, dstOffset: Int, length: Int): Int {
                    if (offset < 0L || offset >= sizeBytes || length <= 0) return -1
                    val toRead = minOf(length.toLong(), sizeBytes - offset).toInt()
                    var copied = 0
                    var pos = offset

                    while (copied < toRead) {
                        var runStart = 0L
                        var found: DataRun? = null
                        for (r in dataRuns) {
                            val rBytes = r.clusterCount * clusterSize.toLong()
                            if (pos >= runStart && pos < runStart + rBytes) {
                                found = r
                                break
                            }
                            runStart += rBytes
                        }
                        val run = found ?: break
                        val offInRun = pos - runStart
                        val avail = (run.clusterCount * clusterSize.toLong() - offInRun)
                            .coerceAtMost((toRead - copied).toLong()).toInt()
                        if (run.lcn < 0L) {
                            dst.fill(0, dstOffset + copied, dstOffset + copied + avail)
                            copied += avail
                            pos += avail
                        } else {
                            val n = device.readAt(run.lcn * clusterSize.toLong() + offInRun, dst, dstOffset + copied, avail)
                            if (n <= 0) break
                            copied += n
                            pos += n
                        }
                    }
                    return copied
                }
                override fun close() = Unit
            }
        }

        private fun iterateAttributes(
            rec: ByteArray,
            block: (type: Int, nonResident: Boolean, attrOff: Int, attrLen: Int) -> Unit
        ) {
            var pos = DiskCryptoEngine.readLeUShort(rec, 20)
            while (pos + 16 <= rec.size) {
                val type = DiskCryptoEngine.readLeInt(rec, pos)
                if (type == -1 || type == 0) break
                val len = DiskCryptoEngine.readLeInt(rec, pos + 4)
                if (len <= 0 || pos + len > rec.size) break
                val nonResident = rec[pos + 8].toInt() != 0
                block(type, nonResident, pos, len)
                pos += len
            }
        }

        private fun decodeDataRuns(buf: ByteArray, start: Int, end: Int): List<DataRun> {
            val runs = mutableListOf<DataRun>()
            var pos = start
            var currentLcn = 0L
            while (pos < end) {
                val header = buf[pos++].toInt() and 0xFF
                if (header == 0) break
                val lenBytes = header and 0x0F
                val offBytes = (header ushr 4) and 0x0F
                if (pos + lenBytes + offBytes > end) break

                var clusterCount = 0L
                for (i in 0 until lenBytes) {
                    clusterCount = clusterCount or ((buf[pos++].toLong() and 0xFFL) shl (i * 8))
                }
                if (offBytes == 0) {
                    runs.add(DataRun(-1L, clusterCount)) // Sparse run
                } else {
                    var delta = 0L
                    for (i in 0 until offBytes) {
                        delta = delta or ((buf[pos++].toLong() and 0xFFL) shl (i * 8))
                    }
                    // Sign-extend delta
                    val signBit = 1L shl (offBytes * 8 - 1)
                    if ((delta and signBit) != 0L) {
                        delta = delta or (-1L shl (offBytes * 8))
                    }
                    currentLcn += delta
                    runs.add(DataRun(currentLcn, clusterCount))
                }
            }
            return runs
        }

        override fun close() = Unit
    }

    internal class ClusterChainFileHandle(
        private val device: BlockDevice,
        private val chain: IntArray,
        private val clusterSize: Int,
        override val sizeBytes: Long,
        private val clusterToByteOffset: (Int) -> Long
    ) : VirtualUsbFileHandle {
        override fun readAt(offset: Long, dst: ByteArray, dstOffset: Int, length: Int): Int {
            if (offset < 0L || offset >= sizeBytes || length <= 0) return -1
            val toRead = minOf(length.toLong(), sizeBytes - offset).toInt()
            var copied = 0
            var pos = offset
            while (copied < toRead) {
                val clusterIndex = (pos / clusterSize).toInt()
                if (clusterIndex !in chain.indices) break
                val offInCluster = (pos % clusterSize).toInt()
                val take = minOf(clusterSize - offInCluster, toRead - copied)
                val n = device.readAt(
                    byteOffset = clusterToByteOffset(chain[clusterIndex]) + offInCluster.toLong(),
                    dst = dst,
                    dstOffset = dstOffset + copied,
                    length = take
                )
                if (n <= 0) break
                copied += n
                pos += n
            }
            return copied
        }

        override fun close() = Unit
    }
}
