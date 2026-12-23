package com.example.data.sources.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class UsbPartitionTableTest {

    /**
     * Sparse in-memory [BlockDevice] capable of simulating multi-gigabyte / terabyte USB disks
     * without allocating gigabytes of RAM.
     */
    private class SparseBlockDevice(
        override val blockSize: Int,
        override val totalBlocks: Long
    ) : BlockDevice {
        private val chunks = HashMap<Long, ByteArray>()

        fun writeBytes(offset: Long, data: ByteArray) {
            var pos = offset
            var srcOff = 0
            while (srcOff < data.size) {
                val pageIdx = pos / 4096L
                val pageOff = (pos % 4096L).toInt()
                val page = chunks.getOrPut(pageIdx) { ByteArray(4096) }
                val take = minOf(4096 - pageOff, data.size - srcOff)
                System.arraycopy(data, srcOff, page, pageOff, take)
                pos += take
                srcOff += take
            }
        }

        override fun readAt(byteOffset: Long, dst: ByteArray, dstOffset: Int, length: Int): Int {
            if (byteOffset < 0L || byteOffset >= sizeBytes) return -1
            val toRead = minOf(length.toLong(), sizeBytes - byteOffset).toInt()
            var copied = 0
            var pos = byteOffset
            while (copied < toRead) {
                val pageIdx = pos / 4096L
                val pageOff = (pos % 4096L).toInt()
                val take = minOf(4096 - pageOff, toRead - copied)
                val page = chunks[pageIdx]
                if (page != null) {
                    System.arraycopy(page, pageOff, dst, dstOffset + copied, take)
                } else {
                    dst.fill(0, dstOffset + copied, dstOffset + copied + take)
                }
                pos += take
                copied += take
            }
            return copied
        }

        override fun close() = Unit
    }

    @Test
    fun `detects GPT BitLocker and APFS partitions larger than 2 GiB and exact 4 GiB`() {
        // 64 GiB disk (512B sectors) — triggers Long.toInt() overflow on 3 GiB (negative Int) and 4 GiB (0 Int)
        val totalSectors = (64L * 1024L * 1024L * 1024L) / 512L
        val dev = SparseBlockDevice(blockSize = 512, totalBlocks = totalSectors)

        // GPT Header at LBA 1
        writeGptHeader(dev, blockSize = 512L, headerOffset = 512L, entriesLba = 2L, entryCount = 4)

        // Entry 0: EFI System Partition (should be skipped)
        writeGptEntry(
            dev,
            tableOffset = 1024L,
            index = 0,
            typeGuid = byteArrayOf(
                0x28, 0x73, 0x2A, 0xC1.toByte(), 0x1F, 0xF8.toByte(), 0xD2.toByte(), 0x11,
                0xBA.toByte(), 0x4B, 0x00, 0xA0.toByte(), 0xC9.toByte(), 0x3E, 0xC9.toByte(), 0x3B
            ),
            firstLba = 2048L,
            lastLba = 2048L + 204799L,
            name = "EFI system partition"
        )
        // Entry 1: Microsoft Reserved Partition (should be skipped)
        writeGptEntry(
            dev,
            tableOffset = 1024L,
            index = 1,
            typeGuid = byteArrayOf(
                0x16, 0xE3.toByte(), 0xC9.toByte(), 0xE3.toByte(), 0x5C, 0x0B, 0xB8.toByte(), 0x4D,
                0x81.toByte(), 0x7D, 0xF9.toByte(), 0x2D, 0xF0.toByte(), 0x02, 0x15, 0xAE.toByte()
            ),
            firstLba = 206848L,
            lastLba = 239615L,
            name = "Microsoft reserved partition"
        )
        // Entry 2: 3 GiB BitLocker partition (3 GiB.toInt() == -1073741824!)
        val bitLockerStartLba = 262144L
        val threeGiBSectors = (3L * 1024L * 1024L * 1024L) / 512L
        writeGptEntry(
            dev,
            tableOffset = 1024L,
            index = 2,
            typeGuid = basicDataGuid(),
            firstLba = bitLockerStartLba,
            lastLba = bitLockerStartLba + threeGiBSectors - 1L,
            name = "BitLocker Vault"
        )
        writeBitLockerVbr(dev, bitLockerStartLba * 512L)

        // Entry 3: Exact 4 GiB APFS Encrypted partition (4 GiB.toInt() == 0!)
        val apfsStartLba = bitLockerStartLba + threeGiBSectors + 2048L
        val fourGiBSectors = (4L * 1024L * 1024L * 1024L) / 512L
        writeGptEntry(
            dev,
            tableOffset = 1024L,
            index = 3,
            typeGuid = apfsGuid(),
            firstLba = apfsStartLba,
            lastLba = apfsStartLba + fourGiBSectors - 1L,
            name = "Mac Backup"
        )
        writeApfsSuperblockMagic(dev, apfsStartLba * 512L)

        val partitions = UsbPartitionTable.scanPartitions(dev)
        assertEquals(2, partitions.size)
        assertEquals(UsbPartitionFormat.BITLOCKER, partitions[0].format)
        assertTrue(partitions[0].requiresPassword)
        assertEquals(3L * 1024L * 1024L * 1024L, partitions[0].sizeBytes)

        assertEquals(UsbPartitionFormat.APFS_ENCRYPTED, partitions[1].format)
        assertTrue(partitions[1].requiresPassword)
        assertEquals(4L * 1024L * 1024L * 1024L, partitions[1].sizeBytes)
    }

    @Test
    fun `detects 4Kn GPT and recovers from Backup GPT when Primary GPT is missing`() {
        // 32 GiB 4Kn disk (4096-byte logical sectors)
        val totalBlocks = (32L * 1024L * 1024L * 1024L) / 4096L
        val dev = SparseBlockDevice(blockSize = 4096, totalBlocks = totalBlocks)

        // Leave Primary GPT at LBA 1 empty; place Backup GPT at last LBA
        val backupHeaderLba = totalBlocks - 1L
        val backupTableLba = totalBlocks - 5L
        writeGptHeader(
            dev,
            blockSize = 4096L,
            headerOffset = backupHeaderLba * 4096L,
            entriesLba = backupTableLba,
            entryCount = 2
        )

        val partStartLba = 256L
        val partBlocks = (15L * 1024L * 1024L * 1024L) / 4096L // 15 GiB
        writeGptEntry(
            dev,
            tableOffset = backupTableLba * 4096L,
            index = 0,
            typeGuid = basicDataGuid(),
            firstLba = partStartLba,
            lastLba = partStartLba + partBlocks - 1L,
            name = "4Kn BitLocker"
        )
        writeBitLockerVbr(dev, partStartLba * 4096L)

        val partitions = UsbPartitionTable.scanPartitions(dev)
        assertEquals(1, partitions.size)
        assertEquals(UsbPartitionFormat.BITLOCKER, partitions[0].format)
        assertEquals(partStartLba * 4096L, partitions[0].startByteOffset)
        assertEquals(15L * 1024L * 1024L * 1024L, partitions[0].sizeBytes)
    }

    @Test
    fun `detects MBR primary and Extended EBR logical partitions larger than 2 GiB`() {
        val totalSectors = (128L * 1024L * 1024L * 1024L) / 512L
        val dev = SparseBlockDevice(blockSize = 512, totalBlocks = totalSectors)

        val mbr = ByteArray(512)
        mbr[510] = 0x55
        mbr[511] = 0xAA.toByte()

        // Primary 1: 30 GiB MBR APFS partition (type 0xAF)
        val p1Start = 2048L
        val p1Sectors = (30L * 1024L * 1024L * 1024L) / 512L
        writeMbrEntry(mbr, 0, type = 0xAF, startLba = p1Start, sectorCount = p1Sectors)
        writeApfsSuperblockMagic(dev, p1Start * 512L)

        // Primary 2: Extended partition (0x0F) containing 2 logical partitions via EBR chain
        val extBase = p1Start + p1Sectors + 2048L
        val extSectors = (60L * 1024L * 1024L * 1024L) / 512L
        writeMbrEntry(mbr, 1, type = 0x0F, startLba = extBase, sectorCount = extSectors)
        dev.writeBytes(0L, mbr)

        // EBR 1 at extBase: logical BitLocker (15 GiB) + link to EBR 2
        val log1RelStart = 2048L
        val log1Sectors = (15L * 1024L * 1024L * 1024L) / 512L
        val ebr2RelFromExtBase = log1RelStart + log1Sectors + 2048L
        val ebr1 = ByteArray(512).apply {
            this[510] = 0x55
            this[511] = 0xAA.toByte()
            writeMbrEntry(this, 0, type = 0x07, startLba = log1RelStart, sectorCount = log1Sectors)
            writeMbrEntry(this, 1, type = 0x05, startLba = ebr2RelFromExtBase, sectorCount = (20L * 1024L * 1024L * 1024L) / 512L)
        }
        dev.writeBytes(extBase * 512L, ebr1)
        writeBitLockerVbr(dev, (extBase + log1RelStart) * 512L)

        // EBR 2: logical exFAT (19 GiB)
        val ebr2Lba = extBase + ebr2RelFromExtBase
        val log2RelStart = 2048L
        val log2Sectors = (19L * 1024L * 1024L * 1024L) / 512L
        val ebr2 = ByteArray(512).apply {
            this[510] = 0x55
            this[511] = 0xAA.toByte()
            writeMbrEntry(this, 0, type = 0x07, startLba = log2RelStart, sectorCount = log2Sectors)
        }
        dev.writeBytes(ebr2Lba * 512L, ebr2)
        writeExfatVbr(dev, (ebr2Lba + log2RelStart) * 512L)

        val partitions = UsbPartitionTable.scanPartitions(dev)
        assertEquals(3, partitions.size)
        assertEquals(UsbPartitionFormat.APFS_ENCRYPTED, partitions[0].format)
        assertEquals(UsbPartitionFormat.BITLOCKER, partitions[1].format)
        assertEquals(UsbPartitionFormat.EXFAT, partitions[2].format)
    }

    @Test
    fun `detects Apple Partition Map and Superfloppy BitLocker To Go exFAT`() {
        // 1. Apple Partition Map (APM)
        val apmDev = SparseBlockDevice(blockSize = 512, totalBlocks = (16L * 1024L * 1024L * 1024L) / 512L)
        val ddr = ByteArray(512).apply {
            this[0] = 0x45 // 'E'
            this[1] = 0x52 // 'R'
            this[2] = 0x02 // 512 BE
            this[3] = 0x00
        }
        apmDev.writeBytes(0L, ddr)
        writeApmEntry(apmDev, index = 1, mapCount = 2, startBlk = 1, blkCount = 63, name = "Apple", type = "Apple_partition_map")
        val dataStart = 64L
        val dataBlocks = (7L * 1024L * 1024L * 1024L) / 512L
        writeApmEntry(apmDev, index = 2, mapCount = 2, startBlk = dataStart, blkCount = dataBlocks, name = "Archive", type = "Apple_APFS")
        writeApfsSuperblockMagic(apmDev, dataStart * 512L)

        val apmParts = UsbPartitionTable.scanPartitions(apmDev)
        assertEquals(1, apmParts.size)
        assertEquals(UsbPartitionFormat.APFS_ENCRYPTED, apmParts[0].format)
        assertEquals("Archive", apmParts[0].name)

        // 2. Superfloppy BitLocker To Go over exFAT (offset 11 is 0, offset 108 has sector shift 9, GUID-based FVE pointer)
        val sfDev = SparseBlockDevice(blockSize = 512, totalBlocks = (31L * 1024L * 1024L * 1024L) / 512L)
        val vbr = ByteArray(512).apply {
            System.arraycopy("-FVE-FS-".toByteArray(StandardCharsets.US_ASCII), 0, this, 3, 8)
            this[108] = 9 // exFAT 2^9 = 512 bytes/sector
            this[510] = 0x55
            this[511] = 0xAA.toByte()
            // Write BitLocker To Go Win7+ GUID at offset 0x180 followed by FVE metadata offset at 0x190
            val guid = byteArrayOf(
                0x3B, 0xD6.toByte(), 0x67, 0x49, 0x29, 0x2E, 0xD8.toByte(), 0x4A,
                0x83.toByte(), 0x99.toByte(), 0xF6.toByte(), 0xA3.toByte(), 0x39, 0xE3.toByte(), 0xD0.toByte(), 0x01
            )
            System.arraycopy(guid, 0, this, 0x180, 16)
            ByteBuffer.wrap(this, 0x190, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(65536L)
        }
        sfDev.writeBytes(0L, vbr)

        // Write minimal FVE metadata header at offset 65536
        val fveMeta = ByteArray(512).apply {
            System.arraycopy("-FVE-FS-".toByteArray(StandardCharsets.US_ASCII), 0, this, 0, 8)
            ByteBuffer.wrap(this, 8, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(32) // 32 * 16 = 512 bytes
            ByteBuffer.wrap(this, 10, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(2) // version 2
            ByteBuffer.wrap(this, 64, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(48) // usedMetaSize
            ByteBuffer.wrap(this, 64 + 32, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(0x8004.toShort()) // XTS-AES-128
        }
        sfDev.writeBytes(65536L, fveMeta)

        val sfParts = UsbPartitionTable.scanPartitions(sfDev)
        assertEquals(1, sfParts.size)
        assertEquals(UsbPartitionFormat.BITLOCKER, sfParts[0].format)
        assertEquals("BitLocker (AES-128-XTS)", sfParts[0].details)
    }

    private fun writeGptHeader(
        dev: SparseBlockDevice,
        blockSize: Long,
        headerOffset: Long,
        entriesLba: Long,
        entryCount: Int
    ) {
        val hdr = ByteArray(512)
        System.arraycopy("EFI PART".toByteArray(StandardCharsets.US_ASCII), 0, hdr, 0, 8)
        ByteBuffer.wrap(hdr, 72, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(entriesLba)
        ByteBuffer.wrap(hdr, 80, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(entryCount)
        ByteBuffer.wrap(hdr, 84, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(128)
        dev.writeBytes(headerOffset, hdr)
    }

    private fun writeGptEntry(
        dev: SparseBlockDevice,
        tableOffset: Long,
        index: Int,
        typeGuid: ByteArray,
        firstLba: Long,
        lastLba: Long,
        name: String
    ) {
        val entry = ByteArray(128)
        System.arraycopy(typeGuid, 0, entry, 0, 16)
        ByteBuffer.wrap(entry, 32, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(firstLba)
        ByteBuffer.wrap(entry, 40, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(lastLba)
        val nameBytes = name.toByteArray(Charsets.UTF_16LE)
        System.arraycopy(nameBytes, 0, entry, 56, minOf(nameBytes.size, 72))
        dev.writeBytes(tableOffset + index * 128L, entry)
    }

    private fun writeMbrEntry(mbr: ByteArray, slot: Int, type: Int, startLba: Long, sectorCount: Long) {
        val off = 446 + slot * 16
        mbr[off + 4] = type.toByte()
        ByteBuffer.wrap(mbr, off + 8, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(startLba.toInt())
        ByteBuffer.wrap(mbr, off + 12, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(sectorCount.toInt())
    }

    private fun writeApmEntry(
        dev: SparseBlockDevice,
        index: Int,
        mapCount: Int,
        startBlk: Long,
        blkCount: Long,
        name: String,
        type: String
    ) {
        val entry = ByteArray(512)
        entry[0] = 0x50 // 'P'
        entry[1] = 0x4D // 'M'
        ByteBuffer.wrap(entry, 4, 4).order(ByteOrder.BIG_ENDIAN).putInt(mapCount)
        ByteBuffer.wrap(entry, 8, 4).order(ByteOrder.BIG_ENDIAN).putInt(startBlk.toInt())
        ByteBuffer.wrap(entry, 12, 4).order(ByteOrder.BIG_ENDIAN).putInt(blkCount.toInt())
        val nameBytes = name.toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(nameBytes, 0, entry, 16, minOf(nameBytes.size, 31))
        val typeBytes = type.toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(typeBytes, 0, entry, 48, minOf(typeBytes.size, 31))
        dev.writeBytes(index * 512L, entry)
    }

    private fun writeBitLockerVbr(dev: SparseBlockDevice, offset: Long) {
        val vbr = ByteArray(512)
        System.arraycopy("-FVE-FS-".toByteArray(StandardCharsets.US_ASCII), 0, vbr, 3, 8)
        ByteBuffer.wrap(vbr, 11, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(512)
        vbr[510] = 0x55
        vbr[511] = 0xAA.toByte()
        dev.writeBytes(offset, vbr)
    }

    private fun writeExfatVbr(dev: SparseBlockDevice, offset: Long) {
        val vbr = ByteArray(512)
        System.arraycopy("EXFAT   ".toByteArray(StandardCharsets.US_ASCII), 0, vbr, 3, 8)
        vbr[510] = 0x55
        vbr[511] = 0xAA.toByte()
        dev.writeBytes(offset, vbr)
    }

    private fun writeApfsSuperblockMagic(dev: SparseBlockDevice, offset: Long) {
        val blk = ByteArray(512)
        System.arraycopy("NXSB".toByteArray(StandardCharsets.US_ASCII), 0, blk, 32, 4)
        dev.writeBytes(offset, blk)
    }

    private fun apfsGuid(): ByteArray = byteArrayOf(
        0xEF.toByte(), 0x57, 0x34, 0x7C, 0x00, 0x00, 0xAA.toByte(), 0x11,
        0xAA.toByte(), 0x11, 0x00, 0x30, 0x65, 0x43, 0xEC.toByte(), 0xAC.toByte()
    )

    private fun basicDataGuid(): ByteArray = byteArrayOf(
        0xA2.toByte(), 0xA0.toByte(), 0xD0.toByte(), 0xEB.toByte(), 0xE5.toByte(), 0xB9.toByte(), 0x33, 0x44,
        0x87.toByte(), 0xC0.toByte(), 0x68, 0xB6.toByte(), 0xB7.toByte(), 0x26, 0x99.toByte(), 0xC7.toByte()
    )
}
