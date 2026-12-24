package com.example.data.sources.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.charset.StandardCharsets

class FatExfatWriteTest {

    /** In-memory writable [BlockDevice] simulating a raw USB partition. */
    private class InMemoryBlockDevice(
        val data: ByteArray,
        override val blockSize: Int = 512,
        override val isWritable: Boolean = true
    ) : BlockDevice {
        override val totalBlocks: Long = (data.size / blockSize).toLong()
        var flushCount: Int = 0

        override fun readAt(byteOffset: Long, dst: ByteArray, dstOffset: Int, length: Int): Int {
            if (byteOffset < 0 || byteOffset >= sizeBytes || length <= 0) return 0
            val avail = minOf(length.toLong(), sizeBytes - byteOffset).toInt()
            System.arraycopy(data, byteOffset.toInt(), dst, dstOffset, avail)
            return avail
        }

        override fun writeAt(byteOffset: Long, src: ByteArray, srcOffset: Int, length: Int) {
            if (!isWritable) throw IOException("Read-only device")
            if (byteOffset < 0 || byteOffset + length > sizeBytes) {
                throw IOException("Write out of bounds: $byteOffset + $length > $sizeBytes")
            }
            System.arraycopy(src, srcOffset, data, byteOffset.toInt(), length)
        }

        override fun flush() {
            flushCount++
        }

        override fun close() = Unit
    }

    /** Formats a minimal valid exFAT image in memory (512B sectors, 4096B clusters, 64 clusters). */
    private fun createExFatImage(): InMemoryBlockDevice {
        val sectorSize = 512
        val sectorsPerCluster = 8 // 4096 B cluster
        val clusterSize = sectorSize * sectorsPerCluster
        val fatOffsetSectors = 24
        val fatLengthSectors = 8
        val heapOffsetSectors = 32
        val clusterCount = 64
        val totalSectors = heapOffsetSectors + clusterCount * sectorsPerCluster
        val img = ByteArray(totalSectors * sectorSize)

        // Boot sector
        img[0] = 0xEB.toByte(); img[1] = 0x76; img[2] = 0x90.toByte()
        System.arraycopy("EXFAT   ".toByteArray(StandardCharsets.US_ASCII), 0, img, 3, 8)
        DiskCryptoEngine.writeLeLong(img, 72, totalSectors.toLong())
        DiskCryptoEngine.writeLeInt(img, 80, fatOffsetSectors)
        DiskCryptoEngine.writeLeInt(img, 84, fatLengthSectors)
        DiskCryptoEngine.writeLeInt(img, 88, heapOffsetSectors)
        DiskCryptoEngine.writeLeInt(img, 92, clusterCount)
        DiskCryptoEngine.writeLeInt(img, 96, 4) // Root directory at cluster 4
        img[108] = 9 // 2^9 = 512 bytes/sector
        img[109] = 3 // 2^3 = 8 sectors/cluster
        img[110] = 1 // 1 FAT
        img[510] = 0x55; img[511] = 0xAA.toByte()

        val fatOffsetBytes = fatOffsetSectors * sectorSize
        val heapOffsetBytes = heapOffsetSectors * sectorSize
        // FAT entries 0, 1 (media), 2 (bitmap), 3 (upcase), 4 (root)
        DiskCryptoEngine.writeLeInt(img, fatOffsetBytes + 0, 0xFFFFFFF8.toInt())
        DiskCryptoEngine.writeLeInt(img, fatOffsetBytes + 4, 0xFFFFFFFF.toInt())
        DiskCryptoEngine.writeLeInt(img, fatOffsetBytes + 8, 0xFFFFFFFF.toInt())  // cluster 2: bitmap
        DiskCryptoEngine.writeLeInt(img, fatOffsetBytes + 12, 0xFFFFFFFF.toInt()) // cluster 3: upcase
        DiskCryptoEngine.writeLeInt(img, fatOffsetBytes + 16, 0xFFFFFFFF.toInt()) // cluster 4: root

        // Allocation Bitmap at cluster 2: mark clusters 2, 3, 4 allocated (bits 0, 1, 2 -> 0x07)
        val bitmapOff = heapOffsetBytes + (2 - 2) * clusterSize
        img[bitmapOff] = 0x07

        // Root directory at cluster 4
        val rootOff = heapOffsetBytes + (4 - 2) * clusterSize
        // Slot 0: Volume Label (0x83) "USBEXFAT"
        img[rootOff] = 0x83.toByte()
        img[rootOff + 1] = 8
        "USBEXFAT".forEachIndexed { idx, ch ->
            DiskCryptoEngine.writeLeUShort(img, rootOff + 2 + idx * 2, ch.code)
        }
        // Slot 1: Allocation Bitmap (0x81) at cluster 2, size = 8 bytes (64 bits)
        val s1 = rootOff + 32
        img[s1] = 0x81.toByte()
        DiskCryptoEngine.writeLeInt(img, s1 + 20, 2)
        DiskCryptoEngine.writeLeLong(img, s1 + 24, 8L)

        return InMemoryBlockDevice(img)
    }

    /** Formats a minimal valid FAT32 image in memory (512B sectors, 4096B clusters, 2 FATs, 64 clusters). */
    private fun createFat32Image(): InMemoryBlockDevice {
        val sectorSize = 512
        val sectorsPerCluster = 8
        val reservedSectors = 32
        val numFats = 2
        val fatSizeSectors = 4
        val dataStartSectors = reservedSectors + numFats * fatSizeSectors
        val totalClusters = 64
        val totalSectors = dataStartSectors + totalClusters * sectorsPerCluster
        val img = ByteArray(totalSectors * sectorSize)

        img[0] = 0xEB.toByte(); img[1] = 0x58; img[2] = 0x90.toByte()
        System.arraycopy("MSDOS5.0".toByteArray(StandardCharsets.US_ASCII), 0, img, 3, 8)
        DiskCryptoEngine.writeLeUShort(img, 11, sectorSize)
        img[13] = sectorsPerCluster.toByte()
        DiskCryptoEngine.writeLeUShort(img, 14, reservedSectors)
        img[16] = numFats.toByte()
        DiskCryptoEngine.writeLeInt(img, 32, totalSectors)
        DiskCryptoEngine.writeLeInt(img, 36, fatSizeSectors)
        DiskCryptoEngine.writeLeInt(img, 44, 2) // Root cluster = 2
        DiskCryptoEngine.writeLeUShort(img, 48, 1) // FSInfo sector = 1
        System.arraycopy("USBFAT32   ".toByteArray(StandardCharsets.US_ASCII), 0, img, 71, 11)
        System.arraycopy("FAT32   ".toByteArray(StandardCharsets.US_ASCII), 0, img, 82, 8)
        img[510] = 0x55; img[511] = 0xAA.toByte()

        // FSInfo sector (sector 1)
        val fsInfoOff = sectorSize
        DiskCryptoEngine.writeLeInt(img, fsInfoOff, 0x41615252)
        DiskCryptoEngine.writeLeInt(img, fsInfoOff + 484, 0x61417272)
        DiskCryptoEngine.writeLeInt(img, fsInfoOff + 488, totalClusters - 1)
        DiskCryptoEngine.writeLeInt(img, fsInfoOff + 492, 3)
        DiskCryptoEngine.writeLeInt(img, fsInfoOff + 508, 0xAA550000.toInt())

        // Initialize both FATs: entries 0, 1, 2 (root EOC)
        for (f in 0 until numFats) {
            val fatOff = (reservedSectors + f * fatSizeSectors) * sectorSize
            DiskCryptoEngine.writeLeInt(img, fatOff + 0, 0x0FFFFFF8)
            DiskCryptoEngine.writeLeInt(img, fatOff + 4, 0x0FFFFFFF)
            DiskCryptoEngine.writeLeInt(img, fatOff + 8, 0x0FFFFFFF) // cluster 2: root
        }

        return InMemoryBlockDevice(img)
    }

    private fun readAll(fs: VirtualUsbFileSystem, entryId: String): ByteArray {
        return fs.openFile(entryId).use { handle ->
            val out = ByteArray(handle.sizeBytes.toInt())
            var off = 0
            while (off < out.size) {
                val n = handle.readAt(off.toLong(), out, off, out.size - off)
                if (n <= 0) break
                off += n
            }
            out
        }
    }

    @Test
    fun exFat_fullReadWriteLifecycleCreatePasteRenameMoveUpdateAndRecursiveDelete() {
        val dev = createExFatImage()
        val fs = FatExfatNtfsReader.open(dev, "Disk")
        assertTrue(fs.isWritable)
        assertEquals("USBEXFAT", fs.volumeName)
        assertTrue(fs.listDirectory(fs.rootDirectoryId).isEmpty())

        // 1. Create a multi-cluster file (> 4096 bytes) with Turkish Unicode name
        val payload1 = ByteArray(10_500) { ((it * 13 + 7) and 0xFF).toByte() }
        val file1 = fs.createFile(fs.rootDirectoryId, "Şifreli Rapor 2026.pdf", payload1)
        assertEquals("Şifreli Rapor 2026.pdf", file1.name)
        assertEquals(payload1.size.toLong(), file1.sizeBytes)
        assertArrayEquals(payload1, readAll(fs, file1.id))

        // 2. Duplicate paste into same directory -> auto-deduplicated name
        val file1Copy = fs.createFile(fs.rootDirectoryId, "Şifreli Rapor 2026.pdf", payload1)
        assertEquals("Şifreli Rapor 2026 (1).pdf", file1Copy.name)
        assertArrayEquals(payload1, readAll(fs, file1Copy.id))

        // 3. Update file content (shrink and verify)
        val updatedPayload = "Güncellenmiş içerik!".toByteArray(Charsets.UTF_8)
        val updatedEntry = fs.updateFileContent(fs.rootDirectoryId, file1.id, file1.name, updatedPayload)
        assertEquals(updatedPayload.size.toLong(), updatedEntry.sizeBytes)
        assertArrayEquals(updatedPayload, readAll(fs, updatedEntry.id))

        // 4. Create subfolder and move file into subfolder
        val folder = fs.createDirectory(fs.rootDirectoryId, "Belgelerim")
        assertTrue(folder.isDirectory)
        val moved = fs.moveEntry(fs.rootDirectoryId, updatedEntry.id, updatedEntry.name, folder.id)
        assertEquals("Şifreli Rapor 2026.pdf", moved.name)
        assertArrayEquals(updatedPayload, readAll(fs, moved.id))
        assertTrue(fs.listDirectory(fs.rootDirectoryId).none { it.name == "Şifreli Rapor 2026.pdf" })
        assertEquals(1, fs.listDirectory(folder.id).size)

        // 5. Rename file inside subfolder
        val renamed = fs.renameEntry(folder.id, moved.id, moved.name, "Son_Rapor.txt")
        assertEquals("Son_Rapor.txt", renamed.name)
        assertArrayEquals(updatedPayload, readAll(fs, renamed.id))

        // 6. Remount from raw bytes to verify on-disk persistence!
        val remounted = FatExfatNtfsReader.open(dev, "Disk")
        val remountedFolder = remounted.listDirectory(remounted.rootDirectoryId).firstOrNull { it.name == "Belgelerim" }
        assertNotNull(remountedFolder)
        val remountedFile = remounted.listDirectory(remountedFolder!!.id).firstOrNull { it.name == "Son_Rapor.txt" }
        assertNotNull(remountedFile)
        assertArrayEquals(updatedPayload, readAll(remounted, remountedFile!!.id))

        // 7. Recursive delete of folder + delete remaining copy -> bitmap returns to initial 0x07 (only clusters 2,3,4 allocated)
        remounted.deleteEntry(remounted.rootDirectoryId, remountedFolder.id, remountedFolder.name)
        remounted.deleteEntry(remounted.rootDirectoryId, file1Copy.id, file1Copy.name)
        assertTrue(remounted.listDirectory(remounted.rootDirectoryId).isEmpty())

        // Verify allocation bitmap byte 0 is back to 0x07 (clusters 2, 3, 4 only) and remaining bytes are 0
        val bitmapOff = 32 * 512
        assertEquals(0x07, dev.data[bitmapOff].toInt() and 0xFF)
        for (i in 1 until 8) {
            assertEquals(0, dev.data[bitmapOff + i].toInt() and 0xFF)
        }
        assertTrue(dev.flushCount > 0)
    }

    @Test
    fun fat32_fullReadWriteLifecycleLfnSubdirMoveRenameUpdateAndDelete() {
        val dev = createFat32Image()
        val fs = FatExfatNtfsReader.open(dev, "Disk")
        assertTrue(fs.isWritable)
        assertEquals("USBFAT32", fs.volumeName)
        assertTrue(fs.listDirectory(fs.rootDirectoryId).isEmpty())

        // 1. Create a multi-cluster file with Turkish Long File Name
        val payload = ByteArray(9_000) { ((it * 17 + 3) and 0xFF).toByte() }
        val file1 = fs.createFile(fs.rootDirectoryId, "Şifreli Video Notları.txt", payload)
        assertEquals("Şifreli Video Notları.txt", file1.name)
        assertArrayEquals(payload, readAll(fs, file1.id))

        // 2. Duplicate paste into same directory
        val file1Copy = fs.createFile(fs.rootDirectoryId, "Şifreli Video Notları.txt", payload)
        assertEquals("Şifreli Video Notları (1).txt", file1Copy.name)

        // 3. Create subfolder and move file into subfolder
        val subDir = fs.createDirectory(fs.rootDirectoryId, "Arşiv Klasörü")
        val moved = fs.moveEntry(fs.rootDirectoryId, file1.id, file1.name, subDir.id)
        assertArrayEquals(payload, readAll(fs, moved.id))

        // 4. Rename file inside subfolder and update its content
        val renamed = fs.renameEntry(subDir.id, moved.id, moved.name, "Güncel Not.txt")
        val newContent = "FAT32 üzerinde kaydedilen yeni metin".toByteArray(Charsets.UTF_8)
        val updated = fs.updateFileContent(subDir.id, renamed.id, renamed.name, newContent)
        assertArrayEquals(newContent, readAll(fs, updated.id))

        // 5. Remount fresh from raw image bytes to verify on-disk integrity
        val remounted = FatExfatNtfsReader.open(dev, "Disk")
        val foundDir = remounted.listDirectory(remounted.rootDirectoryId).firstOrNull { it.name == "Arşiv Klasörü" }
        assertNotNull(foundDir)
        val foundFile = remounted.listDirectory(foundDir!!.id).firstOrNull { it.name == "Güncel Not.txt" }
        assertNotNull(foundFile)
        assertArrayEquals(newContent, readAll(remounted, foundFile!!.id))

        // 6. Verify both FAT copies are byte-for-byte identical
        val fat0Start = 32 * 512
        val fat1Start = (32 + 4) * 512
        val fatLen = 4 * 512
        assertArrayEquals(
            dev.data.copyOfRange(fat0Start, fat0Start + fatLen),
            dev.data.copyOfRange(fat1Start, fat1Start + fatLen)
        )

        // 7. Delete all items and confirm root is empty and clusters freed across both FATs
        remounted.deleteEntry(remounted.rootDirectoryId, foundDir.id, foundDir.name)
        remounted.deleteEntry(remounted.rootDirectoryId, file1Copy.id, file1Copy.name)
        assertTrue(remounted.listDirectory(remounted.rootDirectoryId).isEmpty())
        assertArrayEquals(
            dev.data.copyOfRange(fat0Start, fat0Start + fatLen),
            dev.data.copyOfRange(fat1Start, fat1Start + fatLen)
        )
        // Clusters 3..63 must all be 0 (free)
        for (cl in 3 until 64) {
            assertEquals(0, DiskCryptoEngine.readLeInt(dev.data, fat0Start + cl * 4) and 0x0FFFFFFF)
        }
        assertTrue(dev.flushCount > 0)
    }

    @Test
    fun exFatOverBitLockerXts_transparentEncryptOnWriteAndMetadataProtection() {
        // Format a plain exFAT image, encrypt every sector using AES-256-XTS onto a backing raw device,
        // mount via BitLockerDecryptedBlockDevice + ExFatReadWriteFileSystem, write/delete files,
        // and verify raw backing bytes are encrypted while remounted decrypted FS reads exact files!
        val plainDev = createExFatImage()
        val fvek = ByteArray(64) { (it * 7 + 19).toByte() }
        val k1 = fvek.copyOfRange(0, 32)
        val k2 = fvek.copyOfRange(32, 64)
        val sectorSize = 512

        val encryptedRaw = ByteArray(plainDev.data.size)
        val totalSectors = plainDev.data.size / sectorSize
        for (sec in 0 until totalSectors) {
            val off = sec * sectorSize
            val plainSec = plainDev.data.copyOfRange(off, off + sectorSize)
            val encSec = DiskCryptoEngine.aesXtsEncryptUnit(k1, k2, tweakValue = sec.toLong(), plaintext = plainSec)
            System.arraycopy(encSec, 0, encryptedRaw, off, sectorSize)
        }
        val backingDev = InMemoryBlockDevice(encryptedRaw)

        // Protect a synthetic FVE metadata range at the far end of the disk
        val protectedMetaRange = LongRange(backingDev.sizeBytes - 4096L, backingDev.sizeBytes - 1L)

        val decryptedDev = BitLockerVolume.BitLockerDecryptedBlockDevice(
            encryptedPartition = backingDev,
            sectorSize = sectorSize,
            cipherMethod = BitLockerVolume.CIPHER_AES_256_XTS,
            fvekRaw = fvek,
            backupHeaderOffset = 0L,
            backupHeaderSectorCount = 0,
            protectedMetadataRanges = listOf(protectedMetaRange)
        )
        assertTrue(decryptedDev.isWritable)

        // Verify BitLocker metadata guard rejects writes to boot sector 0 and FVE metadata
        try {
            decryptedDev.writeExact(0L, ByteArray(512))
            fail("Expected write to sector 0 (-FVE-FS- boot header) to be rejected")
        } catch (_: IOException) {
            // Expected
        }
        try {
            decryptedDev.writeExact(protectedMetaRange.first, ByteArray(512))
            fail("Expected write to FVE metadata block to be rejected")
        } catch (_: IOException) {
            // Expected
        }

        val fs = FatExfatNtfsReader.open(decryptedDev, "BitLocker USB", "BitLocker • ")
        assertTrue(fs.isWritable)

        val secretText = "Gizli BitLocker USB dosyası - şifreli diske yazıldı!".toByteArray(Charsets.UTF_8)
        val created = fs.createFile(fs.rootDirectoryId, "gizli_not.txt", secretText)
        assertArrayEquals(secretText, readAll(fs, created.id))

        // Confirm raw backing disk does NOT contain plaintext!
        val rawAsString = String(backingDev.data, StandardCharsets.ISO_8859_1)
        assertFalse(rawAsString.contains("Gizli BitLocker USB"))

        // Re-open with a brand-new BitLockerDecryptedBlockDevice over the same backing raw disk
        val decryptedDev2 = BitLockerVolume.BitLockerDecryptedBlockDevice(
            encryptedPartition = backingDev,
            sectorSize = sectorSize,
            cipherMethod = BitLockerVolume.CIPHER_AES_256_XTS,
            fvekRaw = fvek,
            backupHeaderOffset = 0L,
            backupHeaderSectorCount = 0,
            protectedMetadataRanges = listOf(protectedMetaRange)
        )
        val fs2 = FatExfatNtfsReader.open(decryptedDev2, "BitLocker USB", "BitLocker • ")
        val found = fs2.listDirectory(fs2.rootDirectoryId).firstOrNull { it.name == "gizli_not.txt" }
        assertNotNull(found)
        assertArrayEquals(secretText, readAll(fs2, found!!.id))

        // Delete on encrypted disk and verify gone after remount
        fs2.deleteEntry(fs2.rootDirectoryId, found.id, found.name)
        val fs3 = FatExfatNtfsReader.open(decryptedDev2, "BitLocker USB", "BitLocker • ")
        assertTrue(fs3.listDirectory(fs3.rootDirectoryId).isEmpty())
    }
}
